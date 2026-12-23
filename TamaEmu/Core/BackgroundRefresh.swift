import BackgroundTasks
import Foundation
import Observation
import TamaCore
import UIKit

/// Runs on whatever schedule iOS grants a BGAppRefreshTask — no guarantee
/// of cadence, just "sometime, probably minutes to longer from now". Does
/// the same catch-up + call-check + publish the foreground path does, but
/// headless: never calls EmulatorEngine.start(), so there's no dedicated
/// thread and no audio engine spun up — just init()'s one-shot catch-up.
enum BackgroundRefresh {
    static let taskID = "com.fluorescente.TamaEmu.refresh"

    private static let activeLock = NSLock()
    private static var appIsActive = false

    /// Call once at app startup. `UIApplication.shared.applicationState`
    /// needs the main actor, but `run()`'s catch-up loop — and the
    /// `onCallDetected` closure it hands to EmulatorEngine, called from
    /// inside that loop — can't hop there without blocking a tight CPU
    /// loop, so foreground/background is tracked here instead, kept
    /// current by these two notifications and read with a plain lock from
    /// any thread.
    static func observeAppState() {
        let center = NotificationCenter.default
        center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: nil) { _ in
            activeLock.lock(); appIsActive = true; activeLock.unlock()
        }
        center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: nil) { _ in
            activeLock.lock(); appIsActive = false; activeLock.unlock()
        }
    }

    private static var isAppActive: Bool {
        activeLock.lock(); defer { activeLock.unlock() }
        return appIsActive
    }

    /// iOS only ever has one pending request per identifier — call this
    /// whenever backgrounding, and again after the task runs, so there's
    /// always one queued.
    static func scheduleNext() {
        let request = BGAppRefreshTaskRequest(identifier: taskID)
        try? BGTaskScheduler.shared.submit(request)
    }

    static func run() async {
        // iOS signals "your time is up" by cancelling this task. The
        // catch-up loops below are plain synchronous code that would never
        // notice on their own, so the handler flips a flag they poll.
        // Stopping promptly matters: a pass that overruns gets the whole
        // app suspended mid-save (or killed), which is exactly what used
        // to leave a Tama's clock hours behind -- the frozen pass resumed
        // whenever the app was next opened and saved as if no time had
        // passed in between.
        let expired = CancelFlag()
        let screens = await withTaskCancellationHandler {
            runPass(shouldAbort: { expired.isCancelled || isAppActive })
        } onCancel: {
            expired.cancel()
        }
        // First-gen and Tama-Go/Friends widget pictures are drawn with the
        // same SwiftUI views as their screenshots, which need the main
        // thread -- so the pass only collects their screens, and they're
        // drawn here once it's done.
        guard !expired.isCancelled else { return }
        await MainActor.run {
            for screen in screens { screen.publish() }
        }
        // The other devices get the caught-up copies.
        guard !expired.isCancelled else { return }
        await SyncManager.shared.uploadAfterBackgroundPass()
    }

    /// A Tama's screen after its catch-up, waiting to be drawn for the
    /// widget on the main thread.
    enum WidgetScreen {
        case firstGen(TamaDevice, P1ScreenState)
        case t7(TamaDevice, T7ScreenState)
        case v3(TamaDevice, V3ScreenState)

        /// Publish both variants from the same LCD state, including on background catch-up.
        @MainActor func publish() {
            func render(_ device: TamaDevice, _ snapshot: (Bool) -> CGImage?) {
                guard let full = snapshot(false), let home = snapshot(true) else { return }
                WidgetSharedState.publish(image: full, device: device, homeImage: home)
            }
            // The Devices drawer's calling mark follows the attention icon.
            switch self {
            case .firstGen(let d, let state):
                if !PetCalls.isHeard(d) {
                    let hasIcon = V1IconProfile.forDevice(d.modelID).slots.contains { $0.light == 7 && $0.asset == "P1IconAttention" }
                    PetCalls.set(hasIcon && state.icons[7], d)
                } else if state.lamps != 0 {
                    PetCalls.set(true, d)
                }
            case .t7(let d, let state): PetCalls.set(state.icons[9] != 0, d)
            case .v3(let d, let state): PetCalls.set(state.icons[9] != 0, d)
            }
            switch self {
            case .firstGen(let d, let state):
                render(d) { renderP1Snapshot(state: state, deviceID: d.modelID, scale: 2, widgetIconsOnly: $0) }
            case .t7(let d, let state):
                render(d) { renderT7Snapshot(state: state, isFriends: d.modelID == "tamagotchi-friends", scale: 2, widgetIconsOnly: $0) }
            case .v3(let d, let state):
                render(d) { renderV3Snapshot(state: state, scale: 2, widgetIconsOnly: $0) }
            }
        }
    }

    private static func runPass(shouldAbort: @escaping () -> Bool) -> [WidgetScreen] {
        var screens: [WidgetScreen] = []
        // Not a synced pet another device holds: that one plays it.
        let owned = ActiveDeviceLookup.allImported().filter {
            !DevicePauseState.isPaused($0) && SyncManager.mayRunInBackground($0.id)
        }
        guard !owned.isEmpty else { return screens }
        // The Smart replays far slower than the rest and always uses its
        // whole share, so it goes last and gets what the others leave.
        // Android: CatchUpWorker.
        let byCursor = BackgroundRefreshCursor.ordered(owned)
        let ordered = byCursor.filter { $0.family != .smart } + byCursor.filter { $0.family == .smart }

        // No UI is blocked here, unlike the foreground launch path, so this
        // can afford to catch up far more of the gap per wake-up — but now
        // the ~30s-ish BGAppRefreshTask ceiling has to be shared across
        // however many owned, unpaused Tamas need a pass. Each device gets
        // an even share of whatever is left (leaving slack under the real
        // ceiling), so a Tama that finishes early hands its unused time to
        // the ones after it; the cursor above is what keeps that fair
        // across repeated wake-ups.
        let passStart = DispatchTime.now().uptimeNanoseconds
        let totalBudget: TimeInterval = 25.0

        for (index, device) in ordered.enumerated() {
            // The player may have opened the app while this task was
            // queued or mid-run. If so, the foreground launch path's own
            // catch-up is the one that should run — it knows to stay
            // silent since the player is already looking at the screen,
            // unlike this headless pass, which exists specifically to
            // warn them *before* they do.
            guard !shouldAbort() else { return screens }
            let spent = Double(DispatchTime.now().uptimeNanoseconds - passStart) / 1_000_000_000
            let budget = (totalBudget - spent) / Double(ordered.count - index)
            guard budget > 0.25 else { return screens }

            // Skip (rather than wait for) a Tama something else is using
            // right now — that can only be the foreground, which will
            // catch it up itself. See EngineGate.
            let gate = EngineGate.gate(for: device)
            guard gate.acquire(timeout: 0.5) else { continue }
            if let screen = refresh(device, budget: budget, shouldAbort: shouldAbort) {
                screens.append(screen)
            }
            gate.release()

            BackgroundRefreshCursor.recordStoppedAfter(device)
        }
        return screens
    }

    /// ForegroundCatchUp's catch-up of one pet while the app is open: the
    /// same headless catch-up + save (no notification: the app is active).
    /// Caller holds its EngineGate, and publishes the returned screen on the
    /// main thread (the other families' pictures are already published).
    static func catchUpWhileOpen(_ device: TamaDevice, budget: TimeInterval, shouldAbort: @escaping () -> Bool) -> WidgetScreen? {
        refresh(device, budget: budget, shouldAbort: shouldAbort)
    }

    /// One Tama's headless catch-up + save. Caller holds its EngineGate.
    /// Returns the screen to draw for the widget, for the families whose
    /// picture can't be made here (see WidgetScreen).
    private static func refresh(_ device: TamaDevice, budget: TimeInterval, shouldAbort: @escaping () -> Bool) -> WidgetScreen? {
        let paths = SavePaths(device: device)
        // One alert per Tama per pass: a pass replays everything since the
        // last one, and a Yasashii (whose lamps stand in for the attention
        // icon) can start and stop calling several times in that stretch --
        // each used to post its own alert, arriving as a burst.
        var alreadyNotified = false
        let notifyCall = {
            if PetCalls.isHeard(device) { PetCalls.set(true, device) }
            guard !isAppActive, !alreadyNotified else { return }
            alreadyNotified = true
            NotificationScheduler.fireCallingNotification(device: device)
            // A real heads-up just went out — no need for the dumb
            // "it's been a while" reminder on top of it.
            ReminderNotificationScheduler.cancel()
        }

        switch device.family {
        case .ctama:
            guard let engine = try? EmulatorEngine(
                device: device,
                savePaths: paths,
                catchUpWallClockBudget: budget,
                shouldAbort: shouldAbort,
                onCallDetected: notifyCall
            ) else { return nil }
            // init() already ran its catch-up pass. Publish + save, then
            // let `engine` deallocate — it was never start()ed, so there's
            // no thread to stop and no concurrent writer for save() to
            // worry about, same as the foreground path's precondition.
            // save() records how far the pass really got, so a pass cut
            // short here (budget, expiry, the app being opened) leaves the
            // rest owed rather than forgotten.
            if let image = LCDImageBuilder.makeImage(from: engine.renderCurrentFrame(), width: 128, height: 128),
               !WidgetSharedState.isScreenOff(image) { // asleep: its last lit picture says more
                WidgetSharedState.publish(image: image, device: device)
            }
            engine.save()

        case .v1:
            // The widget picture needs P1ScreenView's artwork (SwiftUI),
            // so only the screen is read here; run() draws it.
            guard let romData = try? Data(contentsOf: paths.importedROMPath),
                  let savedState = try? Data(contentsOf: paths.v1StatePath),
                  let caughtUpTo = paths.lastSavedAt else { return nil }
            let owed = Date().timeIntervalSince(caughtUpTo)
            guard owed > 1 else { return nil }
            let romWords = V1EmulatorEngine.parseROM(romData)
            let result = V1EmulatorEngine.catchUp(
                romWords: romWords,
                from: savedState,
                backlogSeconds: owed,
                wallClockBudget: budget,
                shouldAbort: shouldAbort,
                onCallDetected: notifyCall
            )
            guard result.advancedSeconds > 0 else { return nil }
            try? paths.ensureDirectoriesExist()
            // Forward by exactly what was emulated — never "now". Stamping
            // "now" here is what made a P1's clock fall behind for good
            // whenever a pass ran out of time before closing the gap.
            if (try? result.state.write(to: paths.v1StatePath, options: .atomic)) != nil {
                paths.lastSavedAt = caughtUpTo.addingTimeInterval(result.advancedSeconds)
            }
            // Still inside the gate: peeking loads the state into the core.
            return V1EmulatorEngine.peekScreen(romWords: romWords, state: result.state).map { .firstGen(device, $0) }

        case .t7:
            // Widget picture: same as .v1 above. Calls come from the
            // attention icon (see ios_t7_attention_on).
            guard let romData = try? Data(contentsOf: paths.importedROMPath),
                  let savedState = try? Data(contentsOf: paths.t7StatePath),
                  let caughtUpTo = paths.lastSavedAt else { return nil }
            let savedEeprom = try? Data(contentsOf: paths.t7EepromPath)
            let owed = Date().timeIntervalSince(caughtUpTo)
            guard owed > 1 else { return nil }
            let result = T7EmulatorEngine.catchUp(
                romData: romData,
                eepromData: savedEeprom,
                from: savedState,
                figure: FigureLibrary.pluggedFigureData(for: device),
                backlogSeconds: owed,
                wallClockBudget: budget,
                shouldAbort: shouldAbort,
                onCallDetected: notifyCall
            )
            guard result.advancedSeconds > 0 else { return nil }
            try? paths.ensureDirectoriesExist()
            if (try? result.state.write(to: paths.t7StatePath, options: .atomic)) != nil {
                paths.lastSavedAt = caughtUpTo.addingTimeInterval(result.advancedSeconds)
            }
            if let eeprom = result.eeprom {
                try? eeprom.write(to: paths.t7EepromPath, options: .atomic)
            }
            return T7EmulatorEngine.peekScreen(romData: romData, eepromData: result.eeprom ?? savedEeprom, state: result.state)
                .map { .t7(device, $0) }

        case .t18:
            // Meets/On: the game's flash save and the session, like .t7's
            // two files. Its picture is a plain bitmap, so it's published
            // right here (no SwiftUI drawing needed, unlike .v1/.t7).
            guard let romData = try? Data(contentsOf: paths.importedROMPath),
                  let savedState = try? Data(contentsOf: paths.t18StatePath),
                  let caughtUpTo = paths.lastSavedAt else { return nil }
            let savedFlash = try? Data(contentsOf: paths.t18FlashPath)
            let owed = Date().timeIntervalSince(caughtUpTo)
            guard owed > 1 else { return nil }
            let result = T18EmulatorEngine.catchUp(
                romData: romData,
                flashData: savedFlash,
                from: savedState,
                backlogSeconds: owed,
                wallClockBudget: budget,
                shouldAbort: shouldAbort,
                onCallDetected: notifyCall
            )
            guard result.advancedSeconds > 0 else { return nil }
            try? paths.ensureDirectoriesExist()
            if let flash = result.flash {
                try? flash.write(to: paths.t18FlashPath, options: .atomic)
            }
            if (try? result.state.write(to: paths.t18StatePath, options: .atomic)) != nil {
                paths.lastSavedAt = caughtUpTo.addingTimeInterval(result.advancedSeconds)
            }
            if let screen = T18EmulatorEngine.peekScreen(romData: romData, flashData: result.flash ?? savedFlash, state: result.state) {
                PetCalls.set(screen.attention, device)
                if let image = screen.makeImage() { WidgetSharedState.publish(image: image, device: device) }
            }

        case .v3:
            // Connection V3: the EEPROM and the session, like .t7's two
            // files; its picture is drawn on the main thread like .t7's.
            guard let romData = try? Data(contentsOf: paths.importedROMPath),
                  let savedState = try? Data(contentsOf: paths.v3StatePath),
                  let caughtUpTo = paths.lastSavedAt else { return nil }
            let savedEeprom = try? Data(contentsOf: paths.v3EepromPath)
            let owed = Date().timeIntervalSince(caughtUpTo)
            guard owed > 1 else { return nil }
            let result = V3EmulatorEngine.catchUp(
                romData: romData,
                eepromData: savedEeprom,
                from: savedState,
                backlogSeconds: owed,
                wallClockBudget: budget,
                shouldAbort: shouldAbort,
                onCallDetected: notifyCall
            )
            guard result.advancedSeconds > 0 else { return nil }
            try? paths.ensureDirectoriesExist()
            if (try? result.state.write(to: paths.v3StatePath, options: .atomic)) != nil {
                paths.lastSavedAt = caughtUpTo.addingTimeInterval(result.advancedSeconds)
            }
            if let eeprom = result.eeprom {
                try? eeprom.write(to: paths.v3EepromPath, options: .atomic)
            }
            return V3EmulatorEngine.peekScreen(romData: romData, eepromData: result.eeprom ?? savedEeprom, state: result.state)
                .map { .v3(device, $0) }

        case .mix:
            // Tamagotchi m!x: the game save and the session, like .t18's
            // two files, and a plain bitmap published right here.
            guard let romData = try? Data(contentsOf: paths.importedROMPath),
                  let savedState = try? Data(contentsOf: paths.mixStatePath),
                  let caughtUpTo = paths.lastSavedAt else { return nil }
            let savedGame = try? Data(contentsOf: paths.mixGamePath)
            let owed = Date().timeIntervalSince(caughtUpTo)
            guard owed > 1 else { return nil }
            let result = MixEmulatorEngine.catchUp(
                romData: romData,
                gameData: savedGame,
                from: savedState,
                backlogSeconds: owed,
                wallClockBudget: budget,
                shouldAbort: shouldAbort,
                onCallDetected: notifyCall
            )
            guard result.advancedSeconds > 0 else { return nil }
            try? paths.ensureDirectoriesExist()
            if (try? result.state.write(to: paths.mixStatePath, options: .atomic)) != nil {
                paths.lastSavedAt = caughtUpTo.addingTimeInterval(result.advancedSeconds)
            }
            if let game = result.game {
                try? game.write(to: paths.mixGamePath, options: .atomic)
            }
            if let image = MixEmulatorEngine.peekScreen(romData: romData, gameData: result.game ?? savedGame, state: result.state)?.makeImage(),
               !WidgetSharedState.isScreenOff(image) {
                WidgetSharedState.publish(image: image, device: device)
            }

        case .smart:
            // Tamagotchi Smart: the game save and the session, like .t18's
            // two files, and a plain bitmap published right here.
            guard let romData = try? Data(contentsOf: paths.importedROMPath),
                  let savedState = try? Data(contentsOf: paths.smartStatePath),
                  let caughtUpTo = paths.lastSavedAt else { return nil }
            let savedGame = try? Data(contentsOf: paths.smartGamePath)
            let owed = Date().timeIntervalSince(caughtUpTo)
            guard owed > 1 else { return nil }
            let result = SmartEmulatorEngine.catchUp(
                romData: romData,
                gameData: savedGame,
                from: savedState,
                card: SmartCardLibrary.insertedData(for: device),
                backlogSeconds: owed,
                wallClockBudget: budget,
                shouldAbort: shouldAbort,
                onCallDetected: notifyCall
            )
            guard result.advancedSeconds > 0 else { return nil }
            try? paths.ensureDirectoriesExist()
            if (try? result.state.write(to: paths.smartStatePath, options: .atomic)) != nil {
                paths.lastSavedAt = caughtUpTo.addingTimeInterval(result.advancedSeconds)
            }
            if let game = result.game {
                try? game.write(to: paths.smartGamePath, options: .atomic)
            }
            if let image = SmartEmulatorEngine.peekScreen(romData: romData, gameData: result.game ?? savedGame, state: result.state)?.makeImage(),
               !WidgetSharedState.isScreenOff(image) {
                WidgetSharedState.publish(image: image, device: device)
            }

        case .pix:
            // Tamagotchi Pix: the game save and the session, like .t18's
            // two files, and a plain bitmap published right here.
            guard let romData = try? Data(contentsOf: paths.importedROMPath),
                  let savedState = try? Data(contentsOf: paths.pixStatePath),
                  let caughtUpTo = paths.lastSavedAt else { return nil }
            let savedGame = try? Data(contentsOf: paths.pixGamePath)
            let owed = Date().timeIntervalSince(caughtUpTo)
            guard owed > 1 else { return nil }
            let result = PixEmulatorEngine.catchUp(
                romData: romData,
                gameData: savedGame,
                from: savedState,
                backlogSeconds: owed,
                wallClockBudget: budget,
                shouldAbort: shouldAbort,
                onCallDetected: notifyCall
            )
            guard result.advancedSeconds > 0 else { return nil }
            try? paths.ensureDirectoriesExist()
            if (try? result.state.write(to: paths.pixStatePath, options: .atomic)) != nil {
                paths.lastSavedAt = caughtUpTo.addingTimeInterval(result.advancedSeconds)
            }
            if let game = result.game {
                try? game.write(to: paths.pixGamePath, options: .atomic)
            }
            if let image = PixEmulatorEngine.peekScreen(romData: romData, gameData: result.game ?? savedGame, state: result.state)?.makeImage() {
                WidgetSharedState.publish(image: image, device: device)
            }

        case .j2me:
            // A phone game works out the time away itself when it starts,
            // so there's nothing to catch up: Tamagotchi Monster is booted
            // at "now" just to read its attention icon, and not saved.
            // One alert per call: J2MEAlertState remembers the call was
            // already announced until the icon goes out or the game is
            // opened.
            guard device.modelID == "tamagotchi-monster",
                  let jar = try? Data(contentsOf: paths.importedROMPath),
                  let save = try? Data(contentsOf: paths.j2meSavePath),
                  case let clock = J2MEPlayViewModel.readClock(paths),
                  let result = J2MEEngine.checkAttention(jar: jar, save: save,
                                                         clockFloorMs: clock.floor, clockOffsetMs: clock.offset)
            else { return nil }
            if let image = result.image { WidgetSharedState.publish(image: image, device: device) }
            PetCalls.set(result.calling, device)
            if result.calling {
                if !J2MEAlertState.alerted(device) {
                    notifyCall()
                    if alreadyNotified { J2MEAlertState.setAlerted(true, device) }
                }
            } else {
                J2MEAlertState.setAlerted(false, device)
            }
            return nil

        case .tomomix:
            // No emulator: the rules engine plays the missed minutes in
            // milliseconds, so there's no budget to worry about. Its calls
            // are already scheduled as timed notifications
            // (TomomixNotifications), so none is fired from here.
            _ = TomomixStore.catchUp()
        }
        return nil
    }
}

