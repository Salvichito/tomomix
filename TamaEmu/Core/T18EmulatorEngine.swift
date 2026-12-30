import AVFoundation
import CoreGraphics
import CT18Emu
import Foundation

/// A Tamagotchi Meets / On (T18Emu) screen: the 128x128 color picture the
/// game last finished, as RGBX bytes already dimmed by the screen light
/// (ios_t18_get_frame_rgba does the per-pixel work in C). `seq` goes up
/// with every new picture, so equal screens compare cheaply.
struct T18ScreenState: Equatable {
    var rgba: [UInt8] // 4 bytes per pixel, row-major
    var backlight: Int // 0...255; 0 = the toy switched its screen off
    var seq: UInt32
    /// The attention icon is lit: it's calling.
    var attention = false

    static let side = Int(IOS_T18_LCD_WIDTH)
    static let byteCount = side * side * 4
    static let blank = T18ScreenState(rgba: Array(repeating: 0, count: byteCount), backlight: 0, seq: 0)

    static func == (a: T18ScreenState, b: T18ScreenState) -> Bool {
        a.seq == b.seq && a.backlight == b.backlight
    }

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

/// Driver for the T18Emu core (Tamagotchi Meets / On): steps it at a real
/// 60 Hz cadence, forwards button input and plays its buzzer. Same shape
/// as T7EmulatorEngine. The core keeps its memory in C globals, so there
/// is one per process: callers hold this family's EngineGate.
///
/// Unlike the other families, the game writes its own save into its flash
/// (like the real toy), so a save is two files: the written flash sectors
/// (the game's save, what survives a "battery change") and the session
/// (CPU, chip and SRAM, to resume mid-moment).
final class T18EmulatorEngine {
    let input = InputController()
    /// Which of the core's two copies this toy runs on (CoreCopy).
    let copy: Int32

    /// For the line under the name (Settings > Display > Pet Stats).
    let petStats = PetStatsReader()
    private var thread: Thread?
    private let stopLock = NSLock()
    private var shouldStop = false
    private let stoppedSemaphore = DispatchSemaphore(value: 0)

    private(set) var onFrame: ((T18ScreenState) -> Void)?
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

    // MARK: - Work on the running core

    /// Jobs the stepping thread runs between two frames (downloads read and
    /// change the game's save while it plays, as the toy's own DOWNLOAD does).
    private let jobLock = NSLock()
    private var jobs: [() -> Void] = []

    /// Runs `job` on the stepping thread between two frames and waits for
    /// it (a frame or less). False if the engine isn't running or stopped
    /// before getting to it.
    func performBetweenFrames(_ job: @escaping () -> Void) -> Bool {
        guard thread != nil else { return false }
        let done = DispatchSemaphore(value: 0)
        jobLock.lock()
        jobs.append { job(); done.signal() }
        jobLock.unlock()
        return done.wait(timeout: .now() + 3) == .success
    }

    private func runJobs() {
        jobLock.lock()
        let pending = jobs
        jobs.removeAll()
        jobLock.unlock()
        for job in pending { job() }
    }

    // MARK: - MyMeets-style marriage

    /// Called on the main thread when the marriage steps (ios_t18_marry.c,
    /// run inside the core's own stepping) change state or progress.
    var onMarriage: ((_ state: Int32, _ progress: Int32, _ error: Int32) -> Void)?
    private var lastMarriage: (Int32, Int32) = (0, 0)

    /// Starts the steps on the running core. False if the engine isn't
    /// running or a part is missing.
    func beginMarriage(_ spec: ios_t18_mm_spec, from: Int32) -> Bool {
        var spec = spec
        var ok = false
        _ = performBetweenFrames { ok = ios_t18_mm_begin(&spec, from) }
        return ok
    }

    func cancelMarriage() {
        _ = performBetweenFrames { ios_t18_mm_cancel() }
    }

    /// The game's growth stage (4 = adult), or nil if the engine isn't running.
    func tamaStage() -> Int? {
        var stage: Int32 = -1
        guard performBetweenFrames({ stage = ios_t18_mm_tama_stage() }) else { return nil }
        return Int(stage)
    }

