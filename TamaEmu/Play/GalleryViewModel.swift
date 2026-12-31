import Foundation
import Observation
import TamaCore
import UIKit

/// The handful of lifecycle calls GalleryViewModel needs to make without
/// caring which core backs a given device — everything else about
/// PlayViewModel/V1PlayViewModel stays concretely typed for their own
/// views to use.
@MainActor
private protocol EngineLifecycle: AnyObject {
    func resumeIfNeeded()
    func stopEngine()
    var engineIsLive: Bool { get }
}

extension PlayViewModel: EngineLifecycle {}
extension V1PlayViewModel: EngineLifecycle {}
extension T7PlayViewModel: EngineLifecycle {}
extension T18PlayViewModel: EngineLifecycle {}
extension V3PlayViewModel: EngineLifecycle {}
extension MixPlayViewModel: EngineLifecycle {}
extension SmartPlayViewModel: EngineLifecycle {}
extension PixPlayViewModel: EngineLifecycle {}
extension J2MEPlayViewModel: EngineLifecycle {}
extension TomomixViewModel: EngineLifecycle {}

/// Owns the set of owned Tamas and one cached view-model per device —
/// PlayViewModel for CTama devices, V1PlayViewModel for TamaLib ones.
/// Construction of either is cheap and side-effect free (see their own
/// doc comments) — only this class's appear/disappear hooks actually
/// start or stop a device's engine, so exactly one is ever live at a time
/// no matter how many are owned (two while two toys are connected with each
/// other on this phone, see LocalLink).
@MainActor
@Observable
final class GalleryViewModel {
    /// The one gallery. Shared (rather than owned by TamaGalleryView) so
    /// the Apple Watch remote can reach it when iOS wakes the app in the
    /// background, before or without any screen being built.
    static let shared = GalleryViewModel()

    /// The devices on the play pages, in gallery order. Archived ones are
    /// in `archivedDevices` instead.
    private(set) var ownedDevices: [TamaDevice]
    /// Put away by the player (Premium): paused, and off the pages, dots,
    /// widget picker and Watch until restored. Oldest archived first.
    private(set) var archivedDevices: [TamaDevice]
    var selectedPage: TamaDevice.ID?
    var showingImport = false {
        didSet { if !showingImport { importTarget = nil } }
    }
    /// The synced pet a faded "needs a ROM" page asked to import for: a
    /// matching ROM becomes that pet (same id, so its synced save follows).
    var importTarget: TamaDevice?

    /// Opens the import for a synced pet whose ROM isn't here yet.
    func importROM(for missing: SyncManager.MissingPet) {
        importTarget = missing.device
        showingImport = true
    }

    /// Which Tama a freshly imported ROM of `model` should become, when sync
    /// has one of that model this device doesn't have yet: the page's own
    /// target first, then the first synced one missing here.
    func syncedCopy(for model: TamaDevice) -> TamaDevice? {
        if let target = importTarget, target.modelID == model.modelID, device(withID: target.id) == nil {
            return target
        }
        return SyncManager.shared.missingPets.first { $0.device.modelID == model.modelID }?.device
    }
    var showingReorder = false

    private var viewModels: [TamaDevice.ID: PlayViewModel] = [:]
    private var v1ViewModels: [TamaDevice.ID: V1PlayViewModel] = [:]
    private var t7ViewModels: [TamaDevice.ID: T7PlayViewModel] = [:]
    private var t18ViewModels: [TamaDevice.ID: T18PlayViewModel] = [:]
    private var v3ViewModels: [TamaDevice.ID: V3PlayViewModel] = [:]
    private var mixViewModels: [TamaDevice.ID: MixPlayViewModel] = [:]
    private var smartViewModels: [TamaDevice.ID: SmartPlayViewModel] = [:]
    private var pixViewModels: [TamaDevice.ID: PixPlayViewModel] = [:]
    private var j2meViewModels: [TamaDevice.ID: J2MEPlayViewModel] = [:]
    /// There's only ever one tomomix.
    private var tomomix: TomomixViewModel?

    init() {
        // No pets yet: the welcome screen offers Tomomix or a ROM import.
        let all = Self.restoreOrder(of: ActiveDeviceLookup.allImported())
        let archivedIDs = ArchivedDevices.ids()
        ownedDevices = all.filter { !archivedIDs.contains($0.id) }
        archivedDevices = archivedIDs.compactMap { id in all.first { $0.id == id } }
        // Forget archived ids whose device is gone (deleted elsewhere).
        if archivedDevices.count != archivedIDs.count { ArchivedDevices.set(archivedDevices.map(\.id)) }
        selectedPage = ownedDevices.first?.id
        WidgetSharedState.publishOwnedDevices(ownedDevices)
        SyncManager.shared.gallery = self
        // Not when iOS launched the app in the background just to run a
        // BackgroundRefresh pass: a live engine (thread, audio) started
        // here would run unseen alongside that pass, and nothing would
        // ever stop it — scenePhase never "changes to" .background when
        // it starts out there. TamaGalleryView's scenePhase handler
        // starts this page as soon as the app actually comes forward.
        if let first = ownedDevices.first, UIApplication.shared.applicationState != .background {
            pageDidAppear(first)
        }
    }

