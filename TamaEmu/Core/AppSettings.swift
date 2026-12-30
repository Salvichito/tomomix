import Foundation
import SwiftUI
import TamaCore

/// User-adjustable preferences that affect playback, independent of any one
/// device's save data. Backed by UserDefaults.standard (app-only — nothing
/// here needs to be visible to the widget extension, unlike
/// WidgetSharedState's App Group defaults).
///
/// Plain static accessors, not an @Observable object: these are read from
/// the emulator thread (speed/stay-awake applied at engine start) and the
/// real-time audio render callback (volume), the same informal
/// cross-thread read pattern EmulatorEngine/AudioOutput already use for the
/// core's own tone state. SwiftUI reads/writes them via @AppStorage using
/// the same key strings, so the Settings UI and engine always agree.
enum AppSettings {
    enum Keys {
        /// The slider position on VolumeCurve's dB scale. A new key: the
        /// old "settings.volume" was on the old, much louder curve and is
        /// converted once by migrateVolumeCurve().
        static let volume = "settings.volume.db"
        static let legacyVolume = "settings.volume"
        static let hapticsEnabled = "settings.hapticsEnabled"
        static let appearanceMode = "settings.appearanceMode"
        static let sharpPixels = "settings.sharpPixels"
        static let smartSkipFades = "settings.smartSkipFades"
        static let ignoreSilentSwitch = "settings.ignoreSilentSwitch"
        static let pauseOtherAudio = "settings.pauseOtherAudio"
        static let ambientBackgroundEnabled = "settings.ambientBackgroundEnabled"
        static let reminderNotificationsEnabled = "settings.reminderNotificationsEnabled"
        static let reminderIntervalHours = "settings.reminderIntervalHours"
        /// Whether live translation uses a cloud AI (KeychainStore) instead
        /// of the on-device model. The key itself is never stored here —
        /// UserDefaults is not a safe place for a secret — only this
        /// boolean choice.
        static let liveTranslationUsesCloud = "settings.liveTranslationUsesCloud"
        /// Settings > Display: show the play screen's camera/video and
        /// translate buttons (both on by default; users asked to hide them).
        static let showCaptureButtons = "settings.showCaptureButtons"
        static let showTranslateButton = "settings.showTranslateButton"
        /// Settings > Display: hunger, happiness and care mistakes under the
        /// device's name (PetStatsLine; off by default).
        static let showPetStats = "settings.showPetStats"
        /// Settings > Display: the friends list's avatar on the play screen
        /// (on by default; there only once Friends is set up).
        static let showFriendsAvatar = "settings.showFriendsAvatar"
        /// Settings > Display: a picture taken in the app is also copied to
        /// the clipboard (on by default; pictures only, never videos).
        static let copyPicturesToClipboard = "settings.copyPicturesToClipboard"
        /// Settings > Display: the copied picture gets the Tomomix frame too
        /// (off by default: copies are just the screen, whatever Photos &
        /// Videos says about the saved one).
        static let copyWithFrame = "settings.copyWithFrame"
        /// Settings > Button Colors: a ButtonColor raw value (or "#RRGGBB")
        /// per on-screen button, kept per device like its theme.
        static func buttonColor(_ letter: String, for deviceID: String) -> String {
            "settings.buttonColor.\(deviceID).\(letter)"
        }
        /// Settings > Button Colors > Button Style: a ButtonGloss raw value,
        /// one per device for all its buttons.
        static func buttonStyle(for deviceID: String) -> String { "settings.buttonStyle.\(deviceID)" }
        /// Bumped on every Button Colors or Button Style change, so ButtonPad (whose
        /// device is only known from the environment) redraws.
        static let buttonColorChanges = "settings.buttonColor.changes"

        /// Per-device keys — speed and stay-awake are the two settings that
        /// already have a per-instance home on the C Emu struct (rtc_mult,
        /// stay_awake), so their storage is keyed per device too, mirroring
        /// SavePaths' lastSavedAt.<id> pattern.
        static func speedMultiplier(for device: TamaDevice) -> String {
            "settings.speedMultiplier.\(device.id)"
        }
        static func stayAwake(for device: TamaDevice) -> String {
            "settings.stayAwake.\(device.id)"
        }
        /// AppTheme raw value — that device's play-screen backdrop when
        /// there's no Ambient Background (see ThemeBackground).
        static func theme(for device: TamaDevice) -> String {
            "settings.theme.\(device.id)"
        }
    }

