import CoreGraphics
import Foundation
import Observation
import TamaCore
import UIKit

/// What the friend's screen and the six words need to say to the other
/// phone, and when (Android's FriendScreenLogic.kt, message for message, is
/// the one tested, two against each other). Is told the time and draws
/// nothing itself.
///
/// Both phones see each other's toy until a player hides it. While the two
/// toys talk the pictures wait, to leave the way free for them.
///
/// Each message is a Kind and what follows it. The carrier puts its own tag
/// in front (OnlineLinkSession, NearbyLinkSession), one that older versions
/// of the app skip; those never say `hi`, so nothing else is sent to them.
struct FriendScreenLogic {
    enum Kind: UInt8 {
        /// This app knows these messages. Then the version.
        case hi = 0
        /// A PNG (or JPEG) of the sender's screen.
        case picture = 1
        /// No picture for now: the sender's toy used the camera.
        case camera = 2
        /// One of the six words, by its place in the list.
        case word = 3
        /// Show the screens on both phones.
        case show = 4
        /// Whether the sender is looking (1) or not (0).
        case watching = 5
        /// The sender's toy is transmitting.
        case talking = 6
        // 7 and 8 are LinkSwitch's.
    }

    /// 2: the players can move the connection to other toys (LinkSwitch).
    /// 3: two nearby P's can connect the quick way (LinkPort.isQuickNearby).
    static let version: UInt8 = 3
    static let words = 6

    /// Never more than three pictures a second.
    static let pictureEvery: TimeInterval = 0.333
    /// Nobody has pressed anything here for `idleAfter`: far fewer.
    static let idlePictureEvery: TimeInterval = 3
    static let idleAfter: TimeInterval = 30
    static let wordTime: TimeInterval = 4
    /// Older apps never say `hi`; one that does says it at once.
    static let hiTime: TimeInterval = 4
    /// Both toys transmitted this close together: they are talking.
    static let talkTime: TimeInterval = 3
    /// Silence after which they are done.
    static let talkOver: TimeInterval = 10
    static let talkTell: TimeInterval = 1
    /// No pictures this soon after a signal, to leave the way free.
    static let signalTime: TimeInterval = 1

    private var send: ((Data) -> Void)?
    private var startedAt = -TimeInterval.infinity

    /// The friend's screen is open on this phone.
    private(set) var shown = true
    /// The friend's app knows all this.
    private(set) var friendHere = false
    /// The friend's app can move the connection to another toy, and knows
    /// when this one does.
    private(set) var friendSwitches = false
    private(set) var friendIsQuickNearby = false
    /// The friend's last picture.
    private(set) var picture: Data?
    /// The friend's toy used the camera, so there is no picture.
    private(set) var friendCamera = false
    /// The word the friend just sent.
    private(set) var word: Int?
    private var wordUntil = -TimeInterval.infinity

    private var friendWatching = false
    private var lastSent: Data?
    private var lastTry = -TimeInterval.infinity
    private var cameraUsed = false
    private var cameraOn = false
    private var toldCamera = false
    /// The toy on this side, and those of this connection whose camera was used.
    private var toy = ""
    private var cameraToys: Set<String> = []

    private var signals: UInt32 = 0
    private var mine = -TimeInterval.infinity
    private var theirs = -TimeInterval.infinity
    private var told = -TimeInterval.infinity
    private var talking = false

    /// Connected. What came in before this counts.
    mutating func start(at now: TimeInterval, shown: Bool = true, send: @escaping (Data) -> Void) {
        self.send = send
        startedAt = now
        self.shown = shown
        say(.hi, Data([Self.version]))
        say(.watching, Data([shown ? 1 : 0]))
    }

    /// The friend has an older app: no picture will come.
    func friendIsOld(at now: TimeInterval) -> Bool { send != nil && !friendHere && now - startedAt > Self.hiTime }