    /// Restores the player's last saved gallery order (so the first Tama
    /// they added keeps leading the gallery across relaunches instead of
    /// resetting to catalog order every time). Any device with no saved
    /// position — the very first launch, or one imported before this
    /// ordering existed — falls back to catalog order, after the ones we
    /// do have a position for.
    private static func restoreOrder(of devices: [TamaDevice]) -> [TamaDevice] {
        var remaining = Dictionary(uniqueKeysWithValues: devices.map { ($0.id, $0) })
        var ordered = WidgetSharedState.ownedDeviceIDs().compactMap { remaining.removeValue(forKey: $0) }
        ordered.append(contentsOf: devices.filter { remaining[$0.id] != nil })
        return ordered
    }

    func viewModel(for device: TamaDevice) -> PlayViewModel {
        if let existing = viewModels[device.id] { return existing }
        let vm = PlayViewModel(device: device)
        viewModels[device.id] = vm
        return vm
    }

    func v1ViewModel(for device: TamaDevice) -> V1PlayViewModel {
        if let existing = v1ViewModels[device.id] { return existing }
        let vm = V1PlayViewModel(device: device)
        v1ViewModels[device.id] = vm
        return vm
    }

    func tomomixViewModel() -> TomomixViewModel {
        if let tomomix { return tomomix }
        let vm = TomomixViewModel()
        tomomix = vm
        return vm
    }

    /// Whether "Add Tomomix" should be offered (it isn't in the gallery).
    var canAddTomomix: Bool { !allDevices.contains { $0.family == .tomomix } }

    /// Every device on this phone, on the pages or archived.
    var allDevices: [TamaDevice] { ownedDevices + archivedDevices }

    /// Tamas that count toward the free tier's one-Tama limit: the
    /// built-in tomomix doesn't.
    var emulatedDeviceCount: Int { allDevices.filter { $0.family != .tomomix }.count }

    /// Adds the built-in pet: a new shooting star lands in its page.
    func addTomomix() {
        // An archived tomomix comes back instead of a second one.
        if let archived = archivedDevices.first(where: { $0.family == .tomomix }) {
            restore(archived)
            return
        }
        guard canAddTomomix else { return }
        TomomixStore.removedByPlayer = false
        let vm = TomomixViewModel()
        vm.save()
        tomomix = vm
        let device = DeviceCatalog.tomomix
        ownedDevices.append(device)
        selectedPage = device.id
        WidgetSharedState.publishOwnedDevices(ownedDevices)
    }

    func t7ViewModel(for device: TamaDevice) -> T7PlayViewModel {
        if let existing = t7ViewModels[device.id] { return existing }
        let vm = T7PlayViewModel(device: device)
        t7ViewModels[device.id] = vm
        return vm
    }

    func t18ViewModel(for device: TamaDevice) -> T18PlayViewModel {
        if let existing = t18ViewModels[device.id] { return existing }
        let vm = T18PlayViewModel(device: device)
        t18ViewModels[device.id] = vm
        return vm
    }

    func j2meViewModel(for device: TamaDevice) -> J2MEPlayViewModel {
        if let existing = j2meViewModels[device.id] { return existing }
        let vm = J2MEPlayViewModel(device: device)
        j2meViewModels[device.id] = vm
        return vm
    }

    func v3ViewModel(for device: TamaDevice) -> V3PlayViewModel {
        if let existing = v3ViewModels[device.id] { return existing }
        let vm = V3PlayViewModel(device: device)
        v3ViewModels[device.id] = vm
        return vm
    }

    func mixViewModel(for device: TamaDevice) -> MixPlayViewModel {
        if let existing = mixViewModels[device.id] { return existing }
        let vm = MixPlayViewModel(device: device)
        mixViewModels[device.id] = vm
        return vm
    }

    func smartViewModel(for device: TamaDevice) -> SmartPlayViewModel {
        if let existing = smartViewModels[device.id] { return existing }
        let vm = SmartPlayViewModel(device: device)
        smartViewModels[device.id] = vm
        return vm
    }

    func pixViewModel(for device: TamaDevice) -> PixPlayViewModel {
        if let existing = pixViewModels[device.id] { return existing }
        let vm = PixPlayViewModel(device: device)
        pixViewModels[device.id] = vm
        return vm
    }

    /// Already-cached view-model for a device, regardless of family — for
    /// the lifecycle calls below, which don't need to know which kind it
    /// is, and shouldn't create one on demand the way the typed accessors
    /// above do.
    private func cachedEngine(for id: TamaDevice.ID) -> EngineLifecycle? {
        if let vm = viewModels[id] { return vm }
        if let vm = v1ViewModels[id] { return vm }
        if let vm = t7ViewModels[id] { return vm }
        if let vm = t18ViewModels[id] { return vm }
        if let vm = v3ViewModels[id] { return vm }
        if let vm = mixViewModels[id] { return vm }
        if let vm = smartViewModels[id] { return vm }
        if let vm = pixViewModels[id] { return vm }
        if let vm = j2meViewModels[id] { return vm }
        return id == DeviceCatalog.tomomix.id ? tomomix : nil
    }

    /// The page on screen is still catching up on time away (its
    /// "Catching up…" spinner shows). TamaGalleryView keeps the phone's
    /// screen on meanwhile. Android: GalleryScreen keepScreenOn.
    var selectedPageIsCatchingUp: Bool {
        guard let id = selectedPage, let page = cachedEngine(for: id) as? WatchMirrorable else { return false }
        return page.watchIsLoading
    }

