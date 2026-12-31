import Foundation
@preconcurrency import MultipeerConnectivity
import Observation
import TamaCore
import UIKit

/// Finds another phone running TamaEmu close by and carries one Tama's
/// infrared signal to it and back -- the stand-in for holding two real
/// Tamagotchis head to head.
///
/// Uses Apple's MultipeerConnectivity: the phones find each other over
/// Wi-Fi or Bluetooth on their own, with no server, no account and no
/// shared network needed. Everything about *how* the bytes travel lives
/// in this one class; the emulator only ever sees a LinkPort, so a
/// different carrier (an internet relay, say) can be added later without
/// touching it.
///
/// Flow: both players open "Connect Nearby" on the Tama they want to
/// connect. Each phone announces itself and looks for the other. One
/// taps the other in the list, the other accepts, and from then on the
/// two Tamas can "see" each other exactly as if they were face to face --
/// the connection itself is still started from the Tama's own menu.
@MainActor
@Observable
final class NearbyLinkSession: NSObject {
    struct Peer: Identifiable, Equatable {
        let id: MCPeerID
        let name: String
        let deviceTitle: String
        /// False when the other Tama is a model this one can't talk to.
        let isCompatible: Bool
    }

    enum Phase: Equatable {
        case idle
        case searching
        case inviting(name: String)
        case connected(name: String)
        /// One of the two phones dropped out (iOS cuts the connection when
        /// the app leaves the screen): they are finding each other again.
        case reconnecting(name: String)
    }

    private(set) var phase: Phase = .idle
    private(set) var peers: [Peer] = []
    /// Someone nearby asked to connect and is waiting for an answer.
    private(set) var incomingInviteName: String?
    /// One-line explanation of the last thing that went wrong, for the
    /// sheet to show. Cleared when a new search starts.
    private(set) var notice: String?
    /// The Tama this session is for: the one it started with, then the one
    /// the player moved on to (pageShown).
    private(set) var device: TamaDevice?
    /// The model on the other end of the live connection, when known (it
    /// isn't if the other phone invited us before we had spotted it).
    private(set) var peerDeviceID: String?
    private var knownPeerDevices: [MCPeerID: String] = [:]

    var isConnected: Bool {
        if case .connected = phase { return true }
        return false
    }

    private var isReconnecting: Bool {
        if case .reconnecting = phase { return true }
        return false
    }

    /// Set when a dropped connection wasn't picked up again in time, for
    /// the gallery to say so; it clears it.
    var lostMessage: String?

    /// Models that have been shown to connect. Everything else keeps the
    /// feature hidden rather than offering something untested.
    static func supports(_ device: TamaDevice) -> Bool {
        linkablePairs.contains { $0.contains(family(of: device.modelID)) }
    }

    /// Whether these two models can talk to each other.
    static func canLink(_ deviceID: String, _ otherDeviceID: String) -> Bool {
        // The iD L's own menu has the Plus Color but not the Hexagontchi, and
        // the two answer each other with "failed" (headless, 2026-12-31).
        if Set([deviceID, otherDeviceID]) == ["idl", "plus-color-hexa"] { return false }
        return linkablePairs.contains([family(of: deviceID), family(of: otherDeviceID)]) || isMeetsWithMix(deviceID, otherDeviceID)
    }

    /// The regular and the Hexagontchi Plus Color are the same toy in
    /// different shells.
    static func family(of deviceID: String) -> String {
        if isMeetsOn(deviceID) { return "meets-on" }
        if deviceID.hasPrefix("digimon-") { return "digimon" }
        if deviceID.hasPrefix("pix-") { return "pix" }
        if deviceID == "4u-plain" { return "4u" }
        return deviceID == "plus-color-hexa" ? "plus-color" : deviceID
    }

    /// Every Meets, On and Some edition talks to every other (same TG18
    /// firmware family, same infrared protocol). Some with Some and Some
    /// with On: 2026-12-29, headless, a playdate runs to its end.
    nonisolated static func isMeetsOn(_ deviceID: String) -> Bool {
        meetsOnIDs.contains(deviceID)
    }
    nonisolated private static let meetsOnIDs = Set(DeviceCatalog.all().filter { $0.family == .t18 }.map(\.id))

