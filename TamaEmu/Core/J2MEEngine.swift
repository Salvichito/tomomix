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
/// (EngineGate). The game keeps its own time from the real clock, so there
/// is no catch-up: it reads the clock when it starts, like on a phone.
///
/// Buttons: the device's A/B/C are the phone's keys 1/2/3 (the game's own
/// Help: change selection, confirm, cancel); `.tap` and `.k10` are the
/// phone's left and right soft keys.
final class J2MEEngine {
    let input = InputController()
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

    private lazy var audioOutput = AudioOutput(
        toneProvider: { (j2me_sound_busy(), 0) },
        volumeProvider: { Float(AppSettings.playbackVolume) },
        pcmProvider: { out, count, _ in _ = j2me_sound_pull(out, UInt32(count)) }
    )

    var audioFormat: AVAudioFormat { audioOutput.outputFormat }
    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        audioOutput.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }
    func removeRecordingTap() { audioOutput.removeRecordingTap() }

    init(onFrame: @escaping (J2MEScreen) -> Void) { self.onFrame = onFrame }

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
    func start(jar: Data, save: Data?, skipIntro: Bool = false) -> String? {
        guard thread == nil else { return nil }
        self.skipIntro = skipIntro
        layout = skipIntro ? J2MELayout(jar: jar) : .big
        let w = Int32(layout.width), h = Int32(layout.height)
        reachedGame = !skipIntro
        let startMs = Self.nowMs() - (skipIntro ? Self.introHeadStartMs : 0)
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
            return why.isEmpty ? "This game couldn't start." : why
        }
        j2me_sound_config(Int32(audioOutput.outputFormat.sampleRate.rounded()), 1)
        stopLock.lock(); shouldStop = false; stopLock.unlock()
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
            if j2me_tm_skip_intro(Self.nowMs(), gameLanguage()) { reachedGame = true }
            next = DispatchTime.now().uptimeNanoseconds + frameNanos
        }
        while true {
            stopLock.lock(); let stop = shouldStop; stopLock.unlock()
            if stop { break }
            let mask = input.currentMask()
            let changed = mask ^ lastMask
            for b in 0..<5 where changed & (1 << b) != 0 {
                j2me_key(Self.keyCodes[b], mask & (1 << b) != 0)
            }
            lastMask = mask
            j2me_run(Self.nowMs())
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
