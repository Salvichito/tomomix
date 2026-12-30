import AVFoundation
import CTama
import CTamaLib
import Foundation
import TamaCore

/// A P1-era (TamaLib) screen snapshot: 32x16 1-bit pixels plus 8 fixed
/// status icons. Row-major, matching `ios_hal_get_frame`'s layout.
struct P1ScreenState: Equatable {
    var bits: [Bool]
    var icons: [Bool]
    /// Yasashii only: its six lit care buttons, IOS_HAL_LAMP_* bits
    /// (meal, happiness, affection, toilet, lights, status). 0 elsewhere.
    var lamps: UInt8 = 0

    static let blank = P1ScreenState(
        bits: Array(repeating: false, count: 32 * 16),
        icons: Array(repeating: false, count: 8)
    )

    func pixel(_ x: Int, _ y: Int) -> Bool { bits[y * 32 + x] }
}

/// Driver for the TamaLib core: steps it continuously, forwards button
/// input, and plays its buzzer tone. Save/pause are still separate later
/// steps (see the integration-research memory). TamaLib's own
/// `tamalib_step()` already paces itself to the real chip's speed via its
/// HAL's `sleep_until`, so this just needs to call it continuously on a
/// background thread -- no 60Hz frame loop of its own like the existing
/// S1C33 engine needs.
final class V1EmulatorEngine {
    let input = InputController()
    /// Which of the core's two copies this toy runs on (CoreCopy).
    let copy: Int32

    /// For the line under the name (Settings > Display > Pet Stats).
    let petStats = PetStatsReader()
    private var thread: Thread?
    private let stopLock = NSLock()
    private var shouldStop = false
    private var lastButtonMask: UInt8 = 0
    /// cpu_init() (via ios_hal_start) only stores the raw pointer it's
    /// given -- g_program -- and dereferences it on every single
    /// instruction fetch for as long as the core runs; it never copies the
    /// ROM into its own buffer. So whatever array backs that pointer has
    /// to outlive the whole run, not just the ios_hal_start() call that
    /// hands the pointer over. Keeping it here (rather than as a local in
    /// start()) is what gives it that lifetime -- without this, Swift
    /// frees the parsed-words buffer the moment start() returns, and the
    /// stepping thread spends the rest of the session reading freed heap
    /// memory as "ROM," corrupting execution the moment something else's
    /// allocation reuses that block: exactly the random freezes/resets
    /// reported after actual gameplay (not reproduced by short smoke
    /// tests, since the block often isn't reused that quickly).
    private var romWords: [UInt16] = []
    /// Signaled right as runLoop() returns -- stop() waits on this so a
    /// save() called right after it is guaranteed the stepping thread is
    /// no longer touching the core's state (ios_hal_save_state() has no
    /// locking of its own against it).
    private let stoppedSemaphore = DispatchSemaphore(value: 0)

    private(set) var onFrame: ((P1ScreenState) -> Void)?
    /// Set by whoever owns this engine to be told when the Tama starts
    /// calling for attention -- mirrors CTama's EmulatorEngine.onCallDetected,
    /// but driven by TamaLib's own icon bit 7 ("attention"), which the core
    /// already lights up on its own, rather than a melody-tone heuristic.
    private(set) var onCallDetected: (() -> Void)?
    /// nil until the first frame is read -- lets runLoop() tell "icon was
    /// already on when this engine started" (not a new call, don't fire)
    /// apart from "icon just turned on" (a real new edge).
    private var lastAttentionOn: Bool?
    private var lampCalls = LampCallTracker()

    /// The buzzer as samples, every note at its exact moment and length
    /// (tone_pcm.h). runLoop() writes it, the audio thread plays it.
    private let sound: OpaquePointer = tone_pcm_new()

    private lazy var audioOutput: AudioOutput = {
        // The closures hold the pointer, not self: deinit frees it only
        // after audioOutput's engine has been stopped by stop().
        let sound = self.sound
        // The render callback's rate is fixed when its engine is made.
        let rate = AudioRate()
        let output = AudioOutput(
            toneProvider: { (tone_pcm_busy(sound), 0) },
            volumeProvider: { Float(AppSettings.playbackVolume) },
            pcmProvider: { out, count, restarted in
                tone_pcm_pull(sound, out, UInt32(count), rate.hz, restarted)
            }
        )
        rate.hz = output.outputFormat.sampleRate
        return output
    }()

    private final class AudioRate { var hz = 48000.0 }

    deinit { tone_pcm_free(sound) }

