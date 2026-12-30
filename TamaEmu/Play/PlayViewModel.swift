import AVFoundation
import CoreGraphics
import Foundation
import Observation
import SwiftUI
import TamaCore

/// Owns exactly one Tama's engine lifecycle. One instance per owned device,
/// cached for the gallery's lifetime by GalleryViewModel — device identity
/// is fixed for this instance's whole life; there is no more
/// `switchToDevice`, because "switching" is now just which gallery page is
/// selected.
@MainActor
@Observable
final class PlayViewModel: SaveBackupHost, DownloadsHost {
    var selectedDevice: TamaDevice
    private(set) var lcdImage: CGImage?
    /// The screen's ambient glow color, recomputed only when `lcdImage`
    /// itself changes rather than on every SwiftUI re-render — this used to
    /// live inline in ScreenGlow's view body, which re-ran (and rebuilt a
    /// whole Core Image pipeline) on every unrelated state change, such as
    /// `isPaused` or `isLoading` toggling, even while the frame was
    /// unchanged.
    private(set) var lcdGlowColor: Color = .white
    private(set) var errorMessage: String?
    /// True while an engine load (catch-up included) is in flight off the
    /// main thread — the screen already shows the last known frame during
    /// this (see startEngine()), but it isn't live/interactive yet.
    private(set) var isLoading = false {
        didSet { if !isLoading { catchUpPercent = nil } }
    }
    /// How far the catch-up has come, 0-99, shown under "Catching up…"
    /// once a pass hasn't finished it; nil otherwise.
    private(set) var catchUpPercent: Int?
    /// Mirrors DevicePauseState, cached here so SwiftUI observes changes —
    /// a paused Tama is excluded from catch-up and, if it happens to be the
    /// visible page right now, its engine is stopped immediately so the
    /// screen visibly freezes.
    private(set) var isPaused: Bool
    /// The last translation of the LCD, shown as a floating bubble above
    /// the screen (TamaPageView) until it's dismissed — tapped away,
    /// auto-timed-out, or replaced by a new one.
    private(set) var translatedText: String?
    /// Bumped every time `translatedText` is assigned a fresh result,
    /// including a repeat of the exact same text — TamaPageView keys its
    /// 5-second auto-dismiss timer on this rather than on `translatedText`
    /// itself, so retranslating an unchanged screen still restarts the
    /// countdown instead of silently keeping the old one running.
    private(set) var translationID: UUID?
    private(set) var isTranslating = false
    /// The bubble is showing a failure reason, not a translation.
    private(set) var translationIsError = false
    /// Whether the live engine is currently running at the
    /// tap-and-hold fast-forward speed — purely a UI flag for the badge
    /// TamaPageView shows while held. Never persisted: losing the engine
    /// (background, swipe away) always comes back at normal speed.
    private(set) var isFastForwarding = false

    /// Who this Tama is currently connected to (NearbyLinkSession), for
    /// the badge on its page -- nil when not connected.
    private(set) var linkPeerName: String?
    /// Kept here rather than only on the engine: the engine is rebuilt
    /// every time this page comes back on screen, and the connection
    /// should survive that.
    private var linkPort: LinkPort?
    /// Not heard: another toy it is connected with is on screen (LocalLink).
    var isQuiet = false { didSet { engine?.isQuiet = isQuiet } }

    private var engine: EmulatorEngine?
    /// Running right now (GalleryViewModel.pressFromWidget).
    var engineIsLive: Bool { engine != nil }
    /// PetStats in one number; unreadable while it isn't running.
    var petStats: Int32 { engine?.petStats.latest ?? PetStats.unreadable }
    private var displayLink: CADisplayLink?
    private var displayTicker: DisplayTicker?
    /// Bumped by stopEngine() and every startEngine() call — a load that
    /// finishes after being superseded (stopped, paused, restarted again)
    /// checks this before applying its result, so it discards itself
    /// instead of resurrecting a stale engine.
    private var startGeneration = 0
    /// Tells the in-flight load (if any) to stop its catch-up pass right
    /// away rather than run out its budget — set alongside every
    /// startGeneration bump that supersedes it.
    private var loadCancel: CancelFlag?
    /// Whether the live engine currently holds this device's EngineGate
    /// (handed over by the load task that built it) — released once it has
    /// been stopped and saved.
    private var holdsGate = false

    /// Does NOT start the engine — construction is cheap and side-effect
    /// free (just a cached widget snapshot, if any) so the gallery can
    /// create a PlayViewModel for every owned device up front without
    /// spinning up N live engines. Only `resumeIfNeeded()`, called by the
    /// gallery exactly when a page actually becomes visible, starts it.
    init(device: TamaDevice) {
        selectedDevice = device
        isPaused = DevicePauseState.isPaused(device)
        // Shows the last real frame instantly instead of a black screen
        // once this page becomes visible, stale by however long it's been
        // since this Tama was last live, but immediately tells the user
        // their Tama is there rather than leaving them guessing.
        setLCDImage(WidgetSharedState.loadLastFrameImage(for: device))
    }

