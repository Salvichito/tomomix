import AVFoundation
import CSmartEmu
import CoreGraphics
import CoreMotion
import Foundation

/// A Tamagotchi Smart screen: the 128x128 color picture, as RGBX bytes
/// (ios_smart_get_frame_rgba does the per-pixel work in C). `seq` goes up
/// with every new picture, so equal screens compare cheaply.
struct SmartScreenState: Equatable {
    var rgba: [UInt8] // 4 bytes per pixel, row-major
    var seq: UInt32

    static let side = Int(IOS_SMART_LCD_SIDE)
    static let byteCount = side * side * 4
    static let blank = SmartScreenState(rgba: Array(repeating: 0, count: byteCount), seq: 0)

    static func == (a: SmartScreenState, b: SmartScreenState) -> Bool { a.seq == b.seq }

    func makeImage() -> CGImage? {
        guard let provider = CGDataProvider(data: Data(rgba) as CFData) else { return nil }
        return CGImage(
            width: Self.side, height: Self.side, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: Self.side * 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue),
            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent
        )
    }
}

/// Driver for the Tamagotchi Smart core (TryTheSauceBoss's tamagotchi-libretro
/// Smart core, via SmartEmuCore): runs it at a real 60 Hz cadence, forwards
/// button input and plays its sound. Same shape as V3EmulatorEngine. The
/// core keeps its memory in C globals, so there is one per process: callers
/// hold this family's EngineGate.
///
/// Saves are two files, as for the Meets/On: the flash sectors the game
/// rewrote (its own save, what survives a battery change) and the session
/// (CPU, chips, RAM, to resume mid-moment).
/// The bridge freezes the RTC in both files. On resume we advance it
/// once by the time Tomomix owes, excluding any time spent paused.
final class SmartEmulatorEngine {
    let input = InputController()
    /// Which of the core's two copies this toy runs on (CoreCopy).
    let copy: Int32

    /// For the line under the name (Settings > Display > Pet Stats).
    let petStats = PetStatsReader()
    private var thread: Thread?
    private let stopLock = NSLock()
    private var shouldStop = false
    private let stoppedSemaphore = DispatchSemaphore(value: 0)

    private(set) var onFrame: ((SmartScreenState) -> Void)?
    /// The pet started calling. On the stepping thread.
    private(set) var onCallDetected: (() -> Void)?

    /// Emulated 1/60 s frames the live loop stepped since start(). Written
    /// only by the stepping thread; read only after stop().
    private var liveFramesStepped: UInt64 = 0
    var liveSecondsAdvanced: TimeInterval { Double(liveFramesStepped) / 60 }

    private var fastForward = false
    private var fastForwardExtraFrames: UInt64 = 0
    var fastForwardExtraSeconds: TimeInterval { startLead + Double(fastForwardExtraFrames) / 60 }
    /// How far ahead of real time an earlier fast-forward had left the toy
    /// when this run started: still to be taken off its next time away. At
    /// most an hour, in case the phone's own clock was set back.
    private var startLead: TimeInterval = 0

    func setFastForward(_ on: Bool) {
        stopLock.lock(); fastForward = on; stopLock.unlock()
    }

    /// Settings → Speed: up to 10× only the toy's clock runs faster; at 30×
    /// and 60× the whole toy does (ios_smart_set_speed), without sound.
    /// The extra time isn't counted in liveSecondsAdvanced: the toy keeps its lead.
    private var speed = 1

    func setSpeed(_ multiplier: Int) {
        stopLock.lock(); speed = max(1, min(60, multiplier)); stopLock.unlock()
    }

    private let requestLock = NSLock()
    private var pendingPoints: Int?
    private var pendingHearts = false
    private var pendingOwnerName: [UInt8]?
    /// ⋯ "Get Gotchi Points" (0-99999). Applied by the stepping thread
    /// between frames, like the two below. Safe from any thread.
    func setPoints(_ value: Int) {
        requestLock.lock(); pendingPoints = max(0, min(99999, value)); requestLock.unlock()
    }
    /// ⋯ "Fill Hearts".
    func fillHearts() {
        requestLock.lock(); pendingHearts = true; requestLock.unlock()
    }
    /// Settings → Your Name: eight codes, unused ones 0 (OwnerName).
    func setOwnerName(_ bytes: [UInt8]) {
        guard bytes.count == 8 else { return }
        requestLock.lock(); pendingOwnerName = bytes; requestLock.unlock()
    }

