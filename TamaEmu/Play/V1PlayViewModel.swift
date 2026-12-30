import AVFoundation
import CoreGraphics
import Foundation
import Observation
import TamaCore

/// Owns exactly one P1-era (TamaLib) Tama's engine lifecycle. Mirrors
/// PlayViewModel's shape (one instance per owned device, cached by
/// GalleryViewModel, construction cheap/side-effect free) but drives
/// V1EmulatorEngine instead of CTama's EmulatorEngine -- kept as its own
/// type rather than shared with PlayViewModel since the two cores have
/// almost nothing in common (no translation here -- P1 screens have no
/// text to translate). Pause, hold-to-fast-forward, screenshots and video
/// all mirror PlayViewModel's own. Save/resume, including catching up on time spent away, is
/// handled via V1EmulatorEngine's saveState()/start(savedState:)/
/// catchUp(_:).
@MainActor
@Observable
final class V1PlayViewModel: SaveBackupHost {
    var selectedDevice: TamaDevice
    private(set) var screenState: P1ScreenState = .blank
    private(set) var errorMessage: String?
    /// True while a resume's catch-up pass (time spent away) is running
    /// off the main thread -- the screen still shows the last saved
    /// frame during this (see WidgetSharedState in PlayViewModel's own
    /// equivalent), it just isn't live/interactive yet.
    private(set) var isLoading = false {
        didSet { if !isLoading { catchUpPercent = nil } }
    }
    /// How far the catch-up has come, 0-99, shown under "Catching up…"
    /// once a pass hasn't finished it; nil otherwise.
    private(set) var catchUpPercent: Int?
    /// Mirrors DevicePauseState, same as PlayViewModel's own: a paused
    /// Tama has no live engine and is skipped by catch-up, so no time
    /// passes for it at all until it's unpaused.
    private(set) var isPaused: Bool
    /// True while the screen is being held down -- see
    /// PlayViewModel.isFastForwarding. Never persisted.
    private(set) var isFastForwarding = false
    /// Who this Digimon is connected to (NearbyLinkSession /
    /// OnlineLinkSession), for the badge on its page; nil when not
    /// connected.
    private(set) var linkPeerName: String?
    /// Kept here, not only on the engine: the engine is rebuilt whenever
    /// the page comes back, and the connection should survive that.
    private var linkPort: LinkPort?
    /// Not heard: another toy it is connected with is on screen (LocalLink).
    var isQuiet = false { didSet { engine?.isQuiet = isQuiet } }

    /// Whether `screenState` has ever been given a real frame -- a paused
    /// Tama has no engine to supply one, so resumeIfNeeded() reads it
    /// from the save instead, once.
    private var hasShownFrame = false
    /// ScreenRecorder asks for a frame 30 times a second; a P1 screen
    /// changes a couple of times a second at most, so the last render is
    /// reused until the screen actually differs.
    private var recordingFrameCache: (state: P1ScreenState, image: CGImage)?

    /// When the widget's picture was last refreshed (see publishWidgetFrame).
    @ObservationIgnored private var lastWidgetFrame = Date.distantPast
    private var engine: V1EmulatorEngine?
    /// Running right now (GalleryViewModel.pressFromWidget).
    var engineIsLive: Bool { engine != nil }
    /// PetStats in one number; unreadable while it isn't running.
    var petStats: Int32 { engine?.petStats.latest ?? PetStats.unreadable }
    /// Bumped by stopEngine() and every startEngine() call -- a catch-up
    /// pass that finishes after being superseded (page swiped away,
    /// stopped, started again) checks this before applying its result,
    /// mirroring PlayViewModel's own startGeneration.
    private var startGeneration = 0
    /// Tells the in-flight catch-up (if any) to stop right away -- see
    /// PlayViewModel's own loadCancel.
    private var loadCancel: CancelFlag?
    /// Whether the live engine holds the V1 family's EngineGate -- see
    /// PlayViewModel's own holdsGate.
    private var holdsGate = false
    /// Real seconds the live engine's state was still behind when it
    /// started (a catch-up that couldn't quite finish). The live core
    /// keeps pace with real time from there, so the same amount is still
    /// owed when it stops -- stopEngine() back-dates lastSavedAt by it
    /// rather than stamping "now" and forgetting it.
    private var owedAtLiveStart: TimeInterval = 0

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