    /// A Meets with an m!x, by infrared, whichever of the two is `deviceID`
    /// (2026-12-30, headless, through Android's link_port.c with a simulated
    /// network): the m!x's visit, and its gift to the Meets. Only the Meets
    /// has たまごっちm!x in its menu, the On doesn't; the Some isn't tried.
    nonisolated static func isMeetsWithMix(_ deviceID: String, _ otherDeviceID: String) -> Bool {
        (deviceID == "mix" && otherDeviceID.hasPrefix("meets-")) || (otherDeviceID == "mix" && deviceID.hasPrefix("meets-"))
    }

    /// Every pairing that has actually been seen to complete an exchange
    /// between two emulated Tamas. A set of one means "with its own kind".
    ///
    /// Deliberately missing:
    /// - iD or iD Lovely Melody with a P's. The real toys can't either: the
    ///   P's menu has only P's and iD L, the iD's no P's, and whatever is
    ///   chosen both say "failed" (headless, 2026-12-31).
    ///
    /// Tama-Go: GAME and VISIT complete between two emulated Tama-Gos
    /// (headless, 2026-11-26); "OTHERS" (other toys) is not tried.
    private static let linkablePairs: [Set<String>] = [
        ["tamago"],
        // Tamagotchi Friends (2026-12-25, headless, through LinkPort's turn
        // mode with a simulated network): BFF BUMP, VISIT BUMP and a gift.
        // The bump is a short 125 kHz radio message each way (t7.c).
        ["tamagotchi-friends"],
        // 4U and 4U+, any with any, by NFC touch (2026-12-25, headless,
        // through LinkPort's turn mode with a simulated network): greeting,
        // a linked game, a gift, a photo. Only one of the two uses the menu;
        // the other answers from its home screen.
        ["4u"],
        // Connection V3 (2026-11-28, headless): a shared GAME runs to its
        // WIN/LOSE screen with up to 3 frames of delay.
        ["connection-v3"],
        // Uratama with Uratama (2026-12-24, headless, Japanese and English
        // ROMs, with a simulated network): both games and a gift. The real
        // one also met the Entama, Dekatama and Keitama, which we don't
        // have. Not the V3: each hears the other and both answer FAIL.
        ["uratama"],
        ["plus-color"],
        ["id"],
        ["idl"],
        ["ps"],
        ["id", "idl"],
        ["idl", "ps"],
        // iD Lovely Melody (2026-11-26, headless): with itself a visit and
        // present; with the iD and the iD L a linked game. It offers itself
        // as "Tamagotchi iD" in the connect menu.
        ["id-melody"],
        ["id-melody", "id"],
        ["id-melody", "idl"],
        // Plus Color with iD, iD Lovely Melody and iD L, and Hexagontchi with
        // the first two (2026-12-31, headless, Japanese and English ROMs,
        // with a simulated network): a visit with a present, whoever starts.
        // The iD side speaks the Plus Color's older kind of signal for it
        // (periph.c irp_tick). Hexagontchi with iD L: see canLink.
        ["plus-color", "id"],
        ["plus-color", "id-melody"],
        ["plus-color", "idl"],
        // Meets / On, any edition with any (2026-11-30, headless, EN On
        // Fairy with EN On Magic, through LinkPort with a simulated
        // network): a PLAYDATE completes, the guest visits and goes home.
        ["meets-on"],
        // Digimon V1/V2/V3 battles over the battle wire (2026-12-07,
        // headless, two cores on one wire): a V1 battle runs to its
        // win/lose screens on both sides with 1 to 90 frames of delay;
        // a V1 with a V2 too (the V2 answering). Every version speaks
        // the same protocol (DMComm), so all three are one family.
        ["digimon"],
        // m!x with m!x, infrared (2026-12-22, headless, with a simulated
        // network): Spacy with Spacy and with Melody, a visit and an item.
        ["mix"],
        // Smart with Smart, by sound (2026-12-22, headless, same way): a
        // visit runs to its end and both get an item.
        ["smart"],
        // Pix with Pix, a code on one's screen read by the other's camera
        // (2026-12-22, headless, same way): a playdate and a profile gift.
        ["pix"],
    ]

