import SwiftUI
import TamaCore

/// ⋯ > Friends: the list, or setting it up the first time. Optional, free,
/// and without accounts (see FriendsManager).
struct FriendsView: View {
    /// The Tama on screen, suggested when inviting.
    let current: TamaDevice?

    @State private var friends = FriendsManager.shared
    @Environment(\.dismiss) private var dismiss
    @State private var adding = false
    @State private var showingCode = false
    /// Goes up when a friend link leaves the page that was open.
    @State private var restarts = 0

    var body: some View {
        NavigationStack {
            Group {
                if friends.key == nil {
                    FriendsSetupView()
                } else if let state = friends.state {
                    switch state.me.status {
                    case "suspended": suspended
                    case "rename": FriendsRenameView()
                    default:
                        if state.me.disabled { DisabledFriendsView() } else { list(state) }
                    }
                } else {
                    loading
                }
            }
            .navigationTitle("Friends")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Image(systemName: "xmark") }
                        .accessibilityLabel("Close")
                }
                if friends.isOn {
                    ToolbarItem(placement: .primaryAction) {
                        Button { adding = true } label: { Image(systemName: "person.badge.plus") }
                            .accessibilityLabel("Add a Friend")
                    }
                }
            }
            .navigationDestination(isPresented: $adding) { AddFriendView() }
            .navigationDestination(isPresented: $showingCode) { FriendsRecoveryView() }
        }
        // Set up, removed, switched off: whatever was open doesn't fit anymore.
        .id("\(friends.key != nil) \(friends.isOn) \(restarts)")
        // A friend link goes first: this waits until that page is closed.
        .alert("Save Your Recovery Code", isPresented: Binding(get: { friends.justCreated && !adding && friends.pendingNumber == nil },
                                                               set: { if !$0 { friends.justCreated = false } })) {
            Button("Show Recovery Code") { showingCode = true }
            Button("Not Now", role: .cancel) {}
        } message: {
            Text("If you ever lose this device, it brings back your profile and your friends. You can also find it later in My Profile.")
        }
        // How an invitation of ours ended, once the sheet it was sent from is gone.
        .alert(friends.outcome ?? "", isPresented: Binding(get: { friends.outcome != nil && !friends.isChoosing },
                                                           set: { if !$0 { friends.clearOutcome() } })) {
            Button("OK") {}
        }
        // While the list is open it follows who comes and goes.
        .task {
            // Said on the play screen already.
            friends.clearOutcome()
            if friends.pendingNumber != nil, friends.isOn { adding = true }
            while !Task.isCancelled {
                await friends.refresh()
                try? await Task.sleep(for: .seconds(30))
            }
        }
        .onChange(of: friends.pendingNumber) { _, number in
            guard number != nil, friends.isOn, !adding else { return }
            restarts += 1
            adding = true
        }
        // A friend link tapped before there was a profile.
        .onChange(of: friends.isOn) { _, on in
            adding = on && friends.pendingNumber != nil
        }
        .onDisappear { friends.clearOutcome(); friends.notice = nil; friends.pendingNumber = nil; friends.justCreated = false }
    }

    private var loading: some View {
        ContentUnavailableView {
            if friends.isOffline { Label("You're offline", systemImage: "wifi.slash") } else { ProgressView() }
        } description: {
            if friends.isOffline { Text("Connect to the internet to see your friends.") }
        }
    }

    private var suspended: some View {
        List {
            Section {
                Text("This profile can't use Friends because it broke the community rules. Your pets and the rest of Tomomix aren't affected.")
            }
            Section { DeleteFriendsProfileButton() }
        }
    }

    private func list(_ state: FriendsState) -> some View {
        List {
            Section {
                NavigationLink { MyFriendsProfileView() } label: {
                    HStack(spacing: 12) {
                        FriendAvatarView(avatar: state.me.avatar, size: 52)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(state.me.nickname).font(.headline)
                            Text(state.me.shownNumber).font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
                            if state.me.appearOffline {
                                Text("Appearing offline").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            } footer: {
                if friends.isOffline {
                    Label("You're offline. Connect to the internet to see your friends' activity.", systemImage: "wifi.slash")
                }
            }

            if !friends.received.isEmpty {
                Section("Invitations") {
                    ForEach(friends.received) { ReceivedInviteRow(open: $0, current: current) }
                }
            }

            if !state.incoming.isEmpty {
                Section("Friend Requests") {
                    ForEach(state.incoming) { IncomingRequestRow(person: $0) }
                }
            }

            Section("My Friends") {
                if state.friends.isEmpty {
                    VStack(spacing: 12) {
                        Text("No friends here yet. Add someone with their friend number, or share yours.")
                            .multilineTextAlignment(.center)
                            .foregroundStyle(.secondary)
                        Button("Add a Friend") { adding = true }.buttonStyle(.borderedProminent)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 12)
                }
                ForEach(state.friends) { person in
                    NavigationLink { FriendDetailView(person: person, current: current) } label: {
                        FriendRow(person: person, current: current)
                    }
                }
            }

            if !state.outgoing.isEmpty {
                Section("Sent Requests") {
                    ForEach(state.outgoing) { person in
                        HStack(spacing: 12) {
                            FriendAvatarView(avatar: person.avatar, size: 40)
                            Text(person.name)
                            Spacer()
                            FriendsButton("Cancel") { try await friends.dropRequest(person) }
                                .buttonStyle(.bordered)
                        }
                    }
                }
            }
        }
    }
}

// MARK: - Pieces

/// A button for a call to the server: it waits, and says what went wrong
/// right there.
struct FriendsButton: View {
    let title: LocalizedStringKey
    var role: ButtonRole?
    var wide = false
    let action: () async throws -> Void
    @State private var working = false
    @State private var problem: String?

    init(_ title: LocalizedStringKey, role: ButtonRole? = nil, wide: Bool = false, action: @escaping () async throws -> Void) {
        self.title = title
        self.role = role
        self.wide = wide
        self.action = action
    }

    var body: some View {
        Button(role: role) {
            working = true
            Task {
                do { try await action() } catch { problem = (error as? FriendsError)?.text }
                working = false
            }
        } label: {
            Text(title).opacity(working ? 0 : 1).overlay { if working { ProgressView() } }
                .frame(maxWidth: wide ? .infinity : nil)
        }
        .disabled(working)
        .alert(problem ?? "", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button("OK") {}
        }
    }
}

/// "Playing Tamagotchi P's", with its dot.
struct FriendStatusText: View {
    let person: FriendPerson
    /// Only "P's" for who is online: the Connect button takes most of the row.
    var short = false

    private var toy: String? { person.model.flatMap { DeviceCatalog.findModel($0)?.modelTitle } }

    var body: some View {
        // An old list can't say who is online now.
        let state = FriendsManager.shared.isOffline ? .offline : (person.state ?? .offline)
        HStack(spacing: 5) {
            Circle()
                .fill(state == .online ? Color.green : state == .busy ? .orange : .gray.opacity(0.5))
                .frame(width: 8, height: 8)
            Group {
                switch (state, toy) {
                case (.offline, let toy?): Text("Last played \(toy)")
                case (.offline, nil): Text("Offline")
                case (.busy, let toy?): Text("Busy · \(toy)")
                case (.busy, nil): Text("Busy")
                case (.online, let toy?) where short: Text(verbatim: Self.short(toy)).accessibilityLabel(Text("Playing \(toy)"))
                case (.online, let toy?): Text("Playing \(toy)")
                case (.online, nil): Text("Online")
                }
            }
            .lineLimit(1)
        }
        .font(.caption)
        .foregroundStyle(.secondary)
    }

    /// Without "Tamagotchi", except where the rest reads like something else
    /// next to a friend's name ("Friends", "On").
    private static func short(_ toy: String) -> String {
        guard toy.hasPrefix("Tamagotchi ") else { return toy }
        let rest = String(toy.dropFirst("Tamagotchi ".count))
        if rest == "(Original)" { return "Original" }
        return rest == "Friends" || rest.hasPrefix("On (") ? "Tama " + rest : rest
    }
}

struct FriendRow: View {
    let person: FriendPerson
    let current: TamaDevice?

    var body: some View {
        HStack(spacing: 12) {
            FriendAvatarView(avatar: person.avatar, size: 44)
            VStack(alignment: .leading, spacing: 2) {
                Text(person.name).lineLimit(1)
                FriendStatusText(person: person, short: true)
            }
            Spacer(minLength: 8)
            InviteFriendButton(person: person, current: current)
        }
    }
}

/// Invite, the countdown while it's open, or the wait after one.
struct InviteFriendButton: View {
    let person: FriendPerson
    let current: TamaDevice?
    @State private var friends = FriendsManager.shared
    @State private var choosing = false

    var body: some View {
        let fits = FriendsManager.fitting(with: person)
        TimelineView(.periodic(from: .now, by: 1)) { _ in
            if let sent = friends.sent, sent.invite.friend?.id == person.id {
                Button("Cancel (\(sent.secondsLeft)s)") { Task { await friends.cancelInvite() } }
                    .accessibilityLabel("Cancel Invitation")
            } else if friends.cooldown(for: person) > 0 {
                Button("Connect (\(friends.cooldown(for: person))s)") {}.disabled(true)
            } else if person.state == .online, !friends.isOffline {
                Button("Connect") {
                    if fits.isEmpty { friends.sayCant(person) } else { choosing = true }
                    // What they have may have changed.
                    Task { await friends.refresh() }
                }
                    .disabled(friends.busy || friends.sent != nil || FriendsManager.fitting(nil).isEmpty)
            }
        }
        .font(.subheadline.weight(.semibold))
        .monospacedDigit()
        .buttonStyle(.bordered)
        .sheet(isPresented: $choosing) {
            ChooseTamaView(title: "Invite \(person.name)", action: "Send Invitation", devices: fits, current: suggested(fits)) {
                try await friends.invite(person, with: $0)
            }
            .onAppear { friends.isChoosing = true }
            .onDisappear { friends.isChoosing = false }
            .onChange(of: fits.isEmpty) { _, none in
                guard none else { return }
                friends.sayCant(person)
                choosing = false
            }
        }
    }
}

extension InviteFriendButton {
    /// The Tama on screen, or one for what the friend is playing.
    private func suggested(_ fits: [TamaDevice]) -> TamaDevice? {
        fits.first { $0.id == current?.id }
            ?? person.model.flatMap { model in fits.first { NearbyLinkSession.canLink($0.modelID, model) } }
    }
}

/// An invitation, answered right on it: ✓ connects at once, with the Tama on
/// screen or the one picked in the line below.
struct ReceivedInviteRow: View {
    let open: FriendsManager.OpenInvite
    let current: TamaDevice?
    @State private var friends = FriendsManager.shared
    @State private var picked: TamaDevice.ID?
    @State private var working = false
    @State private var problem: String?

    var body: some View {
        let devices = FriendsManager.fitting(open.invite.model)
        let pick = devices.first { $0.id == picked } ?? devices.first { $0.id == current?.id } ?? devices.first
        VStack(spacing: 10) {
            HStack(spacing: 12) {
                if let friend = open.invite.friend { FriendAvatarView(avatar: friend.avatar, size: 44) }
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(open.name) wants to connect").lineLimit(2)
                    if friends.isAnswering || working {
                        HStack(spacing: 6) { ProgressView().controlSize(.mini); Text("Connecting…") }
                            .font(.caption).foregroundStyle(.secondary)
                    } else {
                        TimelineView(.periodic(from: .now, by: 1)) { _ in
                            status.font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                        }
                    }
                }
                Spacer(minLength: 8)
                if !friends.isAnswering, !working {
                    answer("xmark", "Decline", filled: false) { Task { await friends.decline(open) } }
                    answer("checkmark", "Accept", filled: true) { if let pick { accept(with: pick) } }
                        .disabled(pick == nil)
                }
            }
            if devices.count > 1, !friends.isAnswering, !working {
                Divider()
                HStack {
                    Text("Play with")
                    Spacer(minLength: 8)
                    Menu {
                        Picker("Play with", selection: Binding(get: { pick?.id }, set: { picked = $0 })) {
                            ForEach(devices) { Text($0.title).tag(Optional($0.id)) }
                        }
                    } label: {
                        HStack(spacing: 4) {
                            Text(pick?.title ?? "").lineLimit(1)
                            Image(systemName: "chevron.down").font(.caption.weight(.semibold))
                        }
                        .fontWeight(.semibold)
                    }
                }
                .font(.subheadline)
            }
        }
        .alert(problem ?? "", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button("OK") {}
        }
    }

    /// "Playing Tama-Go · 53 s".
    private var status: Text {
        let left = Text("\(open.secondsLeft) s").accessibilityLabel(Text("\(open.secondsLeft) seconds left"))
        guard let toy = open.invite.model.flatMap({ DeviceCatalog.findModel($0)?.modelTitle }) else { return left }
        return Text("\(Text("Playing \(toy)")) · \(left)")
    }

    private func answer(_ icon: String, _ label: LocalizedStringKey, filled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 16, weight: .bold))
                .foregroundStyle(filled ? Color.white : .secondary)
                .frame(width: 42, height: 42)
                .background(filled ? AnyShapeStyle(.tint) : AnyShapeStyle(.quaternary), in: Circle())
        }
        // Each takes its own taps, not the whole row's.
        .buttonStyle(.borderless)
        .accessibilityLabel(label)
    }

    private func accept(with device: TamaDevice) {
        working = true
        Task {
            do { try await friends.accept(open, with: device) } catch { problem = (error as? FriendsError)?.text }
            working = false
        }
    }
}

