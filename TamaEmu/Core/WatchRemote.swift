import CoreGraphics
import Foundation
import ImageIO
import UIKit
import UniformTypeIdentifiers
import WatchConnectivity
import os

/// A page the Apple Watch can mirror: its screen as a picture and its
/// three buttons. Every kind of Tama page conforms (see the extensions at
/// the bottom), so the watch never needs to know which core is behind it.
@MainActor
protocol WatchMirrorable: AnyObject {
    var watchTitle: String { get }
    /// The screen right now, or nil if there's nothing to show yet.
    func watchFrame() -> CGImage?
    /// Equal for two moments that show the same picture, so WatchRemote
    /// can look for a change often without drawing anything. nil for a
    /// page that can't tell without drawing.
    var watchFrameKey: (any Equatable)? { get }
    /// Still catching up on time spent away (the watch says "Waking…").
    var watchIsLoading: Bool { get }
    func watchPress(_ button: InputController.Button)
    func watchRelease(_ button: InputController.Button)

    /// What the watch shows to play it with.
    var watchControls: WatchControls { get }
    /// The finger came onto this pad (from 1), or lifted (0).
    func watchTouch(_ pad: Int)
    func watchShutter(_ down: Bool)
    /// A, B and C at once.
    func watchPressAll()
    /// Paused by the player (the watch says so, and a tap there resumes).
    var watchIsPaused: Bool { get }
    func watchResume()
}

/// The watch app compares the raw values.
enum WatchControls: String {
    /// Three buttons.
    case abc
    /// The screen is four touch pads (1-4, a quarter each); one button.
    case smart
    /// Three touch pads in a row (1-3) that also take slides; a shutter.
    case pix
}

extension WatchMirrorable {
    var watchControls: WatchControls { .abc }
    func watchTouch(_ pad: Int) {}
    func watchShutter(_ down: Bool) {}
    func watchPressAll() {}
    var watchIsPaused: Bool { false }
    func watchResume() {}
}

/// The phone half of the watch remote. The Tama keeps running here, on the
/// phone; the watch app only shows its screen and sends A/B/C presses back.
///
/// The phone can stay locked in a pocket. When the watch app opens it says
/// hello, which wakes this app in the background (WatchConnectivity allows
/// that). The on-screen Tama then starts silently, catching up first like it
/// does on any resume, and its screen is streamed to the watch. The watch
/// pings every few seconds while it's open; each ping asks iOS for a little
/// more background time. When the watch says bye, goes quiet, or iOS ends
/// the background time, the Tama saves and stops, like leaving the app.
///
/// Battery: nothing runs unless the watch app is open on a raised wrist
/// (see feedback: no all-day background keepalive). How long iOS lets
/// this go on is up to iOS; it has not been measured on a real phone.
///
/// Messages (plain property-list dictionaries, both ways):
///   watch → phone  ["t": "hello" | "ping", "d": id?]  reply: status
///                  (d: a Tama whose notification was tapped on the watch;
///                  the phone switches to it first)
///                  "go": 1 | -1 with a hello: the watch was swiped (or its
///                  crown turned), switch to the next/previous page first
///                  "idle": true with a ping: no finger is on the pads
///                  ["t": "bye"]
///                  ["t": "down" | "up", "b": 0-2]
///                  ["t": "touch", "p": [Int], "s": [Double]]  the pads the
///                  finger went over (0: lifted), and the seconds between
///                  each and the one before
///                  ["t": "shutter", "on": Bool]
///                  ["t": "all"]  A, B and C at once
///                  ["t": "resume"]
///   phone → watch  ["live": Bool, "loading": Bool, "paused": Bool, "name": String,
///                   "controls": WatchControls, "img": PNG Data?]
@MainActor
final class WatchRemote: NSObject {
    static let shared = WatchRemote()
    nonisolated static let log = Logger(subsystem: "com.fluorescente.TamaEmu", category: "WatchRemote")

