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
/// no matter how many are owned.
@MainActor
@Observable
final class GalleryViewModel {
    /// The one gallery. Shared (rather than owned by TamaGalleryView) so
    /// the Apple Watch remote can reach it when iOS wakes the app in the
    /// background, before or without any screen being built.
    static let shared = GalleryViewModel()

    private(set) var ownedDevices: [TamaDevice]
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
        ownedDevices = Self.restoreOrder(of: ActiveDeviceLookup.allImported())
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
    var canAddTomomix: Bool { !ownedDevices.contains { $0.family == .tomomix } }

    /// Tamas that count toward the free tier's one-Tama limit: the
    /// built-in tomomix doesn't.
    var emulatedDeviceCount: Int { ownedDevices.filter { $0.family != .tomomix }.count }

    /// Adds the built-in pet: a new shooting star lands in its page.
    func addTomomix() {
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
        let page = self.page(for: device)
        page.resumeIfNeeded()
        // The Apple Watch remote mirrors whichever page is on screen.
        WatchRemote.shared.show(page)
        // Game controllers play whichever page is on screen too.
        GamepadInput.shared.gallery = self
        GamepadInput.shared.show(page)
    }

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
        }
        WidgetPressLog.add("pressed and stopped")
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
        page.stopEngine()
        // Stopping saved it: the other devices get this copy.
        SyncManager.shared.petStopped(device)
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
        j2meViewModels[device.id] = nil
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
        j2meViewModels[device.id] = nil
        ownedDevices.removeAll { $0.id == device.id }
        TamaNames.setName(nil, for: device.id)
        WidgetSharedState.publishOwnedDevices(ownedDevices)
        if selectedPage == device.id {
            selectedPage = ownedDevices.first?.id
            if let newSelection = selectedPage, let newDevice = self.device(withID: newSelection) {
                pageDidAppear(newDevice)
            }
        }
    }
}
