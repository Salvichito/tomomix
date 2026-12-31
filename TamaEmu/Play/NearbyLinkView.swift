import SwiftUI
import TamaCore

/// The Connect sheet: pick another toy on this phone, find another phone nearby (or invite a friend far
/// away with a link or code, iPhone or Android), pair with it, then get out of the way: the
/// connection itself is played out on the Tama's own screen, so the sheet
/// closes by itself once two phones are paired. Opened again (LinkBadge, or
/// the "?" beside the friend's screen), it explains what to do and offers a
/// way to disconnect.
struct NearbyLinkView: View {
    let session: NearbyLinkSession
    let online: OnlineLinkSession
    /// The Tama whose page the sheet was opened from.
    let device: TamaDevice
    let onLinkChange: (TamaDevice, LinkPort?, String?) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var showingJoin = false
    @State private var typedCode = ""
    /// Opened to look at a connection, not to make one: it stays open.
    @State private var openedConnected = false
    @State private var friend = FriendScreen.shared
    /// Two of the player's own toys, on this phone.
    @State private var local = LocalLink.shared

    private var isConnected: Bool { local.pair != nil || online.isConnected || session.isConnected }

    /// While connected the sheet always describes the Tama that actually
    /// holds the connection, even if it was reopened from another page.
    private var linkedDevice: TamaDevice { local.pair?.here ?? online.device ?? session.device ?? device }