    /// Speed bookkeeping (hold-to-fast-forward and Settings → Speed).
    /// While fast-forward runs the core 2× fast, the Tama's own clock runs
    /// ahead of real time by one second for every real second held --
    /// `fastForwardExtraSeconds` is that running total, which whoever
    /// saves this engine's state must add to the save's "caught up to"
    /// stamp (see V1PlayViewModel.stopEngine()). Settings → Speed's lead
    /// isn't counted there: it's kept for good, like Speed on the color
    /// devices, so the time away still counts in full. Main thread only.
    private static let fastForwardMultiplier = 2
    private var fastForwardHeld = false
    private var chosenSpeed = 1
    private var appliedSpeed = 1
    private var speedSegmentBeganAt: DispatchTime?
    private(set) var fastForwardExtraSeconds: TimeInterval = 0 {
        didSet { leadLock.lock(); leadForAutoSave = fastForwardExtraSeconds; leadLock.unlock() }
    }
    /// The same figure for the once-a-minute save, on the emulator thread.
    private let leadLock = NSLock()
    private var leadForAutoSave: TimeInterval = 0

    /// Where the once-a-minute save goes (AutoSave), and the seconds this
    /// Tama was still behind when it started. Set before start().
    var autoSaveTo: (paths: SavePaths, owed: TimeInterval)?

    /// Twice real speed while on (or the Settings speed, if faster).
    /// Only meaningful on a running engine.
    func setFastForward(_ on: Bool) {
        guard thread != nil else { return }
        fastForwardHeld = on
        applySpeed()
    }

    /// Settings → Speed (1-60×): the whole chip runs that much faster.
    func setSpeed(_ multiplier: Int) {
        guard thread != nil else { return }
        chosenSpeed = max(1, min(60, multiplier))
        applySpeed()
    }

    private func applySpeed() {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        let effective = max(chosenSpeed, fastForwardHeld ? Self.fastForwardMultiplier : 1)
        guard effective != appliedSpeed else { return }
        if let began = speedSegmentBeganAt {
            let held = Double(DispatchTime.now().uptimeNanoseconds - began.uptimeNanoseconds) / 1_000_000_000
            fastForwardExtraSeconds += held * Double(appliedSpeed - 1)
        }
        // Only a fast-forward-only stretch is owed back (see above).
        speedSegmentBeganAt = (effective > 1 && chosenSpeed == 1) ? .now() : nil
        appliedSpeed = effective
        ios_hal_set_speed(UInt8(effective))
        audioOutput.isMuted = effective > Self.fastForwardMultiplier
    }

    /// Tap-an-icon shortcut (icon_nav.c): the stepping thread presses the
    /// buttons for the user until `light` is selected, then opens it.
    /// `count` is how many lights A cycles through. Any press of the
    /// user's own cancels it. Safe from any thread.
    func openMenuIcon(light: Int, count: Int) {
        guard (0..<count).contains(light) else { return }
        navLock.lock(); pendingNav = (UInt8(light), UInt8(count)); navLock.unlock()
    }
    private let navLock = NSLock()
    private var pendingNav: (light: UInt8, count: UInt8)?

    /// ⋯ "Fill Hearts" (not on the Mothra). Applied by the stepping thread
    /// between two steps. Safe from any thread.
    func fillHearts() {
        navLock.lock(); pendingHearts = true; navLock.unlock()
    }
    private var pendingHearts = false
    /// Stepping thread only (start() resets it before the thread exists).
    private var nav = icon_nav_t()
    /// Set by start(); the shortcut needs B to leave the Digimon's clock.
    private var isDigimon = false

    // MARK: - Connecting two Digimon (the battle wire)

    /// Set from the main thread (V1PlayViewModel), read once per frame by
    /// the stepping thread -- same pattern as the other engines.
    private let linkLock = NSLock()
    private var requestedLinkPort: LinkPort?
    /// Stepping thread only.
    private var attachedLinkPort: LinkPort?
    private static let linkWaitLimitNanos = LinkPort.maxWaitNanos

    /// Wires this Digimon's battle contacts to `port` (nil unplugs them).
    /// Takes effect at the next frame. Safe from any thread, also before
    /// start(). Ignored on every model without the wire (all but the
    /// Digimon).
    ///
    /// What travels is the wire itself: each frame, when this end started
    /// or stopped pulling the line low, at which tick of the frame
    /// (ios_hal_wire_take). While a port is attached the core runs fixed
    /// frames of exactly 1/60 s of its own time, and LinkPort plays the
    /// other side's frames back whole (burst mode, `burstsOnly(for:)`),
    /// so the other Digimon sees the pulses with the same spacing they
    /// were sent with. The toys wait well over a second
    /// for each other's answer (measured headless, 2026-12-07), so any
    /// usable network is fine.
    func setLinkPort(_ port: LinkPort?) {
        linkLock.lock(); requestedLinkPort = port; linkLock.unlock()
    }