    /// Bonjour service name; also listed in Info.plist (NSBonjourServices),
    /// which iOS requires before it lets the app look for it.
    private static let serviceType = "tamaemu-link"
    /// First byte of every message, so other kinds can be added later
    /// without confusing an older build.
    private nonisolated static let infraredMessage: UInt8 = 0x01
    /// The sender's token, see `me`.
    private nonisolated static let helloMessage: UInt8 = 0x02
    /// Disconnected on purpose: don't wait for this phone to return.
    private nonisolated static let byeMessage: UInt8 = 0x03
    /// What FriendScreen and LinkSwitch say. Older apps skip it.
    private nonisolated static let screenMessage: UInt8 = 0x05

    // Reconnecting (Android's NearbyLink does the same). Each phone makes
    // up a token and tells the other once connected. When the connection
    // drops, both announce themselves with their token, look for the
    // other's, and pair up again without asking. Older app versions never
    // send a token (and ignore ours), so with those a drop ends the
    // connection, as it always did.
    private let me = String(UUID().uuidString.prefix(8))
    private var them: String?
    private var foundAgain: MCPeerID?
    private static let returnTime: Duration = .seconds(120)
    private var giveUpTask: Task<Void, Never>?
    private var searchTask: Task<Void, Never>?
    /// The last sign of the two getting together again; the search starts
    /// over when there has been none for a while.
    private var lastProgress = Date.distantPast

    private let myPeerID = MCPeerID(displayName: UIDevice.current.name)
    private var session: MCSession?
    private var advertiser: MCNearbyServiceAdvertiser?
    private var browser: MCNearbyServiceBrowser?
    private var pendingInvitation: ((Bool, MCSession?) -> Void)?
    /// The live connection's port. In a locked box rather than a plain
    /// property so incoming signal can be dropped into it straight from
    /// the network's own thread, without queueing behind UI work.
    @ObservationIgnored private nonisolated let portBox = LinkPortBox()
    /// Told whenever a Tama gets a port (or none, if the two can't connect)
    /// and the other player's name, or loses the connection (nil, nil).
    private var onLinkChange: ((TamaDevice, LinkPort?, String?) -> Void)?
    private var live: LiveLink?
    /// The Tama whose page the player is on (pageShown).
    private var wanted: TamaDevice?
    /// The friend's phone has been told which toy this one is on: nothing
    /// before the connection says it for sure.
    private var toldToy = false

    override init() {
        super.init()
        NotificationCenter.default.addObserver(self, selector: #selector(appWillEnterForeground),
                                               name: UIApplication.willEnterForegroundNotification, object: nil)
    }

    @objc private func appWillEnterForeground() {
        if case .connected(let name) = phase, let session, session.connectedPeers.isEmpty {
            connectionDropped(name: name)
        } else if isReconnecting {
            lookAgain()
        }
    }

    // MARK: - Driving it

    /// Start announcing this Tama and looking for others. Call when the
    /// Connect sheet opens. A no-op while already connected.
    func startSearching(for device: TamaDevice, onLinkChange: @escaping (TamaDevice, LinkPort?, String?) -> Void) {
        guard !isConnected, !isReconnecting else { return }
        teardown()
        self.device = device
        wanted = device
        self.onLinkChange = onLinkChange
        notice = nil

        let session = MCSession(peer: myPeerID, securityIdentity: nil, encryptionPreference: .required)
        session.delegate = self
        self.session = session

        let advertiser = MCNearbyServiceAdvertiser(
            peer: myPeerID,
            discoveryInfo: ["dev": device.modelID, "title": device.modelTitle],
            serviceType: Self.serviceType
        )
        advertiser.delegate = self
        advertiser.startAdvertisingPeer()
        self.advertiser = advertiser

        let browser = MCNearbyServiceBrowser(peer: myPeerID, serviceType: Self.serviceType)
        browser.delegate = self
        browser.startBrowsingForPeers()
        self.browser = browser

        phase = .searching
    }

    /// The Connect sheet closed. Stops looking, but leaves an established
    /// connection alone -- the player has to see the Tama to use it.
    func sheetDidClose() {
        guard !isConnected, !isReconnecting else { return }
        teardown()
    }

    func invite(_ peer: Peer) {
        guard let session, let browser, peer.isCompatible, phase == .searching else { return }
        phase = .inviting(name: peer.name)
        browser.invitePeer(peer.id, to: session, withContext: nil, timeout: 30)
    }

    func answerInvite(accept: Bool) {
        pendingInvitation?(accept, accept ? session : nil)
        pendingInvitation = nil
        if accept, let name = incomingInviteName {
            phase = .inviting(name: name)
        }
        incomingInviteName = nil
    }

