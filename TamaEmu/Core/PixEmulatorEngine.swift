import AVFoundation
import CPixEmu
import CoreGraphics
import Foundation

/// A Tamagotchi Pix screen: the 128x128 color picture, as RGBX bytes
/// (ios_pix_get_frame_rgba does the per-pixel work in C). `seq` goes up
/// with every new picture, so equal screens compare cheaply.
struct PixScreenState: Equatable {
    var rgba: [UInt8] // 4 bytes per pixel, row-major
    var seq: UInt32

    static let side = Int(IOS_PIX_LCD_SIDE)
    static let byteCount = side * side * 4
    static let blank = PixScreenState(rgba: Array(repeating: 0, count: byteCount), seq: 0)

    static func == (a: PixScreenState, b: PixScreenState) -> Bool { a.seq == b.seq }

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

/// Drives the Tamacube core at 75 Hz via the common 60 Hz host clock.
/// One active instance per process, protected by the Pix EngineGate.
final class PixEmulatorEngine {
    let input = InputController()
    /// Which of the core's two copies this toy runs on (CoreCopy).
    let copy: Int32

    /// For the line under the name (Settings > Display > Pet Stats).
    let petStats = PetStatsReader()
    private var thread: Thread?
    private let stopLock = NSLock()
    private var shouldStop = false
    private let stoppedSemaphore = DispatchSemaphore(value: 0)

    private(set) var onFrame: ((PixScreenState) -> Void)?
    /// The pet started calling. On the stepping thread.
    private(set) var onCallDetected: (() -> Void)?

    /// Emulated 1/60 s frames the live loop stepped since start(). Written
    /// only by the stepping thread; read only after stop().
    private var liveFramesStepped: UInt64 = 0
    var liveSecondsAdvanced: TimeInterval { Double(liveFramesStepped) / 60 }

    var onCamera: ((Bool) -> Void)?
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

    /// Settings → Speed: only the toy's clock runs faster (ios_pix_set_speed);
    /// animations, buttons and sound keep their pace.
    /// The extra time isn't counted in liveSecondsAdvanced: the toy keeps its lead.
    private var speed = 1