/// A thread-safe "stop what you're doing" flag for a catch-up pass running
/// off the main thread. Catch-up loops poll it between batches of steps,
/// so a pass that's been superseded (page swiped away, app backgrounded,
/// the background task's time ran out) stops within milliseconds instead
/// of grinding on for the rest of its budget.
final class CancelFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var cancelled = false

    func cancel() {
        lock.lock(); cancelled = true; lock.unlock()
    }

    var isCancelled: Bool {
        lock.lock(); defer { lock.unlock() }
        return cancelled
    }
}

/// Makes sure only one thing at a time is loading, advancing, or saving a
/// given Tama's state: a foreground load/catch-up, the live engine, or a
/// headless BackgroundRefresh pass. Without it those could overlap -- e.g.
/// a background pass still mid-flight when the app is opened, or a
/// catch-up that was swiped away from but hadn't noticed yet -- and
/// whichever finished last would overwrite the other's save with an older
/// one. For the V1 and T7 families it's worse than a lost save: those
/// cores keep their state in C globals, so two users at once corrupt each
/// other's CPU state outright -- hence one gate per *family* there, but
/// one per device for CTama (each of its engines owns its own memory).
///
/// A plain semaphore rather than a lock on purpose: ownership is handed
/// from the background load task to the live engine and released later
/// from the main thread, which a thread-bound lock doesn't allow.
final class EngineGate: @unchecked Sendable {
    private static let registryLock = NSLock()
    private static var gates: [String: EngineGate] = [:]