    /// `.system` leaves `.preferredColorScheme` unset so the app follows
    /// the OS's own light/dark switch.
    enum AppearanceMode: String, CaseIterable, Identifiable {
        case system, light, dark

        var id: String { rawValue }

        var label: String {
            switch self {
            case .system: String(localized: "Automatic")
            case .light: String(localized: "Light")
            case .dark: String(localized: "Dark")
            }
        }

        var colorScheme: ColorScheme? {
            switch self {
            case .system: nil
            case .light: .light
            case .dark: .dark
            }
        }
    }

    /// Matches the core's own game-clock ladder (`periph_speed_step`), so
    /// "faster"/"slower" in Settings always lands on a value the firmware
    /// itself steps between.
    static let speedLadder = [1, 2, 5, 10, 30, 60, 120, 300, 600]
    /// First-gen, Tama-Go/Friends, V3 and Monster: no separate clock chip
    /// (or, on Monster, a game that follows its clock), so Speed runs the
    /// whole device faster and the phone does that much more work. 60× is
    /// as far as a phone runs it steadily (a ~1 h baby phase in ~1 min).
    static let wholeDeviceSpeedLadder = [1, 2, 5, 10, 30, 60]
    static let reminderIntervalOptions: [Double] = [4, 8, 12, 24]

    /// Read from PlayViewModel (not SwiftUI) when deciding which
    /// translator to call, so it needs a plain accessor alongside the
    /// @AppStorage binding SettingsView itself uses.
    static var liveTranslationUsesCloud: Bool {
        get { UserDefaults.standard.bool(forKey: Keys.liveTranslationUsesCloud) }
        set { UserDefaults.standard.set(newValue, forKey: Keys.liveTranslationUsesCloud) }
    }

    /// Double, not Float — @AppStorage only binds to Double directly, and
    /// the Settings UI needs a live binding to this same key.
    static var volume: Double {
        get {
            let stored = UserDefaults.standard.object(forKey: Keys.volume) as? Double
            return (stored ?? defaultVolume).clamped(to: 0...1)
        }
        set { UserDefaults.standard.set(newValue.clamped(to: 0...1), forKey: Keys.volume) }
    }

    /// 100%: VolumeCurve's top is already an ordinary app level, so the
    /// phone's own volume is what sets loudness out of the box.
    static let defaultVolume = 1.0

    /// One-time: carries the old slider value over to the new curve at the
    /// same loudness (VolumeCurve.migrated), before Settings reads the key.
    static func migrateVolumeCurve() {
        let defaults = UserDefaults.standard
        guard defaults.object(forKey: Keys.volume) == nil else { return }
        if let old = defaults.object(forKey: Keys.legacyVolume) as? Double {
            defaults.set(VolumeCurve.migrated(fromOld: old.clamped(to: 0...1)), forKey: Keys.volume)
        }
    }

    /// What the Tamas' sound actually plays at: the volume setting, or
    /// nothing while one runs in the background for the Apple Watch.
    static var playbackVolume: Double {
        WatchRemote.silenced ? 0 : volume
    }

