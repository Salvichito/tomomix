import Foundation

/// Lets both players move a connection to another of their toys (Android's
/// LinkSwitch.kt, message for message, is the one tested, two against each
/// other).
///
/// Each phone counts its own toys, from 0, the one it connected with. A
/// LinkPort belongs to one pair of toys, so to one pair of counts, and every
/// change starts a new one on both phones. Signals carry no counts of their
/// own: `open` says which pair all signals after it are for, and LinkGate
/// keeps those of any other pair away from the port.
///
/// The messages travel with FriendScreenLogic's, only between apps that say
/// version 2 or later.
@MainActor
final class LinkSwitch {
    /// The sender's toy from now on: its count, then its model.
    nonisolated static let toy: UInt8 = 7
    /// The signals that follow are for this pair: the sender's count, then
    /// the receiver's.
    nonisolated static let open: UInt8 = 8

    /// They wrap around, which is fine: only the newest matters.
    struct Counts: Equatable, Sendable {
        var mine: UInt8 = 0
        var theirs: UInt8 = 0
    }

    struct Pair: Equatable {
        let counts: Counts
        let model: String
        let friendModel: String
    }

    /// The pair in an `open`, as the receiving phone sees it.
    nonisolated static func opened(_ message: Data) -> Counts? {
        let bytes = [UInt8](message)
        guard bytes.count == 3, bytes[0] == open else { return nil }
        return Counts(mine: bytes[2], theirs: bytes[1])
    }

    private(set) var model: String
    private(set) var friendModel: String
    private var counts = Counts()
    private let canLink: (String, String) -> Bool
    private let say: (Data) -> Void
    /// nil: the old port ends, at once. A pair: a new one for these toys.
    /// Without one, the two can't connect.
    private let change: (Pair?) -> Void

    init(model: String, friendModel: String, canLink: @escaping (String, String) -> Bool,
         say: @escaping (Data) -> Void, change: @escaping (Pair?) -> Void) {
        self.model = model
        self.friendModel = friendModel
        self.canLink = canLink
        self.say = say
        self.change = change
    }

    var fits: Bool { canLink(model, friendModel) }

    /// This player is on another toy now.
    func move(to model: String, evenIfSame: Bool = false) {
        guard model != self.model || evenIfSame else { return }
        self.model = model
        counts.mine &+= 1
        say(Data([Self.toy, counts.mine]) + Data(model.utf8))
        start()
    }

    /// A `toy` message.
    func receive(_ message: Data) {
        let bytes = [UInt8](message)
        guard (3...42).contains(bytes.count), bytes[0] == Self.toy else { return }
        counts.theirs = bytes[1]
        friendModel = String(decoding: bytes.dropFirst(2), as: UTF8.self)
        start()
    }

    private func start() {
        // First the old port falls silent: the engine's thread may be
        // transmitting right now, and nothing of it may follow the `open`.
        change(nil)
        guard fits else { return }
        say(Data([Self.open, counts.mine, counts.theirs]))
        change(Pair(counts: counts, model: model, friendModel: friendModel))
    }
}
