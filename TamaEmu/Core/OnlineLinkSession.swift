import Foundation
import Observation
import UIKit
import TamaCore

/// Connects one Tama to a friend's anywhere over the internet -- the
/// far-away twin of NearbyLinkSession, and the same on iPhone and Android
/// so the two can play together.
///
/// It goes through Tomomix's own small relay (Server/relay): the inviter
/// gets a 6-letter code and a link to share however they like; the friend
/// taps the link (or types the code) and both phones are put in one room.
/// No accounts, nothing stored: the relay only hands each phone's messages
/// to the other.
///
/// Everything past "who is on the other end" is shared with Connect
/// Nearby: the Tama only ever sees a LinkPort, and LinkPort's frame
/// lockstep is what makes distance harmless -- a slow connection makes
/// the few seconds of an exchange run slower, it doesn't garble it.
///
/// On the wire (identical on Android, see OnlineLink.kt): binary messages
/// are [0x01 + LinkPort bytes], [0x02 + hello JSON {dev, title}] or [0x05 +
/// FriendScreenLogic or LinkSwitch bytes]; text
/// messages come from the relay ({"t":"room","code"}, {"t":"peer"},
/// {"t":"seat","key"}, {"t":"away"}; see Server/relay/src/index.js).
@MainActor
@Observable
final class OnlineLinkSession: NSObject {
    enum Phase: Equatable {
        case idle
        /// Asking the relay for a code.
        case opening
        /// Waiting for a friend to use this code.
        case waitingForFriend(code: String)
        /// Answering a friend's code.
        case joining(code: String)
        /// Both phones are in; swapping hellos.
        case connecting
        case connected(name: String)
        /// One of the two phones dropped out (its app left the screen) and
        /// may return.
        case reconnecting(name: String)
    }

    private(set) var phase: Phase = .idle
    private(set) var notice: String?
    /// The Tama this session is for: the one it started with, then the one
    /// the player moved on to (pageShown).
    private(set) var device: TamaDevice?
    /// The other side's model, once its hello has arrived.
    private(set) var peerDeviceID: String?
    /// A friend's invite link was opened: the gallery picks a Tama and
    /// opens Connect on it, and the sheet calls acceptPendingInvite.
    private(set) var pendingInvite: Invite?
    var hasPendingInvite: Bool { pendingInvite != nil }

    struct Invite: Equatable {
        let code: String
        /// The inviter's model, when the link says, to pick a Tama that
        /// can connect with it.
        let modelID: String?
    }

    var isConnected: Bool {
        if case .connected = phase { return true }
        return false
    }

    var isActive: Bool { phase != .idle }
    /// Connected, or waiting for one of the two phones to come back.
    var isLinked: Bool { isConnected || isReconnecting }

    /// Set when this connection is with someone from the friends list: the
    /// name to show for them, and, on the inviting side, the accepted
    /// invitation that waits for this room's code (FriendsManager).
    private(set) var friendName: String?
    private(set) var friendInvite: String?
    private var friendTimeout: Task<Void, Never>?

