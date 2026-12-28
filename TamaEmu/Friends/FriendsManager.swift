import Foundation
import Network
import Observation
import TamaCore
import UIKit

/// The friends list while the app is open: who's there, what this player
/// plays, requests and invitations. Never in the background, and never in
/// the way: without internet it keeps the last list and tries again quietly.
///
/// The connection between two Tamas is still OnlineLinkSession's. Once an
/// invitation is accepted, `link` tells the gallery which side to start.
@MainActor
@Observable
final class FriendsManager {
    static let shared = FriendsManager()

    /// An accepted invitation: open a room for the friend, or join theirs.
    enum LinkStep: Equatable {
        case host(invite: String, device: TamaDevice.ID, friend: String)
        case join(code: String, device: TamaDevice.ID, friend: String)
    }

    struct OpenInvite: Identifiable, Equatable {
        var invite: FriendInvite
        let deadline: Date
        var id: String { invite.id }
        var name: String { invite.friend?.name ?? "" }
        var secondsLeft: Int { max(0, Int(deadline.timeIntervalSinceNow.rounded(.up))) }
    }

    /// The last known list, also while there's no internet.
    private(set) var state: FriendsState?
    private(set) var isOffline = false
    /// Said once on the Friends screen: a removed device, a refused call.
    var notice: String?
    /// How an invitation of ours ended. Also shown in the capsule.
    private(set) var outcome: String?
    private(set) var invites: [OpenInvite] = []
    private(set) var cooldowns: [String: Date] = [:]
    var link: LinkStep?
    /// The avatar's temporary, wider form.
    private(set) var capsule: String?
    /// A tapped friend link, for the Add screen.
    var pendingNumber: String?

    private(set) var key: String?
    private var client: FriendsClient? { key.map(FriendsClient.init) }

    var isSetUp: Bool { key != nil && state != nil }
    /// In good standing and switched on.
    var isOn: Bool { isSetUp && state?.me.disabled == false && state?.me.status == "active" }
    var received: [OpenInvite] { invites.filter { !$0.invite.mine } }
    var sent: OpenInvite? { invites.first { $0.invite.mine } }
    /// The quiet dot.
    var hasNews: Bool { isOn && (!(state?.incoming.isEmpty ?? true) || !received.isEmpty) }

    /// How many friends have Tomomix open, playing or busy. nil when that
    /// can't be known now: not set up, switched off or no internet.
    var onlineCount: Int? {
        guard isOn, !isOffline, let state else { return nil }
        return state.friends.filter { $0.state == .online || $0.state == .busy }.count
    }
    /// "Friends (5)", for the ⋯ menu.
    var title: String {
        let name = String(localized: "Friends")
        return onlineCount.map { "\(name) (\($0))" } ?? name
    }

    private enum Keys { static let state = "friends.state" }

    private init() {
        key = FriendsKey.stored
        if key != nil, let data = UserDefaults.standard.data(forKey: Keys.state) {
            state = try? JSONDecoder().decode(FriendsState.self, from: data)
        }
    }

    private func keep(_ new: FriendsState) {
        var new = new
        if let invite = new.invite { take(invite) }
        new.invite = nil
        new.recovery = nil
        isOffline = false
        guard new != state else { return }
        announce(new)
        state = new
        UserDefaults.standard.set(try? JSONEncoder().encode(new), forKey: Keys.state)
    }

    /// Said on the avatar for a moment: a request that came in, or one of
    /// ours that was accepted. Not over an invitation, which can't wait.
    private func announce(_ new: FriendsState) {
        guard let old = state, received.isEmpty else { return }
        let known = Set(old.incoming.map(\.id)), asked = Set(old.outgoing.map(\.id))
        if let person = new.incoming.first(where: { !known.contains($0.id) }) {
            show(String(localized: "\(person.name) sent you a friend request"), for: 6)
        } else if let person = new.friends.first(where: { asked.contains($0.id) }) {
            show(String(localized: "\(person.name) accepted your friend request"), for: 6)
        }
    }

    private func forget() {
        closeSocket()
        key = nil
        state = nil
        invites = []
        capsule = nil
        FriendsKey.stored = nil
        UserDefaults.standard.removeObject(forKey: Keys.state)
    }