    /// TamaSma Card: puts a card's dump in the slot, or empties it with nil.
    func setCard(_ card: Data?) {
        requestLock.lock(); pendingCard = .some(card); requestLock.unlock()
    }
    /// Outer nil: no change asked for.
    private var pendingCard: Data??

    // MARK: - Connecting to another one

    /// Set from the main thread (SmartPlayViewModel), read once per frame by
    /// the stepping thread, as in T18EmulatorEngine.
    private let linkLock = NSLock()
    private var requestedLinkPort: LinkPort?
    /// Stepping thread only.
    private var attachedLinkPort: LinkPort?
    private var linkEnabledInCore = false
    private var linkBytes = [UInt8](repeating: 0, count: 2048)

    /// Connects this Tama to `port` (nil unplugs it). Takes effect at the
    /// next frame. Safe from any thread, also before start().
    /// The Smart talks by sound, 17-18 kHz from its speaker to the other's
    /// microphone. The core hands over the tones it played each frame, and
    /// its microphone hears the other side's.
    func setLinkPort(_ port: LinkPort?) {
        linkLock.lock(); requestedLinkPort = port; linkLock.unlock()
    }

    /// Before the frame's stepping. False if a stop came while waiting.
    private func deliverLinkInput() -> Bool {
        linkLock.lock(); let requested = requestedLinkPort; linkLock.unlock()
        attachedLinkPort = requested
        if (requested != nil) != linkEnabledInCore {
            linkEnabledInCore = requested != nil
            ios_smart_link_enable(linkEnabledInCore)
        }
        guard let port = attachedLinkPort else { return true }
        let started = DispatchTime.now().uptimeNanoseconds
        while true {
            switch port.nextStep() {
            case .run(let data):
                // Every frame, also with nothing: it tells the core where the frame starts.
                data.withUnsafeBytes { raw in
                    ios_smart_link_give(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(data.count))
                }
                return true
            case .wait:
                stopLock.lock(); let stop = shouldStop; stopLock.unlock()
                if stop { return false }
                if DispatchTime.now().uptimeNanoseconds &- started > LinkPort.maxWaitNanos {
                    port.giveUpWaiting()
                    ios_smart_link_give(nil, 0)
                    return true
                }
                Thread.sleep(forTimeInterval: 0.002)
            }
        }
    }

    /// After the frame's stepping: what the game sent, if anything.
    private func collectLinkOutput() {
        guard let port = attachedLinkPort else { return }
        let n = Int(ios_smart_link_take(&linkBytes, 2048))
        port.finishFrame(Data(linkBytes[0..<n]))
    }

    private lazy var audioOutput = AudioOutput(
        toneProvider: { [copy] in (CoreCopy.run(copy) { ios_smart_sound_busy() }, 0) },
        volumeProvider: { Float(AppSettings.playbackVolume) },
        loudness: VolumeCurve.Trim.smart,
        pcmProvider: { [copy] out, count, restarted in
            let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
            if restarted { ios_smart_sound_skip_to(SmartEmulatorEngine.audioTargetSamples) }
            _ = ios_smart_sound_pull(out, UInt32(count), SmartEmulatorEngine.audioTargetSamples)
        }
    )
    private static let audioTargetSamples: UInt32 = 1920
    private var audioCapturing = false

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

    init(copy: Int32 = 0, onFrame: @escaping (SmartScreenState) -> Void, onCallDetected: (() -> Void)? = nil) {
        self.copy = copy
        self.onFrame = onFrame
        self.onCallDetected = onCallDetected
    }

    /// romData: the user's 16 MB flash dump. gameData: the game's own save;
    /// stateData: the session. With a session, play resumes mid-moment;
    /// with only the game save, the toy starts from it like after a battery
    /// change; with neither, it starts from what the dump itself holds.
    @discardableResult
    func start(romData: Data, gameData: Data?, stateData: Data?, card: Data? = nil, setClockTo clockTime: Date? = nil) -> Bool {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        guard thread == nil else { return true }
        guard Self.boot(romData: romData, gameData: gameData, stateData: stateData, card: card) else { return false }
        // Its date and time; the pet doesn't age by it.
        if let clockTime {
            ios_smart_set_clock(Int64(clockTime.timeIntervalSince1970) + Int64(TimeZone.current.secondsFromGMT(for: clockTime)))
        }

        // Sound only for live play: catch-up runs without it, faster.
        ios_smart_sound_live(true, UInt32(audioOutput.outputFormat.sampleRate.rounded()))
        audioCapturing = true

        liveFramesStepped = 0
        fastForwardExtraFrames = 0
        if clockTime != nil { startLead = 0 }
        audioOutput.isMuted = false
        stopLock.lock(); shouldStop = false; fastForward = false; speed = 1; stopLock.unlock()
        let t = Thread { [weak self] in
            self?.runLoop()
            self?.stoppedSemaphore.signal()
        }
        t.name = "SmartEmulatorEngine"
        t.qualityOfService = .userInitiated
        thread = t
        // Before the thread: audioOutput is lazy, see T7EmulatorEngine.
        audioOutput.start()
        t.start()
        return true
    }

