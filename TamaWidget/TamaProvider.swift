import AppIntents
import TamaCore
import UIKit
import WidgetKit

struct TamaEntry: TimelineEntry {
    var date: Date
    let image: UIImage?
    let deviceTitle: String?
    /// Distinguishes "configured, but this Tama hasn't published a frame
    /// yet" from "never configured" — the two placeholders read differently
    /// (see TamaWidgetView).
    let isConfigured: Bool
    /// Same app-wide "last closed" stamp the lock screen neglect widget
    /// reads — see WidgetSharedState.recordAppClosed(). Threaded through so
    /// TamaWidgetView can show its own neglect badge without a second
    /// provider.
    let appClosedAt: Date?
    /// Mirrored from PurchaseManager via WidgetSharedState — widgets are a
    /// Premium feature, so a free user sees a locked placeholder instead of
    /// the live LCD regardless of how this instance is configured.
    let isPremium: Bool
    /// Per-widget choice for tinted / clear Home Screens (Edit Widget).
    var tintedLook: TintedLook = .tinted
    /// Scanlines, only where the app itself draws them: every
    /// color device (TamaDeviceFamily.usesLCDView), and only while the LCD
    /// Screen Effect setting is on. Other models have no such effect, and
    /// Tomomix's own Retro Screen is already in its published picture.
    var screenEffect: Bool = false
    /// The glass reflection, on the same devices (Settings' Screen Glare).
    var screenGlare: Bool = false
    /// Dot screens shrink smoothly (TamaDeviceFamily.hasDotGrid).
    var hasDotGrid: Bool = false
    /// This Tama's own id (not its model: two iD Ls are two ids), so a
    /// tap on the widget opens the app on this Tama's page.
    var deviceID: String? = nil
    /// Edit Widget → Buttons: three buttons laid over the picture.
    var showButtons: Bool = false
    /// Edit Widget → Refresh Button.
    var showRefresh: Bool = true
}

/// Pure viewer — runs no simulation of its own. Just reads whatever the
/// main app (or its BGAppRefreshTask) last wrote to the shared App Group
/// container for whichever Tama this widget instance is configured to.
struct TamaProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> TamaEntry {
        TamaEntry(date: Date(), image: nil, deviceTitle: nil, isConfigured: false, appClosedAt: nil, isPremium: WidgetSharedState.isPremium)
    }

    func snapshot(for configuration: SelectTamaIntent, in context: Context) async -> TamaEntry {
        currentEntry(for: configuration, at: Date())
    }

    /// The image/title/isConfigured fields only ever change when the main
    /// app republishes (which itself nudges WidgetKit to reload), so one
    /// entry per 30 minutes would be plenty for those alone. But the
    /// neglect badge needs to tick forward minute-by-minute like the lock
    /// screen widget does, so this pre-computes a full timeline of
    /// per-minute entries up to that same refresh horizon instead of just
    /// one — same reasoning as TamaNeglectProvider.getTimeline.
    func timeline(for configuration: SelectTamaIntent, in context: Context) async -> Timeline<TamaEntry> {
        let now = Date()
        // A request for the next refresh, not a guarantee — WidgetKit's
        // own budget decides the real cadence.
        let minutes = 30
        let nextRefresh = now.addingTimeInterval(Double(minutes) * 60)
        // The time-away badge is the only thing that changes between
        // entries. Read one consistent picture, even if another tap arrives.
        let first = currentEntry(for: configuration, at: now)
        var entries = [first]
        if first.appClosedAt != nil {
            for minute in 1..<minutes {
                var entry = first
                entry.date = now.addingTimeInterval(Double(minute) * 60)
                entries.append(entry)
            }
        }
        return Timeline(entries: entries, policy: .after(nextRefresh))
    }

    private func currentEntry(for configuration: SelectTamaIntent, at date: Date) -> TamaEntry {
        guard let id = configuration.tama?.id, let device = DeviceCatalog.find(name: id) else {
            return TamaEntry(date: date, image: nil, deviceTitle: nil, isConfigured: false, appClosedAt: nil, isPremium: WidgetSharedState.isPremium, tintedLook: configuration.tintedLook ?? .tinted)
        }
        // The tomomix is free in full, its widget included.
        let isPremium = WidgetSharedState.isPremium || device.family == .tomomix
        // Existing installs and restored backups may only have the full frame until the next refresh.
        let image = [WidgetSharedState.homeFramePath(for: device), WidgetSharedState.latestFramePath(for: device)]
            .lazy.compactMap { $0.flatMap { UIImage(contentsOfFile: $0.path) } }.first
        return TamaEntry(
            date: date,
            image: image,
            deviceTitle: WidgetSharedState.deviceTitle(for: device),
            isConfigured: true,
            appClosedAt: WidgetSharedState.appClosedAt,
            isPremium: isPremium,
            tintedLook: configuration.tintedLook ?? .tinted,
            screenEffect: WidgetSharedState.lcdEffectEnabled && device.family.usesLCDView,
            screenGlare: WidgetSharedState.screenGlareEnabled && device.family.usesLCDView,
            hasDotGrid: device.family.hasDotGrid,
            deviceID: device.id,
            showButtons: (configuration.showButtons ?? false) && isPremium && image != nil,
            showRefresh: (configuration.showRefresh ?? true) && isPremium && image != nil
        )
    }
}