    /// Disconnect and stop everything.
    func end() {
        if isConnected, them != nil, let old = session {
            // Say so, or the other phone waits for this one to return; and
            // let the message leave before cutting the connection.
            try? old.send(Data([Self.byeMessage]), toPeers: old.connectedPeers, with: .reliable)
            old.delegate = nil
            session = nil
            Task {
                try? await Task.sleep(for: .milliseconds(500))
                old.disconnect()
            }
        }
        teardown()
    }

    // MARK: - Moving to another Tama

    /// The player has settled on this Tama's page: the connection moves
    /// there, if the friend's app can follow.
    func pageShown(_ page: TamaDevice) {
        guard phase != .idle else { return }
        wanted = page
        follow()
    }

    private func follow() {
        guard let wanted, let device else { return }
        if let live, isConnected {
            guard FriendScreen.shared.friendSwitches, !toldToy || wanted.id != device.id else { return }
            toldToy = true
            if wanted.id != device.id {
                onLinkChange?(device, nil, nil)
                self.device = wanted
            }
            FriendScreen.shared.moved(to: wanted.id)
            live.move(to: wanted)
        } else if case .reconnecting(let name) = phase, FriendScreen.shared.isEverywhere, wanted.id != device.id {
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
    private func linked(_ port: LinkPort?, _ live: LiveLink, name: String) {
        guard let device else { return }
        if peerDeviceID != live.friendModel { peerDeviceID = live.friendModel }
        FriendScreen.shared.linked(port: port, peerName: name, friendModel: live.friendModel, fits: live.fits)
        onLinkChange?(device, port, name)
    }

    // MARK: - Reconnecting

    private func connectionDropped(name: String) {
        guard them != nil else {
            teardown()
            notice = String(localized: "The connection to \(name) ended.")
            return
        }
        portBox.clear()
        live = nil
        knownPeerDevices = [:]
        phase = .reconnecting(name: name)
        FriendScreen.shared.stop(lost: true)
        if let device { onLinkChange?(device, nil, name) }
        follow()
        giveUpTask?.cancel()
        giveUpTask = Task { [weak self] in
            try? await Task.sleep(for: Self.returnTime)
            guard !Task.isCancelled, let self, self.isReconnecting else { return }
            self.teardown()
            self.notice = String(localized: "The connection to \(name) ended.")
            self.lostMessage = self.notice
        }
        lookAgain()
    }

    /// Announce this phone and look for the other, from scratch.
    private func lookAgain() {
        guard isReconnecting, let device else { return }
        stopLooking()
        session?.delegate = nil
        session?.disconnect()
        foundAgain = nil
        lastProgress = Date()

        let session = MCSession(peer: myPeerID, securityIdentity: nil, encryptionPreference: .required)
        session.delegate = self
        self.session = session
        let advertiser = MCNearbyServiceAdvertiser(
            peer: myPeerID,
            discoveryInfo: ["dev": device.modelID, "title": device.modelTitle, "again": me],
            serviceType: Self.serviceType
        )
        advertiser.delegate = self
        advertiser.startAdvertisingPeer()
        self.advertiser = advertiser
        let browser = MCNearbyServiceBrowser(peer: myPeerID, serviceType: Self.serviceType)
        browser.delegate = self
        browser.startBrowsingForPeers()
        self.browser = browser

        searchTask?.cancel()
        searchTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(3))
                guard !Task.isCancelled, let self, self.isReconnecting else { return }
                guard Date().timeIntervalSince(self.lastProgress) > 15 else { continue }
                self.lookAgain()
                return
            }
        }
    }

    /// One of the two asks (the lower token), the other accepts.
    private func askAgain() {
        guard isReconnecting, let them, me < them, let foundAgain, let browser, let session else { return }
        lastProgress = Date()
        browser.invitePeer(foundAgain, to: session, withContext: Data(me.utf8), timeout: 10)
    }

    private func stopLooking() {
        advertiser?.stopAdvertisingPeer()
        advertiser?.delegate = nil
        advertiser = nil
        browser?.stopBrowsingForPeers()
        browser?.delegate = nil
        browser = nil
    }

    private func didReceiveHello(_ token: String) {
        guard isConnected, !token.isEmpty else { return }
        them = token
    }

    private func didReceiveBye(from peerID: MCPeerID) {
        guard isConnected else { return }
        teardown()
        notice = String(localized: "The connection to \(peerID.displayName) ended.")
    }

    private func teardown() {
        let wasConnected = isConnected || isReconnecting
        giveUpTask?.cancel()
        giveUpTask = nil
        searchTask?.cancel()
        searchTask = nil
        foundAgain = nil
        them = nil
        pendingInvitation?(false, nil)
        pendingInvitation = nil
        incomingInviteName = nil
        stopLooking()
        session?.delegate = nil
        session?.disconnect()
        session = nil
        portBox.clear()
        live = nil
        peers = []
        knownPeerDevices = [:]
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

    // MARK: - Reacting (always on the main actor)

    private func didConnect(to peerID: MCPeerID) {
        guard let session, let device, !isConnected else { return }
        giveUpTask?.cancel()
        giveUpTask = nil
        searchTask?.cancel()
        searchTask = nil
        foundAgain = nil
        // Found each other: no need to keep announcing or looking.
        advertiser?.stopAdvertisingPeer()
        browser?.stopBrowsingForPeers()
        pendingInvitation?(false, nil)
        pendingInvitation = nil
        incomingInviteName = nil

        // Reliable = in order and complete, which the signals need. They come
        // from the emulator's thread; MCSession is safe to send on from any.
        let tag = Self.infraredMessage, screenTag = Self.screenMessage
        let say: (Data) -> Void = { [session] data in
            try? session.send(Data([screenTag]) + data, toPeers: [peerID], with: .reliable)
        }
        try? session.send(Data([Self.helloMessage]) + Data(me.utf8), toPeers: [peerID], with: .reliable)
        peerDeviceID = knownPeerDevices[peerID] ?? peerDeviceID
        phase = .connected(name: peerID.displayName)
        toldToy = false
        let live = LiveLink(device: device, friendModel: peerDeviceID,
                            friendIsQuickNearby: { FriendScreen.shared.friendIsQuickNearby }, box: portBox,
                            signal: { [session] data in try? session.send(Data([tag]) + data, toPeers: [peerID], with: .reliable) }, say: say,
                            onPort: { [weak self] port in
            guard let self, let live = self.live else { return }
            self.linked(port, live, name: peerID.displayName)
        })
        self.live = live
        live.start()
        FriendScreen.shared.start(toy: device.id, send: say)
        follow()
    }

    private func didDisconnect(from peerID: MCPeerID) {
        switch phase {
        case .connected:
            connectionDropped(name: peerID.displayName)
        case .reconnecting:
            // The invitation didn't come through: once more in a moment.
            Task { [weak self] in
                try? await Task.sleep(for: .seconds(2))
                self?.askAgain()
            }
        case .inviting(let name) where name == peerID.displayName:
            phase = .searching
            notice = String(localized: "\(name) didn't connect. You can try again.")
        default:
            break
        }
    }

    private func didFind(_ peerID: MCPeerID, info: [String: String]?) {
        guard let device, peerID != myPeerID else { return }
        if isReconnecting {
            guard let them, info?["again"] == them else { return }
            foundAgain = peerID
            // Perhaps on another toy since.
            knownPeerDevices[peerID] = info?["dev"]
            askAgain()
            return
        }
        // Waiting for the phone it was connected to, not for a new one.
        if info?["again"] != nil { return }
        let theirDevice = info?["dev"] ?? ""
        let compatible = Self.canLink(device.modelID, theirDevice)
        knownPeerDevices[peerID] = theirDevice
        let peer = Peer(
            id: peerID,
            name: peerID.displayName,
            deviceTitle: DeviceCatalog.findModel(theirDevice)?.modelTitle ?? String(localized: "Unknown device"),
            isCompatible: compatible
        )
        peers.removeAll { $0.id == peerID }
        peers.append(peer)
    }

    private func didLose(_ peerID: MCPeerID) {
        peers.removeAll { $0.id == peerID }
        if foundAgain == peerID { foundAgain = nil }
    }

    private func didReceiveInvite(from peerID: MCPeerID, context: Data?, handler: @escaping (Bool, MCSession?) -> Void) {
        if isReconnecting {
            let isThem = them != nil && context.map { String(decoding: $0, as: UTF8.self) } == them
            if isThem { lastProgress = Date() }
            handler(isThem, isThem ? session : nil)
            return
        }
        // Both players tapped each other at the same moment: that is a
        // yes from both, no need to ask.
        if case .inviting(let name) = phase, name == peerID.displayName {
            handler(true, session)
            return
        }
        // One answer at a time, and none while already talking to someone.
        guard phase == .searching, pendingInvitation == nil else {
            handler(false, nil)
            return
        }
        pendingInvitation = handler
        incomingInviteName = peerID.displayName
    }

    private func didFail(_ message: String) {
        // Just back from the background, perhaps: searchTask tries again.
        if isReconnecting { return }
        teardown()
        notice = message
    }
}