    static var hapticsEnabled: Bool {
        get { UserDefaults.standard.object(forKey: Keys.hapticsEnabled) as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: Keys.hapticsEnabled) }
    }

    static func speedMultiplier(for device: TamaDevice) -> Int {
        let stored = UserDefaults.standard.object(forKey: Keys.speedMultiplier(for: device)) as? Int ?? 1
        return speedLadder.contains(stored) ? stored : 1
    }

    /// Speed for the whole-device families: the same stored setting,
    /// held to their shorter ladder.
    static func wholeDeviceSpeed(for device: TamaDevice) -> Int {
        let value = speedMultiplier(for: device)
        return wholeDeviceSpeedLadder.contains(value) ? value : 1
    }

    static func setSpeedMultiplier(_ value: Int, for device: TamaDevice) {
        UserDefaults.standard.set(value, forKey: Keys.speedMultiplier(for: device))
    }

    /// On by default: a real Tamagotchi's screen goes black to save its
    /// own battery, but that's pointless to reproduce here — the host
    /// device already has its own screen-sleep, and the blanked emulated
    /// panel just looked like a bug (e.g. right after relaunch).
    static func stayAwake(for device: TamaDevice) -> Bool {
        UserDefaults.standard.object(forKey: Keys.stayAwake(for: device)) as? Bool ?? true
    }

    static func setStayAwake(_ value: Bool, for device: TamaDevice) {
        UserDefaults.standard.set(value, forKey: Keys.stayAwake(for: device))
    }

    static var sharpPixels: Bool {
        get { UserDefaults.standard.object(forKey: Keys.sharpPixels) as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: Keys.sharpPixels) }
    }

    /// Tamagotchi Smart: hide the game's fade to black between scenes.
    static var smartSkipFades: Bool {
        get { UserDefaults.standard.bool(forKey: Keys.smartSkipFades) }
        set { UserDefaults.standard.set(newValue, forKey: Keys.smartSkipFades) }
    }

    static var appearanceMode: AppearanceMode {
        get {
            (UserDefaults.standard.string(forKey: Keys.appearanceMode)).flatMap(AppearanceMode.init) ?? .system
        }
        set { UserDefaults.standard.set(newValue.rawValue, forKey: Keys.appearanceMode) }
    }

    /// The old app-wide Ambient Background switch (on by default). It has
    /// no control any more — Ambient is now a per-Tama theme — and is only
    /// read as color Tamas' default theme (AppTheme.defaultTheme), so
    /// someone who had switched it off keeps their gradients.
    static var ambientBackgroundEnabled: Bool {
        UserDefaults.standard.object(forKey: Keys.ambientBackgroundEnabled) as? Bool ?? true
    }

    /// One-time move from the app-wide switch to the Ambient theme. With
    /// the switch on, a color Tama's stored theme was hidden behind the
    /// glow — so it becomes Ambient, keeping what the user actually saw.
    /// Tamas with no stored theme need nothing (see defaultTheme).
    static func migrateAmbientToTheme() {
        let defaults = UserDefaults.standard
        let doneKey = "settings.ambientMigratedToTheme"
        guard !defaults.bool(forKey: doneKey) else { return }
        if ambientBackgroundEnabled {
            for device in DeviceCatalog.all() where AppTheme.supportsAmbient(device) {
                let key = Keys.theme(for: device)
                if defaults.string(forKey: key) != nil {
                    defaults.set(AppTheme.ambient.rawValue, forKey: key)
                }
            }
        }
        defaults.set(true, forKey: doneKey)
    }

    /// Off by default: this is a state-blind fallback (see
    /// ReminderNotificationScheduler) — it doesn't know whether the Tama
    /// actually needs anything, just that the app hasn't been opened in a
    /// while, so it's opt-in rather than nagging everyone out of the box.
    static var reminderNotificationsEnabled: Bool {
        get { UserDefaults.standard.bool(forKey: Keys.reminderNotificationsEnabled) }
        set { UserDefaults.standard.set(newValue, forKey: Keys.reminderNotificationsEnabled) }
    }

    static var reminderIntervalHours: Double {
        get {
            let stored = UserDefaults.standard.object(forKey: Keys.reminderIntervalHours) as? Double ?? 8
            return reminderIntervalOptions.contains(stored) ? stored : 8
        }
        set { UserDefaults.standard.set(newValue, forKey: Keys.reminderIntervalHours) }
    }

    /// Off by default: the Tama respects the phone's silent switch.
    /// Settings shows this inverted, as "Respect Silent Mode" (on by
    /// default); the stored key keeps its original meaning so existing
    /// installs carry their choice over untouched.
    static var ignoreSilentSwitch: Bool {
        get { UserDefaults.standard.bool(forKey: Keys.ignoreSilentSwitch) }
        set { UserDefaults.standard.set(newValue, forKey: Keys.ignoreSilentSwitch) }
    }

    /// Off by default: the Tama's sound plays over music, podcasts and
    /// the like. On, opening the app pauses them, and leaving it lets
    /// them resume.
    static var pauseOtherAudio: Bool {
        get { UserDefaults.standard.bool(forKey: Keys.pauseOtherAudio) }
        set { UserDefaults.standard.set(newValue, forKey: Keys.pauseOtherAudio) }
    }
}

