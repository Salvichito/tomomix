import AVFoundation
import CoreGraphics
import Foundation
import Observation
import TamaCore

/// Owns one Connection V3 or Uratama Tama's engine lifecycle.
/// Same shape as T7PlayViewModel (one instance per owned device, cached by
/// GalleryViewModel, construction cheap and side-effect free), driving
/// V3EmulatorEngine and this family's two save files (session + EEPROM,
/// see SavePaths).
@MainActor
@Observable
final class V3PlayViewModel: SaveBackupHost {
    var selectedDevice: TamaDevice
    private(set) var screenState: V3ScreenState = .blank
    private(set) var errorMessage: String?
    /// True while a resume's catch-up pass (time spent away) is running.
    private(set) var isLoading = false {
        didSet { if !isLoading { catchUpPercent = nil } }
    }
    /// How far the catch-up has come, 0-99, shown under "Catching up…"
    /// once a pass hasn't finished it; nil otherwise.
    private(set) var catchUpPercent: Int?
    /// Mirrors DevicePauseState: a paused Tama has no live engine and no
    /// time passes for it.
    private(set) var isPaused: Bool
    /// True while the screen is held down. Never persisted.
    private(set) var isFastForwarding = false
    private var hasShownFrame = false

    @ObservationIgnored private var lastWidgetFrame = Date.distantPast
    private var engine: V3EmulatorEngine?
    /// Running right now (GalleryViewModel.pressFromWidget).
    var engineIsLive: Bool { engine != nil }
    /// PetStats in one number; unreadable while it isn't running.
    var petStats: Int32 { engine?.petStats.latest ?? PetStats.unreadable }
    /// Who this Tama is connected to (NearbyLinkSession / OnlineLinkSession),
    /// for the badge on its page; nil when not connected.
    private(set) var linkPeerName: String?
    /// Kept here, not only on the engine: the engine is rebuilt every time
    /// the page comes back, and the connection should survive that.
    private var linkPort: LinkPort?
    /// Not heard: another toy it is connected with is on screen (LocalLink).
    var isQuiet = false { didSet { engine?.isQuiet = isQuiet } }
    private var recordingFrameCache: (state: V3ScreenState, image: CGImage)?
    private var startGeneration = 0
    private var loadCancel: CancelFlag?
    private var holdsGate = false
    /// See T7PlayViewModel.liveStartCaughtUpTo.
    private var liveStartCaughtUpTo: Date?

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

