import SwiftUI
import WidgetKit

/// Full-bleed LCD look — no plastic shell/bezel at all, just the screen
/// texture (see LCDScreenEffect, shared with the in-app LCDView so the two
/// never drift apart), gated by the same Settings toggle as the app.
struct TamaWidgetView: View {
    let entry: TamaEntry
    /// .accented = the Home Screen uses tinted or clear icons.
    @Environment(\.widgetRenderingMode) private var renderingMode

    private var isAccented: Bool { renderingMode == .accented }

    private var accentedMode: WidgetAccentedRenderingMode {
        switch entry.tintedLook {
        case .tinted: return .accentedDesaturated
        case .greyscale: return .desaturated
        case .fullColor: return .fullColor
        }
    }

    var body: some View {
        GeometryReader { geo in
            Group {
                if !entry.isPremium {
                    VStack(spacing: 4) {
                        Image(systemName: "lock.fill")
                            .font(.title2)
                        Text("Premium")
                            .font(.caption2.bold())
                    }
                    .foregroundStyle(.secondary)
                } else if let image = entry.image {
                    // Without the accented-mode hint, iOS fills this opaque
                    // picture with one flat color: a plain white rectangle
                    // on tinted / clear Home Screens. The LCD texture is
                    // left off there too — its overlay layers would get the
                    // same flat fill and cover the Tama.
                    Image(uiImage: image)
                        .resizable()
                        .interpolation(.none)
                        .widgetAccentedRenderingMode(accentedMode)
                        .scaledToFill()
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                        .lcdScreenEffect(enabled: entry.screenEffect && !isAccented)
                        // Dims while a button press is on its way.
                        .invalidatableContent()
                } else {
                    VStack(spacing: 4) {
                        // The Tomomix app icon, a copy of the main app's
                        // default icon preview (the widget can't read the
                        // app's own asset catalog).
                        Image("WidgetAppIcon")
                            .resizable()
                            .widgetAccentedRenderingMode(.fullColor)
                            .aspectRatio(contentMode: .fit)
                            .frame(height: min(geo.size.height * 0.35, 56))
                        Text(entry.isConfigured ? String(localized: "Open Tomomix") : String(localized: "Long-press to choose a device"))
                            .font(.caption2)
                            .multilineTextAlignment(.center)
                    }
                    .foregroundStyle(.secondary)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .overlay(alignment: .topTrailing) {
                // Only once there's an actual Tama on screen to be neglected
                // — the "long-press to choose a Tama" placeholder has
                // nothing to count. A dark capsule behind the text keeps it
                // legible over whatever colors the LCD frame underneath
                // happens to have, unlike the lock screen widget's flat
                // system tint.
                if entry.isPremium, let appClosedAt = entry.appClosedAt, entry.image != nil {
                    WidgetBadge { Text(WidgetSharedState.formatNeglectDuration(max(0, entry.date.timeIntervalSince(appClosedAt)))) }
                        .padding([.top, .trailing], 6)
                }
            }
        }
        .overlay(alignment: .bottom) {
            if entry.showButtons, let id = entry.deviceID {
                WidgetButtonRow(deviceID: id)
            }
        }
        .overlay(alignment: .topLeading) {
            // Its own switch in Edit Widget. Top left, away from the
            // time-away badge, and drawn exactly like it. Redraws this Tama
            // only and leaves that timer alone (it's about the whole app).
            if entry.showRefresh, let id = entry.deviceID {
                Button(intent: PressWidgetButtonIntent(deviceID: id, button: PressWidgetButtonIntent.refresh)) {
                    WidgetBadge { Image(systemName: "arrow.clockwise") }
                }
                .buttonStyle(.plain)
                .accessibilityLabel(String(localized: "Refresh"))
                .padding([.top, .leading], 6)
            }
        }
        // Tapping opens the app on this widget's own Tama, not whichever
        // page the app was last on. Unconfigured widgets just open the app.
        .widgetURL(entry.deviceID.flatMap(WidgetSharedState.openURL(for:)))
        // Mandatory on iOS 17 — a plain background color/material alone
        // triggers a runtime warning and visibly broken rendering.
        .containerBackground(for: .widget) {
            Color(.systemBackground)
        }
    }
}

/// Three buttons over the bottom of the picture, unlabeled like the app's
/// and the watch's (left, middle, right): small smoky glass pebbles,
/// see-through enough that the screen still shows behind them. Each runs
/// PressWidgetButtonIntent; the rest of the widget still opens the app.
private struct WidgetButtonRow: View {
    let deviceID: String
    @Environment(\.widgetRenderingMode) private var renderingMode

    var body: some View {
        HStack(spacing: 14) {
            ForEach(0..<3, id: \.self) { index in
                Button(intent: PressWidgetButtonIntent(deviceID: deviceID, button: index)) {
                    Circle()
                        .fill(.black.opacity(renderingMode == .accented ? 0.15 : 0.32))
                        .overlay(
                            Circle().strokeBorder(
                                LinearGradient(colors: [.white.opacity(0.6), .white.opacity(0.12)],
                                               startPoint: .top, endPoint: .bottom),
                                lineWidth: 1
                            )
                        )
                        .frame(width: 24, height: 24)
                        .shadow(color: .black.opacity(0.25), radius: 2, y: 1)
                        .widgetAccentable()
                }
                .buttonStyle(.plain)
                .accessibilityLabel([String(localized: "a11y.button.a", defaultValue: "A"),
                                     String(localized: "a11y.button.b", defaultValue: "B"),
                                     String(localized: "a11y.button.c", defaultValue: "C")][index])
            }
        }
        .padding(.bottom, 8)
    }
}

/// The look shared by the two corner badges (time away, refresh), so they
/// match in size, height and opacity: a dark capsule behind white text,
/// legible over any LCD colors.
private struct WidgetBadge<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        content
            .font(.system(size: 12, weight: .bold))
            .foregroundStyle(.white)
            .frame(minWidth: 14, minHeight: 15)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(Capsule().fill(Color.black.opacity(0.55)))
    }
}
