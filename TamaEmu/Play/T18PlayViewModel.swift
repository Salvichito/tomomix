import AVFoundation
import Compression
import CT18Emu
import CoreGraphics
import Foundation
import Observation
import SwiftUI
import TamaCore

/// Owns one Tamagotchi Meets / On (T18Emu) Tama's engine lifecycle. Same
/// shape as T7PlayViewModel (one per owned device, cached by
/// GalleryViewModel, construction cheap and side-effect free), with this
/// family's two save files: the game's own flash save and the session.
@MainActor
@Observable
final class T18PlayViewModel: SaveBackupHost {
    var selectedDevice: TamaDevice
    private(set) var screenState: T18ScreenState = .blank
    /// The screen as an image, rebuilt once per new picture.
    private(set) var screenImage: CGImage?
    /// The screen's most vivid color, for the Ambient theme's glow.
    private(set) var glowColor: Color = .white
    private(set) var errorMessage: String?
    private(set) var isLoading = false {
        didSet { if !isLoading { catchUpPercent = nil } }
    }
    /// How far the catch-up has come, 0-99, shown under "Catching up…"
    /// once a pass hasn't finished it; nil otherwise.
    private(set) var catchUpPercent: Int?
    private(set) var isPaused: Bool
    private(set) var isFastForwarding = false
    private var hasShownFrame = false
    /// Live translation (one tap, see PlayViewModel.translateNow).
    private(set) var translatedText: String?
    private(set) var translationID: UUID?
    private(set) var isTranslating = false
    private(set) var translationIsError = false

    @ObservationIgnored private var lastWidgetFrame = Date.distantPast
    private var engine: T18EmulatorEngine?
    /// Running right now (GalleryViewModel.pressFromWidget).
    var engineIsLive: Bool { engine != nil }
    /// PetStats in one number; unreadable while it isn't running.
    var petStats: Int32 { engine?.petStats.latest ?? PetStats.unreadable }
    /// A MyMeets-style marriage in progress (MarriageView, banner on the page).
    private(set) var marriage: MarriageStatus?
    @ObservationIgnored fileprivate var lastMarriageSpec: ios_t18_mm_spec?
    /// Who this Tama is connected to (NearbyLinkSession / OnlineLinkSession),
    /// for the badge on its page; nil when not connected.
    private(set) var linkPeerName: String?
    /// Kept here, not only on the engine: the engine is rebuilt every time
    /// the page comes back, and the connection should survive that.
    private var linkPort: LinkPort?
    /// Not heard: another toy it is connected with is on screen (LocalLink).
    var isQuiet = false { didSet { engine?.isQuiet = isQuiet } }
    /// The last video frame drawn, reused while the screen hasn't changed.
    @ObservationIgnored private var recordingFrameCache: (state: T18ScreenState, image: CGImage)?
    private var startGeneration = 0
    private var loadCancel: CancelFlag?
    private var holdsGate = false
    /// See T7PlayViewModel.liveStartCaughtUpTo.
    private var liveStartCaughtUpTo: Date?
    /// The saved moment this run went on from without a gap; nil if it
    /// didn't (NextCallAlerts).
    private var liveStartSavedAt: Date?

    private nonisolated static let catchUpWallClockBudget: TimeInterval = 2.0

    init(device: TamaDevice) {
        selectedDevice = device
        isPaused = DevicePauseState.isPaused(device)
    }

    static func removeDeviceData(_ device: TamaDevice) {
        SavePaths(device: device).deleteAll()
        DevicePauseState.clear(device)
    }

    func resumeIfNeeded() {
        guard engine == nil, !isLoading else { return }
        guard !isPaused else {
            showSavedScreenIfNeeded()
            return
        }
        startEngine()
    }

    /// Tapping the screen, or Pause/Resume in the ⋯ menu.
    /// "Resume All" in the Devices drawer, for a page that isn't on screen:
    /// unpaused the way togglePause() unpauses (the paused stretch is
    /// skipped), without starting its engine, which its page starts when
    /// it's opened. Android: Gallery.resumeAll.
    func resumeOffScreen() {
        guard isPaused, engine == nil else { return }
        if !isLoading { SavePaths(device: selectedDevice).skipPause() }
        isPaused = false
        DevicePauseState.setPaused(false, for: selectedDevice)
    }

    func togglePause() {
        isPaused.toggle()
        DevicePauseState.setPaused(isPaused, for: selectedDevice)
        // Still catching up: see PlayViewModel.togglePause().
        if isLoading, loadCancel != nil, engine == nil { return }
        if isPaused {
            stopEngine()
        } else {
            // Nothing is owed for the time paused, and the clock stays
            // where it was (Sync Clock to Now is the manual catch-up).
            startEngine(skippingPause: true)
        }
    }