    /// Whichever kind of view-model backs this device, as far as the
    /// backup/restore screen is concerned.
    func backupHost(for device: TamaDevice) -> SaveBackupHost? {
        switch device.family {
        case .ctama: return viewModel(for: device)
        case .v1: return v1ViewModel(for: device)
        case .t7: return t7ViewModel(for: device)
        case .t18: return t18ViewModel(for: device)
        case .v3: return v3ViewModel(for: device)
        case .mix: return mixViewModel(for: device)
        case .smart: return smartViewModel(for: device)
        case .pix: return pixViewModel(for: device)
        case .j2me: return j2meViewModel(for: device)
        case .tomomix: return tomomixViewModel()
        }
    }

    func device(withID id: TamaDevice.ID) -> TamaDevice? {
        ownedDevices.first { $0.id == id }
    }

    /// Like `device(withID:)`, but archived devices count too.
    func anyDevice(withID id: TamaDevice.ID) -> TamaDevice? {
        allDevices.first { $0.id == id }
    }

    /// A page became the one on screen — bring its engine up if it isn't
    /// already (a no-op if it's already running, e.g. right after its own
    /// construction already started it).
    func pageDidAppear(_ device: TamaDevice) {
        // A synced pet another device holds is brought here first; the
        // page shows where it is meanwhile and starts it once it's here.
        guard SyncManager.shared.mayStart(device) else {
            SyncManager.log.info("not starting \(device.id, privacy: .public): sync says wait")
            return
        }
        // A page of neither connected toy: that connection ends.
        if !LocalLink.shared.has(device.id) { LocalLink.shared.stop() }
        // Opened: a call it made while away has been answered.
        if PetCalls.isHeard(device) { PetCalls.set(false, device) }
        let page = self.page(for: device)
        // Opened before "Fill Every Heart" got to it: this page does it.
        if HeartsFill.owes(device), !DevicePauseState.isPaused(device) {
            HeartsFill.set(false, device)
            fillHearts(on: device)
            HeartsFillStatus.shared.report(device, .filled)
        }
        page.resumeIfNeeded()
        startPartner(of: device)
        // The Apple Watch remote mirrors whichever page is on screen.
        WatchRemote.shared.show(page)
        // Game controllers play whichever page is on screen too.
        GamepadInput.shared.gallery = self
        GamepadInput.shared.show(page)
    }

    /// The page EmptySpaceHold fast-forwards.
    func mirrorablePage(for device: TamaDevice) -> any WatchMirrorable { page(for: device) }

    private func page(for device: TamaDevice) -> EngineLifecycle & WatchMirrorable {
        switch device.family {
        case .ctama: return viewModel(for: device)
        case .v1: return v1ViewModel(for: device)
        case .t7: return t7ViewModel(for: device)
        case .t18: return t18ViewModel(for: device)
        case .v3: return v3ViewModel(for: device)
        case .mix: return mixViewModel(for: device)
        case .smart: return smartViewModel(for: device)
        case .pix: return pixViewModel(for: device)
        case .j2me: return j2meViewModel(for: device)
        case .tomomix: return tomomixViewModel()
        }
    }

    /// A, B or C tapped on a home-screen widget (PressWidgetButtonIntent).
    /// If that Tama is already running on screen, it's just a press.
    /// Otherwise it is woken silently, pressed, given about a second to
    /// react, then saved and stopped like leaving the app; stopping also
    /// publishes the new picture for the widget. Never changes which page
    /// the app opens on.
    func pressFromWidget(_ id: TamaDevice.ID, button raw: Int) async {
        // -1: the refresh button. The Tama is woken, caught up and redrawn,
        // with nothing pressed. Like any widget tap it leaves the "left
        // alone for" timer as it is: that timer is about the whole app,
        // and refreshing one Tama isn't looking after all of them.
        let refreshOnly = raw == PressWidgetButtonIntent.refresh
        let button = InputController.Button(rawValue: raw)
        guard let device = device(withID: id),
              refreshOnly || button.map({ [.a, .b, .c].contains($0) }) == true else { return }
        // Another of the player's devices is playing this one.
        guard SyncManager.mayRunInBackground(id) else { return }

        // Tomomix has its own rules engine. It can answer synchronously,
        // even while a different toy is using an emulator core.
        if device.family == .tomomix {
            tomomixViewModel().handleWidgetAction(refreshOnly ? nil : button)
            return
        }
        let page = self.page(for: device)
        // Whether it's running, from the page itself: iOS can report the
        // app "active" during a background launch (seen with the watch),
        // so the app state can't tell us.
        let live = page.engineIsLive
        WidgetPressLog.add("press \(id): live=\(live) appState=\(UIApplication.shared.applicationState.rawValue)")
        // Another Tama is running for the open app or the watch: leave it
        // alone rather than run two at once (first-gen cores share state).
        if !live && ownedDevices.contains(where: { $0.id != id && cachedEngine(for: $0.id)?.engineIsLive == true }) { return }

        let task = UIApplication.shared.beginBackgroundTask(withName: "Widget button")
        defer { if task != .invalid { UIApplication.shared.endBackgroundTask(task) } }

        if !live {
            WatchRemote.silenced = true
            page.resumeIfNeeded()
            // Catching up on time away comes first; give it a few seconds.
            for _ in 0..<80 {
                try? await Task.sleep(for: .milliseconds(100))
                if page.engineIsLive && !page.watchIsLoading { break }
            }
            WidgetPressLog.add("woke: live=\(page.engineIsLive) loading=\(page.watchIsLoading)")
            guard page.engineIsLive else {
                page.stopEngine()
                WatchRemote.silenced = false
                return
            }
        }
        if let button, !refreshOnly {
            page.watchPress(button)
            try? await Task.sleep(for: .milliseconds(150))
            page.watchRelease(button)
            // Give the emulated toy time to animate its response.
            try? await Task.sleep(for: .milliseconds(900))
        } else {
            // A moment for the first fresh frame to be drawn.
            try? await Task.sleep(for: .milliseconds(300))
        }
        if !live {
            page.stopEngine()
            WatchRemote.silenced = false
            // The press may have changed when it calls next.
            if UIApplication.shared.applicationState != .active { NextCallAlerts.appLeft() }
        } else {
            // An already running page won't publish on stop after a widget press.
            switch device.family {
            case .v1: v1ViewModel(for: device).publishWidgetFrame()
            case .t7: t7ViewModel(for: device).publishWidgetFrame()
            case .v3: v3ViewModel(for: device).publishWidgetFrame()
            default: break
            }
        }
        WidgetPressLog.add("widget press finished")
    }