    /// Tapping the screen -- see PlayViewModel.togglePause().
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
            // Nothing is owed for the time spent paused -- see
            // startEngine(skippingPause:). The clock is left where it was
            // (players keep some Tamas on a deliberate offset); "Sync
            // Clock to Now" in ⋯ is the manual catch-up.
            startEngine(skippingPause: true)
        }
    }

    /// ⋯ "Sync Clock to Now": the Tama's clock jumps to the real time and
    /// nothing ages in between: a quick stop and restart with the clock set
    /// on the way back in. Never automatic (not on unpause).
    func syncClockToNow() {
        guard engine != nil, !isPaused else { return }
        stopEngine()
        startEngine(discardingGap: true, syncClock: true)
    }

    /// Plugs this Digimon's battle wire into a connection to another
    /// Digimon, or unplugs it (nil). Same as V3PlayViewModel.setLink.
    func setLink(port: LinkPort?, peerName: String?) {
        linkPort = port
        linkPeerName = peerName
        engine?.setLinkPort(port)
    }

    /// Holding the screen down. A no-op without a running engine.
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

    /// A Tama that's paused when the app opens has nothing on screen
    /// until it's unpaused -- so read what its save was showing. Waits
    /// its turn for the core like everything else (see EngineGate), and
    /// simply gives up if it can't get it.
    private func showSavedScreenIfNeeded() {
        guard !hasShownFrame else { return }
        hasShownFrame = true
        let paths = SavePaths(device: selectedDevice)
        let gate = EngineGate.gate(for: selectedDevice)
        Task.detached(priority: .userInitiated) { [weak self] in
            guard gate.acquire(timeout: 15) else { return }
            var screen: P1ScreenState?
            if let romData = try? Data(contentsOf: paths.importedROMPath),
               let state = try? Data(contentsOf: paths.v1StatePath) {
                screen = CoreCopy.run(gate.copy) { V1EmulatorEngine.peekScreen(romWords: V1EmulatorEngine.parseROM(romData), state: state) }
            }
            gate.release()
            guard let screen, let self else { return }
            await MainActor.run {
                // Unpaused in the meantime: the live engine owns the
                // screen now.
                guard self.isPaused, self.engine == nil else { return }
                self.screenState = screen
                // A paused Tama's widget shows this frozen screen too.
                self.publishWidgetFrame()
            }
        }
    }

    /// Stops the engine and persists its state -- stop() itself blocks
    /// until the stepping thread has actually exited, which saveState()
    /// depends on to read the core's state without a concurrent writer
    /// (see both methods' own doc comments on V1EmulatorEngine).
    func stopEngine() {
        startGeneration += 1  // invalidates any startEngine() catch-up still in flight
        loadCancel?.cancel()
        loadCancel = nil
        // Without this, backgrounding (or swiping away) while a catch-up
        // was still running left isLoading stuck on true forever -- and
        // resumeIfNeeded() refuses to start while it's set, so this Tama
        // stayed frozen on its last frame until the app was force-quit.
        isLoading = false
        isFastForwarding = false
        guard let engine else { return }
        engine.stop()
        AutoSave.finish()
        publishWidgetFrame()
        if let data = engine.saveState() {
            let paths = SavePaths(device: selectedDevice)
            try? paths.ensureDirectoriesExist()
            if (try? data.write(to: paths.v1StatePath, options: .atomic)) != nil {
                // Time spent fast-forwarding put this Tama's clock ahead
                // of real time by that much, so the save counts as caught
                // up to that far in the future -- the next time away is
                // shortened by it rather than the clock staying ahead.
                paths.lastSavedAt = Date().addingTimeInterval(engine.fastForwardExtraSeconds - owedAtLiveStart)
                // See PlayViewModel.stopEngine(): at most hourly, and
                // still inside the gate.
                paths.makeBackup(reason: .automatic)
            }
        }
        self.engine = nil
        if holdsGate {
            holdsGate = false
            EngineGate.gate(for: selectedDevice).release()
        }
    }

    /// Settings → Export Save: a copy of this Tama's save as one
    /// .v1save file (the live file never leaves the app, see
    /// PlayViewModel.prepareExportURL). Stops first so it is current.
    func prepareExportURL() -> URL? {
        let wasRunning = engine != nil
        if wasRunning { stopEngine() }
        defer { if wasRunning { startEngine() } }
        let paths = SavePaths(device: selectedDevice)
        guard let state = try? Data(contentsOf: paths.v1StatePath) else { return nil }
        let file = V1SaveFile.encode(deviceID: selectedDevice.modelID, state: state)
        let fm = FileManager.default
        let folder = fm.temporaryDirectory.appendingPathComponent("SaveExport", isDirectory: true)
        try? fm.removeItem(at: folder)
        let stamp = Date().formatted(.iso8601.year().month().day().dateSeparator(.dash))
        let name = "\(selectedDevice.title) \(stamp)".replacingOccurrences(of: "/", with: "-")
        let url = folder.appendingPathComponent(name).appendingPathExtension(V1SaveFile.fileExtension)
        do {
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            try file.write(to: url, options: .atomic)
            return url
        } catch {
            return nil
        }
    }

    /// Settings → Import Save: replaces this Tama with a .v1save from the
    /// same model (backed up first). Its clock carries on from now, like a
    /// restored backup.
    func importSave(from url: URL) throws {
        let accessing = url.startAccessingSecurityScopedResource()
        defer { if accessing { url.stopAccessingSecurityScopedResource() } }
        let save = try V1SaveFile.decode(try Data(contentsOf: url))
        guard DeviceCatalog.parse(save.deviceID).modelID == selectedDevice.modelID else {
            let from = DeviceCatalog.find(name: save.deviceID)?.modelTitle ?? String(localized: "another device")
            throw V1SaveFile.Failure(String(localized: "This save is from \(from), not \(selectedDevice.title)."))
        }
        stopEngine()
        if isPaused {
            isPaused = false
            DevicePauseState.setPaused(false, for: selectedDevice)
        }
        defer { startEngine() }
        let paths = SavePaths(device: selectedDevice)
        try paths.ensureDirectoriesExist()
        paths.makeBackup(reason: .beforeImport)
        try save.state.write(to: paths.v1StatePath, options: .atomic)
        paths.markSyncedNow()
    }

    /// stopEngine() is what writes this family's save, so a backup of
    /// "right now" is a stop, a snapshot, and a restart.
    func backupNow() {
        guard engine != nil else {
            SavePaths(device: selectedDevice).makeBackup(reason: .manual)
            return
        }
        stopEngine()
        SavePaths(device: selectedDevice).makeBackup(reason: .manual)
        startEngine()
    }

    /// Restart: like taking the battery out and back in. First-gen toys
    /// keep everything in RAM, so the game starts over from the
    /// beginning. Stops (which saves), backs that save up so Backups can
    /// undo this, then drops the CPU/RAM snapshot and boots fresh.
    func restartTama() {
        stopEngine()
        let paths = SavePaths(device: selectedDevice)
        paths.makeBackup(reason: .beforeRestart)
        try? FileManager.default.removeItem(at: paths.v1StatePath)
        if isPaused {
            isPaused = false
            DevicePauseState.setPaused(false, for: selectedDevice)
        }
        startEngine(discardingGap: true)
    }

    func restoreBackup(_ backup: SaveBackup) throws {
        stopEngine()
        try SavePaths(device: selectedDevice).restore(backup)
        // Same as PlayViewModel: restoring implies playing it.
        if isPaused {
            isPaused = false
            DevicePauseState.setPaused(false, for: selectedDevice)
        }
        startEngine()
    }

    func pressButton(_ button: InputController.Button) {
        engine?.input.press(button)
    }

    func releaseButton(_ button: InputController.Button) {
        engine?.input.release(button)
    }

    /// True while a live engine is running (not paused, not loading).
    var isLive: Bool { engine != nil && !isLoading && !isPaused }

    /// Bumped on every sensor tap, so the screen can wobble and buzz.
    private(set) var sensorTaps = 0

    /// One tap on the shell's tap sensor (V1IconProfile.hasTapSensor):
    /// from a tap on the page around the screen, or a shake of the phone. The press is held long
    /// enough for the toy to notice (see V1EmulatorEngine's timing).
    func tapSensor() {
        guard V1IconProfile.hasTapSensor(selectedDevice.modelID), let engine, isLive else { return }
        engine.input.press(.tap)
        engine.input.release(.tap)
        sensorTaps += 1
    }

    /// ⋯ "Fill Hearts". Applied by the engine between two steps; while
    /// paused, kept until play resumes.
    func fillHearts() {
        if let engine { engine.fillHearts() } else { heartsAwaitEngine = true }
    }
    private var heartsAwaitEngine = false

    /// Tap-an-icon shortcut; see V1IconProfile.tappableMenuLights.
    func openMenuIcon(light: Int) {
        guard let count = V1IconProfile.tappableMenuLights(for: selectedDevice.modelID) else { return }
        engine?.openMenuIcon(light: light, count: count)
    }

    // MARK: - Widget

    /// Keep the gallery picture and the widget's active icons in sync.
    func publishWidgetFrame() {
        lastWidgetFrame = Date()
        guard hasShownFrame else { return }
        BackgroundRefresh.WidgetScreen.firstGen(selectedDevice, screenState).publish()
    }

    private func publishWidgetFrameIfDue() {
        if Date().timeIntervalSince(lastWidgetFrame) > TomomixViewModel.widgetFrameInterval { publishWidgetFrame() }
    }

    // MARK: - Screenshot / video

    /// The screen as a picture, at the size it's drawn in the gallery.
    func screenshot() -> CGImage? {
        renderP1Snapshot(state: screenState, deviceID: selectedDevice.modelID)
    }

    /// Catch-up (if there's a saved state and real time has passed since
    /// it) runs off the main thread, same reason as PlayViewModel's own
    /// startEngine(): it can take real wall-clock time (bounded by
    /// catchUpWallClockBudget), and nothing should wait on it inside the
    /// UI's own call stack.
    ///
    /// `discardingGap` owes no time away at all (a restart, Sync Clock to
    /// Now). `skippingPause` is for unpausing: "frozen while paused" means none
    /// of the paused time counts as time away. The stamp is moved inside
    /// the gate, not before it, so a catch-up that was interrupted by the
    /// pause and is still writing its own progress can't overwrite it.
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
        NotificationScheduler.requestAuthorizationIfNeeded()

        Task.detached(priority: .userInitiated) { [weak self] in
            // The TamaLib core is a single set of C globals, so nothing
            // else may be using it while this runs -- not a background
            // refresh pass, and not an earlier catch-up that was swiped
            // away from and hasn't wound down yet. See EngineGate.
            let holdsGate = gate.acquire(timeout: 15)
            @Sendable func releaseGate() { if holdsGate { gate.release() } }
            guard !cancel.isCancelled else { releaseGate(); return }

            if discardingGap { paths.markSyncedNow() } else if skippingPause { paths.skipPause() }

            // Read only now, inside the gate: whoever held it a moment ago
            // may have just written a newer state and lastSavedAt.
            var state = try? Data(contentsOf: paths.v1StatePath)
            var caughtUpTo = CatchUpLimit.start(paths.lastSavedAt ?? Date(), for: device)
            let catchUpFrom = caughtUpTo
            var madeProgress = false
            if let loaded = state {
                let words = V1EmulatorEngine.parseROM(romData)
                var current = loaded
                // Keep going in budget-sized passes until it's really
                // caught up (or this page is no longer the one on screen)
                // rather than going live with a clock that's still behind.
                while !cancel.isCancelled {
                    let owed = Date().timeIntervalSince(caughtUpTo)
                    guard owed > 0.5 else { break }
                    let result = CoreCopy.run(gate.copy) { V1EmulatorEngine.catchUp(
                        romWords: words,
                        from: current,
                        backlogSeconds: owed,
                        wallClockBudget: Self.catchUpWallClockBudget,
                        shouldAbort: { cancel.isCancelled }
                    ) }
                    // No progress at all means the core couldn't load this
                    // state -- retrying would just spin.
                    guard result.advancedSeconds > 0 else { break }
                    current = result.state
                    caughtUpTo = caughtUpTo.addingTimeInterval(result.advancedSeconds)
                    madeProgress = true
                    // Short passes, so the percent under "Catching up…" moves.
                    guard let vm = self else { continue }
                    let percent = CatchUpLimit.percent(from: catchUpFrom, reached: caughtUpTo)
                    await MainActor.run { if vm.startGeneration == generation { vm.catchUpPercent = percent } }
                }
                state = current
            }

            // Persists the catch-up itself, not just the live session that
            // follows it -- so being superseded right here, or the app
            // being killed mid-play, doesn't throw the work away.
            func persistProgress() {
                guard madeProgress, let state else { return }
                if (try? state.write(to: paths.v1StatePath, options: .atomic)) != nil {
                    paths.lastSavedAt = caughtUpTo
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
                let newEngine = V1EmulatorEngine(copy: gate.copy, onFrame: { [weak self] state in
                    self?.screenState = state
                    self?.hasShownFrame = true
                    self?.publishWidgetFrameIfDue()
                }, onCallDetected: {
                    NotificationScheduler.fireCallingNotification(device: device)
                })
                // A saved state that can't be advanced at all (see the
                // loop above) has nothing meaningful owed -- only carry a
                // shortfall for a state that was actually being caught up.
                // Negative when the last session's fast-forwarding left
                // the clock ahead and not enough real time has passed
                // since to use that up -- still carried, so it isn't
                // forgotten. Capped so a phone whose own clock was set
                // back can't leave this Tama "ahead" by days.
                let owed = max(-3600, Date().timeIntervalSince(stateCaughtUpTo))
                self.owedAtLiveStart = (stateToLoad == nil || (owed > 0.5 && !didCatchUp)) ? 0 : owed
                newEngine.autoSaveTo = (SavePaths(device: device), self.owedAtLiveStart)
                guard newEngine.start(romData: romData, savedState: stateToLoad,
                                      setClockTo: GlobalClock.clockTime(for: device, syncingNow: syncClock)) else {
                    releaseGate()
                    self.errorMessage = String(localized: "Couldn't start this device's emulator core.")
                    self.isLoading = false
                    return
                }
                self.holdsGate = holdsGate
                self.errorMessage = nil
                self.isLoading = false
                self.engine = newEngine
                if self.heartsAwaitEngine {
                    newEngine.fillHearts()
                    self.heartsAwaitEngine = false
                }
                newEngine.setSpeed(AppSettings.wholeDeviceSpeed(for: self.selectedDevice))
                newEngine.setLinkPort(self.linkPort)
                newEngine.isQuiet = self.isQuiet
            }
        }
    }
}