    /// ⋯ "Set Points…". Applied between frames; while paused, kept until
    /// play resumes.
    /// Plugs this Tama's infrared into a connection (Nearby / Game
    /// Center), or unplugs it (nil). Same as V3PlayViewModel.setLink.
    func setLink(port: LinkPort?, peerName: String?) {
        linkPort = port
        linkPeerName = peerName
        engine?.setLinkPort(port)
    }

    /// Settings → Speed changed: on the running game at once (each start
    /// also sets it, see startEngine).
    func applySpeed() {
        engine?.setClockSpeed(AppSettings.speedMultiplier(for: selectedDevice))
    }

    func setPoints(_ value: Int) {
        if let engine {
            engine.setPoints(value)
        } else {
            pointsAwaitingEngine = value
        }
    }
    private var pointsAwaitingEngine: Int?

    /// ⋯ "Fill Hearts". Same timing as setPoints.
    func fillHearts() {
        if let engine { engine.fillHearts() } else { heartsAwaitEngine = true }
    }
    private var heartsAwaitEngine = false

    /// Live translation: reads the whole screen as it is right now and
    /// translates it once (same engines and Settings as the color models;
    /// the whole 128x128 picture is sent, there are no icon strips to cut).
    @available(iOS 27.0, *)
    func translateNow() {
        guard !isTranslating, let image = screenImage else { return }
        isTranslating = true
        let picture: ScreenPicture = selectedDevice.isSome ? .colorWholeKorean : .colorWhole
        let cloudAPIKey = AppSettings.liveTranslationUsesCloud ? KeychainStore.read() : nil
        // Detached: the model call runs on the calling thread (see
        // PlayViewModel.runTranslation).
        Task.detached { [weak self] in
            let text: String?
            let isError: Bool
            if let cloudAPIKey, !cloudAPIKey.isEmpty {
                switch await CloudTranslator.translate(image, apiKey: cloudAPIKey, picture: picture) {
                case .success(let translated): text = translated; isError = false
                case .failure(let error): text = error.message; isError = true
                }
            } else {
                text = await ScreenTranslator.translate(image, picture: picture)
                isError = false
            }
            guard let self else { return }
            await MainActor.run {
                self.isTranslating = false
                self.translatedText = text
                self.translationIsError = isError
                self.translationID = text != nil ? UUID() : nil
            }
        }
    }

    func dismissTranslation() {
        translatedText = nil
        translationID = nil
    }

    /// Settings → Your Name. Same timing as setPoints.
    func setOwnerName(_ bytes: [UInt8]) {
        if let engine {
            engine.setOwnerName(bytes)
        } else {
            nameAwaitingEngine = bytes
        }
    }
    private var nameAwaitingEngine: [UInt8]?

    /// ⋯ "Sync Clock to Now": the toy's clock jumps to the real time and
    /// nothing ages in between.
    func syncClockToNow() {
        guard engine != nil, !isPaused else { return }
        stopEngine()
        startEngine(discardingGap: true, syncClock: true)
    }

    func beginFastForward() {
        guard !isPaused, !isFastForwarding, let engine else { return }
        isFastForwarding = true
        engine.setFastForward(true)
    }

    func endFastForward() {
        guard isFastForwarding else { return }
        isFastForwarding = false
        engine?.setFastForward(false)
    }

    private func show(_ state: T18ScreenState) {
        guard state != screenState || screenImage == nil else { return }
        screenState = state
        screenImage = state.makeImage()
        glowColor = screenImage?.vividGlowColor() ?? .white
        hasShownFrame = true
    }

    private func showSavedScreenIfNeeded() {
        guard !hasShownFrame else { return }
        hasShownFrame = true
        let paths = SavePaths(device: selectedDevice)
        let gate = EngineGate.gate(for: selectedDevice)
        Task.detached(priority: .userInitiated) { [weak self] in
            guard gate.acquire(timeout: 15) else { return }
            var screen: T18ScreenState?
            if let romData = try? Data(contentsOf: paths.importedROMPath),
               let state = try? Data(contentsOf: paths.t18StatePath) {
                let flash = try? Data(contentsOf: paths.t18FlashPath)
                screen = CoreCopy.run(gate.copy) { T18EmulatorEngine.peekScreen(romData: romData, flashData: flash, state: state) }
            }
            gate.release()
            guard let screen, let self else { return }
            await MainActor.run {
                guard self.isPaused, self.engine == nil else { return }
                self.show(screen)
                self.publishWidgetFrame()
            }
        }
    }

