import CoreHaptics
import SwiftUI
import TamaCore
import UserNotifications

/// Which kind of Tama the Settings screen is for. Every model gets the
/// same screen; each part shows only when that model supports it.
enum SettingsTarget {
    case color(PlayViewModel)
    case firstGen(V1PlayViewModel)
    case t7(T7PlayViewModel)
    case t18(T18PlayViewModel)
    case v3(V3PlayViewModel)
    case mix(MixPlayViewModel)
    case smart(SmartPlayViewModel)
    case pix(PixPlayViewModel)
    case j2me(J2MEPlayViewModel)
    case tomomix(TomomixViewModel)

    var backupHost: SaveBackupHost {
        switch self {
        case .color(let vm): vm
        case .firstGen(let vm): vm
        case .t7(let vm): vm
        case .t18(let vm): vm
        case .v3(let vm): vm
        case .mix(let vm): vm
        case .smart(let vm): vm
        case .pix(let vm): vm
        case .j2me(let vm): vm
        case .tomomix(let model): model
        }
    }

    var isColor: Bool { if case .color = self { true } else { false } }
    /// First-gen (and Digimon), Tama-Go/Friends, V3 and Monster: Speed
    /// runs the whole device faster, up to 60× (AppSettings.wholeDeviceSpeedLadder).
    var hasWholeDeviceSpeed: Bool {
        switch self {
        case .firstGen, .t7, .v3, .j2me: true
        default: false
        }
    }
    var isTomomix: Bool { if case .tomomix = self { true } else { false } }
    /// Screens drawn by LCDView (the color devices and Meets/On): Sharp
    /// pixels and LCD Screen Effect apply to them.
    var usesLCDView: Bool {
        switch self {
        case .t18, .mix, .smart, .pix: true
        default: isColor
        }
    }

    /// Export/Import Save. Every model has it.
    var supportsSaveTransfer: Bool { true }

    /// Restart (soft reset). Every model has one (a baseline feature).
    var supportsRestart: Bool { !isTomomix }

    @MainActor func prepareExportURL() -> URL? {
        switch self {
        case .color(let vm): vm.prepareExportURL()
        case .t7(let vm): vm.prepareExportURL()
        case .t18(let vm): vm.prepareExportURL()
        case .v3(let vm): vm.prepareExportURL()
        case .mix(let vm): vm.prepareExportURL()
        case .smart(let vm): vm.prepareExportURL()
        case .pix(let vm): vm.prepareExportURL()
        case .j2me(let vm): vm.prepareExportURL()
        case .tomomix(let model): model.prepareExportURL()
        case .firstGen(let vm): vm.prepareExportURL()
        }
    }

    @MainActor func importSave(from url: URL) throws {
        switch self {
        case .color(let vm): try vm.importSave(from: url)
        case .t7(let vm): try vm.importSave(from: url)
        case .t18(let vm): try vm.importSave(from: url)
        case .v3(let vm): try vm.importSave(from: url)
        case .mix(let vm): try vm.importSave(from: url)
        case .smart(let vm): try vm.importSave(from: url)
        case .pix(let vm): try vm.importSave(from: url)
        case .j2me(let vm): try vm.importSave(from: url)
        case .tomomix(let model): try model.importSave(from: url)
        case .firstGen(let vm): try vm.importSave(from: url)
        }
    }

    @MainActor func restart() {
        switch self {
        case .color(let vm): vm.restartTama()
        case .firstGen(let vm): vm.restartTama()
        case .t7(let vm): vm.restartTama()
        case .t18(let vm): vm.restartTama()
        case .v3(let vm): vm.restartTama()
        case .mix(let vm): vm.restartTama()
        case .smart(let vm): vm.restartTama()
        case .pix(let vm): vm.restartTama()
        case .j2me(let vm): vm.restartTama()
        case .tomomix: break // its restart is "Send a New Shooting Star" in ⋯
        }
    }

    /// What Restart does to the game, in the confirmation.
    var restartMessage: String {
        switch self {
        case .color, .tomomix:
            String(localized: "Same save data, but the CPU and clock reset — like taking the battery out and back in.")
        case .firstGen:
            String(localized: "Like taking the battery out and back in: this model keeps everything in memory, so the game starts over from the beginning. What's there now is kept in Backups, so you can undo this.")
        case .t7:
            String(localized: "Like pressing the toy's reset button. What's there now is kept in Backups, so you can undo this.")
        case .j2me:
            String(localized: "Closes the game and opens it again, like restarting it on the phone. Its own save is kept.")
        case .v3, .mix, .smart, .pix:
            String(localized: "Like taking the battery out and back in: the game's own save is kept, and it starts again from it. What's there now is kept in Backups, so you can undo this.")
        case .t18:
            String(localized: "Like taking the battery out and back in: the game's own save is kept, and it starts at CONTINUE / RESET ALL. What's there now is kept in Backups, so you can undo this.")
        }
    }
}

/// The gear button's screen, for whichever Tama is on screen. The rule
/// (see the ⋯ menus in TamaGalleryView): ⋯ holds what you reach for while
/// playing; Settings holds this Tama's own settings and save, then the
/// app-wide ones, so things like Appearance are reachable from every page.
struct SettingsView: View {
    let device: TamaDevice
    let target: SettingsTarget
    var onDelete: () -> Void
    /// The player changed this Tama's own name (nil: back to its default).
    var onRename: (String?) -> Void = { _ in }
    @Environment(\.dismiss) private var dismiss
    @Environment(PurchaseManager.self) private var purchases