    /// Starts the core and loads a save into it. Caller holds the gate.
    fileprivate static func boot(romData: Data, gameData: Data?, stateData: Data?, card: Data? = nil) -> Bool {
        let started = romData.withUnsafeBytes { raw in
            ios_smart_start(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(romData.count))
        }
        guard started else { return false }
        // Before the session: one saved in the middle of a download goes on.
        if let card { insertCard(card) }
        var resumed = false
        if let stateData {
            resumed = stateData.withUnsafeBytes { raw in
                ios_smart_load_state(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(stateData.count))
            }
        }
        // No session (or one that didn't load): start from the game's own
        // save, if there is one. The session carries its own copy.
        if !resumed && (gameData != nil || stateData != nil) {
            guard let gameData, gameData.withUnsafeBytes({ raw in
                ios_smart_load_game(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(gameData.count))
            }) else {
                ios_smart_stop()
                return false
            }
        }
        return true
    }

    private static func insertCard(_ card: Data) {
        _ = card.withUnsafeBytes { raw in
            ios_smart_card_insert(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(card.count))
        }
    }

    /// "Fill Every Heart" (HeartsFill): a saved pet's hearts to full, without
    /// playing it. Nil if nothing was filled (an egg, or gone). Caller holds the gate.
    /// `behind`: it still has time away to replay, which would empty them again.
    static func fillHeartsClosed(romData: Data, gameData: Data?, state: Data, card: Data?) -> (state: Data, game: Data?, behind: Bool)? {
        guard boot(romData: romData, gameData: gameData, stateData: state, card: card) else { return nil }
        defer { ios_smart_stop() }
        guard ios_smart_owed_seconds() < 60 else { return (state, gameData, true) }
        guard ios_smart_fill_hearts(), let state = saveStateNow() else { return nil }
        return (state, saveGameNow() ?? gameData, false)
    }

    /// What a saved Tama's screen was showing, without running it (a
    /// paused Tama, the widget). The caller holds this family's gate.
    static func peekScreen(romData: Data, gameData: Data?, state: Data) -> SmartScreenState? {
        guard boot(romData: romData, gameData: gameData, stateData: state) else { return nil }
        defer { ios_smart_stop() }
        return currentScreen()
    }

    fileprivate static func currentScreen() -> SmartScreenState {
        var rgba = [UInt8](repeating: 0, count: SmartScreenState.byteCount)
        let seq = rgba.withUnsafeMutableBufferPointer { ios_smart_get_frame_rgba($0.baseAddress) }
        return SmartScreenState(rgba: rgba, seq: seq)
    }

