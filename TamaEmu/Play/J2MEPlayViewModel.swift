import AVFoundation
import CoreGraphics
import Foundation
import Observation
import TamaCore

/// One phone game's page (Tamagotchi Monster). Simpler than the toys'
/// view models: the game reads the real clock itself when it starts, so
/// there is nothing to catch up, and its only save is its record store.
@MainActor
@Observable
final class J2MEPlayViewModel: SaveBackupHost {
    var selectedDevice: TamaDevice
    private(set) var screen: J2MEScreen?
    private(set) var errorMessage: String?
    private(set) var isLoading = false
    private(set) var isPaused: Bool
    /// Holding the screen (Premium): the game's clock runs at 2x.
    private(set) var isFastForwarding = false
    let linkPeerName: String? = nil

    private var engine: J2MEEngine?
    /// Running right now (GalleryViewModel.pressFromWidget).
    var engineIsLive: Bool { engine != nil }
    /// PetStats in one number; unreadable while it isn't running.
    var petStats: Int32 { engine?.petStats.latest ?? PetStats.unreadable }
    private var holdsGate = false
    private var startGeneration = 0
    @ObservationIgnored private var lastWidgetFrame = Date.distantPast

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
        guard !isPaused else { showSavedScreen(); return }
        startEngine()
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

    /// ⋯ "Fill Hearts". Kept while paused and applied as soon as play
    /// resumes. Only the Tamagotchi Monster's memory is mapped.
    var supportsHearts: Bool { selectedDevice.modelID == "tamagotchi-monster" }
    func fillHearts() {
        if let engine { engine.fillHearts() } else { heartsAwaitEngine = true }
    }
    private var heartsAwaitEngine = false

    func endFastForward() {
        guard isFastForwarding else { return }
        isFastForwarding = false
        engine?.setFastForward(false)
    }

    /// The game's clock when it last closed (`floor`, if fast-forward
    /// left it ahead), and its lasting lead from Settings → Speed
    /// (`offset`). The file holds "<floor>" or "<floor> <offset>".
    nonisolated static func readClock(_ paths: SavePaths) -> (floor: Int64?, offset: Int64) {
        guard let data = try? Data(contentsOf: paths.j2meClockPath),
              let text = String(data: data, encoding: .utf8) else { return (nil, 0) }
        let parts = text.split(whereSeparator: { $0 == " " || $0.isNewline })
        let floor = parts.first.flatMap { Int64($0) }
        let offset = parts.count > 1 ? Int64(parts[1]) ?? 0 : 0
        return (floor, max(0, offset))
    }

    /// "Resume All" in the Devices drawer, for a page that isn't on screen:
    /// unpaused the way togglePause() unpauses (the paused stretch is
    /// skipped), without starting its engine, which its page starts when
    /// it's opened. Android: Gallery.resumeAll.
    func resumeOffScreen() {
        guard isPaused, engine == nil else { return }
        isPaused = false
        DevicePauseState.setPaused(false, for: selectedDevice)
    }

    func togglePause() {
        isPaused.toggle()
        DevicePauseState.setPaused(isPaused, for: selectedDevice)
        if isPaused { stopEngine() } else { startEngine() }
    }

    func pressButton(_ button: InputController.Button) { engine?.input.press(button) }
    func releaseButton(_ button: InputController.Button) { engine?.input.release(button) }

    /// The phone's soft keys (their labels sit in the screen's bottom corners).
    func tapSoftKey(left: Bool) {
        let b: InputController.Button = left ? .tap : .k10
        engine?.input.press(b)
        engine?.input.release(b)
    }

    /// The paused page shows the last picture (the game only draws while running).
    private func showSavedScreen() {
        guard screen == nil,
              let url = WidgetSharedState.latestFramePath(for: selectedDevice),
              let src = CGImageSourceCreateWithURL(url as CFURL, nil),
              let image = CGImageSourceCreateImageAtIndex(src, 0, nil),
              let layout = J2MELayout.forImage(image) else { return }
        screen = J2MEScreen(image: image, cropped: Self.deviceShowing(image, layout: layout), seq: 0, layout: layout)
    }

    private static func deviceShowing(_ image: CGImage, layout: J2MELayout) -> Bool {
        var px = [UInt32](repeating: 0, count: layout.width * layout.height)
        guard let ctx = CGContext(data: &px, width: layout.width, height: layout.height, bitsPerComponent: 8,
                                  bytesPerRow: layout.width * 4, space: CGColorSpaceCreateDeviceRGB(),
                                  bitmapInfo: CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue)
        else { return false }
        ctx.draw(image, in: CGRect(x: 0, y: 0, width: layout.width, height: layout.height))
        return layout.deviceShowing(px)
    }

    private func startEngine() {
        let device = selectedDevice
        let paths = SavePaths(device: device)
        guard let jar = try? Data(contentsOf: paths.importedROMPath) else {
            errorMessage = String(localized: "Couldn't read this game's file.")
            return
        }
        startGeneration += 1
        let generation = startGeneration
        let gate = EngineGate.gate(for: device)
        isLoading = true
        Task.detached(priority: .userInitiated) { [weak self] in
            let held = gate.acquire(timeout: 15)
            let save = try? Data(contentsOf: paths.j2meSavePath)
            let clock = Self.readClock(paths)
            guard let self else { if held { gate.release() }; return }
            await self.finishStart(device: device, jar: jar, save: save, clock: clock,
                                   generation: generation, gate: gate, held: held)
        }
    }