    @AppStorage(AppSettings.Keys.volume) private var volume = AppSettings.defaultVolume
    @AppStorage(AppSettings.Keys.hapticsEnabled) private var hapticsEnabled = true
    @AppStorage(AppSettings.Keys.ignoreSilentSwitch) private var ignoreSilentSwitch = false
    @AppStorage(AppSettings.Keys.pauseOtherAudio) private var pauseOtherAudio = false
    @AppStorage private var speedMultiplier: Int
    @AppStorage private var stayAwake: Bool
    /// This Tama's theme, so the Theme row can show it.
    @AppStorage private var themeRaw: String?
    /// The App Icon row's current icon; read again each time Settings shows.
    @State private var appIconLabel = ""
    @AppStorage(AppSettings.Keys.appearanceMode) private var appearanceModeRaw = AppSettings.AppearanceMode.system.rawValue
    @AppStorage(CaptureStyle.key) private var captureStyleRaw = CaptureStyle.default.rawValue
    @AppStorage(LogoStyle.key) private var logoStyleRaw = LogoStyle.default.rawValue
    @AppStorage(AppSettings.Keys.sharpPixels) private var sharpPixels = true
    @AppStorage(AppSettings.Keys.smartSkipFades) private var smartSkipFades = false
    @AppStorage(AppSettings.Keys.showCaptureButtons) private var showCaptureButtons = true
    @AppStorage(AppSettings.Keys.showFriendsAvatar) private var showFriendsAvatar = true
    @AppStorage(AppSettings.Keys.showPetStats) private var showPetStats = false
    @AppStorage(AppSettings.Keys.showTranslateButton) private var showTranslateButton = true
    @AppStorage(AppSettings.Keys.copyPicturesToClipboard) private var copyPicturesToClipboard = true
    @AppStorage(AppSettings.Keys.copyWithFrame) private var copyWithFrame = false
    /// This device's Button Colors, for the row's summary.
    @AppStorage private var buttonColorA: String
    @AppStorage private var buttonColorB: String
    @AppStorage private var buttonColorC: String
    @AppStorage(WidgetSharedState.lcdEffectEnabledKey, store: WidgetSharedState.sharedDefaultsOrStandard)
    private var lcdEffectEnabled = true
    @AppStorage(WidgetSharedState.screenGlareEnabledKey, store: WidgetSharedState.sharedDefaultsOrStandard)
    private var screenGlareEnabled = true
    @AppStorage(AppSettings.Keys.reminderNotificationsEnabled) private var reminderNotificationsEnabled = false
    @AppStorage(AppSettings.Keys.reminderIntervalHours) private var reminderIntervalHours = 8.0
    @AppStorage(AppSettings.Keys.liveTranslationUsesCloud) private var liveTranslationUsesCloud = false
    @AppStorage(GlobalClock.Keys.shifted) private var clockShifted = false
    @AppStorage(GlobalClock.Keys.offsetHours) private var clockOffsetHours = 0
    @AppStorage private var ownClockOffset: Bool
    @AppStorage private var ownClockOffsetHours: Int
    /// Global Clock changed while Settings is open: offer to set every
    /// device's clock to the new time.
    @State private var clockChanged = false
    @State private var showingSetClocksConfirm = false
    // Tomomix only.
    @AppStorage(TomoRetroScreen.settingKey) private var tomoRetro = false
    @AppStorage(TomoPaperCut.settingKey) private var tomoPaper = true
    @AppStorage(TomoCareSettings.notificationsKey) private var tomoNotifications = true
    @AppStorage(TomoCareSettings.noDeathsKey) private var tomoNoDeaths = false
    @AppStorage(TomoCareSettings.hintsKey) private var tomoHints = true
    @AppStorage(TomoCareSettings.difficultyKey) private var tomoDifficulty = TomoCareSettings.Difficulty.classic.rawValue
    @State private var petName = ""
    /// iOS is blocking this app's notifications (checked on open and each
    /// time the app comes back): Reminders/Notifications then say so.
    @State private var notificationsDenied = false
    @Environment(\.scenePhase) private var scenePhase
    /// iPads (and some iPods) have no vibration motor.
    private let canVibrate = CHHapticEngine.capabilitiesForHardware().supportsHaptics
    /// This Tama's own name, as typed; blank means its model's name.
    @State private var tamaName = ""
    /// This device's latest screen, for the card at the top.
    @State private var deviceFrame: UIImage?

    @State private var showingSaveImporter = false
    @State private var showingSaveExporter = false
    @State private var exportURL: URL?
    @State private var showingRemoveConfirm = false
    @State private var showingRestartConfirm = false
    @State private var showingScreenStyle = false
    @State private var toast: String?
    @State private var showingAPIKeyPrompt = false
    @State private var apiKeyDraft = ""
    @State private var showingPaywall = false
    @State private var showingOwnerNamePrompt = false
    @State private var ownerNameDraft = ""
    @State private var showingPetNamePrompt = false
    @State private var petNameDraft = ""
    /// Prefills "Your Name" on every Tama with the last name set.
    @AppStorage("ownerName.last") private var lastOwnerName = ""

    init(
        device: TamaDevice,
        target: SettingsTarget,
        onDelete: @escaping () -> Void,
        onRename: @escaping (String?) -> Void = { _ in }
    ) {
        self.device = device
        self.target = target
        self.onDelete = onDelete
        self.onRename = onRename
        // Speed and stay-awake are per-device — the key itself depends on
        // `device`, so the usual static-key @AppStorage shorthand can't
        // express it; this underscore-prefixed form is the standard way to
        // give @AppStorage a key known only at instance-init time.
        _speedMultiplier = AppStorage(wrappedValue: 1, AppSettings.Keys.speedMultiplier(for: device))
        _stayAwake = AppStorage(wrappedValue: true, AppSettings.Keys.stayAwake(for: device))
        _themeRaw = AppStorage(AppSettings.Keys.theme(for: device))
        _buttonColorA = AppStorage(wrappedValue: ButtonColor.glass.rawValue, ButtonColor.key(for: .a, deviceID: device.id))
        _buttonColorB = AppStorage(wrappedValue: ButtonColor.glass.rawValue, ButtonColor.key(for: .b, deviceID: device.id))
        _buttonColorC = AppStorage(wrappedValue: ButtonColor.glass.rawValue, ButtonColor.key(for: .c, deviceID: device.id))
        _ownClockOffset = AppStorage(wrappedValue: false, GlobalClock.Keys.ownOffset(for: device))
        _ownClockOffsetHours = AppStorage(wrappedValue: 0, GlobalClock.Keys.ownOffsetHours(for: device))
    }

    private var colorViewModel: PlayViewModel? {
        if case .color(let vm) = target { vm } else { nil }
    }

    private var tomomix: TomomixViewModel? {
        if case .tomomix(let model) = target { model } else { nil }
    }

    /// "your tomomix" reads better than the device title in sentences.
    private var deviceName: String { target.isTomomix ? DeviceCatalog.tomomix.title : device.title }

    @ObservedObject private var controllerMapping = ControllerMapping.shared