    /// The one place `lcdImage` is ever assigned — keeps `lcdGlowColor` in
    /// lockstep with it, computed exactly as often as the frame actually
    /// changes instead of on every view re-render.
    private func setLCDImage(_ image: CGImage?) {
        lcdImage = image
        lcdGlowColor = image?.vividGlowColor() ?? .white
    }

    /// Deletes one device's ROM/save data and any pause flag outright — the
    /// caller (GalleryViewModel) is responsible for stopping this device's
    /// engine first, since this is a plain disk operation with no engine
    /// awareness of its own.
    static func removeDeviceData(_ device: TamaDevice) {
        SavePaths(device: device).deleteAll()
        DevicePauseState.clear(device)
    }

    /// Tapping the LCD. Can only ever be called on the page currently on
    /// screen (nothing else has a way to trigger it), so it's safe to
    /// directly stop/restart this instance's own engine rather than asking
    /// the gallery whether this page is "the visible one."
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
        // Still catching up: startEngine() finishes that first, as the time
        // before the pause counts, then stays paused. Unpaused before it was
        // done, it goes on by itself.
        if isLoading, loadCancel != nil, engine == nil { return }
        if isPaused {
            stopEngine()
        } else {
            // "Frozen while paused" is literal: no time should be counted
            // as having passed during the pause, so startEngine() skips it
            // before bringing the engine back — otherwise catch-up would
            // measure the entire paused interval as a backlog to
            // fast-forward through, the opposite of what pausing means.
            // The Tama's own clock is NOT jumped to now: players keep some
            // Tamas on a deliberate offset (so bedtime lands when they can
            // play), and pausing must not undo that. "Sync Clock to Now"
            // in ⋯ is the manual way to catch the clock up.
            startEngine(skippingPause: true)
        }
    }

    /// Stops the emulator thread and audio entirely, after persisting
    /// state. Call when this page stops being visible (swiped away) or on
    /// scenePhase == .background for whichever page is currently visible.
    func stopEngine() {
        startGeneration += 1  // invalidates any startEngine() load still in flight
        loadCancel?.cancel()
        loadCancel = nil
        displayLink?.invalidate()
        displayLink = nil
        displayTicker = nil
        isFastForwarding = false
        // stop() must come first: it blocks until the emulator thread has
        // actually exited, which save() and renderCurrentFrame() both
        // depend on to safely read the Emu struct without a concurrent
        // writer.
        engine?.stop()
        if let engine, let image = LCDImageBuilder.makeImage(
            from: engine.renderCurrentFrame(), width: selectedDevice.lcdWidth, height: selectedDevice.lcdHeight
        ) {
            WidgetSharedState.publish(image: image, device: selectedDevice)
        }
        if let engine {
            engine.save()
            // Rides along with a save that was happening anyway -- at most
            // once an hour (see SavePaths.automaticBackupInterval), and
            // still inside the gate so nothing else can be half-way
            // through writing these files.
            SavePaths(device: selectedDevice).makeBackup(reason: .automatic)
        }
        engine = nil
        if holdsGate {
            holdsGate = false
            EngineGate.gate(for: selectedDevice).release()
        }
    }

    /// Call when this page becomes visible (swiped to) or on
    /// scenePhase == .active for whichever page is currently visible.
    /// A no-op if already running.
    func resumeIfNeeded() {
        guard engine == nil, !isPaused else { return }
        startEngine()
    }

    /// ⋯ "Random Tap" (4U, 4U+).
    func randomTap() { engine?.randomTap() }

    /// Plugs this Tama's infrared into a connection to another Tama, or
    /// unplugs it (nil). Takes effect right away if the Tama is running,
    /// otherwise the next time it starts.
    func setLink(port: LinkPort?, peerName: String?) {
        linkPort = port
        linkPeerName = peerName
        engine?.setLinkPort(port)
    }

    /// Tap-and-hold on the Tama's screen. A no-op while paused or loading
    /// — there's no running engine to speed up — or if already held.
    func beginFastForward() {
        guard !isPaused, !isFastForwarding, engine != nil else { return }
        isFastForwarding = true
        engine?.setFastForward(2.0)
    }

    /// Releasing the hold. Always safe to call, even if beginFastForward()
    /// above was skipped (e.g. the hold started while paused) — it's a
    /// no-op whenever isFastForwarding is already false.
    func endFastForward() {
        guard isFastForwarding else { return }
        isFastForwarding = false
        engine?.setFastForward(1.0)
    }

    func pressButton(_ button: InputController.Button) {
        engine?.input.press(button)
    }

    /// The Pocket Designer's screen: the area under the finger, 0 once it lifts.
    func touch(_ area: Int) {
        FriendScreen.used()
        engine?.touch.finger(on: area)
    }

    func releaseButton(_ button: InputController.Button) {
        engine?.input.release(button)
    }

    /// Pass-throughs to the live engine's audio for ScreenRecorder. Both
    /// are no-ops without a running engine — a page that's paused or
    /// mid-load has no audio to tap, so the record button never offers
    /// video in that state (see TamaGalleryView).
    var audioFormat: AVAudioFormat? { engine?.audioFormat }

    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        engine?.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }

    func removeRecordingTap() {
        engine?.removeRecordingTap()
    }

    /// Re-applies speed/stay-awake to the running engine right after a
    /// Settings change — these take effect immediately, no restart needed.
    func refreshSettings() {
        engine?.applySettings()
    }

    /// Soft reset: same ROM/flash/RAM, CPU state and clock back to the
    /// firmware's own boot vector. Distinct from removeDeviceData, which
    /// deletes everything.
    func restartTama() {
        guard engine != nil else { return }
        let paths = SavePaths(device: selectedDevice)
        pauseEngine { engine in
            // A restart loses the Tama's exact position and clock for
            // good -- keep a way back to the moment just before it.
            engine.save()
            paths.makeBackup(reason: .beforeRestart)
            engine.resetCPU()
        }
    }

    /// Runs an arbitrary action on the stopped engine (e.g. `setClock`)
    /// between stop and save/restart, for Settings actions that need
    /// direct engine access without exposing `engine` itself.
    func restartTamaClock(_ action: (EmulatorEngine) -> Void) {
        guard engine != nil else { return }
        pauseEngine(action)
    }

    /// ⋯ "Sync Clock to Now" (and Settings' Global Clock): jumps the
    /// clock straight to this Tama's time (Global Clock's), nothing aging
    /// in between. Does nothing without a running engine (paused); a
    /// Global Clock sync then waits for the next start.
    func syncClockToNow() {
        guard engine != nil else { return }
        let time = GlobalClock.now(for: selectedDevice)
        GlobalClock.markSynced(selectedDevice)
        restartTamaClock { engine in
            let now = Calendar.current.dateComponents([.hour, .minute, .second], from: time)
            _ = engine.setClock(hour: now.hour ?? 0, minute: now.minute ?? 0, second: now.second ?? 0)
        }
    }

    /// Runs `action` on the stopped engine now, or, while paused (no
    /// engine), right before the next one starts (Set Points, Your Name).
    func applyToEngine(_ action: @escaping (EmulatorEngine) -> Void) {
        if engine != nil {
            pauseEngine(action)
        } else {
            actionsAwaitingEngine.append(action)
        }
    }
    private var actionsAwaitingEngine: [(EmulatorEngine) -> Void] = []

    /// Path to this device's live flash/save image, if any exists yet.
    private var liveSaveURL: URL? {
        let path = SavePaths(device: selectedDevice).liveFlashPath
        return FileManager.default.fileExists(atPath: path.path) ? path : nil
    }

    /// Whether Settings' export action has anything to export -- a running
    /// engine always does (prepareExportURL() flushes it to disk first).
    var canExportSave: Bool {
        engine != nil || liveSaveURL != nil
    }

    /// A *copy* of the save, for the system's "save to Files" sheet, as
    /// one `.colorsave` file (see ColorSaveFile): the parts of the flash
    /// the game has written, plus the CPU/RAM snapshot.
    ///
    /// The snapshot matters: the flash only holds what the firmware last
    /// wrote to it, which can be days old. Everything since (age, hunger,
    /// the clock) lives in the snapshot; an export without it came back as
    /// the Tama from that last in-game write.
    ///
    /// Only the written parts of the flash, never the firmware: a save
    /// imported onto another build of the firmware (an English patch, a
    /// newer dump) must not bring the old game code and text back with it.
    ///
    /// Never hand that sheet the live file itself: it moves whatever it's
    /// given out of the app, which once left the Tama without its save.
    ///
    /// Briefly stops and restarts the engine around `save()` so the export
    /// is current to the moment of export -- `save()` itself isn't safe to
    /// call while the emulator thread might still be stepping.
    func prepareExportURL() -> URL? {
        if engine != nil { pauseEngine() }
        let paths = SavePaths(device: selectedDevice)
        guard let live = liveSaveURL, let flash = try? Data(contentsOf: live),
              let firmware = try? Data(contentsOf: paths.importedROMPath) else { return nil }
        let state = try? Data(contentsOf: paths.stateFilePath)
        let file = ColorSaveFile.encode(deviceID: selectedDevice.modelID, flash: flash,
                                        firmware: firmware, state: state)
        let fm = FileManager.default
        let folder = fm.temporaryDirectory.appendingPathComponent("SaveExport", isDirectory: true)
        try? fm.removeItem(at: folder)
        let stamp = Date().formatted(.iso8601.year().month().day().dateSeparator(.dash))
        let name = "\(selectedDevice.title) \(stamp)".replacingOccurrences(of: "/", with: "-")
        let url = folder.appendingPathComponent(name).appendingPathExtension(ColorSaveFile.fileExtension)
        do {
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            try file.write(to: url, options: .atomic)
            return url
        } catch {
            return nil
        }
    }

    /// Stops the engine, runs an optional action on it (e.g. a soft
    /// reset) between stop and save, saves, then restarts it — the common
    /// shape behind both a plain "flush to disk" and `restartTama()`.
    private func pauseEngine(_ between: (EmulatorEngine) -> Void = { _ in }) {
        displayLink?.invalidate()
        displayLink = nil
        displayTicker = nil
        guard let engine else { return }
        engine.stop()
        between(engine)
        engine.save()
        engine.start()
        beginDisplayTimer()
    }

    /// Replaces this Tama's save with an exported `.colorsave` (or an old
    /// bare `.sav`), keeping the firmware it has now -- mirrors the
    /// Android port's SaveTransfer.
    func importSave(from url: URL) throws {
        guard url.startAccessingSecurityScopedResource() else {
            throw CocoaError(.fileReadNoPermission)
        }
        defer { url.stopAccessingSecurityScopedResource() }
        // Read the whole file before touching anything, so a file that
        // can't be read leaves the current Tama exactly as it was.
        let imported = try Data(contentsOf: url)
        // The new flash is this Tama's own firmware with the save's
        // written parts laid over it, so the firmware it has now stays.
        let size = selectedDevice.romSize
        let firmware = DeviceDetector.padded(
            try Data(contentsOf: SavePaths(device: selectedDevice).importedROMPath), to: size)
        guard firmware.count == size else {
            throw ColorSaveFile.Failure(String(localized: "This Tama's firmware is missing or damaged."))
        }
        let flash: Data
        let state: Data?
        if ColorSaveFile.isColorSave(imported) {
            let save = try ColorSaveFile.decode(imported)
            guard DeviceCatalog.parse(save.deviceID).modelID == selectedDevice.modelID else {
                let from = DeviceCatalog.find(name: save.deviceID)?.modelTitle ?? String(localized: "another device")
                throw ColorSaveFile.Failure(String(localized: "This save is from \(from), not \(selectedDevice.title)."))
            }
            guard save.romSize == size else {
                throw ColorSaveFile.Failure(String(localized: "This isn't a save file for the \(selectedDevice.title)."))
            }
            flash = save.applied(to: firmware)
            state = save.state
        } else {
            // A bare flash image from earlier versions (the whole chip,
            // firmware included). Boots fresh from the game's own save.
            guard !imported.isEmpty, imported.count <= size else {
                throw ColorSaveFile.Failure(String(localized: "This isn't a save file for the \(selectedDevice.title)."))
            }
            flash = ColorSaveFile.legacyFlash(DeviceDetector.padded(imported, to: size),
                                              firmware: firmware, modelID: selectedDevice.modelID)
            state = nil
        }
        // The engine has to be fully stopped *before* the file is
        // replaced: stopping saves, and a save made afterwards could write
        // the old Tama's data straight back over the imported file.
        stopEngine()
        let paths = SavePaths(device: selectedDevice)
        try paths.ensureDirectoriesExist()
        paths.makeBackup(reason: .beforeImport)
        try flash.write(to: paths.liveFlashPath, options: .atomic)
        paths.deleteStateOnly()
        // The snapshot checks itself against the flash on load; one that
        // doesn't fit is refused and the Tama boots from its flash.
        if let state { try? state.write(to: paths.stateFilePath, options: .atomic) }
        // Replacing the save implies resuming play with it, regardless of
        // whatever pause state this Tama was in before.
        if isPaused {
            isPaused = false
            DevicePauseState.setPaused(false, for: selectedDevice)
        }
        paths.markSyncedNow()
        startEngine()
    }

    // MARK: - Downloads (DLC)

    /// Whether this kind of Tama has download slots at all.
    var supportsDownloads: Bool {
        DownloadStore.isSupported(deviceID: selectedDevice.modelID)
    }

    /// Downloads go straight into the running Tama's memory so it doesn't
    /// have to restart, or, while paused, into its saved game. Only a Tama
    /// that is still loading can't take them.
    var canChangeDownloads: Bool { !isLoading && (engine != nil || isPaused) }

    /// Backs this Tama up, then lets `body` change its flash image: the
    /// running game's, or, while paused, the saved one's (it stays paused).
    /// Nil if the save couldn't be opened.
    private func editDownloads<T>(_ body: (UnsafeMutableBufferPointer<UInt8>) -> T) -> T? {
        let device = selectedDevice
        let paths = SavePaths(device: device)
        var result: T?
        if engine != nil {
            pauseEngine { engine in
                // A way back to exactly how the Tama was before this.
                engine.save()
                paths.makeBackup(reason: .beforeDownloads)
                result = engine.editFlash(body)
            }
            return result
        }
        guard canChangeDownloads else { return nil }
        let gate = EngineGate.gate(for: device)
        guard gate.acquire(timeout: 5) else { return nil }
        defer { gate.release() }
        // Paused: loading it owes no time and runs nothing.
        guard let saved = try? EmulatorEngine(device: device, savePaths: paths, isPaused: true) else { return nil }
        paths.makeBackup(reason: .beforeDownloads)
        result = saved.editFlash(body)
        saved.save()
        return result
    }

    var downloadFilesHint: String {
        String(localized: "Choose download files (.jpg or .bin) made for the \(selectedDevice.title). For a set that comes in several parts, select all the parts together. \(selectedDevice.title) is backed up first.")
    }

    /// Every download slot on this Tama and what's in it.
    func downloadCategories() -> [DownloadCategory] {
        let id = selectedDevice.modelID
        if engine != nil {
            var result: [DownloadCategory] = []
            pauseEngine { engine in
                result = engine.readFlash { DownloadStore.categories(deviceID: id, image: $0) }
            }
            return result
        }
        // Paused (or not loaded yet): what's on disk is current, since
        // stopping saves.
        let paths = SavePaths(device: selectedDevice)
        let url = liveSaveURL ?? paths.importedROMPath
        guard let data = try? Data(contentsOf: url, options: .mappedIfSafe) else { return [] }
        return data.withUnsafeBytes {
            DownloadStore.categories(deviceID: id, image: $0.bindMemory(to: UInt8.self))
        }
    }

    /// Installs download files (.jpg/.bin) picked by the user. Each file
    /// gets its own result; one bad file doesn't stop the others.
    func installDownloads(from urls: [URL]) -> [DownloadInstallResult] {
        // Copy everything into the app first: the picked files are only
        // readable through their security scope, and the installer opens
        // them by plain path.
        let fm = FileManager.default
        let folder = fm.temporaryDirectory.appendingPathComponent("DownloadImport", isDirectory: true)
        try? fm.removeItem(at: folder)
        defer { try? fm.removeItem(at: folder) }
        var local: [URL] = []
        var unreadable: [DownloadInstallResult] = []
        for (i, url) in urls.enumerated() {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            let dir = folder.appendingPathComponent(String(i), isDirectory: true)
            let copy = dir.appendingPathComponent(url.lastPathComponent)
            do {
                try fm.createDirectory(at: dir, withIntermediateDirectories: true)
                try fm.copyItem(at: url, to: copy)
                local.append(copy)
            } catch {
                unreadable.append(DownloadInstallResult(
                    fileName: url.lastPathComponent, itemName: "", categoryLabel: nil,
                    failure: String(localized: "The file couldn't be read.")
                ))
            }
        }
        guard !local.isEmpty else { return unreadable }

        let id = selectedDevice.modelID
        let results = editDownloads { DownloadStore.install(deviceID: id, image: $0, files: local) }
            ?? local.map {
                DownloadInstallResult(
                    fileName: $0.lastPathComponent, itemName: "", categoryLabel: nil,
                    failure: String(localized: "\(selectedDevice.title) couldn't be opened.")
                )
            }
        return results + unreadable
    }

    /// Erases one download slot. Returns false if nothing was changed.
    @discardableResult
    func removeDownload(_ slot: DownloadSlot) -> Bool {
        let id = selectedDevice.modelID
        return editDownloads {
            DownloadStore.free(deviceID: id, image: $0, kind: slot.kind, index: slot.index)
        } ?? false
    }

    // MARK: - Backups

    func backupNow() {
        if engine != nil { pauseEngine() }
        SavePaths(device: selectedDevice).makeBackup(reason: .manual)
    }

    func restoreBackup(_ backup: SaveBackup) throws {
        stopEngine()
        try SavePaths(device: selectedDevice).restore(backup)
        // The backup's own last screen, straight away, rather than the
        // replaced Tama's lingering until the engine has loaded.
        setLCDImage(WidgetSharedState.loadLastFrameImage(for: selectedDevice))
        // Same as importing a save: restoring implies playing it.
        if isPaused {
            isPaused = false
            DevicePauseState.setPaused(false, for: selectedDevice)
        }
        startEngine()
    }

    private func beginDisplayTimer() {
        // In step with the screen, not on a timer of its own: a timer could
        // fire just after a refresh, so a new picture waited for the next
        // one. That wait counts in quick games (P's Jump Rope, Dec 2026).
        // Up to 120 looks a second on screens that can; a picture is only
        // built when the toy has drawn a new one.
        displayLink?.invalidate()
        let ticker = DisplayTicker { [weak self] in
            guard let self, let frame = self.engine?.latestFrame() else { return }
            self.setLCDImage(LCDImageBuilder.makeImage(from: frame, width: self.selectedDevice.lcdWidth, height: self.selectedDevice.lcdHeight))
        }
        let link = CADisplayLink(target: ticker, selector: #selector(DisplayTicker.tick))
        link.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
        link.add(to: .main, forMode: .default)
        displayTicker = ticker
        displayLink = link
    }

    /// Loading an engine runs catch-up synchronously inside its init() —
    /// and real-device throughput turned out to be far below what a
    /// previous fixed, blocking budget assumed (measured ~12x real time on
    /// an actual phone, not the ~230x Simulator figure the budget was
    /// originally sized against). No fixed synchronous budget can both
    /// keep launch instant AND make real progress at that throughput, so
    /// this runs entirely off the main thread instead of inside
    /// PlayViewModel's (and ultimately the UI's) call stack — the catch-up
    /// pass can take however long it actually needs without the app ever
    /// appearing to hang. A larger per-attempt budget is safe now that
    /// nothing is waiting on it.
    private nonisolated static let catchUpWallClockBudget: TimeInterval = 2.0

    private func startEngine(syncClockToNow: Bool = false, skippingPause: Bool = false) {
        stopEngine()
        startGeneration += 1
        let generation = startGeneration
        isLoading = true
        let device = selectedDevice
        let paths = SavePaths(device: device)
        let isPausedNow = isPaused
        let cancel = CancelFlag()
        loadCancel = cancel
        let gate = EngineGate.gate(for: device)
        NotificationScheduler.requestAuthorizationIfNeeded()

        Task.detached(priority: .userInitiated) { [weak self] in
            // Wait for anything else still touching this Tama's save — a
            // background refresh pass caught mid-flight by the app being
            // opened, or a previous load of this same page that was
            // superseded and is still saving its progress. Both stop
            // within moments once they notice, so this is normally
            // instant; the timeout only exists so a stuck holder can't
            // leave this page loading forever.
            let holdsGate = gate.acquire(timeout: 15)
            @Sendable func releaseGate() { if holdsGate { gate.release() } }

            guard !cancel.isCancelled else { releaseGate(); return }
            if skippingPause { paths.skipPause() }
            let result = Result {
                try EmulatorEngine(
                    device: device,
                    savePaths: paths,
                    catchUpWallClockBudget: Self.catchUpWallClockBudget,
                    isPaused: isPausedNow,
                    // This engine's catch-up pass runs because the player
                    // just opened (or unpaused) the app — any call it
                    // detects is about to be visible on screen within
                    // moments, so a notification for it would just be
                    // noise. A call during live play afterwards still
                    // notifies normally (see checkCallDetection).
                    notifyOnCatchUpCalls: false,
                    shouldAbort: { cancel.isCancelled },
                    onCallDetected: {
                        NotificationScheduler.fireCallingNotification(device: device)
                    }
                )
            }
            switch result {
            case .success(let newEngine):
                // A single pass only gets catchUpWallClockBudget's worth of
                // compute, so a gap bigger than that leaves time still owed
                // (see EmulatorEngine.canContinueCatchUp) — keep running
                // further passes, still off the main thread, for as long as
                // this page is the one actually on screen. Without this, a
                // big gap used to only get chipped away at one visit at a
                // time, needing several swipes away and back to finish.
                let behindAtFirst = newEngine.secondsBehind
                while newEngine.canContinueCatchUp, !cancel.isCancelled {
                    // Short passes, so the percent under "Catching up…" moves.
                    if let vm = self, behindAtFirst > 0 {
                        let percent = max(0, min(99, Int((behindAtFirst - newEngine.secondsBehind) / behindAtFirst * 100)))
                        await MainActor.run { if vm.startGeneration == generation { vm.catchUpPercent = percent } }
                    }
                    newEngine.continueCatchUp(wallClockBudget: Self.catchUpWallClockBudget)
                }
                guard !cancel.isCancelled, let self else {
                    // Superseded while this was loading (stopped, paused,
                    // restarted) — this engine never started running, so
                    // just persist whatever catch-up progress it made and
                    // let it go. Still inside the gate, so whoever loads
                    // this Tama next sees this save, not a half-written one.
                    newEngine.save()
                    ForegroundCatchUp.clearIfDeleted(device)
                    releaseGate()
                    return
                }
                // Sync Clock to Now, or a Global Clock sync this Tama still
                // owes (taken only for a live start, not a paused one).
                let clockTime = isPausedNow && !syncClockToNow
                    ? nil
                    : GlobalClock.clockTime(for: device, syncingNow: syncClockToNow)
                if let clockTime {
                    // The engine's thread hasn't started yet, so writing the
                    // clock registers directly is safe here.
                    let now = Calendar.current.dateComponents([.hour, .minute, .second], from: clockTime)
                    newEngine.setClock(hour: now.hour ?? 0, minute: now.minute ?? 0, second: now.second ?? 0)
                }
                let image = LCDImageBuilder.makeImage(
                    from: newEngine.renderCurrentFrame(), width: device.lcdWidth, height: device.lcdHeight
                )
                await MainActor.run {
                    guard self.startGeneration == generation else {
                        newEngine.save()
                        ForegroundCatchUp.clearIfDeleted(device)
                        releaseGate()
                        return
                    }
                    if let image {
                        WidgetSharedState.publish(image: image, device: device)
                        // Shows the real post-catch-up frame the instant
                        // loading ends, rather than leaving the stale
                        // cached snapshot on screen until the display timer
                        // happens to notice a pixel change.
                        self.setLCDImage(image)
                    }
                    // Paused while it caught up: it goes no further.
                    if self.isPaused, !isPausedNow {
                        newEngine.save()
                        ForegroundCatchUp.clearIfDeleted(device)
                        releaseGate()
                        self.errorMessage = nil
                        self.isLoading = false
                        return
                    }
                    newEngine.setLinkPort(self.linkPort)
                    newEngine.isQuiet = self.isQuiet
                    // Thread not started yet: safe to write directly.
                    for action in self.actionsAwaitingEngine { action(newEngine) }
                    self.actionsAwaitingEngine = []
                    newEngine.start()
                    self.engine = newEngine
                    // The live engine keeps the gate from here; stopEngine()
                    // gives it back once the engine is stopped and saved.
                    self.holdsGate = holdsGate
                    self.errorMessage = nil
                    self.isLoading = false
                    self.beginDisplayTimer()
                }
            case .failure(let error):
                releaseGate()
                guard let self else { return }
                await MainActor.run {
                    guard self.startGeneration == generation else { return }
                    self.errorMessage = error.localizedDescription
                    self.isLoading = false
                }
            }
        }
    }

    // MARK: - Translation

    /// One-shot: grabs whatever's on the LCD right now and translates it
    /// once. Tapping the button again while a translation is already in
    /// flight is a no-op rather than queuing a second request.
    @available(iOS 27.0, *)
    func translateNow() {
        guard !isTranslating, let lcdImage else { return }
        runTranslation(on: lcdImage)
    }

    /// .detached, not a plain Task — a plain Task created from this
    /// MainActor-isolated method would inherit MainActor, and a
    /// translator's actual network/model call runs synchronously on
    /// whatever thread calls it, which would freeze the whole app's UI for
    /// the duration (confirmed on-device while prototyping this).
    /// Detaching keeps that work off the main thread; only the property
    /// writes below hop back.
    @available(iOS 27.0, *)
    private func runTranslation(on image: CGImage) {
        isTranslating = true
        let cloudAPIKey = AppSettings.liveTranslationUsesCloud ? KeychainStore.read() : nil
        Task.detached { [weak self] in
            let text: String?
            let isError: Bool
            if let cloudAPIKey, !cloudAPIKey.isEmpty {
                // A failed cloud request now says why in the bubble
                // (timed out, busy, bad key...) instead of the spinner
                // just stopping with nothing shown.
                switch await CloudTranslator.translate(image, apiKey: cloudAPIKey) {
                case .success(let translated):
                    text = translated
                    isError = false
                case .failure(let error):
                    text = error.message
                    isError = true
                }
            } else {
                text = await ScreenTranslator.translate(image)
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
}

extension PlayViewModel: ScreenRecordable {
    func recordingFrame(side: CGFloat) -> CGImage? {
        guard let lcdImage else { return nil }
        return renderLCDSnapshot(image: lcdImage, side: side)
    }
}

/// The one-file export format for a color Tama: the parts of the flash
/// the game has written, plus, optionally, the CPU/RAM snapshot
/// (`state_save`'s `.state` file). Layout (little-endian):
///   "TAMACTSV", version (1 byte), device id length (1 byte) + UTF-8 id,
///   flash size (4 bytes), block count (4 bytes), then per block its
///   offset (4 bytes) + 8 KiB of flash, then state length (4 bytes,
///   0 = none) + bytes.
/// A block is written when it differs from the exporting Tama's own
/// firmware file: that file is what its flash started as, so those are
/// exactly the parts the game (or Downloads) changed. The firmware itself
/// never travels, so an import keeps whichever firmware the receiving
/// Tama has. When both have the same firmware the result is the exact
/// flash the snapshot was made on, and it loads; on a different build
/// the snapshot's flash check refuses it and the Tama boots from its
/// game save instead.
enum ColorSaveFile {
    static let fileExtension = "colorsave"
    static let blockSize = 0x2000
    private static let magic = Array("TAMACTSV".utf8)
    private static let version: UInt8 = 1

    struct Contents {
        var deviceID: String
        var romSize: Int
        var blocks: [(offset: Int, bytes: Data)]
        var state: Data?

        func applied(to firmware: Data) -> Data {
            var flash = firmware
            for block in blocks {
                flash.replaceSubrange(block.offset..<(block.offset + block.bytes.count), with: block.bytes)
            }
            return flash
        }
    }

    struct Failure: LocalizedError {
        let message: String
        init(_ message: String) { self.message = message }
        var errorDescription: String? { message }
    }

    static func isColorSave(_ data: Data) -> Bool {
        data.count >= magic.count && Array(data.prefix(magic.count)) == magic
    }

    /// An old whole-chip `.sav`: on the Plus Color the game's save is the
    /// top 64 KiB (its parameter sectors), so only that is taken and the
    /// rest stays this Tama's firmware. Other models keep the whole image
    /// as before: their saves are spread over the chip (Downloads, album,
    /// parameter sectors) and no list of those areas has been checked.
    static func legacyFlash(_ image: Data, firmware: Data, modelID: String) -> Data {
        guard modelID.hasPrefix("plus-color"), image.count == firmware.count, image.count > 0x10000 else { return image }
        var flash = firmware
        let top = image.count - 0x10000
        flash.replaceSubrange(top..<image.count, with: image[top...])
        return flash
    }

    static func encode(deviceID: String, flash: Data, firmware: Data, state: Data?) -> Data {
        var out = Data(magic)
        out.append(version)
        let id = Data(deviceID.utf8.prefix(255))
        out.append(UInt8(id.count))
        out.append(id)
        func appendU32(_ n: Int) {
            var v = UInt32(n).littleEndian
            out.append(Data(bytes: &v, count: 4))
        }
        let base = DeviceDetector.padded(firmware, to: flash.count)
        var changed: [Int] = []
        var offset = 0
        while offset < flash.count {
            let end = min(offset + blockSize, flash.count)
            if base.count < end || flash[offset..<end] != base[offset..<end] { changed.append(offset) }
            offset += blockSize
        }
        appendU32(flash.count)
        appendU32(changed.count)
        for offset in changed {
            appendU32(offset)
            out.append(flash[offset..<min(offset + blockSize, flash.count)])
        }
        appendU32(state?.count ?? 0)
        if let state { out.append(state) }
        return out
    }

    static func decode(_ data: Data) throws -> Contents {
        let bytes = [UInt8](data)
        let notASave = Failure(String(localized: "This isn't a Tamagotchi save file."))
        var i = 0
        func take(_ n: Int) throws -> ArraySlice<UInt8> {
            guard n >= 0, i + n <= bytes.count else { throw notASave }
            defer { i += n }
            return bytes[i..<(i + n)]
        }
        func u32() throws -> Int {
            let b = try take(4)
            return b.reversed().reduce(0) { $0 << 8 | Int($1) }
        }
        guard Array(try take(magic.count)) == magic else { throw notASave }
        guard try take(1).first == version else {
            throw Failure(String(localized: "This save was made by a newer version of the app."))
        }
        let idLength = Int(try take(1).first!)
        guard let deviceID = String(bytes: try take(idLength), encoding: .utf8) else { throw notASave }
        let romSize = try u32()
        let count = try u32()
        guard romSize > 0, romSize % blockSize == 0, count <= romSize / blockSize else { throw notASave }
        var blocks: [(offset: Int, bytes: Data)] = []
        for _ in 0..<count {
            let offset = try u32()
            guard offset % blockSize == 0, offset + blockSize <= romSize else { throw notASave }
            blocks.append((offset, Data(try take(blockSize))))
        }
        let stateLength = try u32()
        let state = stateLength > 0 ? Data(try take(stateLength)) : nil
        return Contents(deviceID: deviceID, romSize: romSize, blocks: blocks, state: state)
    }
}

/// What the display link calls: it keeps its target alive, so the target is
/// this and not the view model.
@MainActor
private final class DisplayTicker: NSObject {
    private let onTick: () -> Void
    init(_ onTick: @escaping () -> Void) { self.onTick = onTick }
    @objc func tick() { onTick() }
}