    static func gate(for device: TamaDevice) -> EngineGate {
        let key: String
        switch device.family {
        case .ctama: key = "ctama." + device.id
        case .v1: key = "v1"
        case .t7: key = "t7"
        case .t18: key = "t18"
        case .v3: key = "v3"
        case .mix: key = "mix"
        case .smart: key = "smart"
        case .pix: key = "pix"
        case .j2me: key = "j2me"
        case .tomomix: key = "tomomix"
        }
        registryLock.lock(); defer { registryLock.unlock() }
        if let existing = gates[key] { return existing }
        let gate = EngineGate()
        gates[key] = gate
        return gate
    }

    private let semaphore = DispatchSemaphore(value: 1)
    private let waitLock = NSLock()
    private var waiting = 0

    /// False if the gate is still held by someone else after `timeout`.
    func acquire(timeout: TimeInterval) -> Bool {
        waitLock.lock(); waiting += 1; waitLock.unlock()
        defer { waitLock.lock(); waiting -= 1; waitLock.unlock() }
        return semaphore.wait(timeout: .now() + timeout) == .success
    }

    /// Someone is waiting for this gate right now (a page, the widget or
    /// the watch starting): ForegroundCatchUp stops and lets them have it.
    var isWanted: Bool {
        waitLock.lock(); defer { waitLock.unlock() }
        return waiting > 0
    }