    private func reportMarriage() {
        let now = (ios_t18_mm_state(), ios_t18_mm_progress() / 5 * 5)
        guard now != lastMarriage else { return }
        lastMarriage = now
        let error = ios_t18_mm_error()
        let callback = onMarriage
        DispatchQueue.main.async { callback?(now.0, now.1, error) }
    }

    // MARK: - Mixing Meets (the fan site, in the app's browser)

    /// What came of the site's Bluetooth requests (MixingMeetsBrowser).
    /// Delivered on the main thread.
    enum WebBLEEvent {
        case ready(id: Int)
        case written(id: Int)
        case failed(id: Int, message: String)
        case notify([UInt8])
        case module(up: Bool) // the toy's Bluetooth module came up or went down (for the log)
        case lost
    }
    var onWebBLE: ((WebBLEEvent) -> Void)?

    /// Requests from the main thread, picked up once per frame.
    private let webLock = NSLock()
    private var webConnectRequest: Bool?
    private var webReadyRequests: [Int] = []
    private var webWriteRequests: [(id: Int, bytes: [UInt8])] = []
    /// Stepping thread only (and after stop()).
    private var webOn = false
    private var webWaitingReady: [Int] = []
    private var webWrites: [(id: Int, bytes: [UInt8])] = []
    private var webEvents: [WebBLEEvent] = []
    private var webModuleUp = false

    /// The site looks for the toy: the phone side comes up (as MyMeets'
    /// Connect does) and `id` is answered once the toy's module is up
    /// (CONNECTION > APP > VISIT, or GO BACK? YES).
    func webBLEWaitForReady(id: Int) {
        webLock.lock(); webConnectRequest = true; webReadyRequests.append(id); webLock.unlock()
    }

    /// One GATT write from the site (1-60 bytes), answered once the module took it.
    func webBLEWrite(id: Int, bytes: [UInt8]) {
        webLock.lock(); webWriteRequests.append((id, bytes)); webLock.unlock()
    }

    func webBLEDisconnect() {
        webLock.lock()
        webConnectRequest = false
        webReadyRequests.removeAll()
        webWriteRequests.removeAll()
        webLock.unlock()
    }

    /// After the frame's stepping: hands the site's writes to the module (a
    /// write it can't take yet waits for the next frame, in order) and the
    /// module's notifications to the site.
    private func serviceWebBLE() {
        webLock.lock()
        let connect = webConnectRequest; webConnectRequest = nil
        let readies = webReadyRequests; webReadyRequests.removeAll()
        let writes = webWriteRequests; webWriteRequests.removeAll()
        webLock.unlock()
        guard connect != nil || webOn || !readies.isEmpty || !writes.isEmpty else { return }

        var events: [WebBLEEvent] = []
        func failAll(_ message: String) {
            events += webWaitingReady.map { .failed(id: $0, message: message) }
            events += webWrites.map { .failed(id: $0.id, message: message) }
            webWaitingReady.removeAll(); webWrites.removeAll()
        }
        if connect == false, webOn {
            webOn = false
            ios_t18_ble_connect(false)
            failAll("Disconnected.")
        } else if connect == true, !webOn {
            if ios_t18_mm_active() {
                events += readies.map { .failed(id: $0, message: "A MyMeets marriage is in progress on this Tama.") }
            } else {
                webOn = true
                ios_t18_ble_connect(true)
            }
        }
        if webOn {
            webWaitingReady += readies
            webWrites += writes
        } else {
            if connect != true || !ios_t18_mm_active() {
                events += readies.map { .failed(id: $0, message: "Not connected to the Tama.") }
            }
            events += writes.map { .failed(id: $0.id, message: "Not connected to the Tama.") }
        }
        if webOn {
            let up = ios_t18_ble_ready()
            if up != webModuleUp { webModuleUp = up; events.append(.module(up: up)) }
            if !webWaitingReady.isEmpty, ios_t18_ble_ready() {
                events += webWaitingReady.map { .ready(id: $0) }
                webWaitingReady.removeAll()
            }
            var buffer = [UInt8](repeating: 0, count: 64)
            while case let n = Int(ios_t18_ble_take(&buffer, 64)), n > 0 {
                events.append(.notify(Array(buffer[0..<n])))
            }
        }
        events = webEvents + events
        webEvents.removeAll()
        guard !events.isEmpty else { return }
        let callback = onWebBLE
        DispatchQueue.main.async { for event in events { callback?(event) } }
    }

