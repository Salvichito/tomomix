import Foundation
import TamaCore

/// Whether a device's clock is frozen — excluded from catch-up until
/// manually unpaused. Purely a "stop time for this pet until I come back"
/// toggle, not a performance optimization (a non-visible gallery page is
/// already dormant for free). Mirrors SavePaths' lastSavedAt key pattern.
enum DevicePauseState {
    static func isPaused(_ device: TamaDevice) -> Bool {
        UserDefaults.standard.bool(forKey: key(device))
    }

    static func setPaused(_ paused: Bool, for device: TamaDevice) {
        UserDefaults.standard.set(paused, forKey: key(device))
        if paused { UserDefaults.standard.set(Date(), forKey: momentKey(device)) }
    }

    /// When it was last paused, for unpausing to skip only the time since
    /// (SavePaths.skipPause). Nil for a pet paused before Dec 2026, or whose
    /// save was replaced: then unpausing owes nothing. Stays after unpausing.
    static func pausedAt(_ device: TamaDevice) -> Date? {
        UserDefaults.standard.object(forKey: momentKey(device)) as? Date
    }

    static func forgetMoment(_ device: TamaDevice) {
        UserDefaults.standard.removeObject(forKey: momentKey(device))
    }

    static func clear(_ device: TamaDevice) {
        UserDefaults.standard.removeObject(forKey: key(device))
        forgetMoment(device)
    }

    private static func key(_ device: TamaDevice) -> String { "paused.\(device.id)" }
    private static func momentKey(_ device: TamaDevice) -> String { "pausedAt.\(device.id)" }
}

/// Devices the player archived (Premium): paused, and kept off the play
/// pages, dots, widget picker and Watch until restored. Their save files
/// are untouched; only this list (in gallery order) says they're put away.
/// Android: Settings.archivedIds.
enum ArchivedDevices {
    private static let key = "archivedDeviceIDs"

    static func ids() -> [TamaDevice.ID] {
        UserDefaults.standard.stringArray(forKey: key) ?? []
    }

    static func set(_ ids: [TamaDevice.ID]) {
        if ids.isEmpty {
            UserDefaults.standard.removeObject(forKey: key)
        } else {
            UserDefaults.standard.set(ids, forKey: key)
        }
    }
}
