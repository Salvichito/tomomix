import AVFoundation
import CJ2ME
import CoreGraphics
import Foundation

/// The phone screen a game build runs at, and where Tamagotchi Monster's
/// virtual device keeps its LCD in it. Two builds of the game exist: one
/// for 240x320 phones and a Nokia Series 40 one for 128x128 (the core's
/// j2me_tm_layout tells them apart).
struct J2MELayout: Equatable {
    let width: Int, height: Int
    let lcd: CGRect

    static let big = J2MELayout(width: 240, height: 320, lcd: CGRect(x: 60, y: 91, width: 123, height: 124))
    static let small = J2MELayout(width: 128, height: 128, lcd: CGRect(x: 34, y: 34, width: 62, height: 61))

    init(width: Int, height: Int, lcd: CGRect) { self.width = width; self.height = height; self.lcd = lcd }

    /// The layout of this jar's build; the big one for anything unknown.
    init(jar: Data) {
        var v = [Int32](repeating: 0, count: 6)
        let ok = jar.withUnsafeBytes { j in
            j2me_tm_layout(j.bindMemory(to: UInt8.self).baseAddress, UInt32(jar.count), &v)
        }
        self = ok ? J2MELayout(width: Int(v[0]), height: Int(v[1]),
                               lcd: CGRect(x: Int(v[2]), y: Int(v[3]), width: Int(v[4]), height: Int(v[5]))) : .big
    }

    /// The layout a saved picture was taken at, if it's one of ours.
    static func forImage(_ image: CGImage) -> J2MELayout? {
        [big, small].first { $0.width == image.width && $0.height == image.height }
    }

    /// The device's LCD has a pink frame; checked just inside its corners.
    func deviceShowing(_ px: [UInt32]) -> Bool {
        guard px.count == width * height else { return false }
        let x0 = Int(lcd.minX) + 2, x1 = Int(lcd.maxX) - 3, y0 = Int(lcd.minY) + 2, y1 = Int(lcd.maxY) - 3
        let hits = [(x0, y0), (x1, y0), (x0, y1), (x1, y1)].filter { x, y in
            let c = px[y * width + x]
            let r = Int(c >> 16 & 255), g = Int(c >> 8 & 255), b = Int(c & 255)
            return r > 200 && g > 150 && b > 160 && r > g + 15
        }
        return hits.count >= 3
    }
}

/// One picture of a phone game's screen, and whether the game's virtual
/// device is showing (then only its LCD is shown, square).
struct J2MEScreen {
    let image: CGImage
    let cropped: Bool
    let seq: UInt32
    let layout: J2MELayout

    /// What to show: the LCD alone when the device is up, else everything.
    var shownImage: CGImage { cropped ? (image.cropping(to: layout.lcd) ?? image) : image }
}

/// Runs an old-phone Java game (the J2ME core, Packages/J2MECore) on its own
/// 60 Hz thread. The core keeps its state in globals: one game per process
/// (EngineGate). The game keeps its own time from the clock it's handed,
/// so there is no catch-up: it reads the clock when it starts, like on a
/// phone. That clock is the real one, plus however far fast-forward has
/// put it ahead (kept across runs, see start's `clockFloorMs`).
///
/// Buttons: the device's A/B/C are the phone's keys 1/2/3 (the game's own
/// Help: change selection, confirm, cancel); `.tap` and `.k10` are the
/// phone's left and right soft keys.
final class J2MEEngine {
    let input = InputController()
    /// For the line under the name (Settings > Display > Pet Stats).
    let petStats = PetStatsReader()
    private var thread: Thread?
    private let stopLock = NSLock()
    private var shouldStop = false
    private let stopped = DispatchSemaphore(value: 0)
    private(set) var onFrame: ((J2MEScreen) -> Void)?
    /// Tamagotchi Monster: play its start-up screens unseen (see start).
    private var skipIntro = false
    /// The screen size this game build runs at (set by start).
    private(set) var layout = J2MELayout.big
    /// The game got past its start-up screens to the pet this run. Until
    /// then its save isn't trustworthy (it would be written mid-loading),
    /// so close() leaves the one on disk alone. Read after stop().
    private(set) var reachedGame = false
    /// Hold-to-fast-forward: the game's clock runs at 2x (sound too).
    private var fastForward = false
    /// How far the game's clock is ahead of real time. Engine thread only
    /// while running.
    private var clockAheadMs: Int64 = 0

