import AVFoundation
import CJ2ME
import CoreGraphics
import Foundation

/// One picture of a phone game's screen (240x320), and whether the game's
/// virtual device is showing (then only its LCD is shown, square).
struct J2MEScreen {
    static let width = 240, height = 320
    /// The device's LCD inside the phone screen (Tamagotchi Monster).
    static let lcd = CGRect(x: 60, y: 91, width: 123, height: 124)

    let image: CGImage
    let cropped: Bool
    let seq: UInt32

    /// What to show: the LCD alone when the device is up, else everything.
    var shownImage: CGImage { cropped ? (image.cropping(to: Self.lcd) ?? image) : image }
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

    /// Loads the game. Call stop() and save() before letting go of it.
    func start(jar: Data, save: Data?) -> String? {
        guard thread == nil else { return nil }
        input.setTiming(minimumHoldMs: 80, minimumGapMs: 40)
        let ok = jar.withUnsafeBytes { j -> Bool in
            let jp = j.bindMemory(to: UInt8.self).baseAddress
            if let save, !save.isEmpty {
                return save.withUnsafeBytes { s in
                    j2me_start(jp, UInt32(jar.count), Int32(J2MEScreen.width), Int32(J2MEScreen.height),
                               s.bindMemory(to: UInt8.self).baseAddress, UInt32(save.count), Self.nowMs())
                }
            }
            return j2me_start(jp, UInt32(jar.count), Int32(J2MEScreen.width), Int32(J2MEScreen.height), nil, 0, Self.nowMs())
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

    /// The game's own save (its record store). Engine stopped.
    func save() -> Data? {
        let n = j2me_save(nil, 0)
        var buf = [UInt8](repeating: 0, count: Int(n))
        let written = buf.withUnsafeMutableBufferPointer { j2me_save($0.baseAddress, n) }
        return written > 0 ? Data(buf) : nil
    }

    func release() {
        j2me_pause()
        j2me_stop()
    }

    private static let keyCodes: [Int32] = [49, 50, 51, -6, -7]   // 1 2 3, soft L, soft R

    private func runLoop() {
        let frameNanos: UInt64 = 1_000_000_000 / 60
        var next = DispatchTime.now().uptimeNanoseconds + frameNanos
        var lastMask: UInt8 = 0
        var lastSeq: UInt32 = .max
        var px = [UInt32](repeating: 0, count: J2MEScreen.width * J2MEScreen.height)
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
                if let image = Self.makeImage(px) {
                    let screen = J2MEScreen(image: image, cropped: Self.deviceShowing(px), seq: seq)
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

    /// The device's LCD has a pink frame at fixed spots while it's showing.
    static func deviceShowing(_ px: [UInt32]) -> Bool {
        let spots = [(62, 93), (180, 93), (62, 212), (180, 212)]
        let hits = spots.filter { x, y in
            let c = px[y * J2MEScreen.width + x]
            let r = Int(c >> 16 & 255), g = Int(c >> 8 & 255), b = Int(c & 255)
            return r > 200 && g > 150 && b > 160 && r > g + 15
        }
        return hits.count >= 3
    }

    static func makeImage(_ px: [UInt32]) -> CGImage? {
        let data = px.withUnsafeBufferPointer { Data(buffer: $0) }
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        return CGImage(
            width: J2MEScreen.width, height: J2MEScreen.height, bitsPerComponent: 8, bitsPerPixel: 32,
            bytesPerRow: J2MEScreen.width * 4, space: CGColorSpaceCreateDeviceRGB(),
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
