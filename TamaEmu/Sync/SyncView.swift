import SwiftUI
import TamaCore

/// Settings > Sync: turn sync on, add a device, see where each pet is,
/// and leave or delete. Premium only (Settings opens the paywall first).
struct SyncView: View {
    @State private var sync = SyncManager.shared
    @State private var recoveryCode = ""
    @State private var showingAddDevice = false
    @State private var showingSetUp = false
    @State private var showingJoin = false
    @State private var showingRecovery = false
    @State private var showingLeaveConfirm = false
    @State private var showingDeleteConfirm = false
    @State private var lostDevice: SyncDeviceInfo?
    @State private var removingPet: SyncPetInfo?
    @State private var name = SyncManager.shared.deviceName

    var body: some View {
        List {
            if sync.secret == nil {
                offSections
            } else {
                onSections
            }
            if let error = sync.lastError {
                Section { Text(error).foregroundStyle(.red) }
            }
        }
        .navigationTitle("Sync (Beta)")
        .navigationBarTitleDisplayMode(.inline)
        .disabled(sync.isWorking)
        .overlay {
            if let progress = sync.leaveProgress {
                VStack(spacing: 12) {
                    Text("Saving your pets to Sync…")
                        .font(.headline)
                    ProgressView(value: Double(progress.done), total: Double(max(progress.total, 1)))
                        .frame(width: 200)
                }
                .padding(24)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
            } else if sync.isWorking && sync.setupStep == nil {
                ProgressView()
            }
        }
        .alert("Couldn't save your latest progress to Sync.", isPresented: Binding(get: { sync.leaveFailed }, set: { sync.leaveFailed = $0 })) {
            Button("Leave Anyway", role: .destructive) { Task { await sync.leave(anyway: true) } }
            Button("Try Again") { Task { await sync.leave() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your other devices will get an older copy.")
        }
        .task { await sync.refresh() }
        .refreshable { await sync.refresh() }
        .sheet(isPresented: $showingAddDevice) { SyncAddDeviceView() }
        .sheet(isPresented: $showingJoin) { SyncJoinView() }
        .sheet(isPresented: Binding(
            get: { sync.setupStep != nil && !showingJoin },
            set: { if !$0 { sync.closeSetupProgress() } }
        )) {
            SyncSetupProgressView { sync.closeSetupProgress() }
        }
        .confirmationDialog("Is Sync already on on another of your devices?", isPresented: $showingSetUp, titleVisibility: .visible) {
            Button("Yes, Join It") { showingJoin = true }
            Button("No, This Is My First") { Task { await sync.turnOn() } }
            Button("Cancel", role: .cancel) {}
        }
        .sheet(isPresented: $showingRecovery) { SyncRecoveryCodeView() }
        .confirmationDialog("Leave sync on this device?", isPresented: $showingLeaveConfirm, titleVisibility: .visible) {
            Button("Leave Sync", role: .destructive) { Task { await sync.leave() } }
        } message: {
            Text("Your pets stay on this device but stop syncing. Pets from this device stay in Sync for your other devices.")
        }
        .confirmationDialog(
            "Remove \(removingPet.map(petTitle) ?? "") from Sync?",
            isPresented: Binding(get: { removingPet != nil }, set: { if !$0 { removingPet = nil } }),
            titleVisibility: .visible,
            presenting: removingPet
        ) { pet in
            Button("Remove from Sync", role: .destructive) { Task { await sync.removeFromSync(pet.id) } }
        } message: { _ in
            Text("Its synced save is deleted from the Tomomix server. Devices that have it keep their own copy.")
        }
        .confirmationDialog("Delete your synced data?", isPresented: $showingDeleteConfirm, titleVisibility: .visible) {
            Button("Delete Synced Data", role: .destructive) { Task { await sync.deleteEverything() } }
        } message: {
            Text("Every synced save is deleted from the Tomomix server and sync turns off on all your devices. Your pets stay on each device as they are now.")
        }
        .confirmationDialog(lostDevice.map { String(localized: "Remove \($0.name)?") } ?? "", isPresented: Binding(
            get: { lostDevice != nil }, set: { if !$0 { lostDevice = nil } }
        ), titleVisibility: .visible) {
            Button("This Device Is Lost", role: .destructive) {
                if let lostDevice { Task { await sync.markLost(lostDevice) } }
            }
        } message: {
            Text("It's removed from sync, and its pets can be played here. If it turns up again, it can join with a new code.")
        }
    }

    // MARK: Off

    @ViewBuilder
    private var offSections: some View {
        Section {
            Button {
                showingSetUp = true
            } label: {
                Label("Set Up Sync", systemImage: "arrow.triangle.2.circlepath")
            }
        } footer: {
            Text("Keep your pets on all your devices. Each pet plays on one device at a time and moves to whichever one you open it on. Saves are encrypted on your device before they're uploaded; your firmware is never uploaded.")
        }
        Section {
            TextField("Recovery code", text: $recoveryCode)
                .textInputAutocapitalization(.characters)
                .autocorrectionDisabled()
                .font(.body.monospaced())
            Button("Restore") { Task { await sync.recover(code: recoveryCode) } }
                .disabled(recoveryCode.isEmpty)
        } header: {
            Text("Lost All Your Devices?")
        } footer: {
            Text("Type the recovery code you saved when you turned sync on.")
        }
    }

    // MARK: On

    @ViewBuilder
    private var onSections: some View {
        Section {
            TextField("Name", text: $name)
                .onSubmit { sync.deviceName = name; Task { await sync.refresh() } }
            Button {
                showingAddDevice = true
            } label: {
                Label("Add a Device…", systemImage: "plus")
            }
            if sync.isAlone {
                Button {
                    showingJoin = true
                } label: {
                    Label("Join Another Device…", systemImage: "arrow.triangle.merge")
                }
            }
        } header: {
            Text("This Device")
        }

        if let state = sync.state {
            Section {
                ForEach(state.devices) { device in
                    deviceRow(device, now: state.now)
                }
            } header: {
                Text("Devices")
            } footer: {
                Text("Lost a device? Swipe it to remove it, so its pets can be played here.")
            }

            Section {
                ForEach(state.pets) { pet in
                    petRow(pet, now: state.now)
                        .swipeActions {
                            Button("Remove", role: .destructive) { removingPet = pet }
                        }
                }
            } header: {
                Text("Pets")
            } footer: {
                if !sync.missingHere.isEmpty {
                    Text("To play a classic pet here, add the same device with its firmware on this phone. Firmware is never synced.")
                }
            }
        }

        Section {
            Button("Show Recovery Code…") { showingRecovery = true }
            Button("Leave Sync…") { showingLeaveConfirm = true }
            Button("Delete Synced Data…", role: .destructive) { showingDeleteConfirm = true }
        } footer: {
            Text("The recovery code brings your pets back on a new device if you lose all of them.")
        }
    }

    private func deviceRow(_ device: SyncDeviceInfo, now: Double) -> some View {
        let isThis = device.id == SyncManager.deviceID
        return HStack {
            Image(systemName: device.platform == "android" ? "candybarphone" : "iphone")
                .foregroundStyle(.secondary)
            VStack(alignment: .leading) {
                Text(isThis ? sync.deviceName : device.name)
                Text(isThis ? String(localized: "This device") : Self.ago(device.seen, now: now))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }
        .swipeActions {
            if !isThis {
                Button("Lost", role: .destructive) { lostDevice = device }
            }
        }
    }

    private func petTitle(_ pet: SyncPetInfo) -> String {
        sync.gallery?.device(withID: pet.id)?.title ?? sync.decodeMeta(pet.meta)?.title ?? pet.id
    }

    @ViewBuilder
    private func petRow(_ pet: SyncPetInfo, now: Double) -> some View {
        let local = sync.gallery?.device(withID: pet.id)
        let meta = sync.decodeMeta(pet.meta)
        let title = local?.title ?? meta?.title ?? pet.id
        VStack(alignment: .leading) {
            Text(title)
            Group {
                if local == nil {
                    if pet.id == DeviceCatalog.tomomix.id {
                        Button("Add It Here") { sync.addMissingTomomix() }
                    } else {
                        Text("Not on this device")
                    }
                } else if pet.holder == SyncManager.deviceID {
                    Text("On this device")
                } else if let holder = pet.holder {
                    Text(pet.playing ? String(localized: "Playing on \(sync.name(ofDevice: holder))")
                                     : String(localized: "On \(sync.name(ofDevice: holder))"))
                } else {
                    Text("Synced")
                }
            }
            .font(.footnote)
            .foregroundStyle(.secondary)
            if let savedAt = pet.savedAt {
                Text("Saved \(Self.ago(savedAt, now: now))")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }
    }

    static func ago(_ ms: Double, now: Double) -> String {
        let date = Date(timeIntervalSince1970: ms / 1000)
        let reference = Date(timeIntervalSince1970: now / 1000)
        if reference.timeIntervalSince(date) < 60 { return String(localized: "just now") }
        return RelativeDateTimeFormatter().localizedString(for: date, relativeTo: reference)
    }
}

/// Shows a code for the new device to type, and waits for it.
struct SyncAddDeviceView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var code: String?
    @State private var done = false
    @State private var error: String?
    @State private var closed = false

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                Spacer()
                if done {
                    Image(systemName: "checkmark.circle.fill")
                        .font(.system(size: 56))
                        .foregroundStyle(.green)
                    Text("Device added")
                        .font(.title2.bold())
                    Text("Your pets will show up on it. Open a pet there to bring it over.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                } else if let code {
                    Text("On your other device, open Tomomix > Settings > Sync, tap Set Up Sync or Join Another Device, and type:")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                    Text(code)
                        .font(.system(size: 44, weight: .bold, design: .monospaced))
                        .kerning(6)
                        .textSelection(.enabled)
                        .accessibilityLabel(code.map(String.init).joined(separator: " "))
                    ProgressView()
                    Text("Keep Tomomix open here until your other device joins.")
                        .multilineTextAlignment(.center)
                    Text("The code works once, for 10 minutes.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                } else if let error {
                    Text(error)
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.red)
                    Button("Try Again") { self.error = nil; Task { await start() } }
                } else {
                    ProgressView()
                }
                Spacer()
            }
            .padding()
            .navigationTitle("Add a Device")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(done ? "Done" : "Cancel") { dismiss() }
                }
            }
            .task { await start() }
            // The screen staying on keeps Tomomix in front, so it can hand
            // over the group the moment the other device joins.
            .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
            .onDisappear {
                closed = true
                UIApplication.shared.isIdleTimerDisabled = false
            }
        }
    }

    private func start() async {
        do {
            let code = try await SyncManager.shared.pairingCode()
            self.code = code
            try await SyncManager.shared.waitForPairing(code: code, shouldStop: { closed })
            done = true
        } catch is CancellationError {
        } catch {
            self.code = nil
            self.error = error.localizedDescription
        }
    }
}