    /// Stops the engine and saves both files (stop() joins the stepping
    /// thread first, so the core is quiet while it's read).
    func stopEngine() {
        startGeneration += 1
        loadCancel?.cancel()
        loadCancel = nil
        isLoading = false
        isFastForwarding = false
        guard let engine else { return }
        engine.stop()
        AutoSave.finish()
        publishWidgetFrame()
        let paths = SavePaths(device: selectedDevice)
        try? paths.ensureDirectoriesExist()
        // Flash first: it's the game's own save, the part that matters most.
        if let flash = engine.saveFlash() {
            try? flash.write(to: paths.t18FlashPath, options: .atomic)
        }
        if let state = engine.saveState(),
           (try? state.write(to: paths.t18StatePath, options: .atomic)) != nil {
            let now = Date()
            let caughtUpTo = liveStartCaughtUpTo?.addingTimeInterval(engine.liveSecondsAdvanced) ?? now
            let savedAt = min(caughtUpTo, now.addingTimeInterval(engine.fastForwardExtraSeconds))
            paths.lastSavedAt = savedAt
            if let from = liveStartSavedAt, !CoreCopy.run(engine.copy, { ios_t18_touched() }) {
                NextCallAlerts.visited(selectedDevice, from: from, to: savedAt)
            }
        }
        engine.release()
        paths.makeBackup(reason: .automatic)
        self.engine = nil
        if holdsGate {
            holdsGate = false
            EngineGate.gate(for: selectedDevice).release()
        }
    }

    // MARK: - Export / import

    func prepareExportURL() -> URL? {
        let wasRunning = engine != nil
        if wasRunning { stopEngine() }
        defer { if wasRunning { startEngine() } }
        let paths = SavePaths(device: selectedDevice)
        guard let flash = try? Data(contentsOf: paths.t18FlashPath) else { return nil }
        let state = try? Data(contentsOf: paths.t18StatePath)
        let file = T18SaveFile.encode(deviceID: selectedDevice.modelID, flash: flash, state: state)

        let fm = FileManager.default
        let folder = fm.temporaryDirectory.appendingPathComponent("SaveExport", isDirectory: true)
        try? fm.removeItem(at: folder)
        let stamp = Date().formatted(.iso8601.year().month().day().dateSeparator(.dash))
        let name = "\(selectedDevice.title) \(stamp)".replacingOccurrences(of: "/", with: "-")
        let url = folder.appendingPathComponent(name).appendingPathExtension(T18SaveFile.fileExtension)
        do {
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            try file.write(to: url, options: .atomic)
            return url
        } catch {
            return nil
        }
    }

    func importSave(from url: URL) throws {
        let accessing = url.startAccessingSecurityScopedResource()
        defer { if accessing { url.stopAccessingSecurityScopedResource() } }
        let save = try T18SaveFile.decode(try Data(contentsOf: url))
        guard DeviceCatalog.parse(save.deviceID).modelID == selectedDevice.modelID else {
            let from = DeviceCatalog.find(name: save.deviceID)?.modelTitle ?? String(localized: "another device")
            throw T18SaveFile.Failure(String(localized: "This save is from \(from), not \(selectedDevice.title)."))
        }
        stopEngine()
        unpauseQuietly()
        defer { startEngine() }
        let paths = SavePaths(device: selectedDevice)
        try paths.ensureDirectoriesExist()
        paths.makeBackup(reason: .beforeImport)
        try save.flash.write(to: paths.t18FlashPath, options: .atomic)
        if let state = save.state {
            try state.write(to: paths.t18StatePath, options: .atomic)
        } else {
            try? FileManager.default.removeItem(at: paths.t18StatePath)
        }
        paths.markSyncedNow()
    }

    func backupNow() {
        guard engine != nil else {
            SavePaths(device: selectedDevice).makeBackup(reason: .manual)
            return
        }
        stopEngine()
        SavePaths(device: selectedDevice).makeBackup(reason: .manual)
        startEngine()
    }

    func restoreBackup(_ backup: SaveBackup) throws {
        stopEngine()
        try SavePaths(device: selectedDevice).restore(backup)
        unpauseQuietly()
        startEngine()
    }

    /// Restart: like taking the toy's battery out. The game's flash save is
    /// kept and the session dropped, so it boots to CONTINUE / RESET ALL.
    /// Backed up first, so Backups can undo it.
    func restartTama() {
        stopEngine()
        let paths = SavePaths(device: selectedDevice)
        paths.makeBackup(reason: .beforeRestart)
        try? FileManager.default.removeItem(at: paths.t18StatePath)
        unpauseQuietly()
        startEngine(discardingGap: true)
    }