    /// The watch opened while the phone app is in the background: start
    /// the Tama the phone would be showing (see WatchRemote).
    func wakeForWatch() {
        guard let id = selectedPage, let device = device(withID: id) else { return }
        pageDidAppear(device)
    }

    /// A notification was tapped on the watch: show that Tama, on the
    /// phone and so on the watch. Swaps the pages here rather than leaving
    /// it to the gallery view, which may not update while the phone is
    /// locked. Only stops the old page: with nothing mirrored, the watch's
    /// message wakes the new selectedPage right after (WatchRemote.watchSpoke).
    /// If the view also reacts, its steps are harmless repeats.
    func showForWatch(_ id: TamaDevice.ID) {
        guard selectedPage != id, device(withID: id) != nil else { return }
        if let old = selectedPage, let oldDevice = device(withID: old) { pageDidDisappear(oldDevice) }
        selectedPage = id
    }

    /// The watch was swiped: the page after (1) or before (-1) this one.
    /// Stops at both ends, like the pages on the phone.
    func stepForWatch(_ step: Int) {
        // On a faded "needs a ROM" page (they come after the devices, and
        // the watch can't show them), back means the last device.
        let current = ownedDevices.firstIndex { $0.id == selectedPage } ?? ownedDevices.count
        let target = current + step.signum()
        guard ownedDevices.indices.contains(target) else { return }
        showForWatch(ownedDevices[target].id)
    }

    /// The watch closed and the phone app is still in the background.
    func sleepAfterWatch() {
        guard let id = selectedPage, let device = device(withID: id) else { return }
        pageDidDisappear(device)
    }

    /// A page stopped being the one on screen — stop its engine, saving
    /// and publishing its last frame, same as backgrounding today.
    func pageDidDisappear(_ device: TamaDevice) {
        guard let page = cachedEngine(for: device.id) else { return }
        if let mirrored = page as? WatchMirrorable {
            WatchRemote.shared.hide(mirrored)
            GamepadInput.shared.hide(mirrored)
        }
        if together.contains(device.id) {
            // On to the toy it is connected with: both play on.
            if let selectedPage, selectedPage != device.id, together.contains(selectedPage) { return }
            // The app was left: that toy stops too.
            LocalLink.shared.toysStop()
            for id in together where id != device.id { stopPartner(id) }
        }
        page.stopEngine()
        // Stopping saved it: the other devices get this copy.
        SyncManager.shared.petStopped(device)
    }

    // MARK: - Two toys at once (LocalLink)

    /// The two toys connected with each other on this phone, or none: both
    /// run while either's page is on screen.
    private(set) var together: Set<TamaDevice.ID> = []

    func playTogether(_ device: TamaDevice, with partner: TamaDevice) {
        together = [device.id, partner.id]
        startPartner(of: device)
    }

    /// Only the page on screen plays on.
    func playAlone() {
        let others = together.filter { $0 != selectedPage }
        together = []
        others.forEach(stopPartner)
    }

    /// The toy itself, for LocalLink. nil for the ones that never connect.
    func linkable(_ device: TamaDevice) -> (any LinkableToy)? { page(for: device) as? any LinkableToy }

    private func startPartner(of device: TamaDevice) {
        guard together.contains(device.id), let id = together.first(where: { $0 != device.id }),
              let partner = self.device(withID: id), SyncManager.mayRunInBackground(id) else { return }
        LocalLink.shared.toysStart()
        page(for: partner).resumeIfNeeded()
    }

    private func stopPartner(_ id: TamaDevice.ID) {
        guard let page = cachedEngine(for: id) else { return }
        let played = page.engineIsLive
        page.stopEngine()
        if played, let device = device(withID: id) { SyncManager.shared.petStopped(device) }
    }

    /// Sync is about to put another device's copy of this pet in place:
    /// stop it (saving this copy, which becomes a backup) and forget its
    /// view-model, so the page starts fresh from the synced files.
    func stopForSync(_ device: TamaDevice) {
        if let page = cachedEngine(for: device.id) as? WatchMirrorable {
            WatchRemote.shared.hide(page)
            GamepadInput.shared.hide(page)
        }
        stopForReplace(device)
        if device.family == .tomomix {
            tomomix?.stopEngine()
            tomomix = nil
        }
    }