    func release() {
        semaphore.signal()
    }
}

/// When the app comes to the front, every other pet catches up at the same
/// time, each family on its own core of the phone, so most are done before
/// they're swiped to (Salvador, Dec 2026). A family's core is one set of C
/// globals (one EngineGate), so its pets take turns; the color models each
/// have their own. Anyone else asking for a gate (a page starting, the
/// widget, the watch) makes that family stop at once; what was replayed is
/// saved, and the page catches up the rest. Leaving the app stops them all.
/// Android: ForegroundCatchUp.
enum ForegroundCatchUp {
    /// Under this much time away, a pet isn't worth booting here.
    private static let minimumAway: TimeInterval = 60
    /// Per pet; a page that wants it stops it long before.
    private static let budget: TimeInterval = 300
    private static let lock = NSLock()
    private static var running = CancelFlag()

    /// Worth catching up now: not paused, not another device's to play, and
    /// away long enough. Tamagotchi Monster works its time away out itself,
    /// so it's only looked at (`phoneGames`) for the Devices drawer.
    private static func isDue(_ device: TamaDevice, minimumAway: TimeInterval, phoneGames: Bool) -> Bool {
        guard device.family != .tomomix, !DevicePauseState.isPaused(device),
              SyncManager.mayRunInBackground(device.id) else { return false }
        if device.family == .j2me { return phoneGames && device.modelID == "tamagotchi-monster" }
        return Date().timeIntervalSince(SavePaths(device: device).lastSavedAt ?? Date()) > minimumAway
    }