    var body: some View {
        NavigationStack {
            Form {
                // Part 1, this device only: a card naming it, then only
                // settings stored for this one device (plain headers, the
                // card already says which device they're for).
                deviceHeaderSection
                deviceSection
                if let tomomix { tomomixCareSection(tomomix) }
                if let colorViewModel, !device.isStation { gameplaySection(colorViewModel) }
                if case .t18 = target { t18GameplaySection }
                if target.hasWholeDeviceSpeed { wholeDeviceSpeedSection }
                if case .mix = target { clockSpeedSection(AppSettings.wholeDeviceSpeedLadder) }
                if case .pix = target { clockSpeedSection(AppSettings.speedLadder) }
                if case .smart = target { smartSpeedSection }
                if supportsGlobalClock { deviceClockSection }
                saveSection
                // Part 2, "All Devices & App": settings stored once for
                // the whole app (Premium carries the part's title).
                premiumSection
                syncSection
                soundSection
                displaySection
                clockSection
                if !controllerMapping.controllers.isEmpty { controllerSection }
                remindersSection
                if #available(iOS 27.0, *), RomLanguage.shared.mayBeJapanese(device) {
                    liveTranslationSection
                }
                aboutSection
            }
            .navigationTitle("Settings")
            .task { await refreshNotificationStatus() }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { Task { await refreshNotificationStatus() } }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .fileImporter(isPresented: $showingSaveImporter, allowedContentTypes: [.data]) { result in
                switch result {
                case .success(let url):
                    do {
                        try target.importSave(from: url)
                        toast = String(localized: "Save imported. The save it replaced is in Backups.")
                    } catch {
                        toast = error.localizedDescription
                    }
                case .failure(let error):
                    toast = error.localizedDescription
                }
            }
            .background(
                // Its own view: two file dialogs on one view can stop
                // either from presenting.
                Color.clear.fileMover(isPresented: $showingSaveExporter, file: exportURL) { result in
                    if case .failure(let error) = result {
                        toast = error.localizedDescription
                    }
                }
            )
            .confirmationDialog(
                target.isTomomix ? String(localized: "Delete your tomomix?") : String(localized: "Delete \(device.title)?"),
                isPresented: $showingRemoveConfirm,
                titleVisibility: .visible
            ) {
                Button("Delete", role: .destructive) {
                    showingRemoveConfirm = false
                    dismiss()
                    onDelete()
                }
                Button("Cancel", role: .cancel) { showingRemoveConfirm = false }
            } message: {
                if target.isTomomix {
                    Text("Your tomomix and its progress will be gone. You can add a new one later from the ⋯ menu.")
                } else {
                    Text("This deletes its firmware and save data from this device. It can be re-imported later, but progress will be lost.")
                }
            }
            .confirmationDialog(
                "Restart \(device.title)?",
                isPresented: $showingRestartConfirm,
                titleVisibility: .visible
            ) {
                Button("Restart", role: .destructive) {
                    dismiss()
                    target.restart()
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(target.restartMessage)
            }
            .confirmationDialog(
                "Set every device's clock to the new time?",
                isPresented: $showingSetClocksConfirm,
                titleVisibility: .visible
            ) {
                Button("Set Clocks") { setAllDeviceClocks() }
                Button("Not Now", role: .cancel) {}
            } message: {
                Text("Each clock jumps straight to the new time, as when you set the time on the real toy. The device on screen changes now, the others the next time you open them. Devices with their own offset keep it.")
            }
            .alert("Your Name", isPresented: $showingOwnerNamePrompt) {
                TextField("Name", text: $ownerNameDraft)
                    .autocorrectionDisabled()
                Button("Set") { setOwnerName() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(OwnerName.hint(for: RomLayout.nameID(for: device)))
            }
            .alert("Pet's Name", isPresented: $showingPetNamePrompt) {
                TextField("Name", text: $petNameDraft)
                    .autocorrectionDisabled()
                Button("Set") { setPetName() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(OwnerName.petNameHint(for: RomLayout.nameID(for: device)))
            }
            .alert(toast ?? "", isPresented: Binding(get: { toast != nil }, set: { if !$0 { toast = nil } })) {
                Button("OK") { toast = nil }
            }
            .sheet(isPresented: $showingPaywall) {
                PaywallView()
            }
            .sheet(isPresented: $showingScreenStyle) {
                // Has its own navigation bar and Done button.
                P1ScreenStyleView(deviceID: device.modelID)
            }
            .alert("Gemini API Key", isPresented: $showingAPIKeyPrompt) {
                TextField("Paste your Gemini API key", text: $apiKeyDraft)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                Button("Save") { saveAPIKey() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Get a free key at aistudio.google.com — no credit card needed.")
            }
            .onAppear {
                if let tomomix {
                    petName = tomomix.petName ?? ""
                } else {
                    tamaName = TamaNames.name(for: device.id) ?? ""
                }
            }
            .onDisappear {
                if let tomomix {
                    if tomomix.brain.phase == .alive, petName != (tomomix.petName ?? "") { tomomix.rename(pet: petName) }
                } else {
                    let trimmed = tamaName.trimmingCharacters(in: .whitespacesAndNewlines)
                    if trimmed != (TamaNames.name(for: device.id) ?? "") { onRename(trimmed.isEmpty ? nil : TamaNames.capitalized(trimmed)) }
                }
            }
        }
    }

    // MARK: - This Tama

    /// How this Tama looks, and (Tomomix) the names.
    @ViewBuilder
    private var deviceSection: some View {
        Section {
            if let tomomix {
                if tomomix.brain.phase == .alive {
                    nameField(String(localized: "Your tomomix"), text: $petName)
                }
                Toggle("Sound", isOn: Binding(get: { !tomomix.muted }, set: { tomomix.setMuted(!$0) }))
                Toggle("Retro Screen", isOn: $tomoRetro)
                Toggle("Paper Cut", isOn: $tomoPaper)
                NavigationLink("Growth Chart") { TomoGrowthChartView() }
                Link("How to Play", destination: URL(string: "https://salvichito.github.io/tomomix/how-to-play/")!)
            } else {
                // Its own name, so two of the same model are easy to tell
                // apart. Blank goes back to the model's name.
                LabeledContent("Name") {
                    TextField(device.defaultTitle, text: $tamaName)
                        .multilineTextAlignment(.trailing)
                        .textInputAutocapitalization(.words)
                        .autocorrectionDisabled()
                        .onChange(of: tamaName) { _, new in
                            if new.count > Self.maxTamaNameLength {
                                tamaName = String(new.prefix(Self.maxTamaNameLength))
                            }
                        }
                }
                NavigationLink {
                    ThemePickerView(device: device)
                } label: {
                    LabeledContent("Theme", value: AppTheme.stored(themeRaw, for: device)
                        .effective(isPremium: purchases.isPremium, device: device).label)
                }
            }
            // Each device's own A/B/C colors, like its theme (Tomomix too).
            NavigationLink {
                ButtonColorPickerView(theme: AppTheme.stored(themeRaw, for: device)
                    .effective(isPremium: purchases.isPremium, device: device), deviceID: device.id)
            } label: {
                LabeledContent("Button Colors", value: buttonColorsSummary)
            }
            if supportsOwnerName {
                Button("Your Name…") {
                    ownerNameDraft = lastOwnerName
                    showingOwnerNamePrompt = true
                }
            }
            if case .v3 = target {
                Button("Pet's Name…") {
                    petNameDraft = ""
                    showingPetNamePrompt = true
                }
            }
            if case .v3(let vm) = target, supportsOwnerName { // not the Uratama: it has no Password menu
                NavigationLink("Passwords") {
                    PasswordsView(device: device, viewModel: vm) { dismiss() }
                }
            }
            if case .firstGen = target {
                Button("Screen Style…") { showingScreenStyle = true }
            }
            if case .t7(let vm) = target, vm.supportsFigures {
                NavigationLink {
                    FigureListView(viewModel: vm)
                } label: {
                    LabeledContent("Figures", value: vm.pluggedFigure?.name ?? "")
                }
            }
            if let colorViewModel, colorViewModel.supportsDownloads {
                NavigationLink("Downloads") {
                    DownloadsView(device: device, viewModel: colorViewModel)
                }
            }
            if case .t18(let vm) = target {
                NavigationLink("Downloads") {
                    DownloadsView(device: device, viewModel: vm)
                }
            }
            // Only the Smart's game fades, so it lives with the device.
            if case .smart = target {
                Toggle("Skip fades", isOn: $smartSkipFades)
            }
        } header: {
            // Tomomix's look switches get their explanation behind ⓘ; a
            // Tama's Theme needs none (the card says it's this device's).
            if target.isTomomix {
                InfoHeader(Text(verbatim: "")) {
                    Text("Tomomix's sky always fills your whole screen, free. Retro Screen adds big pixels and scan lines, like an old screen. Paper Cut makes the characters look cut out of paper, with soft shadows.")
                }
            }
        }
    }

    /// Settings → Your Name: replaces the owner name the toy asked for at
    /// setup (see OwnerName for which models and how).
    private var supportsOwnerName: Bool {
        switch target {
        case .color, .t7, .t18, .v3, .mix, .smart, .pix: OwnerName.supports(RomLayout.layoutID(for: device))
        case .firstGen, .tomomix, .j2me: false
        }
    }

    private func setOwnerName() {
        switch OwnerName.encode(ownerNameDraft, deviceID: RomLayout.nameID(for: device)) {
        case .failure(let error):
            showToastAfterPrompt(error.message)
        case .success(let bytes):
            lastOwnerName = ownerNameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
            switch target {
            case .color(let vm): vm.applyToEngine { _ = $0.setOwnerName(bytes) }
            case .t7(let vm): vm.setOwnerName(bytes)
            case .t18(let vm): vm.setOwnerName(bytes)
            case .v3(let vm): vm.setOwnerName(bytes)
            case .mix(let vm): vm.setOwnerName(bytes)
            case .smart(let vm): vm.setOwnerName(bytes)
            case .pix(let vm): vm.setOwnerName(bytes)
            case .firstGen, .tomomix, .j2me: break
            }
            showToastAfterPrompt(String(localized: "Name set. \(device.title) will use it from now on."))
        }
    }

    /// Settings → Pet's Name (Connection V3 and Uratama): the name on the
    /// Status pages. On the V3, friends also see it when you connect.
    private func setPetName() {
        guard case .v3(let vm) = target else { return }
        switch OwnerName.encodePetName(petNameDraft, deviceID: RomLayout.nameID(for: device)) {
        case .failure(let error):
            showToastAfterPrompt(error.message)
        case .success(let codes):
            vm.setPetName(codes)
            showToastAfterPrompt(device.modelID == "uratama"
                ? String(localized: "Name set. \(device.title) will use it from now on.")
                : String(localized: "Pet's name set. Friends will see it when you connect."))
        }
    }

    /// A second alert right as the name prompt closes can be dropped, so
    /// give the first one a moment to go away.
    private func showToastAfterPrompt(_ message: String) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { toast = message }
    }

    private func tomomixCareSection(_ model: TomomixViewModel) -> some View {
        Section {
            Toggle("Notifications", isOn: Binding(
                get: { tomoNotifications },
                set: { tomoNotifications = $0; model.refreshNotifications() }
            ))
            // On, but blocked by iOS: nothing would ever arrive.
            if tomoNotifications && notificationsDenied {
                allowNotificationsButton(String(localized: "Notifications are off for Tomomix in iOS Settings, so your tomomix can't call you."))
            }
            segmentedRow(String(localized: "Difficulty"), selection: $tomoDifficulty) {
                ForEach(TomoCareSettings.Difficulty.allCases) { d in
                    Text(d.label).tag(d.rawValue)
                }
            }
            Toggle("No Deaths", isOn: $tomoNoDeaths)
            Toggle("Hints", isOn: $tomoHints)
        } header: {
            InfoHeader("Care") {
                Text("Hints show short words on screen: what your tomomix needs, and why it says no. Turn them off for the classic, wordless care. Notifications let your tomomix call you when it needs something. Easy makes it get hungry, unhappy and sick about 1.5 times slower, with more time to answer a call; Hard about 1.3 times faster. With No Deaths, its life never ends: an old tomomix stays old, and leaving it hungry or unhappy too long makes it sick instead.")
            }
        }
    }

    /// Long enough for "Tamagotchi Meets (Magical v61) 2", short enough
    /// for a page-dot label.
    static let maxTamaNameLength = 32

    private func nameField(_ label: String, text: Binding<String>) -> some View {
        LabeledContent(label) {
            TextField("Name", text: text)
                .multilineTextAlignment(.trailing)
                .textInputAutocapitalization(.words)
                .autocorrectionDisabled()
                .onChange(of: text.wrappedValue) { _, new in
                    if new.count > TomomixViewModel.maxNameLength {
                        text.wrappedValue = String(new.prefix(TomomixViewModel.maxNameLength))
                    }
                }
        }
    }

    // MARK: - Save

    @ViewBuilder
    private var saveSection: some View {
        Section {
            if target.supportsSaveTransfer {
                Button("Export Save…") {
                    exportURL = target.prepareExportURL()
                    if exportURL != nil {
                        showingSaveExporter = true
                    } else {
                        toast = String(localized: "There's no save to export yet.")
                    }
                }
                Button("Import Save…") { showingSaveImporter = true }
            }
            NavigationLink("Backups") {
                BackupListView(device: device, host: target.backupHost) { dismiss() }
            }
            if target.supportsRestart {
                Button("Restart (soft reset)…") { showingRestartConfirm = true }
            }
            Button(target.isTomomix ? String(localized: "Delete Tomomix…") : String(localized: "Delete \(device.title)…"), role: .destructive) {
                showingRemoveConfirm = true
            }
        } header: {
            Text("Save")
        } footer: {
            Text("A backup is kept automatically, about once an hour while you play.")
        }
    }

    // MARK: - Premium

    @ViewBuilder
    private var premiumSection: some View {
        Section {
            if purchases.isPremium {
                Label("Premium unlocked", systemImage: "star.fill")
                    .foregroundStyle(.secondary)
            } else {
                Button {
                    showingPaywall = true
                } label: {
                    Label("Unlock Premium…", systemImage: "star.fill")
                }
                Button("Restore Purchase") {
                    Task { await purchases.restore() }
                }
            }
        } header: {
            allDevicesHeader
        } footer: {
            if !purchases.isPremium {
                Text("Unlocks more than one device, archiving, Sync, Ambient Background and color themes, extra app icons, hiding the logo, Live Translation, Fast-Forward, photo/video capture, the points hacks and widgets. Premium helps cover the costs of running and maintaining this app, while supporting its continued development. It's completely optional, but every bit of support helps. Thank you!")
            }
        }
    }

    // MARK: - Sync

    /// Premium: the row opens Sync; without Premium it opens the paywall.
    @ViewBuilder
    private var syncSection: some View {
        Section {
            if purchases.isPremium {
                NavigationLink {
                    SyncView()
                } label: {
                    LabeledContent {
                        Text(SyncManager.shared.secret == nil ? String(localized: "Off") : String(localized: "On"))
                    } label: {
                        Label("Sync (Beta)", systemImage: "arrow.triangle.2.circlepath")
                    }
                }
            } else {
                Button {
                    showingPaywall = true
                } label: {
                    LabeledContent {
                        Text("Premium")
                    } label: {
                        Label("Sync (Beta)", systemImage: "arrow.triangle.2.circlepath")
                    }
                }
            }
        } footer: {
            Text("Keep your pets on all your devices.")
        }
    }

    // MARK: - Sound & Gameplay

    private var soundSection: some View {
        Section {
            HStack {
                Image(systemName: "speaker.fill")
                    .accessibilityHidden(true)
                Slider(value: $volume, in: 0...1)
                    .accessibilityLabel("Volume")
                Image(systemName: "speaker.wave.3.fill")
                    .accessibilityHidden(true)
            }
            // No vibration motor: say so rather than offer a switch that does nothing.
            Toggle(isOn: Binding(get: { hapticsEnabled && canVibrate }, set: { hapticsEnabled = $0 })) {
                Text("Haptics")
                if !canVibrate { Text("This device can't vibrate.") }
            }
            .disabled(!canVibrate)
            Toggle("Respect Silent Mode", isOn: Binding(
                get: { !ignoreSilentSwitch },
                set: { ignoreSilentSwitch = !$0; AudioOutput.applySessionCategory() }
            ))
            segmentedRow(String(localized: "Other Audio"), selection: Binding(
                get: { pauseOtherAudio },
                set: { pauseOtherAudio = $0; AudioOutput.applySessionCategory() }
            )) {
                Text("Mix").tag(false)
                Text("Pause").tag(true)
            }
        } header: {
            InfoHeader("Sound & Haptics") {
                Text("The slider sets the emulated devices' volume, from silent up to about the level of your device's other sounds; your device's volume buttons go from there. Respect Silent Mode mutes them when your device is silenced. Other Audio chooses whether music and podcasts keep playing alongside or pause while the app is open. These apply to every device.")
            }
        }
    }

    /// Speed, stay-awake and catch-up: only the color Tamas' engine has
    /// these knobs.
    private func gameplaySection(_ viewModel: PlayViewModel) -> some View {
        Section {
            speedPicker(AppSettings.speedLadder)
            Toggle("Stay awake", isOn: Binding(
                get: { stayAwake },
                set: { stayAwake = $0; viewModel.refreshSettings() }
            ))
        } header: {
            Text("Gameplay")
        }
    }

    // MARK: - Part headers

    /// The top card: this device's picture and name, so every section
    /// under it, down to Save, reads as this device's own.
    private var deviceHeaderSection: some View {
        Section {
            HStack(spacing: 14) {
                ZStack {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(Color(uiColor: .tertiarySystemFill))
                    if let deviceFrame {
                        Image(uiImage: deviceFrame)
                            .resizable()
                            .interpolation(device.family.hasDotGrid ? .high : .none)
                            .scaledToFit()
                            .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                            .padding(5)
                    } else {
                        Image(systemName: target.isTomomix ? "sparkles" : "gamecontroller")
                            .font(.title3)
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(width: 56, height: 56)
                .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(headerName)
                        .font(.headline)
                        .lineLimit(2)
                    Text("These settings are for this device only.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.vertical, 4)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
        }
        .task {
            let d = device
            deviceFrame = await Task.detached(priority: .userInitiated) {
                WidgetSharedState.latestFramePath(for: d).flatMap { UIImage(contentsOfFile: $0.path) }
            }.value
        }
    }

    /// The name as it's being typed, so the card follows the Name field.
    private var headerName: String {
        if target.isTomomix { return DeviceCatalog.tomomix.title }
        let typed = tamaName.trimmingCharacters(in: .whitespacesAndNewlines)
        return typed.isEmpty ? device.defaultTitle : typed
    }

    /// Opens part 2, over the Premium section.
    private var allDevicesHeader: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text("All Devices & App")
                .font(.title3.weight(.bold))
                .foregroundStyle(.primary)
                .accessibilityAddTraits(.isHeader)
            Text("These apply to every device and to the app itself.")
                .font(.footnote)
                .foregroundStyle(.secondary)
        }
        .textCase(nil)
        .padding(.top, 24)
        .padding(.bottom, 4)
    }

    /// Meets/On: the same Speed as the color devices (the game clock
    /// only). They always stay awake and have no catch-up cap, so it's
    /// the only Gameplay setting here.
    private var t18GameplaySection: some View {
        Section {
            speedPicker(AppSettings.speedLadder)
        } header: {
            Text("Gameplay")
        }
    }

    /// The devices without a separate clock chip: Speed makes the whole
    /// toy run faster (animations and buttons too), so it's an option for
    /// getting through a phase quickly, then back to 1× to play.
    private var wholeDeviceSpeedSection: some View {
        Section {
            speedPicker(AppSettings.wholeDeviceSpeedLadder)
        } header: {
            InfoHeader("Gameplay") {
                Text("For getting through a phase quickly, like the baby stage. On \(deviceName) the whole device speeds up, animations and buttons too, so set it back to 1× to play. Its clock runs ahead too. Sound is off above 2×. Speed applies to \(deviceName) only.")
            }
        }
    }

    /// Pix and m!x: only the toy's clock runs faster. The m!x stops at 60×:
    /// its game can't take in its clock's seconds faster than that.
    private func clockSpeedSection(_ ladder: [Int]) -> some View {
        Section {
            speedPicker(ladder)
        } header: {
            InfoHeader("Gameplay") {
                Text("For getting through a phase quickly, like the baby stage. Time passes faster for \(deviceName), while its animations, buttons and sound stay normal. Its clock runs ahead too. Speed applies to \(deviceName) only.")
            }
        }
    }

    /// Smart: only its clock up to 10×, the whole toy at 30× and 60×.
    private var smartSpeedSection: some View {
        Section {
            speedPicker(AppSettings.wholeDeviceSpeedLadder)
        } header: {
            InfoHeader("Gameplay") {
                Text("For getting through a phase quickly, like the baby stage. Up to 10×, time just passes faster for \(deviceName). At 30× and 60× the whole device speeds up, animations included, and sound is off, so set it back to 1× to play. Its clock runs ahead too. Speed applies to \(deviceName) only.")
            }
        }
    }

    /// Speed as one menu of the steps (1× is always one tap away),
    /// like Apple's own menu pickers for a list of values.
    private func speedPicker(_ ladder: [Int]) -> some View {
        Picker("Speed", selection: Binding(
            get: { ladder.contains(speedMultiplier) ? speedMultiplier : 1 },
            set: { setSpeed($0) }
        )) {
            ForEach(ladder, id: \.self) { Text("\($0)×").tag($0) }
        }
    }

    /// A choice from 2–3 short options: the title, then a segmented
    /// control under it (Apple's pattern for a few short, exclusive
    /// choices; Android shows the same row with its segmented buttons).
    private func segmentedRow<V: Hashable, Content: View>(
        _ title: String, selection: Binding<V>, @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title)
            Picker(title, selection: selection, content: content)
                .pickerStyle(.segmented)
                .labelsHidden()
        }
        .padding(.vertical, 4)
    }

    private func setSpeed(_ value: Int) {
        speedMultiplier = value
        colorViewModel?.refreshSettings()
        switch target {
        case .t18(let vm): vm.applySpeed()
        case .firstGen(let vm): vm.applySpeed()
        case .t7(let vm): vm.applySpeed()
        case .v3(let vm): vm.applySpeed()
        case .j2me(let vm): vm.applySpeed()
        case .mix(let vm): vm.applySpeed()
        case .smart(let vm): vm.applySpeed()
        case .pix(let vm): vm.applySpeed()
        default: break
        }
    }

    // MARK: - Clock

    /// A whole number of hours ahead of (+) or behind (−) the phone, with
    /// the time it gives, kept moving each minute.
    private func offsetStepper(_ title: LocalizedStringKey, hours: Binding<Int>) -> some View {
        Stepper(value: hours, in: GlobalClock.hourRange) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                TimelineView(.everyMinute) { context in
                    Text("\(GlobalClock.describe(hours: hours.wrappedValue)) · \(GlobalClock.preview(hours: hours.wrappedValue, at: context.date))")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }
            }
        }
    }