    /// Stepping thread: start of each frame. Brings the wire in step with
    /// what was last requested.
    private func syncLink() {
        linkLock.lock(); let requested = requestedLinkPort; linkLock.unlock()
        let port = ios_hal_has_wire() ? requested : nil
        guard port !== attachedLinkPort else { return }
        attachedLinkPort = port
        ios_hal_link_reset()
        // Quick response runs the core ahead and back; nothing may be
        // sent from a stretch that gets rewound.
        ios_hal_set_quick_response(port == nil)
    }

    /// Stepping thread: one linked frame (the other side's pulses in,
    /// this frame's run, this side's pulses out). False if a stop came
    /// while waiting for the other side.
    private func runLinkedFrame(_ port: LinkPort, input forwardInput: () -> UInt8, tone toneChanged: (UInt8) -> Void) -> Bool {
        ios_hal_link_frame_begin()
        let started = DispatchTime.now().uptimeNanoseconds
        waiting: while true {
            switch port.nextStep() {
            case .run(let data):
                if !data.isEmpty {
                    data.withUnsafeBytes { raw in
                        ios_hal_wire_give(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(data.count))
                    }
                }
                break waiting
            case .wait:
                stopLock.lock(); let stop = shouldStop; stopLock.unlock()
                if stop { return false }
                if DispatchTime.now().uptimeNanoseconds &- started > Self.linkWaitLimitNanos {
                    port.giveUpWaiting()
                    break waiting
                }
                Thread.sleep(forTimeInterval: 0.002)
            }
        }
        var mask = forwardInput()
        var edges = 0
        while ios_hal_link_frame_run(Self.maxStepsPerRun) && edges < 256 {
            edges += 1
            toneChanged(mask)
            mask = forwardInput()
        }
        var out = [UInt8](repeating: 0, count: 600)
        let count = Int(ios_hal_wire_take(&out, UInt32(out.count)))
        port.finishFrame(Data(out[0..<count]))
        return true
    }