    /// Another pet is waiting for the core `current` is playing on.
    static func anyoneDue(sharingWith current: TamaDevice, minimumAway: TimeInterval) -> Bool {
        let gate = EngineGate.gate(for: current)
        return ActiveDeviceLookup.allImported().contains {
            $0.id != current.id && EngineGate.gate(for: $0) === gate
                && isDue($0, minimumAway: minimumAway, phoneGames: false)
        }
    }

    /// The app came to the front, or the Devices drawer wants fresh
    /// pictures: catch up everyone but `current` (the page on screen, which
    /// does its own). `familyFree`: `current` isn't using its core, so the
    /// pets sharing it get their turn too; `onFamilyDone` is called once
    /// they've had it (not if this pass was replaced by another).
    @MainActor
    static func start(except current: TamaDevice?, familyFree: Bool = false,
                      minimumAway: TimeInterval = ForegroundCatchUp.minimumAway,
                      phoneGames: Bool = false, onFamilyDone: (@MainActor () -> Void)? = nil) {
        lock.lock()
        running.cancel()
        let flag = CancelFlag()
        running = flag
        lock.unlock()

        let currentGate = current.map { EngineGate.gate(for: $0) }
        var groups: [ObjectIdentifier: [TamaDevice]] = [:]
        for device in ActiveDeviceLookup.allImported() {
            guard device.id != current?.id,
                  isDue(device, minimumAway: minimumAway, phoneGames: phoneGames) else { continue }
            let gate = EngineGate.gate(for: device)
            if gate === currentGate, !familyFree { continue }
            groups[ObjectIdentifier(gate), default: []].append(device)
        }
        let drawer = DeviceRefresh.shared
        drawer.began(groups.values.flatMap { $0 }.map(\.id))
        for devices in groups.values {
            let sharesCurrent = devices.first.map { EngineGate.gate(for: $0) === currentGate } ?? false
            // Below the pages on purpose, though Xcode may warn that a page
            // waits for it: at .userInitiated these filled the threads that
            // pages start on, and the app froze for 20 s (Dec 2026).
            DispatchQueue.global(qos: .utility).async {
                for device in devices {
                    guard !flag.isCancelled else { break }
                    let gate = EngineGate.gate(for: device)
                    // Waits only for a replaced pass, or a page that is just
                    // stopping, to let go.
                    guard gate.acquire(timeout: 5) else { break }
                    let screen = BackgroundRefresh.catchUpWhileOpen(device, budget: budget) { flag.isCancelled || gate.isWanted }
                    let wanted = gate.isWanted
                    gate.release()
                    Task { @MainActor in
                        screen?.publish()
                        drawer.pictureChanged()
                        if !flag.isCancelled { drawer.ended([device.id]) }
                    }
                    if wanted { break }
                }
                Task { @MainActor in
                    guard !flag.isCancelled else { return }
                    drawer.ended(devices.map(\.id))
                    if sharesCurrent { onFamilyDone?() }
                }
            }
        }
    }