    /// This device: Same as All Devices (the app-wide Clock below) or its
    /// Own Offset (0 = the phone's real time).
    private var deviceClockSection: some View {
        Section {
            segmentedRow(String(localized: "Time"), selection: Binding(
                get: { ownClockOffset },
                set: { ownClockOffset = $0; deviceClockChanged() }
            )) {
                Text("Same as All Devices").tag(false)
                Text("Own Offset").tag(true)
            }
            if ownClockOffset {
                offsetStepper("Offset", hours: Binding(
                    get: { GlobalClock.clampedHours(ownClockOffsetHours) },
                    set: { ownClockOffsetHours = $0; deviceClockChanged() }
                ))
            }
        } header: {
            InfoHeader("Clock") {
                Text(ownClockOffset
                     ? String(localized: "\(deviceName) keeps its own time, ahead of or behind your phone. 0 h is your phone's real time.")
                     : String(localized: "\(deviceName) follows the Clock setting for all devices, further down."))
            }
        }
    }

    /// Every device: Real Time (the phone's) or Shifted, a number of hours
    /// ahead of or behind it. See GlobalClock.
    private var clockSection: some View {
        Section {
            segmentedRow(String(localized: "Time"), selection: Binding(
                get: { clockShifted },
                set: { clockShifted = $0; clockChanged = true }
            )) {
                Text("Real Time").tag(false)
                Text("Shifted").tag(true)
            }
            if clockShifted {
                offsetStepper("Offset", hours: Binding(
                    get: { GlobalClock.clampedHours(clockOffsetHours) },
                    set: { clockOffsetHours = $0; clockChanged = true }
                ))
            }
            ForEach(devicesWithOwnOffset, id: \.id) { other in
                LabeledContent(other.id == DeviceCatalog.tomomix.id ? DeviceCatalog.tomomix.title : (TamaNames.name(for: other.id) ?? other.defaultTitle),
                               value: String(localized: "Own offset: \(GlobalClock.describe(hours: GlobalClock.ownOffsetHours(other)))"))
            }
            // Also any time Shifted is on: devices added since, or a
            // shift set in an earlier visit, can take it from here.
            if clockChanged || clockShifted {
                Button("Set All Device Clocks Now…") { showingSetClocksConfirm = true }
            }
        } header: {
            InfoHeader("Clock") {
                Text("Real Time follows your phone. Shifted moves every device the same number of hours ahead or behind, so their days line up with yours. A device can keep its own offset in its Clock setting above. Like the real toys, each device keeps its own clock, so a new time reaches it when its clock is set: with Set All Device Clocks, Sync Clock to Now, or when a new device starts. Your tomomix follows straight away.")
            }
        }
    }