    fileprivate static func saveStateNow() -> Data? {
        let needed = ios_smart_save_state(nil, 0)
        guard needed > 0 else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(needed))
        let written = buffer.withUnsafeMutableBufferPointer { ios_smart_save_state($0.baseAddress, UInt32($0.count)) }
        return written > 0 ? Data(buffer[0..<Int(written)]) : nil
    }

    fileprivate static func saveGameNow() -> Data? {
        let needed = ios_smart_save_game(nil, 0)
        guard needed > 0 else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(needed))
        let written = buffer.withUnsafeMutableBufferPointer { ios_smart_save_game($0.baseAddress, UInt32($0.count)) }
        return written > 0 ? Data(buffer[0..<Int(written)]) : nil
    }

    /// Only after stop(), which joins the stepping thread.
    func saveState() -> Data? { CoreCopy.run(copy) { Self.saveStateNow() } }
    func saveGame() -> Data? { CoreCopy.run(copy) { Self.saveGameNow() } }

    func stop() {
        guard thread != nil else { return }
        stopLock.lock(); shouldStop = true; stopLock.unlock()
        thread = nil
        stoppedSemaphore.wait()
        audioOutput.stop()
        // Not shut down here: saving still needs the core. Call release().
    }

    /// Shuts the core down. Call after stop() and after saving.
    func release() {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        ios_smart_sound_live(false, 0)
        ios_smart_stop()
    }

    /// Where the once-a-minute save goes (AutoSave), and up to when the
    /// state this run starts from had been lived. Set before start().
    var autoSaveTo: (paths: SavePaths, livedUpTo: Date)? {
        didSet { startLead = min(3600, max(0, autoSaveTo?.livedUpTo.timeIntervalSinceNow ?? 0)) }
    }

    private func runLoop() {
        CoreCopy.enter(copy) // This thread is this toy's alone.
        let frameNanos: UInt64 = 1_000_000_000 / 60
        var nextDeadlineNanos = DispatchTime.now().uptimeNanoseconds + frameNanos
        let autoSave = AutoSave()
        var lastMask: UInt8 = 0
        var lastSeq: UInt32 = .max
        var soundFast = false
        var rgba = [UInt8](repeating: 0, count: SmartScreenState.byteCount)
        var skipFades = AppSettings.smartSkipFades
        var tick = 0
        ios_smart_skip_fades(skipFades)

        while true {
            // The Settings switch, picked up within half a second.
            tick += 1
            if tick % 30 == 0, AppSettings.smartSkipFades != skipFades {
                skipFades.toggle()
                ios_smart_skip_fades(skipFades)
            }
            stopLock.lock(); let stop = shouldStop; let wantsFast = fastForward; let wantsSpeed = self.speed; stopLock.unlock()
            if stop { break }

            let mask = input.currentMask()
            if mask != lastMask {
                // B is the physical Home button.
                ios_smart_set_buttons(Int32(mask))
                lastMask = mask
            }
            requestLock.lock()
            let points = pendingPoints; pendingPoints = nil
            let hearts = pendingHearts; pendingHearts = false
            let ownerName = pendingOwnerName; pendingOwnerName = nil
            let cardRequest = pendingCard; pendingCard = nil
            requestLock.unlock()
            if let points { _ = ios_smart_set_points(Int32(points)) }
            if hearts { _ = ios_smart_fill_hearts() }
            petStats.look { ios_smart_pet_stats() }
            if let ownerName { _ = ios_smart_set_owner_name(ownerName) }
            if let cardRequest {
                if let card = cardRequest { Self.insertCard(card) } else { ios_smart_card_eject() }
            }

            if !deliverLinkInput() { break }
            // Connected Tamas step together, one frame per frame.
            let fast = wantsFast && attachedLinkPort == nil
            let speed = attachedLinkPort == nil ? wantsSpeed : 1
            // At most ~12 ms of the 16.7 ms tick, so a slower phone runs
            // the toy a little slower instead of falling behind.
            ios_smart_set_speed(UInt32(speed))
            if audioOutput.isMuted != (speed > 10) { audioOutput.isMuted = speed > 10 }
            liveFramesStepped += UInt64(ios_smart_run_frames(1, 12))
            if fast {
                let extra = UInt64(ios_smart_run_frames(1, 4))
                liveFramesStepped += extra
                fastForwardExtraFrames += extra
            }
            collectLinkOutput()
            if ios_smart_take_call() { onCallDetected?() }
            audioOutput.tick(buttonsDown: mask != 0)
            if fast != soundFast {
                ios_smart_sound_speed(fast ? 2 : 1)
                soundFast = fast
            }
            let wantAudio = audioOutput.isEngineWanted
            if wantAudio != audioCapturing {
                ios_smart_sound_capture(wantAudio)
                audioCapturing = wantAudio
            }

            // Only hand the UI a picture that changed.
            let seq = ios_smart_get_frame_rgba(nil)
            if seq != lastSeq {
                lastSeq = seq
                _ = rgba.withUnsafeMutableBufferPointer { ios_smart_get_frame_rgba($0.baseAddress) }
                let state = SmartScreenState(rgba: rgba, seq: seq)
                let callback = onFrame
                DispatchQueue.main.async { callback?(state) }
            }

            if let (paths, livedUpTo) = autoSaveTo {
                autoSave.tick(linked: attachedLinkPort != nil, paths: paths) {
                    (files: [(Self.saveStateNow(), paths.smartStatePath), (Self.saveGameNow(), paths.smartGamePath)],
                     caughtUpTo: min(livedUpTo.addingTimeInterval(liveSecondsAdvanced),
                                     Date().addingTimeInterval(fastForwardExtraSeconds)))
                }
            }

            let nowNanos = DispatchTime.now().uptimeNanoseconds
            nextDeadlineNanos += frameNanos
            if nextDeadlineNanos > nowNanos {
                Thread.sleep(forTimeInterval: Double(nextDeadlineNanos - nowNanos) / 1_000_000_000)
            } else if nowNanos - nextDeadlineNanos > 250_000_000 {
                nextDeadlineNanos = nowNanos + frameNanos
            }
        }
    }
}

