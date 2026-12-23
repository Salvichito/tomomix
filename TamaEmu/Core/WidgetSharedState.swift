import AppIntents
import CoreGraphics
import Foundation
import TamaCore
import UIKit
import WidgetKit

/// The shared App Group container TamaEmu and its (future) widget extension
/// both read/write — the widget is a pure viewer, it runs no simulation of
/// its own, so this is the only channel between the two.
enum WidgetSharedState {
    static let appGroupID = "group.com.fluorescente.TamaEmu"

    /// Kind string for the widget's StaticConfiguration/the app's
    /// reloadTimelines(ofKind:) call — one shared constant rather than a
    /// literal duplicated in both targets, since a typo there would
    /// silently no-op reloads forever.
    static let widgetKind = "TamaLCDWidget"

    /// The link a home-screen widget opens: tomomix://tama?id=<this Tama's
    /// id>. Keyed on the per-Tama id, so a widget set to a second iD L
    /// opens that one, not the first.
    static func openURL(for deviceID: String) -> URL? {
        var parts = URLComponents()
        parts.scheme = "tomomix"
        parts.host = "tama"
        parts.queryItems = [URLQueryItem(name: "id", value: deviceID)]
        return parts.url
    }

    /// The Tama id inside a widget link, or nil for any other URL.
    static func deviceID(fromOpenURL url: URL) -> String? {
        guard url.scheme == "tomomix", url.host == "tama",
              let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        return parts.queryItems?.first { $0.name == "id" }?.value
    }

    /// Kind string for the lock screen "left alone for" widget — a
    /// separate, non-configurable widget (no per-Tama picker), so it needs
    /// its own kind distinct from the home screen widget's.
    static let neglectWidgetKind = "TamaNeglectWidget"