    /// Every signed call goes through here.
    private func ask<Answer: Decodable & Sendable>(_ method: String, _ path: String, _ body: [String: Any]? = nil,
                                        as type: Answer.Type = FriendsAnswer.self) async throws -> Answer {
        guard let client else { throw FriendsError.server("signed_out", seconds: nil, devices: nil) }
        do {
            let answer = try await client.call(method, path, body, as: type)
            isOffline = false
            return answer
        } catch let error as FriendsError {
            if error == .offline { isOffline = true }
            if error.word == "signed_out", client.key == key {
                forget()
                notice = String(localized: "This device is no longer linked to a Friends profile.")
            }
            throw error
        }
    }

    func refresh() async {
        guard key != nil else { return }
        if let new = try? await ask("GET", "me", as: FriendsState.self) { keep(new); goOnline() }
    }

    // MARK: - Setting up

    /// The same key for a second try, in case only the answer got lost.
    @ObservationIgnored private var newKey = FriendsKey.make()
    private var thisDevice: [String: Any] { ["platform": "ios", "deviceName": UIDevice.current.name] }

    private func enter(_ path: String, _ body: [String: Any]) async throws {
        let entered = try await FriendsClient(key: newKey).call("POST", path, body.merging(thisDevice) { $1 }, as: FriendsState.self)
        FriendsKey.stored = newKey
        key = newKey
        newKey = FriendsKey.make()
        notice = nil
        keep(entered)
        start()
    }

    func create(nickname: String, avatar: FriendAvatar) async throws {
        try await enter("profile", ["nickname": TamaNames.capitalized(nickname), "avatar": Self.json(avatar), "rules": true])
        justCreated = true
    }

    /// A new profile: the Friends screen mentions the recovery code, once.
    var justCreated = false

    func preview(pairCode: String) async throws -> FriendsAnswer {
        try await FriendsClient(key: newKey).call("GET", "pair/\(pairCode)")
    }

    func preview(recoveryCode: String) async throws -> FriendsAnswer {
        try await FriendsClient(key: newKey).call("POST", "recover", ["code": recoveryCode, "preview": true].merging(thisDevice) { $1 })
    }

    func linkHere(pairCode: String) async throws { try await enter("pair/\(pairCode)", [:]) }

    /// `retire`: the device to let go when the profile already has five.
    func restore(recoveryCode: String, retire: String? = nil) async throws {
        var body: [String: Any] = ["code": recoveryCode]
        if let retire { body["retire"] = retire }
        try await enter("recover", body)
    }

    private static func json(_ avatar: FriendAvatar) -> [String: String] {
        ["color": avatar.color, "eyes": avatar.eyes, "nose": avatar.nose, "mouth": avatar.mouth]
    }

    // MARK: - My profile

    func change(nickname: String? = nil, avatar: FriendAvatar? = nil) async throws {
        var body: [String: Any] = [:]
        if let nickname { body["nickname"] = TamaNames.capitalized(nickname) }
        if let avatar { body["avatar"] = Self.json(avatar) }
        keep(try await ask("PATCH", "me", body, as: FriendsState.self))
        start()
    }

    /// appearOffline, requestsOpen or disabled.
    func turn(_ setting: String, _ on: Bool) async throws {
        keep(try await ask("PATCH", "me", [setting: on], as: FriendsState.self))
        if state?.me.disabled == true { closeSocket(); invites = [] } else { start() }
    }

    func newNumber() async throws { _ = try await ask("POST", "me/number"); await refresh() }
    func recoveryCode(new: Bool = false) async throws -> String { try await ask(new ? "POST" : "GET", "me/recovery").recovery ?? "" }
    func pairCode() async throws -> FriendsAnswer { try await ask("POST", "pair") }
    func cancelPairCode() async { _ = try? await ask("DELETE", "pair") }
    func rename(_ device: FriendDevice, to name: String) async throws {
        keep(try await ask("PATCH", "devices/\(device.id)", ["name": name], as: FriendsState.self))
    }

    func remove(_ device: FriendDevice) async throws {
        _ = try await ask("DELETE", "devices/\(device.id)")
        if device.thisDevice == true { forget() } else { await refresh() }
    }