    /// How often the screen is checked for a change. The screens are pixel
    /// art that changes a few times a second; only changed frames are drawn
    /// and sent, so checking often costs little and a change (what a button
    /// press did, above all) leaves at once.
    private static let frameInterval: TimeInterval = 1.0 / 20.0
    /// Pages without a watchFrameKey are drawn to find out: less often.
    private static let keylessInterval: TimeInterval = 1.0 / 6.0
    /// Drawn again this often even with the same key, for what a key
    /// doesn't cover (a screen setting changed, say).
    private static let recheckInterval: TimeInterval = 1
    /// No word from the watch for this long while the phone is in the
    /// background: assume it's gone. The watch pings every 3 s, but in the
    /// Simulator the pings reached a backgrounded phone in bursts with
    /// ~20 s gaps; a shorter limit stopped and restarted the Tama (with a
    /// catch-up each time) for no reason. A closed watch app says "bye".
    private static let watchTimeout: TimeInterval = 30

    /// Read by the engines' sound output on their audio threads: true
    /// while a Tama is running in the background for the watch, so the
    /// phone in a pocket stays silent.
    nonisolated(unsafe) static var silenced = false

    private var session: WCSession?
    private weak var current: WatchMirrorable?
    private var timer: Timer?
    private var lastSentPNG: Data?
    /// The key and time of the last picture drawn, sent or not.
    private var lastDrawnKey: (any Equatable)?
    private var lastDrawn = Date.distantPast
    private var appActive = false
    /// Buttons the watch is holding down, released if the watch goes away
    /// mid-press (so a lost "up" can't leave a button stuck).
    private var held: Set<InputController.Button> = []
    /// The same for the pads and the shutter.
    private var touching = false
    private var shutterDown = false
    /// Pads the watch's finger went over, not passed on yet. Messages arrive
    /// unevenly, so they are played back with the finger's own timing: a
    /// quick stroke that arrives all at once still visits every pad.
    private var contacts: [(pad: Int, gap: TimeInterval)] = []
    private var contactPlayer: Task<Void, Never>?
    private var lastContact = Date.distantPast

    /// Background play for the watch: when we last heard from it, and the
    /// iOS background-time grant that keeps this app awake meanwhile.
    private var lastWatchContact: Date?
    private var backgroundTask: UIBackgroundTaskIdentifier = .invalid
    private var watchdog: Timer?

    /// True while the watch app is open and talking to us.
    var isServingWatch: Bool {
        guard let lastWatchContact else { return false }
        return Date().timeIntervalSince(lastWatchContact) < Self.watchTimeout
    }