    /// Owned devices that keep their own offset, listed under the
    /// app-wide setting so none is hidden. Re-read when the section draws.
    private var devicesWithOwnOffset: [TamaDevice] {
        _ = ownClockOffset; _ = ownClockOffsetHours
        return ActiveDeviceLookup.allImported().filter(GlobalClock.hasOwnOffset)
    }

    /// Every model whose clock the app can set, and Tomomix. Not the
    /// phone games (they read the phone's time all along).
    private var supportsGlobalClock: Bool {
        switch target {
        case .j2me: false
        case .color where !device.keepsClock: false
        case .color, .firstGen, .t7, .t18, .v3, .mix, .smart, .pix, .tomomix: true
        }
    }

    /// This device's own offset changed: its clock takes it now.
    private func deviceClockChanged() {
        GlobalClock.requestSync(for: device)
        syncThisDeviceClock()
    }

    private func setAllDeviceClocks() {
        GlobalClock.requestSyncForAll()
        syncThisDeviceClock()
        clockChanged = false
    }

    /// The device on screen takes its new time now (a paused one when it
    /// next starts; Tomomix needs nothing).
    private func syncThisDeviceClock() {
        switch target {
        case .color(let vm): vm.syncClockToNow()
        case .firstGen(let vm): vm.syncClockToNow()
        case .t7(let vm): vm.syncClockToNow()
        case .t18(let vm): vm.syncClockToNow()
        case .v3(let vm): vm.syncClockToNow()
        case .mix(let vm): vm.syncClockToNow()
        case .smart(let vm): vm.syncClockToNow()
        case .pix(let vm): vm.syncClockToNow()
        case .j2me, .tomomix: break
        }
    }

