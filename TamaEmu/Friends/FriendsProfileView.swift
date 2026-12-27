import SwiftUI

// Friends: setting up a profile, and everything about one's own.

/// A nickname field with its counter. Never filled in for the player.
struct NicknameField: View {
    @Binding var nickname: String

    var body: some View {
        HStack {
            TextField("Nickname", text: $nickname)
                .textInputAutocapitalization(.words)
                .autocorrectionDisabled()
                .onChange(of: nickname) { _, new in if new.count > 16 { nickname = String(new.prefix(16)) } }
            Text(verbatim: "\(nickname.count)/16").font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                .accessibilityHidden(true)
        }
    }

    static func isFine(_ text: String) -> Bool { !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}

struct AvatarEditor: View {
    @Binding var avatar: FriendAvatar

    var body: some View {
        VStack(spacing: 14) {
            FriendAvatarView(avatar: avatar, size: 110)
            row("Color", FriendAvatarParts.colors.map(\.name), \.color)
            row("Eyes", FriendAvatarParts.eyes.map(\.name), \.eyes)
            row("Nose", FriendAvatarParts.noses.map(\.name), \.nose)
            row("Mouth", FriendAvatarParts.mouths.map(\.name), \.mouth)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 8)
    }

    private func changed(_ part: WritableKeyPath<FriendAvatar, String>, to name: String) -> FriendAvatar {
        var shown = avatar
        shown[keyPath: part] = name
        return shown
    }

    private func row(_ title: LocalizedStringKey, _ names: [String], _ part: WritableKeyPath<FriendAvatar, String>) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.caption).foregroundStyle(.secondary)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 10) {
                    ForEach(Array(names.enumerated()), id: \.element) { index, name in
                        let chosen = avatar[keyPath: part] == name
                        Button { avatar[keyPath: part] = name } label: {
                            FriendAvatarView(avatar: changed(part, to: name), size: 46)
                                .padding(3)
                                .overlay { Circle().strokeBorder(chosen ? Color.accentColor : .clear, lineWidth: 2.5) }
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(Text(title) + Text(verbatim: " \(index + 1)"))
                        .accessibilityAddTraits(chosen ? .isSelected : [])
                    }
                }
            }
        }
    }
}

struct FriendsSetupView: View {
    @State private var friends = FriendsManager.shared

