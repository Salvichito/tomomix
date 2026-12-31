import Foundation
import TamaCore

/// A connection that is up, nearby or over the internet: the port for the
/// two toys it is between right now, and moving it to other toys
/// (LinkSwitch). The session that made it (NearbyLinkSession,
/// OnlineLinkSession) carries the messages.
@MainActor
final class LiveLink {
    private(set) var device: TamaDevice
    private let friendTakesTurns: Bool
    private let friendIsQuick: Bool
    private let friendIsQuickNearby: () -> Bool
    private let box: LinkPortBox
    private let signal: @Sendable (Data) -> Void
    /// The two toys, as they are now, have this port. nil: they can't connect.
    private let onPort: (LinkPort?) -> Void
    private var toys: LinkSwitch!

    /// `friendModel`: nil if a nearby phone hasn't said it yet; its app has
    /// checked that the two fit. `friendTakesTurns`, `friendIsQuick`: its
    /// app can (OnlineLinkSession's hello). `friendIsQuickNearby`: the same for
    /// NearbyLinkSession, where the app says it once connected. `signal` carries what the toy
    /// transmits, from the emulator's thread; `say` a LinkSwitch message.
    init(device: TamaDevice, friendModel: String?, friendTakesTurns: Bool = false, friendIsQuick: Bool = false,
         friendIsQuickNearby: @escaping () -> Bool = { false },
         box: LinkPortBox, signal: @escaping @Sendable (Data) -> Void, say: @escaping (Data) -> Void,
         onPort: @escaping (LinkPort?) -> Void) {
        self.device = device
        self.friendTakesTurns = friendTakesTurns
        self.friendIsQuick = friendIsQuick
        self.friendIsQuickNearby = friendIsQuickNearby
        self.box = box
        self.signal = signal
        self.onPort = onPort
        toys = LinkSwitch(model: device.modelID, friendModel: friendModel ?? "",
                          canLink: { NearbyLinkSession.canLink($0, $1) }, say: say) { [weak self] in self?.change($0) }
    }

    var friendModel: String? { toys.friendModel.isEmpty ? nil : toys.friendModel }
    var fits: Bool { friendModel == nil || toys.fits }

    /// The first pair needs no `open`: older apps know nothing else.
    func start() {
        change(fits ? .init(counts: .init(), model: device.modelID, friendModel: toys.friendModel) : nil)
    }

    /// Even to another of the same model: it needs a port of its own.
    func move(to device: TamaDevice) {
        self.device = device
        toys.move(to: device.modelID, evenIfSame: true)
    }

    /// The friend is on another toy now (LinkSwitch.toy).
    func receive(_ message: Data) { toys.receive(message) }

    private func change(_ pair: LinkSwitch.Pair?) {
        guard let pair else {
            box.put(nil)
            onPort(nil)
            return
        }
        // Not the first pair: one phone may not have heard yet what the other's
        // app can. Every later pair comes after both have.
        let quickNearby = pair.counts != .init() && friendIsQuickNearby()
            && LinkPort.isQuickNearby(for: pair.model, with: pair.friendModel)
        let port = LinkPort(window: LinkPort.window(for: pair.model),
                            bursts: LinkPort.burstsOnly(for: pair.model),
                            // Take turns only if both apps can (see LinkPort.takesTurns).
                            turns: LinkPort.alwaysTakesTurns(for: pair.model, with: pair.friendModel)
                                || (friendTakesTurns && LinkPort.takesTurns(for: pair.model, with: pair.friendModel)),
                            quick: quickNearby || (friendIsQuick && LinkPort.isQuick(for: pair.model, with: pair.friendModel)),
                            bareBytes: LinkPort.passesBareBytes(for: pair.model, with: pair.friendModel))
        port.setSendHandler(signal)
        box.put(port, for: pair.counts)
        onPort(port)
    }
}
