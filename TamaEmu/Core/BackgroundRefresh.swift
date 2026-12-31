import BackgroundTasks
import Foundation
import Observation
import os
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
            !$0.isStation && !DevicePauseState.isPaused($0) && SyncManager.mayRunInBackground($0.id)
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
            guard gate.acquire(timeout: 0.5, asWorker: true) else { continue }
            guard gate.isFor(device) else { gate.release(); continue }
            let started = Date()
            if let screen = refreshKeepingForecast(device, budget: budget, shouldAbort: shouldAbort) {
                screens.append(screen)
            }
            if !isAppActive {
                NextCallAlerts.renew(device, budget: budget - Date().timeIntervalSince(started), shouldAbort: shouldAbort)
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
        refreshKeepingForecast(device, budget: budget, shouldAbort: shouldAbort)
    }

    /// Time away played on the save doesn't change when it calls next.
    private static func refreshKeepingForecast(_ device: TamaDevice, budget: TimeInterval, shouldAbort: @escaping () -> Bool) -> WidgetScreen? {
        let paths = SavePaths(device: device)
        let old = paths.lastSavedAt
        let screen = refresh(device, budget: budget, shouldAbort: shouldAbort)
        if let old, let new = paths.lastSavedAt, new != old { NextCallAlerts.advanced(device, from: old, to: new) }
        return screen
    }

    /// One Tama's headless catch-up + save. Caller holds its EngineGate.
    /// Returns the screen to draw for the widget, for the families whose
    /// picture can't be made here (see WidgetScreen).
    private static func refresh(_ device: TamaDevice, budget: TimeInterval, shouldAbort: @escaping () -> Bool) -> WidgetScreen? {
        let before = CoreCopy.enter(EngineGate.gate(for: device).copy); defer { CoreCopy.enter(before) }
        let paths = SavePaths(device: device)
        // One alert per Tama per pass: a pass replays everything since the
        // last one, and a Yasashii (whose lamps stand in for the attention
        // icon) can start and stop calling several times in that stretch --
        // each used to post its own alert, arriving as a burst.
        var alreadyNotified = false
        // This stretch's call was worked out ahead: iOS shows its alert.
        let announced = NextCallAlerts.hasAnnounced(device)
        let notifyCall = {
            if PetCalls.isHeard(device) { PetCalls.set(true, device) }
            guard !isAppActive, !alreadyNotified, !announced else { return }
            alreadyNotified = true
            NotificationScheduler.fireCallingNotification(device: device)
            // A real heads-up just went out — no need for the dumb
            // "it's been a while" reminder on top of it.
            ReminderNotificationScheduler.cancel()
        }
        // Growing up is news of its own, beside a call.
        var alreadyGrown = false
        let growthAnnounced = NextCallAlerts.hasAnnouncedGrowth(device)
        let watch = CatchUpWatch {
            guard !isAppActive, !alreadyGrown, !growthAnnounced else { return }
            alreadyGrown = true
            NotificationScheduler.fireGrownNotification(device: device)
            ReminderNotificationScheduler.cancel()
        }
        // Still calling for what it called for when the player left: they
        // know, so only the drawer's mark. (The other toys' icons say so.)
        let stillCalling = {
            if PetCalls.isHeard(device) { PetCalls.set(true, device) }
        }

        switch device.family {
        case .ctama:
            guard let engine = try? EmulatorEngine(
                device: device,
                savePaths: paths,
                catchUpWallClockBudget: budget,
                shouldAbort: shouldAbort,
                onStillCalling: stillCalling,
                watch: watch,
                onCallDetected: notifyCall
            ) else { return nil }
            // init() already ran its catch-up pass. Publish + save, then
            // let `engine` deallocate — it was never start()ed, so there's
            // no thread to stop and no concurrent writer for save() to
            // worry about, same as the foreground path's precondition.
            // save() records how far the pass really got, so a pass cut
            // short here (budget, expiry, the app being opened) leaves the
            // rest owed rather than forgotten.
            if let image = LCDImageBuilder.makeImage(from: engine.renderCurrentFrame(), width: device.lcdWidth, height: device.lcdHeight),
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
                watch: watch,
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
                watch: watch,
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
                watch: watch,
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
                watch: watch,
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
                onStillCalling: stillCalling,
                watch: watch,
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
                onStillCalling: stillCalling,
                watch: watch,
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
                onStillCalling: stillCalling,
                watch: watch,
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
                    if alreadyNotified || announced { J2MEAlertState.setAlerted(true, device) }
                }
            } else {
                J2MEAlertState.setAlerted(false, device)
            }
            // It grew up if the pet as it was left is another monster than
            // now. Nothing is saved, so that's told once per save.
            if result.character > 0, let left = NextCallAlerts.savedAt(device), !J2MEAlertState.toldGrown(device, since: left),
               let before = J2MEEngine.checkAttention(jar: jar, save: save, clockFloorMs: clock.floor,
                                                      clockOffsetMs: clock.offset, at: left)?.character,
               before > 0, before != result.character {
                if !isAppActive, !growthAnnounced {
                    NotificationScheduler.fireGrownNotification(device: device)
                    ReminderNotificationScheduler.cancel()
                }
                J2MEAlertState.setToldGrown(device, since: left)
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
/// What a catch-up tells while it plays time away: that the pet grew up
/// (baby to child, and so on), and to NextCallAlerts, which plays a copy
/// ahead, when it first calls and grows up. Android: catch_up_look in host.c.
final class CatchUpWatch {
    /// Set for looking ahead: once a call is found, how many seconds in to
    /// stop looking for a growing up.
    private let enough: TimeInterval?
    private let onGrown: () -> Void
    /// The pet's age group as last known, and at the last look.
    private var stage: Int32 = 0
    private var seen: Int32 = 0
    private var called = false
    /// Seconds into the catch-up.
    private(set) var callAt: TimeInterval?
    private(set) var grewAt: TimeInterval?

    init(enough: TimeInterval? = nil, onGrown: @escaping () -> Void = {}) {
        self.enough = enough
        self.onGrown = onGrown
    }

    func heardCall() { called = true }

    /// Every catch-up loop, a few times a second or so. `now`: the age group
    /// (ios_*_stage), 0 if it's an egg or can't be read. True: looking ahead
    /// has found what it was after.
    func look(stage now: Int32, at seconds: TimeInterval) -> Bool {
        if now > 0 {
            if now == seen { // two looks agree
                if stage > 0, now > stage {
                    if grewAt == nil { grewAt = seconds }
                    onGrown()
                }
                stage = now
            }
            seen = now
        }
        guard let enough else { return false }
        if called, callAt == nil { callAt = seconds }
        return callAt != nil && (grewAt != nil || seconds >= enough)
    }
}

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
///
/// Those cores exist twice (CoreCopy), so there are two gates per family:
/// a toy has the first, or the second while it plays with another of its
/// family on this phone (LocalLink).
final class EngineGate: @unchecked Sendable {
    private static let registryLock = NSLock()
    private static var gates: [String: EngineGate] = [:]
    /// The toys on their core's second copy.
    private static var onSecond: Set<TamaDevice.ID> = []

    /// The core's copy that whoever holds this uses (CoreCopy).
    let copy: Int32
    private init(copy: Int32) { self.copy = copy }

    /// Gives two toys of a family a copy each. The caller holds `first`'s
    /// gate, so nobody is using `second` on that one.
    static func separate(_ second: TamaDevice, from first: TamaDevice) {
        guard second.family == first.family, second.family != .ctama else { return }
        registryLock.lock(); defer { registryLock.unlock() }
        if onSecond.contains(first.id) { onSecond.remove(second.id) } else { onSecond.insert(second.id) }
    }

    /// Whether this is still that toy's: `separate` can come between asking
    /// for a gate and getting it.
    func isFor(_ device: TamaDevice) -> Bool { Self.gate(for: device) === self }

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
        let copy: Int32 = onSecond.contains(device.id) ? 1 : 0
        let name = copy == 0 ? key : key + ".2"
        if let existing = gates[name] { return existing }
        let gate = EngineGate(copy: copy)
        gates[name] = gate
        return gate
    }

    private let semaphore = DispatchSemaphore(value: 1)
    private let waitLock = NSLock()
    private var waiting = 0
    /// Of those, the ones the player waits for: not low-priority work itself.
    private var urgent = 0
    /// The thread of the low-priority work that holds the gate, and what
    /// speeds it up while someone urgent waits.
    private var worker: pthread_t?
    private var boost: pthread_override_t?

    /// False if the gate is still held by someone else after `timeout`.
    /// `asWorker`: low-priority work, which must also release it on this
    /// same thread. A semaphore doesn't know who holds it, so iOS can't hurry
    /// that thread for a page that waits, and on a busy phone the page could
    /// wait long for it to notice and save. So it runs at the page's priority
    /// for just that moment. (Not all the time: that froze the app, see
    /// ForegroundCatchUp.)
    func acquire(timeout: TimeInterval, asWorker: Bool = false) -> Bool {
        waitLock.lock()
        waiting += 1
        if !asWorker { urgent += 1 }
        updateBoost()
        waitLock.unlock()
        let acquired = semaphore.wait(timeout: .now() + timeout) == .success
        waitLock.lock()
        waiting -= 1
        if !asWorker { urgent -= 1 }
        if acquired, asWorker { worker = pthread_self() }
        updateBoost()
        waitLock.unlock()
        return acquired
    }

    /// waitLock held. `worker` is only set while its thread is alive.
    private func updateBoost() {
        if let worker, urgent > 0 {
            if boost == nil { boost = pthread_override_qos_class_start_np(worker, QOS_CLASS_USER_INITIATED, 0) }
        } else if let boost {
            pthread_override_qos_class_end_np(boost)
            self.boost = nil
        }
    }

    /// Someone is waiting for this gate right now (a page, the widget or
    /// the watch starting): ForegroundCatchUp stops and lets them have it.
    var isWanted: Bool {
        waitLock.lock(); defer { waitLock.unlock() }
        return waiting > 0
    }

    func release() {
        waitLock.lock()
        worker = nil
        updateBoost()
        waitLock.unlock()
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
    /// Pets deleted while a pass was on.
    private final class Deleted: @unchecked Sendable {
        private let lock = NSLock()
        private var ids: Set<TamaDevice.ID> = []
        func add(_ id: TamaDevice.ID) { lock.lock(); ids.insert(id); lock.unlock() }
        func contains(_ id: TamaDevice.ID) -> Bool { lock.lock(); defer { lock.unlock() }; return ids.contains(id) }
    }
    /// The current pass's, under `lock`.
    private static var deleted = Deleted()

    /// The player is deleting this pet: skips it, or stops it if it's being
    /// caught up right now, which then clears away what it saved. Call it
    /// before its files go. Android: ForegroundCatchUp.forget.
    @MainActor
    static func forget(_ device: TamaDevice) {
        lock.lock(); let gone = deleted; lock.unlock()
        gone.add(device.id)
        everDeleted.add(device.id)
        DeviceRefresh.shared.ended([device.id])
    }

    /// Every pet deleted since the app started.
    private static let everDeleted = Deleted()

    /// After a page's own catch-up saved: if the player deleted the pet in
    /// the meantime, what was saved goes too, or adding that ROM again would
    /// bring the old pet back. Not if its ROM is there: its files are only
    /// now being deleted, or it was imported again. On Android the deletion
    /// waits for the page's start to end (TamaController.removeData).
    static func clearIfDeleted(_ device: TamaDevice) {
        guard everDeleted.contains(device.id), !ActiveDeviceLookup.hasImportedROM(device) else { return }
        SavePaths(device: device).deleteAll()
    }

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
        // "Fill Every Heart" waits for nobody's clock, a paused one's neither.
        if HeartsFill.owes(device) { return device.family != .tomomix && SyncManager.mayRunInBackground(device.id) }
        guard device.family != .tomomix, !device.isStation, !DevicePauseState.isPaused(device),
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
        // A replaced pass may still be saving its last pet: it keeps its own list.
        let gone = Deleted()
        deleted = gone
        lock.unlock()

        let currentGate = current.map { EngineGate.gate(for: $0) }
        // The toy connected with the page's on this phone plays too (LocalLink).
        let gallery = GalleryViewModel.shared
        let partnerGates = gallery.together.filter { $0 != current?.id }.compactMap(gallery.device(withID:)).map { EngineGate.gate(for: $0) }
        var groups: [ObjectIdentifier: [TamaDevice]] = [:]
        for device in ActiveDeviceLookup.allImported() {
            guard device.id != current?.id, !gallery.together.contains(device.id),
                  isDue(device, minimumAway: minimumAway, phoneGames: phoneGames) else { continue }
            let gate = EngineGate.gate(for: device)
            if gate === currentGate, !familyFree { continue }
            if partnerGates.contains(where: { $0 === gate }) { continue }
            groups[ObjectIdentifier(gate), default: []].append(device)
        }
        let drawer = DeviceRefresh.shared
        drawer.began(groups.values.flatMap { $0 }.map(\.id))
        for devices in groups.values {
            let sharesCurrent = devices.first.map { EngineGate.gate(for: $0) === currentGate } ?? false
            // Below the pages on purpose (EngineGate hurries it when one
            // waits for it): at .userInitiated these filled the threads that
            // pages start on, and the app froze for 20 s (Dec 2026).
            DispatchQueue.global(qos: .utility).async {
                for device in devices {
                    guard !flag.isCancelled else { break }
                    if gone.contains(device.id) { continue }
                    let gate = EngineGate.gate(for: device)
                    // Waits only for a replaced pass, or a page that is just
                    // stopping, to let go.
                    guard gate.acquire(timeout: 5, asWorker: true) else { break }
                    guard gate.isFor(device) else { gate.release(); continue }
                    var screen = DevicePauseState.isPaused(device) ? nil
                        : BackgroundRefresh.catchUpWhileOpen(device, budget: budget) { flag.isCancelled || gate.isWanted || gone.contains(device.id) }
                    var hearts: HeartsFill.Outcome?
                    if HeartsFill.owes(device), !flag.isCancelled, !gate.isWanted, !gone.contains(device.id) {
                        let (outcome, filled) = HeartsFill.fill(device)
                        hearts = outcome
                        screen = filled ?? screen
                    }
                    let wanted = gate.isWanted
                    // Deleted meanwhile: what was just saved goes too (not if
                    // its ROM is there: its files are only now being deleted,
                    // or it was imported again).
                    // Any deletion counts: a replaced pass's own list misses later ones.
                    if everDeleted.contains(device.id), !ActiveDeviceLookup.hasImportedROM(device) {
                        SavePaths(device: device).deleteAll()
                        PetCalls.set(false, device)
                    }
                    gate.release()
                    Task { @MainActor [screen, hearts] in
                        guard !gone.contains(device.id), ActiveDeviceLookup.hasImportedROM(device) else { return }
                        screen?.publish()
                        drawer.pictureChanged()
                        if let hearts { HeartsFillStatus.shared.report(device, hearts) }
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
        HeartsFillStatus.shared.cancel()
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

    fileprivate func began(_ ids: [TamaDevice.ID]) {
        working = Set(ids)
        if working.isEmpty { HeartsFillStatus.shared.passEnded() }
    }
    fileprivate func ended(_ ids: [TamaDevice.ID]) {
        working.subtract(ids)
        if working.isEmpty { HeartsFillStatus.shared.passEnded() }
    }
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
        case .ctama, .mix, .smart, .pix: return !device.isStation
        default: return device.modelID == "yasashii" || device.modelID == "tamaotch" // no attention icon
        }
    }

    /// The list itself; UserDefaults only keeps it for the next launch.
    private static var all = Set(UserDefaults.standard.stringArray(forKey: key) ?? [])
    /// UserDefaults is written here and never under the lock: it tells SwiftUI,
    /// which may wait for the main thread, which may be waiting for the lock
    /// (see AutoSave.Write). Nothing waits for this queue.
    private static let keeper = DispatchQueue(label: "TamaEmu.PetCalls", qos: .utility)

    static func ids() -> Set<TamaDevice.ID> {
        lock.lock(); defer { lock.unlock() }
        return all
    }

    static func set(_ calling: Bool, _ device: TamaDevice) {
        lock.lock()
        let changed = calling ? all.insert(device.id).inserted : all.remove(device.id) != nil
        if changed {
            // Queued under the lock, so they are written in the order they were made.
            let list = all.sorted()
            keeper.async { UserDefaults.standard.set(list, forKey: key) }
        }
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

    private static func grownKey(_ device: TamaDevice) -> String { "j2meGrown." + device.id }
    /// Growing up since the save of `savedAt` was announced already. Any
    /// newer save starts afresh.
    static func toldGrown(_ device: TamaDevice, since savedAt: Date) -> Bool {
        abs(UserDefaults.standard.double(forKey: grownKey(device)) - savedAt.timeIntervalSinceReferenceDate) < 0.001
    }
    static func setToldGrown(_ device: TamaDevice, since savedAt: Date) {
        UserDefaults.standard.set(savedAt.timeIntervalSinceReferenceDate, forKey: grownKey(device))
    }
}

/// Alerts at the moment a pet calls, without waiting for iOS to wake the app
/// (a background refresh can be hours away, and a baby needs something
/// within minutes). When the app is left, a throwaway copy of the save is
/// played ahead to its next call, and iOS is given an alert for that time.
/// The pet itself isn't touched; opening the app takes the alert back.
///
/// A call is something new to call for since the app was left; one the pet
/// was already making then isn't announced again (care_call_news,
/// ios_*_take_news). Getting sick counts, also on the toys that are silent
/// about it (ios_*_is_sick). Hatching counts too.
///
/// Every toy that calls (checked headless, Dec 2026: played ahead or live,
/// the same save calls at the same times; the Smart, m!x and Pix within a
/// minute). An hour ahead takes up to a few seconds, so everyone's next hour
/// comes first: that's where eggs and babies call. What was worked out is
/// kept, and a pet that wasn't opened since costs nothing (Meets/On: or was
/// left untouched). Tomomix schedules its own.
///
/// Growing up (baby to child, and so on) gets an alert of its own on the
/// way, that doesn't say who the pet became. Android: NextCallAlerts.
enum NextCallAlerts {
    /// What a pet's saved state is known to do next. Holds only for exactly
    /// the save it was made from: anything else that replaces or plays that
    /// save moves `lastSavedAt`, and the forecast no longer matches.
    private struct Forecast: Codable {
        var savedAt: Date
        /// Nil: it doesn't call before `lookedTo`.
        var callAt: Date?
        var lookedTo: Date
        /// When it was worked out.
        var madeAt: Date?
        /// Times the pet was opened and left untouched since.
        var visits = 0
        /// When it next grows up, if that was seen.
        var grewAt: Date?
    }

    /// Switching away and straight back shouldn't start anything.
    private static let settleDelay: TimeInterval = 3
    /// iOS gives an app about 30 s after it's left.
    private static let budget: TimeInterval = 20
    private static let horizon: TimeInterval = 12 * 3600
    /// With several pets, how far ahead each is looked at before any further.
    /// Also how far growing up is looked for past the first call: a newborn
    /// calls at once and grows up just over an hour later.
    private static let firstLook: TimeInterval = 4800
    /// A forecast without a call is worked out again once this little is left of it.
    private static let shortSight: TimeInterval = 3 * 3600
    /// Being on screen can shift its calls by a minute each time.
    private static let maxVisits = 3

    private static let log = Logger(subsystem: "com.fluorescente.TamaEmu", category: "NextCall")
    private static let lock = NSLock()
    private static var running = CancelFlag()
    /// One at a time and in order, so a cancel can't overtake an alert being added.
    private static let alerts = DispatchQueue(label: "NextCallAlerts", qos: .utility)

    private static func pets() -> [TamaDevice] {
        ActiveDeviceLookup.allImported().filter { device in
            switch device.family {
            case .tomomix: return false
            case .j2me: return device.modelID == "tamagotchi-monster"
            default: return !device.isStation
            }
        }
    }

    /// Replaces the run under way, if any.
    private static func newRun() -> CancelFlag {
        lock.lock(); defer { lock.unlock() }
        running.cancel()
        running = CancelFlag()
        return running
    }

    // MARK: - Leaving and coming back

    /// The app was left, or a pet was played while it was closed (widget,
    /// watch) and is saved again.
    @MainActor
    static func appLeft() {
        let flag = newRun()
        let devices = pets().filter { !DevicePauseState.isPaused($0) && SyncManager.mayRunInBackground($0.id) }
        guard !devices.isEmpty else { return }
        let leftAt = Date()
        let old = task
        task = UIApplication.shared.beginBackgroundTask(withName: "Next call") {
            MainActor.assumeIsolated { finished(flag) }
        }
        if old != .invalid { UIApplication.shared.endBackgroundTask(old) }
        let queue = DispatchQueue.global(qos: .utility)
        queue.async {
            // Everyone gets a share of the time. The slow toys come last, for
            // what the fast ones leave of theirs; among equals, new pets and
            // those that called soonest last time (babies) go first.
            let waiting: [TamaDevice] = devices.filter { !scheduleKnown($0, flag: flag) }
            let ranked = waiting.map { device -> (device: TamaDevice, pace: Int, wait: TimeInterval) in
                let pace: Int = device.family == .smart ? 2 : device.family == .ctama ? 1 : 0
                return (device: device, pace: pace, wait: usualWait(device))
            }
            let unknown: [TamaDevice] = ranked
                .sorted { $0.pace != $1.pace ? $0.pace < $1.pace : $0.wait < $1.wait }
                .map(\.device)
            guard !unknown.isEmpty else {
                Task { @MainActor in finished(flag) }
                return
            }
            queue.asyncAfter(deadline: .now() + settleDelay) {
                let start = Date()
                // With each pet, the time it ran out of last (0: it didn't). Pets that called or
                // were quick leave some of theirs, so one that ran out gets another try with more.
                var turn: [(device: TamaDevice, tried: TimeInterval)] = unknown.map { ($0, 0) }
                for reach in unknown.count > 1 ? [firstLook, horizon, horizon] : [horizon] {
                    var next: [(device: TamaDevice, tried: TimeInterval)] = []
                    for (index, (device, tried)) in turn.enumerated() {
                        let left = budget - Date().timeIntervalSince(start)
                        guard !flag.isCancelled, left > 0.5 else { break }
                        let share = left / Double(turn.count - index)
                        // It starts over, so barely more time wouldn't get it further.
                        guard share > tried * 1.5 else { next.append((device, tried)); continue }
                        let gate = EngineGate.gate(for: device)
                        // Held: being played (the watch), which calls this again when it's done.
                        guard gate.acquire(timeout: 1, asWorker: true) else { continue }
                        guard gate.isFor(device) else { gate.release(); continue }
                        let result = look(device, from: leftAt, reach: reach,
                                          budget: share, flag: flag) {
                            flag.isCancelled || gate.isWanted
                        }
                        gate.release()
                        if result == .stoppedShort {
                            next.append((device, share))
                        } else if result == .noCall, reach < horizon {
                            next.append((device, 0))
                        }
                    }
                    turn = next
                }
                Task { @MainActor in finished(flag) }
            }
        }
    }

    @MainActor private static var task = UIBackgroundTaskIdentifier.invalid

    /// This run is done, or iOS wants it to be. A newer run has its own background time.
    @MainActor
    private static func finished(_ flag: CancelFlag) {
        lock.lock(); let isNewest = running === flag; lock.unlock()
        flag.cancel()
        guard isNewest, task != .invalid else { return }
        UIApplication.shared.endBackgroundTask(task)
        task = .invalid
    }

    /// The player is here: no alert needed. The forecasts stay.
    @MainActor
    static func appOpened() {
        _ = newRun()
        alerts.async {
            let mine = pets()
            guard !mine.isEmpty else { return }
            NotificationScheduler.requestAuthorizationIfNeeded()
            NotificationScheduler.cancelScheduledCalling(mine)
        }
    }

    // MARK: - Keeping forecasts in step with the save

    /// Time away was played on the save, untouched: it still calls when it was going to.
    static func advanced(_ device: TamaDevice, from old: Date, to new: Date) {
        guard var forecast = load(device), same(forecast.savedAt, old) else { return }
        forecast.savedAt = new
        store(forecast, device)
    }

    /// The pet was on screen from `old` to `new` and nobody touched it.
    static func visited(_ device: TamaDevice, from old: Date, to new: Date) {
        guard var forecast = load(device), same(forecast.savedAt, old) else { return }
        forecast.savedAt = new
        forecast.visits += 1
        store(forecast.visits > maxVisits ? nil : forecast, device)
    }

    /// Its save was changed (HeartsFill): what was worked out is void.
    static func forget(_ device: TamaDevice) { store(nil, device) }

    /// Background refresh: the alert for a call up to now was iOS's to show,
    /// so finding that call while catching up isn't news. One the save is
    /// already past is over: the next call has no alert of its own yet. (A
    /// few minutes' slack: played on screen, a call can move a little.)
    static func hasAnnounced(_ device: TamaDevice) -> Bool {
        guard let forecast = current(device) else { return false }
        return isDue(forecast.callAt, forecast)
    }

    /// The same for growing up.
    static func hasAnnouncedGrowth(_ device: TamaDevice) -> Bool {
        guard let forecast = current(device) else { return false }
        return isDue(forecast.grewAt, forecast)
    }

    private static func isDue(_ date: Date?, _ forecast: Forecast) -> Bool {
        guard let date else { return false }
        return date > forecast.savedAt.addingTimeInterval(-3 * 60) && date < Date().addingTimeInterval(5 * 60)
    }

    /// Background refresh, gate held, save caught up: look on from here if
    /// what's known has been used up.
    static func renew(_ device: TamaDevice, budget: TimeInterval, shouldAbort: @escaping () -> Bool) {
        guard budget > 0.5, pets().contains(where: { $0.id == device.id }), let savedAt = savedAt(device),
              device.family == .j2me || Date().timeIntervalSince(savedAt) < 60 else { return }
        lock.lock(); let flag = running; lock.unlock()
        guard !flag.isCancelled, !scheduleKnown(device, flag: flag) else { return }
        _ = look(device, from: Date(), reach: horizon, budget: budget, flag: flag) { flag.isCancelled || shouldAbort() }
    }

    // MARK: - Looking ahead

    /// False if it has to be worked out.
    private static func scheduleKnown(_ device: TamaDevice, flag: CancelFlag) -> Bool {
        guard let forecast = current(device) else { return false }
        if let grewAt = forecast.grewAt, grewAt > Date() { schedule(device, grownAt: grewAt, flag: flag) }
        guard let callAt = forecast.callAt else {
            let left = forecast.lookedTo.timeIntervalSinceNow
            // A slow toy doesn't get that far: good for half of what it did reach.
            let reach = forecast.lookedTo.timeIntervalSince(forecast.madeAt ?? forecast.lookedTo)
            return left > min(shortSight, max(60, reach / 2))
        }
        guard callAt > Date() else { return false }
        schedule(device, at: callAt, flag: flag)
        return true
    }

    private enum Look { case found, noCall, stoppedShort }

    /// Caller holds the gate.
    private static func look(_ device: TamaDevice, from: Date, reach: TimeInterval, budget: TimeInterval, flag: CancelFlag,
                             shouldAbort: @escaping () -> Bool) -> Look {
        guard let savedAt = savedAt(device) else { return .stoppedShort }
        // The phone game's save stays as it was, and what's found now replaces
        // what was known: keep that its growing up was announced.
        if device.family == .j2me, hasAnnouncedGrowth(device) { J2MEAlertState.setToldGrown(device, since: savedAt) }
        let start = Date()
        let behind = max(0, from.timeIntervalSince(savedAt))
        guard let found = nextCall(device, savedAt: savedAt, from: behind, maxSeconds: behind + reach,
                                   budget: budget, shouldAbort: shouldAbort) else { return .stoppedShort }
        // Below 0: the Smart still had time to replay from before the save,
        // and called in that. It's calling now.
        let callAt = found.call.map { savedAt.addingTimeInterval(max(0, $0)) }
        let grewAt = found.grew.map { savedAt.addingTimeInterval(max(0, $0)) }
        let lookedTo = savedAt.addingTimeInterval(found.looked)
        let took = Date().timeIntervalSince(start)
        log.notice("\(device.id, privacy: .public): \(callAt.map { "calls at \($0.formatted(date: .omitted, time: .standard))" } ?? "no call", privacy: .public)\(grewAt.map { ", grows up at \($0.formatted(date: .omitted, time: .standard))" } ?? "", privacy: .public), looked \(found.looked / 60, format: .fixed(precision: 1)) min ahead in \(took, format: .fixed(precision: 2)) s")
        // A second, longer look can run out of time before it gets as far.
        if callAt != nil || lookedTo > (current(device)?.lookedTo ?? .distantPast) {
            store(Forecast(savedAt: savedAt, callAt: callAt, lookedTo: lookedTo, madeAt: from, grewAt: grewAt), device)
        }
        if let grewAt { schedule(device, grownAt: grewAt, flag: flag) }
        if let callAt {
            schedule(device, at: callAt, flag: flag)
            return .found
        }
        return found.looked > behind + reach - 60 ? .noCall : .stoppedShort
    }

    /// Plays a copy of the save ahead: seconds from the save to its first
    /// call after `behind` (nil: none), how far it looked, and to when it
    /// first grows up (nil: not seen). Nil if
    /// `shouldAbort` stopped it. Android: nNextCall in host.c.
    private static func nextCall(
        _ device: TamaDevice, savedAt: Date, from behind: TimeInterval, maxSeconds: TimeInterval, budget: TimeInterval,
        shouldAbort: @escaping () -> Bool
    ) -> (call: TimeInterval?, looked: TimeInterval, grew: TimeInterval?)? {
        let paths = SavePaths(device: device)
        let before = CoreCopy.enter(EngineGate.gate(for: device).copy); defer { CoreCopy.enter(before) }
        if device.family == .ctama {
            return EmulatorEngine.nextCall(device: device, savePaths: paths, from: behind, maxSeconds: maxSeconds,
                                           enough: firstLook, wallClockBudget: budget, shouldAbort: shouldAbort)
        }
        guard let rom = try? Data(contentsOf: paths.importedROMPath) else { return nil }

        /// The other families' catch-ups work on a save in memory. `Save` is
        /// that save, `play` one catch-up on it: the save after it, and the
        /// seconds it advanced.
        func ahead<Save>(
            _ save: Save,
            _ play: (Save, TimeInterval, TimeInterval, CatchUpWatch) -> (Save, TimeInterval)
        ) -> (call: TimeInterval?, looked: TimeInterval, grew: TimeInterval?)? {
            let deadline = Date().addingTimeInterval(budget)
            var save = save
            var played = 0.0
            // Up to when the app was left. A few seconds aren't worth a boot
            // of their own, and a call in them is news.
            if behind > 30 {
                (save, played) = play(save, behind, budget, CatchUpWatch())
                guard !shouldAbort(), played > behind - 30 else { return nil }
            }
            let watch = CatchUpWatch(enough: firstLook)
            let (_, seconds) = play(save, maxSeconds - played, max(0, deadline.timeIntervalSinceNow), watch)
            let call = watch.callAt.map { played + $0 }
            if call == nil, shouldAbort() { return nil }
            return (call, played + seconds, watch.grewAt.map { played + $0 })
        }

        switch device.family {
        case .ctama, .tomomix:
            return nil
        case .v1:
            guard let state = try? Data(contentsOf: paths.v1StatePath) else { return nil }
            let words = V1EmulatorEngine.parseROM(rom)
            return ahead(state) { save, seconds, budget, watch in
                let r = V1EmulatorEngine.catchUp(romWords: words, from: save, backlogSeconds: seconds,
                                                 wallClockBudget: budget, shouldAbort: shouldAbort, watch: watch, onCallDetected: watch.heardCall)
                return (r.state, r.advancedSeconds)
            }
        case .t7:
            guard let state = try? Data(contentsOf: paths.t7StatePath) else { return nil }
            let figure = FigureLibrary.pluggedFigureData(for: device)
            return ahead((state, try? Data(contentsOf: paths.t7EepromPath))) { save, seconds, budget, watch in
                let r = T7EmulatorEngine.catchUp(romData: rom, eepromData: save.1, from: save.0, figure: figure, backlogSeconds: seconds,
                                                 wallClockBudget: budget, shouldAbort: shouldAbort, watch: watch, onCallDetected: watch.heardCall)
                return ((r.state, r.eeprom), r.advancedSeconds)
            }
        case .t18:
            guard let state = try? Data(contentsOf: paths.t18StatePath) else { return nil }
            return T18EmulatorEngine.nextCall(
                romData: rom, flashData: try? Data(contentsOf: paths.t18FlashPath), stateData: state,
                from: behind, maxSeconds: maxSeconds, enough: firstLook, wallClockBudget: budget, shouldAbort: shouldAbort
            )
        case .v3:
            guard let state = try? Data(contentsOf: paths.v3StatePath) else { return nil }
            return ahead((state, try? Data(contentsOf: paths.v3EepromPath))) { save, seconds, budget, watch in
                let r = V3EmulatorEngine.catchUp(romData: rom, eepromData: save.1, from: save.0, backlogSeconds: seconds,
                                                 wallClockBudget: budget, shouldAbort: shouldAbort, watch: watch, onCallDetected: watch.heardCall)
                return ((r.state, r.eeprom), r.advancedSeconds)
            }
        case .mix:
            guard let state = try? Data(contentsOf: paths.mixStatePath) else { return nil }
            return ahead((state, try? Data(contentsOf: paths.mixGamePath))) { save, seconds, budget, watch in
                let r = MixEmulatorEngine.catchUp(romData: rom, gameData: save.1, from: save.0, backlogSeconds: seconds,
                                                  wallClockBudget: budget, shouldAbort: shouldAbort, lookingAhead: true, watch: watch, onCallDetected: watch.heardCall)
                return ((r.state, r.game), r.advancedSeconds)
            }
        case .smart:
            guard let state = try? Data(contentsOf: paths.smartStatePath) else { return nil }
            let card = SmartCardLibrary.insertedData(for: device)
            return ahead((state, try? Data(contentsOf: paths.smartGamePath))) { save, seconds, budget, watch in
                let r = SmartEmulatorEngine.catchUp(romData: rom, gameData: save.1, from: save.0, card: card, backlogSeconds: seconds,
                                                    wallClockBudget: budget, shouldAbort: shouldAbort, lookingAhead: true, watch: watch, onCallDetected: watch.heardCall)
                return ((r.state, r.game), r.advancedSeconds)
            }
        case .pix:
            guard let state = try? Data(contentsOf: paths.pixStatePath) else { return nil }
            return ahead((state, try? Data(contentsOf: paths.pixGamePath))) { save, seconds, budget, watch in
                let r = PixEmulatorEngine.catchUp(romData: rom, gameData: save.1, from: save.0, backlogSeconds: seconds,
                                                  wallClockBudget: budget, shouldAbort: shouldAbort, watch: watch, onCallDetected: watch.heardCall)
                return ((r.state, r.game), r.advancedSeconds)
            }
        case .j2me:
            guard let save = try? Data(contentsOf: paths.j2meSavePath) else { return nil }
            let clock = J2MEPlayViewModel.readClock(paths)
            guard let found = J2MEEngine.nextCall(
                jar: rom, save: save, clockFloorMs: clock.floor, clockOffsetMs: clock.offset,
                after: savedAt.addingTimeInterval(behind), until: savedAt.addingTimeInterval(maxSeconds),
                growthEnd: savedAt.addingTimeInterval(behind + 24 * 3600), // costs nothing more
                wallClockBudget: budget, shouldAbort: shouldAbort
            ) else { return nil }
            return (found.call?.timeIntervalSince(savedAt), found.looked.timeIntervalSince(savedAt), found.grew?.timeIntervalSince(savedAt))
        }
    }

    private static func schedule(_ device: TamaDevice, grownAt: Date, flag: CancelFlag) {
        alerts.sync {
            guard !flag.isCancelled else { return }
            NotificationScheduler.scheduleGrown(device: device, at: grownAt)
        }
    }

    private static func schedule(_ device: TamaDevice, at callAt: Date, flag: CancelFlag) {
        alerts.sync {
            guard !flag.isCancelled else { return }
            NotificationScheduler.scheduleCalling(device: device, at: callAt)
            // A real heads-up comes first: no plain reminder on top of it.
            if AppSettings.reminderNotificationsEnabled,
               callAt.timeIntervalSinceNow < AppSettings.reminderIntervalHours * 3600 {
                ReminderNotificationScheduler.cancel()
            }
        }
    }

    // MARK: - Storage

    private static func key(_ device: TamaDevice) -> String { "nextCall." + device.id }
    private static func same(_ a: Date, _ b: Date) -> Bool { abs(a.timeIntervalSince(b)) < 0.001 }

    private static func load(_ device: TamaDevice) -> Forecast? {
        UserDefaults.standard.data(forKey: key(device)).flatMap { try? JSONDecoder().decode(Forecast.self, from: $0) }
    }

    private static func store(_ forecast: Forecast?, _ device: TamaDevice) {
        if let forecast, let data = try? JSONEncoder().encode(forecast) {
            UserDefaults.standard.set(data, forKey: key(device))
        } else {
            UserDefaults.standard.removeObject(forKey: key(device))
        }
    }

    /// How soon it called when it was last worked out: 0 if it never was.
    private static func usualWait(_ device: TamaDevice) -> TimeInterval {
        guard let forecast = load(device), let madeAt = forecast.madeAt else { return 0 }
        return forecast.callAt.map { $0.timeIntervalSince(madeAt) } ?? horizon
    }

    /// The moment the pet's save has reached. The phone game keeps no such
    /// time (it works out the time away itself): when its save was written.
    static func savedAt(_ device: TamaDevice) -> Date? {
        let paths = SavePaths(device: device)
        guard device.family == .j2me else { return paths.lastSavedAt }
        return (try? FileManager.default.attributesOfItem(atPath: paths.j2meSavePath.path))?[.modificationDate] as? Date
    }

    /// The forecast, if it was made from the save as it is now.
    private static func current(_ device: TamaDevice) -> Forecast? {
        guard let forecast = load(device), let savedAt = savedAt(device),
              same(forecast.savedAt, savedAt) else { return nil }
        return forecast
    }
}

/// Devices drawer → "Fill Every Heart" (Premium): hunger and happiness to
/// full on every pet that isn't archived. The page on screen fills its own
/// (GalleryViewModel.fillEveryHeart); the others are noted here as owed, and
/// ForegroundCatchUp fills each one's save right after catching it up, or its
/// page does if it's opened first. Filling before the time away was played
/// would only empty them again. Android: HeartsFill.
enum HeartsFill {
    enum Outcome {
        case filled
        /// An egg, a pet that's gone, or no pet yet.
        case nothingToFill
        /// Its time away isn't over: still owed.
        case behind
    }

    /// Played after filling, so the toy sees it and puts its call out.
    static let settleSeconds: TimeInterval = 3
    /// Left waiting longer than this (another device took it), it's dropped:
    /// nobody expects it anymore.
    private static let patience: TimeInterval = 12 * 3600
    private static let key = "heartsOwed"
    private static let lock = NSLock()

    private static func load() -> [TamaDevice.ID: Double] {
        UserDefaults.standard.dictionary(forKey: key) as? [TamaDevice.ID: Double] ?? [:]
    }

    static func owes(_ device: TamaDevice) -> Bool {
        lock.lock(); defer { lock.unlock() }
        guard let since = load()[device.id] else { return false }
        return Date().timeIntervalSinceReferenceDate - since < patience
    }

    static func set(_ owed: Bool, _ device: TamaDevice) {
        lock.lock(); defer { lock.unlock() }
        var all = load()
        guard owed || all[device.id] != nil else { return }
        all[device.id] = owed ? Date().timeIntervalSinceReferenceDate : nil
        if all.isEmpty { UserDefaults.standard.removeObject(forKey: key) } else { UserDefaults.standard.set(all, forKey: key) }
    }

    /// It has hearts to fill: the same toys as Fill Hearts in ⋯.
    static func isFor(_ device: TamaDevice) -> Bool {
        switch device.family {
        case .ctama: return EmulatorEngine.supportsPoints(device.modelID)
        case .j2me: return device.modelID == "tamagotchi-monster"
        default: return true
        }
    }

    /// It has been played, and here: not one another synced device holds.
    static func canFill(_ device: TamaDevice) -> Bool {
        let paths = SavePaths(device: device)
        let played = device.family == .j2me ? FileManager.default.fileExists(atPath: paths.j2meSavePath.path) : paths.lastSavedAt != nil
        return played && SyncManager.mayRunInBackground(device.id)
    }

    /// Fills an owed pet's save. Caller holds its EngineGate, and publishes
    /// the returned screen on the main thread, as with catchUpWhileOpen.
    static func fill(_ device: TamaDevice) -> (Outcome, BackgroundRefresh.WidgetScreen?) {
        let (outcome, screen) = fillSave(device)
        guard outcome != .behind else { return (outcome, nil) }
        set(false, device)
        if outcome == .filled {
            PetStats.filled(device.id)
            NextCallAlerts.forget(device)
            // The other devices get this copy.
            Task { @MainActor in SyncManager.shared.petStopped(device) }
        }
        return (outcome, screen)
    }

    private static func fillSave(_ device: TamaDevice) -> (Outcome, BackgroundRefresh.WidgetScreen?) {
        let before = CoreCopy.enter(EngineGate.gate(for: device).copy); defer { CoreCopy.enter(before) }
        let paths = SavePaths(device: device)
        let paused = DevicePauseState.isPaused(device)
        // A paused pet's clock stands still, so it's never behind.
        if !paused, device.family != .j2me, let savedAt = paths.lastSavedAt, Date().timeIntervalSince(savedAt) > 120 {
            return (.behind, nil)
        }

        /// The color ones only sing: the drawer's mark for the call this
        /// answered goes out, unless it keeps calling for something else.
        var stillCalling = false
        let calls = { stillCalling = true }
        func heard() { if PetCalls.isHeard(device) { PetCalls.set(stillCalling, device) } }

        if device.family == .ctama {
            guard let engine = try? EmulatorEngine(device: device, savePaths: paths, isPaused: paused,
                                                   onStillCalling: calls, onCallDetected: calls),
                  engine.fillHeartsClosed() else { return (.nothingToFill, nil) }
            if let image = LCDImageBuilder.makeImage(from: engine.renderCurrentFrame(), width: device.lcdWidth, height: device.lcdHeight),
               !WidgetSharedState.isScreenOff(image) {
                WidgetSharedState.publish(image: image, device: device)
            }
            engine.save()
            heard()
            return (.filled, nil)
        }

        guard let rom = try? Data(contentsOf: paths.importedROMPath) else { return (.nothingToFill, nil) }
        /// Writes the filled save, `seconds` further on than the old one.
        func store(_ state: Data, _ statePath: URL, _ game: Data? = nil, _ gamePath: URL? = nil, seconds: TimeInterval) -> Bool {
            if let game, let gamePath { try? game.write(to: gamePath, options: .atomic) }
            guard (try? state.write(to: statePath, options: .atomic)) != nil else { return false }
            if !paused, let savedAt = paths.lastSavedAt { paths.lastSavedAt = savedAt.addingTimeInterval(seconds) }
            heard()
            return true
        }
        func publish(_ image: CGImage?) {
            if let image, !WidgetSharedState.isScreenOff(image) { WidgetSharedState.publish(image: image, device: device) }
        }

        switch device.family {
        case .ctama, .tomomix:
            return (.nothingToFill, nil)
        case .v1:
            let words = V1EmulatorEngine.parseROM(rom)
            guard let state = try? Data(contentsOf: paths.v1StatePath),
                  let filled = V1EmulatorEngine.fillHeartsClosed(romWords: words, state: state) else { return (.nothingToFill, nil) }
            let after = V1EmulatorEngine.catchUp(romWords: words, from: filled, backlogSeconds: settleSeconds, wallClockBudget: 5)
            guard store(after.state, paths.v1StatePath, seconds: after.advancedSeconds) else { return (.nothingToFill, nil) }
            return (.filled, V1EmulatorEngine.peekScreen(romWords: words, state: after.state).map { .firstGen(device, $0) })
        case .t7:
            let eeprom = try? Data(contentsOf: paths.t7EepromPath)
            guard let state = try? Data(contentsOf: paths.t7StatePath),
                  let filled = T7EmulatorEngine.fillHeartsClosed(romData: rom, eepromData: eeprom, state: state) else { return (.nothingToFill, nil) }
            let after = T7EmulatorEngine.catchUp(romData: rom, eepromData: eeprom, from: filled, figure: FigureLibrary.pluggedFigureData(for: device),
                                                 backlogSeconds: settleSeconds, wallClockBudget: 5)
            guard store(after.state, paths.t7StatePath, after.eeprom, paths.t7EepromPath, seconds: after.advancedSeconds) else { return (.nothingToFill, nil) }
            return (.filled, T7EmulatorEngine.peekScreen(romData: rom, eepromData: after.eeprom, state: after.state).map { .t7(device, $0) })
        case .t18:
            guard let state = try? Data(contentsOf: paths.t18StatePath),
                  let filled = T18EmulatorEngine.fillHeartsClosed(romData: rom, flashData: try? Data(contentsOf: paths.t18FlashPath), state: state)
            else { return (.nothingToFill, nil) }
            let after = T18EmulatorEngine.catchUp(romData: rom, flashData: filled.flash, from: filled.state, backlogSeconds: settleSeconds, wallClockBudget: 5)
            guard store(after.state, paths.t18StatePath, after.flash, paths.t18FlashPath, seconds: filled.seconds + after.advancedSeconds) else { return (.nothingToFill, nil) }
            if let screen = T18EmulatorEngine.peekScreen(romData: rom, flashData: after.flash, state: after.state) {
                PetCalls.set(screen.attention, device)
                publish(screen.makeImage())
            }
        case .v3:
            guard let state = try? Data(contentsOf: paths.v3StatePath),
                  let filled = V3EmulatorEngine.fillHeartsClosed(romData: rom, eepromData: try? Data(contentsOf: paths.v3EepromPath), state: state)
            else { return (.nothingToFill, nil) }
            let after = V3EmulatorEngine.catchUp(romData: rom, eepromData: filled.eeprom, from: filled.state, backlogSeconds: settleSeconds, wallClockBudget: 5)
            guard store(after.state, paths.v3StatePath, after.eeprom, paths.v3EepromPath, seconds: after.advancedSeconds) else { return (.nothingToFill, nil) }
            return (.filled, V3EmulatorEngine.peekScreen(romData: rom, eepromData: after.eeprom, state: after.state).map { .v3(device, $0) })
        case .mix:
            guard let state = try? Data(contentsOf: paths.mixStatePath),
                  let filled = MixEmulatorEngine.fillHeartsClosed(romData: rom, gameData: try? Data(contentsOf: paths.mixGamePath), state: state)
            else { return (.nothingToFill, nil) }
            if filled.behind { return (.behind, nil) }
            let after = MixEmulatorEngine.catchUp(romData: rom, gameData: filled.game, from: filled.state, backlogSeconds: settleSeconds, wallClockBudget: 5,
                                                  onStillCalling: calls, onCallDetected: calls)
            guard store(after.state, paths.mixStatePath, after.game, paths.mixGamePath, seconds: after.advancedSeconds) else { return (.nothingToFill, nil) }
            publish(MixEmulatorEngine.peekScreen(romData: rom, gameData: after.game, state: after.state)?.makeImage())
        case .smart:
            let card = SmartCardLibrary.insertedData(for: device)
            guard let state = try? Data(contentsOf: paths.smartStatePath),
                  let filled = SmartEmulatorEngine.fillHeartsClosed(romData: rom, gameData: try? Data(contentsOf: paths.smartGamePath), state: state, card: card)
            else { return (.nothingToFill, nil) }
            if filled.behind { return (.behind, nil) }
            let after = SmartEmulatorEngine.catchUp(romData: rom, gameData: filled.game, from: filled.state, card: card, backlogSeconds: settleSeconds, wallClockBudget: 5,
                                                    onStillCalling: calls, onCallDetected: calls)
            guard store(after.state, paths.smartStatePath, after.game, paths.smartGamePath, seconds: after.advancedSeconds) else { return (.nothingToFill, nil) }
            publish(SmartEmulatorEngine.peekScreen(romData: rom, gameData: after.game, state: after.state)?.makeImage())
        case .pix:
            guard let state = try? Data(contentsOf: paths.pixStatePath),
                  let filled = PixEmulatorEngine.fillHeartsClosed(romData: rom, gameData: try? Data(contentsOf: paths.pixGamePath), state: state)
            else { return (.nothingToFill, nil) }
            let after = PixEmulatorEngine.catchUp(romData: rom, gameData: filled.game, from: filled.state, backlogSeconds: settleSeconds, wallClockBudget: 5,
                                                  onStillCalling: calls, onCallDetected: calls)
            guard store(after.state, paths.pixStatePath, after.game, paths.pixGamePath, seconds: filled.seconds + after.advancedSeconds) else { return (.nothingToFill, nil) }
            publish(PixEmulatorEngine.peekScreen(romData: rom, gameData: after.game, state: after.state)?.makeImage())
        case .j2me:
            let clock = J2MEPlayViewModel.readClock(paths)
            guard let save = try? Data(contentsOf: paths.j2meSavePath),
                  let filled = J2MEEngine.fillHeartsClosed(jar: rom, save: save, clockFloorMs: clock.floor, clockOffsetMs: clock.offset),
                  (try? filled.save.write(to: paths.j2meSavePath, options: .atomic)) != nil else { return (.nothingToFill, nil) }
            try? Data("\(filled.clockMs) \(clock.offset)".utf8).write(to: paths.j2meClockPath, options: .atomic)
            publish(filled.image)
            PetCalls.set(filled.calling, device)
            if !filled.calling { J2MEAlertState.setAlerted(false, device) }
        }
        return (.filled, nil)
    }
}

/// How "Fill Every Heart" is getting on, for the Devices drawer: its button
/// spins meanwhile, and at the end the drawer says who was left out, if
/// anyone was. Android: HeartsFillStatus.
@MainActor
@Observable
final class HeartsFillStatus {
    static let shared = HeartsFillStatus()

    struct Result: Equatable { var filled = 0, skipped = 0, waiting = 0 }

    private(set) var isRunning = false
    /// Set at the end if a pet was skipped or is still waiting.
    var result: Result?
    @ObservationIgnored private var waiting: Set<TamaDevice.ID> = []
    @ObservationIgnored private var filled = 0
    @ObservationIgnored private var skipped = 0

    func begin(filled: Int, skipped: Int, waiting: [TamaDevice.ID]) {
        self.filled = filled
        self.skipped = skipped
        self.waiting = Set(waiting)
        result = nil
        isRunning = true
    }

    func report(_ device: TamaDevice, _ outcome: HeartsFill.Outcome) {
        guard isRunning, outcome != .behind, waiting.remove(device.id) != nil else { return }
        if outcome == .filled { filled += 1 } else { skipped += 1 }
    }

    /// Everyone had their turn.
    func passEnded() {
        guard isRunning else { return }
        isRunning = false
        if skipped > 0 || !waiting.isEmpty { result = Result(filled: filled, skipped: skipped, waiting: waiting.count) }
    }

    /// The app was left: whoever is still owed gets them at the next opening.
    func cancel() { isRunning = false }
}
