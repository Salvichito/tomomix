import AppIntents
import TamaCore

/// One owned Tama, as the widget configuration picker sees it.
struct TamaEntity: AppEntity {
    let id: String
    var displayName: String

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Device"
    static var defaultQuery = TamaEntityQuery()

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(title: "\(displayName)")
    }
}

struct TamaEntityQuery: EntityQuery {
    /// "Owned" here means "the main app last told us about it" — the
    /// widget extension runs in its own sandbox, so it can't stat the main
    /// app's save files itself (ActiveDeviceLookup/SavePaths resolve to a
    /// different, empty container when called from here). WidgetSharedState
    /// mirrors the owned-device list into the one place both processes
    /// actually share: the App Group's UserDefaults suite.
    private func ownedDevices() -> [TamaDevice] {
        // find(name:) rather than filtering all(): the built-in tomomix
        // isn't in all(), which only lists models a file can be imported for.
        WidgetSharedState.ownedDeviceIDs().compactMap(DeviceCatalog.find(name:))
    }

    func entities(for identifiers: [String]) async -> [TamaEntity] {
        let idSet = Set(identifiers)
        return ownedDevices()
            .filter { idSet.contains($0.id) }
            .map { TamaEntity(id: $0.id, displayName: $0.title) }
    }

    func suggestedEntities() async -> [TamaEntity] {
        ownedDevices().map { TamaEntity(id: $0.id, displayName: $0.title) }
    }
}

/// Lets each home-screen widget instance be configured (long-press → Edit
/// Widget) to one specific owned Tama, since several can be owned at once
/// now — one widget instance per Tama the player wants to watch.
struct SelectTamaIntent: WidgetConfigurationIntent {
    static var title: LocalizedStringResource = "Choose Device"
    /// Shown in Edit Widget: what a widget can and can't do (Salvador, 2026-12-20).
    static var description = IntentDescription("A widget shows a picture of your device, not a live screen. Buttons work, but each tap takes a moment and the picture can lag a few seconds behind. Your phone also decides how often widgets update on their own, so tap ↻ for the latest picture, and open the app for real play.")

    @Parameter(title: "Device")
    var tama: TamaEntity?

    /// Buttons laid over the screen: tap one to press it on the device.
    @Parameter(title: "Buttons", default: false)
    var showButtons: Bool?

    /// A refresh in the top corner: redraws this device, nothing pressed.
    @Parameter(title: "Refresh Button", default: true)
    var showRefresh: Bool?

    /// Only matters with tinted or clear Home Screen icons.
    @Parameter(title: "Tinted Look", default: .tinted)
    var tintedLook: TintedLook?
}

/// How the widget's Tama screen looks when the Home Screen uses tinted or
/// clear icons. In that mode iOS redraws widgets in one color, and an
/// opaque full-color picture with no hint turns into a solid white block.
enum TintedLook: String, AppEnum {
    case tinted
    case greyscale
    case fullColor

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Tinted Look"
    static var caseDisplayRepresentations: [TintedLook: DisplayRepresentation] = [
        .tinted: "Match Icon Tint",
        .greyscale: "Greyscale",
        .fullColor: "Full Color",
    ]
}