    func setSpeed(_ multiplier: Int) {
        stopLock.lock(); speed = max(1, min(600, multiplier)); stopLock.unlock()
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
    /// Settings → Your Name: eight codes and a closing 0 (OwnerName).
    func setOwnerName(_ bytes: [UInt8]) {
        guard bytes.count == 9 else { return }
        requestLock.lock(); pendingOwnerName = bytes; requestLock.unlock()
    }

    // MARK: - Connecting to another one

    /// Set from the main thread (PixPlayViewModel), read once per frame by
    /// the stepping thread, as in T18EmulatorEngine.
    private let linkLock = NSLock()
    private var requestedLinkPort: LinkPort?
    /// Stepping thread only.
    private var attachedLinkPort: LinkPort?
    private var linkEnabledInCore = false
    private var linkBytes = [UInt8](repeating: 0, count: 2048)

    /// Connects this Tama to `port` (nil unplugs it). Takes effect at the
    /// next frame. Safe from any thread, also before start().
    /// The Pix connects by showing a code on its screen for the other one's
    /// camera. The core notices a code on its own screen and hands it over;
    /// the other side's camera then sees it.
    func setLinkPort(_ port: LinkPort?) {
        linkLock.lock(); requestedLinkPort = port; linkLock.unlock()
    }

    /// Before the frame's stepping. False if a stop came while waiting.
    private func deliverLinkInput() -> Bool {
        linkLock.lock(); let requested = requestedLinkPort; linkLock.unlock()
        attachedLinkPort = requested
        if (requested != nil) != linkEnabledInCore {
            linkEnabledInCore = requested != nil
            ios_pix_link_enable(linkEnabledInCore)
        }
        guard let port = attachedLinkPort else { return true }
        let started = DispatchTime.now().uptimeNanoseconds
        while true {
            switch port.nextStep() {
            case .run(let data):
                // Every frame, also with nothing: it tells the core where the frame starts.
                data.withUnsafeBytes { raw in
                    ios_pix_link_give(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(data.count))
                }
                return true
            case .wait:
                stopLock.lock(); let stop = shouldStop; stopLock.unlock()
                if stop { return false }
                if DispatchTime.now().uptimeNanoseconds &- started > LinkPort.maxWaitNanos {
                    port.giveUpWaiting()
                    ios_pix_link_give(nil, 0)
                    return true
                }
                Thread.sleep(forTimeInterval: 0.002)
            }
        }
    }

    /// After the frame's stepping: what the game sent, if anything.
    private func collectLinkOutput() {
        guard let port = attachedLinkPort else { return }
        let n = Int(ios_pix_link_take(&linkBytes, 2048))
        port.finishFrame(Data(linkBytes[0..<n]))
    }

    private lazy var audioOutput = AudioOutput(
        toneProvider: { [copy] in (CoreCopy.run(copy) { ios_pix_sound_busy() }, 0) },
        volumeProvider: { Float(AppSettings.playbackVolume) },
        loudness: VolumeCurve.Trim.v3T18,
        pcmProvider: { [copy] out, count, restarted in
            let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
            if restarted { ios_pix_sound_skip_to(PixEmulatorEngine.audioTargetSamples) }
            _ = ios_pix_sound_pull(out, UInt32(count), PixEmulatorEngine.audioTargetSamples)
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

    init(copy: Int32 = 0, onFrame: @escaping (PixScreenState) -> Void, onCallDetected: (() -> Void)? = nil) {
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
            ios_pix_set_clock(Int64(clockTime.timeIntervalSince1970) + Int64(TimeZone.current.secondsFromGMT(for: clockTime)))
        }

        // Sound only for live play: catch-up runs without it, faster.
        ios_pix_sound_live(true, UInt32(audioOutput.outputFormat.sampleRate.rounded()))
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
        t.name = "PixEmulatorEngine"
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
            ios_pix_start(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(romData.count))
        }
        guard started else { return false }
        var resumed = false
        if let stateData {
            resumed = stateData.withUnsafeBytes { raw in
                ios_pix_load_state(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(stateData.count))
            }
        }
        // No session (or one that didn't load): start from the game's own
        // save, if there is one. The session carries its own copy.
        if !resumed && (gameData != nil || stateData != nil) {
            guard let gameData, gameData.withUnsafeBytes({ raw in
                ios_pix_load_game(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(gameData.count))
            }) else {
                ios_pix_stop()
                return false
            }
        }
        return true
    }

    /// "Fill Every Heart" (HeartsFill): a saved pet's hearts to full, without
    /// playing it. Nil if nothing was filled (an egg, or gone). Caller holds the gate.
    static func fillHeartsClosed(romData: Data, gameData: Data?, state: Data) -> (state: Data, game: Data?, seconds: TimeInterval)? {
        guard boot(romData: romData, gameData: gameData, stateData: state) else { return nil }
        defer { ios_pix_stop() }
        let seconds = ios_pix_fill_hearts_closed()
        guard seconds >= 0, let state = saveStateNow() else { return nil }
        return (state, saveGameNow() ?? gameData, seconds)
    }

    /// What a saved Tama's screen was showing, without running it (a
    /// paused Tama, the widget). The caller holds this family's gate.
    static func peekScreen(romData: Data, gameData: Data?, state: Data) -> PixScreenState? {
        guard boot(romData: romData, gameData: gameData, stateData: state) else { return nil }
        defer { ios_pix_stop() }
        return currentScreen()
    }

    fileprivate static func currentScreen() -> PixScreenState {
        var rgba = [UInt8](repeating: 0, count: PixScreenState.byteCount)
        let seq = rgba.withUnsafeMutableBufferPointer { ios_pix_get_frame_rgba($0.baseAddress) }
        return PixScreenState(rgba: rgba, seq: seq)
    }

    fileprivate static func saveStateNow() -> Data? {
        let needed = ios_pix_save_state(nil, 0)
        guard needed > 0 else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(needed))
        let written = buffer.withUnsafeMutableBufferPointer { ios_pix_save_state($0.baseAddress, UInt32($0.count)) }
        return written > 0 ? Data(buffer[0..<Int(written)]) : nil
    }

    fileprivate static func saveGameNow() -> Data? {
        let needed = ios_pix_save_game(nil, 0)
        guard needed > 0 else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(needed))
        let written = buffer.withUnsafeMutableBufferPointer { ios_pix_save_game($0.baseAddress, UInt32($0.count)) }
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
        ios_pix_sound_live(false, 0)
        ios_pix_stop()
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
        var cameraActive = false
        var lastMask: UInt8 = 0
        var lastSeq: UInt32 = .max
        var soundFast = false
        var rgba = [UInt8](repeating: 0, count: PixScreenState.byteCount)