    func setFastForward(_ on: Bool) {
        stopLock.lock(); fastForward = on; stopLock.unlock()
    }

    /// Settings → Speed (1-60×): the game's clock runs that much faster,
    /// so the game itself (it follows its clock) does too. Unlike
    /// fast-forward, the lead it builds is kept for good (`speedOffsetMs`),
    /// like Speed on the color devices: the time away still counts.
    private var speed = 1
    /// The game's clock minus real time, from Speed. Engine thread while
    /// running; read after stop() and saved with the clock.
    private(set) var speedOffsetMs: Int64 = 0

    func setSpeed(_ multiplier: Int) {
        stopLock.lock(); speed = max(1, min(60, multiplier)); stopLock.unlock()
    }

    private var pendingHearts = false
    /// ⋯ "Fill Hearts" (Tamagotchi Monster). Applied by the engine thread
    /// between two steps of the game. Safe from any thread.
    func fillHearts() {
        stopLock.lock(); pendingHearts = true; stopLock.unlock()
    }

    private lazy var audioOutput = AudioOutput(
        toneProvider: { (j2me_sound_busy(), 0) },
        volumeProvider: { Float(AppSettings.playbackVolume) },
        loudness: VolumeCurve.Trim.j2me,
        pcmProvider: { out, count, _ in _ = j2me_sound_pull(out, UInt32(count)) }
    )

