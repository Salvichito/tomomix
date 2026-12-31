import Photos
import SwiftUI
import TamaCore
import UIKit

struct TamaGalleryView: View {
    @State private var gallery = GalleryViewModel.shared
    @Environment(\.scenePhase) private var scenePhase
    @Environment(PurchaseManager.self) private var purchases

    @AppStorage(AppSettings.Keys.appearanceMode) private var appearanceModeRaw = AppSettings.AppearanceMode.system.rawValue
    /// Settings > Display: users can hide the bottom bar's buttons.
    @AppStorage(AppSettings.Keys.showCaptureButtons) private var showCaptureButtons = true
    @AppStorage(AppSettings.Keys.showTranslateButton) private var showTranslateButton = true
    @AppStorage(AppSettings.Keys.showFriendsAvatar) private var showFriendsAvatar = true
    @AppStorage(AppSettings.Keys.copyPicturesToClipboard) private var copyPicturesToClipboard = true
    @AppStorage(AppSettings.Keys.copyWithFrame) private var copyWithFrame = false

    @State private var showingSettings = false
    @State private var showingFigureImporter = false
    @State private var figureImportError: String?
    @State private var showingSetClockConfirm = false
    @State private var showingSetPointsPrompt = false
    @State private var pointsInputText = ""
    @State private var toast: String?
    @State private var isRecording = false
    @State private var activeRecorder: ScreenRecorder?
    @State private var recordingStartDate: Date?
    @State private var showingPaywall = false
    /// One connection to another phone at a time, for the whole gallery --
    /// it outlives the sheet that sets it up (see NearbyLinkView).
    @State private var nearbyLink = NearbyLinkSession()
    /// Same, for a friend far away (invite link or code, via our relay).
    @State private var onlineLink = OnlineLinkSession()
    @State private var showingNearbyLink = false
    @State private var friends = FriendsManager.shared
    @State private var showingFriends = false
    @State private var showingMarriage = false
    @State private var showingSmartCards = false
    @State private var showingMixingMeets = false
    @State private var showingNewStarConfirm = false
    /// The "Devices" grid (5+ devices), and whether closing it should
    /// open Rearrange next (one sheet at a time).
    @State private var showingSwitcher = false
    @State private var rearrangeAfterSwitcher = false
    /// Archived devices (Premium): the list sheet, the archive confirm,
    /// and whether closing the Devices grid should open Archived next.
    @State private var showingArchived = false
    @State private var showingArchiveConfirm = false
    @State private var archivedAfterSwitcher = false
    @State private var paywallAfterSwitcher = false
    @State private var addAfterSwitcher = false
    /// The pager's usable size, for the side-by-side layout (PlayPageStack).
    @State private var pageArea: CGSize = .zero
    /// Side by side or stacked. Kept here (never saved) so it can switch
    /// with some slack: on only when the pager is clearly wider than tall,
    /// off only when it is clearly taller (see updatePlayLayout).
    @State private var sideBySide = false
    /// The Mixing Meets browser sheet's whole size while it is open (nil
    /// when closed), and where the window's bottom edge is: together they
    /// say where the sheet's top is, so the play page can sit above it.
    @State private var mixingSheetSize: CGSize?
    @State private var windowBottom: CGFloat = 0
    @State private var pagerWidth: CGFloat = 0
    /// The iPhone Duo, closed or open sideways, puts the bars' buttons in a
    /// column down one edge, which insets only that side of the page.
    @State private var sideButtons = false

    /// First Tama is always free; anything past that needs Premium.
    /// Pulled out of the `.alert` call itself — inlined there, this
    /// Binding's closures pushed an already-long modifier chain past what
    /// the type checker could resolve in reasonable time.
    private var toastIsPresented: Binding<Bool> {
        Binding(get: { toast != nil }, set: { if !$0 { toast = nil } })
    }

    private func requestAddTama() {
        // The built-in tomomix doesn't use up the free Tama.
        if gallery.emulatedDeviceCount > 0 && !purchases.isPremium {
            showingPaywall = true
        } else {
            gallery.showingImport = true
        }
    }

    /// The device behind the page currently on screen — i.e. the one the
    /// overflow menu (toolbar), its Settings sheet, and its delete
    /// confirmation should all act on.
    private var selectedDevice: TamaDevice? {
        gallery.selectedPage.flatMap { gallery.device(withID: $0) }
    }

    /// The page currently on screen — the one whose colors the full-bleed
    /// background should show, since that's the only page actually visible.
    /// `nil` for a V1 or T7 page: neither family has a PlayViewModel at
    /// all, which is also what keeps the CTama-specific toolbar
    /// (screenshot, recording, translation, set clock) from showing for
    /// them below.
    private var selectedViewModel: PlayViewModel? {
        guard let device = selectedDevice, device.family == .ctama else { return nil }
        return gallery.viewModel(for: device)
    }

    /// Same idea for a P1-era page, which gets its own (shorter) toolbar.
    private var selectedV1ViewModel: V1PlayViewModel? {
        guard let device = selectedDevice, device.family == .v1 else { return nil }
        return gallery.v1ViewModel(for: device)
    }

    private func settingsTarget(for device: TamaDevice) -> SettingsTarget {
        switch device.family {
        case .ctama: .color(gallery.viewModel(for: device))
        case .v1: .firstGen(gallery.v1ViewModel(for: device))
        case .t7: .t7(gallery.t7ViewModel(for: device))
        case .t18: .t18(gallery.t18ViewModel(for: device))
        case .v3: .v3(gallery.v3ViewModel(for: device))
        case .mix: .mix(gallery.mixViewModel(for: device))
        case .smart: .smart(gallery.smartViewModel(for: device))
        case .pix: .pix(gallery.pixViewModel(for: device))
        case .j2me: .j2me(gallery.j2meViewModel(for: device))
        case .tomomix: .tomomix(gallery.tomomixViewModel())
        }
    }

    /// A Meets/On page's view model.
    private var selectedT18ViewModel: T18PlayViewModel? {
        guard let device = selectedDevice, device.family == .t18 else { return nil }
        return gallery.t18ViewModel(for: device)
    }

    /// A Connection V3 page's view model.
    private var selectedV3ViewModel: V3PlayViewModel? {
        guard let device = selectedDevice, device.family == .v3 else { return nil }
        return gallery.v3ViewModel(for: device)
    }

    /// A Tamagotchi m!x page's view model.
    private var selectedMixViewModel: MixPlayViewModel? {
        guard let device = selectedDevice, device.family == .mix else { return nil }
        return gallery.mixViewModel(for: device)
    }

    /// A Tamagotchi Smart page's view model.
    private var selectedSmartViewModel: SmartPlayViewModel? {
        guard let device = selectedDevice, device.family == .smart else { return nil }
        return gallery.smartViewModel(for: device)
    }

    /// A Tamagotchi Pix page's view model.
    private var selectedPixViewModel: PixPlayViewModel? {
        guard let device = selectedDevice, device.family == .pix else { return nil }
        return gallery.pixViewModel(for: device)
    }

    /// A phone game's page view model.
    private var selectedJ2MEViewModel: J2MEPlayViewModel? {
        guard let device = selectedDevice, device.family == .j2me else { return nil }
        return gallery.j2meViewModel(for: device)
    }

    private var selectedTomomix: TomomixViewModel? {
        guard let device = selectedDevice, device.family == .tomomix else { return nil }
        return gallery.tomomixViewModel()
    }