    /// Call once at launch (also when iOS launches the app in the
    /// background because the watch said hello).
    func start() {
        guard session == nil, WCSession.isSupported() else { return }
        let s = WCSession.default
        s.delegate = self
        s.activate()
        session = s
        appActive = UIApplication.shared.applicationState == .active
        let nc = NotificationCenter.default
        nc.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { WatchRemote.shared.setAppActive(true) }
        }
        nc.addObserver(forName: UIApplication.willResignActiveNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { WatchRemote.shared.setAppActive(false) }
        }
        nc.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { WatchRemote.shared.updateSilence() }
        }
    }

    /// A page came on screen (GalleryViewModel.pageDidAppear).
    func show(_ page: WatchMirrorable) {
        current = page
        forgetSent()
        refresh()
    }

    /// A page left the screen. Leaves the watch its last picture.
    func hide(_ page: WatchMirrorable) {
        guard current === page else { return }
        releaseHeld()
        saveContext(from: page)
        current = nil
        sendStatus()
        refresh()
    }

    private func setAppActive(_ active: Bool) {
        appActive = active
        if active {
            // Opened on the phone: the gallery's own lifecycle owns the
            // Tama again. Keep streaming if the watch is still open.
            endBackgroundTask()
        } else if isServingWatch {
            // Locked or left while the watch is open: carry on in the
            // background (TamaGalleryView skips its usual stop for this).
            beginBackgroundTask()
        } else {
            releaseHeld()
            if let current { saveContext(from: current) }
        }
        updateSilence()
        forgetSent()
        refresh()
    }

    private func updateSilence() {
        Self.silenced = UIApplication.shared.applicationState == .background && current != nil
    }

    private var isLive: Bool { current != nil && (appActive || isServingWatch) }

    /// Starts or stops the frame timer to match whether anyone is watching.
    private func refresh() {
        let shouldRun = isLive && session?.activationState == .activated && session?.isReachable == true
        if shouldRun, timer == nil {
            let t = Timer(timeInterval: Self.frameInterval, repeats: true) { _ in
                MainActor.assumeIsolated { WatchRemote.shared.tick() }
            }
            RunLoop.main.add(t, forMode: .common)
            timer = t
            tick()
        } else if !shouldRun, let t = timer {
            t.invalidate()
            timer = nil
            framesInFlight.removeAll()
            releaseHeld()
        }
    }

    /// Whether the page is still catching up on time spent away.
    private var isLoading: Bool { current?.watchIsLoading ?? false }
    private var lastSentLoading = false
    private var isPaused: Bool { current?.watchIsPaused ?? false }
    private var lastSentPaused = false

    /// Pictures on their way to the watch: when each was sent, until the
    /// watch confirms it. Kept to a few: sending every changed frame let
    /// them queue up faster than the link delivers (seconds of lag that
    /// kept growing), so frames that changed meanwhile are skipped and the
    /// next one sent is always the newest.
    private var framesInFlight: [Int: Date] = [:]
    private var lastFrameID = 0
    /// Two at a time while they're small: with one, whatever a button press
    /// changed waited for the last animation frame to be confirmed first.
    private var maxInFlight: Int { (lastSentPNG?.count ?? 0) <= Self.smallImageBytes ? 2 : 1 }
    private static let smallImageBytes = 6_000
    /// A picture not confirmed after this long is taken for lost.
    private static let confirmTimeout: TimeInterval = 3
    /// After a failed send, wait a moment instead of failing 20 times a second.
    private var retryAfter = Date.distantPast

    private func tick() {
        guard let session, session.isReachable, isLive, let current else { return }
        let now = Date()
        guard now >= retryAfter else { return }
        framesInFlight = framesInFlight.filter { now.timeIntervalSince($0.value) < Self.confirmTimeout }
        guard framesInFlight.count < maxInFlight else { return }
        let loading = isLoading, paused = isPaused
        if loading == lastSentLoading, paused == lastSentPaused {
            let age = now.timeIntervalSince(lastDrawn)
            if let key = current.watchFrameKey {
                if age < Self.recheckInterval, Self.same(key, lastDrawnKey) { return }
            } else if age < Self.keylessInterval {
                return
            }
        }
        lastDrawnKey = current.watchFrameKey
        lastDrawn = now
        let png = Self.png(current.watchFrame())
        guard png != lastSentPNG || loading != lastSentLoading || paused != lastSentPaused else { return }
        lastSentPNG = png
        lastSentLoading = loading
        lastSentPaused = paused
        var msg = status(withImage: false)
        if let png { msg["img"] = png }
        lastFrameID += 1
        let id = lastFrameID
        framesInFlight[id] = now
        session.sendMessage(msg, replyHandler: { _ in
            Task { @MainActor in WatchRemote.shared.frameConfirmed(id) }
        }, errorHandler: { error in
            WatchRemote.log.error("frame failed: \(error.localizedDescription, privacy: .public)")
            Task { @MainActor in WatchRemote.shared.frameFailed(id) }
        })
    }

    /// The watch has it: if the screen changed meanwhile, send that now
    /// rather than at the next check.
    private func frameConfirmed(_ id: Int) {
        guard framesInFlight.removeValue(forKey: id) != nil else { return }
        if timer != nil { tick() }
    }

    /// Never arrived: forget it was sent, or a screen that then stays the
    /// same would never reach the watch.
    private func frameFailed(_ id: Int) {
        guard framesInFlight.removeValue(forKey: id) != nil else { return }
        forgetSent()
        retryAfter = Date().addingTimeInterval(0.5)
    }

    /// The next check draws and sends the screen whatever was sent before.
    private func forgetSent() {
        lastSentPNG = nil
        lastDrawn = .distantPast
    }

    /// Never for two that can't tell (nil). FriendScreen asks too.
    static func same(_ a: (any Equatable)?, _ b: (any Equatable)?) -> Bool {
        func equals<T: Equatable>(_ a: T) -> Bool { (b as? T) == a }
        guard let a else { return false }
        return equals(a)
    }

    /// With no page running (a synced pet still being checked, say), the
    /// selected device's name: an empty one tells the watch there are none.
    private var title: String {
        if let current { return current.watchTitle }
        let gallery = GalleryViewModel.shared
        return gallery.selectedPage.flatMap { gallery.device(withID: $0) }?.title ?? ""
    }

    private func status(withImage: Bool = true) -> [String: Any] {
        var msg: [String: Any] = ["live": isLive, "loading": isLoading, "paused": isPaused, "name": title]
        if let current { msg["controls"] = current.watchControls.rawValue }
        if withImage, isLive, let png = Self.png(current?.watchFrame()) { msg["img"] = png }
        return msg
    }

    private func sendStatus() {
        guard let session, session.activationState == .activated, session.isReachable else { return }
        session.sendMessage(status(), replyHandler: nil, errorHandler: nil)
    }

    /// The last picture, kept by the system for the watch to show the next
    /// time it opens while nothing is running.
    private func saveContext(from page: WatchMirrorable) {
        guard let session, session.activationState == .activated, session.isWatchAppInstalled,
              let png = Self.png(page.watchFrame()) else { return }
        try? session.updateApplicationContext(["live": false, "name": page.watchTitle, "img": png])
    }

    private func handle(_ message: [String: Any]) -> [String: Any]? {
        let kind = message["t"] as? String
        if kind == "bye" {
            watchLeft()
            return nil
        }
        // A notification tapped on the watch: put its Tama on screen first,
        // so the one that wakes (below) and gets mirrored is that one.
        if let id = message["d"] as? String { GalleryViewModel.shared.showForWatch(id) }
        if let step = message["go"] as? Int { GalleryViewModel.shared.stepForWatch(step) }
        watchSpoke()
        switch kind {
        case "hello":
            // A watch app that just opened won't confirm older pictures.
            framesInFlight.removeAll()
            retryAfter = .distantPast
            forgetSent()
            refresh()
            return status()
        case "ping":
            // A lost "lifted" can't leave a pad pressed.
            if message["idle"] as? Bool == true, contacts.isEmpty { releaseTouches() }
            refresh()
            return status(withImage: false)
        case "down":
            guard isLive, let raw = message["b"] as? Int, let b = InputController.Button(rawValue: raw),
                  [.a, .b, .c].contains(b) else { return nil }
            held.insert(b)
            current?.watchPress(b)
        case "up":
            guard let raw = message["b"] as? Int, let b = InputController.Button(rawValue: raw),
                  held.remove(b) != nil else { return nil }
            current?.watchRelease(b)
        case "touch":
            guard isLive, let pads = message["p"] as? [Int], let gaps = message["s"] as? [Double],
                  pads.count == gaps.count else { return nil }
            contacts += zip(pads, gaps).map { (pad: $0, gap: $1) }
            playContacts()
        case "shutter":
            let down = message["on"] as? Bool ?? false
            guard isLive || !down else { return nil }
            shutterDown = down
            current?.watchShutter(down)
        case "all":
            if isLive { current?.watchPressAll() }
        case "resume":
            if isLive { current?.watchResume() }
        default:
            break
        }
        return nil
    }

    private func playContacts() {
        guard contactPlayer == nil else { return }
        contactPlayer = Task {
            while !Task.isCancelled, let next = contacts.first {
                let wait = next.gap - Date().timeIntervalSince(lastContact)
                if wait > 0 {
                    try? await Task.sleep(for: .seconds(wait))
                    if Task.isCancelled { return }
                }
                contacts.removeFirst()
                lastContact = Date()
                touching = next.pad != 0
                current?.watchTouch(next.pad)
            }
            if !Task.isCancelled { contactPlayer = nil }
        }
    }

    private func releaseTouches() {
        contactPlayer?.cancel()
        contactPlayer = nil
        contacts.removeAll()
        if touching { touching = false; current?.watchTouch(0) }
        if shutterDown { shutterDown = false; current?.watchShutter(false) }
    }

    // MARK: - Background play for the watch

    /// Any message from the watch. In the background, this is what keeps
    /// the Tama running: wake it if needed and ask iOS for more time.
    private func watchSpoke() {
        lastWatchContact = Date()
        if current == nil {
            // Woken from sleep (maybe a fresh background launch): bring
            // up whichever Tama the phone would show. Not gated on
            // appActive: in a background launch for the watch (Simulator,
            // 2026-11-26) the app reported itself active, so the gallery
            // never started a page and the watch was told "nothing to show".
            GalleryViewModel.shared.wakeForWatch()
        }
        guard UIApplication.shared.applicationState != .active else { return }
        beginBackgroundTask()
        updateSilence()
        if watchdog == nil {
            let t = Timer(timeInterval: 2, repeats: true) { _ in
                MainActor.assumeIsolated {
                    let remote = WatchRemote.shared
                    if !remote.appActive && !remote.isServingWatch { remote.watchLeft() }
                }
            }
            RunLoop.main.add(t, forMode: .common)
            watchdog = t
        }
    }

    /// The watch closed (or went quiet): if the phone app isn't open,
    /// save and stop the Tama, exactly like leaving the app.
    private func watchLeft() {
        lastWatchContact = nil
        watchdog?.invalidate()
        watchdog = nil
        releaseHeld()
        if !appActive {
            GalleryViewModel.shared.sleepAfterWatch()
            BackgroundRefresh.scheduleNext()
            NextCallAlerts.appLeft()
            endBackgroundTask()
        }
        updateSilence()
        refresh()
    }

    /// Asks iOS for (more) background time. Starting a new grant before
    /// ending the old one is how each ping extends it.
    private func beginBackgroundTask() {
        let old = backgroundTask
        backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "Watch remote") {
            // iOS is about to suspend the app: save now, while we still can.
            MainActor.assumeIsolated { WatchRemote.shared.watchLeft() }
        }
        if old != .invalid { UIApplication.shared.endBackgroundTask(old) }
    }

    private func endBackgroundTask() {
        guard backgroundTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
    }

    private func releaseHeld() {
        for b in held { current?.watchRelease(b) }
        held.removeAll()
        releaseTouches()
    }

    /// A small screen, for the watch or for a friend (FriendScreen).
    static func png(_ image: CGImage?) -> Data? {
        guard let image else { return nil }
        // Nearly every screen has few enough colors for a palette PNG:
        // about half the size of ImageIO's (measured 2026-12-24 on 42
        // color-toy screens: 0.6-3.7 KB instead of 1.3-7.6 KB).
        if let small = palettePNG(image), small.count <= maxImageBytes { return small }
        // PNG keeps the black-and-white screens crisp and tiny; the
        // color screens can come out bigger than a watch message may be
        // (65 KB, measured 87 KB for a Plus Color frame), so those go as
        // JPEG instead. The watch reads either.
        if let png = encode(image, as: .png), png.count <= maxImageBytes { return png }
        return encode(image, as: .jpeg, quality: 0.8)
    }

    /// Well under WatchConnectivity's message limit, leaving room for
    /// the rest of the message.
    private static let maxImageBytes = 20_000

    private static func encode(_ image: CGImage, as type: UTType, quality: Double? = nil) -> Data? {
        let data = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(data, type.identifier as CFString, 1, nil) else { return nil }
        let options = quality.map { [kCGImageDestinationLossyCompressionQuality: $0] as CFDictionary }
        CGImageDestinationAddImage(dest, image, options)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return data as Data
    }

    /// The picture as a PNG with a color table (lossless), or nil if it has
    /// more than 256 colors. ImageIO only writes full-color ones.
    private static func palettePNG(_ image: CGImage) -> Data? {
        let width = image.width, height = image.height
        guard width > 0, height > 0, let space = CGColorSpace(name: CGColorSpace.sRGB) else { return nil }
        var pixels = [UInt32](repeating: 0, count: width * height)
        let drawn = pixels.withUnsafeMutableBytes { raw -> Bool in
            guard let context = CGContext(
                data: raw.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                space: space,
                bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
            ) else { return false }
            context.interpolationQuality = .none
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        guard drawn else { return nil }

        // Every row starts with its filter type: 0, none.
        var rows = [UInt8]()
        rows.reserveCapacity((width + 1) * height)
        var palette = [UInt8]()
        var indexes: [UInt32: UInt8] = [:]
        var lastColor: UInt32?
        var lastIndex: UInt8 = 0
        for y in 0..<height {
            rows.append(0)
            for x in 0..<width {
                let color = pixels[y * width + x] & 0xFFFFFF
                if color != lastColor {
                    if let known = indexes[color] {
                        lastIndex = known
                    } else {
                        guard indexes.count < 256 else { return nil }
                        lastIndex = UInt8(indexes.count)
                        indexes[color] = lastIndex
                        palette += [UInt8(color >> 16), UInt8(color >> 8 & 0xFF), UInt8(color & 0xFF)]
                    }
                    lastColor = color
                }
                rows.append(lastIndex)
            }
        }
        // Foundation's "zlib" is the bare deflate stream; a PNG wants the
        // zlib header and checksum around it.
        guard let deflated = try? (Data(rows) as NSData).compressed(using: .zlib) else { return nil }
        var s1: UInt32 = 1, s2: UInt32 = 0
        for byte in rows {
            s1 = (s1 + UInt32(byte)) % 65521
            s2 = (s2 + s1) % 65521
        }
        var idat = Data([0x78, 0x5E])
        idat.append(deflated as Data)
        idat.append(bigEndian(s2 << 16 | s1))

        var png = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A])
        // 8 bits per pixel, color type 3 (palette).
        appendChunk("IHDR", bigEndian(UInt32(width)) + bigEndian(UInt32(height)) + Data([8, 3, 0, 0, 0]), to: &png)
        appendChunk("PLTE", Data(palette), to: &png)
        appendChunk("IDAT", idat, to: &png)
        appendChunk("IEND", Data(), to: &png)
        return png
    }

    private static func bigEndian(_ value: UInt32) -> Data {
        withUnsafeBytes(of: value.bigEndian) { Data($0) }
    }

    private static func appendChunk(_ type: String, _ body: Data, to png: inout Data) {
        let checked = Data(type.utf8) + body
        var crc: UInt32 = 0xFFFF_FFFF
        for byte in checked { crc = crcTable[Int((crc ^ UInt32(byte)) & 0xFF)] ^ (crc >> 8) }
        png.append(bigEndian(UInt32(body.count)))
        png.append(checked)
        png.append(bigEndian(~crc))
    }

    private static let crcTable: [UInt32] = (0..<256).map { n in
        (0..<8).reduce(UInt32(n)) { c, _ in c & 1 == 1 ? 0xEDB8_8320 ^ (c >> 1) : c >> 1 }
    }
}