    /// For ScreenRecorder -- same pass-throughs the CTama engine has.
    var audioFormat: AVAudioFormat { audioOutput.outputFormat }

    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        audioOutput.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }

    func removeRecordingTap() {
        audioOutput.removeRecordingTap()
    }

    /// Not heard: the connected toy that isn't on screen (LocalLink).
    var isQuiet: Bool {
        get { audioOutput.isQuiet }
        set { audioOutput.isQuiet = newValue }
    }

    init(copy: Int32 = 0, onFrame: @escaping (P1ScreenState) -> Void, onCallDetected: (() -> Void)? = nil) {
        self.copy = copy
        self.onFrame = onFrame
        self.onCallDetected = onCallDetected
    }

    /// romData is a raw P1 ROM dump: 12-bit words stored as big-endian
    /// byte pairs (confirmed against a real TamagotchiP1.bin -- see the
    /// integration-research memory). savedState, if given, is applied
    /// right after the core boots fresh from romData, before any
    /// stepping -- see ios_hal_load_state's own doc comment for what it
    /// restores and why that's safe to do between those two points.
    /// Returns false if the core failed to start.
    @discardableResult
    func start(romData: Data, savedState: Data? = nil, setClockTo clockTime: Date? = nil) -> Bool {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        guard thread == nil else { return true }

        romWords = Self.parseROM(romData)
        let model = V1EmulatorEngine.model(for: romWords)
        isDigimon = model == IOS_HAL_MODEL_DIGIMON
        // See InputController.setTiming: Tamaotch drops taps under ~0.15 s
        // and taps closer than ~0.3 s apart, so hold each 0.2 s and space
        // them 0.3 s (quick taps queue up instead of being lost). The
        // Yasashii is slower still (measured headless 2026-11-25, status
        // button, 20 tries each: 0/20 at 60 ms, 5/20 at 100 ms, 18/20 at
        // 150 ms, 16-20/20 from 250 ms), so it gets 0.25 s -- now only for
        // cancel; the rest wait for the toy's own beep (below).
        switch model {
        case IOS_HAL_MODEL_TAMAOTCH:
            input.setTiming(minimumHoldMs: 200, minimumGapMs: 300)
        case IOS_HAL_MODEL_YASASHII:
            // Every button but cancel is held until the toy beeps (see
            // InputController.setAckHold): fixed holds lost ~15-20% of
            // presses on awake saves (measured headless 2026-11-25), the
            // beep rule ~0-1%. Cancel never beeps, so it keeps 0.25 s.
            input.setTiming(minimumHoldMs: 250, minimumGapMs: 300)
            input.setAckHold(buttons: [.a, .b, .tap, .k10, .k11, .k12, .k13], floorMs: 150, capMs: 600)
        default:
            // The tap sensor (Angel, Morino, Umino) is a one-shot press,
            // held 0.2 s so a toy busy animating still sees it.
            input.setTiming(minimumHoldMs: 60, minimumGapMs: 25, holdOverrides: [.tap: 200])
        }
        if model != IOS_HAL_MODEL_YASASHII {
            input.setAckHold(buttons: [], floorMs: 0, capMs: 0)
        }
        let started = romWords.withUnsafeBufferPointer { buf in
            ios_hal_start(buf.baseAddress, UInt32(buf.count), model)
        }
        guard started == 0 else { return false }

        if let savedState {
            _ = savedState.withUnsafeBytes { raw in
                ios_hal_load_state(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(savedState.count))
            }
            // ⋯ "Sync Clock to Now": the clock jumps to the given time (the
            // pet lives none of the time in between). Only on top of a loaded save: a fresh boot is
            // still in its own clock-setting screen. The core refuses for
            // a clock that was never set.
            if let clockTime {
                // Gregorian: the toy's calendar, whatever the phone's is.
                let now = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day, .hour, .minute, .second], from: clockTime)
                _ = ios_hal_set_clock(Int32(now.hour ?? 0), Int32(now.minute ?? 0), Int32(now.second ?? 0))
                _ = ios_hal_set_date(Int32(now.year ?? 0), Int32(now.month ?? 0), Int32(now.day ?? 0))
            }
        }

        lastButtonMask = 0
        nav = icon_nav_t()
        navLock.lock(); pendingNav = nil; navLock.unlock()
        fastForwardHeld = false
        chosenSpeed = 1
        appliedSpeed = 1
        speedSegmentBeganAt = nil
        fastForwardExtraSeconds = 0
        audioOutput.isMuted = false
        stopLock.lock(); shouldStop = false; stopLock.unlock()
        let t = Thread { [weak self] in
            self?.runLoop()
            self?.stoppedSemaphore.signal()
        }
        t.name = "V1EmulatorEngine"
        t.qualityOfService = .userInitiated
        thread = t
        // Before the thread, not after: `audioOutput` is a lazy var and
        // the thread's run loop calls audioOutput.tick() straight away.
        // Started the other way round, both threads raced to create it,
        // each got its own copy, and the one that was started here was
        // the one thrown away — no sound at all.
        audioOutput.start()
        t.start()
        return true
    }

    /// A snapshot of the live core's full state -- CPU, RAM, display,
    /// buzzer, and its own elapsed clock -- for resuming later via
    /// start(romData:savedState:). Only safe to call on the stepping thread
    /// between frames (the once-a-minute save) or after stop(), which
    /// blocks until the stepping thread has actually exited -- see
    /// stoppedSemaphore's own doc comment.
    func saveState() -> Data? {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        let size = Int(ios_hal_state_size())
        var buffer = [UInt8](repeating: 0, count: size)
        let written = buffer.withUnsafeMutableBufferPointer { buf in
            ios_hal_save_state(buf.baseAddress, UInt32(buf.count))
        }
        guard written > 0 else { return nil }
        return Data(buffer[0..<Int(written)])
    }

    func stop() {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        guard thread != nil else { return }
        // Back to normal speed first, so the time spent fast-forwarding
        // is fully counted before anyone reads fastForwardExtraSeconds.
        fastForwardHeld = false
        chosenSpeed = 1
        applySpeed()
        stopLock.lock(); shouldStop = true; stopLock.unlock()
        thread = nil
        stoppedSemaphore.wait()
        // Quick response (hal_ios.c) runs the core ahead to the moment the
        // toy answers a press, then gives the time back over the next
        // second. Whatever wasn't given back yet counts like fast-forward.
        fastForwardExtraSeconds += Double(ios_hal_quick_response_lead_us()) / 1_000_000
        audioOutput.stop()
        ios_hal_stop()
    }

    /// Most instructions one ios_hal_run_to_now() call may run: far above a
    /// frame's worth (~100 at the slow clock, ~3,000 when the Yasashii
    /// switches to its fast one), so it only matters after a stall, where
    /// the rest simply runs over the next frames.
    private static let maxStepsPerRun: UInt32 = 200_000

    private func runLoop() {
        CoreCopy.enter(copy) // This thread is this toy's alone.
        attachedLinkPort = nil
        var bitsBuf = [UInt8](repeating: 0, count: 64)
        var lastPublish = Date.distantPast
        var lastToneOn = false
        var lastToneFreq: UInt32 = 0
        // Whatever an earlier run left sounding.
        tone_pcm_change(sound, 0, false, 0)
        let frameNanos: UInt64 = 1_000_000_000 / 60
        var nextDeadlineNanos = DispatchTime.now().uptimeNanoseconds + frameNanos
        let autoSave = AutoSave()

        // Batched pacing (2026-11-28): TamaLib used to sleep until every
        // single instruction was due -- ~5,800 thread wake-ups a second on
        // a P1, each one keeping the phone from resting. Now the core runs
        // everything due up to the present in one go (ios_hal_run_to_now,
        // on a stand-in clock that follows real time, so the Tama's own
        // clock is exactly as before) and this thread sleeps once per
        // 1/60 s, like the app's other cores.
        ios_hal_set_batched(true)
        defer { ios_hal_set_batched(false) }

        // Buttons (and the tap-an-icon shortcut) to the chip. Called once
        // per frame and again at every buzzer edge, so a press held "until
        // the toy beeps" (InputController.setAckHold) lets go right then.
        func forwardInput() -> UInt8 {
            var mask = input.currentMask()
            // Tap-an-icon shortcut: while it runs it drives the buttons
            // itself, timed by the core's own clock, until the user
            // presses anything.
            navLock.lock()
            let request = pendingNav; pendingNav = nil
            let hearts = pendingHearts; pendingHearts = false
            navLock.unlock()
            if hearts { _ = ios_hal_fill_hearts() }
            petStats.look { ios_hal_pet_stats() }
            if let request {
                icon_nav_start(&nav, request.light, request.count, ios_hal_elapsed_us())
                if isDigimon { icon_nav_set_flags(&nav, UInt8(ICON_NAV_B_RETRY)) }
            }
            if icon_nav_active(&nav) {
                if mask != 0 {
                    icon_nav_cancel(&nav)
                } else {
                    var lights: UInt16 = 0
                    for i in 0..<8 where ios_hal_get_icon(UInt8(i)) { lights |= UInt16(1 << i) }
                    mask = icon_nav_tick(&nav, ios_hal_elapsed_us(), lights)
                }
            }
            let changed = mask ^ lastButtonMask
            if changed != 0 {
                // InputController's bit order (A=0, B=1, C=2, then the
                // tap and K10-K13 pins) already matches ios_hal_set_button's
                // own -- no remapping needed. The HAL ignores 4-7 on every
                // model but the Yasashii.
                for bit in 0..<8 where (changed & (1 << bit)) != 0 {
                    ios_hal_set_button(Int32(bit), (mask & (1 << bit)) != 0)
                }
                lastButtonMask = mask
            }
            return mask
        }

        // After every run of the core: hands over the sound up to there,
        // and lets go of a press that waits for the toy's beep
        // (InputController.setAckHold; a no-op unless one waits).
        func noteTone() {
            let on = ios_hal_tone_on(), freq = ios_hal_tone_freq_dhz()
            tone_pcm_advance(sound, ios_hal_sound_secs())
            if on != lastToneOn || (on && freq != lastToneFreq) {
                tone_pcm_change(sound, 0, on, Float(freq) / 10)
            }
            if on && !lastToneOn { input.acknowledge() }
            lastToneOn = on
            lastToneFreq = freq
        }

        while true {
            stopLock.lock(); let stop = shouldStop; stopLock.unlock()
            if stop { break }

            var mask: UInt8 = 0
            syncLink()
            if let port = attachedLinkPort {
                // Connected: a fixed frame in step with the other Digimon
                // (see setLinkPort). Time spent waiting on the other side
                // is caught up by run_to_now once the link is unplugged.
                let ran = runLinkedFrame(port, input: forwardInput) { buttons in
                    noteTone()
                    audioOutput.tick(buttonsDown: buttons != 0)
                }
                if !ran { break }
                mask = input.currentMask()
            } else {
                mask = forwardInput()
                // Everything due up to now. Each buzzer edge stops the run, so
                // the beep is heard (and acknowledged) at its own moment rather
                // than at the end of the frame.
                var edges = 0
                while ios_hal_run_to_now(Self.maxStepsPerRun) && edges < 256 {
                    edges += 1
                    noteTone()
                    audioOutput.tick(buttonsDown: mask != 0)
                    mask = forwardInput()
                }
            }
            noteTone()
            audioOutput.tick(buttonsDown: mask != 0)

            publishIfDue(&lastPublish, &bitsBuf)

            if let (paths, owed) = autoSaveTo {
                autoSave.tick(linked: attachedLinkPort != nil, paths: paths) {
                    leadLock.lock(); let held = leadForAutoSave; leadLock.unlock()
                    let lead = held + Double(ios_hal_quick_response_lead_us()) / 1_000_000
                    return (files: [(saveState(), paths.v1StatePath)],
                            caughtUpTo: Date().addingTimeInterval(lead - owed))
                }
            }

            let nowNanos = DispatchTime.now().uptimeNanoseconds
            nextDeadlineNanos += frameNanos
            if nextDeadlineNanos > nowNanos {
                Thread.sleep(forTimeInterval: Double(nextDeadlineNanos - nowNanos) / 1_000_000_000)
            } else if nowNanos - nextDeadlineNanos > 250_000_000 {
                // A real stall: the core still catches up on every
                // instruction it missed (run_to_now follows the real
                // clock); only this loop's own schedule restarts.
                nextDeadlineNanos = nowNanos + frameNanos
            }
        }
    }

    /// The screen and call check, at most 30 times a second (same rule as
    /// before batching).
    private func publishIfDue(_ lastPublish: inout Date, _ bitsBuf: inout [UInt8]) {
        let now = Date()
        guard now.timeIntervalSince(lastPublish) >= 1.0 / 30.0 else { return }
        lastPublish = now

        var iconsByte: UInt8 = 0
        bitsBuf.withUnsafeMutableBufferPointer { buf in
            ios_hal_get_frame(buf.baseAddress, &iconsByte)
        }

        var bits = [Bool](repeating: false, count: 32 * 16)
        for i in 0..<(32 * 16) {
            bits[i] = (bitsBuf[i / 8] & (0x80 >> (i % 8))) != 0
        }
        var icons = [Bool](repeating: false, count: 8)
        for i in 0..<8 {
            icons[i] = (iconsByte & (1 << i)) != 0
        }

        // Index 7 is the "attention" icon -- TamaLib already lights it
        // up on its own when the Tama needs care, no melody-matching
        // needed. Firing on every false->true edge, not merely "is it
        // on", so a call that's been sitting on since before this
        // engine even started doesn't immediately fire (lastAttentionOn
        // starts nil, so the very first read only primes it) while a
        // real new call still does, live, the same instant it starts.
        // The Yasashii has no attention icon: it blinks the care
        // button it wants instead (lamps stay 0 on every other model).
        let lamps = ios_hal_get_lamps()
        let attentionOn = icons[7] || lampCalls.isCalling(lamps: lamps, nowUs: ios_hal_elapsed_us())
        if let last = lastAttentionOn, attentionOn && !last {
            onCallDetected?()
        }
        lastAttentionOn = attentionOn

        let state = P1ScreenState(bits: bits, icons: icons, lamps: lamps)
        let callback = onFrame
        DispatchQueue.main.async {
            callback?(state)
        }
    }
}