/// Types the code another device shows, then waits for it to hand over the
/// group. Cancel leaves this device as it was.
struct SyncJoinView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var sync = SyncManager.shared
    @State private var code = ""

    var body: some View {
        NavigationStack {
            Form {
                if sync.setupStep != nil {
                    Section {
                        SyncSetupProgressContent {
                            sync.closeSetupProgress()
                            dismiss()
                        }
                    }
                } else if sync.isJoining {
                    Section {
                        VStack(spacing: 16) {
                            ProgressView()
                            Text("Waiting for your other device… Keep Tomomix open on it, on the Add a Device screen.")
                                .multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 8)
                        Button("Cancel", role: .cancel) { sync.cancelJoin() }
                            .frame(maxWidth: .infinity)
                    }
                } else {
                    Section {
                        TextField("6-letter code", text: $code)
                            .textInputAutocapitalization(.characters)
                            .autocorrectionDisabled()
                            .font(.body.monospaced())
                        Button("Join") {
                            Task { await sync.join(code: code) }
                        }
                        .disabled(code.filter(\.isLetter).count != 6)
                    } footer: {
                        Text("On a device that already syncs, open Settings > Sync > Add a Device to get a code. Your pets here join Sync too. If Sync already has the same one, the one here is kept as an extra copy.")
                    }
                    if let error = sync.lastError {
                        Section { Text(error).foregroundStyle(.red) }
                    }
                }
            }
            .navigationTitle("Join Your Other Device")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if sync.setupStep == nil {
                        Button("Cancel") {
                            sync.cancelJoin()
                            dismiss()
                        }
                    }
                }
            }
            .interactiveDismissDisabled(sync.isJoining || sync.isWorking)
            .onAppear { sync.lastError = nil }
        }
    }
}

