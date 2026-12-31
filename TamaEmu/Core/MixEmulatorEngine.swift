import AVFoundation
import CMixEmu
import CoreGraphics
import Foundation

/// A Tamagotchi m!x screen: the 128x128 color picture, as RGBX bytes
/// (ios_mix_get_frame_rgba does the per-pixel work in C). `seq` goes up
/// with every new picture, so equal screens compare cheaply.
struct MixScreenState: Equatable {
    var rgba: [UInt8] // 4 bytes per pixel, row-major
    var seq: UInt32

    static let side = Int(IOS_MIX_LCD_SIDE)
    static let byteCount = side * side * 4
    static let blank = MixScreenState(rgba: Array(repeating: 0, count: byteCount), seq: 0)

    static func == (a: MixScreenState, b: MixScreenState) -> Bool { a.seq == b.seq }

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

/// Driver for the Tamagotchi m!x core (TryTheSauceBoss's tamagotchi-libretro
/// colour core, via MixEmuCore): runs it at a real 60 Hz cadence, forwards
/// button input and plays its sound. Same shape as V3EmulatorEngine. The
/// core keeps its memory in C globals, so there is one per process: callers
/// hold this family's EngineGate.
///
/// Saves are two files, as for the Meets/On: the flash sectors the game
/// rewrote (its own save, what survives a battery change) and the session
/// (CPU, chips, RAM, to resume mid-moment). The m!x keeps its clock by
/// counting its own timer ticks, so time away is replayed by the core
/// (ios_mix_catch_up) rather than by running the whole toy.
final class MixEmulatorEngine {
    let input = InputController()
    /// Which of the core's two copies this toy runs on (CoreCopy).
    let copy: Int32

    /// For the line under the name (Settings > Display > Pet Stats).
    let petStats = PetStatsReader()
    private var thread: Thread?
    private let stopLock = NSLock()
    private var shouldStop = false
    private let stoppedSemaphore = DispatchSemaphore(value: 0)

    private(set) var onFrame: ((MixScreenState) -> Void)?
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

    /// Settings → Speed: only the toy's clock runs faster (ios_mix_set_speed),
    /// up to 60×; animations, buttons and sound keep their pace.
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
    /// Settings → Your Name: eight letter pairs and a closing (0, 0) (OwnerName).
    func setOwnerName(_ bytes: [UInt8]) {
        guard bytes.count == 18 else { return }
        requestLock.lock(); pendingOwnerName = bytes; requestLock.unlock()
    }

    // MARK: - Connecting to another one

    /// Set from the main thread (MixPlayViewModel), read once per frame by
    /// the stepping thread, as in T18EmulatorEngine.
    private let linkLock = NSLock()
    private var requestedLinkPort: LinkPort?
    /// Stepping thread only.
    private var attachedLinkPort: LinkPort?
    private var linkEnabledInCore = false
    private var linkBytes = [UInt8](repeating: 0, count: 2048)

    /// Connects this Tama to `port` (nil unplugs it). Takes effect at the
    /// next frame. Safe from any thread, also before start().
    /// The core hands over the bytes its infrared port sent each frame, with
    /// when in the frame, and gets the other side's the same way.
    func setLinkPort(_ port: LinkPort?) {
        linkLock.lock(); requestedLinkPort = port; linkLock.unlock()
    }

    /// Before the frame's stepping. False if a stop came while waiting.
    private func deliverLinkInput() -> Bool {
        linkLock.lock(); let requested = requestedLinkPort; linkLock.unlock()
        attachedLinkPort = requested
        if (requested != nil) != linkEnabledInCore {
            linkEnabledInCore = requested != nil
            ios_mix_link_enable(linkEnabledInCore)
        }
        guard let port = attachedLinkPort else { return true }
        ios_mix_link_plain(port.bareBytes)
        let started = DispatchTime.now().uptimeNanoseconds
        while true {
            switch port.nextStep() {
            case .run(let data):
                // Every frame, also with nothing: it tells the core where the frame starts.
                data.withUnsafeBytes { raw in
                    ios_mix_link_give(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(data.count))
                }
                return true
            case .wait:
                stopLock.lock(); let stop = shouldStop; stopLock.unlock()
                if stop { return false }
                if DispatchTime.now().uptimeNanoseconds &- started > LinkPort.maxWaitNanos {
                    port.giveUpWaiting()
                    ios_mix_link_give(nil, 0)
                    return true
                }
                Thread.sleep(forTimeInterval: 0.002)
            }
        }
    }

    /// After the frame's stepping: what the game sent, if anything.
    private func collectLinkOutput() {
        guard let port = attachedLinkPort else { return }
        let n = Int(ios_mix_link_take(&linkBytes, 2048))
        port.finishFrame(Data(linkBytes[0..<n]))
    }

