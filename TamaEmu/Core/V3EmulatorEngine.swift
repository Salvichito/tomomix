import AVFoundation
import CTamaLib // icon_nav.c, the tap-an-icon shortcut shared with first-gen and T7
import CV3Emu
import Foundation

/// A Connection V3 or Uratama screen: the 32x30 dot matrix (1 =
/// dark) and the 10 icons (0-4 top row, 5-9 bottom row, left to right).
/// `seq` goes up whenever anything changed, so equal screens compare
/// cheaply.
struct V3ScreenState: Equatable {
    var dots: [UInt8]
    var icons: [UInt8]
    var seq: UInt32
    var uratama = false

    static let width = Int(IOS_V3_LCD_WIDTH)
    static let height = Int(IOS_V3_LCD_HEIGHT)
    static let iconCount = Int(IOS_V3_ICONS)
    static let blank = V3ScreenState(
        dots: Array(repeating: 0, count: width * height),
        icons: Array(repeating: 0, count: iconCount),
        seq: 0
    )

    func dot(_ x: Int, _ y: Int) -> Bool { dots[y * Self.width + x] != 0 }

    static func == (a: V3ScreenState, b: V3ScreenState) -> Bool {
        a.uratama == b.uratama && a.seq == b.seq && a.dots == b.dots && a.icons == b.icons
    }
}

/// Driver for the V3Emu core (Connection V3 and Uratama): runs it at a real
/// 60 Hz cadence, forwards button input and plays its buzzer. Same shape
/// as T7EmulatorEngine. The core keeps its memory in C globals, so there
/// is one per process: callers hold this family's EngineGate.
///
/// Saves are two files, as on the real toy: the model-specific EEPROM (the game's
/// own save, what survives a battery change) and the session (CPU, chips,
/// RAM, to resume mid-moment). Most of the time the toy's CPU is stopped
/// between its twice-a-second wake-ups, and the core skips straight over
/// that, so a frame costs very little and time away catches up fast.
final class V3EmulatorEngine {
    let input = InputController()
    /// Which of the core's two copies this toy runs on (CoreCopy).
    let copy: Int32

    /// For the line under the name (Settings > Display > Pet Stats).
    let petStats = PetStatsReader()
    private var thread: Thread?
    private let stopLock = NSLock()
    private var shouldStop = false
    private let stoppedSemaphore = DispatchSemaphore(value: 0)

    private(set) var onFrame: ((V3ScreenState) -> Void)?
    private(set) var onCallDetected: (() -> Void)?
    /// Fired (stepping thread) the first time the game's clock runs, if
    /// `start` was asked to set it then -- see `setClockWhenItStarts`.
    private(set) var onClockSetByApp: (() -> Void)?

    /// Emulated 1/60 s frames the live loop stepped since start(). Written
    /// only by the stepping thread; read only after stop().
    private var liveFramesStepped: UInt64 = 0
    /// Not counting the frames Settings → Speed added: that lead is kept
    /// for good (like Speed on the color devices), so the time away still
    /// counts in full.
    var liveSecondsAdvanced: TimeInterval { Double(liveFramesStepped - speedExtraFrames) / 60 }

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

    /// Settings → Speed (1-60×): that many emulated frames per real
    /// 1/60 s tick, as far as the phone keeps up (see runLoop).
    private var speed = 1
    /// Frames Speed stepped beyond real time. Stepping thread only; read
    /// after stop().
    private var speedExtraFrames: UInt64 = 0

    func setSpeed(_ multiplier: Int) {
        stopLock.lock(); speed = max(1, min(60, multiplier)); stopLock.unlock()
    }

    private let pointsLock = NSLock()
    private var pendingPoints: Int?
    /// Gotchi Points (BCD in RAM: 0-9999 on the Connection V3, 0-99999 on
    /// the Uratama; the core clamps to what the toy keeps). Applied by the
    /// stepping thread between frames. Safe from any thread.
    func setPoints(_ value: Int) {
        pointsLock.lock(); pendingPoints = max(0, min(99999, value)); pointsLock.unlock()
    }
    private var pendingHearts = false
    /// ⋯ "Fill Hearts". Same timing as points.
    func fillHearts() {
        pointsLock.lock(); pendingHearts = true; pointsLock.unlock()
    }