    // MARK: - Reminders

    /// Opens this app's page in iOS Settings → Notifications.
    private func allowNotificationsButton(_ reason: String) -> some View {
        Button {
            if let url = URL(string: UIApplication.openNotificationSettingsURLString) {
                UIApplication.shared.open(url)
            }
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text("Allow Notifications…")
                Text(reason).font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private func refreshNotificationStatus() async {
        let settings = await UNUserNotificationCenter.current().notificationSettings()
        notificationsDenied = settings.authorizationStatus == .denied
    }

    /// Settings → About: the version as App Store Connect shows it,
    /// e.g. "1.5 (19)". Android shows the same line in its own About.
    private var aboutSection: some View {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        return Section {
            Link(destination: URL(string: "https://salvichito.github.io/tomomix/privacy/")!) {
                HStack {
                    Text("Privacy Policy")
                    Spacer()
                    Image(systemName: "arrow.up.right.square")
                        .foregroundStyle(.secondary)
                        .accessibilityHidden(true)
                }
            }
            LabeledContent("Version", value: "\(version) (\(build))")
        } header: {
            Text("About")
        } footer: {
            Text("Free software under the GNU GPL v3. Emulator cores: tamaemu, TamaLib, T7Emu, T18Emu, V3Emu, Tamacube (Pix · maragotchi) and tamagotchi-libretro (Tamagotchi m!x / Smart, by TryTheSauceBoss) by their authors; Nunito font under the SIL Open Font License.")
        }
    }

    private var remindersSection: some View {
        Section {
            Toggle("Reminder Notifications", isOn: Binding(
                get: { reminderNotificationsEnabled },
                set: { newValue in
                    reminderNotificationsEnabled = newValue
                    if newValue {
                        NotificationScheduler.requestAuthorizationIfNeeded()
                    } else {
                        ReminderNotificationScheduler.cancel()
                    }
                }
            ))
            if reminderNotificationsEnabled && notificationsDenied {
                allowNotificationsButton(String(localized: "Notifications are off for Tomomix in iOS Settings, so reminders can't reach you."))
            }
            if reminderNotificationsEnabled {
                Picker("Remind me after", selection: $reminderIntervalHours) {
                    Text("4 hours").tag(4.0)
                    Text("8 hours").tag(8.0)
                    Text("12 hours").tag(12.0)
                    Text("24 hours").tag(24.0)
                }
            }
        } header: {
            InfoHeader("Reminders") {
                Text("A plain nudge to open the app if you haven't in a while — it has no idea whether your devices actually need anything, just that time has passed. Applies app-wide, not just to \(deviceName).")
            }
        }
    }

    // MARK: - Display

    /// Only while a controller is connected (Android shows it the same way).
    private var controllerSection: some View {
        Section {
            NavigationLink {
                ControllerSettingsView()
            } label: {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(controllerMapping.controllers.count > 1
                             ? String(localized: "\(controllerMapping.controllers.count) controllers")
                             : controllerMapping.name(controllerMapping.controllers[0]))
                        Text("Buttons and remapping").font(.caption).foregroundStyle(.secondary)
                    }
                } icon: {
                    Image(systemName: "gamecontroller.fill")
                }
            }
        } header: {
            Text("Controller")
        }
    }