/// Which of my Tamas connects. Only this player sees the list. The button
/// stays at the bottom, however long the list, which opens at the one picked.
struct ChooseTamaView: View {
    let title: LocalizedStringKey
    let action: LocalizedStringKey
    let devices: [TamaDevice]
    let current: TamaDevice?
    let onPick: (TamaDevice) async throws -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var picked: TamaDevice.ID?

    var body: some View {
        let pick = devices.first { $0.id == picked } ?? devices.first { $0.id == current?.id } ?? devices.first
        NavigationStack {
            ScrollViewReader { list in
                List {
                    Section {
                        ForEach(devices) { device in
                            Button { picked = device.id } label: {
                                HStack {
                                    Text(device.title).foregroundStyle(Color.primary)
                                    Spacer()
                                    if device.id == pick?.id { Image(systemName: "checkmark").foregroundStyle(.tint) }
                                }
                            }
                            .accessibilityAddTraits(device.id == pick?.id ? .isSelected : [])
                        }
                    } header: {
                        Text("Play with")
                    }
                }
                // Only on opening, not when a row is tapped.
                .onAppear {
                    guard picked == nil, let id = pick?.id else { return }
                    // Stays picked, whatever the friend plays meanwhile.
                    picked = id
                    list.scrollTo(id, anchor: .center)
                }
            }
            .modifier(BottomButtonBar {
                FriendsButton(action, wide: true) {
                    guard let pick else { return }
                    try await onPick(pick)
                    dismiss()
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .controlSize(.large)
                .disabled(pick == nil || FriendsManager.shared.busy)
            })
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

/// A button that stays under a list while its rows scroll behind it.
private struct BottomButtonBar<Bar: View>: ViewModifier {
    @ViewBuilder let bar: Bar

    func body(content: Content) -> some View {
        let padded = bar.scenePadding(.horizontal).padding(.vertical, 12)
        if #available(iOS 26, *) {
            content.safeAreaBar(edge: .bottom) { padded }
        } else {
            content.safeAreaInset(edge: .bottom, spacing: 0) { padded.background(.bar) }
        }
    }
}

struct IncomingRequestRow: View {
    let person: FriendPerson
    @State private var friends = FriendsManager.shared

    var body: some View {
        HStack(spacing: 12) {
            FriendAvatarView(avatar: person.avatar, size: 44)
            Text(person.name).lineLimit(1)
            Spacer(minLength: 8)
            FriendsButton("Accept") { try await friends.accept(person) }.buttonStyle(.borderedProminent)
            RequestMenu(person: person)
        }
        .modifier(BlockAndReportItems(person: person))
    }
}

/// The other answers to a request.
private struct RequestMenu: View {
    let person: FriendPerson

    var body: some View {
        Menu {
            Button("Decline") { Task { try? await FriendsManager.shared.dropRequest(person) } }
            BlockAndReportItems.Trigger(person: person)
        } label: {
            Image(systemName: "ellipsis.circle").imageScale(.large)
        }
        .accessibilityLabel("More")
    }
}

/// On the pages with one's own QR code: the request of the friend who just
/// scanned it, answered right there. VoiceOver hears it from FriendsManager.
struct RequestBanner: ViewModifier {
    @State private var friends = FriendsManager.shared
    /// Being accepted: kept once it's gone from the list.
    @State private var accepted: FriendPerson?
    @State private var done = false
    /// Stays until answered: a newer request, listed first, must not slip
    /// under a finger that's about to accept this one.
    @State private var shown: String?

    func body(content: Content) -> some View {
        let incoming = friends.state?.incoming ?? []
        let person = accepted ?? incoming.first { $0.id == shown } ?? incoming.first
        content
            // Moves up with the keyboard.
            .safeAreaInset(edge: .bottom) {
                if let person {
                    card(person)
                        .id(person.id)
                        .transition(.move(edge: .bottom))
                }
            }
            .onChange(of: person?.id, initial: true) { _, id in shown = id }
            .animation(.smooth, value: person?.id)
            .animation(.smooth, value: done)
            .sensoryFeedback(trigger: incoming.map(\.id)) { old, new in
                AppSettings.hapticsEnabled && !Set(new).isSubset(of: old) ? .success : nil
            }
            .task(id: done) {
                guard done else { return }
                try? await Task.sleep(for: .seconds(3))
                accepted = nil
                done = false
            }
    }

    private func card(_ person: FriendPerson) -> some View {
        VStack(spacing: 12) {
            HStack(spacing: 12) {
                FriendAvatarView(avatar: person.avatar, size: 44)
                Group {
                    if done { Text("You're now friends!") } else { Text("\(person.name) sent you a friend request") }
                }
                .font(.headline)
                .lineLimit(2)
                .frame(maxWidth: .infinity, alignment: .leading)
                if !done { RequestMenu(person: person) }
            }
            if !done {
                FriendsButton("Accept", wide: true) { try await accept(person) }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
            }
        }
        .padding(16)
        .modifier(BannerBackground())
        .modifier(BlockAndReportItems(person: person))
        .frame(maxWidth: 500)
        .padding(.horizontal, 16)
        .padding(.bottom, 8)
    }

    private func accept(_ person: FriendPerson) async throws {
        accepted = person
        do { try await friends.accept(person) } catch { accepted = nil; throw error }
        done = true
    }
}

private struct BannerBackground: ViewModifier {
    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: 28)
        if #available(iOS 26.0, *) {
            content.glassEffect(.regular, in: shape)
        } else {
            content.background(.regularMaterial, in: shape)
        }
    }
}