/// Turning sync on, joining or restoring: the step it's on, a bar, then
/// "You're synced".
struct SyncSetupProgressContent: View {
    var onDone: () -> Void
    @State private var sync = SyncManager.shared

    var body: some View {
        VStack(spacing: 16) {
            switch sync.setupStep {
            case .done:
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 56))
                    .foregroundStyle(.green)
                Text("You're synced")
                    .font(.title2.bold())
                Text("Your pets are on all your synced devices now. Open one to play it here.")
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
                if sync.keptCopies {
                    Text("Pets you had on both devices are kept as extra copies. You can remove any you don't want.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                }
                if !sync.missingPets.isEmpty {
                    Text("Some need a ROM on this device. They show up faded among your pets until you add it.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                }
                Button("Done", action: onDone)
                    .buttonStyle(.borderedProminent)
            case .uploading(let done, let total):
                Text("Uploading your pets (\(min(done + 1, total)) of \(total))…")
                    .multilineTextAlignment(.center)
                ProgressView(value: Double(done), total: Double(max(total, 1)))
            case .connecting:
                Text("Connecting to your other device…")
                    .multilineTextAlignment(.center)
                ProgressView(value: 0.1)
            case .almostDone:
                Text("Almost done…")
                ProgressView(value: 0.95)
            case .settingUp, nil:
                Text("Setting up sync…")
                ProgressView(value: 0.1)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
        .animation(.default, value: sync.setupStep)
        // Both this device and Sync have a Tomomix: only one can stay.
        .alert("Which Tomomix do you want to keep?", isPresented: Binding(
            get: { sync.askingTomomix },
            set: { _ in }
        )) {
            Button("The Synced One") { sync.answerTomomix(keepThisDevices: false) }
            Button("This Device's") { sync.answerTomomix(keepThisDevices: true) }
        } message: {
            Text("The other one is kept in Backups.")
        }
    }
}

struct SyncSetupProgressView: View {
    var onDone: () -> Void

    var body: some View {
        VStack {
            Spacer()
            SyncSetupProgressContent(onDone: onDone)
                .padding(24)
            Spacer()
        }
        .presentationDetents([.medium])
        .interactiveDismissDisabled(SyncManager.shared.setupStep != .done)
    }
}

/// The recovery code, to write down or keep in a password manager.
struct SyncRecoveryCodeView: View {
    @Environment(\.dismiss) private var dismiss
    private let code = SyncManager.shared.secret?.recoveryCode ?? ""

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                Text("If you lose every device, this code brings your synced pets back on a new one. Keep it somewhere safe, like your password manager. Anyone with it can get your synced pets.")
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
                Text(code)
                    .font(.system(.title3, design: .monospaced).bold())
                    .multilineTextAlignment(.center)
                    .textSelection(.enabled)
                Button {
                    UIPasteboard.general.string = code
                } label: {
                    Label("Copy", systemImage: "doc.on.doc")
                }
                .buttonStyle(.bordered)
                ShareLink(item: code) {
                    Label("Save or Share…", systemImage: "square.and.arrow.up")
                }
                Spacer()
            }
            .padding()
            .navigationTitle("Recovery Code")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
        }
    }
}

/// A synced pet whose ROM isn't on this device: a faded screen with its
/// name, a "Needs ROM" badge and a way to add the ROM. ROMs are never synced.
struct SyncMissingPetPage: View {
    let missing: SyncManager.MissingPet
    var onAddROM: () -> Void
    /// This device has a ROM of the same model: add it without a file.
    var onAddHere: () -> Void = {}
    @State private var confirmingRemove = false