/// Global Clock: the time the devices keep, Tomomix included.
///
/// App-wide it's Real Time (the phone's own, the default) or Shifted: every
/// device runs a whole number of hours ahead of or behind the phone, for
/// people whose day starts later or earlier than the toys'. Each device can
/// instead keep its Own Offset (0 = the phone's real time), set in that
/// device's own Settings.
///
/// Stored as a shift rather than a fixed time, so the clock keeps moving
/// and daylight-saving changes carry over on their own.
///
/// An emulated device keeps its own clock once set, as the real toy does,
/// so a new shift reaches it when its clock is next set: "Sync Clock to
/// Now", a new toy's first boot, or a sync asked for in Settings
/// (`requestSyncForAll`), which each device takes the next time its
/// engine starts. Tomomix has no clock of its own and follows at once.
/// Time away is replayed for at most 7 days (Salvador, Dec 2026, both
/// apps; the m!x, Smart and Pix cores have the same limit of their own).
/// Anything older is skipped, and the device sets its clock to its own time
/// the next time it starts (GlobalClock.requestSync), so it isn't left
/// behind. Android: CatchUpLimit in Store.kt.
enum CatchUpLimit {
    static let seconds: TimeInterval = 7 * 86400

    /// Where catch-up for `device` starts: `saved`, or 7 days ago if older.
    static func start(_ saved: Date, for device: TamaDevice, now: Date = Date()) -> Date {
        let earliest = now.addingTimeInterval(-seconds)
        guard saved < earliest else { return saved }
        GlobalClock.requestSync(for: device)
        return earliest
    }

    /// How far a catch-up that began at `start` has come, 0-99, for the
    /// percent under "Catching up…". Android: CatchUpLimit.percent.
    static func percent(from start: Date, reached: Date, now: Date = Date()) -> Int {
        let total = now.timeIntervalSince(start)
        guard total > 0 else { return 99 }
        return max(0, min(99, Int(reached.timeIntervalSince(start) / total * 100)))
    }
}

enum GlobalClock {
    enum Keys {
        static let shifted = "settings.globalClock.shifted"
        static let offsetHours = "settings.globalClock.offsetHours"
        /// Before hours: any number of minutes (read once, to migrate).
        static let legacyOffsetMinutes = "settings.globalClock.offsetMinutes"
        static let syncGeneration = "settings.globalClock.syncGeneration"
        static func ownOffset(for device: TamaDevice) -> String {
            "settings.globalClock.ownOffset.\(device.id)"
        }
        static func ownOffsetHours(for device: TamaDevice) -> String {
            "settings.globalClock.ownOffsetHours.\(device.id)"
        }
        /// Before Own Offset: "Use Real Time" (read once, to migrate).
        static func legacyUsesRealTime(for device: TamaDevice) -> String {
            "settings.globalClock.usesRealTime.\(device.id)"
        }
        static func syncedGeneration(for device: TamaDevice) -> String {
            "settings.globalClock.syncedGeneration.\(device.id)"
        }
    }

    /// Half a day either way reaches every time of day.
    static let hourRange = -12...12

    /// Settings written by the first version (minutes, Use Real Time) as
    /// hours and Own Offset. Call before reading the settings (app start).
    static func migrate() {
        let d = UserDefaults.standard
        if d.object(forKey: Keys.offsetHours) == nil, d.object(forKey: Keys.legacyOffsetMinutes) != nil {
            let minutes = d.integer(forKey: Keys.legacyOffsetMinutes)
            d.set(clampedHours(Int((Double(minutes) / 60).rounded())), forKey: Keys.offsetHours)
            d.removeObject(forKey: Keys.legacyOffsetMinutes)
        }
        for key in d.dictionaryRepresentation().keys where key.hasPrefix("settings.globalClock.usesRealTime.") {
            let id = String(key.dropFirst("settings.globalClock.usesRealTime.".count))
            if d.bool(forKey: key) {
                d.set(true, forKey: "settings.globalClock.ownOffset.\(id)")
                d.set(0, forKey: "settings.globalClock.ownOffsetHours.\(id)")
            }
            d.removeObject(forKey: key)
        }
    }

    static func clampedHours(_ h: Int) -> Int { min(max(h, hourRange.lowerBound), hourRange.upperBound) }

    /// Off (Real Time) by default.
    static var isShifted: Bool {
        get { UserDefaults.standard.bool(forKey: Keys.shifted) }
        set { UserDefaults.standard.set(newValue, forKey: Keys.shifted) }
    }

    /// The app-wide shift, kept while Real Time is on so switching back
    /// finds it again. Positive: devices run ahead of the phone.
    static var offsetHours: Int {
        get { clampedHours(UserDefaults.standard.integer(forKey: Keys.offsetHours)) }
        set { UserDefaults.standard.set(clampedHours(newValue), forKey: Keys.offsetHours) }
    }