    private var pendingOwnerName: [UInt8]?
    private var pendingPetName: [UInt8]?
    /// Settings → Your Name / Pet's Name (5 codes each), see
    /// OwnerName. Applied between frames, like points. Safe from any thread.
    func setOwnerName(_ codes: [UInt8]) {
        guard codes.count == 5 else { return }
        pointsLock.lock(); pendingOwnerName = codes; pointsLock.unlock()
    }
    func setPetName(_ codes: [UInt8]) {
        guard codes.count == 5 else { return }
        pointsLock.lock(); pendingPetName = codes; pointsLock.unlock()
    }

    private var pendingPassword: String?
    /// Settings → Passwords: the toy goes to its Password menu and types it
    /// (ios_v3_type_password), unless it's connected. Safe from any thread.
    func typePassword(_ digits: String) {
        pointsLock.lock(); pendingPassword = digits; pointsLock.unlock()
    }
    private var eepromSeen: Data?
    /// The game's own save as of the last second; nil just after a start.
    var latestEeprom: Data? { pointsLock.lock(); defer { pointsLock.unlock() }; return eepromSeen }

    /// Tap-an-icon shortcut (icon_nav.c): the stepping thread presses the
    /// buttons until `light` is selected, then opens it. A steps through
    /// icons 0-8 and then none (measured headless 2026-11-28); 9 is the
    /// attention light. Any press of the user's own cancels it.
    func openMenuIcon(light: Int) {
        guard (0..<Self.menuIconCount).contains(light) else { return }
        navLock.lock(); pendingNav = UInt8(light); navLock.unlock()
    }
    static let menuIconCount = 9
    private let navLock = NSLock()
    private var pendingNav: UInt8?
    private var nav = icon_nav_t()

    // MARK: - Connecting to another V3

    /// Set from the main thread (V3PlayViewModel), read once per frame by
    /// the stepping thread, as in T7EmulatorEngine.
    private let linkLock = NSLock()
    private var requestedLinkPort: LinkPort?
    /// Stepping thread only.
    private var attachedLinkPort: LinkPort?
    private static let linkWaitLimitNanos = LinkPort.maxWaitNanos

    /// Wires this Tama's infrared to `port` (nil unplugs it). Takes effect
    /// at the next frame. Safe from any thread, also before start().
    /// The core hands over the bytes the game sent each frame and plays
    /// the other side's back to it; LinkPort keeps the two in step.
    func setLinkPort(_ port: LinkPort?) {
        linkLock.lock(); requestedLinkPort = port; linkLock.unlock()
    }

    /// Before the frame's stepping. False if a stop came while waiting.
    private func deliverLinkInput() -> Bool {
        linkLock.lock(); let requested = requestedLinkPort; linkLock.unlock()
        attachedLinkPort = requested
        guard let port = attachedLinkPort else { return true }
        let started = DispatchTime.now().uptimeNanoseconds
        while true {
            switch port.nextStep() {
            case .run(let data):
                if !data.isEmpty {
                    data.withUnsafeBytes { raw in
                        ios_v3_link_give(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(data.count))
                    }
                }
                return true
            case .wait:
                stopLock.lock(); let stop = shouldStop; stopLock.unlock()
                if stop { return false }
                if DispatchTime.now().uptimeNanoseconds &- started > Self.linkWaitLimitNanos {
                    port.giveUpWaiting()
                    return true
                }
                Thread.sleep(forTimeInterval: 0.002)
            }
        }
    }

    /// After the frame's stepping: what the game sent, if anything.
    private func collectLinkOutput() {
        var bytes = [UInt8](repeating: 0, count: 64)
        let n = Int(ios_v3_link_take(&bytes, 64))
        guard let port = attachedLinkPort else { return }
        port.finishFrame(n > 0 ? Data(bytes[0..<n]) : Data())
    }