    static var containerURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupID)
    }

    /// Per device, since several Tamas can now be live/published
    /// independently — filenames keyed by device.id, mirroring
    /// SavePaths' own `<id>.bin`/`<id>.sav` naming.
    static func latestFramePath(for device: TamaDevice) -> URL? {
        containerURL?.appendingPathComponent("latest_frame_\(device.id).png")
    }

    /// The gallery and backup list use the original, fully decorated screen.
    static func homeFramePath(for device: TamaDevice) -> URL? {
        containerURL?.appendingPathComponent("home_frame_\(device.id).png")
    }

    static var sharedDefaults: UserDefaults? {
        UserDefaults(suiteName: appGroupID)
    }

    /// Non-optional, for @AppStorage call sites (which need a concrete
    /// store) — falls back to .standard only if the App Group container
    /// somehow isn't available, same silent-degrade posture as `publish`.
    static var sharedDefaultsOrStandard: UserDefaults {
        sharedDefaults ?? .standard
    }

    /// Settings' "LCD Screen Effect" toggle, stored in the App Group suite
    /// (not AppSettings' UserDefaults.standard) specifically so the widget
    /// reads the exact same value the in-app screen does — one source of
    /// truth instead of a value that needs mirroring between the two.
    /// Stays global/flat — it's a display preference, not per-pet data.
    static let lcdEffectEnabledKey = "lcdEffectEnabled"

    /// Settings' "Screen Glare" toggle: the light reflection over every
    /// device's screen, and over the color devices' widgets. Same store as
    /// lcdEffectEnabled, for the same reason.
    static let screenGlareEnabledKey = "screenGlareEnabled"

    static func deviceTitle(for device: TamaDevice) -> String? {
        sharedDefaults?.string(forKey: "deviceTitle.\(device.id)")
    }

    static func lastUpdated(for device: TamaDevice) -> Date? {
        sharedDefaults?.object(forKey: "lastUpdated.\(device.id)") as? Date
    }

    private static let appClosedAtKey = "appClosedAt"

    /// When the app as a whole was last backgrounded — global, not
    /// per-device, since the lock screen "left alone for" timer is about
    /// the player leaving the app entirely, not which pet's page they last
    /// had open. Stamped by the app's own scenePhase handler, not by
    /// per-page swiping between owned Tamas.
    static var appClosedAt: Date? {
        sharedDefaults?.object(forKey: appClosedAtKey) as? Date
    }

    /// Stamps now as the app-closed time and nudges the lock screen widget
    /// to pick it up — needed because the relative-time text itself ticks
    /// on its own once displayed, but WidgetKit still needs a new timeline
    /// entry to learn the start date changed at all.
    static func recordAppClosed() {
        sharedDefaults?.set(Date(), forKey: appClosedAtKey)
        WidgetCenter.shared.reloadTimelines(ofKind: neglectWidgetKind)
        WidgetCenter.shared.reloadTimelines(ofKind: widgetKind)
    }

    /// Minute granularity, never seconds. Starts at "1m" immediately and
    /// steps up exactly as each full minute elapses (floor+1, so it never
    /// reads "0m"), then switches to the "Xh Ym" form once past an hour.
    /// Shared by both the lock screen neglect widget and the home screen
    /// widget's own neglect badge so the two never drift apart.
    static func formatNeglectDuration(_ elapsed: TimeInterval) -> String {
        let totalMinutes = Int(elapsed / 60) + 1
        if totalMinutes < 60 {
            return "\(totalMinutes)m"
        }
        let hours = totalMinutes / 60
        let minutes = totalMinutes % 60
        return "\(hours)h \(minutes)m"
    }

    private static let ownedDeviceIDsKey = "ownedDeviceIDs"

    /// The widget extension runs in its own sandbox — `FileManager`'s
    /// `.applicationSupportDirectory` resolves to a different, per-process
    /// container there than in the main app, so `SavePaths`/
    /// `ActiveDeviceLookup`'s on-disk checks silently see nothing when
    /// called from the widget. The App Group suite is the only thing
    /// actually shared between the two processes, so the main app mirrors
    /// "which devices are owned" here whenever it changes, and the
    /// widget's configuration picker (`SelectTamaIntent`) reads from here
    /// instead of trying to stat files itself.
    static func publishOwnedDevices(_ devices: [TamaDevice]) {
        sharedDefaults?.set(devices.map(\.id), forKey: ownedDeviceIDsKey)
    }

    static func ownedDeviceIDs() -> [String] {
        sharedDefaults?.stringArray(forKey: ownedDeviceIDsKey) ?? []
    }

    static var lcdEffectEnabled: Bool {
        get { sharedDefaults?.object(forKey: lcdEffectEnabledKey) as? Bool ?? true }
        set { sharedDefaults?.set(newValue, forKey: lcdEffectEnabledKey) }
    }

    static var screenGlareEnabled: Bool {
        sharedDefaults?.object(forKey: screenGlareEnabledKey) as? Bool ?? lcdEffectEnabled
    }

    /// The glare used to be part of LCD Screen Effect. Whoever had turned
    /// that off starts with the glare off too; from then on the two
    /// switches are independent. Runs once, at app launch.
    static func migrateScreenGlare() {
        let defaults = sharedDefaultsOrStandard
        guard defaults.object(forKey: screenGlareEnabledKey) == nil else { return }
        defaults.set(defaults.object(forKey: lcdEffectEnabledKey) as? Bool ?? true, forKey: screenGlareEnabledKey)
    }

    private static let isPremiumKey = "isPremium"

    /// Mirrors PurchaseManager.isPremium into the App Group suite — the
    /// widget extension is a separate process with no StoreKit entitlement
    /// check of its own, so this is the only way it learns whether to show
    /// the live LCD or a locked placeholder. Written by PurchaseManager on
    /// every entitlement change (including at launch), read by both widgets.
    static var isPremium: Bool {
        get { sharedDefaults?.bool(forKey: isPremiumKey) ?? false }
        set { sharedDefaults?.set(newValue, forKey: isPremiumKey) }
    }

    /// Settings changes to lcdEffectEnabled or Screen Glare don't touch the frame/timestamp
    /// `publish()` already handles, so they need their own nudge to reach
    /// the widget before its next natural refresh (which can be ~30min out).
    static func requestWidgetRefresh() {
        WidgetCenter.shared.reloadTimelines(ofKind: widgetKind)
    }

    /// Only report a new frame after its PNG has replaced the previous one.
    @discardableResult
    static func publish(image: CGImage, device: TamaDevice, homeImage: CGImage? = nil) -> Bool {
        guard let framePath = latestFramePath(for: device) else { return false }
        // A Pix can switch off. Tomomix always has a full scene, even at night.
        if device.family == .pix && isScreenOff(image) { return false }
        if device.family == .tomomix && isScreenOff(image, requireFullFrame: true) { return false }
        guard let pngData = UIImage(cgImage: image).pngData() else { return false }
        do {
            if let homeImage {
                if device.family == .tomomix && isScreenOff(homeImage, requireFullFrame: true) { return false }
                guard let homePath = homeFramePath(for: device),
                      let homeData = UIImage(cgImage: homeImage).pngData() else { return false }
                try homeData.write(to: homePath, options: .atomic)
            }
            try pngData.write(to: framePath, options: .atomic)
        } catch {
            return false
        }
        sharedDefaults?.set(device.title, forKey: "deviceTitle.\(device.id)")
        sharedDefaults?.set(Date(), forKey: "lastUpdated.\(device.id)")
        WidgetCenter.shared.reloadTimelines(ofKind: widgetKind)
        return true
    }

    /// Reject a black display and, for Tomomix, a partial or missing scene.
    /// Validate the unadorned scene as well as the final widget image.
    static func isScreenOff(_ image: CGImage, requireFullFrame: Bool = false) -> Bool {
        let side = 32
        var pixels = [UInt8](repeating: 0, count: side * side * 4)
        let drawn = pixels.withUnsafeMutableBytes { buf -> Bool in
            guard let ctx = CGContext(data: buf.baseAddress, width: side, height: side, bitsPerComponent: 8,
                                      bytesPerRow: side * 4, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            ctx.interpolationQuality = .low
            ctx.draw(image, in: CGRect(x: 0, y: 0, width: side, height: side))
            return true
        }
        guard drawn else { return requireFullFrame }
        var lit = 0
        var opaque = 0
        for i in stride(from: 0, to: pixels.count, by: 4) {
            if pixels[i + 3] >= 240 { opaque += 1 }
            if max(pixels[i], pixels[i + 1], pixels[i + 2]) > 24 {
                lit += 1
                if !requireFullFrame && lit > 4 { return false }
            }
        }
        return lit <= 4 || (requireFullFrame && opaque < side * side * 9 / 10)
    }

    /// The player renamed this Tama: show the new name on its widget now,
    /// not at its next frame.
    static func publishTitle(of device: TamaDevice) {
        sharedDefaults?.set(device.title, forKey: "deviceTitle.\(device.id)")
        WidgetCenter.shared.reloadTimelines(ofKind: widgetKind)
    }

    /// The last frame this device actually showed, read straight off disk —
    /// fast enough to call synchronously on launch so the play screen has
    /// *something* real to show immediately, instead of a black screen,
    /// while the engine loads/catches up off the main thread.
    static func loadLastFrameImage(for device: TamaDevice) -> CGImage? {
        guard let framePath = latestFramePath(for: device),
              let image = UIImage(contentsOfFile: framePath.path) else { return nil }
        return image.cgImage
    }
}