    var audioFormat: AVAudioFormat { audioOutput.outputFormat }
    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        audioOutput.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }
    func removeRecordingTap() { audioOutput.removeRecordingTap() }

    /// The game asked the phone to vibrate: how Tamagotchi Monster starts
    /// a call for attention (checked headless). Engine thread.
    private let onCall: (() -> Void)?

    init(onFrame: @escaping (J2MEScreen) -> Void, onCall: (() -> Void)? = nil) {
        self.onFrame = onFrame
        self.onCall = onCall
    }

    /// Background check (BackgroundRefresh) for Tamagotchi Monster: boots
    /// the save at "now", where the game works out the time away itself,
    /// plays the intro unseen, and reads its attention icon. Nothing is
    /// saved, so the next real start does the same catch-up. Returns
    /// whether the pet is calling, which monster it is (0: not hatched;
    /// another one once it grows up) and its screen, or nil if the game
    /// couldn't get to the pet. The caller holds the J2ME EngineGate.
    /// `at`: that moment instead of now (nextCall).
    static func checkAttention(jar: Data, save: Data, clockFloorMs: Int64?, clockOffsetMs: Int64 = 0, at: Date? = nil) -> (calling: Bool, character: Int32, image: CGImage?)? {
        let layout = J2MELayout(jar: jar)
        let now = (at.map { Int64($0.timeIntervalSince1970 * 1000) } ?? nowMs()) + max(0, clockOffsetMs)
        let target = max(now, clockFloorMs ?? now)
        let ok = jar.withUnsafeBytes { j in
            save.withUnsafeBytes { s in
                j2me_start(j.bindMemory(to: UInt8.self).baseAddress, UInt32(jar.count),
                           Int32(layout.width), Int32(layout.height),
                           s.bindMemory(to: UInt8.self).baseAddress, UInt32(save.count),
                           target - introHeadStartMs)
            }
        }
        defer { j2me_stop() }
        // A save is made past the language menu, so it isn't asked again;
        // nothing is saved here anyway.
        guard ok, j2me_tm_skip_intro(target, layout == .big ? 0 : -1) else { return nil }
        var px = [UInt32](repeating: 0, count: layout.width * layout.height)
        px.withUnsafeMutableBufferPointer { _ = j2me_frame($0.baseAddress) }
        return (j2me_tm_attention(), Int32(j2me_tm_character()), makeImage(px, layout: layout))
    }

    /// NextCallAlerts: when Tamagotchi Monster's attention icon next comes
    /// on after `start`. A check takes a few hundredths of a second whatever
    /// the date, so it's asked every five minutes, then narrowed down; an
    /// unanswered call stays lit for longer than that. Nil for `call`: not
    /// before `looked`. Nil altogether if `shouldAbort` stopped it.
    /// `grew`: when it becomes another monster, looked for until `growthEnd`.
    static func nextCall(jar: Data, save: Data, clockFloorMs: Int64?, clockOffsetMs: Int64,
                         after start: Date, until end: Date, growthEnd: Date, wallClockBudget: TimeInterval,
                         shouldAbort: () -> Bool) -> (call: Date?, looked: Date, grew: Date?)? {
        func check(_ date: Date) -> (calling: Bool, character: Int32)? {
            autoreleasepool {
                checkAttention(jar: jar, save: save, clockFloorMs: clockFloorMs, clockOffsetMs: clockOffsetMs, at: date)
                    .map { (calling: $0.calling, character: $0.character) }
            }
        }
        func isCalling(_ date: Date) -> Bool? { check(date)?.calling }
        let deadline = Date().addingTimeInterval(wallClockBudget)
        var looked = start
        guard let first = check(start) else { return nil }
        var was = first.calling
        // One look at the far end tells whether it grows up on the way.
        var grew: Date?
        if first.character > 0, let last = check(growthEnd)?.character, last > 0, last != first.character {
            var before = start, after = growthEnd
            while after.timeIntervalSince(before) > 20 {
                if shouldAbort() { return nil }
                let middle = before.addingTimeInterval(after.timeIntervalSince(before) / 2)
                if check(middle)?.character == first.character { before = middle } else { after = middle }
            }
            grew = after
        }
        while looked < end, Date() < deadline {
            if shouldAbort() { return nil }
            let next = looked.addingTimeInterval(300)
            guard let isOn = isCalling(next) else { break }
            if isOn, !was {
                var before = looked, call = next
                while call.timeIntervalSince(before) > 20 {
                    let middle = before.addingTimeInterval(call.timeIntervalSince(before) / 2)
                    if isCalling(middle) == true { call = middle } else { before = middle }
                }
                return (call, call, grew)
            }
            was = isOn
            looked = next
        }
        return (nil, looked, grew)
    }

    /// "Fill Every Heart" (HeartsFill): starts the saved game at "now", fills
    /// the hearts, plays a second so its icon follows, and closes it as a
    /// phone does, which saves the pet. Nil if nothing was filled (an egg, or
    /// gone). Caller holds the gate.
    static func fillHeartsClosed(jar: Data, save: Data, clockFloorMs: Int64?, clockOffsetMs: Int64)
        -> (save: Data, clockMs: Int64, calling: Bool, image: CGImage?)? {
        let layout = J2MELayout(jar: jar)
        let now = nowMs() + max(0, clockOffsetMs)
        let target = max(now, clockFloorMs ?? now)
        let ok = jar.withUnsafeBytes { j in
            save.withUnsafeBytes { s in
                j2me_start(j.bindMemory(to: UInt8.self).baseAddress, UInt32(jar.count),
                           Int32(layout.width), Int32(layout.height),
                           s.bindMemory(to: UInt8.self).baseAddress, UInt32(save.count),
                           target - introHeadStartMs)
            }
        }
        defer { j2me_stop() }
        guard ok, j2me_tm_skip_intro(target, layout == .big ? 0 : -1), j2me_tm_fill_hearts() else { return nil }
        for _ in 0..<60 { j2me_run(j2me_now() + 16) }
        let calling = j2me_tm_attention()
        var px = [UInt32](repeating: 0, count: layout.width * layout.height)
        px.withUnsafeMutableBufferPointer { _ = j2me_frame($0.baseAddress) }
        j2me_destroy()
        let clockMs = j2me_now()
        let size = j2me_save(nil, 0)
        var buffer = [UInt8](repeating: 0, count: Int(size))
        let written = buffer.withUnsafeMutableBufferPointer { j2me_save($0.baseAddress, size) }
        guard written > 0 else { return nil }
        return (Data(buffer), clockMs, calling, makeImage(px, layout: layout))
    }

    static func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    /// How far back the game's clock starts when its intro is skipped: the
    /// unseen intro takes ~16 s of game time, run in a fraction of a second
    /// so the game catches up to now as it reaches the pet. (Checked
    /// headless: starting the clock before the save's own time changes
    /// nothing but timestamps.)
    private static let introHeadStartMs: Int64 = 40_000

    /// Loads the game. Call stop() and close() before letting go of it.
    /// With `skipIntro` (Tamagotchi Monster), the engine's thread first
    /// plays the language menu, sound prompt, logo, title and loading
    /// screens itself and only shows frames from the pet on.
    /// `clockFloorMs`: the game's clock when it last closed (gameClockMs).
    /// Fast-forward leaves it ahead of real time; the game's clock then
    /// starts there instead of going back, so the time away is shortened
    /// by it, like the other devices' catch-up.
    func start(jar: Data, save: Data?, skipIntro: Bool = false, clockFloorMs: Int64? = nil, clockOffsetMs: Int64 = 0) -> String? {
        guard thread == nil else { return nil }
        self.skipIntro = skipIntro
        layout = skipIntro ? J2MELayout(jar: jar) : .big
        let w = Int32(layout.width), h = Int32(layout.height)
        reachedGame = !skipIntro
        let now = Self.nowMs()
        speedOffsetMs = max(0, clockOffsetMs)
        clockAheadMs = max(0, (clockFloorMs ?? now) - (now + speedOffsetMs))
        let startMs = now + speedOffsetMs + clockAheadMs - (skipIntro ? Self.introHeadStartMs : 0)
        input.setTiming(minimumHoldMs: 80, minimumGapMs: 40)
        let ok = jar.withUnsafeBytes { j -> Bool in
            let jp = j.bindMemory(to: UInt8.self).baseAddress
            if let save, !save.isEmpty {
                return save.withUnsafeBytes { s in
                    j2me_start(jp, UInt32(jar.count), w, h,
                               s.bindMemory(to: UInt8.self).baseAddress, UInt32(save.count), startMs)
                }
            }
            return j2me_start(jp, UInt32(jar.count), w, h, nil, 0, startMs)
        }
        guard ok else {
            let why = String(cString: j2me_error())
            j2me_stop()
            return why.isEmpty ? String(localized: "This game couldn't start.") : why
        }
        j2me_sound_config(Int32(audioOutput.outputFormat.sampleRate.rounded()), 1)
        stopLock.lock(); shouldStop = false; fastForward = false; speed = 1; stopLock.unlock()
        audioOutput.isMuted = false
        let t = Thread { [weak self] in
            self?.runLoop()
            self?.stopped.signal()
        }
        t.name = "J2MEEngine"
        t.qualityOfService = .userInitiated
        thread = t
        audioOutput.start()
        t.start()
        return nil
    }

    func stop() {
        guard thread != nil else { return }
        stopLock.lock(); shouldStop = true; stopLock.unlock()
        thread = nil
        stopped.wait()
        audioOutput.stop()
    }

    /// Closes the game the way a phone does (destroyApp), which is when
    /// Tamagotchi Monster writes its pet to its record store, and returns
    /// that save. Nil if the game never got to the pet this run. Engine
    /// stopped; call release() after.
    func close() -> Data? {
        guard reachedGame else { return nil }
        j2me_destroy()
        return save()
    }

    /// The game's record store as it is. Engine stopped.
    private func save() -> Data? {
        let n = j2me_save(nil, 0)
        var buf = [UInt8](repeating: 0, count: Int(n))
        let written = buf.withUnsafeMutableBufferPointer { j2me_save($0.baseAddress, n) }
        return written > 0 ? Data(buf) : nil
    }

    /// The game's clock (epoch ms) as it stands. Engine stopped, before
    /// release(); save it as the next start's `clockFloorMs`.
    var gameClockMs: Int64 { j2me_now() }

    func release() {
        j2me_stop()
    }

    /// The first language of the phone's own list that the game has
    /// (its menu: English, Español, Français, Deutsch, Italiano). The
    /// small Nokia build is English only and has no menu: -1.
    private func gameLanguage() -> Int32 {
        guard layout == .big else { return -1 }
        let order = ["en", "es", "fr", "de", "it"]
        for id in Locale.preferredLanguages {
            if let i = order.firstIndex(of: String(id.prefix(2))) { return Int32(i) }
        }
        return 0
    }

    private static let keyCodes: [Int32] = [49, 50, 51, -6, -7]   // 1 2 3, soft L, soft R

    private func runLoop() {
        let frameNanos: UInt64 = 1_000_000_000 / 60
        var next = DispatchTime.now().uptimeNanoseconds + frameNanos
        var lastMask: UInt8 = 0
        var lastSeq: UInt32 = .max
        let layout = layout
        var px = [UInt32](repeating: 0, count: layout.width * layout.height)
        if skipIntro {
            // Falls through to ordinary play (screens shown) if it can't.
            if j2me_tm_skip_intro(Self.nowMs() + speedOffsetMs + clockAheadMs, gameLanguage()) { reachedGame = true }
            next = DispatchTime.now().uptimeNanoseconds + frameNanos
        }
        let sampleRate = Int32(audioOutput.outputFormat.sampleRate.rounded())
        var soundSpeed = 1
        var lastTick = DispatchTime.now().uptimeNanoseconds
        // How long the last j2me_run took: Speed only leaps the clock on
        // when the game kept up, so a slow phone runs it slower instead of
        // falling further and further behind.
        var lastRunNanos: UInt64 = 0
        while true {
            stopLock.lock(); let stop = shouldStop; let fast = fastForward; let speed = speed
            let hearts = pendingHearts; pendingHearts = false; stopLock.unlock()
            if stop { break }
            if hearts { _ = j2me_tm_fill_hearts() }
            petStats.look { j2me_tm_pet_stats() }
            // Fast-forward: every real millisecond held puts the game's
            // clock one more ahead (2x). Capped so a frozen thread can't
            // leap the game ahead.
            let tick = DispatchTime.now().uptimeNanoseconds
            let dtMs = Int64(min(tick - lastTick, 250_000_000) / 1_000_000)
            if fast && speed < 2 { clockAheadMs += dtMs }
            if speed > 1 && lastRunNanos < 8_000_000 { speedOffsetMs += dtMs * Int64(speed - 1) }
            lastTick = tick
            let wantSound = speed > 1 ? speed : (fast ? 2 : 1)
            if wantSound != soundSpeed {
                soundSpeed = wantSound
                // Above 2x the game's beeps would only chirp: silent.
                j2me_sound_config(sampleRate, Int32(min(wantSound, 2)))
                audioOutput.isMuted = wantSound > 2
            }
            let mask = input.currentMask()
            let changed = mask ^ lastMask
            for b in 0..<5 where changed & (1 << b) != 0 {
                j2me_key(Self.keyCodes[b], mask & (1 << b) != 0)
            }
            lastMask = mask
            let runStart = DispatchTime.now().uptimeNanoseconds
            j2me_run(Self.nowMs() + speedOffsetMs + clockAheadMs)
            lastRunNanos = DispatchTime.now().uptimeNanoseconds - runStart
            if j2me_take_vibrate() > 0 { onCall?() }
            audioOutput.tick(buttonsDown: mask != 0)
            let seq = j2me_frame(nil)
            if seq != lastSeq {
                lastSeq = seq
                px.withUnsafeMutableBufferPointer { _ = j2me_frame($0.baseAddress) }
                if let image = Self.makeImage(px, layout: layout) {
                    let cropped = layout.deviceShowing(px)
                    if cropped { reachedGame = true }
                    let screen = J2MEScreen(image: image, cropped: cropped, seq: seq, layout: layout)
                    let callback = onFrame
                    DispatchQueue.main.async { callback?(screen) }
                }
            }
            let now = DispatchTime.now().uptimeNanoseconds
            next += frameNanos
            if next > now { Thread.sleep(forTimeInterval: Double(next - now) / 1e9) }
            else if now - next > 250_000_000 { next = now + frameNanos }
        }
    }

    static func makeImage(_ px: [UInt32], layout: J2MELayout) -> CGImage? {
        let data = px.withUnsafeBufferPointer { Data(buffer: $0) }
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        return CGImage(
            width: layout.width, height: layout.height, bitsPerComponent: 8, bitsPerPixel: 32,
            bytesPerRow: layout.width * 4, space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo(rawValue: CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue),
            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent
        )
    }

    /// The MIDlet-Name of a .jar, or nil if it isn't a phone game.
    static func midletName(_ jar: Data) -> String? {
        var buf = [CChar](repeating: 0, count: 256)
        let n = jar.withUnsafeBytes { j in
            j2me_manifest_value(j.bindMemory(to: UInt8.self).baseAddress, UInt32(jar.count), "MIDlet-Name", &buf, 256)
        }
        return n >= 0 ? String(cString: buf) : nil
    }
}