    /// Every device's screen has a glare; Tomomix's only in Retro Screen.
    private var showsGlareSwitch: Bool { !target.isTomomix || tomoRetro }

    private var displaySection: some View {
        Section {
            segmentedRow(String(localized: "Appearance"), selection: $appearanceModeRaw) {
                ForEach(AppSettings.AppearanceMode.allCases) { mode in
                    Text(mode.label).tag(mode.rawValue)
                }
            }
            NavigationLink {
                LogoStylePickerView(theme: AppTheme.stored(themeRaw, for: device)
                    .effective(isPremium: purchases.isPremium, device: device), deviceID: device.id)
            } label: {
                LabeledContent("Logo", value: LogoStyle.effective(logoStyleRaw, isPremium: purchases.isPremium).label)
            }
            Toggle("Camera & Video Buttons", isOn: $showCaptureButtons)
            if #available(iOS 27.0, *), RomLanguage.shared.mayBeJapanese(device) {
                Toggle("Translate Button", isOn: $showTranslateButton)
            }
            Toggle("Pet Stats", isOn: $showPetStats)
            if FriendsManager.shared.isSetUp {
                Toggle("Show Friends Avatar", isOn: $showFriendsAvatar)
            }
            Picker("Photos & Videos", selection: $captureStyleRaw) {
                ForEach(CaptureStyle.allCases) { style in
                    Text(style.label).tag(style.rawValue)
                }
            }
            // The copy's own Clean / With Tomomix Frame choice sits inside
            // its switch's row, looking like the Photos & Videos menu above.
            VStack(alignment: .leading, spacing: 8) {
                Toggle("Copy Pictures to Clipboard", isOn: $copyPicturesToClipboard)
                if copyPicturesToClipboard {
                    Picker("Copy Pictures to Clipboard", selection: $copyWithFrame) {
                        ForEach(CaptureStyle.allCases) { style in
                            Text(style.label).tag(style == .framed)
                        }
                    }
                    .pickerStyle(.menu)
                    .labelsHidden()
                    .tint(.secondary)
                }
            }
            // Only the color screens (LCDView) read these two; the B&W
            // screens and Tomomix draw their own look and ignore them.
            if target.usesLCDView {
                Toggle("Sharp pixels", isOn: $sharpPixels)
                Toggle("LCD Screen Effect", isOn: Binding(
                    get: { lcdEffectEnabled },
                    set: { lcdEffectEnabled = $0; WidgetSharedState.requestWidgetRefresh() }
                ))
            }
            if showsGlareSwitch {
                Toggle("Screen Glare", isOn: Binding(
                    get: { screenGlareEnabled },
                    set: { screenGlareEnabled = $0; WidgetSharedState.requestWidgetRefresh() }
                ))
            }
            if AppIconChoice.isSupported {
                NavigationLink {
                    AppIconPickerView()
                } label: {
                    LabeledContent("App Icon", value: appIconLabel)
                }
                .onAppear {
                    let name = UIApplication.shared.alternateIconName
                    appIconLabel = AppIconChoice.all.first { $0.alternateName == name }?.label ?? ""
                }
            }
        } header: {
            InfoHeader("Display") {
                Text("Photos & Videos: Clean saves just the screen. With Tomomix Frame adds the logo, the name and the buttons, ready to share.")
                Text("Copy Pictures to Clipboard has its own choice, just for the copied picture.")
                Text("Turn off Camera & Video Buttons or Translate Button to hide them from the play screen.")
                Text("Pet Stats shows hunger, happiness and care mistakes under the device's name. Care mistakes only show on devices where Tomomix can read them.")
                if target.usesLCDView {
                    Text("Sharp pixels keeps the LCD crisp when scaled up; turning it off smooths the pixel art instead. LCD Screen Effect adds scanlines to match a real device's screen, on the play screen and the widget alike. These apply to every color device.")
                }
                if showsGlareSwitch {
                    Text("Screen Glare adds a light reflection over the screen, like glass.")
                }
            }
        }
    }

    /// The shared color's name, or "Custom" when the buttons differ.
    private var buttonColorsSummary: String {
        // What's showing: a free user's (Premium) picks show as glass.
        guard purchases.isPremium else { return ButtonColor.glass.label }
        let picks = Set([buttonColorA, buttonColorB, buttonColorC].map { ButtonColor.label(raw: $0) })
        return picks.count == 1 ? picks.first! : String(localized: "Custom")
    }

    // MARK: - Live Translation

    /// A techy-user feature, deliberately minimal: one choice (on-device
    /// vs. cloud) and one key field, not a provider picker or an
    /// onboarding wizard. The speech-bubble button in the gallery toolbar
    /// is what actually fires a one-shot translation of the current
    /// screen; this just decides which model it uses when it does.
    ///
    /// Two Sections, not one flat list — the mode picker is the one real
    /// top-level choice; the key rows only exist to configure the "Cloud
    /// AI" branch of it, so they read as that choice's own sub-section
    /// (the standard Settings.app pattern for "a choice with its own
    /// follow-up configuration") rather than three more options sitting
    /// as peers of "on-device" and "Cloud AI" themselves.
    @available(iOS 27.0, *)
    @ViewBuilder
    private var liveTranslationSection: some View {
        Section {
            // Empty label on purpose — with .inline style, a non-empty
            // label renders as its own row above the two options, reading
            // like a third, unselectable choice. The footer below already
            // explains what this picker is.
            Picker("", selection: $liveTranslationUsesCloud) {
                Text("On-device (offline)").tag(false)
                Text("Gemini").tag(true)
            }
            .pickerStyle(.inline)
            .labelsHidden()
        } header: {
            // "(beta)" — this is genuinely rough right now (small on-device
            // model, tiny LCD font); players should go in expecting that.
            InfoHeader("Live Translation (beta)") {
                if liveTranslationUsesCloud {
                    Text("On-device translation is free, fully offline, and private, but the tiny LCD font pushes its accuracy. Gemini reads the screen instead, for much better results, using the free API key you provide below.")
                } else {
                    Text("Reads the screen with Apple's on-device model — free, fully offline, and private, but the tiny LCD font pushes its accuracy. Switch to Gemini for much better results, using a free API key from Google.")
                }
            }
        }

        if liveTranslationUsesCloud {
            Section {
                if hasStoredKey {
                    LabeledContent("API Key") {
                        Text("Key set")
                            .foregroundStyle(.secondary)
                    }
                    Button("Change Gemini API Key…") { presentAPIKeyPrompt() }
                    Button("Remove key", role: .destructive) { KeychainStore.delete() }
                } else {
                    Button("Add Gemini API Key…") { presentAPIKeyPrompt() }
                }
            } footer: {
                Text("Get a free key at aistudio.google.com — no credit card needed. It only ever leaves this device to reach Google's own API.")
            }
        }
    }

    /// Recomputed from Keychain each time rather than cached in @State —
    /// this is the one place that can go stale (add/change/remove all
    /// happen right here), and a Keychain read is cheap enough that there's
    /// no real cost to just always reflecting the truth.
    private var hasStoredKey: Bool {
        !(KeychainStore.read()?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
    }

    private func presentAPIKeyPrompt() {
        apiKeyDraft = ""
        showingAPIKeyPrompt = true
    }

    private func saveAPIKey() {
        // No format validation here on purpose: Google's key format has
        // changed before, and an earlier check rejected a real, working
        // key. Gemini itself says if a key is bad.
        let trimmed = apiKeyDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        KeychainStore.write(trimmed)
    }
}