/// A, B or C pressed on the home-screen widget. LiveActivityIntent makes
/// iOS run perform() in the app's own process (woken in the background if
/// needed), not in the widget's: only the app can run a Tama. The app
/// updates Tomomix immediately or gives an emulated toy time to react.
/// When perform() returns, iOS redraws the widget with the
/// new picture. Nothing keeps running afterwards, so it costs no battery
/// between presses.
///
/// Compiled into both targets (this file is shared); `handler` is set
/// only by the app, so in the widget process it stays nil.
struct PressWidgetButtonIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "Press Button"
    static var isDiscoverable = false

    @Parameter(title: "Device") var deviceID: String
    /// InputController.Button raw value: 0 = A, 1 = B, 2 = C, or
    /// `refresh` for the refresh button (nothing pressed).
    @Parameter(title: "Button") var button: Int

    static let refresh = -1

    init() {}
    init(deviceID: String, button: Int) {
        self.deviceID = deviceID
        self.button = button
    }

    /// Set at app launch (TamaEmuApp). Runs the press and returns once the
    /// new frame is published.
    nonisolated(unsafe) static var handler: (@MainActor (String, Int) async -> Void)?

    func perform() async throws -> some IntentResult {
        if let handler = Self.handler {
            WidgetPressLog.add("perform in app: \(deviceID) button \(button)")
            await handler(deviceID, button)
            WidgetPressLog.add("perform done")
        }
        return .result()
    }
}

/// Debug trail for widget button presses: plain lines with times in
/// Documents/widget-press.log, so they can be copied off a plugged-in phone
/// (devicectl) without admin rights. Kept short: trimmed past 64 KB.
enum WidgetPressLog {
    static func add(_ line: String) {
        guard let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else { return }
        let url = dir.appendingPathComponent("widget-press.log")
        let stamp = ISO8601DateFormatter.string(from: Date(), timeZone: .current, formatOptions: [.withTime, .withColonSeparatorInTime, .withFractionalSeconds])
        let text = "\(stamp) \(line)\n"
        if let h = try? FileHandle(forWritingTo: url) {
            defer { try? h.close() }
            if (try? h.seekToEnd()) ?? 0 > 65_536 { try? h.truncate(atOffset: 0) }
            try? h.write(contentsOf: Data(text.utf8))
        } else {
            try? Data(text.utf8).write(to: url)
        }
    }
}