extension V1PlayViewModel: ScreenRecordable {
    var audioFormat: AVAudioFormat? { engine?.audioFormat }

    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        engine?.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }

    func removeRecordingTap() {
        engine?.removeRecordingTap()
    }

    func recordingFrame(side: CGFloat) -> CGImage? {
        if let cached = recordingFrameCache, cached.state == screenState { return cached.image }
        guard let image = renderP1Snapshot(state: screenState, deviceID: selectedDevice.modelID) else { return nil }
        recordingFrameCache = (screenState, image)
        return image
    }
}

/// A first-gen Tama's save as one shareable file: "TAMAV1S", version,
/// the model's device id (a save only fits the ROM it came from), then
/// the core's state.
enum V1SaveFile {
    static let fileExtension = "v1save"
    private static let magic = Array("TAMAV1S".utf8)
    private static let version: UInt8 = 1

    struct Contents {
        var deviceID: String
        var state: Data
    }

    struct Failure: LocalizedError {
        let message: String
        init(_ message: String) { self.message = message }
        var errorDescription: String? { message }
    }

    static func encode(deviceID: String, state: Data) -> Data {
        var out = Data(magic)
        out.append(version)
        let id = Data(deviceID.utf8.prefix(255))
        out.append(UInt8(id.count))
        out.append(id)
        out.append(state)
        return out
    }

    static func decode(_ data: Data) throws -> Contents {
        let bytes = [UInt8](data)
        let notASave = Failure(String(localized: "This isn't a save file for this kind of device."))
        guard bytes.count > magic.count + 2, Array(bytes[0..<magic.count]) == magic else { throw notASave }
        guard bytes[magic.count] == version else {
            throw Failure(String(localized: "This save was made by a newer version of the app."))
        }
        let idLength = Int(bytes[magic.count + 1])
        let idStart = magic.count + 2
        guard bytes.count > idStart + idLength,
              let deviceID = String(bytes: bytes[idStart..<(idStart + idLength)], encoding: .utf8)
        else { throw notASave }
        return Contents(deviceID: deviceID, state: Data(bytes[(idStart + idLength)...]))
    }
}