    private func expect(friend: String?, invite: String?) {
        friendName = friend
        friendInvite = invite
        guard let friend else { return }
        // Both phones are there already, so this takes seconds or fails.
        friendTimeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(30))
            guard !Task.isCancelled, let self, !self.isLinked else { return }
            self.teardown()
            self.notice = String(localized: "Couldn't connect to \(friend). Try again.")
        }
    }

    private var isReconnecting: Bool { Self.isReconnecting(phase) }
    private static func isReconnecting(_ phase: Phase) -> Bool {
        if case .reconnecting = phase { return true }
        return false
    }

    /// Set when a dropped connection wasn't picked up again in time, for
    /// the gallery to say so; it clears it.
    var lostMessage: String?

    private var isWaitingForFriend: Bool {
        if case .waitingForFriend = phase { return true }
        return false
    }

    /// The link to share while waiting for a friend.
    var inviteURL: URL? {
        guard case .waitingForFriend(let code) = phase else { return nil }
        return Self.inviteURL(code: code, modelID: device?.modelID)
    }

    // MARK: - Where the relay is

    /// The relay's address (Server/relay, deployed with `npm run deploy`).
    static let defaultRelay = URL(string: "https://relay.tomomix-relay.workers.dev")!

    /// Debug builds can be pointed at a relay running on the Mac with
    /// tomomix://devrelay?url=http://127.0.0.1:8787 (`npm run dev`).
    static var relay: URL {
        #if DEBUG
        if let s = UserDefaults.standard.string(forKey: "online.devRelay"), let url = URL(string: s) { return url }
        #endif
        return defaultRelay
    }

    static func inviteURL(code: String, modelID: String?) -> URL? {
        var parts = URLComponents(url: relay.appendingPathComponent("j/\(code)"), resolvingAgainstBaseURL: false)
        if let modelID { parts?.queryItems = [URLQueryItem(name: "m", value: modelID)] }
        return parts?.url
    }

    /// An invite inside a link: https://<relay>/j/CODE?m=model, or
    /// tomomix://join?code=CODE&m=model from the invite page's button.
    static func invite(from url: URL) -> Invite? {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        let model = parts.queryItems?.first { $0.name == "m" }?.value
        var code: String?
        if url.scheme == "tomomix", url.host == "join" {
            code = parts.queryItems?.first { $0.name == "code" }?.value
        } else if url.scheme == "https" || url.scheme == "http" {
            let path = url.pathComponents
            if path.count == 3, path[1] == "j" { code = path[2] }
        }
        guard let code = code.flatMap(normalizedCode) else { return nil }
        return Invite(code: code, modelID: model)
    }

    /// Upper-cased, six letters, or nil.
    static func normalizedCode(_ text: String) -> String? {
        let code = text.uppercased().filter { !$0.isWhitespace && $0 != "-" }
        guard code.count == 6, code.allSatisfy({ $0.isASCII && $0.isLetter }) else { return nil }
        return code
    }

    /// Debug: tomomix://devrelay?url=... (empty url = back to the real one).
    static func handleDevRelayLink(_ url: URL) -> Bool {
        #if DEBUG
        guard url.scheme == "tomomix", url.host == "devrelay" else { return false }
        let value = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "url" }?.value
        UserDefaults.standard.set(value?.isEmpty == false ? value : nil, forKey: "online.devRelay")
        return true
        #else
        return false
        #endif
    }

    private nonisolated static let infraredMessage: UInt8 = 0x01
    private nonisolated static let helloMessage: UInt8 = 0x02
    /// What FriendScreen says. Older apps skip it. The same on Android.
    private nonisolated static let screenMessage: UInt8 = 0x05

    private var socket: URLSessionWebSocketTask?
    /// Told whenever a Tama gets a port (or none, if the two can't connect)
    /// and the other player's name, or loses the connection (nil, nil).
    private var onLinkChange: ((TamaDevice, LinkPort?, String?) -> Void)?
    private var live: LiveLink?
    /// The Tama whose page the player is on (pageShown).
    private var wanted: TamaDevice?
    private var sentHello = false
    private var keepAlive: Timer?
    @ObservationIgnored private nonisolated let portBox = LinkPortBox()
    /// Lets this phone come back to its own invite (/ws/rehost) after the
    /// connection dropped -- which it does as soon as the player switches
    /// to another app to send the code.
    private var resumeKey: String?
    private var reconnectAttempts = 0
    private var reconnectTask: Task<Void, Never>?
    /// The room's code, and whether both apps can return to it after a drop
    /// (/ws/back, with resumeKey), as the relay's "peer" says.
    private var roomCode: String?
    private var canReturn = false
    /// How long a dropped connection is waited for (relay: RETURN_MINUTES).
    private static let returnTime: Duration = .seconds(120)
    private var giveUpTask: Task<Void, Never>?
    private var pongDue = false

    override init() {
        super.init()
        NotificationCenter.default.addObserver(self, selector: #selector(appWillEnterForeground),
                                               name: UIApplication.willEnterForegroundNotification, object: nil)
    }

    /// Back from sending the code: the socket was almost certainly cut
    /// while the app was in the background, so pick the invite up again
    /// at once (harmless if it was still alive -- the relay swaps it).
    @objc private func appWillEnterForeground() {
        guard resumeKey != nil else { return }
        if isWaitingForFriend {
            reconnectAttempts = 0
            rehost()
        } else if isReconnecting, canReturn {
            reconnectAttempts = 0
            goBack()
        } else if isConnected, canReturn, let socket {
            // Perhaps cut while away without this phone noticing: ask.
            pongDue = true
            socket.send(.string("ping")) { _ in }
            Task { [weak self] in
                try? await Task.sleep(for: .seconds(3))
                guard let self, self.pongDue, socket === self.socket else { return }
                self.linkLost()
                self.goBack()
            }
        }
    }

    /// The connection is down, on either side, and may come back.
    private func linkLost() {
        guard case .connected(let name) = phase else { return }
        // Not clear(): the friend's first signals may be in already.
        portBox.put(nil)
        reconnect(name)
        giveUpTask?.cancel()
        giveUpTask = Task { [weak self] in
            try? await Task.sleep(for: Self.returnTime)
            guard !Task.isCancelled else { return }
            self?.returnFailed()
        }
    }

    private func reconnect(_ name: String) {
        live = nil
        sentHello = false
        phase = .reconnecting(name: name)
        FriendScreen.shared.stop(lost: true)
        if let device { onLinkChange?(device, nil, name) }
        follow()
    }

    private func returnFailed() {
        guard isReconnecting else { return }
        teardown()
        notice = String(localized: "The connection to your friend ended.")
        lostMessage = notice
    }

    /// Return to a connection this phone dropped out of.
    private func goBack() {
        guard isReconnecting, let code = roomCode, let key = resumeKey else { return }
        reconnectTask?.cancel()
        reconnectTask = nil
        dropSocket()
        open(path: "ws/back/\(code)", query: Self.keyQuery(key))
    }

    // MARK: - Driving it

    /// A friend's invite link was opened.
    func receivedInvite(_ invite: Invite) {
        // Busy with another friend: don't drop them for a second link.
        if isActive, !isWaitingForFriend {
            notice = String(localized: "Disconnect first to answer a new invite.")
            return
        }
        pendingInvite = invite
    }

    /// "Invite a Friend" in the Connect sheet: get a code to share.
    /// With `friend` and `invite`, for an accepted Friends invitation.
    func inviteFriend(for device: TamaDevice, friend: String? = nil, invite: String? = nil,
                      onLinkChange: @escaping (TamaDevice, LinkPort?, String?) -> Void) {
        guard !isConnected else { return }
        teardown()
        LocalLink.shared.stop()
        expect(friend: friend, invite: invite)
        self.device = device
        wanted = device
        self.onLinkChange = onLinkChange
        notice = nil
        phase = .opening
        open(path: "ws/new", query: "resume=1&back=1")
    }

    /// "Join with Code", or a tapped invite link.
    func join(code: String, for device: TamaDevice, friend: String? = nil, onLinkChange: @escaping (TamaDevice, LinkPort?, String?) -> Void) {
        guard !isConnected, let code = Self.normalizedCode(code) else { return }
        teardown()
        LocalLink.shared.stop()
        expect(friend: friend, invite: nil)
        self.device = device
        wanted = device
        self.onLinkChange = onLinkChange
        notice = nil
        phase = .joining(code: code)
        roomCode = code
        open(path: "ws/join/\(code)", query: "back=1")
    }

    /// The Connect sheet opened because of a tapped invite link.
    func acceptPendingInvite(for device: TamaDevice, onLinkChange: @escaping (TamaDevice, LinkPort?, String?) -> Void) {
        guard let invite = pendingInvite else { return }
        pendingInvite = nil
        if let model = invite.modelID, !NearbyLinkSession.canLink(device.modelID, model) {
            teardown()
            notice = String(localized: "That invite is for a Tama that can't connect with your \(device.title).")
            return
        }
        join(code: invite.code, for: device, onLinkChange: onLinkChange)
    }

    /// The invite was for a Tama this player doesn't have.
    func dropPendingInvite(because reason: String) {
        pendingInvite = nil
        notice = reason
    }

    /// Disconnect and stop everything.
    func end() {
        teardown()
    }

    /// The sheet closed: a half-made connection isn't worth keeping, but
    /// a code a friend may still be about to use is.
    func sheetDidClose() {
        if phase == .opening || phase == .connecting { teardown() }
        if case .joining = phase { teardown() }
    }

    // MARK: - Moving to another Tama

    /// The player has settled on this Tama's page: the connection moves
    /// there, if the friend's app can follow.
    func pageShown(_ page: TamaDevice) {
        guard isActive else { return }
        wanted = page
        follow()
    }

    private func follow() {
        guard let wanted, let device, wanted.id != device.id else { return }
        if let live, isConnected {
            guard FriendScreen.shared.friendSwitches else { return }
            onLinkChange?(device, nil, nil)
            self.device = wanted
            FriendScreen.shared.moved(to: wanted.id)
            live.move(to: wanted)
        } else if case .reconnecting(let name) = phase, FriendScreen.shared.isEverywhere, !sentHello {
            // The hello will say it. Once that is out, it waits for the connection.
            onLinkChange?(device, nil, nil)
            self.device = wanted
            onLinkChange?(wanted, nil, name)
        }
    }

    private func didReceiveScreenMessage(_ body: Data) {
        guard body.first == LinkSwitch.toy else {
            FriendScreen.shared.receive(body)
            follow()
            return
        }
        guard let live else { return }
        let title = FriendScreen.shared.title
        live.receive(body)
        FriendScreen.shared.friendMoved(from: title)
    }

    /// The two toys now have this port, or can't connect (nil).
    private func linked(_ port: LinkPort?, _ live: LiveLink) {
        guard let device else { return }
        let model = live.friendModel ?? ""
        let title = DeviceCatalog.findModel(model)?.modelTitle ?? String(localized: "a different device")
        let name = friendName ?? String(localized: "your friend's \(title)")
        if peerDeviceID != model { peerDeviceID = model }
        if phase != .connected(name: name) { phase = .connected(name: name) }
        FriendScreen.shared.linked(port: port, peerName: name, friendModel: model, fits: live.fits)
        onLinkChange?(device, port, name)
    }

    // MARK: - Steps

    private func open(path: String, query: String? = nil) {
        let url = Self.relay.appendingPathComponent(path)
        var parts = URLComponents(url: url, resolvingAgainstBaseURL: false)!
        parts.scheme = parts.scheme == "http" ? "ws" : "wss"
        parts.percentEncodedQuery = query
        keepAlive?.invalidate()
        let task = URLSession.shared.webSocketTask(with: parts.url!)
        socket = task
        task.resume()
        receive(on: task)
        // Mobile networks drop connections that go quiet; the relay
        // answers "ping" without waking anything up.
        keepAlive = Timer.scheduledTimer(withTimeInterval: 20, repeats: true) { [weak task] _ in
            task?.send(.string("ping")) { _ in }
        }
    }

    private nonisolated func receive(on task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            guard let self else { return }
            switch result {
            case .success(.data(let data)):
                guard let first = data.first else { break }
                if first == Self.infraredMessage {
                    // Straight into the port, off the main thread, like Nearby.
                    self.portBox.receive(Data(data.dropFirst()))
                } else if first == Self.helloMessage {
                    let body = Data(data.dropFirst())
                    Task { @MainActor in
                        guard task === self.socket else { return }
                        self.didReceiveHello(body)
                    }
                } else if first == Self.screenMessage {
                    let body = Data(data.dropFirst())
                    if let pair = LinkSwitch.opened(body) {
                        // In its place among the signals.
                        self.portBox.opened(pair)
                        break
                    }
                    Task { @MainActor in
                        guard task === self.socket else { return }
                        self.didReceiveScreenMessage(body)
                    }
                }
            case .success(.string(let text)):
                if text.contains("\"peer\"") {
                    // A fresh start on both sides. Here, not on the main
                    // actor: the friend's first frames may follow at once.
                    self.portBox.clear()
                    self.portBox.expectPort()
                }
                Task { @MainActor in
                    guard task === self.socket else { return }
                    self.didReceiveRelayMessage(text)
                }
            case .success:
                break
            case .failure:
                let code = task.closeCode.rawValue
                Task { @MainActor in
                    guard task === self.socket else { return }
                    self.didClose(code: code)
                }
                return
            }
            self.receive(on: task)
        }
    }

    private func didReceiveRelayMessage(_ text: String) {
        if text == "pong" {
            pongDue = false
            return
        }
        guard let data = text.data(using: .utf8),
              let message = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let kind = message["t"] as? String else { return }
        switch kind {
        case "room":
            if let key = message["key"] as? String { resumeKey = key }
            reconnectAttempts = 0
            if phase == .opening, let code = message["code"] as? String {
                roomCode = code
                phase = .waitingForFriend(code: code)
            }
        case "seat":
            resumeKey = message["key"] as? String
        case "away":
            linkLost()
        case "peer":
            canReturn = message["back"] as? Bool ?? false
            // Again, after one of the two returned: both start afresh.
            if case .connected(let name) = phase { reconnect(name) }
            if !isReconnecting { phase = .connecting }
            sentHello = false
            sendHello()
        default:
            break
        }
    }

    private func sendHello() {
        guard let socket, !sentHello, let device else { return }
        sentHello = true
        // "lk":"t1" = this app can take turns (LinkPort.takesTurns). A string:
        // older apps read the hello as [String: String].
        // "sw":"1" = it can connect the quick way (LinkPort.isQuick). Raise it
        // if the messages of link_swap.c ever change.
        // "fs":"2" = it can move the connection to another toy (LinkSwitch).
        // The toy's own name, never the player's name for it.
        let hello = ["dev": device.modelID, "title": device.modelTitle, "lk": "t1", "sw": "1", "fs": "2"]
        guard let body = try? JSONSerialization.data(withJSONObject: hello) else { return }
        var message = Data([Self.helloMessage])
        message.append(body)
        socket.send(.data(message)) { _ in }
    }

    private func didReceiveHello(_ body: Data) {
        guard phase == .connecting || isReconnecting, let socket, let device else { return }
        let info = (try? JSONSerialization.jsonObject(with: body)) as? [String: String] ?? [:]
        let theirDevice = info["dev"] ?? ""
        // Older apps send the player's own name for it: go by the model.
        let title = DeviceCatalog.findModel(theirDevice)?.modelTitle ?? String(localized: "a different device")
        // If both apps can move on to other toys, these two needn't fit.
        let switches = (info["fs"].flatMap { Int($0) } ?? 0) >= 2
        guard switches || NearbyLinkSession.canLink(device.modelID, theirDevice) else {
            teardown()
            notice = String(localized: "Your friend is on \(title), which can't connect with your \(device.title).")
            return
        }
        giveUpTask?.cancel()
        giveUpTask = nil
        reconnectAttempts = 0
        let tag = Self.infraredMessage, screenTag = Self.screenMessage
        // A WebSocket keeps messages whole and in order, as the Tamas need.
        // Signals come from the emulator's thread; send is thread-safe.
        let say: (Data) -> Void = { [socket] data in socket.send(.data(Data([screenTag]) + data)) { _ in } }
        let live = LiveLink(device: device, friendModel: theirDevice, friendTakesTurns: info["lk"] == "t1", friendIsQuick: info["sw"] == "1",
                            box: portBox, signal: { [socket] data in socket.send(.data(Data([tag]) + data)) { _ in } }, say: say,
                            onPort: { [weak self] port in
            guard let self, let live = self.live else { return }
            self.linked(port, live)
        })
        self.live = live
        live.start()
        FriendScreen.shared.start(toy: device.id, friendName: friendName, switches: switches, send: say)
        follow()
    }

    private func didClose(code: Int) {
        guard phase != .idle else { return }
        // Waiting for a friend and the connection dropped (the app was in
        // the background, or the network blipped): keep the same code and
        // reconnect to it, unless the relay itself ended the invite.
        if isWaitingForFriend, resumeKey != nil, ![4000, 4404, 4408, 4409].contains(code) {
            scheduleRetry()
            return
        }
        // The same in the middle of a connection, if both apps can return
        // to it.
        if isConnected || isReconnecting, canReturn, resumeKey != nil, ![4000, 4404, 4408, 4409].contains(code) {
            linkLost()
            scheduleRetry()
            return
        }
        if isReconnecting {
            returnFailed()
            return
        }
        let was = phase
        teardown()
        switch code {
        case 4404 where isWaiting(was): notice = String(localized: "Your invite expired. Send a new one.")
        case 4404: notice = String(localized: "That code didn't work. It may be mistyped, used already, or the invite was cancelled.")
        case 4408: notice = String(localized: "Your invite expired. Send a new one.")
        case 4409: notice = String(localized: "Someone already joined with that code.")
        case 4000: notice = was == .connecting || isConnectedPhase(was) ? String(localized: "The connection to your friend ended.") : String(localized: "Your friend left.")
        default:
            notice = isConnectedPhase(was)
                ? String(localized: "The connection to your friend ended.")
                : String(localized: "Couldn't reach the Tomomix server. Check your internet connection and try again.")
        }
    }

    /// Try the invite, or the dropped connection, again shortly; while the
    /// app is in the background, wait for it to come back
    /// (appWillEnterForeground) instead. A connection's tries end with
    /// giveUpTask.
    private func scheduleRetry() {
        reconnectTask?.cancel()
        reconnectTask = nil
        dropSocket()
        guard UIApplication.shared.applicationState != .background else { return }
        guard reconnectAttempts < 6 || isReconnecting else {
            teardown()
            notice = String(localized: "Couldn't reach the Tomomix server. Check your internet connection and try again.")
            return
        }
        let delay = min(1 << min(reconnectAttempts, 3), 8)
        reconnectAttempts += 1
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled, let self else { return }
            self.rehost()
            self.goBack()
        }
    }

    /// Reconnect to this phone's own invite, same code.
    private func rehost() {
        guard case .waitingForFriend(let code) = phase, let key = resumeKey else { return }
        reconnectTask?.cancel()
        reconnectTask = nil
        dropSocket()
        open(path: "ws/rehost/\(code)", query: Self.keyQuery(key))
    }

    private static func keyQuery(_ key: String) -> String {
        let allowed = CharacterSet.urlQueryAllowed.subtracting(CharacterSet(charactersIn: "&=+"))
        return "key=" + (key.addingPercentEncoding(withAllowedCharacters: allowed) ?? key)
    }

    /// Let go of the socket without ending the invite. Not a normal
    /// closure: to the relay that would mean Cancel Invite.
    private func dropSocket() {
        keepAlive?.invalidate()
        keepAlive = nil
        let old = socket
        socket = nil
        old?.cancel(with: .goingAway, reason: nil)
    }

    private func isWaiting(_ phase: Phase) -> Bool {
        if case .waitingForFriend = phase { return true }
        return false
    }

    private func isConnectedPhase(_ phase: Phase) -> Bool {
        if case .connected = phase { return true }
        return false
    }

    private func teardown() {
        let wasConnected = isConnected || isReconnecting
        giveUpTask?.cancel()
        giveUpTask = nil
        friendTimeout?.cancel()
        friendTimeout = nil
        friendName = nil
        friendInvite = nil
        pongDue = false
        canReturn = false
        roomCode = nil
        reconnectTask?.cancel()
        reconnectTask = nil
        resumeKey = nil
        reconnectAttempts = 0
        keepAlive?.invalidate()
        keepAlive = nil
        let old = socket
        socket = nil
        old?.cancel(with: .normalClosure, reason: nil)
        portBox.clear()
        live = nil
        sentHello = false
        peerDeviceID = nil
        phase = .idle
        if wasConnected {
            FriendScreen.shared.stop(lost: false)
            if let device { onLinkChange?(device, nil, nil) }
        }
        onLinkChange = nil
        device = nil
        wanted = nil
    }
}