    private func unpauseQuietly() {
        guard isPaused else { return }
        isPaused = false
        DevicePauseState.setPaused(false, for: selectedDevice)
    }

    // MARK: - Widget, screenshot

    func publishWidgetFrame() {
        lastWidgetFrame = Date()
        guard hasShownFrame, let image = screenImage else { return }
        PetCalls.set(screenState.attention, selectedDevice)
        WidgetSharedState.publish(image: image, device: selectedDevice)
    }

    private func publishWidgetFrameIfDue() {
        if Date().timeIntervalSince(lastWidgetFrame) > TomomixViewModel.widgetFrameInterval { publishWidgetFrame() }
    }

    /// Same render as the color Tamas' screenshot button.
    func screenshot() -> CGImage? { renderLCDSnapshot(image: screenImage, side: 512) }

    func pressButton(_ button: InputController.Button) {
        engine?.input.press(button)
    }

    func releaseButton(_ button: InputController.Button) {
        engine?.input.release(button)
    }

    private func startEngine(discardingGap: Bool = false, skippingPause: Bool = false, syncClock: Bool = false) {
        let device = selectedDevice
        let paths = SavePaths(device: device)
        guard let romData = try? Data(contentsOf: paths.importedROMPath) else {
            errorMessage = String(localized: "Couldn't read this device's firmware.")
            return
        }
        startGeneration += 1
        let generation = startGeneration
        let cancel = CancelFlag()
        loadCancel = cancel
        let gate = EngineGate.gate(for: device)
        NotificationScheduler.requestAuthorizationIfNeeded()
        isLoading = true

        Task.detached(priority: .userInitiated) { [weak self] in
            let holdsGate = gate.acquire(timeout: 15)
            @Sendable func releaseGate() { if holdsGate { gate.release() } }
            guard !cancel.isCancelled else { releaseGate(); return }

            if discardingGap { paths.markSyncedNow() } else if skippingPause { paths.skipPause() }

            var state = try? Data(contentsOf: paths.t18StatePath)
            var flash = try? Data(contentsOf: paths.t18FlashPath)
            var caughtUpTo = CatchUpLimit.start(paths.lastSavedAt ?? Date(), for: device)
            let catchUpFrom = caughtUpTo
            var madeProgress = false
            if let loaded = state {
                var current = loaded
                while !cancel.isCancelled {
                    let owed = Date().timeIntervalSince(caughtUpTo)
                    guard owed > 0.5 else { break }
                    let result = CoreCopy.run(gate.copy) { T18EmulatorEngine.catchUp(
                        romData: romData,
                        flashData: flash,
                        from: current,
                        backlogSeconds: owed,
                        wallClockBudget: Self.catchUpWallClockBudget,
                        shouldAbort: { cancel.isCancelled }
                    ) }
                    guard result.advancedSeconds > 0 else { break }
                    current = result.state
                    flash = result.flash
                    caughtUpTo = caughtUpTo.addingTimeInterval(result.advancedSeconds)
                    madeProgress = true
                    // Short passes, so the percent under "Catching up…" moves.
                    guard let vm = self else { continue }
                    let percent = CatchUpLimit.percent(from: catchUpFrom, reached: caughtUpTo)
                    await MainActor.run { if vm.startGeneration == generation { vm.catchUpPercent = percent } }
                }
                state = current
            }

            func persistProgress() {
                guard madeProgress, let state else { return }
                if let flash { try? flash.write(to: paths.t18FlashPath, options: .atomic) }
                if (try? state.write(to: paths.t18StatePath, options: .atomic)) != nil {
                    paths.lastSavedAt = caughtUpTo
                    NextCallAlerts.advanced(device, from: catchUpFrom, to: caughtUpTo)
                }
                ForegroundCatchUp.clearIfDeleted(device)
            }

            guard !cancel.isCancelled, let self else {
                persistProgress()
                releaseGate()
                return
            }
            persistProgress()
            let stateToLoad = state
            let flashToLoad = flash
            let stateCaughtUpTo = caughtUpTo
            let didCatchUp = madeProgress
            await MainActor.run {
                guard self.startGeneration == generation else { releaseGate(); return }
                // Paused while it caught up: it goes no further, and shows
                // the screen it got to.
                guard !self.isPaused else {
                    releaseGate()
                    self.errorMessage = nil
                    self.isLoading = false
                    self.hasShownFrame = false
                    self.showSavedScreenIfNeeded()
                    return
                }
                let newEngine = T18EmulatorEngine(copy: gate.copy, onFrame: { [weak self] state in
                    self?.show(state)
                    self?.publishWidgetFrameIfDue()
                }, onCallDetected: {
                    NotificationScheduler.fireCallingNotification(device: device)
                })
                newEngine.onMarriage = { [weak self] state, progress, error in
                    self?.marriageChanged(state: state, progress: progress, error: error)
                }
                newEngine.onWebBLE = { event in
                    MainActor.assumeIsolated { MixingMeetsBrowser.shared.handle(event) }
                }
                let stillBehind = Date().timeIntervalSince(stateCaughtUpTo) > 0.5
                let livedUpTo = (stateToLoad == nil || (stillBehind && !didCatchUp)) ? Date() : stateCaughtUpTo
                self.liveStartCaughtUpTo = livedUpTo
                self.liveStartSavedAt = stateToLoad != nil && livedUpTo == stateCaughtUpTo ? livedUpTo : nil
                newEngine.autoSaveTo = (SavePaths(device: device), livedUpTo)
                guard newEngine.start(
                    romData: romData, flashData: flashToLoad, stateData: stateToLoad,
                    // A cold boot starts at Global Clock's time too.
                    setClockTo: GlobalClock.clockTime(for: device, syncingNow: syncClock)
                        ?? (stateToLoad == nil ? GlobalClock.now(for: device) : nil)
                ) else {
                    releaseGate()
                    self.errorMessage = String(localized: "Couldn't start this device's emulator core.")
                    self.isLoading = false
                    return
                }
                self.holdsGate = holdsGate
                self.errorMessage = nil
                self.isLoading = false
                if let name = self.nameAwaitingEngine {
                    newEngine.setOwnerName(name)
                    self.nameAwaitingEngine = nil
                }
                if let points = self.pointsAwaitingEngine {
                    newEngine.setPoints(points)
                    self.pointsAwaitingEngine = nil
                }
                if self.heartsAwaitEngine {
                    newEngine.fillHearts()
                    self.heartsAwaitEngine = false
                }
                newEngine.setLinkPort(self.linkPort)
                newEngine.isQuiet = self.isQuiet
                // Settings → Speed. The core doesn't keep it in its save, so
                // every start (load, resume, restored backup) sets it again.
                newEngine.setClockSpeed(AppSettings.speedMultiplier(for: self.selectedDevice))
                self.engine = newEngine
            }
        }
    }
}