    /// Second half of `startEngine`, back on the main actor once the gate
    /// and save file have been read off the main thread.
    private func finishStart(device: TamaDevice, jar: Data, save: Data?, clock: (floor: Int64?, offset: Int64),
                             generation: Int, gate: EngineGate, held: Bool) {
        guard startGeneration == generation else { if held { gate.release() }; return }
        // The spinner stays up until the first picture: with the
        // intro skipped, that's the pet, a fraction of a second on.
        let newEngine = J2MEEngine(onFrame: { [weak self] screen in
            guard let self, self.startGeneration == generation else { return }
            self.screen = screen
            self.isLoading = false
            self.publishWidgetFrameIfDue()
        }, onCall: {
            // Only alerts once the app is in the background, like every Tama.
            NotificationScheduler.fireCallingNotification(device: device)
        })
        let skipIntro = device.modelID == "tamagotchi-monster"
        if let why = newEngine.start(jar: jar, save: save, skipIntro: skipIntro,
                                     clockFloorMs: clock.floor, clockOffsetMs: clock.offset) {
            if held { gate.release() }
            errorMessage = why
            isLoading = false
            return
        }
        holdsGate = held
        if heartsAwaitEngine {
            newEngine.fillHearts()
            heartsAwaitEngine = false
        }
        engine = newEngine
        newEngine.setSpeed(AppSettings.wholeDeviceSpeed(for: device))
        errorMessage = nil
        // The player is looking at it now: a call still lit later is news.
        J2MEAlertState.setAlerted(false, device)
        PetCalls.set(false, device)
    }

    func stopEngine() {
        startGeneration += 1
        isLoading = false
        isFastForwarding = false
        guard let engine else { return }
        engine.stop()
        publishWidgetFrame()
        let paths = SavePaths(device: selectedDevice)
        try? paths.ensureDirectoriesExist()
        if let data = engine.close(), (try? data.write(to: paths.j2meSavePath, options: .atomic)) != nil {
            // Where the game's clock got to: ahead of real time by any
            // fast-forward, which the next start keeps (see J2MEEngine.start).
            try? Data("\(engine.gameClockMs) \(engine.speedOffsetMs)".utf8).write(to: paths.j2meClockPath, options: .atomic)
        }
        engine.release()
        paths.makeBackup(reason: .automatic)
        self.engine = nil
        if holdsGate {
            holdsGate = false
            EngineGate.gate(for: selectedDevice).release()
        }
    }

    func restartTama() {
        stopEngine()
        SavePaths(device: selectedDevice).makeBackup(reason: .beforeRestart)
        unpauseQuietly()
        startEngine()
    }

    private func unpauseQuietly() {
        guard isPaused else { return }
        isPaused = false
        DevicePauseState.setPaused(false, for: selectedDevice)
    }

    // MARK: - Saves

    func backupNow() {
        let running = engine != nil
        if running { stopEngine() }
        SavePaths(device: selectedDevice).makeBackup(reason: .manual)
        if running { startEngine() }
    }

    func restoreBackup(_ backup: SaveBackup) throws {
        stopEngine()
        try SavePaths(device: selectedDevice).restore(backup)
        unpauseQuietly()
        startEngine()
    }

    /// The record store as a file to keep or move.
    func prepareExportURL() -> URL? {
        let running = engine != nil
        if running { stopEngine() }
        defer { if running { startEngine() } }
        let paths = SavePaths(device: selectedDevice)
        guard let data = try? Data(contentsOf: paths.j2meSavePath) else { return nil }
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("SaveExport", isDirectory: true)
        try? FileManager.default.removeItem(at: folder)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let url = folder.appendingPathComponent("\(selectedDevice.title) save").appendingPathExtension("j2me")
        return (try? data.write(to: url, options: .atomic)) != nil ? url : nil
    }

    func importSave(from url: URL) throws {
        let accessing = url.startAccessingSecurityScopedResource()
        defer { if accessing { url.stopAccessingSecurityScopedResource() } }
        let data = try Data(contentsOf: url)
        guard data.count >= 8, data.prefix(4) == Data("RMS1".utf8) else {
            throw NSError(domain: "J2ME", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "This isn't a save from this game.")])
        }
        stopEngine()
        unpauseQuietly()
        defer { startEngine() }
        let paths = SavePaths(device: selectedDevice)
        try paths.ensureDirectoriesExist()
        paths.makeBackup(reason: .beforeImport)
        try data.write(to: paths.j2meSavePath, options: .atomic)
    }

    // MARK: - Pictures

    func screenshot() -> CGImage? { screen?.shownImage }

    func publishWidgetFrame() {
        lastWidgetFrame = Date()
        guard let image = screen?.image else { return }
        WidgetSharedState.publish(image: image, device: selectedDevice)
    }

    private func publishWidgetFrameIfDue() {
        if Date().timeIntervalSince(lastWidgetFrame) > TomomixViewModel.widgetFrameInterval { publishWidgetFrame() }
    }
}

extension J2MEPlayViewModel: ScreenRecordable {
    var audioFormat: AVAudioFormat? { engine?.audioFormat }
    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        engine?.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }
    func removeRecordingTap() { engine?.removeRecordingTap() }
    func recordingFrame(side: CGFloat) -> CGImage? { screen?.shownImage }
}