    var body: some View {
        List {
            if let notice = friends.notice { Section { Text(notice) } }
            Section {
                VStack(spacing: 14) {
                    HStack(spacing: -10) {
                        FriendAvatarView(avatar: .init(color: "blue", eyes: "big", nose: "oval", mouth: "grin"), size: 60)
                        FriendAvatarView(avatar: .first, size: 72).zIndex(1)
                        FriendAvatarView(avatar: .init(color: "yellow", eyes: "side", nose: "beak", mouth: "tongue"), size: 60)
                    }
                    Text("Play with your friends").font(.title2.bold())
                    Text("See when your friends are playing and invite them to connect. It's free and optional, with no account and no chat.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 10)
            }
            Section {
                NavigationLink("Create a Profile") { CreateFriendsProfileView() }
                NavigationLink("Link an Existing Device") { LinkFriendsDeviceView() }
                NavigationLink("Restore with Recovery Code") { RestoreFriendsView() }
            } footer: {
                Text("Already use Friends on another device? Link it, so both share one profile.")
            }
        }
    }
}

struct CreateFriendsProfileView: View {
    @State private var friends = FriendsManager.shared
    @State private var avatar = FriendAvatarParts.random()
    @State private var nickname = ""
    @State private var agreed = false

    var body: some View {
        List {
            Section { AvatarEditor(avatar: $avatar) }
            Section {
                NicknameField(nickname: $nickname)
            } footer: {
                Text("Your friends see this name. Please don't use your full real name.")
            }
            Section {
                CommunityRules()
                Toggle("I agree to the community rules", isOn: $agreed)
            }
            Section {
                FriendsButton("Create Profile") { try await friends.create(nickname: nickname, avatar: avatar) }
                    .frame(maxWidth: .infinity)
                    .disabled(!agreed || !NicknameField.isFine(nickname))
            }
        }
        .navigationTitle("Create a Profile")
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct CommunityRules: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Community rules").font(.headline)
            Text("• Be kind.\n• Choose a nickname that's fine for all ages.\n• Don't share personal information in it, and don't pretend to be someone else.\n• Don't bother people with repeated requests or invitations.\n• Breaking the rules can cost you your nickname or your access to Friends.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .padding(.vertical, 4)
    }
}

/// Whose profile a code opens, before saying yes.
private struct FoundProfile: View {
    let found: FriendsAnswer

    var body: some View {
        HStack(spacing: 12) {
            FriendAvatarView(avatar: found.avatar ?? .first, size: 52)
            VStack(alignment: .leading) {
                Text(found.nickname ?? "").font(.headline)
                Text("Friends: \(found.friends ?? 0)").font(.caption).foregroundStyle(.secondary)
            }
        }
    }
}

struct LinkFriendsDeviceView: View {
    @State private var friends = FriendsManager.shared
    @State private var code = ""
    @State private var found: FriendsAnswer?

    var body: some View {
        List {
            Section {
                TextField("ABCDEF", text: $code)
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .font(.title2.monospaced())
                    .onChange(of: code) { _, new in
                        found = nil
                        let clean = String(new.uppercased().filter { $0.isASCII && $0.isLetter }.prefix(6))
                        if clean != new { code = clean }
                    }
                if found == nil {
                    FriendsButton("Continue") { found = try await friends.preview(pairCode: code) }.disabled(code.count != 6)
                }
            } footer: {
                Text("On your other device, open Friends, tap your profile, then Link Another Device. Type the code it shows.")
            }
            if let found {
                Section("Use this profile here?") {
                    FoundProfile(found: found)
                    FriendsButton("Link This Device") { try await friends.linkHere(pairCode: code) }
                }
            }
        }
        .navigationTitle("Link an Existing Device")
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct RestoreFriendsView: View {
    @State private var friends = FriendsManager.shared
    @State private var code = ""
    @State private var found: FriendsAnswer?
    @State private var full: [FriendDevice] = []

    var body: some View {
        List {
            Section {
                TextField("Recovery Code", text: $code, axis: .vertical)
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .font(.body.monospaced())
                    .onChange(of: code) { _, _ in found = nil; full = [] }
                if found == nil {
                    FriendsButton("Continue") { found = try await friends.preview(recoveryCode: code) }
                        .disabled(code.filter(\.isLetter).isEmpty)
                }
            } footer: {
                Text("The code you saved when you made your profile. It isn't the Sync recovery code.")
            }
            if let found, full.isEmpty {
                Section("Use this profile here?") {
                    FoundProfile(found: found)
                    FriendsButton("Restore") {
                        do { try await friends.restore(recoveryCode: code) } catch FriendsError.server("devices_full", _, let devices?) { full = devices }
                    }
                }
            }
            if !full.isEmpty {
                Section {
                    ForEach(full) { device in
                        HStack {
                            Text(device.name)
                            Spacer()
                            FriendsButton("Replace") { try await friends.restore(recoveryCode: code, retire: device.id) }.buttonStyle(.bordered)
                        }
                    }
                } header: {
                    Text("Replace which device?")
                } footer: {
                    Text("This profile already has 5 devices. The one you choose is unlinked.")
                }
            }
        }
        .navigationTitle("Restore")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// After a nickname was reset.
struct FriendsRenameView: View {
    @State private var friends = FriendsManager.shared
    @State private var nickname = ""

    var body: some View {
        List {
            Section {
                NicknameField(nickname: $nickname)
                FriendsButton("Save") { try await friends.change(nickname: nickname) }.disabled(!NicknameField.isFine(nickname))
            } header: {
                Text("Please choose a different nickname.")
            } footer: {
                Text("Your nickname was reset because it didn't follow the community rules. Your friends are still here.")
            }
            Section { DeleteFriendsProfileButton() }
        }
    }
}

struct DisabledFriendsView: View {
    @State private var friends = FriendsManager.shared

    var body: some View {
        List {
            Section {
                Text("Friends is off on all your linked devices. Nobody can see you or invite you. Your friends list is safe.")
                FriendsButton("Turn On Friends") { try await friends.turn("disabled", false) }
            }
            Section { DeleteFriendsProfileButton() }
        }
    }
}

struct DeleteFriendsProfileButton: View {
    @State private var friends = FriendsManager.shared
    @State private var asking = false

    var body: some View {
        Button("Delete Profile…", role: .destructive) { asking = true }
            .confirmationDialog("Delete your Friends profile?", isPresented: $asking, titleVisibility: .visible) {
                Button("Delete Profile", role: .destructive) { Task { try? await friends.deleteProfile() } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Your nickname, avatar, friend number and friends are deleted for good, on all your linked devices. Your pets aren't affected.")
            }
    }
}

/// A switch the server keeps: it goes back if that failed.
private struct FriendsSwitch: View {
    let title: LocalizedStringKey
    let isOn: Bool
    let setting: String
    @State private var pending: Bool?

    var body: some View {
        Toggle(title, isOn: Binding(get: { pending ?? isOn }, set: { new in
            pending = new
            Task {
                try? await FriendsManager.shared.turn(setting, new)
                pending = nil
            }
        }))
        .disabled(pending != nil)
    }
}

struct MyFriendsProfileView: View {
    @State private var friends = FriendsManager.shared
    @State private var asking: Question?
    @State private var renaming: FriendDevice?
    @State private var newName = ""

    private enum Question: Identifiable, Equatable {
        case number, off, remove(FriendDevice)
        var id: String { if case .remove(let device) = self { device.id } else { self == .number ? "number" : "off" } }
    }

    var body: some View {
        List {
            if let state = friends.state {
                Section {
                    NavigationLink { EditFriendsProfileView(nickname: state.me.nickname, avatar: state.me.avatar) } label: {
                        HStack(spacing: 14) {
                            FriendAvatarView(avatar: state.me.avatar, size: 68)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(state.me.nickname).font(.title3.bold())
                                Text("Edit nickname and avatar").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
                Section("My friend number") {
                    MyFriendNumber(me: state.me)
                    Button("Get a New Number…") { asking = .number }
                }
                Section {
                    FriendsSwitch(title: "Appear Offline", isOn: state.me.appearOffline, setting: "appearOffline")
                    FriendsSwitch(title: "Allow Friend Requests", isOn: state.me.requestsOpen, setting: "requestsOpen")
                    NavigationLink("Blocked Players") { BlockedPlayersView() }
                } footer: {
                    Text("While you appear offline, friends can't invite you, and you can still see your list.")
                }
                Section {
                    ForEach(state.devices) { device in
                        Menu {
                            Button("Rename…") { newName = device.name; renaming = device }
                            Button(device.thisDevice == true ? "Unlink This Device…" : "Unlink…", role: .destructive) { asking = .remove(device) }
                        } label: {
                            HStack {
                                Image(systemName: device.platform == "ios" ? "iphone" : "smartphone")
                                Text(device.name).foregroundStyle(Color.primary)
                                Spacer()
                                if device.thisDevice == true { Text("This device").font(.caption).foregroundStyle(.secondary) }
                            }
                        }
                    }
                    if state.devices.count < 5 { NavigationLink("Link Another Device") { FriendsPairView() } }
                } header: {
                    Text("Linked devices")
                } footer: {
                    Text("Up to 5 devices share this profile. This is separate from Sync.")
                }
                Section {
                    NavigationLink("Community Rules") { List { CommunityRules() }.navigationTitle("Community Rules") }
                    NavigationLink("Recovery Code") { FriendsRecoveryView() }
                } footer: {
                    Text("If you ever lose this device, it brings back your profile and your friends.")
                }
                Section {
                    Button("Turn Off Friends…") { asking = .off }
                    DeleteFriendsProfileButton()
                }
            }
        }
        .navigationTitle("My Profile")
        .navigationBarTitleDisplayMode(.inline)
        .modifier(RequestBanner())
        .confirmationDialog(title(asking), isPresented: Binding(get: { asking != nil }, set: { if !$0 { asking = nil } }),
                            titleVisibility: .visible, presenting: asking) { question in
            switch question {
            case .number: Button("Get a New Number") { Task { try? await friends.newNumber() } }
            case .off: Button("Turn Off Friends") { Task { try? await friends.turn("disabled", true) } }
            case .remove(let device): Button("Unlink", role: .destructive) { Task { try? await friends.remove(device) } }
            }
            Button("Cancel", role: .cancel) {}
        } message: { question in
            switch question {
            case .number: Text("Your friends stay. The old number, link and QR code stop working.")
            case .off: Text("On all your linked devices, until you turn it on again. Nobody can see you or invite you.")
            case .remove(let device) where device.thisDevice == true:
                Text("Your profile stays on your other devices. If this is the only one, save your recovery code first: it's the only way back.")
            case .remove: Text("That device can no longer use this profile.")
            }
        }
        .alert("Rename Device", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } }), presenting: renaming) { device in
            TextField("Name", text: $newName)
            Button("Cancel", role: .cancel) {}
            Button("Save") { Task { try? await friends.rename(device, to: newName) } }
        }
    }

    private func title(_ question: Question?) -> LocalizedStringKey {
        switch question {
        case .number: "Get a new friend number?"
        case .off: "Turn off Friends?"
        case .remove(let device): "Unlink \(device.name)?"
        case nil: ""
        }
    }
}

struct EditFriendsProfileView: View {
    @State var nickname: String
    @State var avatar: FriendAvatar
    @State private var friends = FriendsManager.shared
    @State private var saving = false
    @State private var problem: String?
    @Environment(\.dismiss) private var dismiss

    private var changed: Bool { nickname != friends.state?.me.nickname || avatar != friends.state?.me.avatar }

    var body: some View {
        List {
            Section { AvatarEditor(avatar: $avatar) }
            Section { NicknameField(nickname: $nickname) }
        }
        .navigationTitle("Edit Profile")
        .navigationBarTitleDisplayMode(.inline)
        // Discard and save, as in the system's screenshot editor: at the top,
        // or down the side on an iPhone Duo, where only icons go.
        .navigationBarBackButtonHidden()
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button { dismiss() } label: { Image(systemName: "xmark") }
                    .accessibilityLabel("Cancel")
            }
            ToolbarItem(placement: .confirmationAction) {
                Button(action: save) { Image(systemName: "checkmark") }
                    .accessibilityLabel("Save")
                    .disabled(saving || !NicknameField.isFine(nickname))
            }
        }
        // Not lost to a stray swipe down.
        .interactiveDismissDisabled(changed)
        .alert(problem ?? "", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button("OK") {}
        }
    }

    private func save() {
        guard changed else { return dismiss() }
        saving = true
        Task {
            do {
                try await friends.change(nickname: nickname == friends.state?.me.nickname ? nil : nickname, avatar: avatar)
                dismiss()
            } catch { problem = (error as? FriendsError)?.text }
            saving = false
        }
    }
}

struct FriendsPairView: View {
    @State private var friends = FriendsManager.shared
    @State private var code: String?
    @State private var problem: String?
    @State private var devices = 0

    var body: some View {
        List {
            Section {
                VStack(spacing: 10) {
                    if (friends.state?.devices.count ?? 0) > devices {
                        Label("Linked", systemImage: "checkmark.circle.fill").font(.title2.bold()).foregroundStyle(.green)
                    } else if let code {
                        Text(code).font(.system(size: 40, weight: .bold, design: .monospaced)).tracking(6).textSelection(.enabled)
                        Text("Works once, for 10 minutes.").font(.caption).foregroundStyle(.secondary)
                    } else if let problem {
                        Text(problem)
                    } else {
                        ProgressView()
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    Text("On your other device, open Friends, choose Link an Existing Device and type this code.")
                    Label("Only enter this code on your own device. Never share it with a friend.", systemImage: "exclamationmark.triangle")
                        .foregroundStyle(.orange)
                }
            }
        }
        .navigationTitle("Link Another Device")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            devices = friends.state?.devices.count ?? 0
            do { code = try await friends.pairCode().code } catch { problem = (error as? FriendsError)?.text; return }
            // Until the other device is in.
            while !Task.isCancelled, (friends.state?.devices.count ?? 0) <= devices {
                try? await Task.sleep(for: .seconds(5))
                await friends.refresh()
            }
        }
        .onDisappear { Task { await friends.cancelPairCode() } }
    }
}

struct FriendsRecoveryView: View {
    @State private var friends = FriendsManager.shared
    @State private var code: String?
    @State private var asking = false
    @State private var copied = false

    /// In fours, easier to write down.
    private var shown: String {
        guard let code else { return "" }
        return stride(from: 0, to: code.count, by: 4).map { String(code.dropFirst($0).prefix(4)) }.joined(separator: "-")
    }

    var body: some View {
        List {
            Section {
                if code == nil {
                    FriendsButton("Show Recovery Code") {
                        code = try await friends.recoveryCode()
                    }
                } else {
                    Text(shown).font(.title3.monospaced()).textSelection(.enabled).privacySensitive()
                    Button {
                        UIPasteboard.general.string = shown
                        copied = true
                    } label: {
                        Label(copied ? "Copied" : "Copy Code", systemImage: copied ? "checkmark" : "doc.on.doc")
                    }
                    Button("Make a New Code…") { asking = true }
                }
            } footer: {
                Text("Save it somewhere safe. If you lose all your devices, it brings back your profile and your friends. Anyone who has it can use your profile, so never share it.")
            }
        }
        .navigationTitle("Recovery Code")
        .navigationBarTitleDisplayMode(.inline)
        .confirmationDialog("Make a new recovery code?", isPresented: $asking, titleVisibility: .visible) {
            Button("Make a New Code") {
                Task { if let new = try? await friends.recoveryCode(new: true) { code = new; copied = false } }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The old one stops working.")
        }
    }
}

struct BlockedPlayersView: View {
    @State private var friends = FriendsManager.shared
    @State private var blocked: [FriendPerson]?
    @State private var problem: String?

    var body: some View {
        List {
            if let blocked {
                if blocked.isEmpty { Text("You haven't blocked anyone.").foregroundStyle(.secondary) }
                ForEach(blocked) { person in
                    HStack(spacing: 12) {
                        FriendAvatarView(avatar: person.avatar, size: 40)
                        Text(person.name)
                        Spacer()
                        FriendsButton("Unblock") {
                            try await friends.unblock(person)
                            self.blocked?.removeAll { $0.id == person.id }
                        }
                        .buttonStyle(.bordered)
                    }
                }
            } else if let problem {
                Text(problem)
            } else {
                ProgressView().frame(maxWidth: .infinity)
            }
        }
        .navigationTitle("Blocked Players")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            do { blocked = try await friends.blocked() } catch { problem = (error as? FriendsError)?.text }
        }
    }
}