/// The one-file export format for a Meets/On save: the game's flash save
/// plus, optionally, the session. Layout (little-endian):
///   "TAMAT18S", version (1 byte), device id length (1 byte) + UTF-8 id,
///   flash length (4 bytes) + bytes, state length (4 bytes, 0 = none) + bytes.
enum T18SaveFile {
    static let fileExtension = "t18save"
    private static let magic = Array("TAMAT18S".utf8)
    private static let version: UInt8 = 1

    struct Contents {
        var deviceID: String
        var flash: Data
        var state: Data?
    }

    struct Failure: LocalizedError {
        let message: String
        init(_ message: String) { self.message = message }
        var errorDescription: String? { message }
    }

    static func encode(deviceID: String, flash: Data, state: Data?) -> Data {
        var out = Data(magic)
        out.append(version)
        let id = Data(deviceID.utf8.prefix(255))
        out.append(UInt8(id.count))
        out.append(id)
        func appendLength(_ n: Int) {
            var v = UInt32(n).littleEndian
            out.append(Data(bytes: &v, count: 4))
        }
        appendLength(flash.count)
        out.append(flash)
        appendLength(state?.count ?? 0)
        if let state { out.append(state) }
        return out
    }

    static func decode(_ data: Data) throws -> Contents {
        let bytes = [UInt8](data)
        let notASave = Failure(String(localized: "This isn't a Tamagotchi Meets or On save file."))
        var i = 0
        func take(_ n: Int) throws -> ArraySlice<UInt8> {
            guard n >= 0, i + n <= bytes.count else { throw notASave }
            defer { i += n }
            return bytes[i..<(i + n)]
        }
        func length() throws -> Int {
            let b = try take(4)
            return b.reversed().reduce(0) { $0 << 8 | Int($1) }
        }
        guard Array(try take(magic.count)) == magic else { throw notASave }
        guard try take(1).first == version else {
            throw Failure(String(localized: "This save was made by a newer version of the app."))
        }
        let idLength = Int(try take(1).first!)
        guard let deviceID = String(bytes: try take(idLength), encoding: .utf8) else { throw notASave }
        let flash = Data(try take(try length()))
        guard !flash.isEmpty else { throw notASave }
        let stateLength = try length()
        let state = stateLength > 0 ? Data(try take(stateLength)) : nil
        return Contents(deviceID: deviceID, flash: flash, state: state)
    }
}