    /// At most one of the site's writes per half frame (~8 ms), in order, as a phone
    /// paces them (MyMeets: 20 bytes every 15 ms). Several at once can be too
    /// quick for the toy. One it can't take yet stays first in line.
    private func deliverOneWebWrite() {
        guard webOn, let first = webWrites.first else { return }
        let taken = first.bytes.withUnsafeBufferPointer { ios_t18_ble_write($0.baseAddress, UInt32($0.count)) }
        guard taken else { return }
        webWrites.removeFirst()
        webEvents.append(.written(id: first.id))
    }

    // MARK: - Connecting to another Meets/On

    /// Set from the main thread (T18PlayViewModel), read once per frame by
    /// the stepping thread, as in V3EmulatorEngine.
    private let linkLock = NSLock()
    private var requestedLinkPort: LinkPort?
    /// Stepping thread only.
    private var attachedLinkPort: LinkPort?
    private var linkEnabledInCore = false
    private static let linkWaitLimitNanos = LinkPort.maxWaitNanos

    /// Wires this Tama's infrared port to `port` (nil unplugs it). Takes
    /// effect at the next frame. Safe from any thread, also before start().
    /// The core hands over the bytes its IrDA port sent each frame and
    /// plays the other side's back at line rate; LinkPort keeps the two
    /// in step: the Meets/On gives up when an answer is more than ~25 ms
    /// late, and LinkPort's one-to-one frame pairing gets every answer to
    /// it the next frame (see LinkPort.window(for:)).
    func setLinkPort(_ port: LinkPort?) {
        linkLock.lock(); requestedLinkPort = port; linkLock.unlock()
    }

    /// Plugs the core in or out, as last asked.
    private func syncLink() {
        linkLock.lock(); let requested = requestedLinkPort; linkLock.unlock()
        attachedLinkPort = requested
        if (requested != nil) != linkEnabledInCore {
            linkEnabledInCore = requested != nil
            ios_t18_link_enable(linkEnabledInCore)
        }
    }