struct FriendDetailView: View {
    let person: FriendPerson
    let current: TamaDevice?
    @State private var friends = FriendsManager.shared
    @State private var removing = false
    @Environment(\.dismiss) private var dismiss

    /// Follows the list while it's open.
    private var now: FriendPerson { friends.state?.friends.first { $0.id == person.id } ?? person }

    var body: some View {
        List {
            Section {
                VStack(spacing: 8) {
                    FriendAvatarView(avatar: now.avatar, size: 96)
                    Text(now.name).font(.title2.bold())
                    FriendStatusText(person: now)
                    InviteFriendButton(person: now, current: current)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 8)
            }
            Section {
                Button("Remove Friend", role: .destructive) { removing = true }
                BlockAndReportItems.Trigger(person: now)
            }
        }
        .navigationTitle(now.name)
        .navigationBarTitleDisplayMode(.inline)
        .modifier(BlockAndReportItems(person: now))
        .confirmationDialog("Remove \(now.name) from your friends?", isPresented: $removing, titleVisibility: .visible) {
            Button("Remove Friend", role: .destructive) { Task { try? await friends.unfriend(person) } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("They won't be told.")
        }
        .onChange(of: friends.state?.friends.contains { $0.id == person.id }) { _, still in if still == false { dismiss() } }
    }
}

/// Block and report, the same for a friend and for a request. The buttons
/// (Trigger) may sit in a menu; the questions hang on the row or the page.
struct BlockAndReportItems: ViewModifier {
    let person: FriendPerson
    @State private var friends = FriendsManager.shared
    @State private var asked = BlockAndReport.shared

