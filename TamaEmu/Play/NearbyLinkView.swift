import SwiftUI
import TamaCore

/// The Connect sheet: find another phone nearby (or invite a friend far
/// away with a link or code, iPhone or Android), pair with it, then get out of the way -- the
/// connection itself is played out on the Tama's own screen, so once two
/// phones are paired this sheet only explains what to do next and offers a
/// way to disconnect.
struct NearbyLinkView: View {
    let session: NearbyLinkSession
    let online: OnlineLinkSession
    /// The Tama whose page the sheet was opened from.
    let device: TamaDevice
    let onLinkChange: (TamaDevice, LinkPort?, String?) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(PurchaseManager.self) private var purchases
    @State private var showingPaywall = false
    @State private var showingJoin = false
    @State private var typedCode = ""

    /// While connected the sheet always describes the Tama that actually
    /// holds the connection, even if it was reopened from another page.
    private var linkedDevice: TamaDevice { online.device ?? session.device ?? device }

    var body: some View {
        NavigationStack {
            Group {
                switch online.phase {
                case .connected(let name):
                    connected(to: name, peerDeviceID: online.peerDeviceID) { online.end() }
                case .reconnecting(let name):
                    reconnecting(to: name) { online.end() }
                case .waitingForFriend(let code):
                    waitingForFriend(code: code)
                case .opening, .joining, .connecting:
                    waitingOnline
                case .idle:
                    switch session.phase {
                    case .connected(let name):
                        connected(to: name, peerDeviceID: session.peerDeviceID) { session.end() }
                    case .reconnecting(let name):
                        reconnecting(to: name) { session.end() }
                    case .inviting(let name):
                        waiting(for: name)
                    case .searching:
                        searching
                    case .idle:
                        stopped
                    }
                }
            }
            .navigationTitle("Connect")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear { startIfNeeded() }
        .onDisappear {
            session.sheetDidClose()
            online.sheetDidClose()
        }
        .onChange(of: online.hasPendingInvite) { _, pending in
            if pending { answerOnlineInvite() }
        }
        .sheet(isPresented: $showingPaywall) {
            PaywallView()
        }
        .alert("Join with Code", isPresented: $showingJoin) {
            TextField("ABCDEF", text: $typedCode)
                .textInputAutocapitalization(.characters)
                .autocorrectionDisabled()
            Button("Cancel", role: .cancel) {}
            Button("Join") { joinWithCode() }
        } message: {
            Text("Type the 6-letter code from your friend's invite.")
        }
    }

    private func startIfNeeded() {
        if online.hasPendingInvite {
            answerOnlineInvite()
            return
        }
        guard session.phase == .idle, !online.isActive else { return }
        search()
    }

    /// One connection at a time: going online stops looking nearby.
    /// Inviting is Premium; answering a friend's invite is free.
    private func inviteOnline() {
        guard purchases.isPremium else {
            showingPaywall = true
            return
        }
        if !session.isConnected { session.end() }
        let device = device
        let onLinkChange = onLinkChange
        online.inviteFriend(for: device) { port, name in
            onLinkChange(device, port, name)
        }
    }

    private func joinWithCode() {
        guard OnlineLinkSession.normalizedCode(typedCode) != nil else { return }
        if !session.isConnected { session.end() }
        let device = device
        let onLinkChange = onLinkChange
        online.join(code: typedCode, for: device) { port, name in
            onLinkChange(device, port, name)
        }
        typedCode = ""
    }

    private func answerOnlineInvite() {
        // An invite replaces whatever was going on here.
        session.end()
        let device = device
        let onLinkChange = onLinkChange
        online.acceptPendingInvite(for: device) { port, name in
            onLinkChange(device, port, name)
        }
    }

    private var onlineSection: some View {
        Section {
            Button {
                inviteOnline()
            } label: {
                HStack {
                    Label("Invite a Friend…", systemImage: "globe")
                    if !purchases.isPremium {
                        Spacer()
                        Text("Premium")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                    }
                }
            }
            Button {
                typedCode = ""
                showingJoin = true
            } label: {
                Label("Join with Code…", systemImage: "number")
            }
        } header: {
            Text("Far away")
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                Text("For a friend who isn't close by, on iPhone or Android. Send them your invite link, and you play over the internet.")
                if let notice = online.notice {
                    Text(notice).foregroundStyle(.orange)
                }
            }
        }
    }