    /// The app left the front.
    @MainActor
    static func stopAll() {
        lock.lock(); running.cancel(); lock.unlock()
        DeviceRefresh.shared.began([])
    }
}

/// What the Devices drawer shows while pets catch up behind it: who is
/// still on it, when to read the pictures again, and who is calling.
/// Android: DeviceRefresh.
@MainActor
@Observable
final class DeviceRefresh {
    static let shared = DeviceRefresh()

    /// The drawer opened, its button was tapped, or it has been open for
    /// another minute.
    enum Reason {
        case opened, button, timer
        /// A pet this long away is worth catching up. For the timer, well
        /// under its minute: the last pass brought everyone up to then.
        var minimumAway: TimeInterval {
            switch self {
            case .opened: return 60
            case .button: return 1
            case .timer: return 30
            }
        }
    }

    /// Catching up now, or waiting for their turn.
    private(set) var working: Set<TamaDevice.ID> = []
    /// Goes up whenever a saved picture was replaced.
    private(set) var pictures = 0
    private(set) var calling: Set<TamaDevice.ID> = PetCalls.ids()

    fileprivate func began(_ ids: [TamaDevice.ID]) { working = Set(ids) }
    fileprivate func ended(_ ids: [TamaDevice.ID]) { working.subtract(ids) }
    func pictureChanged() { pictures += 1 }
    fileprivate func callsChanged() { calling = PetCalls.ids() }
}