    private lazy var audioOutput = AudioOutput(
        toneProvider: { [copy] in (CoreCopy.run(copy) { ios_mix_sound_busy() }, 0) },
        volumeProvider: { Float(AppSettings.playbackVolume) },
        loudness: VolumeCurve.Trim.v3T18,
        pcmProvider: { [copy] out, count, restarted in
            let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
            if restarted { ios_mix_sound_skip_to(MixEmulatorEngine.audioTargetSamples) }
            _ = ios_mix_sound_pull(out, UInt32(count), MixEmulatorEngine.audioTargetSamples)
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

    init(copy: Int32 = 0, onFrame: @escaping (MixScreenState) -> Void, onCallDetected: (() -> Void)? = nil) {
        self.copy = copy
        self.onFrame = onFrame
        self.onCallDetected = onCallDetected
    }

    /// romData: the user's 8 MB flash dump. gameData: the game's own save;
    /// stateData: the session. With a session, play resumes mid-moment;
    /// with only the game save, the toy starts from it like after a battery
    /// change; with neither, it starts from what the dump itself holds.
    @discardableResult
    func start(romData: Data, gameData: Data?, stateData: Data?, setClockTo clockTime: Date? = nil) -> Bool {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        guard thread == nil else { return true }
        guard Self.boot(romData: romData, gameData: gameData, stateData: stateData) else { return false }
        // Its date and time; the pet doesn't age by it.
        if let clockTime {
            ios_mix_set_clock(Int64(clockTime.timeIntervalSince1970) + Int64(TimeZone.current.secondsFromGMT(for: clockTime)))
        }

        // Sound only for live play: catch-up runs without it, faster.
        ios_mix_sound_live(true, UInt32(audioOutput.outputFormat.sampleRate.rounded()))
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
        t.name = "MixEmulatorEngine"
        t.qualityOfService = .userInitiated
        thread = t
        // Before the thread: audioOutput is lazy, see T7EmulatorEngine.
        audioOutput.start()
        t.start()
        return true
    }

    /// Starts the core and loads a save into it. Caller holds the gate.
    fileprivate static func boot(romData: Data, gameData: Data?, stateData: Data?) -> Bool {
        let started = romData.withUnsafeBytes { raw in
            ios_mix_start(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(romData.count))
        }
        guard started else { return false }
        ios_mix_set_wall(Int64(Date().timeIntervalSince1970) + Int64(TimeZone.current.secondsFromGMT()))
        var resumed = false
        if let stateData {
            resumed = stateData.withUnsafeBytes { raw in
                ios_mix_load_state(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(stateData.count))
            }
        }
        // No session (or one that didn't load): start from the game's own
        // save, if there is one. The session carries its own copy.
        if !resumed, let gameData, !gameData.isEmpty {
            _ = gameData.withUnsafeBytes { raw in
                ios_mix_load_game(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(gameData.count))
            }
        }
        return true
    }

    /// "Fill Every Heart" (HeartsFill): a saved pet's hearts to full, without
    /// playing it. Nil if nothing was filled (an egg, or gone). Caller holds the gate.
    /// `behind`: it still has time away to replay, which would empty them again.
    static func fillHeartsClosed(romData: Data, gameData: Data?, state: Data) -> (state: Data, game: Data?, behind: Bool)? {
        guard boot(romData: romData, gameData: gameData, stateData: state) else { return nil }
        defer { ios_mix_stop() }
        guard ios_mix_owed_seconds() < 60 else { return (state, gameData, true) }
        guard ios_mix_fill_hearts(), let state = saveStateNow() else { return nil }
        return (state, saveGameNow() ?? gameData, false)
    }

    /// What a saved Tama's screen was showing, without running it (a
    /// paused Tama, the widget). The caller holds this family's gate.
    static func peekScreen(romData: Data, gameData: Data?, state: Data) -> MixScreenState? {
        guard boot(romData: romData, gameData: gameData, stateData: state) else { return nil }
        defer { ios_mix_stop() }
        // Asleep, its screen is off: wake this throwaway copy, so the
        // picture isn't a black square (as with Meets/On).
        _ = ios_mix_draw_for_peek()
        return currentScreen()
    }

    fileprivate static func currentScreen() -> MixScreenState {
        var rgba = [UInt8](repeating: 0, count: MixScreenState.byteCount)
        let seq = rgba.withUnsafeMutableBufferPointer { ios_mix_get_frame_rgba($0.baseAddress) }
        return MixScreenState(rgba: rgba, seq: seq)
    }

    fileprivate static func saveStateNow() -> Data? {
        let needed = ios_mix_save_state(nil, 0)
        guard needed > 0 else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(needed))
        let written = buffer.withUnsafeMutableBufferPointer { ios_mix_save_state($0.baseAddress, UInt32($0.count)) }
        return written > 0 ? Data(buffer[0..<Int(written)]) : nil
    }

    fileprivate static func saveGameNow() -> Data? {
        let needed = ios_mix_save_game(nil, 0)
        guard needed > 0 else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(needed))
        let written = buffer.withUnsafeMutableBufferPointer { ios_mix_save_game($0.baseAddress, UInt32($0.count)) }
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
        ios_mix_sound_live(false, 0)
        ios_mix_stop()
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
        var rgba = [UInt8](repeating: 0, count: MixScreenState.byteCount)

        while true {
            stopLock.lock(); let stop = shouldStop; let wantsFast = fastForward; let wantsSpeed = self.speed; stopLock.unlock()
            if stop { break }

            let mask = input.currentMask()
            if mask != lastMask {
                // InputController's bits (A=0, B=1, C=2) are the core's.
                ios_mix_set_buttons(Int32(mask))
                lastMask = mask
            }
            requestLock.lock()
            let points = pendingPoints; pendingPoints = nil
            let hearts = pendingHearts; pendingHearts = false
            let ownerName = pendingOwnerName; pendingOwnerName = nil
            requestLock.unlock()
            if let points { _ = ios_mix_set_points(Int32(points)) }
            if hearts { _ = ios_mix_fill_hearts() }
            petStats.look { ios_mix_pet_stats() }
            if let ownerName { _ = ios_mix_set_owner_name(ownerName, UInt32(ownerName.count)) }

            if !deliverLinkInput() { break }
            // Connected Tamas step together, one frame per frame.
            let fast = wantsFast && attachedLinkPort == nil
            let speed = attachedLinkPort == nil ? wantsSpeed : 1
            // At most ~12 ms of the 16.7 ms tick, so a slower phone runs
            // the toy a little slower instead of falling behind.
            ios_mix_set_speed(UInt32(speed))
            liveFramesStepped += UInt64(ios_mix_run_frames(1, 12))
            if fast {
                let extra = UInt64(ios_mix_run_frames(1, 4))
                liveFramesStepped += extra
                fastForwardExtraFrames += extra
            }
            collectLinkOutput()
            if ios_mix_take_call() { onCallDetected?() }
            audioOutput.tick(buttonsDown: mask != 0)
            if fast != soundFast {
                ios_mix_sound_speed(fast ? 2 : 1)
                soundFast = fast
            }
            let wantAudio = audioOutput.isEngineWanted
            if wantAudio != audioCapturing {
                ios_mix_sound_capture(wantAudio)
                audioCapturing = wantAudio
            }

            // Only hand the UI a picture that changed.
            let seq = ios_mix_get_frame_rgba(nil)
            if seq != lastSeq {
                lastSeq = seq
                _ = rgba.withUnsafeMutableBufferPointer { ios_mix_get_frame_rgba($0.baseAddress) }
                let state = MixScreenState(rgba: rgba, seq: seq)
                let callback = onFrame
                DispatchQueue.main.async { callback?(state) }
            }

            if let (paths, livedUpTo) = autoSaveTo {
                autoSave.tick(linked: attachedLinkPort != nil, paths: paths) {
                    (files: [(Self.saveStateNow(), paths.mixStatePath), (Self.saveGameNow(), paths.mixGamePath)],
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

extension MixEmulatorEngine {
    /// Advances a saved Tama by up to `backlogSeconds` of time away within
    /// `wallClockBudget` real seconds. Same contract as
    /// V3EmulatorEngine.catchUp. The core replays the seconds as the m!x's
    /// own clock ticks (capped at 7 days, as in upstream), so this runs
    /// until it says it's done.
    static func catchUp(
        romData: Data,
        gameData: Data?,
        from stateData: Data,
        backlogSeconds: TimeInterval,
        wallClockBudget: TimeInterval,
        shouldAbort: (() -> Bool)? = nil,
        lookingAhead: Bool = false,
        onStillCalling: (() -> Void)? = nil,
        watch: CatchUpWatch? = nil,
        onCallDetected: (() -> Void)? = nil
    ) -> (state: Data, game: Data?, advancedSeconds: TimeInterval) {
        guard backlogSeconds >= 1 else { return (stateData, gameData, 0) }
        guard boot(romData: romData, gameData: gameData, stateData: stateData) else { return (stateData, gameData, 0) }
        defer { ios_mix_stop() }

        let deadline = DispatchTime.now().uptimeNanoseconds + UInt64(max(0, wallClockBudget) * 1_000_000_000)
        let owed = Int64(backlogSeconds)
        ios_mix_catch_up(owed)
        var frames: UInt64 = 0
        while ios_mix_catching_up() {
            frames += UInt64(ios_mix_run_frames(30, 0))
            switch ios_mix_take_news() {
            case 2: onCallDetected?()
            case 1: onStillCalling?()
            default: break
            }
            if watch?.look(stage: ios_mix_stage(), at: TimeInterval(owed - ios_mix_owed_seconds())) == true { break }
            if DispatchTime.now().uptimeNanoseconds >= deadline || shouldAbort?() == true { break }
        }
        // Report only what was replayed, so callers run another pass for
        // the rest (as with Meets) instead of the clock racing in play.
        // (NextCallAlerts, whose copy is thrown away, needs the truth.)
        let advanced = ios_mix_catch_up_end(lookingAhead)
        guard let state = saveStateNow() else { return (stateData, gameData, 0) }
        return (state, saveGameNow() ?? gameData, TimeInterval(advanced))
    }
}