extension V1EmulatorEngine {
    /// Advances a saved state by up to `backlogSeconds` of emulated time
    /// (time the app was closed), within `wallClockBudget` real seconds
    /// -- same shape as the CTama engine's own catch-up-on-resume, just
    /// built on fast-forward instead of an unpaced step loop. Returns the
    /// state to actually resume from: unchanged if there was nothing to
    /// catch up, or as far as it got if the budget ran out first (same
    /// "catches up as much as it can, not guaranteed to finish" contract
    /// the CTama family already has).
    ///
    /// Static, and runs its own start/stop cycles directly against the
    /// HAL rather than through an instance -- there's no live runLoop at
    /// this point to race with, and a single fast-forward pass can't
    /// cover more than ~71 minutes of emulated time regardless of budget
    /// (ios_hal_elapsed_us's own 32-bit microsecond range), so this
    /// chunks the backlog into repeated, fresh-epoch hops, saving and
    /// reloading state between them -- the overnight-gap case this
    /// exists for needs exactly that, not a single pass.
    /// `onCallDetected`, if given, is invoked once per false->true edge of
    /// TamaLib's own "attention" icon (bit 7) encountered anywhere along the
    /// replay -- not just whatever the icon happens to read at the very
    /// end -- mirroring EmulatorEngine's own `checkCallDetection(duringCatchUp:)`.
    /// Pass nil for a plain foreground resume (the player is about to look
    /// at the live screen regardless, same reasoning PlayViewModel's own
    /// CTama catch-up uses); pass a real closure only for a headless pass
    /// that exists specifically to warn the player before they open the
    /// app (BackgroundRefresh).
    ///
    /// Returns how many emulated seconds it actually advanced alongside
    /// the new state -- measured from the core's own clock, not assumed
    /// from what was asked for. Callers must move this Tama's
    /// `lastSavedAt` forward by exactly that much and no more: every
    /// caller used to stamp it "now" regardless, so whenever the budget
    /// ran out first (a long night on a real phone, or a background pass
    /// sharing ~25s between several Tamas at background CPU priority) the
    /// part that hadn't been emulated yet was silently forgotten and the
    /// clock stayed that far behind for good. `shouldAbort` is polled
    /// between batches of steps; returning true stops the pass early.
    static func catchUp(
        romWords: [UInt16],
        from state: Data,
        backlogSeconds: TimeInterval,
        wallClockBudget: TimeInterval,
        shouldAbort: (() -> Bool)? = nil,
        watch: CatchUpWatch? = nil,
        onCallDetected: (() -> Void)? = nil
    ) -> (state: Data, advancedSeconds: TimeInterval) {
        guard backlogSeconds > 0 else { return (state, 0) }

        // Well inside the ~71 minutes one hop can represent (see above).
        let hopSeconds: TimeInterval = 600
        let deadline = DispatchTime.now().uptimeNanoseconds + UInt64(max(0, wallClockBudget) * 1_000_000_000)
        var advancedUs: UInt64 = 0
        var currentState = state
        var outOfTime = false
        // Persists across hops (each hop tears down and reloads the HAL
        // session), same reason the live engine's own lastAttentionOn
        // isn't reset per-call -- nil until the first read primes it, so a
        // call already sitting on in the loaded save doesn't itself count
        // as a new edge.
        var lastAttentionOn: Bool?
        var lampCalls = LampCallTracker()
        var lastSick: Bool?

        while !outOfTime {
            let remaining = backlogSeconds - Double(advancedUs) / 1_000_000
            // Less than one instruction's worth left -- done.
            guard remaining > 0.001 else { break }
            let hop = min(remaining, hopSeconds)

            let started = romWords.withUnsafeBufferPointer { buf in
                ios_hal_start(buf.baseAddress, UInt32(buf.count), V1EmulatorEngine.model(for: romWords))
            }
            guard started == 0 else { break }

            let loaded = currentState.withUnsafeBytes { raw in
                ios_hal_load_state(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(currentState.count))
            }
            guard loaded else {
                ios_hal_stop()
                break
            }

            let startUs = ios_hal_elapsed_us()
            let targetDeltaUs = UInt32(hop * 1_000_000)
            var batchesSinceCheck = 0
            ios_hal_set_fast_forward(true)
            // Stepped in small batches inside C rather than one call per
            // instruction from here -- the per-call overhead was several
            // times the cost of the instruction itself. A batch is ~5ms of
            // emulated time, so overshooting the target by part of one is
            // harmless: what actually ran is measured below, not assumed.
            while (ios_hal_elapsed_us() &- startUs) < targetDeltaUs {
                ios_hal_step_many(32)
                if onCallDetected != nil {
                    // The attention icon stays lit for as long as the Tama
                    // is calling, far longer than one batch, so sampling it
                    // per batch can't miss a call.
                    let attentionOn = ios_hal_get_icon(7)
                        || lampCalls.isCalling(lamps: ios_hal_get_lamps(), nowUs: ios_hal_elapsed_us())
                    if let last = lastAttentionOn, attentionOn && !last {
                        onCallDetected?()
                    }
                    lastAttentionOn = attentionOn
                }
                batchesSinceCheck += 1
                if batchesSinceCheck >= 64 {
                    batchesSinceCheck = 0
                    // News too, though most of these toys don't call for it.
                    if onCallDetected != nil {
                        let sick = ios_hal_is_sick()
                        if let last = lastSick, sick, !last { onCallDetected?() }
                        lastSick = sick
                    }
                    let seconds = Double(advancedUs + UInt64(ios_hal_elapsed_us() &- startUs)) / 1_000_000
                    if watch?.look(stage: ios_hal_stage(), at: seconds) == true
                        || DispatchTime.now().uptimeNanoseconds >= deadline || shouldAbort?() == true {
                        outOfTime = true
                        break
                    }
                }
            }
            let hopAdvancedUs = ios_hal_elapsed_us() &- startUs
            ios_hal_set_fast_forward(false)

            let size = Int(ios_hal_state_size())
            var buffer = [UInt8](repeating: 0, count: size)
            let written = buffer.withUnsafeMutableBufferPointer { buf in
                ios_hal_save_state(buf.baseAddress, UInt32(buf.count))
            }
            ios_hal_stop()
            guard written > 0 else { break }

            currentState = Data(buffer[0..<Int(written)])
            advancedUs += UInt64(hopAdvancedUs)
        }

        return (currentState, Double(advancedUs) / 1_000_000)
    }