    /// Whether `device` keeps its own offset instead of the app-wide one.
    static func hasOwnOffset(_ device: TamaDevice) -> Bool {
        UserDefaults.standard.bool(forKey: Keys.ownOffset(for: device))
    }

    static func ownOffsetHours(_ device: TamaDevice) -> Int {
        clampedHours(UserDefaults.standard.integer(forKey: Keys.ownOffsetHours(for: device)))
    }

    /// The shift in effect app-wide, in seconds (0 while Real Time).
    static var appOffset: TimeInterval {
        isShifted ? TimeInterval(offsetHours * 3600) : 0
    }

    /// The shift `device` follows, in seconds.
    static func offset(for device: TamaDevice) -> TimeInterval {
        hasOwnOffset(device) ? TimeInterval(ownOffsetHours(device) * 3600) : appOffset
    }

    /// What time it is for `device`: what its clock is set to.
    static func now(for device: TamaDevice) -> Date {
        Date().addingTimeInterval(offset(for: device))
    }

    /// The phone's calendar, moved by `device`'s shift: its hours are the
    /// device's hours. For code that asks a calendar what hour a real
    /// moment falls in (Tomomix's day and night). The phone's own while
    /// there's no shift.
    static func calendar(for device: TamaDevice) -> Calendar {
        let shift = Int(offset(for: device))
        guard shift != 0 else { return .current }
        var calendar = Calendar.current
        let zone = TimeZone.current
        // TimeZone allows ±18 h from GMT; a far-east zone plus a big
        // shift past that is the same time of day a day earlier.
        var seconds = zone.secondsFromGMT() + shift
        if seconds > 18 * 3600 { seconds -= 24 * 3600 }
        if seconds < -18 * 3600 { seconds += 24 * 3600 }
        calendar.timeZone = TimeZone(secondsFromGMT: seconds) ?? zone
        return calendar
    }

    /// Tomomix's hours (it has no clock of its own, so it follows a new
    /// shift at once). Here so Tomomix's files needn't import TamaCore.
    static var tomomixCalendar: Calendar { calendar(for: DeviceCatalog.tomomix) }

    /// "Set every device's clock now": each device sets its clock to its
    /// own time the next time its engine starts (a running one restarts
    /// to take it: SettingsView does that for the one on screen).
    static func requestSyncForAll() {
        let defaults = UserDefaults.standard
        defaults.set(defaults.integer(forKey: Keys.syncGeneration) + 1, forKey: Keys.syncGeneration)
    }

    /// Just this device (its own offset changed).
    static func requestSync(for device: TamaDevice) {
        UserDefaults.standard.set(-1, forKey: Keys.syncedGeneration(for: device))
    }

    /// Whether `device` still owes a requested sync. Doesn't clear it.
    static func needsSync(_ device: TamaDevice) -> Bool {
        let defaults = UserDefaults.standard
        return defaults.integer(forKey: Keys.syncedGeneration(for: device))
            < defaults.integer(forKey: Keys.syncGeneration)
    }

    /// `device`'s clock was just set to its own time: nothing owed.
    static func markSynced(_ device: TamaDevice) {
        let defaults = UserDefaults.standard
        defaults.set(defaults.integer(forKey: Keys.syncGeneration), forKey: Keys.syncedGeneration(for: device))
    }

    /// What to set `device`'s clock to as its engine starts: its time for
    /// Sync Clock to Now (`syncingNow`) or a sync it still owes, else nil
    /// (the clock stays as it was). Either way nothing is owed after.
    static func clockTime(for device: TamaDevice, syncingNow: Bool) -> Date? {
        guard syncingNow || needsSync(device) else { return nil }
        markSynced(device)
        return now(for: device)
    }

    /// "+3 h", "−2 h", "Real time".
    static func describe(hours: Int) -> String {
        guard hours != 0 else { return String(localized: "Real time") }
        return hours > 0 ? String(localized: "+\(hours) h") : String(localized: "−\(-hours) h")
    }

    /// The phone's time now moved by `hours`, as the phone shows times.
    static func preview(hours: Int, at date: Date = Date()) -> String {
        date.addingTimeInterval(TimeInterval(hours * 3600)).formatted(date: .omitted, time: .shortened)
    }
}

private extension Comparable {
    func clamped(to range: ClosedRange<Self>) -> Self {
        min(max(self, range.lowerBound), range.upperBound)
    }
}