    func deleteProfile() async throws {
        _ = try await ask("DELETE", "me")
        forget()
    }

    // MARK: - Friends

    /// True when that made them friends at once (their request was waiting).
    func add(number: String) async throws -> Bool {
        let answer = try await ask("POST", "requests", ["number": number])
        await refresh()
        return answer.result == "friends"
    }

    func accept(_ person: FriendPerson) async throws { _ = try await ask("POST", "requests/\(person.id)/accept"); await refresh() }
    /// Declines a request, or cancels our own.
    func dropRequest(_ person: FriendPerson) async throws { _ = try await ask("DELETE", "requests/\(person.id)"); await refresh() }
    func unfriend(_ person: FriendPerson) async throws { _ = try await ask("DELETE", "friends/\(person.id)"); await refresh() }

    func block(_ person: FriendPerson, changeNumber: Bool = false) async throws {
        _ = try await ask("POST", "blocks", ["id": person.id, "changeNumber": changeNumber])
        invites.removeAll { $0.invite.friend?.id == person.id }
        await refresh()
    }

    func blocked() async throws -> [FriendPerson] { try await ask("GET", "blocks").blocked ?? [] }
    func unblock(_ person: FriendPerson) async throws { _ = try await ask("DELETE", "blocks/\(person.id)") }
    /// nickname, harassment or other.
    func report(_ person: FriendPerson, reason: String) async throws { _ = try await ask("POST", "reports", ["id": person.id, "reason": reason]) }

    // MARK: - Invitations

    /// Which Tama plays in an invitation answered or sent on this phone.
    @ObservationIgnored private var chosen: [String: TamaDevice.ID] = [:]
    /// Observed: the invitation's row says "Connecting…" from this.
    private var acceptedAt: [String: Date] = [:]
    @ObservationIgnored private var linked: Set<String> = []
    @ObservationIgnored private var watching: Task<Void, Never>?
    /// How invitations of ours ended that we don't know yet: the friend's
    /// phone can be faster than the answer to our own call.
    @ObservationIgnored private var early: [String: FriendInvite] = [:]

    func cooldown(for person: FriendPerson) -> Int {
        cooldowns[person.id].map { max(0, Int($0.timeIntervalSinceNow.rounded(.up))) } ?? 0
    }

    func invite(_ person: FriendPerson, with device: TamaDevice) async throws {
        // One connection at a time.
        guard !busy else { throw FriendsError.server("one_at_a_time", seconds: nil, devices: nil) }
        outcome = nil
        early = [:]
        do {
            guard let invite = try await ask("POST", "invites", ["friend": person.id, "model": device.modelID]).invite else {
                throw FriendsError.server("trouble", seconds: nil, devices: nil)
            }
            if invite.mine { chosen[invite.id] = device.id }
            let now = early.removeValue(forKey: invite.id) ?? invite
            if ["open", "accepted"].contains(now.state) { take(now) } else { ended(now.state, friend: person.id, name: person.name) }
            // Theirs, sent just before ours, with a Tama nothing here connects with.
            if !invite.mine, Self.fitting(invite.model).isEmpty { sayCant(person) }
        } catch let error as FriendsError {
            if case .server("cooldown", let seconds, _) = error {
                cooldowns[person.id] = Date(timeIntervalSinceNow: Double(seconds ?? 60))
            } else if error.word == "unavailable" {
                outcome = String(localized: "\(person.name) is unavailable.")
                await refresh()
            } else {
                throw error
            }
        }
    }

    func cancelInvite() async {
        guard let sent else { return }
        invites.removeAll { $0.id == sent.id }
        if let friend = sent.invite.friend { cooldowns[friend.id] = Date(timeIntervalSinceNow: 60) }
        _ = try? await ask("POST", "invites/\(sent.id)/cancel")
    }

    func accept(_ open: OpenInvite, with device: TamaDevice) async throws {
        chosen[open.id] = device.id
        acceptedAt[open.id] = Date()
        do {
            if let invite = try await ask("POST", "invites/\(open.id)/accept", ["model": device.modelID]).invite { take(invite) }
        } catch {
            acceptedAt[open.id] = nil
            if (error as? FriendsError)?.word == "no_invite" { invites.removeAll { $0.id == open.id }; settleCapsule() }
            throw error
        }
    }