    /// "Fill Every Heart" (HeartsFill): a saved pet's hearts to full, without
    /// playing it. Nil if nothing was filled. Caller holds the gate.
    static func fillHeartsClosed(romWords: [UInt16], state: Data) -> Data? {
        let started = romWords.withUnsafeBufferPointer { buf in
            ios_hal_start(buf.baseAddress, UInt32(buf.count), V1EmulatorEngine.model(for: romWords))
        }
        guard started == 0 else { return nil }
        defer { ios_hal_stop() }
        let loaded = state.withUnsafeBytes { raw in
            ios_hal_load_state(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(state.count))
        }
        guard loaded, ios_hal_fill_hearts() else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(ios_hal_state_size()))
        let written = buffer.withUnsafeMutableBufferPointer { ios_hal_save_state($0.baseAddress, UInt32($0.count)) }
        return written > 0 ? Data(buffer[0..<Int(written)]) : nil
    }

    /// The screen a saved state was showing, without running it -- for a
    /// paused Tama, which has no live engine to publish frames. Boots the
    /// core, loads the state, reads the display and tears it down again,
    /// so the caller must hold the V1 EngineGate, same as catchUp().
    static func peekScreen(romWords: [UInt16], state: Data) -> P1ScreenState? {
        let started = romWords.withUnsafeBufferPointer { buf in
            ios_hal_start(buf.baseAddress, UInt32(buf.count), V1EmulatorEngine.model(for: romWords))
        }
        guard started == 0 else { return nil }
        defer { ios_hal_stop() }
        let loaded = state.withUnsafeBytes { raw in
            ios_hal_load_state(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(state.count))
        }
        guard loaded else { return nil }

        var bitsBuf = [UInt8](repeating: 0, count: 64)
        var iconsByte: UInt8 = 0
        bitsBuf.withUnsafeMutableBufferPointer { buf in
            ios_hal_get_frame(buf.baseAddress, &iconsByte)
        }
        return P1ScreenState(
            bits: (0..<(32 * 16)).map { (bitsBuf[$0 / 8] & (0x80 >> ($0 % 8))) != 0 },
            icons: (0..<8).map { (iconsByte & (1 << $0)) != 0 },
            lamps: ios_hal_get_lamps()
        )
    }

    /// Which toy a ROM is, for the hardware the ROM alone doesn't describe
    /// (LCD wiring and orientation, how keys and beeps reach the chip) --
    /// see IOS_HAL_MODEL_* in ios_hal.h. Decided from the ROM's own content,
    /// not from the TamaDevice, so every path that boots the core (live,
    /// catch-up, peek) agrees without having to be told. An unknown dump
    /// gets the plain P1 wiring, which is what this core always used.
    static func model(for romWords: [UInt16]) -> Int32 {
        // Any version of it: no other first-gen ROM is this big.
        if romWords.count == 0x10000 { return IOS_HAL_MODEL_SANTACLAUTCH }
        let bytes = romWords.lazy.flatMap { [UInt8($0 >> 8), UInt8($0 & 0xFF)] }
        switch DeviceCatalog.v1DeviceID(forROM: bytes) {
        case "umino": return IOS_HAL_MODEL_ICON_PER_SEGMENT
        case "genjintch": return IOS_HAL_MODEL_GENJINTCH
        case "tamaotch": return IOS_HAL_MODEL_TAMAOTCH
        case "mothra": return IOS_HAL_MODEL_MOTHRA
        case "yasashii": return IOS_HAL_MODEL_YASASHII
        case "digimon-v1", "digimon-v2", "digimon-v3": return IOS_HAL_MODEL_DIGIMON
        default: return IOS_HAL_MODEL_P1
        }
    }

    /// romData parsing, factored out of start(romData:) so catchUp(_:)
    /// (a static function with no instance to call that on) can reuse it.
    static func parseROM(_ romData: Data) -> [UInt16] {
        var words = [UInt16]()
        words.reserveCapacity(romData.count / 2)
        var iterator = romData.makeIterator()
        while let hi = iterator.next(), let lo = iterator.next() {
            words.append((UInt16(hi) << 8) | UInt16(lo))
        }
        return words
    }
}

/// Turns the Yasashii's blinking care-button lamps into one steady
/// "calling" signal, the way the attention icon works on other models:
/// "calling" means some lamp was lit within the last 5 emulated seconds.
/// Measured headless 2026-11-24 over an emulated hour: the meal/happiness
/// lamps blink about twice a second with gaps up to ~1.5 s, and the lights
/// lamp blinks only every ~2 s. The old 1.5 s window counted each lights
/// blink as a new call (~70 alerts an hour); 5 s gives ~4, one per real
/// call. Times are the core's own clock (ios_hal_elapsed_us), compared
/// with wrapping subtraction.
struct LampCallTracker {
    private var lastLitUs: UInt32?

    mutating func isCalling(lamps: UInt8, nowUs: UInt32) -> Bool {
        if lamps != 0 {
            lastLitUs = nowUs
            return true
        }
        guard let lastLitUs else { return false }
        return nowUs &- lastLitUs < 5_000_000
    }
}

