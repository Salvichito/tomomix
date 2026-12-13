import SwiftUI
import UserNotifications

/// Tomomix on Apple Watch: a remote for the Tama on the phone. The Tama
/// keeps living on the iPhone; this shows its screen and sends A/B/C.
@main
struct TamaWatchApp: App {
    @State private var link = WatchLink()

    init() {
        // Set before the first notification tap can arrive (a tap can be
        // what launches this app).
        UNUserNotificationCenter.current().delegate = WatchNotificationTap.shared
    }

    var body: some Scene {
        WindowGroup {
            WatchScreenView()
                .environment(link)
        }
    }
}

/// The phone's "Your … is calling" notifications also show on the watch.
/// Tapping one there opens this app; the notification names the Tama it
/// was about (the same "deviceID" key the phone uses), and the phone is
/// asked to put that Tama on screen so the watch shows it.
final class WatchNotificationTap: NSObject, UNUserNotificationCenterDelegate {
    static let shared = WatchNotificationTap()

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let deviceID = response.notification.request.content.userInfo["deviceID"] as? String
        DispatchQueue.main.async {
            if let deviceID { WatchLink.requestDevice(deviceID) }
            completionHandler()
        }
    }

    /// Shown while the watch app is open too (it would be swallowed
    /// otherwise). The phone only sends calls while its app is closed.
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .sound])
    }
}