    var body: some View {
        NavigationStack {
            Group {
                if let pair = local.pair {
                    connected(to: pair.other.title, peerDeviceID: pair.other.modelID, waiting: !pair.connected) { local.stop() }
                } else if isAtStation {
                    stationToys
                } else {
                    otherPhone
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
        .onAppear {
            openedConnected = isConnected || online.isLinked
            if case .reconnecting = session.phase { openedConnected = true }
            startIfNeeded()
        }
        .onChange(of: isConnected) { _, connected in
            if connected, !openedConnected { dismiss() }
        }
        .onDisappear {
            session.sheetDidClose()
            online.sheetDidClose()
        }
        .onChange(of: online.hasPendingInvite) { _, pending in
            if pending { answerOnlineInvite() }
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

    @ViewBuilder
    private var otherPhone: some View {
        switch online.phase {
        case .connected(let name):
            connected(to: name, peerDeviceID: online.peerDeviceID) { online.end() }
        case .reconnecting(let name):
            reconnecting(to: name) { online.end() }
        case .waitingForFriend where online.friendName != nil:
            // From the friends list: nothing to share, they're on their way.
            waitingOnline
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

    /// A station connects with the player's own toys only, never another phone.
    private var isAtStation: Bool { device.isStation && session.phase == .idle && !online.isActive }

    private var stationToys: some View {
        List {
            if local.partners(of: device).isEmpty {
                Section {
                    let toy = DeviceCatalog.findModel(device.modelID == "station-idl" ? "idl" : "ps")?.title ?? ""
                    if device.isDesigner {
                        Text("The Pocket Designer connects with a \(toy) on this device. Add one to use it.")
                    } else {
                        Text("This station connects with a \(toy) on this device. Add one to use it.")
                    }
                }
            }
            ownSection
        }
    }

    private func startIfNeeded() {
        if device.isStation { return }
        if online.hasPendingInvite {
            answerOnlineInvite()
            return
        }
        guard session.phase == .idle, !online.isActive, local.pair == nil else { return }
        search()
    }

    /// One connection at a time: going online stops looking nearby.
    /// Inviting and answering are both free.
    private func inviteOnline() {
        if !session.isConnected { session.end() }
        online.inviteFriend(for: device, onLinkChange: onLinkChange)
    }

    private func joinWithCode() {
        guard OnlineLinkSession.normalizedCode(typedCode) != nil else { return }
        if !session.isConnected { session.end() }
        online.join(code: typedCode, for: device, onLinkChange: onLinkChange)
        typedCode = ""
    }

    private func answerOnlineInvite() {
        if device.isStation { return }
        // An invite replaces whatever was going on here.
        session.end()
        online.acceptPendingInvite(for: device, onLinkChange: onLinkChange)
    }

    /// The player's own toys that this one can connect with, right here.
    @ViewBuilder
    private var ownSection: some View {
        let toys = local.partners(of: device)
        if !toys.isEmpty {
            Section("On this device") {
                ForEach(toys) { toy in
                    let isPaused = DevicePauseState.isPaused(toy)
                    Button {
                        session.end()
                        online.end()
                        local.start(device, with: toy)
                        dismiss()
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(toy.title)
                                    .foregroundStyle(.primary)
                                if isPaused {
                                    Text("Paused")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            if !isPaused {
                                Image(systemName: "chevron.right")
                                    .font(.footnote.weight(.semibold))
                                    .foregroundStyle(.tertiary)
                            }
                        }
                    }
                    .disabled(isPaused)
                }
            }
        }
    }

    private var onlineSection: some View {
        Section {
            Button {
                inviteOnline()
            } label: {
                Label("Invite a Friend…", systemImage: "globe")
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
            if let friend = online.friendName {
                Text("Connecting to \(friend)…")
            } else {
                Text(online.phase == .opening ? String(localized: "Making an invite…") : String(localized: "Connecting over the internet…"))
            }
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
        session.startSearching(for: device, onLinkChange: onLinkChange)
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

            ownSection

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
            ownSection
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

    private func connected(to name: String, peerDeviceID: String?, waiting: Bool = false, disconnect: @escaping () -> Void) -> some View {
        List {
            Section {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(waiting ? "Connecting to \(name)…" : "Connected to \(name)")
                            .font(.headline)
                        Text(linkedDevice.title)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                } icon: {
                    if waiting {
                        ProgressView()
                    } else {
                        Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(.green)
                    }
                }
                Button("Disconnect", role: .destructive) {
                    disconnect()
                    dismiss()
                }
            } footer: {
                if friend.localHasButtons {
                    Text("Both are on. Play the small one with the buttons beside it, or tap its screen to make it the big one.")
                } else if friend.local != nil {
                    Text("Both are on. You play the big one: tap the small screen to move to the other, and back.")
                } else if friend.fits {
                    Text("Your devices can now see each other, as if you were holding them head to head. Keep both on screen while they connect.")
                }
            }

            if friend.fits {
                Section("What to do now") {
                    let steps = Self.steps(for: linkedDevice.modelID, with: peerDeviceID)
                    ForEach(Array(steps.enumerated()), id: \.offset) { index, text in
                        step(index + 1, text)
                    }
                }
            } else {
                Section { Text("Devices don't match").bold().foregroundStyle(Color.noMatch) }
            }
        }
    }

    /// What to press on this Tama, given what is on the other end. Each
    /// model's connection menu is laid out differently, and the newer
    /// ones ask who the partner is; these follow the menus as they
    /// actually appear on each firmware.
    static func steps(for deviceID: String, with peerDeviceID: String?) -> [String] {
        let open = String(localized: "On both devices, press A until the heart icon lights up, then press B.")
        let start = String(localized: "When both screens show two hearts, one of you presses B.")
        if deviceID == "station-designer", peerDeviceID == deviceID {
            return [
                String(localized: "On both, press the heart, then tap ツーしん, ポケットデザイナー and アイテムこうかん (Trade items)."),
                String(localized: "On one, tap あげる (Give) and choose an item. On the other, tap もらう (Receive)."),
                String(localized: "When both screens show two hearts, tap ツーしん on one of them."),
            ]
        }
        if [deviceID, peerDeviceID].contains("station-designer") {
            return [
                String(localized: "On the Pocket Designer, press the heart. Tap ツーしん, たまごっちP's and あげる (Give), then choose an item."),
                String(localized: "On your Tama, press A until the heart icon lights up, then press B."),
                String(localized: "Choose たまごっちP's, then アイテムこうかん (Trade items), then もらう (Receive)."),
            ]
        }
        if deviceID.hasPrefix("station-") || peerDeviceID?.hasPrefix("station-") == true {
            return [
                String(localized: "On the station, choose an activity with A and B. Its screen then shows what to choose on your Tama."),
                String(localized: "On your Tama, press A until the heart icon lights up, then press B."),
                String(localized: "Choose what the station showed with A and B. For an item, that's ダウンロード (Download)."),
            ]
        }
        if let peerDeviceID, NearbyLinkSession.isMeetsWithMix(deviceID, peerDeviceID) {
            return [
                open,
                String(localized: "On the Meets, press A once to move to たまごっちm!x, then press B. On the m!x, choose たまごっちm!x, the first option, with B."),
                String(localized: "On the m!x, choose あそぶ (Play) for a visit. To send the Meets a gift, choose アイテムこうかん (Trade items), then あげる (Give) and an item. Keep pressing B until the screen shows two hearts."),
                String(localized: "Within 10 seconds, choose あそぶ (Play) on the Meets, or アイテムをもらう (Get items) for a gift, with B. It connects by itself."),
            ]
        }
        switch deviceID {
        case "tamago":
            return [
                String(localized: "On both Tama-Gos, press A until the connection icon (heart with waves) is lit, then press B."),
                String(localized: "Choose TAMA-GO with B, then GAME or VISIT (press A to move to VISIT) with B. Both of you pick the same one."),
                String(localized: "When both screens show STAND BY, one of you presses B. For a visit, that device is the one who goes."),
            ]
        case "tamagotchi-friends":
            return [
                String(localized: "On both devices, press A until the connection icon (the fifth one) is lit, then press B. Both Tamas need to be awake."),
                String(localized: "Choose BFF BUMP, VISIT BUMP, or EXCHANGE for a gift (A moves down) with B. Both of you pick the same one."),
                String(localized: "One of you chooses the right half of the heart, HOST or RECEIVE, and presses B until the screen shows CONNECT."),
                String(localized: "Within 30 seconds, the other chooses the left half, VISIT or GIVE, and presses B. The bump happens by itself."),
            ]
        case "4u", "4u-plain":
            return [
                String(localized: "Leave both devices on their home screen. Only one of you uses the menu: if both do, the connection fails."),
                String(localized: "On that device, press A until the connection icon (the second one) is lit, then press B. Choose あいさツーしん (Send Greeting) to swap profiles, or たまごっち4U for games (ツーしんゲーム), gifts (アイテムこうかん) and photos (きねんしゃしん)."),
                String(localized: "Keep choosing with B until the touch screen appears. The other device joins by itself. Gifts and photos can take about a minute."),
                String(localized: "To propose, one of you chooses プロポーズ (Propose), then する (Yes). After that, the other chooses プロポーズ, then うける (Accept)."),
            ]
        case "connection-v3":
            return [
                String(localized: "On both devices, press A until the connection icon (the fifth one, top right) is lit, then press B."),
                String(localized: "Choose V3 TO V3, the first option, with B. Then GAME, VISIT or PRESENT (A moves down) with B. Both of you pick the same one."),
                String(localized: "When both screens show STANDBY, one of you presses B."),
            ]
        case "uratama":
            return [
                String(localized: "On both devices, press A until the connection icon (the fifth one, top right) is lit, then press B."),
                String(localized: "Choose ウラたま (Uratama), the first option, with B. Then choose ゲーム (Game), and the same game on both. For a gift, the one giving it chooses あげる (Give) and the other もらう (Get)."),
                start,
            ]
        case "digimon-v1", "digimon-v2", "digimon-v3":
            return [
                String(localized: "On both devices, press A until the battle icon (the fourth one) is lit, then press B. Your Digimon needs to be past its baby stages to battle."),
                String(localized: "As soon as both screens show the battle screen, one of you presses A. Only one, and quickly: the battle screen closes after about 9 seconds."),
                String(localized: "Watch the battle. Both screens show who won."),
            ]
        case "some-fairy", "some-magical":
            return [
                open,
                String(localized: "Choose 다마고치 썸 with B, then 놀기 (Play), 아이템 교환 (Gift) or 프러포즈 (Marry) with B. A moves down. Both of you pick the same one."),
                start,
            ]
        case _ where NearbyLinkSession.isMeetsOn(deviceID):
            return [
                String(localized: "On both devices, press A until CONNECTION (the heart with waves) is lit, then press B."),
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
                String(localized: "On both devices, open the menu, swipe up, tap the connection icon (bottom right), then tap TAMAGOTCHI SMART."),
                String(localized: "One of you taps LISTEN. Right after that, the other taps SPEAK."),
                String(localized: "Keep both on screen. It takes about a minute, then the two Tamas meet."),
            ]
        case _ where deviceID.hasPrefix("pix"):
            return [
                String(localized: "On both devices, choose CONNECT, then PLAYDATE."),
                String(localized: "One of you chooses VISIT. The photo takes itself, and then a code appears on that screen."),
                String(localized: "The other chooses INVITE. The code arrives by itself: there is nothing to scan."),
                String(localized: "When the visitor shows up on the other screen, whoever sent it presses B and answers YES. To bring it home, touch all three buttons at once, or choose Press All 3 Buttons in the ⋯ menu."),
                String(localized: "Gifts work the same way: choose GIFTS, then GIVE on one device and RECEIVE on the other."),
            ]
        case "id", "id-melody":
            // The menu of the iD side names the older toy it meets.
            if peerDeviceID == "plus-color" {
                return [open, String(localized: "Press A once to move to プラスカラー, then press B."), start]
            }
            if peerDeviceID == "plus-color-hexa" {
                return [open, String(localized: "Press A twice to move to ヘキサゴンっち, then press B."), start]
            }
            return [open, String(localized: "Choose たまごっちiD, the first option, with B."), start]
        case "idl":
            if peerDeviceID == "id" || peerDeviceID == "id-melody" {
                return [open, String(localized: "Press A once to move to たまごっちiD, then press B."), start]
            }
            if peerDeviceID == "plus-color" {
                return [open, String(localized: "Press A twice to move to プラスカラー, then press B."), start]
            }
            return [
                open,
                String(localized: "Choose たまごっちiDL, the first option, with B."),
                String(localized: "Choose あそぶ (Play), the first option, with B."),
                start,
            ]
        case "plus-color":
            return [open, String(localized: "Choose たまごっち+カラー, the first option, with B."), start]
        case "plus-color-hexa":
            if peerDeviceID == "plus-color" {
                return [open, String(localized: "Press A once to move to たまごっち+カラー, then press B."), start]
            }
            return [open, String(localized: "Choose ヘキサゴンっち, the first option, with B."), start]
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