    private func showing(_ step: BlockAndReport.Step) -> Binding<Bool> {
        Binding(get: { asked.step == step && asked.person == person.id }, set: { if !$0, asked.step == step { asked.step = nil } })
    }

    struct Trigger: View {
        let person: FriendPerson
        var body: some View {
            Button("Block Player…", role: .destructive) { BlockAndReport.shared.ask(.block, person) }
            Button("Report…", role: .destructive) { BlockAndReport.shared.ask(.report, person) }
        }
    }

    func body(content: Content) -> some View {
        content
            .confirmationDialog("Block \(person.name)?", isPresented: showing(.block), titleVisibility: .visible) {
                Button("Block Player", role: .destructive) { block() }
                Button("Block Player and Change My Friend Number", role: .destructive) { block(changeNumber: true) }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("You won't be friends anymore, and they can't send you requests or invitations. They won't be told.")
            }
            .confirmationDialog("Report \(person.name)", isPresented: showing(.report), titleVisibility: .visible) {
                Button("Inappropriate nickname") { report("nickname") }
                Button("Harassment or repeated invitations") { report("harassment") }
                Button("Other") { report("other") }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("What is wrong?")
            }
            .alert("Report submitted. Thank you for helping keep Tomomix safe.", isPresented: showing(.thanks)) {
                Button("Block Player", role: .destructive) { block() }
                Button("Done", role: .cancel) {}
            }
            .alert(asked.problem ?? "", isPresented: showing(.problem)) { Button("OK") {} }
    }