    /// Saves the pet on screen without leaving it, for a first upload.
    func flushForSync(_ device: TamaDevice) {
        guard let page = cachedEngine(for: device.id), page.engineIsLive else { return }
        page.stopEngine()
        page.resumeIfNeeded()
    }

    /// Sync brought a tomomix this device didn't have.
    func addSyncedTomomix() {
        addTomomix()
    }

    /// A device was just imported — either brand new, or an existing
    /// owned device whose ROM/save was just replaced via the overwrite
    /// confirmation in FirmwareImportView. Either way the files on disk
    /// just changed, so any cached view-model for it must be discarded
    /// (after stopping its engine, in case it was live) rather than kept
    /// around holding stale in-memory state.
    func deviceImported(_ device: TamaDevice) {
        // Replacing the Tama that's on screen keeps the same page, so
        // selectedPage doesn't change and nothing else starts the fresh
        // view-model below: the page sat frozen on the old picture until
        // the app was reopened. Start it here in that case.
        let alreadyOnScreen = selectedPage == device.id
        cachedEngine(for: device.id)?.stopEngine()
        viewModels[device.id] = nil
        v1ViewModels[device.id] = nil
        t7ViewModels[device.id] = nil
        t18ViewModels[device.id] = nil
        v3ViewModels[device.id] = nil
        mixViewModels[device.id] = nil
        smartViewModels[device.id] = nil
        pixViewModels[device.id] = nil
        j2meViewModels[device.id] = nil
        // Importing over an archived device brings it back to the pages.
        if archivedDevices.contains(where: { $0.id == device.id }) {
            archivedDevices.removeAll { $0.id == device.id }
            ArchivedDevices.set(archivedDevices.map(\.id))
        }
        if !ownedDevices.contains(where: { $0.id == device.id }) {
            ownedDevices.append(device)
        }
        selectedPage = device.id
        WidgetSharedState.publishOwnedDevices(ownedDevices)
        if alreadyOnScreen { pageDidAppear(device) }
    }

    /// An owned Tama's firmware is about to be replaced: stop its engine
    /// (which saves it one last time) and forget its view-model, so nothing
    /// writes the old game back after the new files are in place.
    func stopForReplace(_ device: TamaDevice) {
        cachedEngine(for: device.id)?.stopEngine()
        viewModels[device.id] = nil
        v1ViewModels[device.id] = nil
        t7ViewModels[device.id] = nil
        t18ViewModels[device.id] = nil
        v3ViewModels[device.id] = nil
        mixViewModels[device.id] = nil
        smartViewModels[device.id] = nil
        pixViewModels[device.id] = nil
        j2meViewModels[device.id] = nil
    }