    var body: some View {
        let romHere = missing.hasROMHere
        VStack(spacing: 18) {
            Spacer()
            ZStack(alignment: .topTrailing) {
                RoundedRectangle(cornerRadius: 28)
                    .strokeBorder(style: StrokeStyle(lineWidth: 2, dash: [8, 6]))
                    .foregroundStyle(.secondary)
                    .background(RoundedRectangle(cornerRadius: 28).fill(.secondary.opacity(0.08)))
                    .overlay {
                        VStack(spacing: 8) {
                            Image(systemName: romHere ? "plus.circle" : "externaldrive.badge.questionmark")
                                .font(.system(size: 44))
                            Text(missing.title)
                                .font(.title3.bold())
                            Text(missing.device.modelTitle)
                                .font(.subheadline)
                        }
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                        .padding()
                    }
                if !romHere {
                    Text("Needs ROM")
                        .font(.caption.bold())
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(.orange.opacity(0.9), in: Capsule())
                        .foregroundStyle(.white)
                        .padding(12)
                }
            }
            .frame(width: 260, height: 260)
            .opacity(0.85)
            Group {
                if romHere {
                    Text("\(missing.title) is in Sync but not on this device yet. Add it here to play it on this device too.")
                } else {
                    Text("\(missing.title) is synced, but this device doesn't have the \(missing.device.modelTitle) ROM yet. Add it to play here. ROMs stay on each device.")
                }
            }
            .multilineTextAlignment(.center)
            .foregroundStyle(.secondary)
            .frame(maxWidth: 340)
            if romHere {
                Button(action: onAddHere) {
                    Label("Add Here", systemImage: "plus")
                }
                .buttonStyle(.borderedProminent)
            } else {
                Button(action: onAddROM) {
                    Label("Add ROM…", systemImage: "plus")
                }
                .buttonStyle(.borderedProminent)
            }
            Button("Remove from Sync…", role: .destructive) { confirmingRemove = true }
            Spacer()
            Spacer()
        }
        .padding()
        .accessibilityElement(children: .contain)
        .confirmationDialog("Remove \(missing.title) from Sync?", isPresented: $confirmingRemove, titleVisibility: .visible) {
            Button("Remove from Sync", role: .destructive) {
                Task { await SyncManager.shared.removeFromSync(missing.device.id) }
            }
        } message: {
            Text("Its synced save is deleted from the Tomomix server. Devices that have it keep their own copy.")
        }
    }
}

/// Covers a pet's page while the pet is on another device or on its way.
struct SyncPageOverlay: View {
    let device: TamaDevice
    @State private var sync = SyncManager.shared

