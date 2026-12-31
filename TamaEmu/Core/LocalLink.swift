import Foundation
import Observation
import TamaCore

/// What LocalLink needs of a toy: every page's view-model but the phone
/// games' and Tomomix's, which never connect.
@MainActor
protocol LinkableToy: WatchMirrorable {
    var selectedDevice: TamaDevice { get }
    var isPaused: Bool { get }
    var isLoading: Bool { get }
    var errorMessage: String? { get }
    var engineIsLive: Bool { get }
    var isQuiet: Bool { get set }
    /// Who it's connected to; nil when it isn't.
    var linkPeerName: String? { get }
    func setLink(port: LinkPort?, peerName: String?)
    func resumeIfNeeded()
    func togglePause()
}

extension LinkableToy {
    /// Connected, a toy can't be paused by hand: a stray tap on its screen
    /// stopped it in the middle of a visit. A paused one can still resume.
    /// Android: PageController.canTogglePause.
    var canTogglePause: Bool { isPaused || linkPeerName == nil }
    /// The player's own pause and resume.
    func togglePauseByHand() { if canTogglePause { togglePause() } }
}

extension PlayViewModel: LinkableToy {}
extension V1PlayViewModel: LinkableToy {}
extension T7PlayViewModel: LinkableToy {}
extension T18PlayViewModel: LinkableToy {}
extension V3PlayViewModel: LinkableToy {}
extension MixPlayViewModel: LinkableToy {}
extension SmartPlayViewModel: LinkableToy {}
extension PixPlayViewModel: LinkableToy {}

/// Two of the player's own toys connected with each other on this phone.
/// Both run at once (GalleryViewModel.playTogether); the page on screen is
/// the one played and heard, and the other shows small under it
/// (FriendScreen), a tap away. Leaving both pages ends it; leaving the app
/// only until the player returns. Android: LocalLink.
@MainActor
@Observable
final class LocalLink {
    static let shared = LocalLink()

    struct Pair: Equatable {
        /// The one on screen.
        let here: TamaDevice
        let other: TamaDevice
        /// Both are up, and see each other.
        let connected: Bool
    }
    private(set) var pair: Pair?

    @MainActor
    private final class End {
        let toy: any LinkableToy
        var port: LinkPort?
        init(_ toy: any LinkableToy) { self.toy = toy }
        var id: TamaDevice.ID { toy.selectedDevice.id }
    }
    @ObservationIgnored private var here: End?
    @ObservationIgnored private var other: End?
    @ObservationIgnored private var timer: Timer?
    /// Both run. Not yet at first, and not while the app is away.
    @ObservationIgnored private var playing = false
    /// Carries what the toys transmit, in order: two engines handing it
    /// straight to each other's port could each wait for the other's.
    @ObservationIgnored private let wire = DispatchQueue(label: "tomomix.LocalLink", qos: .userInitiated)

    private var gallery: GalleryViewModel { .shared }

    /// Whether two toys on one phone can connect. The in-store stations and
    /// the Pocket Designer only do that here: each with the toy it was made for
    /// (the Pocket Designer with another one too).
    static func canPair(_ a: String, _ b: String) -> Bool {
        let pair: Set = [a, b]
        return pair == ["station-idl", "idl"] || pair == ["station-ps", "ps"]
            || pair == ["station-designer", "ps"] || pair == ["station-designer"] || NearbyLinkSession.canLink(a, b)
    }

    /// The player's other toys that `device` can connect with, paused ones
    /// too. Not one that another device plays (Sync).
    func partners(of device: TamaDevice) -> [TamaDevice] {
        gallery.ownedDevices.filter {
            $0.id != device.id && Self.canPair(device.modelID, $0.modelID) && SyncManager.mayRunInBackground($0.id)
        }
    }