    var body: some View {
        Group {
            if gallery.ownedDevices.isEmpty {
                // No pets at all: start the built-in one, or bring a ROM.
                WelcomeView(
                    onStartTomomix: { gallery.addTomomix() },
                    onImported: { gallery.deviceImported($0) },
                    archivedCount: gallery.archivedDevices.count,
                    onShowArchived: { showingArchived = true }
                )
            } else {
                galleryStack
            }
        }
        .preferredColorScheme((AppSettings.AppearanceMode(rawValue: appearanceModeRaw) ?? .system).colorScheme)
        // Here, not on the pages, so it also opens from the welcome screen
        // when every device is archived.
        .sheet(isPresented: $showingArchived) {
            ArchivedDevicesView(gallery: gallery)
        }
        .modifier(FriendsOnGallery(showing: $showingFriends, current: selectedDevice, nearby: nearbyLink, online: onlineLink,
                                   onOpen: { afterSheets { showingFriends = true } }, onLink: connectToFriend,
                                   onCard: { if !showingMixingMeets { showingNearbyLink = true } }))
        .onChange(of: gallery.selectedPage) { old, new in
            if let old, old != new, let oldDevice = gallery.device(withID: old) {
                gallery.pageDidDisappear(oldDevice)
            }
            if let new, new != old, let newDevice = gallery.device(withID: new) {
                gallery.pageDidAppear(newDevice)
            }
        }
        // Catching up can take a while: don't let the phone lock meanwhile.
        .onChange(of: gallery.selectedPageIsCatchingUp, initial: true) { _, catchingUp in
            UIApplication.shared.isIdleTimerDisabled = catchingUp
        }
        // Tapping a Tama's notification opens the app on that Tama.
        // Picked up here on a cold launch (the tap arrived before this
        // view existed), when coming forward (below), or right away if
        // the app was already open.
        .onAppear {
            showNotifiedDevice()
            // A cold launch is already active (no scenePhase change below).
            NextCallAlerts.appOpened()
            ForegroundCatchUp.start(except: gallery.selectedPage.flatMap { gallery.device(withID: $0) })
        }
        // A friend's invite link was opened: open Connect on a Tama that
        // can answer it (the one on screen if it can), which joins.
        .onChange(of: onlineLink.hasPendingInvite) { _, pending in
            if pending { openConnectForInvite() }
        }
        // A dropped connection that didn't come back.
        .onChange(of: onlineLink.lostMessage) { _, message in
            guard let message else { return }
            toast = message
            onlineLink.lostMessage = nil
        }
        .onChange(of: nearbyLink.lostMessage) { _, message in
            guard let message else { return }
            toast = message
            nearbyLink.lostMessage = nil
        }
        // Tapping a home-screen widget opens the app on that widget's Tama.
        // Same route as a tapped notification, so cold launch, coming
        // forward and already-open all behave the same way.
        .onOpenURL { url in
            if OnlineLinkSession.handleDevRelayLink(url) || FriendsClient.handleDevLink(url) { return }
            if let number = FriendsClient.number(from: url) {
                friends.pendingNumber = number
                return
            }
            if let invite = OnlineLinkSession.invite(from: url) {
                onlineLink.receivedInvite(invite)
                return
            }
            guard let id = WidgetSharedState.deviceID(fromOpenURL: url) else { return }
            NotificationRouter.shared.pendingDeviceID = id
            if scenePhase == .active { showNotifiedDevice() }
        }
        // A scanned or tapped https link can also arrive this way.
        .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
            if let number = activity.webpageURL.flatMap(FriendsClient.number) { friends.pendingNumber = number }
        }
        // "Brought Tomo over from …" and the like.
        .onChange(of: SyncManager.shared.banner) { _, message in
            guard let message else { return }
            toast = message
            SyncManager.shared.banner = nil
        }
        .onChange(of: RandomTapNews.shared.message) { _, message in
            guard let message else { return }
            toast = message
            RandomTapNews.shared.message = nil
        }
        .onChange(of: NotificationRouter.shared.pendingDeviceID) { _, _ in
            if scenePhase == .active { showNotifiedDevice() }
        }
        // Hiding the camera/video buttons mid-recording would also hide
        // its stop button: finish and save the clip instead.
        .onChange(of: showCaptureButtons) { _, shown in
            if !shown { stopRecording() }
        }
        .onChange(of: scenePhase) { _, newPhase in
            // Before reading the current page, so the Tama that comes to
            // life is the one the tapped notification was about.
            if newPhase == .active { showNotifiedDevice() }
            // Only the currently visible page is ever live, so background/
            // foreground only needs to touch that one page's engine.
            guard let currentID = gallery.selectedPage, let current = gallery.device(withID: currentID) else { return }
            switch newPhase {
            case .background:
                // Unless the Apple Watch is playing it: then it carries on
                // silently until the watch closes (see WatchRemote).
                if !WatchRemote.shared.isServingWatch {
                    gallery.pageDidDisappear(current)
                } else if current.family == .tomomix {
                    // The Watch keeps the session live, so stop() won't take this frame.
                    gallery.tomomixViewModel().publishWidgetFrame()
                }
                // The tomomix's own page schedules its calls when it
                // stops; from any other page, schedule them from its save.
                if current.family != .tomomix, SyncManager.mayRunInBackground(DeviceCatalog.tomomix.id),
                   let save = TomomixStore.load() {
                    TomomixNotifications.schedule(for: save)
                }
                ForegroundCatchUp.stopAll()
                BackgroundRefresh.scheduleNext()
                ReminderNotificationScheduler.scheduleIfEnabled()
                // After the page is saved, and after the reminder it may replace.
                NextCallAlerts.appLeft()
                SyncManager.shared.stopBeats()
                // Scoped to this one onChange — not GalleryViewModel's
                // pageDidDisappear, which also fires on an ordinary swipe
                // between owned Tamas while the app stays open. The lock
                // screen widget's timer is about leaving the app entirely.
                WidgetSharedState.recordAppClosed()
            case .active:
                NextCallAlerts.appOpened()
                gallery.pageDidAppear(current)
                // Everyone else catches up meanwhile, on the other cores.
                ForegroundCatchUp.start(except: current)
                ReminderNotificationScheduler.cancel()
                // Catch up on where synced pets are, then keep telling
                // the other devices which one is open here.
                Task {
                    await SyncManager.shared.refresh()
                    SyncManager.shared.startBeats()
                }
            default:
                break
            }
        }
    }

    /// Picks the Tama for a friend's invite: the one on screen if it can
    /// connect with theirs, otherwise the first one that can.
    private func openConnectForInvite() {
        guard let invite = onlineLink.pendingInvite else { return }
        let fits: (TamaDevice) -> Bool = { device in
            guard NearbyLinkSession.supports(device) else { return false }
            guard let model = invite.modelID else { return true }
            return NearbyLinkSession.canLink(device.modelID, model)
        }
        if let current = selectedDevice, fits(current) {
            showingNearbyLink = true
        } else if let other = gallery.ownedDevices.first(where: fits) {
            gallery.selectedPage = other.id
            showingNearbyLink = true
        } else {
            onlineLink.dropPendingInvite(because: String(localized: "You got an invite to connect, but none of your Tamas can connect with your friend's."))
            if let current = selectedDevice, NearbyLinkSession.supports(current) { showingNearbyLink = true }
        }
    }

    /// Runs `then` once no sheet of the gallery's is in the way.
    private func afterSheets(_ then: @escaping () -> Void) {
        let open = showingFriends || showingSettings || showingSwitcher || showingArchived || showingPaywall || showingNearbyLink
            || showingMarriage || showingSmartCards || showingMixingMeets || gallery.showingReorder
        showingFriends = false
        showingSettings = false
        showingSwitcher = false
        showingArchived = false
        showingPaywall = false
        showingNearbyLink = false
        showingMarriage = false
        showingSmartCards = false
        showingMixingMeets = false
        gallery.showingReorder = false
        guard open else { return then() }
        Task {
            try? await Task.sleep(for: .milliseconds(700))
            then()
        }
    }

    /// A friend's invitation was accepted, by them or here: connect the
    /// chosen Tama. Connect shows how it goes, and closes once they are.
    private func connectToFriend(_ step: FriendsManager.LinkStep) {
        let id: TamaDevice.ID
        switch step {
        case .host(_, let device, _), .join(_, let device, _): id = device
        }
        guard let device = gallery.device(withID: id) else { return }
        afterSheets {
            nearbyLink.end()
            gallery.selectedPage = device.id
            switch step {
            case .host(let invite, _, let friend): onlineLink.inviteFriend(for: device, friend: friend, invite: invite, onLinkChange: setLink(on:port:peerName:))
            case .join(let code, _, let friend): onlineLink.join(code: code, for: device, friend: friend, onLinkChange: setLink(on:port:peerName:))
            }
            showingNearbyLink = true
        }
    }

    /// Whose screen the friend sees while connected.
    private func connectedToy(_ device: TamaDevice) -> any WatchMirrorable {
        switch device.family {
        case .t7: gallery.t7ViewModel(for: device)
        case .v3: gallery.v3ViewModel(for: device)
        case .t18: gallery.t18ViewModel(for: device)
        case .v1: gallery.v1ViewModel(for: device)
        case .mix: gallery.mixViewModel(for: device)
        case .smart: gallery.smartViewModel(for: device)
        case .pix: gallery.pixViewModel(for: device)
        case .j2me: gallery.j2meViewModel(for: device)
        case .tomomix: gallery.tomomixViewModel()
        case .ctama: gallery.viewModel(for: device)
        }
    }

    /// A connection made, moved, paused or ended, handed to that Tama. No
    /// port with a name: waiting for the friend, or on a Tama that can't
    /// connect with theirs. No name: not the connected one any more.
    private func setLink(on device: TamaDevice, port: LinkPort?, peerName: String?) {
        if peerName != nil { FriendScreen.shared.toy = connectedToy(device) }
        switch device.family {
        case .t7: gallery.t7ViewModel(for: device).setLink(port: port, peerName: peerName)
        case .v3: gallery.v3ViewModel(for: device).setLink(port: port, peerName: peerName)
        case .t18: gallery.t18ViewModel(for: device).setLink(port: port, peerName: peerName)
        case .v1: gallery.v1ViewModel(for: device).setLink(port: port, peerName: peerName)
        case .mix: gallery.mixViewModel(for: device).setLink(port: port, peerName: peerName)
        case .smart: gallery.smartViewModel(for: device).setLink(port: port, peerName: peerName)
        case .pix: gallery.pixViewModel(for: device).setLink(port: port, peerName: peerName)
        case .ctama: gallery.viewModel(for: device).setLink(port: port, peerName: peerName)
        case .j2me, .tomomix: break // They never connect.
        }
    }

    @ViewBuilder
    private func pageView(for device: TamaDevice) -> some View {
        switch device.family {
        case .ctama:
            // Reads its own theme (Ambient or not) — see TamaPageView.
            if device.isDesigner {
                DesignerPageView(viewModel: gallery.viewModel(for: device))
            } else {
                TamaPageView(viewModel: gallery.viewModel(for: device))
            }
        case .v1:
            // These can't glow; the flag only picks the bolder title,
            // which Premium users always had (Ambient defaulted on).
            V1PageView(
                viewModel: gallery.v1ViewModel(for: device),
                ambientBackgroundEnabled: purchases.isPremium
            )
        case .t7:
            T7PageView(
                viewModel: gallery.t7ViewModel(for: device),
                ambientBackgroundEnabled: purchases.isPremium
            )
        case .t18:
            // Reads its own theme (Ambient or not), like TamaPageView.
            T18PageView(viewModel: gallery.t18ViewModel(for: device))
        case .v3:
            V3PageView(
                viewModel: gallery.v3ViewModel(for: device),
                ambientBackgroundEnabled: purchases.isPremium
            )
        case .mix:
            MixPageView(viewModel: gallery.mixViewModel(for: device))
        case .smart:
            SmartPageView(viewModel: gallery.smartViewModel(for: device))
        case .pix:
            PixPageView(viewModel: gallery.pixViewModel(for: device))
        case .j2me:
            J2MEPageView(viewModel: gallery.j2meViewModel(for: device))
        case .tomomix:
            TomomixPageView(model: gallery.tomomixViewModel(), ambientBackgroundEnabled: true)
        }
    }

    /// Asks for add-only Photos access (never full-library) and runs
    /// `save`, reporting the outcome via `toast`. Shared by the screenshot
    /// and the video recording, which only differ in what they hand to
    /// `save`.
    private func requestPhotoAddAccess(_ completion: @escaping (Bool) -> Void) {
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { status in
            DispatchQueue.main.async {
                completion(status == .authorized || status == .limited)
            }
        }
    }

    /// Renders the LCD exactly as it looks on screen — same sharp-pixels/
    /// scanline settings LCDView itself reads from AppStorage, via the
    /// same renderLCDSnapshot ScreenRecorder samples once per video frame
    /// — then saves it to Photos and, unless turned off in Settings, copies it.
    private func saveScreenshot(of viewModel: PlayViewModel) {
        saveScreenshot(renderLCDSnapshot(image: viewModel.lcdImage, side: 512))
    }

    private func saveScreenshot(_ captured: CGImage?) {
        let saveStyle = CaptureStyle.current
        guard let captured, let cgImage = styled(captured, saveStyle) else {
            toast = String(localized: "Couldn't capture the screen.")
            return
        }
        let uiImage = UIImage(cgImage: cgImage)
        // The copy has its own choice: just the screen unless Settings adds
        // the frame. Drawn now, so both show the same moment.
        let copyStyle: CaptureStyle = copyWithFrame ? .framed : .clean
        var copyImage: UIImage?
        if copyPicturesToClipboard {
            copyImage = copyStyle == saveStyle ? uiImage : UIImage(cgImage: styled(captured, copyStyle) ?? captured)
        }
        requestPhotoAddAccess { granted in
            guard granted else {
                toast = String(localized: "Tomomix needs permission to add photos. Enable it in Settings.")
                return
            }
            PHPhotoLibrary.shared().performChanges({
                PHAssetChangeRequest.creationRequestForAsset(from: uiImage)
            }) { success, error in
                DispatchQueue.main.async {
                    guard success else {
                        toast = error?.localizedDescription ?? String(localized: "Couldn't save the screenshot.")
                        return
                    }
                    if let copyImage {
                        UIPasteboard.general.image = copyImage
                        toast = String(localized: "Saved to Photos and copied.")
                    } else {
                        toast = String(localized: "Saved to Photos.")
                    }
                }
            }
        }
    }

    /// The Tomomix frame for the page on screen, when `style` (Settings →
    /// Photos & Videos) asks for one (nil means the plain screen). See
    /// CaptureFrame.
    private func captureFrame(sample: CGImage?, style: CaptureStyle = .current) -> CaptureFrame? {
        guard style == .framed, let device = selectedDevice else { return nil }
        let tomomix = device.family == .tomomix ? gallery.tomomixViewModel() : nil
        return CaptureFrame(device: device, sample: sample, isPremium: purchases.isPremium, tomomix: tomomix)
    }

    private func styled(_ screen: CGImage, _ style: CaptureStyle) -> CGImage? {
        guard let frame = captureFrame(sample: screen, style: style) else { return screen }
        return frame.compose(screen)
    }

    /// The video button is a toggle, not a hold: tap once to start, tap
    /// again to stop — matched to it being its own dedicated button now,
    /// rather than sharing the camera button via tap-vs-hold.
    private func toggleRecording(for viewModel: any ScreenRecordable) {
        if isRecording {
            // Starting can take a moment (the frame is drawn first), and a
            // second tap made during it lands right after: that used to
            // stop the clip before it had a single picture. Ignore taps in
            // the first half second.
            if let recordingStartDate, Date().timeIntervalSince(recordingStartDate) < 0.5 { return }
            stopRecording()
        } else {
            startRecording(for: viewModel)
        }
    }

    private func startRecording(for viewModel: any ScreenRecordable) {
        guard !isRecording else { return }
        let recorder = ScreenRecorder()
        do {
            try recorder.start(viewModel: viewModel, frame: captureFrame(sample: viewModel.recordingFrame(side: ScreenSize.side)))
            activeRecorder = recorder
            isRecording = true
            recordingStartDate = Date()
        } catch {
            toast = String(localized: "Couldn't start recording.")
        }
    }

    private func stopRecording() {
        guard let recorder = activeRecorder else { return }
        isRecording = false
        activeRecorder = nil
        recordingStartDate = nil
        recorder.stop(discard: false) { url in
            guard let url else {
                toast = String(localized: "Couldn't save the recording.")
                return
            }
            saveVideo(at: url)
        }
    }

    private func saveVideo(at url: URL) {
        requestPhotoAddAccess { granted in
            guard granted else {
                toast = String(localized: "Tomomix needs permission to add photos. Enable it in Settings.")
                try? FileManager.default.removeItem(at: url)
                return
            }
            PHPhotoLibrary.shared().performChanges({
                PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url)
            }) { success, error in
                DispatchQueue.main.async {
                    toast = success ? String(localized: "Saved to Photos.") : (error?.localizedDescription ?? String(localized: "Couldn't save the recording."))
                }
                try? FileManager.default.removeItem(at: url)
            }
        }
    }

    // MARK: - Top bar: gear + ⋯ (same on every page)
    //
    // The rule for every model, present and future: ⋯ holds what you
    // reach for while playing (pause, model-specific actions), then
    // moving between devices. Everything else -- this Tama's look, save,
    // backups, restart, delete, and the app-wide settings -- lives in
    // Settings (the gear), so it's reachable from every page.

    @ToolbarContentBuilder
    private func topBar<PlayItems: View>(@ViewBuilder playItems: () -> PlayItems) -> some ToolbarContent {
        if friends.isSetUp, showFriendsAvatar, !sideButtons || friends.capsule != nil {
            // With the buttons down the side, only an invitation's message
            // comes here: that column is too narrow for its text.
            friendsItem(.topBarLeading)
        } else if friends.isSetUp, !showFriendsAvatar, friends.capsule != nil {
            // The avatar is hidden: just the message, by the menu, for a moment.
            friendsItem(sideButtons ? .topBarLeading : .topBarTrailing)
        }
        ToolbarItem(placement: .topBarTrailing) {
            Button {
                showingSettings = true
            } label: {
                Image(systemName: "gearshape")
            }
            .accessibilityLabel("Settings")
        }
        ToolbarItem(placement: .topBarTrailing) {
            Menu {
                Section { playItems() }
                Section {
                    Button {
                        showingFriends = true
                    } label: {
                        Label(friends.title, systemImage: friends.hasNews ? "person.2.badge.plus" : "person.2")
                    }
                }
                Section {
                    Button {
                        requestAddTama()
                    } label: {
                        Label("Add a Device", systemImage: "plus")
                    }
                    if gallery.canAddTomomix {
                        Button {
                            gallery.addTomomix()
                        } label: {
                            Label("Add Tomomix", systemImage: "sparkles")
                        }
                    }
                    Button {
                        gallery.showingReorder = true
                    } label: {
                        Label("Rearrange Devices", systemImage: "arrow.up.arrow.down")
                    }
                    if selectedDevice != nil {
                        Button {
                            if purchases.isPremium {
                                showingArchiveConfirm = true
                            } else {
                                showingPaywall = true
                            }
                        } label: {
                            Label(
                                purchases.isPremium ? String(localized: "Archive…") : String(localized: "Archive… (Premium)"),
                                systemImage: purchases.isPremium ? "archivebox" : "star.fill"
                            )
                        }
                    }
                    if !gallery.archivedDevices.isEmpty {
                        Button {
                            showingArchived = true
                        } label: {
                            Label(String(localized: "Archived (\(gallery.archivedDevices.count))"), systemImage: "archivebox.fill")
                        }
                    }
                }
            } label: {
                Image(systemName: "ellipsis")
                    .overlay(alignment: .topTrailing) {
                        if friends.hasNews, !showFriendsAvatar { FriendsDot().offset(x: 7, y: -7) }
                    }
            }
        }
        // Buttons down the side (iPhone Duo): the avatar goes under ⋯, on
        // its own. Only icons go into that column unless they ask to.
        if #available(iOS 27.1, *), friends.isSetUp, showFriendsAvatar, sideButtons {
            ToolbarSpacer(.fixed, placement: .topBarTrailing)
            ToolbarItem(placement: .topBarTrailing) {
                FriendsBarButton(showsMessage: false) { showingFriends = true }
            }
            .axisBehavior(.verticalPreferred)
        }
    }

    /// Without the bar's own glass, which on some iPhones is wider than tall
    /// and cuts the badge: the avatar brings a round one.
    @ToolbarContentBuilder
    private func friendsItem(_ placement: ToolbarItemPlacement) -> some ToolbarContent {
        if #available(iOS 26.0, *) {
            ToolbarItem(placement: placement) { FriendsBarButton { showingFriends = true } }
                .sharedBackgroundVisibility(.hidden)
        } else {
            ToolbarItem(placement: placement) { FriendsBarButton { showingFriends = true } }
        }
    }

    private func pauseButton(isPaused: Bool, enabled: Bool = true, toggle: @escaping () -> Void) -> some View {
        Button(action: toggle) {
            Label(isPaused ? String(localized: "Resume") : String(localized: "Pause"), systemImage: isPaused ? "play.fill" : "pause.fill")
        }
        .disabled(!enabled)
    }

    /// Camera and video, Premium on every model except Tomomix.
    @ToolbarContentBuilder
    private func captureButtons(
        premiumOnly: Bool = true,
        recordable: any ScreenRecordable,
        screenshot: @escaping () -> CGImage?
    ) -> some ToolbarContent {
        if showCaptureButtons {
        ToolbarItem(placement: .bottomBar) {
            Button {
                if !premiumOnly || purchases.isPremium {
                    saveScreenshot(screenshot())
                } else {
                    showingPaywall = true
                }
            } label: {
                Image(systemName: "camera")
            }
        }
        ToolbarItem(placement: .bottomBar) {
            Button {
                if !premiumOnly || purchases.isPremium {
                    toggleRecording(for: recordable)
                } else {
                    showingPaywall = true
                }
            } label: {
                Image(systemName: isRecording ? "stop.circle.fill" : "video")
                    .foregroundStyle(isRecording ? .red : .primary)
            }
        }
        }
    }

    @ToolbarContentBuilder
    private func v1ToolbarContent(viewModel: V1PlayViewModel) -> some ToolbarContent {
        topBar {
            pauseButton(isPaused: viewModel.isPaused, enabled: viewModel.canTogglePause) { viewModel.togglePauseByHand() }
            syncClockButton(device: viewModel.selectedDevice)
            nearbyLinkButton(device: viewModel.selectedDevice, peerName: viewModel.linkPeerName)
            fillHeartsButton { viewModel.fillHearts() }
        }
        captureButtons(recordable: viewModel) { viewModel.screenshot() }
        translateButton(device: viewModel.selectedDevice, picture: .dots) {
            let screen = viewModel.screenState
            return ScreenImagePrep.dotPicture(columns: 32, rows: 16) { screen.pixel($0, $1) }
        }
    }

    /// Same item on every model whose clock can be set; the confirmation
    /// dialog decides which page it applies to. Worded for the device's
    /// time: its shifted time while a Clock shift applies to it. A paused
    /// device resumes, and its clock is set as it starts.
    private func syncClockButton(device: TamaDevice) -> some View {
        Button {
            showingSetClockConfirm = true
        } label: {
            Label(GlobalClock.offset(for: device) != 0
                  ? String(localized: "Sync Clock to Shifted Time")
                  : String(localized: "Sync Clock to Now"),
                  systemImage: "clock.arrow.2.circlepath")
        }
    }

    /// Whether the page on screen is paused (Sync Clock then resumes it).
    private var selectedIsPaused: Bool {
        if let viewModel = selectedViewModel { return viewModel.isPaused }
        if let viewModel = selectedV1ViewModel { return viewModel.isPaused }
        if let device = selectedDevice, device.family == .t7 { return gallery.t7ViewModel(for: device).isPaused }
        if let viewModel = selectedT18ViewModel { return viewModel.isPaused }
        if let viewModel = selectedV3ViewModel { return viewModel.isPaused }
        if let viewModel = selectedMixViewModel { return viewModel.isPaused }
        if let viewModel = selectedSmartViewModel { return viewModel.isPaused }
        if let viewModel = selectedPixViewModel { return viewModel.isPaused }
        return false
    }

    /// The shift the page on screen follows, in seconds (0: real time).
    private var selectedClockShift: TimeInterval {
        selectedDevice.map(GlobalClock.offset(for:)) ?? 0
    }

    /// Sync Clock's confirmation: sets the clock of the page on screen to
    /// its time. A paused one resumes and takes it as its engine starts.
    private func setSelectedClock() {
        guard let device = selectedDevice else { return }
        func run(paused: Bool, resume: () -> Void, sync: () -> Void) {
            if paused {
                GlobalClock.requestSync(for: device)
                resume()
            } else {
                sync()
            }
        }
        if let viewModel = selectedViewModel {
            run(paused: viewModel.isPaused, resume: { viewModel.togglePause() }, sync: { viewModel.syncClockToNow() })
        } else if let viewModel = selectedV1ViewModel {
            run(paused: viewModel.isPaused, resume: { viewModel.togglePause() }, sync: { viewModel.syncClockToNow() })
        } else if device.family == .t7 {
            let viewModel = gallery.t7ViewModel(for: device)
            run(paused: viewModel.isPaused, resume: { viewModel.togglePause() }, sync: { viewModel.syncClockToNow() })
        } else if let viewModel = selectedT18ViewModel {
            run(paused: viewModel.isPaused, resume: { viewModel.togglePause() }, sync: { viewModel.syncClockToNow() })
        } else if let viewModel = selectedV3ViewModel {
            run(paused: viewModel.isPaused, resume: { viewModel.togglePause() }, sync: { viewModel.syncClockToNow() })
        } else if let viewModel = selectedMixViewModel {
            run(paused: viewModel.isPaused, resume: { viewModel.togglePause() }, sync: { viewModel.syncClockToNow() })
        } else if let viewModel = selectedSmartViewModel {
            run(paused: viewModel.isPaused, resume: { viewModel.togglePause() }, sync: { viewModel.syncClockToNow() })
        } else if let viewModel = selectedPixViewModel {
            run(paused: viewModel.isPaused, resume: { viewModel.togglePause() }, sync: { viewModel.syncClockToNow() })
        }
    }

    private var setClockMessage: String {
        let shift = selectedClockShift
        let jump = shift != 0
            ? String(localized: "This jumps straight to this device's time (\(GlobalClock.describe(hours: Int(shift / 3600)))), unlike normal catch-up which ages through every second in between.")
            : String(localized: "This jumps straight to the current time, unlike normal catch-up which ages through every second in between.")
        return selectedIsPaused ? jump + "\n\n" + String(localized: "This also resumes the paused device.") : jump
    }

    /// Connect Nearby, for the models that have been seen to link.
    @ViewBuilder
    private func nearbyLinkButton(device: TamaDevice, peerName: String?) -> some View {
        if NearbyLinkSession.supports(device) || device.isStation {
            Button {
                showingNearbyLink = true
            } label: {
                Label(
                    peerName == nil ? String(localized: "Connect…") : String(localized: "Connection…"),
                    systemImage: "antenna.radiowaves.left.and.right"
                )
            }
        }
    }

    /// ⋯ "Random Tap": what the toy does when it touches something, with no friend around.
    @ViewBuilder
    private func randomTapButton(device: TamaDevice, isPaused: Bool, peerName: String?, _ tap: @escaping () -> Void) -> some View {
        if RandomTapNews.supports(device.modelID) {
            Button(action: tap) {
                Label("Random Tap", systemImage: "wave.3.right")
            }
            .disabled(isPaused || peerName != nil)
        }
    }

    @ToolbarContentBuilder
    private func t7ToolbarContent(viewModel: T7PlayViewModel) -> some ToolbarContent {
        topBar {
            pauseButton(isPaused: viewModel.isPaused, enabled: viewModel.canTogglePause) { viewModel.togglePauseByHand() }
            syncClockButton(device: viewModel.selectedDevice)
            nearbyLinkButton(device: viewModel.selectedDevice, peerName: viewModel.linkPeerName)
            randomTapButton(device: viewModel.selectedDevice, isPaused: viewModel.isPaused, peerName: viewModel.linkPeerName) { viewModel.randomTap() }
            if viewModel.supportsFigures {
                figureMenu(viewModel: viewModel)
            }
            fillHeartsButton { viewModel.fillHearts() }
            setPointsButton
        }
        captureButtons(recordable: viewModel) { viewModel.screenshot() }
    }

    @ToolbarContentBuilder
    private func t18ToolbarContent(viewModel: T18PlayViewModel) -> some ToolbarContent {
        topBar {
            pauseButton(isPaused: viewModel.isPaused, enabled: viewModel.canTogglePause) { viewModel.togglePauseByHand() }
            syncClockButton(device: viewModel.selectedDevice)
            nearbyLinkButton(device: viewModel.selectedDevice, peerName: viewModel.linkPeerName)
            if !viewModel.selectedDevice.isSome {
                Button {
                    showingMarriage = true
                } label: {
                    Label("Marriage…", systemImage: "heart")
                }
                Button {
                    // The site's page is a connection too.
                    LocalLink.shared.stop()
                    showingMixingMeets = true
                } label: {
                    Label("Mixing Meets Web", systemImage: "globe")
                }
            }
            fillHeartsButton { viewModel.fillHearts() }
            setPointsButton
        }
        captureButtons(recordable: viewModel) { viewModel.screenshot() }
        if #available(iOS 27.0, *), offersTranslation(viewModel.selectedDevice) {
            ToolbarSpacer(.fixed, placement: .bottomBar)
            translateItem(isTranslating: viewModel.isTranslating) { viewModel.translateNow() }
        }
    }

    @ToolbarContentBuilder
    private func j2meToolbarContent(viewModel: J2MEPlayViewModel) -> some ToolbarContent {
        topBar {
            pauseButton(isPaused: viewModel.isPaused) { viewModel.togglePause() }
            Button {
                viewModel.tapSoftKey(left: true)
            } label: {
                Label("Game Menu", systemImage: "list.bullet")
            }
            .disabled(viewModel.isPaused)
            if viewModel.supportsHearts { fillHeartsButton { viewModel.fillHearts() } }
        }
        captureButtons(recordable: viewModel) { viewModel.screenshot() }
    }

    @ToolbarContentBuilder
    private func mixToolbarContent(viewModel: MixPlayViewModel) -> some ToolbarContent {
        topBar {
            pauseButton(isPaused: viewModel.isPaused, enabled: viewModel.canTogglePause) { viewModel.togglePauseByHand() }
            syncClockButton(device: viewModel.selectedDevice)
            nearbyLinkButton(device: viewModel.selectedDevice, peerName: viewModel.linkPeerName)
            fillHeartsButton { viewModel.fillHearts() }
            setPointsButton
        }
        captureButtons(recordable: viewModel) { viewModel.screenshot() }
        translateButton(device: viewModel.selectedDevice, picture: .colorWhole) { viewModel.screenImage }
    }

    @ToolbarContentBuilder
    private func smartToolbarContent(viewModel: SmartPlayViewModel) -> some ToolbarContent {
        topBar {
            pauseButton(isPaused: viewModel.isPaused, enabled: viewModel.canTogglePause) { viewModel.togglePauseByHand() }
            syncClockButton(device: viewModel.selectedDevice)
            nearbyLinkButton(device: viewModel.selectedDevice, peerName: viewModel.linkPeerName)
            Button {
                showingSmartCards = true
            } label: {
                Label("TamaSma Card", systemImage: "sdcard")
            }
            fillHeartsButton { viewModel.fillHearts() }
            setPointsButton
        }
        captureButtons(recordable: viewModel) { viewModel.screenshot() }
        translateButton(device: viewModel.selectedDevice, picture: .colorWhole) { viewModel.screenImage }
    }

    @ToolbarContentBuilder
    private func pixToolbarContent(viewModel: PixPlayViewModel) -> some ToolbarContent {
        topBar {
            pauseButton(isPaused: viewModel.isPaused, enabled: viewModel.canTogglePause) { viewModel.togglePauseByHand() }
            syncClockButton(device: viewModel.selectedDevice)
            nearbyLinkButton(device: viewModel.selectedDevice, peerName: viewModel.linkPeerName)
            // The Pix asks for all three to end a playdate.
            Button {
                viewModel.gesture(7)
            } label: {
                Label(String(localized: "Press All 3 Buttons"), systemImage: "hand.tap")
            }
            .disabled(viewModel.isPaused || viewModel.isLoading)
            fillHeartsButton { viewModel.fillHearts() }
            setPointsButton
        }
        captureButtons(recordable: viewModel) { viewModel.screenshot() }
    }

    @ToolbarContentBuilder
    private func v3ToolbarContent(viewModel: V3PlayViewModel) -> some ToolbarContent {
        topBar {
            pauseButton(isPaused: viewModel.isPaused, enabled: viewModel.canTogglePause) { viewModel.togglePauseByHand() }
            syncClockButton(device: viewModel.selectedDevice)
            nearbyLinkButton(device: viewModel.selectedDevice, peerName: viewModel.linkPeerName)
            fillHeartsButton { viewModel.fillHearts() }
            setPointsButton
        }
        captureButtons(recordable: viewModel) { viewModel.screenshot() }
        translateButton(device: viewModel.selectedDevice, picture: .dots) {
            let screen = viewModel.screenState
            return ScreenImagePrep.dotPicture(columns: V3ScreenState.width, rows: V3ScreenState.height) {
                screen.dots[$1 * V3ScreenState.width + $0] != 0
            }
        }
    }

    /// The translate button shows only while its ROM may be in Japanese,
    /// and can be hidden in Settings > Display.
    private func offersTranslation(_ device: TamaDevice) -> Bool {
        showTranslateButton && RomLanguage.shared.mayBeJapanese(device)
    }

    /// The translate button of the models that share ScreenTranslation.
    @ToolbarContentBuilder
    private func translateButton(
        device: TamaDevice, picture: ScreenPicture, image: @escaping () -> CGImage?
    ) -> some ToolbarContent {
        if #available(iOS 27.0, *), offersTranslation(device) {
            ToolbarSpacer(.fixed, placement: .bottomBar)
            translateItem(isTranslating: ScreenTranslation.shared.isTranslating) {
                ScreenTranslation.shared.translate(image(), picture: picture, deviceID: device.id)
            }
        }
    }

    /// The one-tap translate button (Premium), its own capsule.
    @available(iOS 27.0, *)
    private func translateItem(isTranslating: Bool, translate: @escaping () -> Void) -> some ToolbarContent {
        ToolbarItem(placement: .bottomBar) {
            Button {
                if purchases.isPremium {
                    translate()
                } else {
                    showingPaywall = true
                }
            } label: {
                // Both the icon and the spinner stay mounted the whole
                // time — only their opacity toggles. An if/else here
                // swaps between two different view identities, and
                // iOS 26's bottom-bar capsules visibly animate an
                // item's insertion/removal (that's the "jumps to the
                // bottom center" — a system transition playing, not an
                // actual layout bug). Never removing either view in
                // the first place sidesteps that entirely.
                ZStack {
                    Image(systemName: "character.bubble")
                        .opacity(isTranslating ? 0 : 1)
                    ProgressView()
                        .opacity(isTranslating ? 1 : 0)
                }
                .frame(width: 20, height: 20)
            }
            .disabled(isTranslating)
        }
    }

    /// Plug a Gotchi Figure in or out (Tama-Go). Importing them is in
    /// Settings → Figures; with none yet, this opens the file picker.
    @ViewBuilder
    private func figureMenu(viewModel: T7PlayViewModel) -> some View {
        if viewModel.figures.isEmpty {
            Button {
                showingFigureImporter = true
            } label: {
                Label("Import a Figure…", systemImage: "figure.stand")
            }
        } else {
            Picker(selection: Binding(
                get: { viewModel.pluggedFigureID },
                set: { id in viewModel.plugIn(viewModel.figures.first { $0.id == id }) }
            )) {
                Text("None").tag(String?.none)
                ForEach(viewModel.figures) { figure in
                    Text(figure.name).tag(Optional(figure.id))
                }
            } label: {
                Label("Figure", systemImage: "figure.stand")
                Text(viewModel.pluggedFigure?.name ?? String(localized: "None"))
            }
            .pickerStyle(.menu)
        }
    }

    @ToolbarContentBuilder
    private func tomomixToolbarContent(model: TomomixViewModel) -> some ToolbarContent {
        // Screenshot and video, free on Tomomix (a taste of Premium).
        captureButtons(premiumOnly: false, recordable: model) { model.recordingFrame(side: 1024) }
        topBar {
            pauseButton(isPaused: model.paused) { model.togglePause() }
            Button {
                // Ask first only while it's alive: after the ending a
                // new star is the expected next step.
                if model.brain.phase == .departed { model.newStar() } else { showingNewStarConfirm = true }
            } label: {
                Label("Send a New Shooting Star", systemImage: "moon.stars")
            }
        }
    }

    /// Split out from `galleryStack`'s `.toolbar` — a single closure
    /// declaring all of this inline was too much for the type-checker to
    /// resolve in reasonable time, not a design choice.
    @ToolbarContentBuilder
    private func topToolbarContent(viewModel: PlayViewModel) -> some ToolbarContent {
        topBar {
            pauseButton(isPaused: viewModel.isPaused, enabled: viewModel.canTogglePause) { viewModel.togglePauseByHand() }
            if viewModel.selectedDevice.keepsClock { syncClockButton(device: viewModel.selectedDevice) }
            nearbyLinkButton(device: viewModel.selectedDevice, peerName: viewModel.linkPeerName)
            randomTapButton(device: viewModel.selectedDevice, isPaused: viewModel.isPaused, peerName: viewModel.linkPeerName) { viewModel.randomTap() }
            if EmulatorEngine.supportsPoints(viewModel.selectedDevice.modelID) {
                fillHeartsButton { viewModel.applyToEngine { $0.fillHearts() } }
                setPointsButton
            }
        }
    }

    /// The Devices drawer may stop the page for a moment (its core is shared):
    /// not while a recording or a connection keeps it running.
    private var mayStopPage: Bool {
        !isRecording && !showingMixingMeets && nearbyLink.device == nil && onlineLink.device == nil
            && LocalLink.shared.pair == nil
    }

    /// ⋯ "Fill Hearts" (Premium): hunger and happiness to full. Only on
    /// the toys whose memory is mapped.
    private func fillHeartsButton(_ fill: @escaping () -> Void) -> some View {
        Button {
            if purchases.isPremium { fill() } else { showingPaywall = true }
        } label: {
            Label(
                purchases.isPremium ? String(localized: "Fill Hearts") : String(localized: "Fill Hearts (Premium)"),
                systemImage: purchases.isPremium ? "heart.fill" : "star.fill"
            )
        }
    }

    /// ⋯ "Set Points…" (Premium), shared by the color and Tama-Go/Friends menus.
    private var setPointsButton: some View {
        Button {
            if purchases.isPremium {
                pointsInputText = ""
                showingSetPointsPrompt = true
            } else {
                showingPaywall = true
            }
        } label: {
            Label(
                purchases.isPremium ? String(localized: "Get Gotchi Points…") : String(localized: "Get Gotchi Points… (Premium)"),
                systemImage: purchases.isPremium ? "dollarsign.circle" : "star.fill"
            )
        }
    }

    /// Camera and the record toggle are adjacent .bottomBar items, which
    /// iOS pairs into one capsule on its own — same mechanism as the top
    /// bar's Settings/⋯ pair. The fixed `ToolbarSpacer` (iOS 26's own API
    /// for this) is what keeps the translate button in its own separate
    /// capsule instead of fusing with that pair.
    @ToolbarContentBuilder
    private func bottomToolbarContent(viewModel: PlayViewModel) -> some ToolbarContent {
        if showCaptureButtons {
        ToolbarItem(placement: .bottomBar) {
            Button {
                if purchases.isPremium {
                    saveScreenshot(of: viewModel)
                } else {
                    showingPaywall = true
                }
            } label: {
                Image(systemName: "camera")
            }
        }
        ToolbarItem(placement: .bottomBar) {
            Button {
                if purchases.isPremium {
                    toggleRecording(for: viewModel)
                } else {
                    showingPaywall = true
                }
            } label: {
                Image(systemName: isRecording ? "stop.circle.fill" : "video")
                    .foregroundStyle(isRecording ? .red : .primary)
            }
        }
        }
        if #available(iOS 27.0, *), offersTranslation(viewModel.selectedDevice) {
            // Its own capsule, not fused with camera/video — the spacer
            // above splits it off.
            ToolbarSpacer(.fixed, placement: .bottomBar)
            // One-shot: tap grabs whatever's on the LCD right now and
            // translates it once — not a toggle, nothing keeps watching
            // the screen afterward. Which engine it uses (and whether a
            // key is set at all) is a Settings question.
            translateItem(isTranslating: viewModel.isTranslating) { viewModel.translateNow() }
        }
    }

    private var galleryStack: some View {
        NavigationStack {
            tabViewWithToolbar
                .background(
                    // Its own view: two file dialogs on one view can stop
                    // either from presenting.
                    Color.clear.fileImporter(
                        isPresented: $showingFigureImporter,
                        allowedContentTypes: [.data],
                        allowsMultipleSelection: true
                    ) { result in
                        guard let device = selectedDevice, device.family == .t7 else { return }
                        let vm = gallery.t7ViewModel(for: device)
                        switch result {
                        case .success(let urls):
                            var imported: [TamaFigure] = []
                            for url in urls { if let f = try? vm.importFigure(from: url) { imported.append(f) } }
                            if imported.count < urls.count {
                                figureImportError = String(localized: "Some files weren't Tama-Go figure dumps.")
                            }
                            // One figure picked from ⋯: plug it straight in.
                            if urls.count == 1, let first = imported.first { vm.plugIn(first) }
                        case .failure(let error):
                            figureImportError = error.localizedDescription
                        }
                    }
                )
                .alert(
                    figureImportError ?? "",
                    isPresented: Binding(get: { figureImportError != nil }, set: { if !$0 { figureImportError = nil } })
                ) {
                    Button("OK") { figureImportError = nil }
                }
                .sheet(isPresented: $showingSettings) {
                    if let device = selectedDevice {
                        SettingsView(
                            device: device,
                            target: settingsTarget(for: device),
                            onDelete: { gallery.removeDevice(device) },
                            onRename: { gallery.renameDevice(device, to: $0) }
                        )
                    }
                }
                .confirmationDialog(
                    selectedClockShift != 0
                        ? String(localized: "Set the clock to the shifted time?")
                        : String(localized: "Set the clock to the current time?"),
                    isPresented: $showingSetClockConfirm,
                    titleVisibility: .visible
                ) {
                    Button("Set clock", role: .destructive) { setSelectedClock() }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text(setClockMessage)
                }
                .alert("Get Gotchi Points", isPresented: $showingSetPointsPrompt) {
                    TextField("e.g. 5000", text: $pointsInputText)
                        .keyboardType(.numberPad)
                        .onChange(of: pointsInputText) { _, newValue in
                            let filtered = String(newValue.filter(\.isNumber).prefix(5))
                            if filtered != newValue { pointsInputText = filtered }
                        }
                    Button("Set") {
                        if let value = Int(pointsInputText) {
                            if let viewModel = selectedViewModel {
                                viewModel.applyToEngine { engine in
                                    _ = engine.setPoints(value)
                                }
                            } else if let device = selectedDevice, device.family == .t7 {
                                gallery.t7ViewModel(for: device).setPoints(value)
                            } else if let viewModel = selectedT18ViewModel {
                                viewModel.setPoints(value)
                            } else if let viewModel = selectedV3ViewModel {
                                viewModel.setPoints(value)
                            } else if let viewModel = selectedMixViewModel {
                                viewModel.setPoints(value)
                            } else if let viewModel = selectedSmartViewModel {
                                viewModel.setPoints(value)
                            } else if let viewModel = selectedPixViewModel {
                                viewModel.setPoints(value)
                            }
                        }
                    }
                    .disabled(pointsInputText.isEmpty)
                    Button("Cancel", role: .cancel) {}
                } message: {
                    // The Connection V3 keeps four digits (the Uratama five).
                    Text(selectedDevice?.modelID == "connection-v3"
                        ? String(localized: "Up to 4 digits (max 9999). This replaces the current total.")
                        : String(localized: "Up to 5 digits (max 99999). This replaces the current total."))
                }
                .sheet(isPresented: $showingMarriage) {
                    if let device = selectedDevice, device.family == .t18 {
                        MarriageView(viewModel: gallery.t18ViewModel(for: device))
                    }
                }
                .sheet(isPresented: $showingSmartCards) {
                    if let device = selectedDevice, device.family == .smart {
                        SmartCardsView(viewModel: gallery.smartViewModel(for: device))
                    }
                }
                .sheet(isPresented: $showingMixingMeets) {
                    if let device = selectedDevice, device.family == .t18 {
                        MixingMeetsView(viewModel: gallery.t18ViewModel(for: device))
                            .presentationDetents([.medium, .large])
                            .presentationBackgroundInteraction(.enabled(upThrough: .medium))
                            // The sheet's whole size (its content plus the
                            // bars and home-indicator band it sits under),
                            // live while it is dragged between heights.
                            .onGeometryChange(for: CGSize.self) { proxy in
                                CGSize(width: proxy.size.width + proxy.safeAreaInsets.leading + proxy.safeAreaInsets.trailing,
                                       height: proxy.size.height + proxy.safeAreaInsets.top + proxy.safeAreaInsets.bottom)
                            } action: { mixingSheetSize = $0 }
                            .onDisappear { mixingSheetSize = nil }
                    }
                }
                .sheet(isPresented: $showingNearbyLink) {
                    if let device = selectedDevice {
                        NearbyLinkView(session: nearbyLink, online: onlineLink, device: device, onLinkChange: setLink(on:port:peerName:))
                    }
                }
                // A connected Tama that gets deleted hands its connection to
                // the one on screen, or takes it along if it can't.
                .onChange(of: gallery.ownedDevices.map(\.id)) { _, ids in
                    if let linked = nearbyLink.device, !ids.contains(linked.id) {
                        if let selectedDevice { nearbyLink.pageShown(selectedDevice) }
                        if nearbyLink.device?.id == linked.id { nearbyLink.end() }
                    }
                    if let linked = onlineLink.device, !ids.contains(linked.id) {
                        if let selectedDevice { onlineLink.pageShown(selectedDevice) }
                        if onlineLink.device?.id == linked.id { onlineLink.end() }
                    }
                }
                .sheet(isPresented: $gallery.showingReorder) {
                    ReorderTamasView(gallery: gallery)
                }
                .sheet(isPresented: $showingSwitcher, onDismiss: {
                    gallery.returnLentPage()
                    if rearrangeAfterSwitcher {
                        rearrangeAfterSwitcher = false
                        gallery.showingReorder = true
                    }
                    if archivedAfterSwitcher {
                        archivedAfterSwitcher = false
                        showingArchived = true
                    }
                    if paywallAfterSwitcher {
                        paywallAfterSwitcher = false
                        showingPaywall = true
                    }
                    if addAfterSwitcher {
                        addAfterSwitcher = false
                        requestAddTama()
                    }
                }) {
                    DeviceSwitcherView(
                        devices: gallery.ownedDevices,
                        missing: SyncManager.shared.missingPets,
                        selectedID: gallery.selectedPage,
                        onPick: { device in
                            showingSwitcher = false
                            withAnimation { gallery.selectedPage = device.id }
                        },
                        onPickMissing: { missing in
                            showingSwitcher = false
                            withAnimation { gallery.selectedPage = missing.id }
                        },
                        onRearrange: {
                            rearrangeAfterSwitcher = true
                            showingSwitcher = false
                        },
                        onRefresh: { reason in
                            gallery.refreshDevices(reason, mayStopPage: mayStopPage)
                        },
                        archivedCount: gallery.archivedDevices.count,
                        onShowArchived: {
                            archivedAfterSwitcher = true
                            showingSwitcher = false
                        },
                        isPremium: purchases.isPremium,
                        onFillHearts: { gallery.fillEveryHeart(mayStopPage: mayStopPage) },
                        onPremium: {
                            paywallAfterSwitcher = true
                            showingSwitcher = false
                        },
                        allPaused: gallery.everyDevicePaused,
                        onPauseAll: { gallery.pauseAll() },
                        onResumeAll: { gallery.resumeAll() },
                        onAdd: {
                            addAfterSwitcher = true
                            showingSwitcher = false
                        },
                        onDelete: { device in
                            // The last one: the welcome screen takes over.
                            if gallery.ownedDevices.count == 1 { showingSwitcher = false }
                            gallery.removeDevice(device)
                        }
                    )
                }
                .confirmationDialog(
                    selectedDevice.map { String(localized: "Archive \($0.title)?") } ?? "",
                    isPresented: $showingArchiveConfirm,
                    titleVisibility: .visible
                ) {
                    Button("Archive") {
                        if let device = selectedDevice { withAnimation { gallery.archive(device) } }
                    }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("It will be paused and moved to Archived, so its time stops. You can restore it from Archived in the ⋯ menu.")
                }
                .confirmationDialog(
                    "Send a new shooting star?",
                    isPresented: $showingNewStarConfirm,
                    titleVisibility: .visible
                ) {
                    Button("Send a New Star", role: .destructive) {
                        selectedTomomix?.newStar()
                    }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Your current tomomix will be gone, and a new one starts from a falling star. A grown-up is kept in your album.")
                }
                .sheet(isPresented: $showingPaywall) {
                    PaywallView()
                }
                .alert(toast ?? "", isPresented: toastIsPresented) {
                    Button("OK") { toast = nil }
                }
                // Sync was turned off on another device (or this one removed there).
                .alert(SyncManager.shared.goneNotice ?? "", isPresented: Binding(
                    get: { SyncManager.shared.goneNotice != nil },
                    set: { if !$0 { SyncManager.shared.goneNotice = nil } })) {
                    Button("OK") { SyncManager.shared.goneNotice = nil }
                }
                .sheet(isPresented: $gallery.showingImport) {
                    NavigationStack {
                        FirmwareImportView(devices: DeviceCatalog.all(), onImported: { device, _ in
                            gallery.deviceImported(device)
                            gallery.showingImport = false
                        }, beforeReplace: { gallery.stopForReplace($0) },
                        syncedCopy: { gallery.syncedCopy(for: $0) },
                        target: gallery.importTarget)
                        .navigationTitle("Add a Device")
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) {
                                Button("Cancel") { gallery.showingImport = false }
                            }
                        }
                    }
                }
        }
    }

    /// Side by side once the pager is clearly wider than tall (over 1.05:1),
    /// stacked again once clearly taller (under 0.95:1); in between it
    /// keeps what it had, so a fold or rotation passing through square
    /// can't flip it back and forth. Judged on the pager's whole frame, not
    /// the area between the bars: a foldable's inner screen held upright is
    /// a little taller than wide, but its bars make that area almost
    /// square, which wrongly turned it side by side.
    private func updatePlayLayout(_ g: PagerGeometry) {
        pageArea = g.area
        windowBottom = g.windowBottom
        pagerWidth = g.size.width
        if #available(iOS 27.1, *) { sideButtons = g.oneSide > 40 }
        guard g.size.width > 0, g.size.height > 0 else { return }
        let ratio = g.size.width / g.size.height
        if !sideBySide, ratio > 1.05 { sideBySide = true }
        else if sideBySide, ratio < 0.95 { sideBySide = false }
    }

    /// The Mixing Meets browser's top edge, while it is open along the
    /// bottom of the screen at (nearly) full width. A sheet shown as a
    /// centered card (iPad, wide windows) leaves the page as it is.
    private var mixingBrowserTop: CGFloat? {
        guard let sheet = mixingSheetSize, sheet.height > 0, pagerWidth > 0,
              sheet.width >= pagerWidth * 0.85 else { return nil }
        return windowBottom - sheet.height
    }

    private func showNotifiedDevice() {
        guard let id = NotificationRouter.shared.take(), gallery.device(withID: id) != nil else { return }
        gallery.selectedPage = id
    }

    /// Split out of `galleryStack` — folding this back into one modifier
    /// chain (adding the paywall sheet to it did, briefly) is enough to
    /// push the type checker past "reasonable time"; two separate `some
    /// View` properties keep each chain's inference small.
    /// Every page: the devices here, then synced pets that need a ROM.
    private var pageCount: Int { gallery.ownedDevices.count + SyncManager.shared.missingPets.count }

    /// The page dots are drawn by hand from 5 pages up (with the grid
    /// button) and whenever there are faded "Needs ROM" pages (hollow dots
    /// for those): one dot per page either way, the same rule as Android.
    private var usesOwnDots: Bool {
        pageCount >= deviceSwitcherThreshold || (pageCount >= 2 && !SyncManager.shared.missingPets.isEmpty)
    }

    private var tabViewWithToolbar: some View {
        TabView(selection: Binding(
                // Not ownedDevices[0] — removing the last Tama can leave
                // this read running one more time (SwiftUI re-evaluates the
                // old galleryStack graph briefly while swapping to the
                // empty-state view), and an unconditional [0] subscript on
                // an empty array there was a real crash on-device, not just
                // in theory.
                get: { gallery.selectedPage ?? gallery.ownedDevices.first?.id ?? "" },
                set: { gallery.selectedPage = $0 }
            )) {
                ForEach(gallery.ownedDevices) { device in
                    pageView(for: device)
                        // Hold the empty space: fast-forward (not while
                        // Mixing Meets, a connection too, is open).
                        .background { if !showingMixingMeets { EmptySpaceHold(gallery: gallery, device: device) } }
                        // Its own Button Colors.
                        .environment(\.buttonColorDeviceID, device.id)
                        // While a synced pet is on another device.
                        .overlay { SyncPageOverlay(device: device) }
                        .tag(device.id)
                }
                // Synced pets whose ROM isn't on this device: faded pages.
                ForEach(SyncManager.shared.missingPets) { missing in
                    SyncMissingPetPage(missing: missing, onAddROM: { gallery.importROM(for: missing) },
                                       onAddHere: { gallery.addSyncedPetHere(missing) })
                        .tag(missing.id)
                }
            }
            // Wider than tall, each page goes side by side (PlayPageStack);
            // the dots stay at the bottom either way.
            .environment(\.playLayout, PlayLayoutInfo(sideBySide: sideBySide, area: pageArea, browserTop: mixingBrowserTop))
            // The pager's own frame, which nothing the layout mode changes
            // can move (the dots stay at the bottom in both modes and the
            // tab style never depends on the mode), so measuring it can't
            // feed back into the choice.
            .onGeometryChange(for: PagerGeometry.self) { proxy in
                PagerGeometry(
                    size: proxy.size,
                    windowBottom: proxy.frame(in: .global).maxY + proxy.safeAreaInsets.bottom,
                    // Already without the bars.
                    area: proxy.size,
                    oneSide: abs(proxy.safeAreaInsets.trailing - proxy.safeAreaInsets.leading)
                )
            } action: { updatePlayLayout($0) }
            // From 5 devices the dots are drawn by hand (below), with the
            // "All Devices" grid button after them; the system's are hidden.
            .tabViewStyle(.page(indexDisplayMode: usesOwnDots ? .never : .automatic))
            .indexViewStyle(.page(backgroundDisplayMode: .never))
            .scrollContentBackground(.hidden)
            // Swipe up: all devices at a glance (needs 2 or more).
            .gesture(SwipeUpGesture {
                if pageCount >= 2 { showingSwitcher = true }
            })
            .background {
                if let model = selectedTomomix {
                    // Tomomix: its own sky, edge to edge.
                    TomoAmbientSky(model: model)
                } else if let device = selectedDevice {
                    // Each device has its own theme; Ambient is one of
                    // them. LiveAmbientBackground is its own view on
                    // purpose: reading `lcdImage` right here made this
                    // whole gallery body — toolbar and the open ⋯ menu
                    // included — rebuild on every LCD frame change, which
                    // is what made the menu pulse and drop taps while the
                    // Tama was animating.
                    let viewModel = selectedViewModel
                    let t18ViewModel = selectedT18ViewModel
                    let mix = selectedMixViewModel, smart = selectedSmartViewModel, pix = selectedPixViewModel
                    DeviceThemeBackground(device: device) {
                        LiveAmbientBackground(viewModel: viewModel, t18ViewModel: t18ViewModel,
                                              mixViewModel: mix, smartViewModel: smart, pixViewModel: pix)
                    }
                    .id(device.id)
                }
            }
            // Shows while recording regardless of which page is visible —
            // the LCD it's floating over is whichever one is currently on
            // screen, which is always the one being recorded.
            .overlay(alignment: .bottom) {
                if usesOwnDots {
                    PageDotsWithSwitcher(
                        devices: gallery.ownedDevices,
                        missingIDs: SyncManager.shared.missingPets.map(\.id),
                        selectedID: gallery.selectedPage ?? gallery.ownedDevices.first?.id,
                        showsSwitcher: pageCount >= deviceSwitcherThreshold,
                        onOpenSwitcher: { showingSwitcher = true }
                    )
                    .padding(.bottom, 2)
                }
            }
            .overlay(alignment: .top) {
                if let recordingStartDate {
                    RecordingBadge(startDate: recordingStartDate)
                        .padding(.top, 8)
                        .allowsHitTesting(false)
                }
            }
            .navigationTitle("")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            // Attached once here, to the gallery's single NavigationStack,
            // rather than per-page in TamaPageView — see that view's doc
            // comment for why a per-page toolbar could show up twice.
            //
            // Plain ToolbarItems at standard placements, nothing hand-
            // drawn — this is what actually matches the system apps
            // (Calendar's own top/bottom bars collapse into the same kind
            // of trailing sidebar on an iPhone Duo that this does). Settings
            // and ⋯ are adjacent .topBarTrailing items, which iOS pairs
            // into one capsule on its own. Camera and the record toggle
            // are adjacent .bottomBar items for the same reason; a fixed
            // ToolbarSpacer (iOS 26's own API for this — unavailable
            // below that, where none of this capsule-pairing happens
            // regardless) breaks Time Sync into its own, separate capsule
            // rather than fusing all three together.
            .toolbar {
                if let viewModel = selectedViewModel {
                    topToolbarContent(viewModel: viewModel)
                    bottomToolbarContent(viewModel: viewModel)
                } else if let viewModel = selectedV1ViewModel {
                    v1ToolbarContent(viewModel: viewModel)
                } else if let model = selectedTomomix {
                    tomomixToolbarContent(model: model)
                } else if let device = selectedDevice, device.family == .t7 {
                    t7ToolbarContent(viewModel: gallery.t7ViewModel(for: device))
                } else if let viewModel = selectedT18ViewModel {
                    t18ToolbarContent(viewModel: viewModel)
                } else if let viewModel = selectedV3ViewModel {
                    v3ToolbarContent(viewModel: viewModel)
                } else if let viewModel = selectedMixViewModel {
                    mixToolbarContent(viewModel: viewModel)
                } else if let viewModel = selectedSmartViewModel {
                    smartToolbarContent(viewModel: viewModel)
                } else if let viewModel = selectedPixViewModel {
                    pixToolbarContent(viewModel: viewModel)
                } else if let viewModel = selectedJ2MEViewModel {
                    j2meToolbarContent(viewModel: viewModel)
                }
            }
    }
}