// MARK: - Backups

/// The automatic (and by-hand) backups of one Tama, newest first, with a
/// way to go back to any of them. Family-agnostic -- pushed from Settings
/// for a color Tama, shown in its own sheet from the gallery menu for the
/// families that have no Settings screen.
struct BackupListView: View {
    let device: TamaDevice
    let host: SaveBackupHost
    /// Called after a successful restore, to get out of the way and back
    /// to the Tama.
    var onRestored: () -> Void

    @State private var backups: [SaveBackup] = []
    @State private var pendingRestore: SaveBackup?
    @State private var errorMessage: String?

    var body: some View {
        List {
            Section {
                Button("Back Up Now") {
                    host.backupNow()
                    reload()
                }
            } footer: {
                Text("Tomomix keeps a backup of \(device.family == .tomomix ? String(localized: "your tomomix") : device.title) automatically, about once an hour while you play, and before anything that replaces its save. The 3 most recent are kept, plus one per day for the last week.")
            }

            Section {
                if backups.isEmpty {
                    Text("No backups yet")
                        .foregroundStyle(.secondary)
                }
                ForEach(backups) { backup in
                    Button {
                        pendingRestore = backup
                    } label: {
                        BackupRow(backup: backup)
                    }
                    .tint(.primary)
                }
            } header: {
                if !backups.isEmpty { Text("Restore") }
            }
        }
        .navigationTitle("Backups")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear(perform: reload)
        .confirmationDialog(
            "Restore this backup?",
            isPresented: Binding(get: { pendingRestore != nil }, set: { if !$0 { pendingRestore = nil } }),
            titleVisibility: .visible,
            presenting: pendingRestore
        ) { backup in
            Button("Restore") { restore(backup) }
            Button("Cancel", role: .cancel) {}
        } message: { backup in
            Text("\(device.title) goes back to exactly how it was \(backup.createdAt.formatted(.relative(presentation: .named))), including its clock. How it is right now is backed up first, so you can undo this.")
        }
        .alert(errorMessage ?? "", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
            Button("OK") { errorMessage = nil }
        }
    }

    private func reload() {
        backups = SavePaths(device: device).backups()
    }

    private func restore(_ backup: SaveBackup) {
        do {
            try host.restoreBackup(backup)
            onRestored()
        } catch {
            errorMessage = String(localized: "Couldn't restore this backup. \(error.localizedDescription)")
            reload()
        }
    }
}

private struct BackupRow: View {
    let backup: SaveBackup

    var body: some View {
        HStack(spacing: 12) {
            if let url = backup.frameURL, let image = UIImage(contentsOfFile: url.path) {
                Image(uiImage: image)
                    .interpolation(.none)
                    .resizable()
                    .frame(width: 44, height: 44)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(backup.createdAt.formatted(date: .abbreviated, time: .shortened))
                Text("\(backup.reason.label) · \(backup.createdAt.formatted(.relative(presentation: .named)))")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }
    }
}

/// Settings → Tama-Go → Figures: the user's own figure dumps. Tap one to
/// plug it in (tap again to unplug); the ⋯ menu does the same mid-play.
struct FigureListView: View {
    let viewModel: T7PlayViewModel
    @State private var showingImporter = false
    @State private var toast: String?

    var body: some View {
        List {
            Section {
                ForEach(viewModel.figures) { figure in
                    Button {
                        viewModel.plugIn(viewModel.pluggedFigureID == figure.id ? nil : figure)
                    } label: {
                        HStack {
                            Text(figure.name).foregroundStyle(.primary)
                            Spacer()
                            if viewModel.pluggedFigureID == figure.id {
                                Image(systemName: "checkmark").foregroundStyle(.tint)
                            }
                        }
                    }
                }
                .onDelete { offsets in
                    for i in offsets { viewModel.deleteFigure(viewModel.figures[i]) }
                }
                Button {
                    showingImporter = true
                } label: {
                    Label("Import a Figure…", systemImage: "plus")
                }
            } footer: {
                Text("Import your own dumps of Gotchi Figures (.bin files). Tap one to plug it into your Tama-Go, and tap it again to take it out. You can also do this from ⋯ while playing.")
            }
        }
        .navigationTitle("Figures")
        .fileImporter(isPresented: $showingImporter, allowedContentTypes: [.data], allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls):
                var failed: [String] = []
                for url in urls {
                    do { try viewModel.importFigure(from: url) } catch { failed.append(url.lastPathComponent) }
                }
                if !failed.isEmpty {
                    toast = String(localized: "These aren't Tama-Go figure dumps: \(failed.joined(separator: ", "))")
                }
            case .failure(let error):
                toast = error.localizedDescription
            }
        }
        .alert(toast ?? "", isPresented: Binding(get: { toast != nil }, set: { if !$0 { toast = nil } })) {
            Button("OK") { toast = nil }
        }
    }
}

/// A section title with an ⓘ that shows the section's longer explanation
/// in a small popover (Apple's own pattern in Settings-style lists), so
/// the list itself stays short. Android: the same ⓘ opens a dialog.
struct InfoHeader<Info: View>: View {
    private let title: Text
    private let info: () -> Info
    @State private var showing = false

    init(_ title: LocalizedStringKey, @ViewBuilder info: @escaping () -> Info) {
        self.title = Text(title)
        self.info = info
    }

    init(_ title: Text, @ViewBuilder info: @escaping () -> Info) {
        self.title = title
        self.info = info
    }

    var body: some View {
        HStack(alignment: .center) {
            title
            Spacer(minLength: 8)
            Button {
                showing = true
            } label: {
                Image(systemName: "info.circle")
                    .imageScale(.large)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("More Info")
            .popover(isPresented: $showing) {
                VStack(alignment: .leading, spacing: 8) {
                    info()
                }
                .font(.subheadline)
                .textCase(nil)
                .fixedSize(horizontal: false, vertical: true)
                .frame(width: 300, alignment: .leading)
                .padding()
                .presentationCompactAdaptation(.popover)
            }
        }
    }
}