extension WatchRemote: WCSessionDelegate {
    nonisolated func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {
        Task { @MainActor in WatchRemote.shared.refresh() }
    }

    nonisolated func sessionDidBecomeInactive(_ session: WCSession) {}

    nonisolated func sessionDidDeactivate(_ session: WCSession) {
        // Switching to another paired watch: start talking to the new one.
        session.activate()
    }

    nonisolated func sessionReachabilityDidChange(_ session: WCSession) {
        Task { @MainActor in
            WatchRemote.shared.forgetSent()
            WatchRemote.shared.refresh()
        }
    }

    nonisolated func session(_ session: WCSession, didReceiveMessage message: [String: Any]) {
        let copy = message as NSDictionary
        Task { @MainActor in _ = WatchRemote.shared.handle(copy as! [String: Any]) }
    }

    nonisolated func session(_ session: WCSession, didReceiveMessage message: [String: Any], replyHandler: @escaping ([String: Any]) -> Void) {
        let copy = message as NSDictionary
        nonisolated(unsafe) let reply = replyHandler
        Task { @MainActor in
            reply(WatchRemote.shared.handle(copy as! [String: Any]) ?? [:])
        }
    }
}

// MARK: - Pages

/// watchFrameKey of a page that keeps its screen as an image and makes a
/// new one for every change.
private struct WatchImageKey: Equatable {
    let image: CGImage?
    var cropped = false
    static func == (a: WatchImageKey, b: WatchImageKey) -> Bool { a.image === b.image && a.cropped == b.cropped }
}