        while true {
            stopLock.lock(); let stop = shouldStop; let wantsFast = fastForward; let wantsSpeed = self.speed; stopLock.unlock()
            if stop { break }

            let mask = input.currentMask()
            if mask != lastMask {
                // External gamepad and watch buttons use the physical A/B/C bits.
                ios_pix_set_buttons(Int32(mask))
                lastMask = mask
            }
            requestLock.lock()
            let points = pendingPoints; pendingPoints = nil
            let hearts = pendingHearts; pendingHearts = false
            let ownerName = pendingOwnerName; pendingOwnerName = nil
            requestLock.unlock()
            if let points { ios_pix_set_points(Int32(points)) }
            if hearts { ios_pix_fill_hearts() }
            petStats.look { ios_pix_pet_stats() }
            if let ownerName { ios_pix_set_owner_name(ownerName.map(UInt16.init)) }

            if !deliverLinkInput() { break }
            // Connected Tamas step together, one frame per frame.
            let fast = wantsFast && attachedLinkPort == nil
            let speed = attachedLinkPort == nil ? wantsSpeed : 1
            // The bridge tracks fractional steps between the two frame rates.
            ios_pix_set_speed(UInt32(speed))
            liveFramesStepped += UInt64(ios_pix_run_frames(1, 12))
            if fast {
                let extra = UInt64(ios_pix_run_frames(1, 4))
                liveFramesStepped += extra
                fastForwardExtraFrames += extra
            }
            let camera = ios_pix_camera_active()
            if camera != cameraActive {
                cameraActive = camera
                let callback = onCamera
                DispatchQueue.main.async { callback?(camera) }
            }
            collectLinkOutput()
            if ios_pix_take_call() { onCallDetected?() }
            audioOutput.tick(buttonsDown: mask != 0)
            if fast != soundFast {
                ios_pix_sound_speed(fast ? 2 : 1)
                soundFast = fast
            }
            let wantAudio = audioOutput.isEngineWanted
            if wantAudio != audioCapturing {
                ios_pix_sound_capture(wantAudio)
                audioCapturing = wantAudio
            }

            // Only hand the UI a picture that changed.
            let seq = ios_pix_get_frame_rgba(nil)
            if seq != lastSeq {
                lastSeq = seq
                _ = rgba.withUnsafeMutableBufferPointer { ios_pix_get_frame_rgba($0.baseAddress) }
                let state = PixScreenState(rgba: rgba, seq: seq)
                let callback = onFrame
                DispatchQueue.main.async { callback?(state) }
            }

            if let (paths, livedUpTo) = autoSaveTo {
                autoSave.tick(linked: attachedLinkPort != nil, paths: paths) {
                    (files: [(Self.saveStateNow(), paths.pixStatePath), (Self.saveGameNow(), paths.pixGamePath)],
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

extension PixEmulatorEngine {
    func gesture(_ code: Int) { CoreCopy.run(copy) { ios_pix_gesture(Int32(code)) } }
    /// A finger along the pads, 0...1, or nil once it lifts; the pad it's on (0-2).
    @discardableResult
    func touch(_ x: Float?) -> Int? {
        let pad = CoreCopy.run(copy) { ios_pix_touch(x ?? -1) }
        return pad < 0 ? nil : Int(pad)
    }
    func touchAll() { CoreCopy.run(copy) { ios_pix_touch_all() } }
    /// The shutter button, down or up. Held, it opens the toy's camera.
    func shutter(_ down: Bool) { CoreCopy.run(copy) { ios_pix_shutter(down) } }

    /// Skip asleep intervals, running each wake within the caller’s budget.
    static func catchUp(
        romData: Data,
        gameData: Data?,
        from stateData: Data,
        backlogSeconds: TimeInterval,
        wallClockBudget: TimeInterval,
        shouldAbort: (() -> Bool)? = nil,
        onStillCalling: (() -> Void)? = nil,
        watch: CatchUpWatch? = nil,
        onCallDetected: (() -> Void)? = nil
    ) -> (state: Data, game: Data?, advancedSeconds: TimeInterval) {
        guard backlogSeconds >= 1 else { return (stateData, gameData, 0) }
        guard boot(romData: romData, gameData: gameData, stateData: stateData) else { return (stateData, gameData, 0) }
        defer { ios_pix_stop() }

        let deadline = DispatchTime.now().uptimeNanoseconds + UInt64(max(0, wallClockBudget) * 1_000_000_000)
        let owed = UInt32(min(backlogSeconds, 7 * 86400) * 75)
        var advanced: UInt32 = 0
        while advanced < owed && DispatchTime.now().uptimeNanoseconds < deadline && shouldAbort?() != true {
            let step = ios_pix_advance(min(owed - advanced, 750))
            if step == 0 { break }
            advanced += step
            switch ios_pix_take_news() {
            case 2: onCallDetected?()
            case 1: onStillCalling?()
            default: break
            }
            if watch?.look(stage: ios_pix_stage(), at: TimeInterval(advanced) / 75) == true { break }
        }
        guard advanced > 0, let state = saveStateNow() else { return (stateData, gameData, 0) }
        return (state, saveGameNow() ?? gameData, TimeInterval(advanced) / 75)
    }
}