    func decline(_ open: OpenInvite) async {
        invites.removeAll { $0.id == open.id }
        settleCapsule()
        _ = try? await ask("POST", "invites/\(open.id)/decline")
    }

    /// Connected to someone: one answered now would cut that connection.
    private func closeInvites() {
        for open in received where acceptedAt[open.id] == nil { Task { await decline(open) } }
        if sent != nil { Task { await cancelInvite() } }
    }

    /// The room for an accepted invitation is open: the friend may come in.
    func opened(room code: String, for invite: String) async {
        for _ in 0..<3 {
            do { _ = try await ask("POST", "invites/\(invite)/room", ["code": code]); return } catch FriendsError.offline {
                try? await Task.sleep(for: .seconds(1))
            } catch { return }
        }
    }

    /// The owned Tamas that connect with this model.
    static func fitting(_ model: String?) -> [TamaDevice] {
        GalleryViewModel.shared.ownedDevices.filter { device in
            guard NearbyLinkSession.supports(device) else { return false }
            return model.map { NearbyLinkSession.canLink(device.modelID, $0) } ?? true
        }
    }

    /// Those that connect with something this friend has. All of them while
    /// that isn't known.
    static func fitting(with person: FriendPerson) -> [TamaDevice] {
        guard let toys = person.toys else { return fitting(nil) }
        return fitting(nil).filter { device in toys.contains { NearbyLinkSession.canLink(device.modelID, $0) } }
    }

    private func take(_ invite: FriendInvite) {
        let known = invites.firstIndex { $0.id == invite.id }
        let name = invite.friend?.name ?? String(localized: "Player")
        switch invite.state {
        case "open":
            guard known == nil else { return }
            if !invite.mine, Self.fitting(invite.model).isEmpty {
                // Nothing here connects with it: say so, without a word.
                Task { _ = try? await ask("POST", "invites/\(invite.id)/cant") }
                return
            }
            if busy, !invite.mine {
                // On its way while we connected to someone else.
                Task { _ = try? await ask("POST", "invites/\(invite.id)/decline") }
                return
            }
            invites.append(OpenInvite(invite: invite, deadline: Date(timeIntervalSinceNow: Double(invite.seconds))))
            if !invite.mine { show(String(localized: "\(name) wants to connect"), for: 6) }
            watch()
        case "accepted":
            // Never over a connection that began in the meantime.
            guard let device = chosen[invite.id], !linked.contains(invite.id), !busy else {
                acceptedAt[invite.id] = nil
                if let known { invites.remove(at: known) }
                return
            }
            if invite.mine {
                linked.insert(invite.id)
                invites.removeAll { $0.id == invite.id }
                link = .host(invite: invite.id, device: device, friend: name)
            } else if let code = invite.code {
                linked.insert(invite.id)
                acceptedAt[invite.id] = nil
                invites.removeAll { $0.id == invite.id }
                link = .join(code: code, device: device, friend: name)
            } else {
                watch()
            }
        default:
            invites.removeAll { $0.id == invite.id }
            acceptedAt[invite.id] = nil
            settleCapsule()
            guard invite.mine else { return }
            if known != nil { ended(invite.state, friend: invite.friend?.id, name: name) } else { early[invite.id] = invite }
        }
    }

    /// An invitation of ours is over, without a connection.
    private func ended(_ state: String, friend: String?, name: String) {
        if state == "unavailable", let friend { cooldowns[friend] = Date(timeIntervalSinceNow: 60) }
        say(state == "cant" ? Self.cant(name) : String(localized: "\(name) is unavailable."))
    }

    private static func cant(_ name: String) -> String { String(localized: "\(name) has no Tama that connects with yours.") }
    /// Connect was tapped, and nothing here connects with what they have.
    func sayCant(_ person: FriendPerson) { outcome = Self.cant(person.name) }

    private func say(_ text: String) {
        outcome = text
        show(text, for: 4)
    }

    /// Joined by now: waiting for the sender's room.
    var isAnswering: Bool { invites.contains { acceptedAt[$0.id] != nil } }