    /// Before the frame's stepping. False if a stop came while waiting.
    private func deliverLinkInput() -> Bool {
        guard let port = attachedLinkPort else { return true }
        let started = DispatchTime.now().uptimeNanoseconds
        while true {
            switch port.nextStep() {
            case .run(let data):
                if !data.isEmpty {
                    data.withUnsafeBytes { raw in
                        ios_t18_link_give(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(data.count))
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
        let sent = takeLinkOutput()
        attachedLinkPort?.finishFrame(sent)
    }

    private func takeLinkOutput() -> Data {
        var bytes = [UInt8](repeating: 0, count: 512)
        let n = Int(ios_t18_link_take(&bytes, 512))
        return n > 0 ? Data(bytes[0..<n]) : Data()
    }

    private let pointsLock = NSLock()
    private var pendingPoints: Int?
    /// Gotchi Points (the game's Param block, +0x20). Applied by the
    /// stepping thread between frames. Safe from any thread.
    func setPoints(_ value: Int) {
        pointsLock.lock(); pendingPoints = max(0, min(65535, value)); pointsLock.unlock()
    }
    private var pendingHearts = false
    /// ⋯ "Fill Hearts". Same timing as points, except that a toy that is
    /// switched off is woken first (see runLoop).
    func fillHearts() {
        pointsLock.lock(); pendingHearts = true; pointsLock.unlock()
    }
    private var pendingClockSpeed: Int?
    /// Settings → Speed (the game clock only, 1-600x). Same timing as
    /// points; set again after every start, since the core doesn't keep it.
    func setClockSpeed(_ value: Int) {
        pointsLock.lock(); pendingClockSpeed = max(1, min(600, value)); pointsLock.unlock()
    }
    private var pendingName: [UInt8]?
    /// Settings → Your Name (OwnerName's 18 bytes). Same timing as points.
    func setOwnerName(_ bytes: [UInt8]) {
        pointsLock.lock(); pendingName = bytes; pointsLock.unlock()
    }

    /// The core's own 1 ms sound timeline (ios_t18_compat.c), rendered as a
    /// square wave: menu beeps are ~32 ms and melody notes ~40 ms, too short
    /// for a per-frame poll. toneProvider only says whether anything is
    /// playing, so the audio engine can sleep while the Tama is quiet.
    private lazy var audioOutput = AudioOutput(
        toneProvider: { [copy] in (CoreCopy.run(copy) { ios_t18_sound_busy() }, 0) },
        volumeProvider: { Float(AppSettings.playbackVolume) },
        loudness: VolumeCurve.Trim.v3T18,
        pcmProvider: { [copy] out, count, restarted in
            let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
            if restarted { ios_t18_sound_skip_to(T18EmulatorEngine.audioTargetSamples) }
            _ = ios_t18_sound_pull(out, UInt32(count), T18EmulatorEngine.audioTargetSamples)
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

    init(copy: Int32 = 0, onFrame: @escaping (T18ScreenState) -> Void, onCallDetected: (() -> Void)? = nil) {
        self.copy = copy
        self.onFrame = onFrame
        self.onCallDetected = onCallDetected
    }

    /// romData: the user's 8 MB Meets/On firmware. flashData: the game's
    /// own save (written sectors); stateData: the session. With no session
    /// the game boots from its flash save, like the toy after a battery
    /// change (CONTINUE / RESET ALL), and the battery clock is set to now.
    /// `setClockTo` jumps a resumed session's clock (Sync Clock to Now).
    @discardableResult
    func start(romData: Data, flashData: Data?, stateData: Data?, setClockTo clockTime: Date? = nil) -> Bool {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        guard thread == nil else { return true }
        guard Self.boot(romData: romData, flashData: flashData, stateData: stateData) else { return false }
        if let clockTime { Self.setClock(clockTime) }

        // Screen stays on while the page is open (the real toy dims and
        // switches off after ~40 s without a press). Live play only: time
        // away is caught up with the toy asleep, which is far cheaper.
        ios_t18_set_keep_awake(true)

        // Sound only for live play: catch-up runs without it, faster.
        ios_t18_sound_live(true, UInt32(audioOutput.outputFormat.sampleRate.rounded()))
        audioCapturing = true

        liveFramesStepped = 0
        fastForwardExtraFrames = 0
        if clockTime != nil { startLead = 0 }
        stopLock.lock(); shouldStop = false; fastForward = false; stopLock.unlock()
        let t = Thread { [weak self] in
            self?.runLoop()
            self?.stoppedSemaphore.signal()
        }
        t.name = "T18EmulatorEngine"
        t.qualityOfService = .userInitiated
        thread = t
        // Before the thread: audioOutput is lazy, see T7EmulatorEngine.
        audioOutput.start()
        t.start()
        return true
    }

    /// Starts the core and loads a save into it. Caller holds the gate.
    fileprivate static func boot(romData: Data, flashData: Data?, stateData: Data?) -> Bool {
        let started = romData.withUnsafeBytes { raw in
            ios_t18_start(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(romData.count))
        }
        guard started else { return false }
        if let flashData {
            _ = flashData.withUnsafeBytes { raw in
                ios_t18_flash_load(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(flashData.count))
            }
        }
        var resumed = false
        if let stateData {
            resumed = stateData.withUnsafeBytes { raw in
                ios_t18_load_state(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(stateData.count))
            }
        }
        // A cold boot: the battery clock is part of the session, so it
        // starts at the real time (the toy's own setup screen still asks).
        if !resumed { setClock(Date()) }
        return true
    }

    fileprivate static func setClock(_ date: Date) {
        let c = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute, .second], from: date)
        ios_t18_set_time(
            Int32(c.year ?? 2026), Int32(c.month ?? 1), Int32(c.day ?? 1),
            Int32(c.hour ?? 0), Int32(c.minute ?? 0), Int32(c.second ?? 0)
        )
    }

    /// "Fill Every Heart" (HeartsFill): a saved pet's hearts to full, without
    /// playing it. Nil if nothing was filled (an egg, or gone). Caller holds the gate.
    static func fillHeartsClosed(romData: Data, flashData: Data?, state: Data) -> (state: Data, flash: Data?, seconds: TimeInterval)? {
        guard boot(romData: romData, flashData: flashData, stateData: state) else { return nil }
        defer { ios_t18_stop() }
        let seconds = ios_t18_fill_hearts_closed()
        guard seconds >= 0, let state = saveStateNow() else { return nil }
        return (state, saveFlashNow() ?? flashData, seconds)
    }

    /// What a saved Tama's screen was showing, without running it (a
    /// paused Tama, the widget). The caller holds this family's gate.
    static func peekScreen(romData: Data, flashData: Data?, state: Data) -> T18ScreenState? {
        guard boot(romData: romData, flashData: flashData, stateData: state) else { return nil }
        defer { ios_t18_stop() }
        // The last picture isn't in the save: let this throwaway copy draw
        // one (woken if it was asleep), so it isn't a black square.
        _ = ios_t18_draw_for_peek()
        return currentScreen()
    }

    fileprivate static func currentScreen() -> T18ScreenState {
        var rgba = [UInt8](repeating: 0, count: T18ScreenState.byteCount)
        let seq = rgba.withUnsafeMutableBufferPointer { ios_t18_get_frame_rgba($0.baseAddress) }
        return T18ScreenState(rgba: rgba, backlight: Int(ios_t18_backlight()), seq: seq, attention: ios_t18_attention())
    }

    fileprivate static func saveStateNow() -> Data? {
        let needed = ios_t18_save_state(nil, 0)
        guard needed > 0 else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(needed))
        let written = buffer.withUnsafeMutableBufferPointer { ios_t18_save_state($0.baseAddress, UInt32($0.count)) }
        return written > 0 ? Data(buffer[0..<Int(written)]) : nil
    }

    fileprivate static func saveFlashNow() -> Data? {
        let needed = ios_t18_flash_save(nil, 0)
        guard needed > 0 else { return nil }
        var buffer = [UInt8](repeating: 0, count: Int(needed))
        let written = buffer.withUnsafeMutableBufferPointer { ios_t18_flash_save($0.baseAddress, UInt32($0.count)) }
        return written > 0 ? Data(buffer[0..<Int(written)]) : nil
    }

    /// Only after stop(), which joins the stepping thread.
    func saveState() -> Data? { CoreCopy.run(copy) { Self.saveStateNow() } }
    func saveFlash() -> Data? { CoreCopy.run(copy) { Self.saveFlashNow() } }

    func stop() {
        guard thread != nil else { return }
        stopLock.lock(); shouldStop = true; stopLock.unlock()
        thread = nil
        stoppedSemaphore.wait()
        audioOutput.stop()
        if webOn {
            webOn = false
            let callback = onWebBLE
            DispatchQueue.main.async { callback?(.lost) }
        }
        // Not shut down here: saving still needs the core. Call release().
    }

    /// Shuts the core down. Call after stop() and after saving.
    func release() {
        let before = CoreCopy.enter(copy); defer { CoreCopy.enter(before) }
        ios_t18_sound_live(false, 0)
        ios_t18_stop()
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
        var lastBacklight = -1
        var lastAttention: Bool?
        var rgba = [UInt8](repeating: 0, count: T18ScreenState.byteCount)
        // Wake-up taps: a toy that was asleep when the page opened (usual
        // after time away) gets one short C, 0.6 s in, as Paramix and the
        // Android T18Emu do. If it ever switches off anyway during play,
        // it's woken the same way, at most once a minute.
        var wakeTapUntil: UInt64 = 0
        var nextWakeAllowed: UInt64 = 36
        var offSince: UInt64?
        // "Fill Hearts" asked for. A toy that is off reloads the pet from
        // its flash ~0.2 s after it wakes, over anything written before,
        // so the fill waits until it has been on for half a second.
        var wantsHearts = false
        var framesOn = 0
        // Quick reactions: the game runs its chip at a quarter of its top
        // speed, so the real toy takes 0.5-0.8 s to answer a press. From
        // each press until 1.5 s after the last one, the CPU runs 4x
        // (~0.2 s per press, measured); timers, the clock and animations
        // keep their pace. Off the rest of the time: an animated screen
        // costs up to ~4x the CPU while it is on.
        var soundFast = false
        var boostUntil: UInt64 = 0
        var boosted = false

        // Quick connections (QuickRun): these go back with the toy.
        struct Pace {
            var lastMask: UInt8, wakeTapUntil: UInt64, nextWakeAllowed: UInt64, offSince: UInt64?
            var framesOn: Int, boostUntil: UInt64, boosted: Bool, stepped: UInt64, lastAttention: Bool?
        }
        var paces = [Pace?](repeating: nil, count: QuickRun.slots)
        let quick = QuickRun(.init(
            size: Int(ios_t18_copy_size()),
            save: { [unowned self] slot, to, frame, settled in
                paces[slot] = Pace(lastMask: lastMask, wakeTapUntil: wakeTapUntil, nextWakeAllowed: nextWakeAllowed, offSince: offSince,
                                   framesOn: framesOn, boostUntil: boostUntil, boosted: boosted, stepped: liveFramesStepped, lastAttention: lastAttention)
                ios_t18_copy_save(to, frame, settled)
            },
            load: { [unowned self] slot, from, frame in
                if let pace = paces[slot] {
                    lastMask = pace.lastMask; wakeTapUntil = pace.wakeTapUntil; nextWakeAllowed = pace.nextWakeAllowed; offSince = pace.offSince
                    framesOn = pace.framesOn; boostUntil = pace.boostUntil; boosted = pace.boosted
                    liveFramesStepped = pace.stepped; lastAttention = pace.lastAttention
                }
                ios_t18_copy_load(from, frame)
            },
            end: { ios_t18_copy_end() }
        ))

        /// Before 1/60 s of the toy's time: the buttons, and what was asked for.
        func prepareFrame(_ held: UInt8) {
            var mask = held
            if mask == 0, liveFramesStepped >= nextWakeAllowed, !ios_t18_power() {
                if let since = offSince, liveFramesStepped - since >= 30 || liveFramesStepped < 60 {
                    wakeTapUntil = liveFramesStepped + 6 // 0.1 s press
                    nextWakeAllowed = liveFramesStepped + 3600
                    offSince = nil
                } else if offSince == nil {
                    offSince = liveFramesStepped
                }
            } else if ios_t18_power() {
                offSince = nil
            }
            framesOn = ios_t18_power() ? framesOn + 1 : 0
            if wantsHearts, mask == 0, framesOn == 0, liveFramesStepped >= wakeTapUntil + 60 {
                wakeTapUntil = liveFramesStepped + 6
            }
            if mask == 0, liveFramesStepped < wakeTapUntil { mask = 1 << 2 } // C
            if mask != 0 { boostUntil = liveFramesStepped + 90 }
            let wantBoost = liveFramesStepped < boostUntil
            if wantBoost != boosted {
                ios_t18_set_cpu_boost(wantBoost ? 4 : 1)
                boosted = wantBoost
            }
            if mask != lastMask {
                // InputController's bits (A=0, B=1, C=2) are the core's.
                ios_t18_set_buttons(Int32(mask))
                lastMask = mask
            }
            // In a quick connection this frame may be taken back, and what
            // was asked for with it: later.
            if quick.isTalking { return }
            pointsLock.lock()
            let points = pendingPoints; pendingPoints = nil
            if pendingHearts { wantsHearts = true; pendingHearts = false }
            let name = pendingName; pendingName = nil
            let clockSpeed = pendingClockSpeed; pendingClockSpeed = nil
            pointsLock.unlock()
            if let clockSpeed { ios_t18_set_clock_mult(Int32(clockSpeed)) }
            if let points { _ = ios_t18_set_points(Int32(points)) }
            if wantsHearts, framesOn >= 30 {
                _ = ios_t18_fill_hearts()
                wantsHearts = false
            }
            if framesOn >= 30 { petStats.look { ios_t18_pet_stats() } }
            if let name { _ = name.withUnsafeBufferPointer { ios_t18_set_owner_name($0.baseAddress, UInt32($0.count)) } }
        }

        /// After it: a call. Twice a second is plenty (it stays on for minutes).
        func checkAttention() {
            guard liveFramesStepped % 30 == 0 else { return }
            let attention = ios_t18_attention()
            if let last = lastAttention, attention, !last { onCallDetected?() }
            lastAttention = attention
        }

        func isStopping() -> Bool {
            stopLock.lock(); defer { stopLock.unlock() }
            return shouldStop
        }

        while !isStopping() {
            stopLock.lock(); let fast = fastForward; stopLock.unlock()
            let held = input.currentMask()
            var quiet = false
            runJobs()
            syncLink()
            if let port = attachedLinkPort, port.isQuick {
                let before = liveFramesStepped
                let went = quick.step(port, buttons: held, stop: isStopping) { buttons, heard, isQuiet, _ in
                    quiet = isQuiet
                    prepareFrame(buttons)
                    if !heard.isEmpty { ios_t18_link_give(heard.baseAddress, UInt32(heard.count)) }
                    ios_t18_run_us(16_667)
                    liveFramesStepped += 1
                    checkAttention()
                    return takeLinkOutput()
                }
                if !went { break }
                // Lived ahead of the clock: not to be caught up on later.
                if liveFramesStepped > before + 1 { fastForwardExtraFrames += liveFramesStepped - before - 1 }
            } else {
                quick.end()
                prepareFrame(held)
                if !deliverLinkInput() { break }
                if webOn {
                    deliverOneWebWrite()
                    ios_t18_run_us(8_333)
                    deliverOneWebWrite()
                    ios_t18_run_us(8_334)
                } else {
                    ios_t18_run_us(16_667)
                }
                liveFramesStepped += 1
                if fast && attachedLinkPort == nil {
                    ios_t18_run_us(16_667)
                    liveFramesStepped += 1
                    fastForwardExtraFrames += 1
                }
                collectLinkOutput()
                checkAttention()
            }
            serviceWebBLE()
            reportMarriage()
            audioOutput.tick(buttonsDown: lastMask != 0)
            // Fast-forward keeps its sound: two frames of game per frame
            // of real time, so notes play twice as quick at their pitch.
            if fast != soundFast {
                ios_t18_sound_speed(fast ? 2 : 1)
                soundFast = fast
            }
            let wantAudio = audioOutput.isEngineWanted && !quiet
            if wantAudio != audioCapturing {
                ios_t18_sound_capture(wantAudio)
                audioCapturing = wantAudio
            }

            // Only hand the UI a new picture, or a change of light.
            let seq = ios_t18_get_frame(nil)
            let backlight = Int(ios_t18_backlight())
            if !quick.isUnsure, seq != lastSeq || backlight != lastBacklight {
                lastSeq = seq
                lastBacklight = backlight
                _ = rgba.withUnsafeMutableBufferPointer { ios_t18_get_frame_rgba($0.baseAddress) }
                let state = T18ScreenState(rgba: rgba, backlight: backlight, seq: seq, attention: ios_t18_attention())
                let callback = onFrame
                DispatchQueue.main.async { callback?(state) }
            }

            if let (paths, livedUpTo) = autoSaveTo {
                autoSave.tick(linked: attachedLinkPort != nil, paths: paths) {
                    (files: [(Self.saveStateNow(), paths.t18StatePath), (Self.saveFlashNow(), paths.t18FlashPath)],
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
        quick.end()
    }
}

extension T18EmulatorEngine {
    /// For a Tama that isn't running (paused): loads its save into a
    /// throwaway core, runs `body` on it, and hands back the save as it is
    /// afterwards. The game doesn't run a single step. Caller holds the gate.
    static func editSavedGame<T>(
        romData: Data, flashData: Data?, stateData: Data?, _ body: () -> T
    ) -> (result: T, flash: Data?, state: Data?)? {
        guard boot(romData: romData, flashData: flashData, stateData: stateData) else { return nil }
        let result = body()
        let flash = saveFlashNow()
        let state = stateData == nil ? nil : saveStateNow()
        ios_t18_stop()
        return (result, flash, state)
    }

    /// The save as it is right now, read on the stepping thread.
    func currentSave() -> (flash: Data?, state: Data?)? {
        var out: (Data?, Data?)?
        let ran = performBetweenFrames { out = (Self.saveFlashNow(), Self.saveStateNow()) }
        return ran ? out : nil
    }

    /// Advances a saved Tama by up to `backlogSeconds` of emulated time
    /// (time the app was closed) within `wallClockBudget` real seconds.
    /// Same contract as T7EmulatorEngine.catchUp. Cheap while the toy has
    /// switched itself off (most of the time away): the core then only
    /// wakes for the game's once-a-minute alarm.
    static func catchUp(
        romData: Data,
        flashData: Data?,
        from stateData: Data,
        backlogSeconds: TimeInterval,
        wallClockBudget: TimeInterval,
        shouldAbort: (() -> Bool)? = nil,
        watch: CatchUpWatch? = nil,
        onCallDetected: (() -> Void)? = nil
    ) -> (state: Data, flash: Data?, advancedSeconds: TimeInterval) {
        guard backlogSeconds >= 0.1 else { return (stateData, flashData, 0) }
        guard boot(romData: romData, flashData: flashData, stateData: stateData) else { return (stateData, flashData, 0) }
        defer { ios_t18_stop() }

        let deadline = DispatchTime.now().uptimeNanoseconds + UInt64(max(0, wallClockBudget) * 1_000_000_000)
        // In 0.5 s steps; a leftover fraction stays owed for next time.
        let stepMicros: UInt32 = 500_000
        let steps = Int(backlogSeconds * 2)
        var done = 0
        while done < steps {
            if ios_t18_run_calls(stepMicros) { onCallDetected?() }
            done += 1
            if watch?.look(stage: ios_t18_stage(), at: Double(done) / 2) == true { break }
            if done % 8 == 0, DispatchTime.now().uptimeNanoseconds >= deadline || shouldAbort?() == true {
                break
            }
        }
        guard let state = saveStateNow() else { return (stateData, flashData, 0) }
        return (state, saveFlashNow() ?? flashData, Double(done) / 2)
    }

    /// Plays a throwaway copy of a save ahead, untouched, to the first call
    /// at least `from` seconds after it (NextCallAlerts). `call` is nil if
    /// none came within `maxSeconds` or before the budget ran out; `looked`
    /// says how far it got. `grew`: when it first grows up, looked for up to
    /// `enough` seconds after `from` once a call is found. Nil if stopped early or the save didn't load.
    /// Caller holds the gate.
    static func nextCall(
        romData: Data, flashData: Data?, stateData: Data,
        from: TimeInterval, maxSeconds: TimeInterval, enough: TimeInterval, wallClockBudget: TimeInterval,
        shouldAbort: @escaping () -> Bool
    ) -> (call: TimeInterval?, looked: TimeInterval, grew: TimeInterval?)? {
        guard boot(romData: romData, flashData: flashData, stateData: stateData) else { return nil }
        defer { ios_t18_stop() }
        final class Stop {
            let asked: () -> Bool
            var stopped = false
            init(_ asked: @escaping () -> Bool) { self.asked = asked }
        }
        let stop = Stop(shouldAbort)
        var looked = 0.0
        var grew = -1.0
        let call = withExtendedLifetime(stop) {
            ios_t18_next_call(from, maxSeconds, from + enough, wallClockBudget, { context in
                guard let context else { return false }
                let stop = Unmanaged<Stop>.fromOpaque(context).takeUnretainedValue()
                stop.stopped = stop.asked()
                return stop.stopped
            }, Unmanaged.passUnretained(stop).toOpaque(), &looked, &grew)
        }
        return stop.stopped ? nil : (call >= 0 ? call : nil, looked, grew >= 0 ? grew : nil)
    }
}