// Each screen goes over at (about) its real size and the watch enlarges it
// with hard pixel edges. The first version sent the styled 240 px video
// frame (~32 KB each): measured in the Simulator 2026-11-26, the watch then
// got about one picture a second, and rendering it cost the phone a 720 px
// SwiftUI render six times a second.

extension PlayViewModel: WatchMirrorable {
    var watchTitle: String { selectedDevice.title }
    /// The raw 128x128 LCD, exactly as the core drew it.
    func watchFrame() -> CGImage? { lcdImage }
    var watchFrameKey: (any Equatable)? { WatchImageKey(image: lcdImage) }
    var watchIsLoading: Bool { isLoading }
    func watchPress(_ button: InputController.Button) { pressButton(button) }
    func watchRelease(_ button: InputController.Button) { releaseButton(button) }
}

extension V1PlayViewModel: WatchMirrorable {
    var watchTitle: String { selectedDevice.title }
    /// 140 px: the dot matrix plus its icon rows, still legible.
    func watchFrame() -> CGImage? { renderP1Snapshot(state: screenState, deviceID: selectedDevice.modelID, scale: 0.5) }
    var watchFrameKey: (any Equatable)? { screenState }
    var watchIsLoading: Bool { isLoading }
    func watchPress(_ button: InputController.Button) { pressButton(button) }
    func watchRelease(_ button: InputController.Button) { releaseButton(button) }
}