    /// Looks after open invitations: they run out, and a lost message is
    /// made up for by asking.
    private func watch() {
        guard watching == nil else { return }
        watching = Task {
            var tick = 0
            while !Task.isCancelled, !invites.isEmpty {
                try? await Task.sleep(for: .seconds(1))
                tick += 1
                for open in invites {
                    if let since = acceptedAt[open.id] {
                        if since.timeIntervalSinceNow < -25 {
                            acceptedAt[open.id] = nil
                            invites.removeAll { $0.id == open.id }
                            say(String(localized: "Couldn't connect to \(open.name). Try again."))
                            continue
                        }
                    } else if open.deadline.timeIntervalSinceNow < -3 {
                        invites.removeAll { $0.id == open.id }
                        settleCapsule()
                        if open.invite.mine, let friend = open.invite.friend {
                            cooldowns[friend.id] = Date(timeIntervalSinceNow: 57)
                            say(String(localized: "\(open.name) is unavailable."))
                        }
                        continue
                    }
                    if tick % 5 == 0, let now = try? await ask("GET", "invites/\(open.id)").invite { take(now) }
                }
            }
            watching = nil
        }
    }

    @ObservationIgnored private var capsuleTask: Task<Void, Never>?

    private func show(_ text: String, for seconds: Double) {
        capsule = text
        UIAccessibility.post(notification: .announcement, argument: text)
        capsuleTask?.cancel()
        capsuleTask = Task {
            try? await Task.sleep(for: .seconds(seconds))
            if !Task.isCancelled { capsule = nil }
        }
    }

    private func settleCapsule() { if received.isEmpty { capsule = nil } }
    func clearOutcome() { outcome = nil }
    /// The sheet to pick a Tama is open or still closing: an alert now would
    /// be lost with it.
    var isChoosing = false

    // MARK: - Being online

    @ObservationIgnored private var socket: URLSessionWebSocketTask?
    @ObservationIgnored private var inFront = false
    @ObservationIgnored private var pinging: Task<Void, Never>?
    @ObservationIgnored private var retrying: Task<Void, Never>?
    @ObservationIgnored private var tries = 0
    @ObservationIgnored private var answered = true
    @ObservationIgnored private var monitor: NWPathMonitor?

    /// The app came to the front.
    func appOpened() {
        inFront = true
        if monitor == nil {
            let monitor = NWPathMonitor()
            monitor.pathUpdateHandler = { path in
                guard path.status == .satisfied else { return }
                Task { @MainActor in
                    let friends = FriendsManager.shared
                    guard friends.isOffline || friends.socket == nil else { return }
                    friends.tries = 0
                    friends.start()
                }
            }
            monitor.start(queue: .global(qos: .utility))
            self.monitor = monitor
        }
        guard key != nil else { return }
        tries = 0
        start()
    }

    func appLeft() {
        inFront = false
        guard let socket else { return }
        // A moment to say goodbye, so friends see it at once.
        endGoodbye()
        goodbye = UIApplication.shared.beginBackgroundTask { FriendsManager.shared.endGoodbye() }
        socket.cancel(with: .normalClosure, reason: nil)
        closeSocket()
        Task {
            try? await Task.sleep(for: .seconds(1))
            endGoodbye()
        }
    }

    @ObservationIgnored private var goodbye = UIBackgroundTaskIdentifier.invalid

    private func endGoodbye() {
        guard goodbye != .invalid else { return }
        UIApplication.shared.endBackgroundTask(goodbye)
        goodbye = .invalid
    }

    private func start() {
        guard inFront, socket == nil, let client else { return }
        retrying?.cancel()
        retrying = nil
        Task {
            await refresh()
            guard inFront, socket == nil, key == client.key else { return }
            if isOffline { retryLater() } else { goOnline() }
        }
    }