    mutating func receive(_ message: Data, at now: TimeInterval) {
        guard let first = message.first, let kind = Kind(rawValue: first) else { return }
        let rest = Data(message.dropFirst())
        let value = Int(rest.first ?? 0)
        switch kind {
        case .hi:
            friendHere = true
            friendSwitches = value >= 2
            friendIsQuickNearby = value >= 3
        case .picture:
            picture = rest
            friendCamera = false
        case .camera:
            picture = nil
            friendCamera = true
        case .word:
            guard value < Self.words else { return }
            word = value
            wordUntil = now + Self.wordTime
            open(true)
        case .show:
            friendWatching = true
            forgetSent()
            open(true)
        case .watching:
            friendWatching = value == 1
            forgetSent()
        case .talking: theirs = now
        }
    }

    /// Ten times a second. `signals` counts what this toy has transmitted (LinkPort.transmitted).
    mutating func tick(at now: TimeInterval, signals: UInt32, camera: Bool) {
        if word != nil, now >= wordUntil { word = nil }
        cameraOn = camera
        if camera { cameraUsed = true }
        if signals != self.signals {
            self.signals = signals
            mine = now
            if now - told >= Self.talkTell {
                told = now
                tell(.talking)
            }
        }
        if !talking, now - mine < Self.talkTime, now - theirs < Self.talkTime {
            talking = true
        } else if talking, now - max(mine, theirs) > Self.talkOver {
            talking = false
        }
        if cameraUsed, !toldCamera, friendHere, friendWatching {
            toldCamera = true
            tell(.camera)
        }
    }

    /// This player is on `toy` now, with a port of its own: its signals count from 0.
    mutating func move(to toy: String) {
        if cameraUsed { cameraToys.insert(self.toy) } else { cameraToys.remove(self.toy) }
        self.toy = toy
        cameraUsed = cameraToys.contains(toy)
        cameraOn = false
        forgetSent()
        lastTry = -.infinity
        newPort()
    }

    /// The friend is on another toy now: its picture is on the way.
    mutating func friendMoved() {
        picture = nil
        friendCamera = false
        newPort()
    }

    private mutating func newPort() {
        signals = 0
        mine = -.infinity
        theirs = -.infinity
        talking = false
    }

    /// The friend has none of this toy's pictures yet, or lost sight of them.
    var pictureForgotten: Bool { lastSent == nil }

    /// Whether to draw this toy's screen for the friend now. `lastUse`: the last time someone pressed anything here.
    func wantsPicture(at now: TimeInterval, lastUse: TimeInterval) -> Bool {
        guard send != nil, friendHere, friendWatching, !cameraUsed else { return false }
        if talking, now - max(mine, theirs) < Self.signalTime { return false }
        return now - lastTry >= (now - lastUse > Self.idleAfter ? Self.idlePictureEvery : Self.pictureEvery)
    }

    /// The picture `wantsPicture` asked for; the same one twice isn't sent.
    mutating func sendPicture(_ png: Data, at now: TimeInterval) {
        guard !cameraUsed else { return }
        lastTry = now
        guard lastSent != png else { return }
        lastSent = png
        tell(.picture, png)
    }

    /// The eye on the badge: opens it on both phones, closes it only here.
    mutating func toggle() {
        if shown { return open(false) }
        // Its own player asks for the screens again: the camera is forgotten.
        if !cameraOn {
            cameraUsed = false
            toldCamera = false
        }
        shown = true
        tell(.show)
    }

    func sendWord(_ index: Int) { tell(.word, Data([UInt8(index)])) }

    private mutating func open(_ on: Bool) {
        guard shown != on else { return }
        shown = on
        tell(.watching, Data([on ? 1 : 0]))
    }

    private mutating func forgetSent() {
        lastSent = nil
        toldCamera = false
    }

    /// Only to an app that knows these messages.
    private func tell(_ kind: Kind, _ rest: Data = Data()) { if friendHere { say(kind, rest) } }
    private func say(_ kind: Kind, _ rest: Data) { send?(Data([kind.rawValue]) + rest) }
}

/// The friend's toy on this phone while two are connected, this toy on
/// theirs, and the six words. FriendScreenLogic decides; this keeps the
/// time, draws and carries. One connection at a time, so one of these.
@MainActor
@Observable
final class FriendScreen {
    static let shared = FriendScreen()

    /// In the order of the messages: never reorder (Android FriendScreen.words).
    static var words: [String] {
        [String(localized: "Wait"), String(localized: "Now"), String(localized: "Go"), String(localized: "Again"),
         String(localized: "Bye!"), String(localized: "Other (word)")]
    }