extension SmartEmulatorEngine {
    func touch(_ quarter: Int) { CoreCopy.run(copy) { ios_smart_touch(Int32(quarter)) } }

    /// Time away still being replayed in live play, in seconds.
    var catchUpSecondsLeft: TimeInterval { TimeInterval(CoreCopy.run(copy) { ios_smart_owed_seconds() }) }

    /// Replays the time away with the game's clock running fast (see
    /// ios_smart_compat.c), like the m!x.
    static func catchUp(
        romData: Data,
        gameData: Data?,
        from stateData: Data,
        card: Data? = nil,
        backlogSeconds: TimeInterval,
        wallClockBudget: TimeInterval,
        shouldAbort: (() -> Bool)? = nil,
        lookingAhead: Bool = false,
        onStillCalling: (() -> Void)? = nil,
        watch: CatchUpWatch? = nil,
        onCallDetected: (() -> Void)? = nil
    ) -> (state: Data, game: Data?, advancedSeconds: TimeInterval) {
        guard backlogSeconds >= 1 else { return (stateData, gameData, 0) }
        guard boot(romData: romData, gameData: gameData, stateData: stateData, card: card) else { return (stateData, gameData, 0) }
        defer { ios_smart_stop() }

        let deadline = DispatchTime.now().uptimeNanoseconds + UInt64(max(0, wallClockBudget) * 1_000_000_000)
        let owed = Int64(backlogSeconds)
        ios_smart_catch_up(owed)
        while ios_smart_catching_up() {
            _ = ios_smart_run_frames(60, 0)
            switch ios_smart_take_news() {
            case 2: onCallDetected?()
            case 1: onStillCalling?()
            default: break
            }
            if watch?.look(stage: ios_smart_stage(), at: TimeInterval(owed - ios_smart_owed_seconds())) == true { break }
            if DispatchTime.now().uptimeNanoseconds >= deadline || shouldAbort?() == true { break }
        }
        // Not finished in time: the rest is still owed inside the session
        // and the core keeps replaying it once play starts, in fast motion
        // under "Catching up" (SmartPlayViewModel.catchUpPercent). Only
        // NextCallAlerts, whose copy is thrown away, asks how far it got.
        let advanced = lookingAhead ? owed - ios_smart_owed_seconds() : owed
        guard let state = saveStateNow() else { return (stateData, gameData, 0) }
        return (state, saveGameNow() ?? gameData, TimeInterval(advanced))
    }
}

/// The Smart's motion sensor (Dec 2026), fed from the phone while a Smart
/// page is live and the app is in front (SmartPageView). The phone's motion
/// goes in as it is, so shaking or walking with the phone moves the toy;
/// the game decides what counts. The toy's microphone only ever listened
/// for noise, so it hears the page's Noise button instead of the phone's
/// microphone (no permission needed). Shake does the same while held.
@MainActor
final class SmartSensors {
    static let shared = SmartSensors()

    private var motionToken: UUID?
    /// The core's copy that toy runs on.
    private var copy: Int32 = 0

    func start(copy: Int32) {
        if motionToken != nil {
            guard copy != self.copy else { return }
            stop(copy: self.copy)
        }
        self.copy = copy
        motionToken = DeviceMotionHub.shared.add { motion in
            // What the toy's sensor reads (face up = +1 g on z): the
            // opposite of gravity, plus the phone's own movement.
            let g = motion.gravity, a = motion.userAcceleration
            CoreCopy.run(copy) { ios_smart_motion(Float(-(g.x + a.x)), Float(-(g.y + a.y)), Float(-(g.z + a.z))) }
        }
    }

    /// Nothing if the page of another toy has them by now.
    func stop(copy: Int32) {
        guard copy == self.copy else { return }
        if let motionToken { DeviceMotionHub.shared.remove(motionToken) }
        motionToken = nil
        CoreCopy.run(copy) {
            ios_smart_motion(0, 0, 1)
            ios_smart_shake(false)
            ios_smart_mic_level(0)
        }
    }

    /// The page's Shake and Noise buttons, while held.
    func holdShake(_ on: Bool) { CoreCopy.run(copy) { ios_smart_shake(on) } }
    func holdNoise(_ on: Bool) { CoreCopy.run(copy) { ios_smart_mic_level(on ? 0.7 : 0) } }
}