extension T7PlayViewModel: WatchMirrorable {
    var watchTitle: String { selectedDevice.title }
    func watchFrame() -> CGImage? { renderT7Snapshot(state: screenState, isFriends: isFriends, scale: 0.5) }
    var watchFrameKey: (any Equatable)? { screenState }
    var watchIsLoading: Bool { isLoading }
    func watchPress(_ button: InputController.Button) { pressButton(button) }
    func watchRelease(_ button: InputController.Button) { releaseButton(button) }
}

extension T18PlayViewModel: WatchMirrorable {
    var watchTitle: String { selectedDevice.title }
    func watchFrame() -> CGImage? { screenImage }
    var watchFrameKey: (any Equatable)? { WatchImageKey(image: screenImage) }
    var watchIsLoading: Bool { isLoading }
    func watchPress(_ button: InputController.Button) { pressButton(button) }
    func watchRelease(_ button: InputController.Button) { releaseButton(button) }
}

extension V3PlayViewModel: WatchMirrorable {
    var watchTitle: String { selectedDevice.title }
    func watchFrame() -> CGImage? { renderV3Snapshot(state: screenState, scale: 0.5) }
    var watchFrameKey: (any Equatable)? { screenState }
    var watchIsLoading: Bool { isLoading }
    func watchPress(_ button: InputController.Button) { pressButton(button) }
    func watchRelease(_ button: InputController.Button) { releaseButton(button) }
}

