import AVFoundation
import CPixEmu
import CoreGraphics
import Foundation
import Observation
import SwiftUI
import TamaCore

/// Owns one Tamagotchi Pix Tama's engine lifecycle. Same shape as
/// V3PlayViewModel (one instance per owned device, cached by
/// GalleryViewModel, construction cheap and side-effect free), driving
/// PixEmulatorEngine and this family's two save files (session + game
/// save, see SavePaths).
@MainActor
@Observable
final class PixPlayViewModel: SaveBackupHost {
    var selectedDevice: TamaDevice
    private(set) var screenState: PixScreenState = .blank
    private(set) var screenImage: CGImage?
    private(set) var glowColor: Color = .white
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
    private(set) var cameraActive = false
    private var hasShownFrame = false

    @ObservationIgnored private var lastWidgetFrame = Date.distantPast
    private var engine: PixEmulatorEngine?
    /// Running right now (GalleryViewModel.pressFromWidget).
    var engineIsLive: Bool { engine != nil }
    /// PetStats in one number; unreadable while it isn't running.
    var petStats: Int32 { engine?.petStats.latest ?? PetStats.unreadable }
    /// For the camera.
    private(set) var coreCopy: Int32 = 0
    /// Who this Tama is connected to (NearbyLinkSession / OnlineLinkSession),
    /// for the badge on its page; nil when not connected.
    private(set) var linkPeerName: String?
    /// Kept here, not only on the engine: the engine is rebuilt every time
    /// the page comes back, and the connection should survive that.
    private var linkPort: LinkPort?
    /// Not heard: another toy it is connected with is on screen (LocalLink).
    var isQuiet = false { didSet { engine?.isQuiet = isQuiet } }
    private var startGeneration = 0
    private var loadCancel: CancelFlag?
    private var holdsGate = false
    /// See T7PlayViewModel.liveStartCaughtUpTo.
    private var liveStartCaughtUpTo: Date?

    /// Per pass: short, so the percent moves (a night asleep takes less than one).
    private nonisolated static let catchUpWallClockBudget: TimeInterval = 1.0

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

    /// ⋯ "Sync Clock to Now": the clock jumps to the real time and nothing
    /// ages in between. Never automatic.
    func syncClockToNow() {
        guard engine != nil, !isPaused else { return }
        stopEngine()
        startEngine(discardingGap: true, syncClock: true)
    }

    /// Tapping the screen, or Pause/Resume in the ⋯ menu. Unpausing owes
    /// nothing for the time paused.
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

    func beginFastForward() {
        guard !isPaused, !isFastForwarding, let engine else { return }
        isFastForwarding = true
        engine.setFastForward(true)
    }

    /// Connects this Tama to another one (Nearby or online), or unplugs it
    /// (nil). Same as T18PlayViewModel.setLink.
    func setLink(port: LinkPort?, peerName: String?) {
        linkPort = port
        linkPeerName = peerName
        engine?.setLinkPort(port)
    }

    /// Settings → Speed changed: on the running game at once (each start
    /// also sets it).
    func applySpeed() {
        engine?.setSpeed(AppSettings.speedMultiplier(for: selectedDevice))
    }

    /// ⋯ "Fill Hearts" and "Get Gotchi Points", Settings → Your Name.
    /// Kept while paused and applied as soon as play resumes.
    func fillHearts() {
        if let engine { engine.fillHearts() } else { heartsAwaitEngine = true }
    }
    func setPoints(_ value: Int) {
        if let engine { engine.setPoints(value) } else { pointsAwaitingEngine = value }
    }
    func setOwnerName(_ bytes: [UInt8]) {
        if let engine { engine.setOwnerName(bytes) } else { ownerNameAwaitingEngine = bytes }
    }
    private var heartsAwaitEngine = false
    private var pointsAwaitingEngine: Int?
    private var ownerNameAwaitingEngine: [UInt8]?