    /// Opens the socket if there should be one. Also after every refresh:
    /// Friends may have been turned back on from another device.
    private func goOnline() {
        guard inFront, socket == nil, isOn, !isOffline, let client else { return }
        retrying?.cancel()
        retrying = nil
        let socket = client.live()
        self.socket = socket
        answered = true
        told = nil
        toldToys = nil
        socket.resume()
        listen(on: socket)
        tellPlaying()
        tellToys()
        pinging?.cancel()
        pinging = Task {
            var pings = 0
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(12))
                guard !Task.isCancelled, socket === self.socket else { return }
                guard answered else { return dropped(socket) }
                answered = false
                try? await socket.send(.string("ping"))
                // Every 5 minutes, in case a phone vanished without a word.
                pings += 1
                if pings % 25 == 0, state?.friends.isEmpty == false { await refresh() }
            }
        }
    }

    private func closeSocket() {
        pinging?.cancel()
        retrying?.cancel()
        retrying = nil
        let old = socket
        socket = nil
        old?.cancel(with: .normalClosure, reason: nil)
    }

    private func dropped(_ old: URLSessionWebSocketTask) {
        guard old === socket else { return }
        let code = old.closeCode.rawValue
        closeSocket()
        guard inFront else { return }
        if code == 4001 { Task { await refresh() } } else if code != 4000 { retryLater() }
    }

    private func retryLater() {
        let delay = min(2 << min(tries, 5), 60)
        tries += 1
        retrying?.cancel()
        retrying = Task {
            try? await Task.sleep(for: .seconds(delay))
            if !Task.isCancelled { retrying = nil; start() }
        }
    }

    private func listen(on task: URLSessionWebSocketTask) {
        task.receive { result in
            Task { @MainActor in
                guard task === self.socket else { return }
                switch result {
                case .success(let message):
                    self.tries = 0
                    self.answered = true
                    if case .string(let text) = message { self.heard(text) }
                    self.listen(on: task)
                case .failure:
                    self.dropped(task)
                }
            }
        }
    }

    private struct Message: Decodable {
        let t: String
        let invite: FriendInvite?
        let id: String?
        let state: FriendPerson.State?
    }

    private func heard(_ text: String) {
        guard text != "pong", let message = try? JSONDecoder().decode(Message.self, from: Data(text.utf8)) else { return }
        switch message.t {
        case "news": Task { await refresh() }
        case "invite": message.invite.map(take)
        case "friend":
            // One came or left. What they play is asked for with the list.
            if var new = state, let index = new.friends.firstIndex(where: { $0.id == message.id }) {
                new.friends[index].state = message.state
                keep(new)
            }
        case "passive":
            // Another phone of ours was touched last; the next press here
            // takes over again.
            told = nil
            settled = false
        default: break
        }
    }

    // MARK: - What's being played

    @ObservationIgnored private var page: String?
    /// Really played: a button was pressed, or the page stayed a while.
    @ObservationIgnored private var settled = false
    /// Connected to someone, nearby or online. Observed: Connect is off then.
    private(set) var busy = false
    @ObservationIgnored private var told: String?
    @ObservationIgnored private var settling: Task<Void, Never>?

    /// Swiping past a Tama doesn't count as playing it.
    func pageShown(_ model: String?) {
        settling?.cancel()
        guard let model else { return }
        if page != model { page = model; settled = false }
        settling = Task {
            try? await Task.sleep(for: .seconds(10))
            guard !Task.isCancelled else { return }
            settled = true
            tellPlaying()
        }
    }

    /// A button was pressed.
    func touched() {
        guard socket != nil, !settled || told == nil else { return }
        settled = true
        tellPlaying()
    }

    func connected(_ now: Bool) {
        guard busy != now else { return }
        busy = now
        if now {
            settled = true
            closeInvites()
        }
        tellPlaying()
    }

    @ObservationIgnored private var toldToys: String?

    /// One Tama of each kind that connects, so friends are only offered what
    /// both have. Told on every new socket and when the Tamas change.
    func tellToys() {
        guard let socket else { return }
        var kinds: Set<String> = []
        let models = Self.fitting(nil).map(\.modelID).sorted().filter { kinds.insert(NearbyLinkSession.family(of: $0)).inserted }
        let text = "{\"t\":\"toys\",\"models\":[\(models.map { "\"\($0)\"" }.joined(separator: ","))]}"
        guard text != toldToys else { return }
        toldToys = text
        socket.send(.string(text)) { _ in }
    }

    private func tellPlaying() {
        guard let socket, settled, let page else { return }
        let text = "{\"t\":\"play\",\"model\":\"\(page)\",\"busy\":\(busy)}"
        guard text != told else { return }
        told = text
        socket.send(.string(text)) { _ in }
    }
}