// MultipeerConnectivity calls these on its own background queues; each one
// just hops to the main actor, except incoming infrared, which goes
// straight into the port (see portBox).

extension NearbyLinkSession: MCSessionDelegate {
    nonisolated func session(_ session: MCSession, peer peerID: MCPeerID, didChange state: MCSessionState) {
        // The other Tama's first frames may arrive before didConnect.
        if state == .connected { portBox.expectPort() }
        Task { @MainActor in
            guard session === self.session else { return }
            switch state {
            case .connected: self.didConnect(to: peerID)
            case .notConnected: self.didDisconnect(from: peerID)
            default: self.lastProgress = Date()
            }
        }
    }

    nonisolated func session(_ session: MCSession, didReceive data: Data, fromPeer peerID: MCPeerID) {
        let body = Data(data.dropFirst())
        switch data.first {
        case Self.infraredMessage:
            portBox.receive(body)
        case Self.helloMessage:
            Task { @MainActor in
                guard session === self.session else { return }
                self.didReceiveHello(String(decoding: body, as: UTF8.self))
            }
        case Self.screenMessage:
            if let pair = LinkSwitch.opened(body) {
                // In its place among the signals.
                portBox.opened(pair)
                break
            }
            Task { @MainActor in
                guard session === self.session else { return }
                self.didReceiveScreenMessage(body)
            }
        case Self.byeMessage:
            Task { @MainActor in
                guard session === self.session else { return }
                self.didReceiveBye(from: peerID)
            }
        default:
            break
        }
    }