    func endFastForward() {
        guard isFastForwarding else { return }
        isFastForwarding = false
        engine?.setFastForward(false)
    }

    private func show(_ state: PixScreenState) {
        guard state != screenState || screenImage == nil else { return }
        screenState = state
        screenImage = state.makeImage()
        glowColor = screenImage?.vividGlowColor() ?? .white
        hasShownFrame = true
    }

    /// A paused Tama shows its saved screen (no engine runs).
    private func showSavedScreenIfNeeded() {
        guard !hasShownFrame else { return }
        hasShownFrame = true
        let paths = SavePaths(device: selectedDevice)
        let gate = EngineGate.gate(for: selectedDevice)
        Task.detached(priority: .userInitiated) { [weak self] in
            guard gate.acquire(timeout: 15) else { return }
            var screen: PixScreenState?
            if let romData = try? Data(contentsOf: paths.importedROMPath),
               let state = try? Data(contentsOf: paths.pixStatePath) {
                let game = try? Data(contentsOf: paths.pixGamePath)
                screen = CoreCopy.run(gate.copy) { PixEmulatorEngine.peekScreen(romData: romData, gameData: game, state: state) }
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
    /// thread first, so the core is read without a concurrent writer).
    func stopEngine() {
        cameraActive = false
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
           (try? state.write(to: paths.pixStatePath, options: .atomic)) != nil {
            let now = Date()
            let caughtUpTo = liveStartCaughtUpTo?.addingTimeInterval(engine.liveSecondsAdvanced) ?? now
            paths.lastSavedAt = min(caughtUpTo, now.addingTimeInterval(engine.fastForwardExtraSeconds))
        }
        if let game = engine.saveGame() {
            try? game.write(to: paths.pixGamePath, options: .atomic)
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
        guard let game = try? Data(contentsOf: paths.pixGamePath) else { return nil }
        let state = try? Data(contentsOf: paths.pixStatePath)
        let file = PixSaveFile.encode(deviceID: selectedDevice.modelID, game: game, state: state)

        let fm = FileManager.default
        let folder = fm.temporaryDirectory.appendingPathComponent("SaveExport", isDirectory: true)
        try? fm.removeItem(at: folder)
        let stamp = Date().formatted(.iso8601.year().month().day().dateSeparator(.dash))
        let name = "\(selectedDevice.title) \(stamp)".replacingOccurrences(of: "/", with: "-")
        let url = folder.appendingPathComponent(name).appendingPathExtension(PixSaveFile.fileExtension)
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
        let save = try PixSaveFile.decode(try Data(contentsOf: url), firmwareURL: SavePaths(device: selectedDevice).importedROMPath)
        guard DeviceCatalog.parse(save.deviceID).modelID == selectedDevice.modelID else {
            let from = DeviceCatalog.find(name: save.deviceID)?.modelTitle ?? String(localized: "another device")
            throw PixSaveFile.Failure(String(localized: "This save is from \(from), not \(selectedDevice.title)."))
        }
        stopEngine()
        unpauseQuietly()
        defer { startEngine() }
        let paths = SavePaths(device: selectedDevice)
        try paths.ensureDirectoriesExist()
        paths.makeBackup(reason: .beforeImport)
        try save.game.write(to: paths.pixGamePath, options: .atomic)
        if let state = save.state {
            try state.write(to: paths.pixStatePath, options: .atomic)
        } else {
            try? FileManager.default.removeItem(at: paths.pixStatePath)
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
    /// save is kept and the session dropped, so it starts again from that
    /// save. What's there is backed up first.
    func restartTama() {
        stopEngine()
        let paths = SavePaths(device: selectedDevice)
        paths.makeBackup(reason: .beforeRestart)
        try? FileManager.default.removeItem(at: paths.pixStatePath)
        unpauseQuietly()
        startEngine(discardingGap: true)
    }

    private func unpauseQuietly() {
        guard isPaused else { return }
        isPaused = false
        DevicePauseState.setPaused(false, for: selectedDevice)
    }

    // MARK: - Widget, screenshot, buttons

    /// Hands the home-screen widget this Tama's screen as it looks now.
    func publishWidgetFrame() {
        lastWidgetFrame = Date()
        guard hasShownFrame, let image = screenImage else { return }
        WidgetSharedState.publish(image: image, device: selectedDevice)
    }

    private func publishWidgetFrameIfDue() {
        if Date().timeIntervalSince(lastWidgetFrame) > TomomixViewModel.widgetFrameInterval { publishWidgetFrame() }
    }

    func screenshot() -> CGImage? { renderLCDSnapshot(image: screenImage, side: 512) }

    func gesture(_ code: Int) {
        guard !isLoading, !isPaused else { return }
        engine?.gesture(code)
    }

    /// See PixEmulatorEngine.touch. A lifted finger always gets through, so a
    /// pad is never left pressed.
    func touch(_ x: Float?) -> Int? {
        if x != nil, isLoading || isPaused { return nil }
        FriendScreen.used()
        return engine?.touch(x)
    }
    /// The pad (1-3) under a finger on the Apple Watch, 0 for none.
    @ObservationIgnored var watchPad = 0
    func touchAll() {
        guard !isLoading, !isPaused else { return }
        engine?.touchAll()
    }
    /// Letting go always gets through, so the shutter is never left pressed.
    func shutter(_ down: Bool) {
        if down, isLoading || isPaused { return }
        engine?.shutter(down)
    }

    func pressButton(_ button: InputController.Button) { engine?.input.press(button) }
    func releaseButton(_ button: InputController.Button) { engine?.input.release(button) }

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
            // Same shape as V3PlayViewModel.startEngine().
            let holdsGate = gate.acquire(timeout: 15)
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

            var state = try? Data(contentsOf: paths.pixStatePath)
            var game = try? Data(contentsOf: paths.pixGamePath)
            var caughtUpTo = CatchUpLimit.start(paths.lastSavedAt ?? Date(), for: device)
            let catchUpFrom = caughtUpTo
            var madeProgress = false
            if let loaded = state {
                var current = loaded
                while !cancel.isCancelled {
                    let owed = Date().timeIntervalSince(caughtUpTo)
                    guard owed > 1 else { break }
                    let result = CoreCopy.run(gate.copy) { PixEmulatorEngine.catchUp(
                        romData: romData,
                        gameData: game,
                        from: current,
                        backlogSeconds: owed,
                        wallClockBudget: Self.catchUpWallClockBudget,
                        shouldAbort: { cancel.isCancelled }
                    ) }
                    guard result.advancedSeconds > 0 else { break }
                    current = result.state
                    game = result.game
                    caughtUpTo = caughtUpTo.addingTimeInterval(result.advancedSeconds)
                    madeProgress = true
                    guard let vm = self else { continue }
                    let percent = CatchUpLimit.percent(from: catchUpFrom, reached: caughtUpTo)
                    await MainActor.run { if vm.startGeneration == generation { vm.catchUpPercent = percent } }
                }
                state = current
            }

            func persistProgress() {
                guard madeProgress, let state else { return }
                if (try? state.write(to: paths.pixStatePath, options: .atomic)) != nil {
                    paths.lastSavedAt = caughtUpTo
                }
                if let game {
                    try? game.write(to: paths.pixGamePath, options: .atomic)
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
            let gameToLoad = game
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
                let newEngine = PixEmulatorEngine(copy: gate.copy, onFrame: { [weak self] state in
                    guard self?.startGeneration == generation else { return }
                    self?.show(state)
                    self?.publishWidgetFrameIfDue()
                }, onCallDetected: {
                    NotificationScheduler.fireCallingNotification(device: device)
                })
                newEngine.onCamera = { [weak self] active in
                    guard let self, self.startGeneration == generation else { return }
                    self.cameraActive = active
                }
                let stillBehind = Date().timeIntervalSince(stateCaughtUpTo) > 1
                let livedUpTo = (stateToLoad == nil || (stillBehind && !didCatchUp)) ? Date() : stateCaughtUpTo
                self.liveStartCaughtUpTo = livedUpTo
                newEngine.autoSaveTo = (SavePaths(device: device), livedUpTo)
                guard newEngine.start(
                    romData: romData, gameData: gameToLoad, stateData: stateToLoad,
                    setClockTo: GlobalClock.clockTime(for: device, syncingNow: syncClock)
                ) else {
                    releaseGate()
                    self.errorMessage = String(localized: "Couldn't start this device's emulator core.")
                    self.isLoading = false
                    return
                }
                self.holdsGate = holdsGate
                self.errorMessage = nil
                self.isLoading = false
                if let name = self.ownerNameAwaitingEngine {
                    newEngine.setOwnerName(name)
                    self.ownerNameAwaitingEngine = nil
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
                self.coreCopy = newEngine.copy
                self.engine = newEngine
                newEngine.setSpeed(AppSettings.speedMultiplier(for: self.selectedDevice))
            }
        }
    }
}

/// The one-file export format for a Pix save: the game save (the flash
/// sectors it rewrote) plus, optionally, the session. Same layout as
/// V3SaveFile with its own magic (little-endian):
///   "TAMAPXSV", version (1 byte), device id length (1 byte) + UTF-8 id,
///   game save length (4 bytes) + bytes, state length (4 bytes, 0 = none) + bytes.
enum PixSaveFile {
    static let fileExtension = "pixsave"
    private static let magic = Array("TAMAPXSV".utf8)
    private static let version: UInt8 = 1

    struct Contents {
        var deviceID: String
        var game: Data
        var state: Data?
    }

    struct Failure: LocalizedError {
        let message: String
        init(_ message: String) { self.message = message }
        var errorDescription: String? { message }
    }

    static func encode(deviceID: String, game: Data, state: Data?) -> Data {
        var out = Data(magic)
        out.append(version)
        let id = Data(deviceID.utf8.prefix(255))
        out.append(UInt8(id.count))
        out.append(id)
        func appendLength(_ n: Int) {
            var v = UInt32(n).littleEndian
            out.append(Data(bytes: &v, count: 4))
        }
        appendLength(game.count)
        out.append(game)
        appendLength(state?.count ?? 0)
        if let state { out.append(state) }
        return out
    }

    static func decode(_ data: Data, firmwareURL: URL) throws -> Contents {
        let bytes = [UInt8](data)
        let notASave = Failure(String(localized: "This isn't a Tamagotchi Pix save file."))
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
        let game = Data(try take(try length()))
        guard game.starts(with: Array("TMPXGM01".utf8)) else { throw notASave }
        let stateLength = try length()
        let state = stateLength > 0 ? Data(try take(stateLength)) : nil
        guard i == bytes.count else { throw notASave }
        let rom = try Data(contentsOf: firmwareURL, options: .mappedIfSafe)
        let session = state ?? Data()
        let valid = rom.withUnsafeBytes { r in
            game.withUnsafeBytes { g in
                session.withUnsafeBytes { s in
                    ios_pix_validate_save(r.bindMemory(to: UInt8.self).baseAddress, UInt32(r.count),
                                            g.bindMemory(to: UInt8.self).baseAddress, UInt32(g.count),
                                            s.bindMemory(to: UInt8.self).baseAddress, UInt32(s.count))
                }
            }
        }
        guard valid else { throw notASave }
        return Contents(deviceID: deviceID, game: game, state: state)
    }
}

extension PixPlayViewModel: ScreenRecordable {
    var audioFormat: AVAudioFormat? { engine?.audioFormat }

    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        engine?.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }

    func removeRecordingTap() {
        engine?.removeRecordingTap()
    }

    func recordingFrame(side: CGFloat) -> CGImage? {
        guard screenImage != nil else { return nil }
        return renderLCDSnapshot(image: screenImage, side: side)
    }
}