    var body: some View {
        if sync.pageStatus[device.id] == .confirming {
            // A quick look at sync before playing: small, not a cover.
            HStack(spacing: 8) {
                ProgressView()
                Text("Checking Sync…")
                    .font(.footnote)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(.regularMaterial, in: Capsule())
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
            .padding(.bottom, 60)
        } else if case .elsewhere(let other)? = sync.pageStatus[device.id] {
            // Not a question any more: a calm page saying where the pet is (no second popup).
            VStack(spacing: 14) {
                Image(systemName: "iphone.and.arrow.forward")
                    .font(.system(size: 44))
                    .foregroundStyle(.secondary)
                Text("\(device.title) is on \(other) now.")
                    .font(.headline)
                Button("Bring It Here") { Task { await sync.bringHere(device, mode: .ask) } }
                    .buttonStyle(.bordered)
            }
            .multilineTextAlignment(.center)
            .padding(32)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            // Covers the stopped game, so it never looks frozen.
            .background(.ultraThickMaterial)
        } else if let status = sync.pageStatus[device.id] {
            VStack(spacing: 14) {
                content(status)
            }
            .multilineTextAlignment(.center)
            .padding(24)
            .frame(maxWidth: 340)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 22))
            .padding()
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            // Covers the stopped game, so it never looks frozen.
            .background(.ultraThinMaterial)
            .background(Color.black.opacity(0.35))
        }
    }