    /// A synced pet of a model this device already has a ROM for: copies
    /// that ROM over and adds the pet (its synced save comes over when its
    /// page opens), without picking a file.
    func addSyncedPetHere(_ missing: SyncManager.MissingPet) {
        guard let source = ActiveDeviceLookup.owned(of: missing.device).first else { return }
        let from = SavePaths(device: source).importedROMPath
        let to = SavePaths(device: missing.device).importedROMPath
        try? FileManager.default.createDirectory(at: to.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? FileManager.default.removeItem(at: to)
        guard (try? FileManager.default.copyItem(at: from, to: to)) != nil else { return }
        deviceImported(missing.device)
    }

    /// Sync keeps two of the same pet: this one becomes copy `number` of its
    /// model. Its files, settings and page move along; nothing is lost.
    func renumber(_ device: TamaDevice, toCopy number: Int) {
        let target = DeviceCatalog.copy(of: device, number: number)
        stopForSync(device)
        SavePaths(device: device).move(to: SavePaths(device: target))
        let moved = DeviceCatalog.copy(of: device, number: number)
        if let index = ownedDevices.firstIndex(where: { $0.id == device.id }) {
            ownedDevices[index] = moved
        }
        if let index = archivedDevices.firstIndex(where: { $0.id == device.id }) {
            archivedDevices[index] = moved
            ArchivedDevices.set(archivedDevices.map(\.id))
        }
        WidgetSharedState.publishOwnedDevices(ownedDevices)
        if selectedPage == device.id { selectedPage = moved.id }
    }

    /// The player gave this Tama a name of its own (nil or blank: back to
    /// its model's name). Keeps its page, engine and saves; only the name
    /// shown everywhere changes.
    func renameDevice(_ device: TamaDevice, to name: String?) {
        TamaNames.setName(name, for: device.id)
        let renamed = device.withTitle(name)
        if let index = ownedDevices.firstIndex(where: { $0.id == device.id }) {
            ownedDevices[index] = renamed
        }
        if let index = archivedDevices.firstIndex(where: { $0.id == device.id }) {
            archivedDevices[index] = renamed
        }
        viewModels[device.id]?.selectedDevice = renamed
        v1ViewModels[device.id]?.selectedDevice = renamed
        t7ViewModels[device.id]?.selectedDevice = renamed
        t18ViewModels[device.id]?.selectedDevice = renamed
        v3ViewModels[device.id]?.selectedDevice = renamed
        j2meViewModels[device.id]?.selectedDevice = renamed
        WidgetSharedState.publishTitle(of: renamed)
    }

    /// The player dragged a Tama to a new spot in the gallery — persist the
    /// new order so it survives relaunch and reaches the widget's picker.
    func moveDevices(fromOffsets offsets: IndexSet, toOffset destination: Int) {
        ownedDevices.move(fromOffsets: offsets, toOffset: destination)
        WidgetSharedState.publishOwnedDevices(ownedDevices)
    }

    /// Removes a Tama entirely: stop its engine, delete its save data, and
    /// drop it from the gallery.
    func removeDevice(_ device: TamaDevice) {
        // Catching up behind the Devices drawer: it mustn't save itself back.
        ForegroundCatchUp.forget(device)
        cachedEngine(for: device.id)?.stopEngine()
        switch device.family {
        case .ctama: PlayViewModel.removeDeviceData(device)
        case .v1: V1PlayViewModel.removeDeviceData(device)
        case .t7: T7PlayViewModel.removeDeviceData(device)
        case .t18: T18PlayViewModel.removeDeviceData(device)
        case .v3: V3PlayViewModel.removeDeviceData(device)
        case .mix: MixPlayViewModel.removeDeviceData(device)
        case .smart: SmartPlayViewModel.removeDeviceData(device)
        case .pix: PixPlayViewModel.removeDeviceData(device)
        case .j2me: J2MEPlayViewModel.removeDeviceData(device)
        case .tomomix:
            TomomixStore.remove()
            TomomixStore.removedByPlayer = true
            TomomixNotifications.cancel()
            tomomix = nil
        }
        viewModels[device.id] = nil
        v1ViewModels[device.id] = nil
        t7ViewModels[device.id] = nil
        t18ViewModels[device.id] = nil
        v3ViewModels[device.id] = nil
        mixViewModels[device.id] = nil
        smartViewModels[device.id] = nil
        pixViewModels[device.id] = nil
        j2meViewModels[device.id] = nil
        ownedDevices.removeAll { $0.id == device.id }
        if archivedDevices.contains(where: { $0.id == device.id }) {
            archivedDevices.removeAll { $0.id == device.id }
            ArchivedDevices.set(archivedDevices.map(\.id))
        }
        TamaNames.setName(nil, for: device.id)
        PetCalls.set(false, device)
        HeartsFill.set(false, device)
        WidgetSharedState.publishOwnedDevices(ownedDevices)
        if selectedPage == device.id {
            selectedPage = ownedDevices.first?.id
            if let newSelection = selectedPage, let newDevice = self.device(withID: newSelection) {
                pageDidAppear(newDevice)
            }
        }
    }

    // MARK: - Devices drawer refresh

    /// The page that stepped aside so the pets sharing its core could catch
    /// up (see refreshDevices); it comes back with returnLentPage.
    @ObservationIgnored private var lentPage: TamaDevice.ID?

    /// The Devices drawer opened, its refresh button was tapped, or it has
    /// been open another minute: catch every pet up and redraw its card. First-gen toys share one
    /// core, and so do Tama-Go/Friends, Meets/On and the rest of each
    /// family: when the page on screen is one of them and another needs it,
    /// it's saved and stopped for a moment, but not every minute (its sound
    /// would cut out): those wait for the button or the next opening.
    /// Android: Gallery.refreshDevices.
    func refreshDevices(_ reason: DeviceRefresh.Reason, mayStopPage: Bool) {
        let away = reason.minimumAway
        let current = selectedPage.flatMap { device(withID: $0) }
        var familyFree = false
        if let current {
            let page = self.page(for: current)
            if page.engineIsLive {
                publishPicture(of: current)
                if mayStopPage, reason != .timer, !page.watchIsLoading, canStepAside(current),
                   ForegroundCatchUp.anyoneDue(sharingWith: current, minimumAway: away) {
                    lentPage = current.id
                    page.stopEngine()
                    familyFree = true
                }
            } else {
                familyFree = !page.watchIsLoading
            }
        }
        ForegroundCatchUp.start(except: current, familyFree: familyFree, minimumAway: away, phoneGames: true) { [weak self] in
            self?.returnLentPage()
        }
        // The tomomix has no core to wait for: one step brings it up to now.
        if let tomo = ownedDevices.first(where: { $0.family == .tomomix }), tomo.id != current?.id,
           SyncManager.mayRunInBackground(tomo.id), !tomomixViewModel().paused,
           Date().timeIntervalSince(WidgetSharedState.lastUpdated(for: tomo) ?? .distantPast) > away {
            tomomixViewModel().handleWidgetAction(nil)
            DeviceRefresh.shared.pictureChanged()
        }
    }

    /// The pets sharing its core are done, or the drawer closed: the page
    /// that stepped aside plays on, if it's still the one on screen.
    func returnLentPage() {
        guard let id = lentPage else { return }
        lentPage = nil
        guard selectedPage == id, let device = device(withID: id),
              UIApplication.shared.applicationState != .background else { return }
        pageDidAppear(device)
    }

    /// Not a phone game (it would start over from its intro), a marriage
    /// under way, or a pet the Apple Watch is playing.
    private func canStepAside(_ device: TamaDevice) -> Bool {
        switch device.family {
        case .ctama, .j2me, .tomomix: return false
        case .t18 where t18ViewModel(for: device).marriage != nil: return false
        default: return !WatchRemote.shared.isServingWatch
        }
    }

    /// Saves the running page's screen as it is now, for its card.
    private func publishPicture(of device: TamaDevice) {
        switch device.family {
        case .ctama:
            if let image = viewModel(for: device).watchFrame() { WidgetSharedState.publish(image: image, device: device) }
        case .v1: v1ViewModel(for: device).publishWidgetFrame()
        case .t7: t7ViewModel(for: device).publishWidgetFrame()
        case .t18: t18ViewModel(for: device).publishWidgetFrame()
        case .v3: v3ViewModel(for: device).publishWidgetFrame()
        case .mix: mixViewModel(for: device).publishWidgetFrame()
        case .smart: smartViewModel(for: device).publishWidgetFrame()
        case .pix: pixViewModel(for: device).publishWidgetFrame()
        case .j2me: j2meViewModel(for: device).publishWidgetFrame()
        case .tomomix: tomomixViewModel().publishWidgetFrame()
        }
        DeviceRefresh.shared.pictureChanged()
    }

    // MARK: - Fill Every Heart (Premium)

    /// The drawer's button, once confirmed: see HeartsFill. Archived pets
    /// are left alone. Android: Gallery.fillEveryHeart.
    func fillEveryHeart(mayStopPage: Bool) {
        var filled = 0, skipped = 0
        var waiting: [TamaDevice] = []
        let current = selectedPage.flatMap { device(withID: $0) }
        /// The page on screen plays, or is about to: it fills its own.
        var playing: TamaDevice?
        for device in ownedDevices where HeartsFill.isFor(device) {
            if device.family == .tomomix {
                let done = SyncManager.mayRunInBackground(device.id) && tomomixViewModel().fillHearts()
                if done { filled += 1 } else { skipped += 1 }
                // Not on screen: the other devices get this copy.
                if done, !tomomixViewModel().engineIsLive { SyncManager.shared.petStopped(device) }
                continue
            }
            if device.id == current?.id {
                let page = self.page(for: device)
                if lentPage == device.id || page.engineIsLive || page.watchIsLoading {
                    playing = device
                    filled += 1
                    continue
                }
            }
            // Connected with the page's on this phone: it plays too.
            if together.contains(device.id), page(for: device).engineIsLive {
                fillHearts(on: device)
                filled += 1
                continue
            }
            if HeartsFill.canFill(device) { waiting.append(device) } else { skipped += 1 }
        }
        for device in waiting { HeartsFill.set(true, device) }

        // Pets sharing the page's core need it for a moment.
        var familyFree = false
        if let playing {
            let needed = ForegroundCatchUp.anyoneDue(sharingWith: playing, minimumAway: 60)
            let page = self.page(for: playing)
            if lentPage == nil, needed, mayStopPage, page.engineIsLive, !page.watchIsLoading, canStepAside(playing) {
                publishPicture(of: playing)
                lentPage = playing.id
                page.stopEngine()
            }
            if lentPage == playing.id {
                HeartsFill.set(true, playing) // when it plays on
                if needed { familyFree = true } else { returnLentPage() }
            } else {
                fillHearts(on: playing)
            }
        }
        HeartsFillStatus.shared.begin(filled: filled, skipped: skipped, waiting: waiting.map(\.id))
        ForegroundCatchUp.start(except: playing, familyFree: familyFree, phoneGames: true) { [weak self] in
            self?.returnLentPage()
        }
        DeviceRefresh.shared.pictureChanged()
    }

    /// The same as its ⋯ Fill Hearts; before it plays, as soon as it does.
    private func fillHearts(on device: TamaDevice) {
        switch device.family {
        case .ctama: viewModel(for: device).applyToEngine { $0.fillHearts() }
        case .v1: v1ViewModel(for: device).fillHearts()
        case .t7: t7ViewModel(for: device).fillHearts()
        case .t18: t18ViewModel(for: device).fillHearts()
        case .v3: v3ViewModel(for: device).fillHearts()
        case .mix: mixViewModel(for: device).fillHearts()
        case .smart: smartViewModel(for: device).fillHearts()
        case .pix: pixViewModel(for: device).fillHearts()
        case .j2me: j2meViewModel(for: device).fillHearts()
        case .tomomix: _ = tomomixViewModel().fillHearts()
        }
    }

    // MARK: - Archive (Premium)

    /// Puts a device away: pauses it (its clock stops, like Pause in ⋯),
    /// saves it, and moves it off the pages into Archived. Nothing on disk
    /// is deleted. Android: Gallery.archive.
    func archive(_ device: TamaDevice) {
        guard let index = ownedDevices.firstIndex(where: { $0.id == device.id }) else { return }
        HeartsFill.set(false, device)
        pause(device)
        pageDidDisappear(device)
        ownedDevices.remove(at: index)
        archivedDevices.append(device)
        ArchivedDevices.set(archivedDevices.map(\.id))
        WidgetSharedState.publishOwnedDevices(ownedDevices)
        if device.family == .tomomix { TomomixNotifications.cancel() }
        if selectedPage == device.id {
            // The page next to it takes its place (the one before, at the end).
            let next = ownedDevices.isEmpty ? nil : ownedDevices[min(index, ownedDevices.count - 1)]
            selectedPage = next?.id
            if let next { pageDidAppear(next) }
        }
    }

    /// Brings an archived device back, at the end of the pages and still
    /// paused: Resume in ⋯ (or a tap on its screen) starts its time again.
    func restore(_ device: TamaDevice) {
        guard archivedDevices.contains(where: { $0.id == device.id }) else { return }
        archivedDevices.removeAll { $0.id == device.id }
        ArchivedDevices.set(archivedDevices.map(\.id))
        ownedDevices.append(device)
        WidgetSharedState.publishOwnedDevices(ownedDevices)
        selectedPage = device.id
    }

    /// Sync setup: every pet here joins the group, so archived ones come
    /// back to the pages first (still paused).
    func restoreAllArchived() {
        guard !archivedDevices.isEmpty else { return }
        ownedDevices.append(contentsOf: archivedDevices)
        archivedDevices = []
        ArchivedDevices.set([])
        WidgetSharedState.publishOwnedDevices(ownedDevices)
    }

    // MARK: - Pause All / Resume All

    /// Every device on the pages that can be is paused: the drawer offers
    /// Resume All.
    var everyDevicePaused: Bool {
        ownedDevices.contains { isPaused($0) } && ownedDevices.allSatisfy { isPaused($0) || !canPause($0) }
    }

    /// Not while it's connected (LinkableToy.canTogglePause).
    private func canPause(_ device: TamaDevice) -> Bool { linkable(device)?.canTogglePause ?? true }

    private func isPaused(_ device: TamaDevice) -> Bool {
        device.family == .tomomix ? tomomixViewModel().paused : DevicePauseState.isPaused(device)
    }

    /// Devices drawer → Pause All: each one paused as its ⋯ Pause would.
    /// Archived ones are already paused; a connected one goes on. Android: Gallery.pauseAll.
    func pauseAll() {
        for device in ownedDevices where !isPaused(device) && canPause(device) { pause(device) }
    }

    /// Devices drawer → Resume All. The page on screen resumes as its ⋯
    /// Resume would, and so does the one it is connected with (LocalLink);
    /// the others only have their time start again, and start running when
    /// they're opened. Android: Gallery.resumeAll.
    func resumeAll() {
        for device in ownedDevices where isPaused(device) {
            if device.id == selectedPage || together.contains(device.id) || device.family == .tomomix {
                resumeOnScreen(device)
            } else {
                switch device.family {
                case .ctama: viewModel(for: device).resumeOffScreen()
                case .v1: v1ViewModel(for: device).resumeOffScreen()
                case .t7: t7ViewModel(for: device).resumeOffScreen()
                case .t18: t18ViewModel(for: device).resumeOffScreen()
                case .v3: v3ViewModel(for: device).resumeOffScreen()
                case .mix: mixViewModel(for: device).resumeOffScreen()
                case .smart: smartViewModel(for: device).resumeOffScreen()
                case .pix: pixViewModel(for: device).resumeOffScreen()
                case .j2me: j2meViewModel(for: device).resumeOffScreen()
                case .tomomix: break
                }
            }
        }
    }

    private func resumeOnScreen(_ device: TamaDevice) {
        switch device.family {
        case .ctama: let vm = viewModel(for: device); if vm.isPaused { vm.togglePause() }
        case .v1: let vm = v1ViewModel(for: device); if vm.isPaused { vm.togglePause() }
        case .t7: let vm = t7ViewModel(for: device); if vm.isPaused { vm.togglePause() }
        case .t18: let vm = t18ViewModel(for: device); if vm.isPaused { vm.togglePause() }
        case .v3: let vm = v3ViewModel(for: device); if vm.isPaused { vm.togglePause() }
        case .mix: let vm = mixViewModel(for: device); if vm.isPaused { vm.togglePause() }
        case .smart: let vm = smartViewModel(for: device); if vm.isPaused { vm.togglePause() }
        case .pix: let vm = pixViewModel(for: device); if vm.isPaused { vm.togglePause() }
        case .j2me: let vm = j2meViewModel(for: device); if vm.isPaused { vm.togglePause() }
        case .tomomix: let vm = tomomixViewModel(); if vm.paused { vm.togglePause() }
        }
    }

    /// Pauses a device the same way its ⋯ Pause does (which also saves it).
    private func pause(_ device: TamaDevice) {
        switch device.family {
        case .ctama: let vm = viewModel(for: device); if !vm.isPaused { vm.togglePause() }
        case .v1: let vm = v1ViewModel(for: device); if !vm.isPaused { vm.togglePause() }
        case .t7: let vm = t7ViewModel(for: device); if !vm.isPaused { vm.togglePause() }
        case .t18: let vm = t18ViewModel(for: device); if !vm.isPaused { vm.togglePause() }
        case .v3: let vm = v3ViewModel(for: device); if !vm.isPaused { vm.togglePause() }
        case .mix: let vm = mixViewModel(for: device); if !vm.isPaused { vm.togglePause() }
        case .smart: let vm = smartViewModel(for: device); if !vm.isPaused { vm.togglePause() }
        case .pix: let vm = pixViewModel(for: device); if !vm.isPaused { vm.togglePause() }
        case .j2me: let vm = j2meViewModel(for: device); if !vm.isPaused { vm.togglePause() }
        case .tomomix: let vm = tomomixViewModel(); if !vm.paused { vm.togglePause() }
        }
    }
}