    func start(_ device: TamaDevice, with partner: TamaDevice) {
        guard device.id != partner.id, gallery.selectedPage == device.id,
              let toy = gallery.linkable(device), let theirs = gallery.linkable(partner), !theirs.isPaused else { return }
        stop()
        if toy.isPaused { toy.togglePause() }
        here = End(toy)
        other = End(theirs)
        show(connected: false)
        let timer = Timer(timeInterval: 0.1, repeats: true) { _ in
            MainActor.assumeIsolated { LocalLink.shared.look() }
        }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    /// One of the two, also before both run.
    func has(_ id: TamaDevice.ID) -> Bool { here?.id == id || other?.id == id }

    func stop() {
        guard let a = here, let b = other else { return }
        timer?.invalidate()
        timer = nil
        here = nil
        other = nil
        pair = nil
        playing = false
        for end in [a, b] {
            unplug(end)
            end.toy.setLink(port: nil, peerName: nil)
            end.toy.isQuiet = false
        }
        FriendScreen.shared.stop(lost: false)
        gallery.playAlone()
    }

    /// The gallery is about to stop both: the app is being left. They
    /// connect afresh once both run again.
    func toysStop() {
        guard let here, let other else { return }
        playing = false
        unplug(here)
        unplug(other)
        show(connected: false)
    }

    /// The gallery starts both, or has them running already.
    func toysStart() { if here != nil { playing = true } }

    private func look() {
        guard var a = here, var b = other else { return }
        // Removed, archived, replaced, or taken over by Sync.
        for end in [a, b] {
            guard let device = gallery.device(withID: end.id), gallery.linkable(device) === end.toy,
                  SyncManager.mayRunInBackground(end.id) else { return stop() }
        }
        // On to a third page.
        guard gallery.selectedPage == a.id || gallery.selectedPage == b.id else { return stop() }
        if a.toy.errorMessage != nil || b.toy.errorMessage != nil { return stop() }
        // Its small screen was tapped, or its page swiped to.
        if gallery.selectedPage == b.id {
            swap(&a, &b)
            here = a
            other = b
            show(connected: a.port != nil)
        }
        if gallery.together.isEmpty {
            // The page's toy has its core: its partner gets the other copy.
            guard a.toy.engineIsLive else { return }
            EngineGate.separate(b.toy.selectedDevice, from: a.toy.selectedDevice)
            gallery.playTogether(a.toy.selectedDevice, with: b.toy.selectedDevice)
        }
        guard playing else { return }
        // Paused, one of them would only keep the other waiting.
        let paused = a.toy.isPaused || b.toy.isPaused
        if a.port != nil {
            guard paused else { return }
            unplug(a)
            unplug(b)
            show(connected: false)
        } else if !paused, [a, b].allSatisfy({ $0.toy.engineIsLive && !$0.toy.isLoading }) {
            plug(a, b)
            show(connected: true)
        }
    }

    private func plug(_ a: End, _ b: End) {
        func port(for end: End, with other: End) -> LinkPort {
            let model = end.toy.selectedDevice.modelID, theirs = other.toy.selectedDevice.modelID
            return LinkPort(window: LinkPort.window(for: model), bursts: LinkPort.burstsOnly(for: model),
                            turns: LinkPort.alwaysTakesTurns(for: model, with: theirs),
                            // The color toys and the stations hurry through
                            // their signals, which take most of a minute.
                            rush: end.toy.selectedDevice.family == .ctama,
                            bareBytes: LinkPort.passesBareBytes(for: model, with: theirs))
        }
        let toA = port(for: a, with: b), toB = port(for: b, with: a)
        toA.setSendHandler { [wire, weak toB] message in wire.async { toB?.receive(message) } }
        toB.setSendHandler { [wire, weak toA] message in wire.async { toA?.receive(message) } }
        a.port = toA
        b.port = toB
    }

    private func unplug(_ end: End) {
        // The toy on screen may be waiting for the other: without this it
        // stood still for up to 5 seconds after Disconnect.
        end.port?.close()
        end.port = nil
    }

    /// Tells both toys and the page how things stand.
    private func show(connected: Bool) {
        guard let here, let other else { return }
        here.toy.isQuiet = false
        other.toy.isQuiet = true
        here.toy.setLink(port: here.port, peerName: other.toy.selectedDevice.title)
        other.toy.setLink(port: other.port, peerName: here.toy.selectedDevice.title)
        pair = Pair(here: here.toy.selectedDevice, other: other.toy.selectedDevice, connected: connected)
        FriendScreen.shared.show(local: other.toy, connected: connected)
    }
}