extension T18PlayViewModel: ScreenRecordable {
    var audioFormat: AVAudioFormat? { engine?.audioFormat }

    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        engine?.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }

    func removeRecordingTap() {
        engine?.removeRecordingTap()
    }

    func recordingFrame(side: CGFloat) -> CGImage? {
        guard screenImage != nil else { return nil }
        if let cached = recordingFrameCache, cached.state == screenState { return cached.image }
        let image = renderLCDSnapshot(image: screenImage, side: side)
        if let image { recordingFrameCache = (screenState, image) }
        return image
    }
}

// MARK: - Downloads

/// What the toy's CONNECTION > DOWNLOAD received from the phone app:
/// MyMeets item files ("TAMAGO" records, usually .txt, often shared as a
/// .zip) written into the game's own save (ios_t18_dl_*). A running Tama
/// gets them between two frames and sees them at once; a paused one has
/// its saved files changed.
extension T18PlayViewModel: DownloadsHost {
    private static let downloadKinds: [(kind: Int32, label: String)] = [
        (Int32(IOS_T18_DL_FOOD), String(localized: "Meals & Snacks")),
        (Int32(IOS_T18_DL_ITEM), String(localized: "Items")),
        (Int32(IOS_T18_DL_ACCESSORY), String(localized: "Accessories")),
        (Int32(IOS_T18_DL_ROOM), String(localized: "Room")),
        (Int32(IOS_T18_DL_TRAVEL), String(localized: "Games & Places")),
    ]

    var canChangeDownloads: Bool { !isLoading }

    var downloadFilesHint: String {
        String(localized: "Choose MyMeets item files (.txt, or a .zip of them) for the Meets or On. Each goes into the first free slot of its kind. \(selectedDevice.title) is backed up first.")
    }

    func downloadCategories() -> [DownloadCategory] {
        withSaveCore(saving: false) {
            Self.downloadKinds.map { entry in
                let count = Int(ios_t18_dl_slot_count(entry.kind))
                let slots = (0..<count).compactMap { n -> DownloadSlot? in
                    var name = [CChar](repeating: 0, count: 64)
                    var file = [CChar](repeating: 0, count: 32)
                    let state = ios_t18_dl_slot(entry.kind, Int32(n), &name, 64, &file, 32)
                    // The start items every toy has aren't downloads: not listed.
                    guard state != 2 else { return nil }
                    return DownloadSlot(
                        kind: Int(entry.kind), index: n, isOccupied: state == 1,
                        name: String(cString: name), englishName: nil, itemID: String(cString: file)
                    )
                }
                return DownloadCategory(kind: Int(entry.kind), label: entry.label, slots: slots)
            }
        } ?? []
    }

    func installDownloads(from urls: [URL]) -> [DownloadInstallResult] {
        // Every record in every file (a .zip is opened, a file may hold several).
        var records: [(file: String, bytes: Data)] = []
        var results: [DownloadInstallResult] = []
        for url in urls {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            guard let data = try? Data(contentsOf: url) else {
                results.append(.init(fileName: url.lastPathComponent, itemName: "", categoryLabel: nil, failure: String(localized: "The file couldn't be read.")))
                continue
            }
            let parts = ZipReader.isZip(data) ? ZipReader.files(in: data) : [(url.lastPathComponent, data)]
            var found = 0
            for part in parts {
                for record in Self.records(in: part.1) {
                    records.append((part.0, record))
                    found += 1
                }
            }
            if found == 0 {
                results.append(.init(fileName: url.lastPathComponent, itemName: "", categoryLabel: nil, failure: String(localized: "No Meets/On item found in this file.")))
            }
        }
        guard !records.isEmpty else { return results }
        backupBeforeDownloads()
        // The body runs on the stepping thread: nothing from self inside.
        let title = selectedDevice.title
        let added = withSaveCore(saving: true) {
            records.map { record -> DownloadInstallResult in
                let kind = record.bytes.withUnsafeBytes { raw in
                    ios_t18_dl_add(raw.bindMemory(to: UInt8.self).baseAddress, UInt32(record.bytes.count), 1)
                }
                let label = Self.downloadKinds.first { $0.kind == kind }?.label
                let failure: String? = switch kind {
                case _ where kind > 0: nil
                case Int32(IOS_T18_DL_ERR_FULL): String(localized: "No free slot of this kind. Remove one first.")
                case Int32(IOS_T18_DL_ERR_NO_SAVE): String(localized: "Set up \(title) first (name, birthday), then add items.")
                default: String(localized: "This item couldn't be read.")
                }
                return DownloadInstallResult(fileName: record.file, itemName: Self.recordName(record.bytes), categoryLabel: label, failure: failure)
            }
        }
        return results + (added ?? records.map {
            DownloadInstallResult(fileName: $0.file, itemName: "", categoryLabel: nil, failure: String(localized: "\(selectedDevice.title) couldn't be opened."))
        })
    }

