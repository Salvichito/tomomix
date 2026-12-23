import SwiftUI

/// The retro screen (Tomomix settings): big pixels and dark scan lines
/// between the rows, like an old low-resolution screen. iOS draws the
/// screen at 128 pixels across and blows it up without smoothing,
/// plus a still overlay of lines: no per-frame work of our own.
struct TomoRetroScreen: ViewModifier {
    static let settingKey = "tomomix.retroScreen"
    let enabled: Bool
    let side: CGFloat
    @AppStorage(WidgetSharedState.screenGlareEnabledKey, store: WidgetSharedState.sharedDefaultsOrStandard)
    private var screenGlareEnabled = true

    /// The same dot grid as the color Tamas' 128×128 screens.
    static let pixelsAcross: CGFloat = 128

    func body(content: Content) -> some View {
        if enabled, side > 0 {
            // Skies switch to flat color bands (TomoSky), so nothing gets
            // dithered when it's blown up into big pixels.
            LowResolution(content: content.environment(\.tomoRetro, true),
                          pixelsPerPoint: Self.pixelsAcross / side)
                // Exactly the other Tamas' scanlines and glass sheen.
                .lcdScreenEffect(rows: Self.pixelsAcross, glare: screenGlareEnabled)
        } else {
            content
        }
    }
}

private struct TomoRetroKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    /// Inside the Retro Screen: draw flat colors, no smooth gradients.
    var tomoRetro: Bool {
        get { self[TomoRetroKey.self] }
        set { self[TomoRetroKey.self] = newValue }
    }
}

/// Hosts a view in a layer that iOS renders at a low resolution and
/// scales up with "nearest" filtering: hard square pixels.
private struct LowResolution<Content: View>: UIViewControllerRepresentable {
    let content: Content
    let pixelsPerPoint: CGFloat

    func makeUIViewController(context: Context) -> UIHostingController<Content> {
        let host = UIHostingController(rootView: content)
        host.view.backgroundColor = .clear
        host.view.layer.shouldRasterize = true
        host.view.layer.rasterizationScale = pixelsPerPoint
        host.view.layer.magnificationFilter = .nearest
        return host
    }

    func updateUIViewController(_ host: UIHostingController<Content>, context: Context) {
        host.rootView = content
        host.view.layer.rasterizationScale = pixelsPerPoint
    }
}

// MARK: - Paper Cut look (experiment)

/// Paper Cut (Tomomix settings, on by default): each drawing on the stage
/// looks cut out of paper and laid on the room: a thin white paper edge
/// around its outline and a soft, colored shadow under it. The scenery is
/// drawn from its layers (TomoPaperScenery), without the white veil.
struct TomoPaperCut: ViewModifier {
    static let settingKey = "tomomix.paperCut"
    /// Width of the white paper edge, in points.
    let edge: CGFloat
    /// false: only the shadows, for drawings that already have their own
    /// white edge (the game arrows).
    var outline = true
    @Environment(\.tomoPaper) private var on

    func body(content: Content) -> some View {
        if on, edge > 0, !outline {
            content
                .shadow(color: Self.shadowColor.opacity(0.45), radius: edge * 3, x: edge * 1.2, y: edge * 2.4)
                .shadow(color: .black.opacity(0.14), radius: edge * 0.5, x: 0, y: edge * 0.6)
        } else if on, edge > 0 {
            ZStack {
                // The paper: a white copy of the outline, nudged out a
                // little in 8 directions so it peeks out all round.
                ForEach(0..<8, id: \.self) { i in
                    let a = Double(i) * .pi / 4
                    // (Sized by the drawing itself, so it never spreads out.)
                    content.overlay { Color.white }.mask { content }
                        .offset(x: cos(a) * edge, y: sin(a) * edge)
                }
                content
            }
            .compositingGroup()
            // A soft plum shadow down and to the right (the colorful one),
            // and a thin darker one right at the edge so it looks lifted.
            .shadow(color: Self.shadowColor.opacity(0.45), radius: edge * 3, x: edge * 1.2, y: edge * 2.4)
            .shadow(color: .black.opacity(0.14), radius: edge * 0.5, x: 0, y: edge * 0.6)
        } else {
            content
        }
    }

    static let shadowColor = Color(red: 0x5A / 255, green: 0x3B / 255, blue: 0x8C / 255)
}

private struct TomoPaperKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    /// Paper Cut look is on (Tomomix settings).
    var tomoPaper: Bool {
        get { self[TomoPaperKey.self] }
        set { self[TomoPaperKey.self] = newValue }
    }
}