    @ViewBuilder
    private func content(_ status: SyncManager.PageStatus) -> some View {
        let title = device.title
        switch status {
        case .confirming:
            ProgressView()
        case .checking:
            // The real step, with numbers: downloading (so much of so much), then putting it in place.
            let bringing = sync.bringing[device.id]
            if let fraction = bringing?.fraction, bringing?.placing != true {
                ProgressView(value: fraction)
                    .frame(maxWidth: 220)
            } else {
                ProgressView()
            }
            if let from = bringing?.from {
                Text("Bringing \(title) over from \(from)…")
            } else {
                Text("Bringing \(title) here…")
            }
            if bringing?.placing == true {
                Text("Putting \(title) in place…")
                    .font(.footnote).foregroundStyle(.secondary)
            } else if let done = bringing?.done, let total = bringing?.total {
                Text("\(Int64(done).formatted(.byteCount(style: .file))) of \(Int64(total).formatted(.byteCount(style: .file)))")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        case .busy(let other):
            Image(systemName: "iphone.and.arrow.forward")
                .font(.largeTitle)
            Text("\(title) is open on \(other).")
                .font(.headline)
            Button("Bring It Here") { Task { await sync.bringHere(device, mode: .ask) } }
                .buttonStyle(.borderedProminent)
            Button("Leave It There") { sync.leaveThere(device) }
        case .asking(let other):
            ProgressView()
            Text("Asking \(other) to hand \(title) over…")
            // How long it can still take: the other device answers at its next beat, and one that
            // isn't using it any more lets it go within this time.
            if let until = sync.bringing[device.id]?.askUntil {
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    Text("Up to \(max(0, Int(until.timeIntervalSince(context.date)))) s")
                        .font(.footnote).foregroundStyle(.secondary)
                        .monospacedDigit()
                }
            }
        case .noAnswer(let other, let savedAt):
            Text("\(other) didn't answer.")
                .font(.headline)
            if let savedAt {
                Text("The last synced copy is from \(savedAt.formatted(.relative(presentation: .named))). Anything done on \(other) after that stays there.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            Button("Play It Here Anyway") { Task { await sync.bringHere(device, mode: .force) } }
                .buttonStyle(.borderedProminent)
            Button("Try Again") { Task { await sync.bringHere(device, mode: .ask) } }
        case .elsewhere(let other):
            Image(systemName: "iphone.and.arrow.forward")
                .font(.largeTitle)
            Text("\(title) is on \(other) now.")
                .font(.headline)
            Button("Bring It Here") { Task { await sync.bringHere(device, mode: .ask) } }
                .buttonStyle(.borderedProminent)
        case .offline:
            Image(systemName: "wifi.slash")
                .font(.largeTitle)
            Text("Can't reach Sync. \(title) may have newer progress on another device.")
                .font(.headline)
            Button("Play This Copy") { sync.playAnyway(device) }
                .buttonStyle(.borderedProminent)
            Button("Try Again") { sync.retry(device) }
        case .failed(let message):
            Text(message)
            Button("Try Again") { sync.retry(device) }
                .buttonStyle(.borderedProminent)
        }
    }
}