    @discardableResult
    func removeDownload(_ slot: DownloadSlot) -> Bool {
        backupBeforeDownloads()
        return withSaveCore(saving: true) { ios_t18_dl_remove(Int32(slot.kind), Int32(slot.index)) } ?? false
    }

    /// Each TAMAGO record in a file, as its own bytes.
    private static func records(in data: Data) -> [Data] {
        var out: [Data] = []
        data.withUnsafeBytes { raw in
            guard let base = raw.bindMemory(to: UInt8.self).baseAddress else { return }
            var at: UInt32 = 0
            var start: UInt32 = 0, length: UInt32 = 0, kind: Int32 = 0
            while true {
                let next = ios_t18_dl_scan(base, UInt32(data.count), at, &start, &length, &kind)
                guard next > 0 else { break }
                out.append(Data(bytes: base + Int(start), count: Int(length)))
                at = next
            }
        }
        return out
    }

    /// The record's own file name (e.g. tg18_as15003_1), for the results list.
    private static func recordName(_ record: Data) -> String {
        guard record.count > 72 else { return "" }
        let bytes = record[record.startIndex + 52 ..< record.startIndex + 72].prefix { $0 != 0 }
        return String(decoding: bytes.filter { $0 >= 32 && $0 < 127 }, as: UTF8.self)
    }

    /// A copy of the save as it is now, before downloads change it.
    private func backupBeforeDownloads() {
        let paths = SavePaths(device: selectedDevice)
        if let engine, let save = engine.currentSave() {
            try? paths.ensureDirectoriesExist()
            if let flash = save.flash { try? flash.write(to: paths.t18FlashPath, options: .atomic) }
            if let state = save.state { try? state.write(to: paths.t18StatePath, options: .atomic) }
        }
        paths.makeBackup(reason: .beforeDownloads)
    }

    /// Runs `body` with this Tama's save loaded in the core: the running
    /// game (between two frames), or, while paused, a throwaway core whose
    /// result is written back to the save files when `saving`.
    private func withSaveCore<T>(saving: Bool, _ body: @escaping () -> T) -> T? {
        if let engine {
            var result: T?
            return engine.performBetweenFrames { result = body() } ? result : nil
        }
        let paths = SavePaths(device: selectedDevice)
        guard let romData = try? Data(contentsOf: paths.importedROMPath) else { return nil }
        let gate = EngineGate.gate(for: selectedDevice)
        guard gate.acquire(timeout: 5) else { return nil }
        defer { gate.release() }
        let flash = try? Data(contentsOf: paths.t18FlashPath)
        let state = try? Data(contentsOf: paths.t18StatePath)
        guard let edited = CoreCopy.run(gate.copy, {
            T18EmulatorEngine.editSavedGame(romData: romData, flashData: flash, stateData: state, body)
        }) else { return nil }
        if saving {
            if let flash = edited.flash { try? flash.write(to: paths.t18FlashPath, options: .atomic) }
            if let state = edited.state { try? state.write(to: paths.t18StatePath, options: .atomic) }
        }
        return edited.result
    }
}

/// Just enough of the ZIP format to take files out of the packs fans share
/// (stored or deflated entries, read through the central directory).
enum ZipReader {
    static func isZip(_ data: Data) -> Bool { data.starts(with: [0x50, 0x4B, 0x03, 0x04]) }

    static func files(in data: Data) -> [(String, Data)] {
        let b = [UInt8](data)
        func u16(_ o: Int) -> Int { o + 2 <= b.count ? Int(b[o]) | Int(b[o + 1]) << 8 : 0 }
        func u32(_ o: Int) -> Int { o + 4 <= b.count ? u16(o) | u16(o + 2) << 16 : 0 }
        // End of central directory: the last "PK\5\6".
        var eocd = -1
        var i = b.count - 22
        while i >= max(0, b.count - 65_557) {
            if b[i] == 0x50, b[i + 1] == 0x4B, b[i + 2] == 0x05, b[i + 3] == 0x06 { eocd = i; break }
            i -= 1
        }
        guard eocd >= 0 else { return [] }
        var p = u32(eocd + 16)
        var out: [(String, Data)] = []
        for _ in 0..<u16(eocd + 10) {
            guard p + 46 <= b.count, u32(p) == 0x0201_4B50 else { break }
            let method = u16(p + 10), packed = u32(p + 20), size = u32(p + 24)
            let nameLen = u16(p + 28), extraLen = u16(p + 30), commentLen = u16(p + 32), local = u32(p + 42)
            let name = String(decoding: b[min(p + 46, b.count)..<min(p + 46 + nameLen, b.count)], as: UTF8.self)
            p += 46 + nameLen + extraLen + commentLen
            guard !name.hasSuffix("/"), local + 30 <= b.count, u32(local) == 0x0403_4B50 else { continue }
            let start = local + 30 + u16(local + 26) + u16(local + 28)
            guard start + packed <= b.count, size <= 16 << 20 else { continue }
            let chunk = Data(b[start..<start + packed])
            let display = (name as NSString).lastPathComponent
            if method == 0 {
                out.append((display, chunk))
            } else if method == 8, let inflated = inflate(chunk, size: size) {
                out.append((display, inflated))
            }
        }
        return out
    }

