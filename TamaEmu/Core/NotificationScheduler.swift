import TamaCore
import UIKit
import UserNotifications

/// Which Tama a tapped notification was about, waiting for the gallery
/// to pick it up and scroll there. Set by the delegate below; on a cold
/// launch the tap arrives before the gallery exists, so it waits here.
@MainActor
@Observable
final class NotificationRouter {
    static let shared = NotificationRouter()
    var pendingDeviceID: TamaDevice.ID?

    /// Hands back the waiting device (once) and clears it.
    func take() -> TamaDevice.ID? {
        defer { pendingDeviceID = nil }
        return pendingDeviceID
    }
}

/// iOS suppresses a local notification's banner/sound by default while
/// the app that scheduled it is in the foreground — exactly when the
/// player would actually be looking at the screen. Without opting in via
/// this delegate, a "calling for attention" notification fired while
/// playing is silently swallowed: delivered to the notification center,
/// never actually shown.
private final class ForegroundPresenter: NSObject, UNUserNotificationCenterDelegate {
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .sound, .badge])
    }

    /// The player tapped a notification: open on the Tama it was about.
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let deviceID = response.notification.request.content.userInfo[NotificationScheduler.deviceIDKey] as? String
        DispatchQueue.main.async {
            if let deviceID { NotificationRouter.shared.pendingDeviceID = deviceID }
            completionHandler()
        }
    }
}

/// Fires a local notification when the Tamagotchi needs attention.
/// Authorization is requested once, the first time the user actually has
/// something running (right after importing firmware) rather than at
/// cold launch before they've done anything.
enum NotificationScheduler {
    private static let foregroundPresenter = ForegroundPresenter()
    /// userInfo key naming the Tama a notification is about, so tapping
    /// it can open the app on that Tama's page.
    static let deviceIDKey = "deviceID"

    /// Our own tune, for anything a pet does. The check-in reminder isn't
    /// from a pet and keeps the phone's sound.
    /// iOS can keep playing the old sound until a restart when a file changes
    /// under the same name: give a changed tune a new name.
    static var alertTune: UNNotificationSound {
        UNNotificationSound(named: UNNotificationSoundName("AlertTune3.wav"))
    }

    /// Must run before any notification could possibly be fired while
    /// the app is in the foreground — call once, as early as possible.
    static func configure() {
        UNUserNotificationCenter.current().delegate = foregroundPresenter
    }

    static func requestAuthorizationIfNeeded() {
        UNUserNotificationCenter.current().getNotificationSettings { settings in
            guard settings.authorizationStatus == .notDetermined else { return }
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in }
        }
    }

    /// Only the Tama on screen ever runs live, so while the app is open
    /// a call is one the player is already looking at -- an alert for it
    /// is just noise (e.g. Yasashii's lit buttons trip the call detector
    /// every time one is pressed). Only alert once the app is closed.
    static func fireCallingNotification(device: TamaDevice) {
        DispatchQueue.main.async {
            guard UIApplication.shared.applicationState == .background else { return }
            post(deviceID: device.id, deviceTitle: device.title)
        }
    }

    /// The same alert, handed to iOS now to show at `date`: it needs nothing
    /// running by then (NextCallAlerts).
    static func scheduleCalling(device: TamaDevice, at date: Date) {
        post(deviceID: device.id, deviceTitle: device.title,
             trigger: UNTimeIntervalNotificationTrigger(timeInterval: max(1, date.timeIntervalSinceNow), repeats: false))
    }

    /// It became a child, a teen... Doesn't say who: that's for the player to see.
    static func fireGrownNotification(device: TamaDevice) {
        DispatchQueue.main.async {
            guard UIApplication.shared.applicationState == .background else { return }
            postGrown(device)
        }
    }

    static func scheduleGrown(device: TamaDevice, at date: Date) {
        postGrown(device, trigger: UNTimeIntervalNotificationTrigger(timeInterval: max(1, date.timeIntervalSinceNow), repeats: false))
    }

    /// Takes back scheduled alerts that haven't shown yet. Waits
    /// on a system service: not on the main thread.
    static func cancelScheduledCalling(_ devices: [TamaDevice]) {
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: devices.flatMap { [identifier($0.title), grownIdentifier($0)] })
    }

    private static func identifier(_ deviceTitle: String) -> String { "tama-calling-\(deviceTitle)" }

    private static func grownIdentifier(_ device: TamaDevice) -> String { "tama-grown-\(device.id)" }

    private static func postGrown(_ device: TamaDevice, trigger: UNNotificationTrigger? = nil) {
        let content = UNMutableNotificationContent()
        content.title = String(localized: "Your \(device.title) is growing up!")
        content.body = String(localized: "Come see who they became.")
        content.sound = alertTune
        content.userInfo = [deviceIDKey: device.id]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: grownIdentifier(device), content: content, trigger: trigger))
    }

    private static func post(deviceID: TamaDevice.ID, deviceTitle: String, trigger: UNNotificationTrigger? = nil) {
        let content = UNMutableNotificationContent()
        content.title = String(localized: "Your \(deviceTitle) is calling")
        content.body = String(localized: "It needs your attention.")
        content.sound = alertTune
        content.userInfo = [deviceIDKey: deviceID]

        let request = UNNotificationRequest(
            // One per Tama: a newer call replaces the older one in
            // Notification Center instead of piling up beside it.
            identifier: identifier(deviceTitle),
            content: content,
            trigger: trigger
        )
        UNUserNotificationCenter.current().add(request)
    }
}