    private func block(changeNumber: Bool = false) {
        Task {
            do { try await friends.block(person, changeNumber: changeNumber) } catch { asked.failed(error, person) }
        }
    }

    private func report(_ reason: String) {
        Task {
            do { try await friends.report(person, reason: reason); asked.ask(.thanks, person) } catch { asked.failed(error, person) }
        }
    }
}

@MainActor
@Observable
final class BlockAndReport {
    static let shared = BlockAndReport()
    enum Step { case block, report, thanks, problem }
    var step: Step?
    private(set) var person: String?
    private(set) var problem: String?

    func ask(_ step: Step, _ person: FriendPerson) {
        self.person = person.id
        // A menu or a dialog has to close first.
        Task { try? await Task.sleep(for: .milliseconds(350)); self.step = step }
    }

    func failed(_ error: Error, _ person: FriendPerson) {
        problem = (error as? FriendsError)?.text
        ask(.problem, person)
    }
}

struct AddFriendView: View {
    @State private var friends = FriendsManager.shared
    @State private var text = ""
    @State private var result: String?
    /// The number came with a link: only that friend matters then.
    @State private var scanned = false

    var body: some View {
        List {
            if scanned { found } else { typing }
        }
        .navigationTitle("Add a Friend")
        .navigationBarTitleDisplayMode(.inline)
        .modifier(RequestBanner())
        .onAppear(perform: takePending)
        .onChange(of: friends.pendingNumber) { _, _ in takePending() }
    }