    private(set) var shown = true
    private(set) var picture: UIImage?
    /// The friend's toy used the camera, so there is no picture.
    private(set) var friendCamera = false
    /// The word the friend just sent.
    private(set) var word: Int?
    /// The friend's app is too old for this.
    private(set) var friendIsOld = false
    /// The name in the friends list, if the connection came from there.
    private(set) var friendName: String?
    /// Who the badge says this phone is connected to; nil when it isn't.
    private(set) var peerName: String?
    /// The connection dropped and is being picked up again.
    private(set) var isLost = false
    /// Both players can move the connection to another toy (LinkSwitch), so
    /// the badge and the panel are on every page, not just the connected one.
    private(set) var isEverywhere = false
    /// The model of the friend's toy, when known.
    private(set) var friendModel: String?
    /// The two toys can connect with each other.
    private(set) var fits = true
    /// No friend: this phone's other toy (LocalLink).
    private(set) var local: TamaDevice?
    /// `local` is still starting, or one of the two is paused.
    private(set) var isWaiting = false
    /// The badge or "?" was tapped: the gallery opens the connection card.
    var wantsCard = false

    /// The connected toy (TamaGalleryView.setLink).
    @ObservationIgnored weak var toy: (any WatchMirrorable)?

    @ObservationIgnored private(set) weak var localToy: (any LinkableToy)?
    /// The card has `local`'s A, B and C: not the Smart's or the
    /// Pocket Designer's, which are played on their screen (Android hasSmallButtons).
    var localHasButtons: Bool { local.map { $0.family != .smart && !$0.isDesigner } ?? false }
    @ObservationIgnored private var logic = FriendScreenLogic()
    /// nil while the two toys can't connect: the screens and words go on.
    @ObservationIgnored private var port: LinkPort?
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var drawn: Data?
    @ObservationIgnored private var lastKey: (any Equatable)?

    /// When someone last pressed something on a toy. Only read to send fewer
    /// pictures while nobody does.
    nonisolated(unsafe) private static var lastUse: TimeInterval = 0
    nonisolated static func used() { lastUse = now }
    nonisolated private static var now: TimeInterval { ProcessInfo.processInfo.systemUptime }

    /// The friend's app can move the connection to another toy.
    var friendSwitches: Bool { logic.friendSwitches }
    var friendIsQuickNearby: Bool { logic.friendIsQuickNearby }

    /// "Salvi's Uratama"; just the screen's owner if the friend's app is
    /// older, or on a toy this one doesn't know.
    var title: String {
        if let local { return local.title }
        let toy = isEverywhere ? friendModel.flatMap(DeviceCatalog.findModel)?.modelTitle : nil
        guard var toy else {
            return friendName.map { String(localized: "\($0)'s screen") } ?? String(localized: "Friend's screen")
        }
        if toy.hasPrefix("Tamagotchi ") { toy.removeFirst("Tamagotchi ".count) }
        return friendName.map { String(localized: "\($0)'s \(toy)") } ?? String(localized: "Friend's \(toy)")
    }