    nonisolated func session(_ session: MCSession, didReceive stream: InputStream, withName streamName: String, fromPeer peerID: MCPeerID) {}
    nonisolated func session(_ session: MCSession, didStartReceivingResourceWithName resourceName: String, fromPeer peerID: MCPeerID, with progress: Progress) {}
    nonisolated func session(_ session: MCSession, didFinishReceivingResourceWithName resourceName: String, fromPeer peerID: MCPeerID, at localURL: URL?, withError error: Error?) {}
}

extension NearbyLinkSession: MCNearbyServiceBrowserDelegate {
    nonisolated func browser(_ browser: MCNearbyServiceBrowser, foundPeer peerID: MCPeerID, withDiscoveryInfo info: [String: String]?) {
        Task { @MainActor in
            guard browser === self.browser else { return }
            self.didFind(peerID, info: info)
        }
    }

    nonisolated func browser(_ browser: MCNearbyServiceBrowser, lostPeer peerID: MCPeerID) {
        Task { @MainActor in
            guard browser === self.browser else { return }
            self.didLose(peerID)
        }
    }

    nonisolated func browser(_ browser: MCNearbyServiceBrowser, didNotStartBrowsingForPeers error: Error) {
        Task { @MainActor in
            guard browser === self.browser else { return }
            self.didFail(String(localized: "Couldn't look for nearby phones. Check that Local Network access is allowed for Tomomix in Settings."))
        }
    }
}

extension NearbyLinkSession: MCNearbyServiceAdvertiserDelegate {
    nonisolated func advertiser(_ advertiser: MCNearbyServiceAdvertiser, didReceiveInvitationFromPeer peerID: MCPeerID, withContext context: Data?, invitationHandler: @escaping (Bool, MCSession?) -> Void) {
        Task { @MainActor in
            guard advertiser === self.advertiser else {
                invitationHandler(false, nil)
                return
            }
            self.didReceiveInvite(from: peerID, context: context, handler: invitationHandler)
        }
    }

    nonisolated func advertiser(_ advertiser: MCNearbyServiceAdvertiser, didNotStartAdvertisingPeer error: Error) {
        Task { @MainActor in
            guard advertiser === self.advertiser else { return }
            self.didFail(String(localized: "Couldn't make this phone visible to others nearby. Check that Local Network access is allowed for Tomomix in Settings."))
        }
    }
}