/// The only place the gallery reads the live LCD frame, so a frame change
/// re-renders just this backdrop and nothing else on the screen.
private struct LiveAmbientBackground: View {
    let viewModel: PlayViewModel?
    /// A Meets/On page's screen glows the same way.
    var t18ViewModel: T18PlayViewModel?
    /// And m!x, Smart and Pix.
    var mixViewModel: MixPlayViewModel?
    var smartViewModel: SmartPlayViewModel?
    var pixViewModel: PixPlayViewModel?

    var body: some View {
        BlurredLCDBackground(image: viewModel?.lcdImage ?? t18ViewModel?.screenImage ?? mixViewModel?.screenImage
                             ?? smartViewModel?.screenImage ?? pixViewModel?.screenImage)
    }
}

/// The tomomix's Ambient Background: the same sky as its window and
/// outdoors (time of day, or the starry night), filling the whole phone
/// screen, toned down for dark mode and lifted for light mode.
private struct TomoAmbientSky: View {
    let model: TomomixViewModel
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 15, paused: model.paused)) { timeline in
            let now = model.frozenAt ?? timeline.date
            let brain = model.brain
            // Night for the birth, the ending, and the light off.
            // The light switch doesn't change the time of day outside.
            let lit = brain.phase == .alive && !model.waitingForStar
            ZStack {
                TomoSky(simNow: model.simTime(at: now), lightsOn: lit)
                if scheme == .dark {
                    Color.black.opacity(0.45)
                } else {
                    // A screen blend lifts the dark parts and leaves light ones alone.
                    Color.white.opacity(0.5).blendMode(.screen)
                }
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
    }
}

/// A red blinking dot + live MM:SS, shown while recording. `Text(_:style:
/// .timer)` ticks on its own — no Timer/@State needed to keep the count
/// current.
private struct RecordingBadge: View {
    let startDate: Date
    @State private var dotVisible = true

    var body: some View {
        HStack(spacing: 6) {
            Circle()
                .fill(.red)
                .frame(width: 8, height: 8)
                .opacity(dotVisible ? 1 : 0.25)
                .onAppear {
                    withAnimation(.easeInOut(duration: 0.6).repeatForever(autoreverses: true)) {
                        dotVisible = false
                    }
                }
            Text(startDate, style: .timer)
                .font(.caption2.monospacedDigit())
                .foregroundStyle(.white)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 5)
        .background(.black.opacity(0.55), in: Capsule())
    }
}

#Preview {
    TamaGalleryView()
        .environment(PurchaseManager())
}

/// The pager's frame and the usable area inside its bars (updatePlayLayout).
private struct PagerGeometry: Equatable {
    var size: CGSize
    /// The window's bottom edge, in window points (the pager's own bottom
    /// plus the bars and home-indicator band below it).
    var windowBottom: CGFloat
    var area: CGSize
    /// How much more one side is inset than the other.
    var oneSide: CGFloat
}