/// Which pets are calling, for the mark on their card in the Devices
/// drawer. Toys with an attention icon: whether it's lit in their latest
/// picture. The color ones only sing, so there it means "called since you
/// last opened it" (isHeard); opening the page clears it. Any thread.
/// Android: PetCalls.
enum PetCalls {
    private static let key = "petCalls"
    private static let lock = NSLock()

    static func isHeard(_ device: TamaDevice) -> Bool {
        switch device.family {
        case .ctama, .mix, .smart, .pix: return true
        default: return device.modelID == "yasashii" // blinks its care buttons instead
        }
    }

    static func ids() -> Set<TamaDevice.ID> { Set(UserDefaults.standard.stringArray(forKey: key) ?? []) }

    static func set(_ calling: Bool, _ device: TamaDevice) {
        lock.lock()
        var all = ids()
        let changed = calling ? all.insert(device.id).inserted : all.remove(device.id) != nil
        if changed { UserDefaults.standard.set(all.sorted(), forKey: key) }
        lock.unlock()
        if changed { Task { @MainActor in DeviceRefresh.shared.callsChanged() } }
    }
}

/// Tamagotchi Monster's background alert: its attention icon stays lit
/// until the pet is cared for, so each check would find the same call
/// again. Remembers that this call was already announced; cleared when
/// a check finds the icon out or the game is opened.
enum J2MEAlertState {
    private static func key(_ device: TamaDevice) -> String { "j2meAlerted." + device.id }
    static func alerted(_ device: TamaDevice) -> Bool { UserDefaults.standard.bool(forKey: key(device)) }
    static func setAlerted(_ on: Bool, _ device: TamaDevice) {
        if on { UserDefaults.standard.set(true, forKey: key(device)) }
        else { UserDefaults.standard.removeObject(forKey: key(device)) }
    }
}