    private var waitingOnline: some View {
        ContentUnavailableView {
            ProgressView()
                .controlSize(.large)
                .padding(.bottom, 8)
        } description: {
            Text(online.phase == .opening ? String(localized: "Making an invite…") : String(localized: "Connecting over the internet…"))
        } actions: {
            Button("Cancel", role: .cancel) { online.end() }
        }
    }

    /// The invite is ready: share it, then wait. Closing the sheet keeps
    /// it open, so the player can go to Messages and come back.
    private func waitingForFriend(code: String) -> some View {
        List {
            Section {
                VStack(spacing: 10) {
                    Text(code)
                        .font(.system(size: 40, weight: .bold, design: .monospaced))
                        .tracking(6)
                        .textSelection(.enabled)
                    HStack(spacing: 8) {
                        ProgressView()
                        Text("Waiting for your friend…")
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 8)
            } footer: {
                Text("Send your friend the link. When they tap it, Tomomix opens and connects. They can also choose Join with Code in Connect and type the code. The invite lasts 10 minutes.")
            }
            Section {
                if let url = online.inviteURL {
                    ShareLink(item: url, message: Text("Let's connect our Tamas in Tomomix! Tap the link, or open Connect and enter the code \(code).")) {
                        Label("Send Invite Link…", systemImage: "square.and.arrow.up")
                    }
                }
                Button {
                    UIPasteboard.general.string = code
                } label: {
                    Label("Copy Code", systemImage: "doc.on.doc")
                }
                Button("Cancel Invite", role: .destructive) { online.end() }
            }
        }
    }

    private func search() {
        let device = device
        let onLinkChange = onLinkChange
        session.startSearching(for: device) { port, name in
            onLinkChange(device, port, name)
        }
    }

    // MARK: - Looking for someone

    private var searching: some View {
        List {
            Section {
                if let inviter = session.incomingInviteName {
                    VStack(alignment: .leading, spacing: 12) {
                        Label("\(inviter) wants to connect", systemImage: "person.wave.2.fill")
                            .font(.headline)
                        HStack {
                            Button("Decline", role: .cancel) { session.answerInvite(accept: false) }
                                .buttonStyle(.bordered)
                            Button("Accept") { session.answerInvite(accept: true) }
                                .buttonStyle(.borderedProminent)
                        }
                    }
                    .padding(.vertical, 4)
                }
            }

            Section {
                if session.peers.isEmpty {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("Looking for devices nearby…")
                            .foregroundStyle(.secondary)
                    }
                } else {
                    ForEach(session.peers) { peer in
                        Button {
                            session.invite(peer)
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(peer.name)
                                        .foregroundStyle(.primary)
                                    Text(peer.isCompatible
                                         ? peer.deviceTitle
                                         : String(localized: "\(peer.deviceTitle) · can't connect with this device"))
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                if peer.isCompatible {
                                    Image(systemName: "chevron.right")
                                        .font(.footnote.weight(.semibold))
                                        .foregroundStyle(.tertiary)
                                }
                            }
                        }
                        .disabled(!peer.isCompatible)
                    }
                }
            } header: {
                Text("Nearby")
            } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Ask your friend to open Connect on their device too, then tap their name here.")
                    if let notice = session.notice {
                        Text(notice).foregroundStyle(.orange)
                    }
                }
            }

            onlineSection
        }
    }

    private func waiting(for name: String) -> some View {
        ContentUnavailableView {
            ProgressView()
                .controlSize(.large)
                .padding(.bottom, 8)
        } description: {
            Text("Connecting to \(name)…")
        }
    }

    private var stopped: some View {
        List {
            Section {
                Button("Look Nearby Again") { search() }
            } footer: {
                Text(session.notice ?? String(localized: "Look for another Tomomix player nearby."))
            }
            onlineSection
        }
    }

    // MARK: - Paired

    /// One of the two phones dropped out: it is waited for, or let go.
    private func reconnecting(to name: String, disconnect: @escaping () -> Void) -> some View {
        List {
            Section {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Reconnecting to \(name)…")
                            .font(.headline)
                        Text(linkedDevice.title)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                } icon: {
                    ProgressView()
                }
                Button("Disconnect", role: .destructive, action: disconnect)
            }
        }
    }

    private func connected(to name: String, peerDeviceID: String?, disconnect: @escaping () -> Void) -> some View {
        List {
            Section {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Connected to \(name)")
                            .font(.headline)
                        Text(linkedDevice.title)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                } icon: {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                }
                Button("Disconnect", role: .destructive) {
                    disconnect()
                    dismiss()
                }
            } footer: {
                Text("Your devices can now see each other, as if you were holding them head to head. Keep both on screen while they connect.")
            }

            Section("What to do now") {
                let steps = Self.steps(for: linkedDevice.modelID, with: peerDeviceID)
                ForEach(Array(steps.enumerated()), id: \.offset) { index, text in
                    step(index + 1, text)
                }
            }
        }
    }

    /// What to press on this Tama, given what is on the other end. Each
    /// model's connection menu is laid out differently, and the newer
    /// ones ask who the partner is; these follow the menus as they
    /// actually appear on each firmware.
    static func steps(for deviceID: String, with peerDeviceID: String?) -> [String] {
        let open = String(localized: "Close this sheet. On both devices, press A until the heart icon lights up, then press B.")
        let start = String(localized: "When both screens show two hearts, one of you presses B.")
        switch deviceID {
        case "tamago":
            return [
                String(localized: "Close this sheet. On both Tama-Gos, press A until the connection icon (heart with waves) is lit, then press B."),
                String(localized: "Choose TAMA-GO with B, then GAME or VISIT (press A to move to VISIT) with B. Both of you pick the same one."),
                String(localized: "When both screens show STAND BY, one of you presses B. For a visit, that device is the one who goes."),
            ]
        case "tamagotchi-friends":
            return [
                String(localized: "Close this sheet. On both devices, press A until the connection icon (the fifth one) is lit, then press B. Both Tamas need to be awake."),
                String(localized: "Choose BFF BUMP, VISIT BUMP, or EXCHANGE for a gift (A moves down) with B. Both of you pick the same one."),
                String(localized: "One of you chooses the right half of the heart, HOST or RECEIVE, and presses B until the screen shows CONNECT."),
                String(localized: "Within 30 seconds, the other chooses the left half, VISIT or GIVE, and presses B. The bump happens by itself."),
            ]
        case "4u", "4u-plain":
            return [
                String(localized: "Close this sheet and leave both devices on their home screen. Only one of you uses the menu: if both do, the connection fails."),
                String(localized: "On that device, press A until the connection icon (the second one) is lit, then press B. Choose あいさツーしん (Send Greeting) to swap profiles, or たまごっち4U for games (ツーしんゲーム), gifts (アイテムこうかん) and photos (きねんしゃしん)."),
                String(localized: "Keep choosing with B until the touch screen appears. The other device joins by itself. Gifts and photos can take about a minute."),
                String(localized: "To propose, one of you chooses プロポーズ (Propose), then する (Yes). After that, the other chooses プロポーズ, then うける (Accept)."),
            ]
        case "connection-v3":
            return [
                String(localized: "Close this sheet. On both devices, press A until the connection icon (the fifth one, top right) is lit, then press B."),
                String(localized: "Choose V3 TO V3, the first option, with B. Then GAME, VISIT or PRESENT (A moves down) with B. Both of you pick the same one."),
                String(localized: "When both screens show STANDBY, one of you presses B."),
            ]
        case "uratama":
            return [
                String(localized: "Close this sheet. On both devices, press A until the connection icon (the fifth one, top right) is lit, then press B."),
                String(localized: "Choose ウラたま (Uratama), the first option, with B. Then choose ゲーム (Game), and the same game on both. For a gift, the one giving it chooses あげる (Give) and the other もらう (Get)."),
                start,
            ]
        case "digimon-v1", "digimon-v2", "digimon-v3":
            return [
                String(localized: "Close this sheet. On both devices, press A until the battle icon (the fourth one) is lit, then press B. Your Digimon needs to be past its baby stages to battle."),
                String(localized: "As soon as both screens show the battle screen, one of you presses A. Only one, and quickly: the battle screen closes after about 9 seconds."),
                String(localized: "Watch the battle. Both screens show who won."),
            ]
        case _ where NearbyLinkSession.isMeetsOn(deviceID):
            return [
                String(localized: "Close this sheet. On both devices, press A until CONNECTION (the heart with waves) is lit, then press B."),
                String(localized: "Choose TAMAGOTCHI with B, then PLAYDATE, GIFT or MARRY (A moves down) with B. Both of you pick the same one."),
                String(localized: "When both screens show WAITING, one of you presses B. Connecting can take a few minutes: both devices slow down until it's done."),
            ]
        case "mix":
            return [
                open,
                String(localized: "Choose たまごっちm!x, the first option, with B."),
                String(localized: "Choose あそぶ (Play), the first option, with B."),
                start,
            ]
        case "smart":
            return [
                String(localized: "Close this sheet. On both devices, open the menu, swipe up, tap the connection icon (bottom right), then tap TAMAGOTCHI SMART."),
                String(localized: "One of you taps LISTEN. Right after that, the other taps SPEAK."),
                String(localized: "Keep both on screen. It takes about a minute, then the two Tamas meet."),
            ]
        case _ where deviceID.hasPrefix("pix"):
            return [
                String(localized: "Close this sheet. On both devices, choose CONNECT, then PLAYDATE."),
                String(localized: "One of you chooses VISIT. The photo takes itself, and then a code appears on that screen."),
                String(localized: "The other chooses INVITE. The code arrives by itself: there is nothing to scan."),
                String(localized: "When the visitor shows up on the other screen, whoever sent it presses B and answers YES. To bring it home, touch all three buttons at once, or choose Press All 3 Buttons in the ⋯ menu."),
                String(localized: "Gifts work the same way: choose GIFTS, then GIVE on one device and RECEIVE on the other."),
            ]
        case "id", "id-melody":
            return [open, String(localized: "Choose たまごっちiD, the first option, with B."), start]
        case "idl":
            if peerDeviceID == "id" || peerDeviceID == "id-melody" {
                return [open, String(localized: "Press A once to move to たまごっちiD, then press B."), start]
            }
            return [
                open,
                String(localized: "Choose たまごっちiDL, the first option, with B."),
                String(localized: "Choose あそぶ (Play), the first option, with B."),
                start,
            ]
        case "ps":
            if peerDeviceID == "idl" {
                return [
                    open,
                    String(localized: "Press A once to move to たまごっちiDL, then press B."),
                    String(localized: "Choose あそぶ (Play), the first option, with B."),
                    start,
                ]
            }
            return [
                open,
                String(localized: "Choose たまごっちP's, then あそぶ (Play): the first option both times."),
                String(localized: "One of you chooses あそびにいく (Go visit). The other chooses ともだちをよぶ (Invite), then ふたりであそぶ (Two players), then a game."),
                String(localized: "Whoever invited presses B when their screen asks for it."),
            ]
        default:
            return [open, String(localized: "Both choose the first option in the list with B."), start]
        }
    }

    private func step(_ number: Int, _ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text("\(number)")
                .font(.footnote.weight(.bold))
                .foregroundStyle(.white)
                .frame(width: 22, height: 22)
                .background(Circle().fill(.tint))
            Text(text)
        }
    }
}

/// Under a connected Tama's screen: who it is connected to, or that the
/// connection dropped and is being picked up again.
struct LinkBadge: View {
    let peerName: String
    let isLost: Bool

    private var text: LocalizedStringKey {
        isLost ? "Reconnecting to \(peerName)…" : "Connected to \(peerName)"
    }

    var body: some View {
        Label(text, systemImage: "antenna.radiowaves.left.and.right")
            .font(.caption.weight(.semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background((isLost ? Color.orange : .green).opacity(0.85), in: Capsule())
            .transition(.opacity)
    }
}