    private var found: some View {
        Section {
            VStack(spacing: 12) {
                Image(systemName: result == nil ? "person.badge.plus" : "checkmark.circle.fill")
                    .font(.system(size: 44))
                    .foregroundStyle(result == nil ? Color.accentColor : .green)
                    .accessibilityHidden(true)
                if let result {
                    Text(result).font(.headline).multilineTextAlignment(.center)
                } else {
                    Text("Add this friend?").font(.title2.bold())
                }
                Text(text).font(.title.bold().monospacedDigit())
                if result == nil {
                    FriendsButton("Send Friend Request", action: send)
                        .buttonStyle(.borderedProminent)
                        .controlSize(.large)
                        .padding(.top, 6)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
        }
    }

    @ViewBuilder
    private var typing: some View {
        Section {
            TextField("1234-5678", text: $text)
                .keyboardType(.numberPad)
                .font(.title2.monospacedDigit())
                .onChange(of: text) { _, new in
                    let shown = Self.shown(new)
                    if shown != new { text = shown }
                }
            FriendsButton("Send Friend Request", action: send)
                .disabled(FriendsClient.digits(text) == nil)
        } header: {
            Text("Your friend's number")
        } footer: {
            if let result { Text(result).foregroundStyle(.green) } else { Text("Your friend finds it at the top of their Friends screen.") }
        }
        if let me = friends.state?.me { Section("Or share yours") { MyFriendNumber(me: me) } }
    }

    private func send() async throws {
        result = nil
        let made = try await friends.add(number: text)
        if !scanned { text = "" }
        result = made ? String(localized: "You're now friends!") : String(localized: "Request sent. They'll be in your list once they accept.")
    }

    private func takePending() {
        guard let number = friends.pendingNumber else { return }
        friends.pendingNumber = nil
        text = Self.shown(number)
        result = nil
        scanned = true
    }

    private static func shown(_ typed: String) -> String {
        let digits = String(typed.filter { $0.isASCII && $0.isNumber }.prefix(8))
        return digits.count > 4 ? "\(digits.prefix(4))-\(digits.dropFirst(4))" : digits
    }
}

/// The number to give out: as text, a link and a QR code.
struct MyFriendNumber: View {
    let me: FriendsState.Me
    @State private var copied = false
    @State private var code: UIImage?

    var body: some View {
        let link = FriendsClient.link(to: me.number)
        VStack(spacing: 14) {
            Text(me.shownNumber).font(.title.bold().monospacedDigit()).textSelection(.enabled)
            // Its place is kept while it's drawn, so the page opens at once.
            Group {
                if let code { Image(uiImage: code).interpolation(.none).resizable().scaledToFit() } else { Color.clear }
            }
            .frame(width: 170, height: 170)
            .padding(12)
            .background(.white, in: RoundedRectangle(cornerRadius: 16))
            .accessibilityElement()
            .accessibilityLabel("QR code with your friend link")
            .task(id: link) {
                let text = link.absoluteString
                code = await Task.detached(priority: .userInitiated) { QRCode.image(text) }.value
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 8)
        Button {
            UIPasteboard.general.string = me.shownNumber
            copied = true
        } label: {
            Label(copied ? "Copied" : "Copy Number", systemImage: copied ? "checkmark" : "doc.on.doc")
        }
        ShareLink(item: link, message: Text("Add me as a friend in Tomomix! My friend number is \(me.shownNumber).")) {
            Label("Share Link…", systemImage: "square.and.arrow.up")
        }
    }
}

enum QRCode {
    /// Slow the first time (Core Image starts up): not on the main thread.
    nonisolated static func image(_ text: String) -> UIImage? {
        guard let filter = CIFilter(name: "CIQRCodeGenerator") else { return nil }
        filter.setValue(Data(text.utf8), forKey: "inputMessage")
        guard let output = filter.outputImage, let image = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: image)
    }
}

/// The avatar on the play screen (top left), which widens for a moment
/// when a friend invites.
struct FriendsBarButton: View {
    /// Off where there is only room for the avatar: an iPhone Duo's side
    /// column, which also gives the button its shape.
    var showsMessage = true
    let action: () -> Void
    @State private var friends = FriendsManager.shared

    private var ownGlass: Bool {
        if #available(iOS 26.0, *) { showsMessage } else { false }
    }

    private var message: String? { showsMessage ? friends.capsule : nil }

    var body: some View {
        if let me = friends.state?.me {
            let avatar = friends.received.last?.invite.friend?.avatar ?? me.avatar
            Group {
                if ownGlass {
                    // The bar changes the size of its place at once: a hidden
                    // copy fills it, and the button widens and narrows from
                    // the left edge, never around the middle.
                    label(avatar).hidden().overlay(alignment: .leading) { button(avatar).geometryGroup() }
                } else {
                    button(avatar)
                }
            }
            // On top of the button: inside it, the glass washes it out.
            .overlay(alignment: .topTrailing) {
                if message == nil { FriendsBadge().allowsHitTesting(false) }
            }
        }
    }

    private func button(_ avatar: FriendAvatar) -> some View {
        Button(action: action) { label(avatar) }
            .modifier(FaceGlass(color: FriendAvatarParts.color(avatar.color), own: ownGlass))
            .animation(.snappy, value: message)
            .accessibilityLabel(friends.capsule ?? friends.title)
            .accessibilityValue(friends.hasNews ? Text("New activity") : Text(verbatim: ""))
    }

    private func label(_ avatar: FriendAvatar) -> some View {
        HStack(spacing: 8) {
            face(avatar)
            if let text = message {
                AtMost(width: ownGlass ? Self.messageRoom : .infinity) {
                    Text(text).font(.subheadline.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.8)
                        .foregroundStyle(textColor(on: avatar))
                }
            }
        }
        .padding(.trailing, message == nil ? 0 : ownGlass ? 14 : 6)
    }

    /// What the avatar, the menu button and the margins leave: a wider
    /// button doesn't fit, and the bar would hide it whole.
    private static var messageRoom: CGFloat {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        return max(80, (scene?.coordinateSpace.bounds.width ?? 375) - 162)
    }

    /// On Liquid Glass the button itself is the face's color, so only the
    /// features are drawn, as large as the button; before, a round avatar.
    @ViewBuilder
    private func face(_ avatar: FriendAvatar) -> some View {
        if #available(iOS 26.0, *) {
            let side: CGFloat = ownGlass ? 44 : 30
            FriendAvatarView(avatar: avatar, size: 46, faceOnly: true).frame(width: side, height: side)
        } else {
            FriendAvatarView(avatar: avatar, size: 30)
        }
    }

    private func textColor(on avatar: FriendAvatar) -> Color {
        guard #available(iOS 26.0, *) else { return .primary }
        return FriendAvatarParts.isDark(avatar.color) ? .white : Color(red: 0.11, green: 0.09, blue: 0.24)
    }
}

/// As wide as its one view wants, up to a limit, whatever room is offered.
private struct AtMost: Layout {
    let width: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let view = subviews.first else { return .zero }
        let ideal = view.sizeThatFits(.unspecified)
        return ideal.width <= width ? ideal : CGSize(width: width, height: ideal.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews.first?.place(at: CGPoint(x: bounds.minX, y: bounds.midY), anchor: .leading, proposal: ProposedViewSize(bounds.size))
    }
}

private struct FaceGlass: ViewModifier {
    let color: Color
    let own: Bool
    func body(content: Content) -> some View {
        if #available(iOS 26.0, *), own {
            content.buttonStyle(.plain).contentShape(.capsule)
                // The message never shows outside the glass as it widens.
                .clipShape(.capsule)
                .glassEffect(.regular.tint(color).interactive(), in: .capsule)
        } else if #available(iOS 26.0, *) {
            content.buttonStyle(.glassProminent).tint(color)
        } else {
            content
        }
    }
}

/// On the avatar: how many friends are online, in green. Red when a request
/// or an invitation waits, with or without someone online.
private struct FriendsBadge: View {
    private let friends = FriendsManager.shared

    var body: some View {
        let count = friends.onlineCount ?? 0
        if count > 0 {
            Text(verbatim: "\(count)")
                .font(.system(size: 11, weight: .bold, design: .rounded))
                .foregroundStyle(.white)
                .padding(.horizontal, 4)
                .frame(minWidth: 17, minHeight: 17)
                .background(friends.hasNews ? Color.red : Color(red: 0.08, green: 0.55, blue: 0.24), in: .capsule)
                .fixedSize()
                // As a picture: the toolbar's glass would darken plain text and color.
                .drawingGroup()
                .offset(x: 7, y: -7)
        } else if friends.hasNews {
            FriendsDot().drawingGroup()
        }
    }
}

struct FriendsDot: View {
    var body: some View { Circle().fill(.red).frame(width: 9, height: 9) }
}