extension MixPlayViewModel: WatchMirrorable {
    var watchTitle: String { selectedDevice.title }
    func watchFrame() -> CGImage? { screenImage }
    var watchFrameKey: (any Equatable)? { WatchImageKey(image: screenImage) }
    var watchIsLoading: Bool { isLoading }
    func watchPress(_ button: InputController.Button) { pressButton(button) }
    func watchRelease(_ button: InputController.Button) { releaseButton(button) }
}

extension SmartPlayViewModel: WatchMirrorable {
    var watchTitle: String { selectedDevice.title }
    func watchFrame() -> CGImage? { screenImage }
    var watchFrameKey: (any Equatable)? { WatchImageKey(image: screenImage) }
    var watchIsLoading: Bool { isLoading }
    func watchPress(_ button: InputController.Button) { pressButton(button) }
    func watchRelease(_ button: InputController.Button) { releaseButton(button) }
    var watchControls: WatchControls { .smart }
    func watchTouch(_ pad: Int) { touch(pad) }
    var watchIsPaused: Bool { isPaused }
    func watchResume() { if isPaused { togglePause() } }
}

extension PixPlayViewModel: WatchMirrorable {
    var watchTitle: String { selectedDevice.title }
    func watchFrame() -> CGImage? { screenImage }
    var watchFrameKey: (any Equatable)? { WatchImageKey(image: screenImage) }
    var watchIsLoading: Bool { isLoading }
    func watchPress(_ button: InputController.Button) { pressButton(button) }
    func watchRelease(_ button: InputController.Button) { releaseButton(button) }
    var watchControls: WatchControls { .pix }
    /// The watch says which pad; ios_pix_touch wants a place along the row,
    /// and changes to the middle pad only once past its center.
    func watchTouch(_ pad: Int) {
        let from = watchPad
        watchPad = pad
        switch pad {
        case 1: _ = touch(0.1)
        case 2: _ = touch(from == 1 ? 0.53 : from == 3 ? 0.47 : 0.5)
        case 3: _ = touch(0.9)
        default: _ = touch(nil)
        }
    }
    func watchShutter(_ down: Bool) { shutter(down) }
    func watchPressAll() { gesture(7) }
    var watchIsPaused: Bool { isPaused }
    func watchResume() { if isPaused { togglePause() } }
}

extension J2MEPlayViewModel: WatchMirrorable {
    var watchTitle: String { selectedDevice.title }
    func watchFrame() -> CGImage? { screen?.shownImage }
    var watchFrameKey: (any Equatable)? { screen.map { WatchImageKey(image: $0.image, cropped: $0.cropped) } }
    var watchIsLoading: Bool { isLoading }
    func watchPress(_ button: InputController.Button) { pressButton(button) }
    func watchRelease(_ button: InputController.Button) { releaseButton(button) }
}

extension TomomixViewModel: WatchMirrorable {
    var watchTitle: String { displayName }
    func watchFrame() -> CGImage? { recordingFrame(side: 160) }
    var watchFrameKey: (any Equatable)? { nil }
    var watchIsLoading: Bool { false }
    func watchPress(_ button: InputController.Button) { press(button) }
    func watchRelease(_ button: InputController.Button) { release(button) }
}