    /// The core's own 1 ms sound timeline (ios_v3_compat.c), rendered as a
    /// square wave. toneProvider only says whether anything is playing, so
    /// the audio engine can sleep while the Tama is quiet.
    private lazy var audioOutput = AudioOutput(
        toneProvider: { [copy] in (CoreCopy.run(copy) { ios_v3_sound_busy() }, 0) },
        volumeProvider: { Float(AppSettings.playbackVolume) },
        loudness: VolumeCurve.Trim.v3T18,
        pcmProvider: { [copy] out, count, restarted in
            let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
            if restarted { ios_v3_sound_skip_to(V3EmulatorEngine.audioTargetSamples) }
            _ = ios_v3_sound_pull(out, UInt32(count), V3EmulatorEngine.audioTargetSamples)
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

    init(
        copy: Int32 = 0,
        onFrame: @escaping (V3ScreenState) -> Void,
        onCallDetected: (() -> Void)? = nil,
        onClockSetByApp: (() -> Void)? = nil
    ) {
        self.copy = copy
        self.onFrame = onFrame
        self.onCallDetected = onCallDetected
        self.onClockSetByApp = onClockSetByApp
    }

    /// Stepping thread only: set the clock to the real time (moved by
    /// `clockShift`) as soon as the game starts it (once, then cleared).
    private var setClockWhenItStarts = false
    /// Global Clock's shift for this Tama, for `setClockWhenItStarts`.
    private var clockShift: TimeInterval = 0

    /// romData: the user's 512 KB dump. eepromData: the game's own save;
    /// stateData: the session. With a session, play resumes mid-moment;
    /// with only the EEPROM, the toy starts from it like after a battery
    /// change; with neither, it's a new toy (egg, then the game's setup).
    ///
    /// The game's clock stands until its own setup sets it, so the real
    /// time can't simply be written in at a cold boot as on the other
    /// models: with `setClockWhenItStarts`, it's written the moment the
    /// game starts its clock. `setClockTo` jumps a resumed session's clock
    /// (Sync Clock to Now).
    @discardableResult
    func start(
        romData: Data,
        eepromData: Data?,
        stateData: Data?,
        setClockTo clockTime: Date? = nil,
        setClockWhenItStarts: Bool = false,
        clockShift: TimeInterval = 0
    ) -> Bool {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        guard thread == nil else { return true }
        // Some screens only look at the buttons every so often. Measured
        // headless 2026-11-29 (20 presses each, beep = taken): the home
        // screen takes even 40 ms, but the shop's item list took none
        // under 80 ms, 14/20 at 100 ms and 20/20 from 150 ms, so quick
        // taps there needed several tries. 150 ms is still a tap.
        input.setTiming(minimumHoldMs: 150, minimumGapMs: 25)
        guard Self.boot(romData: romData, eepromData: eepromData, stateData: stateData) else { return false }
        if let clockTime { _ = Self.setClock(clockTime) }
        // Only a clock that stands now: one already running is the
        // player's (some keep a Tama on a deliberate offset).
        self.setClockWhenItStarts = setClockWhenItStarts && !ios_v3_clock_running()
        self.clockShift = clockShift

        // Sound only for live play: catch-up runs without it, faster.
        ios_v3_sound_live(true, UInt32(audioOutput.outputFormat.sampleRate.rounded()))
        audioCapturing = true

        liveFramesStepped = 0
        fastForwardExtraFrames = 0
        if clockTime != nil { startLead = 0 }
        nav = icon_nav_t()
        navLock.lock(); pendingNav = nil; navLock.unlock()
        speedExtraFrames = 0
        audioOutput.isMuted = false
        stopLock.lock(); shouldStop = false; fastForward = false; speed = 1; stopLock.unlock()
        let t = Thread { [weak self] in
            self?.runLoop()
            self?.stoppedSemaphore.signal()
        }
        t.name = "V3EmulatorEngine"
        t.qualityOfService = .userInitiated
        thread = t
        // Before the thread: audioOutput is lazy, see T7EmulatorEngine.
        audioOutput.start()
        t.start()
        return true
    }

    /// Starts the core and loads a save into it. Caller holds the gate.
    fileprivate static func boot(romData: Data, eepromData: Data?, stateData: Data?) -> Bool {
        let started = romData.withUnsafeBytes { raw in
            ios_v3_start(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(romData.count))
        }
        guard started else { return false }
        var resumed = false
        if let stateData {
            resumed = stateData.withUnsafeBytes { raw in
                ios_v3_load_state(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(stateData.count))
            }
        }
        // No session (or one that didn't load): start from the game's own
        // save, if there is one. The session carries its own copy of the
        // EEPROM, so this is only for a battery-change start.
        if !resumed, let eepromData, eepromData.count == Int(ios_v3_eeprom_save(nil, 0)) {
            _ = eepromData.withUnsafeBytes { raw in
                ios_v3_eeprom_load(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(eepromData.count))
            }
        }
        return true
    }

    /// False while the game's clock hasn't been set in its own setup.
    fileprivate static func setClock(_ date: Date) -> Bool {
        let c = Calendar.current.dateComponents([.month, .day, .hour, .minute, .second], from: date)
        return ios_v3_set_time(
            Int32(c.month ?? 1), Int32(c.day ?? 1),
            Int32(c.hour ?? 0), Int32(c.minute ?? 0), Int32(c.second ?? 0)
        )
    }

    /// "Fill Every Heart" (HeartsFill): a saved pet's hearts to full, without
    /// playing it. Nil if nothing was filled. Caller holds the gate.
    static func fillHeartsClosed(romData: Data, eepromData: Data?, state: Data) -> (state: Data, eeprom: Data?)? {
        guard boot(romData: romData, eepromData: eepromData, stateData: state) else { return nil }
        defer { ios_v3_stop() }
        guard ios_v3_fill_hearts(), let state = saveStateNow() else { return nil }
        return (state, saveEepromNow() ?? eepromData)
    }

    /// What a saved Tama's screen was showing, without running it (a
    /// paused Tama, the widget). The caller holds this family's gate.
    static func peekScreen(romData: Data, eepromData: Data?, state: Data) -> V3ScreenState? {
        guard boot(romData: romData, eepromData: eepromData, stateData: state) else { return nil }
        defer { ios_v3_stop() }
        return currentScreen()
    }

    fileprivate static func currentScreen() -> V3ScreenState {
        var dots = [UInt8](repeating: 0, count: V3ScreenState.width * V3ScreenState.height)
        var icons = [UInt8](repeating: 0, count: V3ScreenState.iconCount)
        let seq = dots.withUnsafeMutableBufferPointer { d in
            icons.withUnsafeMutableBufferPointer { i in ios_v3_get_frame(d.baseAddress, i.baseAddress) }
        }
        return V3ScreenState(dots: dots, icons: icons, seq: seq, uratama: ios_v3_uratama_running())
    }

    fileprivate static func saveStateNow() -> Data? {
        let needed = ios_v3_save_state(nil, 0)
        guard needed > 0 else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(needed))
        let written = buffer.withUnsafeMutableBufferPointer { ios_v3_save_state($0.baseAddress, UInt32($0.count)) }
        return written > 0 ? Data(buffer[0..<Int(written)]) : nil
    }

    fileprivate static func saveEepromNow() -> Data? {
        var buffer = [UInt8](repeating: 0, count: Int(ios_v3_eeprom_save(nil, 0)))
        let written = buffer.withUnsafeMutableBufferPointer { ios_v3_eeprom_save($0.baseAddress, UInt32($0.count)) }
        return written > 0 ? Data(buffer[0..<Int(written)]) : nil
    }

    /// Only after stop(), which joins the stepping thread.
    func saveState() -> Data? { CoreCopy.run(copy) { Self.saveStateNow() } }
    func saveEeprom() -> Data? { CoreCopy.run(copy) { Self.saveEepromNow() } }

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
        ios_v3_sound_live(false, 0)
        ios_v3_stop()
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
        var lastAttention: Bool?
        var soundFast = false
        var dots = [UInt8](repeating: 0, count: V3ScreenState.width * V3ScreenState.height)
        var icons = [UInt8](repeating: 0, count: V3ScreenState.iconCount)
        // Kept from the last picture, for the icon shortcut.
        var lights: UInt16 = 0
        // The game clock's seconds at the last once-a-second look.
        var lastClockSecond: Int?

        while true {
            // Never while linked: the two toys step one frame for one frame,
            // and any extra frames made the connection fail.
            let linked = attachedLinkPort != nil
            stopLock.lock(); let stop = shouldStop; let fast = fastForward && !linked; let speed = linked ? 1 : self.speed; stopLock.unlock()
            let tickStart = DispatchTime.now().uptimeNanoseconds
            if stop { break }

            var mask = input.currentMask()
            let emulatedMicros = UInt32(truncatingIfNeeded: liveFramesStepped &* 16_667)
            navLock.lock(); let request = pendingNav; pendingNav = nil; navLock.unlock()
            if let request { icon_nav_start(&nav, request, UInt8(Self.menuIconCount), emulatedMicros) }
            if icon_nav_active(&nav) {
                if mask != 0 {
                    icon_nav_cancel(&nav)
                } else {
                    mask = icon_nav_tick(&nav, emulatedMicros, lights)
                }
            }
            if mask != lastMask {
                // InputController's bits (A=0, B=1, C=2) are the core's.
                ios_v3_set_buttons(Int32(mask))
                lastMask = mask
            }
            pointsLock.lock()
            let points = pendingPoints; pendingPoints = nil
            let hearts = pendingHearts; pendingHearts = false
            let ownerName = pendingOwnerName; pendingOwnerName = nil
            let petName = pendingPetName; pendingPetName = nil
            let password = pendingPassword; pendingPassword = nil
            pointsLock.unlock()
            if let points { ios_v3_set_points(Int32(points)) }
            if hearts { _ = ios_v3_fill_hearts() }
            petStats.look { ios_v3_pet_stats() }
            if let ownerName { ios_v3_set_owner_name(ownerName) }
            if let petName { ios_v3_set_pet_name(petName) }
            if let password, !linked { _ = ios_v3_type_password(password) }

            if !deliverLinkInput() { break }
            ios_v3_run_us(16_667)
            liveFramesStepped += 1
            collectLinkOutput()
            if speed > 1 {
                // Settings → Speed: the extra frames, stopping early once
                // ~10 ms of this 16.7 ms tick is used, so a slower phone
                // simply runs it a bit slower instead of falling behind.
                for _ in 1..<speed {
                    if DispatchTime.now().uptimeNanoseconds - tickStart > 10_000_000 { break }
                    ios_v3_run_us(16_667)
                    liveFramesStepped += 1
                    speedExtraFrames += 1
                }
            } else if fast {
                ios_v3_run_us(16_667)
                liveFramesStepped += 1
                fastForwardExtraFrames += 1
            }
            audioOutput.tick(buttonsDown: mask != 0)
            // Fast-forward keeps its sound: two frames of game per frame
            // of real time, so notes play twice as quick at their pitch.
            // Speed above 2x would only chirp: silent (AudioOutput.isMuted).
            let soundSpeed = speed > 1 ? speed : (fast ? 2 : 1)
            if (soundSpeed > 1) != soundFast {
                ios_v3_sound_speed(soundSpeed > 1 ? 2 : 1)
                soundFast = soundSpeed > 1
            }
            if audioOutput.isMuted != (soundSpeed > 2) { audioOutput.isMuted = soundSpeed > 2 }
            let wantAudio = audioOutput.isEngineWanted
            if wantAudio != audioCapturing {
                ios_v3_sound_capture(wantAudio)
                audioCapturing = wantAudio
            }

            // Once a second is plenty for both: a call stays on for
            // minutes, and the clock is set at most once.
            if liveFramesStepped % 60 == 0 {
                let eeprom = Self.saveEepromNow()
                pointsLock.lock(); eepromSeen = eeprom; pointsLock.unlock()
                let attention = ios_v3_attention()
                if let last = lastAttention, attention, !last { onCallDetected?() }
                lastAttention = attention
                // "Started" = the seconds move. The hour byte alone changes
                // while the player is still on the clock screen (measured
                // 2026-11-28); the seconds only run once it's confirmed.
                if setClockWhenItStarts {
                    var now5: [Int32] = [-1, -1, -1, -1, -1]
                    now5.withUnsafeMutableBufferPointer { ios_v3_get_time($0.baseAddress) }
                    let second = now5[0] >= 0 ? Int(now5[4]) : nil
                    if let second, let last = lastClockSecond, second != last, Self.setClock(Date().addingTimeInterval(clockShift)) {
                        setClockWhenItStarts = false
                        onClockSetByApp?()
                    }
                    lastClockSecond = second
                }
            }

            // Only hand the UI a picture that changed.
            let seq = dots.withUnsafeMutableBufferPointer { d in
                icons.withUnsafeMutableBufferPointer { i in ios_v3_get_frame(d.baseAddress, i.baseAddress) }
            }
            if seq != lastSeq {
                lastSeq = seq
                lights = 0
                for i in 0..<icons.count where icons[i] != 0 { lights |= UInt16(1 << i) }
                let state = V3ScreenState(dots: dots, icons: icons, seq: seq, uratama: ios_v3_uratama_running())
                let callback = onFrame
                DispatchQueue.main.async { callback?(state) }
            }

            if let (paths, livedUpTo) = autoSaveTo {
                autoSave.tick(linked: attachedLinkPort != nil, paths: paths) {
                    (files: [(Self.saveStateNow(), paths.v3StatePath), (Self.saveEepromNow(), paths.v3EepromPath)],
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

extension V3EmulatorEngine {
    /// Advances a saved Tama by up to `backlogSeconds` of emulated time
    /// (time the app was closed) within `wallClockBudget` real seconds.
    /// Same contract as T7EmulatorEngine.catchUp. Cheap: the toy's CPU
    /// sleeps between its wake-ups and the core skips over that.
    static func catchUp(
        romData: Data,
        eepromData: Data?,
        from stateData: Data,
        backlogSeconds: TimeInterval,
        wallClockBudget: TimeInterval,
        shouldAbort: (() -> Bool)? = nil,
        watch: CatchUpWatch? = nil,
        onCallDetected: (() -> Void)? = nil
    ) -> (state: Data, eeprom: Data?, advancedSeconds: TimeInterval) {
        guard backlogSeconds >= 0.5 else { return (stateData, eepromData, 0) }
        guard boot(romData: romData, eepromData: eepromData, stateData: stateData) else { return (stateData, eepromData, 0) }
        defer { ios_v3_stop() }

        let deadline = DispatchTime.now().uptimeNanoseconds + UInt64(max(0, wallClockBudget) * 1_000_000_000)
        // In 0.5 s steps; a leftover fraction stays owed for next time.
        let stepMicros: UInt32 = 500_000
        let steps = Int(backlogSeconds * 2)
        var done = 0
        var lastAttention: Bool?
        var lastSick: Bool?
        while done < steps {
            ios_v3_run_us(stepMicros)
            done += 1
            if onCallDetected != nil {
                let attention = ios_v3_attention()
                let sick = ios_v3_is_sick()
                if let last = lastAttention, let lastSick, (attention && !last) || (sick && !lastSick) { onCallDetected?() }
                lastAttention = attention
                lastSick = sick
                if ios_v3_take_hatched() { onCallDetected?() }
            }
            if watch?.look(stage: ios_v3_stage(), at: Double(done) / 2) == true { break }
            if done % 32 == 0, DispatchTime.now().uptimeNanoseconds >= deadline || shouldAbort?() == true {
                break
            }
        }
        guard let state = saveStateNow() else { return (stateData, eepromData, 0) }
        return (state, saveEepromNow() ?? eepromData, Double(done) / 2)
    }
}