    /// Connected, with `toy` (its id) on this side; `send` carries one message
    /// to the other phone. `switches`: its hello said so already.
    func start(toy: String, friendName: String? = nil, switches: Bool = false, send: @escaping (Data) -> Void) {
        self.friendName = friendName
        isLost = false
        if switches { isEverywhere = true }
        lastKey = nil
        Self.used()
        logic.move(to: toy)
        logic.start(at: Self.now, shown: shown, send: send)
        publish()
        timer?.invalidate()
        let timer = Timer(timeInterval: 0.1, repeats: true) { _ in
            MainActor.assumeIsolated { FriendScreen.shared.tick() }
        }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    /// The two toys there are now, and their port (LiveLink).
    func linked(port: LinkPort?, peerName: String, friendModel: String?, fits: Bool) {
        self.port = port
        if self.peerName != peerName { self.peerName = peerName }
        if self.friendModel != friendModel { self.friendModel = friendModel }
        if self.fits != fits { self.fits = fits }
    }

    /// Two toys on this phone (LocalLink): `other`, the one that isn't on
    /// screen, shows small. Its own picture, straight from it.
    func show(local other: any LinkableToy, connected: Bool) {
        let device = other.selectedDevice
        if local?.id != device.id {
            picture = nil
            lastKey = nil
        }
        if local != device { local = device }
        if isWaiting == connected { isWaiting = !connected }
        if peerName != device.title { peerName = device.title }
        if friendModel != device.modelID { friendModel = device.modelID }
        localToy = other
        guard timer == nil else { return }
        let timer = Timer(timeInterval: 0.05, repeats: true) { _ in
            MainActor.assumeIsolated { FriendScreen.shared.drawLocal() }
        }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    private func drawLocal() {
        guard shown, let localToy, !localToy.watchIsLoading else { return }
        let key = localToy.watchFrameKey
        guard picture == nil || !WatchRemote.same(key, lastKey) else { return }
        lastKey = key
        if let frame = localToy.watchFrame() { picture = UIImage(cgImage: frame) }
    }

    /// This player's toy is another one now, `toy` its id.
    func moved(to toy: String) {
        lastKey = nil
        logic.move(to: toy)
    }

    /// The friend's toy is another one now, or said again to be the same.
    func friendMoved(from oldTitle: String) {
        logic.friendMoved()
        publish()
        guard title != oldTitle else { return }
        announce(fits ? title : title + ". " + String(localized: "Devices don't match"))
    }

    /// Here, not in the panel: the pages beside this one have one too.
    private func announce(_ text: String) { UIAccessibility.post(notification: .announcement, argument: text) }

    /// The connection ended, or dropped and may come back (`lost`): then it is left as it was.
    func stop(lost: Bool) {
        timer?.invalidate()
        timer = nil
        port = nil
        if local != nil {
            local = nil
            localToy = nil
            isWaiting = false
            picture = nil
        }
        let shown = lost ? self.shown : true
        logic = FriendScreenLogic()
        isLost = lost
        if !lost {
            friendName = nil
            peerName = nil
            isEverywhere = false
            friendModel = nil
            fits = true
        }
        publish()
        self.shown = shown
    }

    func receive(_ message: Data) {
        logic.receive(message, at: Self.now)
        if timer != nil { publish() }
    }

    func toggle() {
        Self.used()
        if local != nil {
            shown.toggle()
            return
        }
        logic.toggle()
        publish()
    }

    func send(word: Int) {
        Self.used()
        logic.sendWord(word)
    }

    private func tick() {
        let now = Self.now
        logic.tick(at: now, signals: port?.transmitted ?? 0, camera: (toy as? PixPlayViewModel)?.cameraActive ?? false)
        if let toy, !toy.watchIsLoading, logic.wantsPicture(at: now, lastUse: Self.lastUse) {
            let key = toy.watchFrameKey
            if logic.pictureForgotten || !WatchRemote.same(key, lastKey) {
                lastKey = key
                if let picture = Self.picture(of: toy) { logic.sendPicture(picture, at: now) }
            }
        }
        publish()
    }

    /// Tomomix is a painting, not pixels: many times smaller this way.
    private static func picture(of toy: any WatchMirrorable) -> Data? {
        guard toy is TomomixViewModel else { return WatchRemote.png(toy.watchFrame()) }
        return toy.watchFrame().flatMap { UIImage(cgImage: $0).jpegData(compressionQuality: 0.7) }
    }

    /// Only what changed, or every page showing it would redraw ten times a second.
    private func publish() {
        if shown != logic.shown { shown = logic.shown }
        if friendCamera != logic.friendCamera { friendCamera = logic.friendCamera }
        if logic.friendSwitches, !isEverywhere { isEverywhere = true }
        if word != logic.word {
            word = logic.word
            if let word { announce(Self.words[word]) }
        }
        let old = logic.friendIsOld(at: Self.now)
        if friendIsOld != old { friendIsOld = old }
        if drawn != logic.picture {
            drawn = logic.picture
            // From another phone: only a small picture is one of ours.
            picture = drawn.flatMap(UIImage.init(data:)).flatMap { max($0.size.width, $0.size.height) <= 512 ? $0 : nil }
        }
    }
}