    /// Tapping the screen, or Pause/Resume in the ⋯ menu. Unpausing owes
    /// nothing for the time paused and leaves the clock where it was.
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
            startEngine(skippingPause: true)
        }
    }

    /// ⋯ "Set Points…" (0-9999, or 0-99999 on the Uratama). Kept while paused and applied
    /// as soon as play resumes.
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

    /// Settings → Your Name / Pet's Name (OwnerName's codes). Same timing
    /// as setPoints: kept while paused, applied when play resumes.
    func setOwnerName(_ codes: [UInt8]) {
        if let engine { engine.setOwnerName(codes) } else { ownerNameAwaitingEngine = codes }
    }
    func setPetName(_ codes: [UInt8]) {
        if let engine { engine.setPetName(codes) } else { petNameAwaitingEngine = codes }
    }
    /// Settings → Passwords. Same timing as setPoints.
    func typePassword(_ digits: String) {
        if let engine { engine.typePassword(digits) } else { passwordAwaitingEngine = digits }
    }
    private var passwordAwaitingEngine: String?
    /// The game's own save, with a user name still waiting to be written in
    /// (a password is made for that name). Nil before the first start.
    func eepromNow() -> Data? {
        guard var eeprom = engine?.latestEeprom ?? (try? Data(contentsOf: SavePaths(device: selectedDevice).v3EepromPath)) else { return nil }
        if let name = ownerNameAwaitingEngine, eeprom.count >= 0x3F5 {
            eeprom.replaceSubrange(0x3F0..<0x3F5, with: name)
        }
        return eeprom
    }

    private var ownerNameAwaitingEngine: [UInt8]?
    private var petNameAwaitingEngine: [UInt8]?

    /// ⋯ "Sync Clock to Now": the clock jumps to the real time and nothing
    /// ages in between. Never automatic. A toy whose clock hasn't been set
    /// in its own setup yet is left alone (the game would ignore it).
    func syncClockToNow() {
        guard engine != nil, !isPaused else { return }
        stopEngine()
        startEngine(discardingGap: true, syncClock: true)
    }

    /// Plugs this Tama's infrared into a connection to another V3, or
    /// unplugs it (nil). Same as T7PlayViewModel.setLink.
    func setLink(port: LinkPort?, peerName: String?) {
        linkPort = port
        linkPeerName = peerName
        engine?.setLinkPort(port)
    }

    func beginFastForward() {
        guard !isPaused, !isFastForwarding, let engine else { return }
        isFastForwarding = true
        engine.setFastForward(true)
    }

    /// Settings → Speed changed: on the running game at once (each start
    /// also sets it).
    func applySpeed() {
        engine?.setSpeed(AppSettings.wholeDeviceSpeed(for: selectedDevice))
    }

    func endFastForward() {
        guard isFastForwarding else { return }
        isFastForwarding = false
        engine?.setFastForward(false)
    }

    /// A paused Tama shows its saved screen (no engine runs).
    private func showSavedScreenIfNeeded() {
        guard !hasShownFrame else { return }
        hasShownFrame = true
        let paths = SavePaths(device: selectedDevice)
        let gate = EngineGate.gate(for: selectedDevice)
        Task.detached(priority: .userInitiated) { [weak self] in
            guard gate.acquire(timeout: 15) else { return }
            var screen: V3ScreenState?
            if let romData = try? Data(contentsOf: paths.importedROMPath),
               let state = try? Data(contentsOf: paths.v3StatePath) {
                let eeprom = try? Data(contentsOf: paths.v3EepromPath)
                screen = CoreCopy.run(gate.copy) { V3EmulatorEngine.peekScreen(romData: romData, eepromData: eeprom, state: state) }
            }
            gate.release()
            guard let screen, let self else { return }
            await MainActor.run {
                guard self.isPaused, self.engine == nil else { return }
                self.screenState = screen
                self.publishWidgetFrame()
            }
        }
    }

    /// Stops the engine and saves both files (stop() joins the stepping
    /// thread first, so the core is read without a concurrent writer).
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
        if let state = engine.saveState(),
           (try? state.write(to: paths.v3StatePath, options: .atomic)) != nil {
            let now = Date()
            let caughtUpTo = liveStartCaughtUpTo?.addingTimeInterval(engine.liveSecondsAdvanced) ?? now
            paths.lastSavedAt = min(caughtUpTo, now.addingTimeInterval(engine.fastForwardExtraSeconds))
        }
        if let eeprom = engine.saveEeprom() {
            try? eeprom.write(to: paths.v3EepromPath, options: .atomic)
        }
        engine.release()
        // At most hourly, and still inside the gate.
        paths.makeBackup(reason: .automatic)
        self.engine = nil
        if holdsGate {
            holdsGate = false
            EngineGate.gate(for: selectedDevice).release()
        }
    }

    // MARK: - Export / import

    /// A copy of this Tama's save as one file, for "save to Files" (never
    /// the live files). Stops the engine so it's current, then restarts it.
    func prepareExportURL() -> URL? {
        let wasRunning = engine != nil
        if wasRunning { stopEngine() }
        defer { if wasRunning { startEngine() } }
        let paths = SavePaths(device: selectedDevice)
        guard let eeprom = try? Data(contentsOf: paths.v3EepromPath) else { return nil }
        let state = try? Data(contentsOf: paths.v3StatePath)
        let file = V3SaveFile.encode(deviceID: selectedDevice.modelID, eeprom: eeprom, state: state)

        let fm = FileManager.default
        let folder = fm.temporaryDirectory.appendingPathComponent("SaveExport", isDirectory: true)
        try? fm.removeItem(at: folder)
        let stamp = Date().formatted(.iso8601.year().month().day().dateSeparator(.dash))
        let name = "\(selectedDevice.title) \(stamp)".replacingOccurrences(of: "/", with: "-")
        let url = folder.appendingPathComponent(name).appendingPathExtension(V3SaveFile.fileExtension)
        do {
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            try file.write(to: url, options: .atomic)
            return url
        } catch {
            return nil
        }
    }

    /// Replaces this Tama's save with an exported one. The current save is
    /// backed up first, so Backups can undo it. Resumes with no time owed.
    func importSave(from url: URL) throws {
        let accessing = url.startAccessingSecurityScopedResource()
        defer { if accessing { url.stopAccessingSecurityScopedResource() } }
        let save = try V3SaveFile.decode(try Data(contentsOf: url))
        guard DeviceCatalog.parse(save.deviceID).modelID == selectedDevice.modelID else {
            let from = DeviceCatalog.find(name: save.deviceID)?.modelTitle ?? String(localized: "another device")
            throw V3SaveFile.Failure(String(localized: "This save is from \(from), not \(selectedDevice.title)."))
        }
        stopEngine()
        unpauseQuietly()
        defer { startEngine() }
        let paths = SavePaths(device: selectedDevice)
        try paths.ensureDirectoriesExist()
        paths.makeBackup(reason: .beforeImport)
        try save.eeprom.write(to: paths.v3EepromPath, options: .atomic)
        if let state = save.state {
            try state.write(to: paths.v3StatePath, options: .atomic)
        } else {
            // The game save on its own: starts from it, like the toy after
            // a battery change.
            try? FileManager.default.removeItem(at: paths.v3StatePath)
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

    /// Restart: like taking the battery out and back in. The game's own
    /// save (EEPROM) is kept and the session dropped, so it starts again
    /// from that save. What's there is backed up first.
    func restartTama() {
        stopEngine()
        let paths = SavePaths(device: selectedDevice)
        paths.makeBackup(reason: .beforeRestart)
        try? FileManager.default.removeItem(at: paths.v3StatePath)
        unpauseQuietly()
        startEngine(discardingGap: true)
    }

    private func unpauseQuietly() {
        guard isPaused else { return }
        isPaused = false
        DevicePauseState.setPaused(false, for: selectedDevice)
    }

    // MARK: - Widget

    /// Keep the gallery picture and the widget's active icons in sync.
    func publishWidgetFrame() {
        lastWidgetFrame = Date()
        guard hasShownFrame else { return }
        BackgroundRefresh.WidgetScreen.v3(selectedDevice, screenState).publish()
    }

    private func publishWidgetFrameIfDue() {
        if Date().timeIntervalSince(lastWidgetFrame) > TomomixViewModel.widgetFrameInterval { publishWidgetFrame() }
    }

    // MARK: - Screenshot / video / buttons

    func screenshot() -> CGImage? {
        renderV3Snapshot(state: screenState)
    }

    func openMenuIcon(light: Int) {
        engine?.openMenuIcon(light: light)
    }

    func pressButton(_ button: InputController.Button) {
        engine?.input.press(button)
    }

    func releaseButton(_ button: InputController.Button) {
        engine?.input.release(button)
    }

    /// `skippingPause`: unpausing, the time spent paused is not owed.
    /// `discardingGap`: no time away is owed at all.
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
        isLoading = true

        Task.detached(priority: .userInitiated) { [weak self] in
            // Same shape as T7PlayViewModel.startEngine().
            let holdsGate = gate.acquire(timeout: 15)
            // Both models share one process-global CPU. Never replace
            // another pet's session if a long catch-up still holds it.
            guard holdsGate else {
                guard let self else { return }
                await MainActor.run {
                    guard self.startGeneration == generation else { return }
                    self.errorMessage = String(localized: "Couldn't start this device's emulator core.")
                    self.isLoading = false
                }
                return
            }
            @Sendable func releaseGate() { gate.release() }
            guard !cancel.isCancelled else { releaseGate(); return }

            if discardingGap { paths.markSyncedNow() } else if skippingPause { paths.skipPause() }

            var state = try? Data(contentsOf: paths.v3StatePath)
            var eeprom = try? Data(contentsOf: paths.v3EepromPath)
            var caughtUpTo = CatchUpLimit.start(paths.lastSavedAt ?? Date(), for: device)
            let catchUpFrom = caughtUpTo
            var madeProgress = false
            if let loaded = state {
                var current = loaded
                while !cancel.isCancelled {
                    let owed = Date().timeIntervalSince(caughtUpTo)
                    guard owed > 0.5 else { break }
                    let result = CoreCopy.run(gate.copy) { V3EmulatorEngine.catchUp(
                        romData: romData,
                        eepromData: eeprom,
                        from: current,
                        backlogSeconds: owed,
                        wallClockBudget: Self.catchUpWallClockBudget,
                        shouldAbort: { cancel.isCancelled }
                    ) }
                    guard result.advancedSeconds > 0 else { break }
                    current = result.state
                    eeprom = result.eeprom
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
                if (try? state.write(to: paths.v3StatePath, options: .atomic)) != nil {
                    paths.lastSavedAt = caughtUpTo
                }
                if let eeprom {
                    try? eeprom.write(to: paths.v3EepromPath, options: .atomic)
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
            let eepromToLoad = eeprom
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
                let newEngine = V3EmulatorEngine(copy: gate.copy, onFrame: { [weak self] state in
                    self?.screenState = state
                    self?.hasShownFrame = true
                    self?.publishWidgetFrameIfDue()
                }, onCallDetected: {
                    NotificationScheduler.fireCallingNotification(device: device)
                })
                let stillBehind = Date().timeIntervalSince(stateCaughtUpTo) > 0.5
                let livedUpTo = (stateToLoad == nil || (stillBehind && !didCatchUp)) ? Date() : stateCaughtUpTo
                self.liveStartCaughtUpTo = livedUpTo
                newEngine.autoSaveTo = (SavePaths(device: device), livedUpTo)
                // The game's clock stands until its own setup sets it;
                // from then on it keeps the real time (Global Clock's).
                guard newEngine.start(
                    romData: romData, eepromData: eepromToLoad, stateData: stateToLoad,
                    setClockTo: GlobalClock.clockTime(for: device, syncingNow: syncClock),
                    setClockWhenItStarts: true,
                    clockShift: GlobalClock.offset(for: device)
                ) else {
                    releaseGate()
                    self.errorMessage = String(localized: "Couldn't start this device's emulator core.")
                    self.isLoading = false
                    return
                }
                self.holdsGate = holdsGate
                self.errorMessage = nil
                self.isLoading = false
                newEngine.setLinkPort(self.linkPort)
                newEngine.isQuiet = self.isQuiet
                if let name = self.ownerNameAwaitingEngine {
                    newEngine.setOwnerName(name)
                    self.ownerNameAwaitingEngine = nil
                }
                if let name = self.petNameAwaitingEngine {
                    newEngine.setPetName(name)
                    self.petNameAwaitingEngine = nil
                }
                if let points = self.pointsAwaitingEngine {
                    newEngine.setPoints(points)
                    self.pointsAwaitingEngine = nil
                }
                if self.heartsAwaitEngine {
                    newEngine.fillHearts()
                    self.heartsAwaitEngine = false
                }
                if let password = self.passwordAwaitingEngine {
                    newEngine.typePassword(password)
                    self.passwordAwaitingEngine = nil
                }
                self.engine = newEngine
                newEngine.setSpeed(AppSettings.wholeDeviceSpeed(for: self.selectedDevice))
            }
        }
    }
}

/// The one-file export format for the V3 family: the EEPROM (the
/// game's own save) plus, optionally, the session. Same layout as
/// T7SaveFile with its own magic (little-endian):
///   "TAMAV3SV", version (1 byte), device id length (1 byte) + UTF-8 id,
///   EEPROM length (4 bytes) + bytes, state length (4 bytes, 0 = none) + bytes.
enum V3SaveFile {
    static let fileExtension = "v3save"
    private static let magic = Array("TAMAV3SV".utf8)
    private static let version: UInt8 = 1

    struct Contents {
        var deviceID: String
        var eeprom: Data
        var state: Data?
    }

    struct Failure: LocalizedError {
        let message: String
        init(_ message: String) { self.message = message }
        var errorDescription: String? { message }
    }

    static func encode(deviceID: String, eeprom: Data, state: Data?) -> Data {
        var out = Data(magic)
        out.append(version)
        let id = Data(deviceID.utf8.prefix(255))
        out.append(UInt8(id.count))
        out.append(id)
        func appendLength(_ n: Int) {
            var v = UInt32(n).littleEndian
            out.append(Data(bytes: &v, count: 4))
        }
        appendLength(eeprom.count)
        out.append(eeprom)
        appendLength(state?.count ?? 0)
        if let state { out.append(state) }
        return out
    }

    static func decode(_ data: Data) throws -> Contents {
        let bytes = [UInt8](data)
        let notASave = Failure(String(localized: "This isn't a save file for this kind of device."))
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
        let eeprom = Data(try take(try length()))
        guard let model = DeviceCatalog.findModel(DeviceCatalog.parse(deviceID).modelID),
              model.family == .v3, eeprom.count == (model.id == "uratama" ? 2048 : 1024) else { throw notASave }
        let stateLength = try length()
        let state = stateLength > 0 ? Data(try take(stateLength)) : nil
        guard i == bytes.count else { throw notASave }
        return Contents(deviceID: deviceID, eeprom: eeprom, state: state)
    }
}

extension V3PlayViewModel: ScreenRecordable {
    var audioFormat: AVAudioFormat? { engine?.audioFormat }

    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        engine?.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }

    func removeRecordingTap() {
        engine?.removeRecordingTap()
    }

    func recordingFrame(side: CGFloat) -> CGImage? {
        if let cached = recordingFrameCache, cached.state == screenState { return cached.image }
        guard let image = screenshot() else { return nil }
        recordingFrameCache = (screenState, image)
        return image
    }
}