    private static func inflate(_ packed: Data, size: Int) -> Data? {
        guard size > 0 else { return Data() }
        var out = Data(count: size)
        let written = out.withUnsafeMutableBytes { dst in
            packed.withUnsafeBytes { src in
                compression_decode_buffer(
                    dst.bindMemory(to: UInt8.self).baseAddress!, size,
                    src.bindMemory(to: UInt8.self).baseAddress!, packed.count,
                    nil, COMPRESSION_ZLIB
                )
            }
        }
        return written == size ? out : nil
    }
}

// MARK: - Marriage (MyMeets)

/// Where a marriage stands, for the banner on the Tama's page.
struct MarriageStatus: Equatable {
    enum Step: Equatable { case waitVisit, visiting, away, waitReturn, marrying, bringingBack, done, failed }
    var step: Step
    var progress: Int = 0
    var bringingHomeOnly = false
}

extension T18PlayViewModel {
    /// The Tama is grown up (MyMeets only marries adults). nil while paused or loading.
    var tamaIsAdult: Bool? {
        guard let engine, let stage = engine.tamaStage() else { return nil }
        return stage >= 4
    }

    var canMarry: Bool { engine != nil && !isPaused }

    /// Starts a marriage (from: IOS_T18_MM_FROM_*). False if the Tama isn't running or a part is missing.
    @discardableResult
    func beginMarriage(_ spec: ios_t18_mm_spec, from: Int32 = Int32(IOS_T18_MM_FROM_VISIT)) -> Bool {
        guard let engine, MyMeetsParts.shared.load() else { return false }
        lastMarriageSpec = spec
        guard engine.beginMarriage(spec, from: from) else { return false }
        marriage = MarriageStatus(
            step: from == Int32(IOS_T18_MM_FROM_VISIT) ? .waitVisit : .waitReturn,
            bringingHomeOnly: from == Int32(IOS_T18_MM_FROM_BRING_BACK)
        )
        return true
    }

    /// After a failure: try the marriage again from GO BACK? YES, or just bring the Tama home.
    func retryMarriage(bringHomeOnly: Bool) {
        guard let spec = lastMarriageSpec else { marriage = nil; return }
        beginMarriage(spec, from: Int32(bringHomeOnly ? IOS_T18_MM_FROM_BRING_BACK : IOS_T18_MM_FROM_RETURN))
    }

    func cancelMarriage() {
        engine?.cancelMarriage()
        marriage = nil
    }

    func dismissMarriage() { marriage = nil }

    fileprivate func marriageChanged(state: Int32, progress: Int32, error: Int32) {
        guard var current = marriage else { return }
        switch Int(state) {
        case IOS_T18_MM_WAIT_VISIT: current.step = .waitVisit
        case IOS_T18_MM_VISITING: current.step = .visiting
        case IOS_T18_MM_AWAY: current.step = .away
        case IOS_T18_MM_WAIT_RETURN: current.step = .waitReturn
        case IOS_T18_MM_MARRYING: current.step = .marrying
        case IOS_T18_MM_BRINGING_BACK: current.step = .bringingBack
        case IOS_T18_MM_DONE: current.step = .done
        case IOS_T18_MM_FAILED: current.step = .failed
        default: return
        }
        current.progress = Int(progress)
        marriage = current
    }
}

// MARK: - Mixing Meets (MixingMeetsBrowser)

extension T18PlayViewModel {
    /// False if this Tama isn't running.
    func webBLEWaitForReady(id: Int) -> Bool {
        guard let engine, !isPaused else { return false }
        engine.webBLEWaitForReady(id: id)
        return true
    }

    func webBLEWrite(id: Int, bytes: [UInt8]) -> Bool {
        guard let engine else { return false }
        engine.webBLEWrite(id: id, bytes: bytes)
        return true
    }

    func webBLEDisconnect() {
        engine?.webBLEDisconnect()
    }
}
