import SwiftUI
import TamaCore
import CoreText
import UIKit

/// Wraps the LCD in two soft halos: a wider one behind it that bleeds into
/// the blurred backdrop, and a smaller, more subtle one right at its edge
/// that blends the sharp screen into that backdrop rather than leaving a
/// hard seam. `color` is the screen's own ambient color when its frame is
/// saturated enough to read as one, white otherwise (see
/// `CGImage.vividGlowColor()`).
private struct ScreenGlow: ViewModifier {
    let color: Color

    func body(content: Content) -> some View {
        content
            .background {
                GeometryReader { geo in
                    let side = min(geo.size.width, geo.size.height)
                    RoundedRectangle(cornerRadius: side * LCDView.cornerRadiusRatio, style: .continuous)
                        .fill(color)
                        .blur(radius: side * 0.12)
                        .opacity(0.65)
                }
            }
            .overlay {
                GeometryReader { geo in
                    let side = min(geo.size.width, geo.size.height)
                    RoundedRectangle(cornerRadius: side * LCDView.cornerRadiusRatio, style: .continuous)
                        .strokeBorder(color.opacity(0.7), lineWidth: side * 0.025)
                        .blur(radius: side * 0.02)
                        .opacity(0.4)
                }
                .allowsHitTesting(false)
            }
    }
}

/// One screen size for every Tama, Tomomix included: the screen itself is
/// `side` points square (smaller only on a narrow window), and the glass
/// rim adds `GlassScreenFrame.bezel` on each side, so every framed screen
/// is the same 320-point block in the gallery.
enum ScreenSize {
    static let side: CGFloat = 300
}

/// A screen's rounded square, or the rim around it, with corners worked out
/// from the size it is really drawn at, so they always match the picture
/// inside. `outset` is how far the shape reaches past the screen's edge.
struct ScreenShape: InsettableShape {
    /// Set on the screens whose corners don't scale (P1, V3, T7); nil means
    /// LCDView's share of the side.
    var fixedCorner: CGFloat?
    var outset: CGFloat = 0
    var inset: CGFloat = 0

    func path(in rect: CGRect) -> Path {
        let side = max(0, min(rect.width, rect.height) - 2 * outset)
        let corner = (fixedCorner ?? side * LCDView.cornerRadiusRatio) + outset - inset
        return RoundedRectangle(cornerRadius: max(0, corner), style: .continuous)
            .path(in: rect.insetBy(dx: inset, dy: inset))
    }

    func inset(by amount: CGFloat) -> ScreenShape {
        var shape = self
        shape.inset += amount
        return shape
    }
}

/// Ambient's halo for a screen that keeps its glass rim: just the wide,
/// soft glow, drawn behind the rim (so it tints the glass and bleeds into
/// the backdrop) rather than hugging the bare screen.
private struct RimGlow: ViewModifier {
    let color: Color

    func body(content: Content) -> some View {
        content
            .background {
                GeometryReader { geo in
                    let side = min(geo.size.width, geo.size.height)
                    ScreenShape(outset: GlassScreenFrame.bezel)
                        .fill(color)
                        .blur(radius: side * 0.12)
                        .opacity(0.65)
                }
                .allowsHitTesting(false)
            }
    }
}

extension View {
    /// Ambient glow behind a framed screen.
    func rimGlow(color: Color) -> some View {
        modifier(RimGlow(color: color))
    }

    /// `color` is the Tama's current live frame's ambient color (see
    /// `CGImage.vividGlowColor()`), computed once per frame change by
    /// whoever owns the image rather than here — recomputing it inline in
    /// this view's body ran it again on every unrelated re-render (e.g.
    /// `isPaused` toggling), each of which built its own Core Image
    /// pipeline from scratch.
    func screenGlow(color: Color) -> some View {
        modifier(ScreenGlow(color: color))
    }
}

/// A liquid-glass frame around a screen, the same glass as the A/B/C
/// buttons, with the screen itself looking set into it: a soft inner
/// shadow along its top edge and, for the printed-glass monochrome
/// screens, a faint glare.
///
/// It also sizes the screen: the largest square that fits the space the
/// page has left, at most `ScreenSize.side`. The rim is built around that
/// square, so it hugs the picture on any window size or ratio. Don't size a
/// screen before framing it: a `maxWidth` there keeps its full width when
/// the page is short on height, and the rim ends up wider than the picture.
///
/// The glass lives in its own tiny view (`GlassBezelBackdrop`) whose only
/// input is a number, so a page that re-renders on every LCD frame never
/// rebuilds the glass — rebuilding Liquid Glass that often made the A/B/C
/// buttons flicker. It never takes touches, for the same reason the
/// buttons' glass doesn't (see ButtonPad).
struct GlassScreenFrame: ViewModifier {
    /// The screen's own corner if it doesn't scale; nil: LCDView's.
    let fixedCorner: CGFloat?
    /// Has a glare of its own (LCDView draws the color screens').
    let glare: Bool
    /// Width over height.
    let aspect: CGFloat
    @AppStorage(WidgetSharedState.screenGlareEnabledKey, store: WidgetSharedState.sharedDefaultsOrStandard)
    private var screenGlareEnabled = true

    static let bezel: CGFloat = 10

    func body(content: Content) -> some View {
        let screen = ScreenShape(fixedCorner: fixedCorner)
        content
            .frame(maxWidth: ScreenSize.side, maxHeight: ScreenSize.side / aspect)
            .aspectRatio(aspect, contentMode: .fit)
            .overlay {
                ZStack {
                    // Sunk in: shadow falls from the bezel's top lip.
                    screen
                        .strokeBorder(
                            LinearGradient(
                                colors: [.black.opacity(0.32), .black.opacity(0.06)],
                                startPoint: .top,
                                endPoint: .bottom
                            ),
                            lineWidth: 2.5
                        )
                        .blur(radius: 1.5)
                    if glare && screenGlareEnabled {
                        LinearGradient(
                            stops: [
                                .init(color: .white.opacity(0.22), location: 0),
                                .init(color: .white.opacity(0.05), location: 0.45),
                                .init(color: .clear, location: 0.46)
                            ],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    }
                    // A crisp seam where glass meets screen.
                    screen.strokeBorder(.black.opacity(0.18), lineWidth: 0.75)
                }
                .clipShape(screen)
                .allowsHitTesting(false)
            }
            .padding(Self.bezel)
            .background {
                GlassBezelBackdrop(fixedCorner: fixedCorner)
                    .allowsHitTesting(false)
            }
    }
}

private struct GlassBezelBackdrop: View {
    let fixedCorner: CGFloat?

    var body: some View {
        let shape = ScreenShape(fixedCorner: fixedCorner, outset: GlassScreenFrame.bezel)
        if #available(iOS 27.0, *) {
            shape
                .fill(.clear)
                .glassEffect(.regular, in: shape)
        } else {
            // Same frosted stand-in the buttons use below iOS 27.
            shape
                .fill(.ultraThinMaterial)
                .overlay {
                    shape.strokeBorder(
                        LinearGradient(
                            colors: [.white.opacity(0.6), .white.opacity(0.1)],
                            startPoint: .top,
                            endPoint: .bottom
                        ),
                        lineWidth: 1
                    )
                }
                .shadow(color: .black.opacity(0.14), radius: 8, y: 3)
        }
    }
}

extension View {
    /// See GlassScreenFrame: sizes the screen and frames it. `fixedCorner`
    /// is for screens whose corners don't scale with their size.
    func glassScreenFrame(fixedCorner: CGFloat? = nil, glare: Bool = false, aspect: CGFloat = 1) -> some View {
        modifier(GlassScreenFrame(fixedCorner: fixedCorner, glare: glare, aspect: aspect))
    }
}

extension UIColor {
    /// The page dots' colors. Built from the system's own text color, so
    /// they are dark in light mode and light in dark mode by themselves.
    /// The device name uses the other-pages dot color, so they always match.
    static let pageDotCurrent = UIColor.label.withAlphaComponent(0.8)
    static let pageDotOther = UIColor.label.withAlphaComponent(0.2)
}

/// The Tama's name under its screen, in a flat color that matches the
/// other-pages dots (dark in light mode, light in dark mode).
struct DeviceNameLabel: View {
    let device: TamaDevice
    /// Its PetStats in one number, read while the line under the name is on.
    let petStats: () -> Int32
    @AppStorage(AppSettings.Keys.showPetStats) private var showPetStats = false
    /// Hidden in the compact layout above the Mixing Meets browser.
    @Environment(\.playLayout) private var playLayout

    var body: some View {
        if !playLayout.compactForBrowser {
            VStack(spacing: 2) {
                Text(device.title)
                    .font(.system(size: 17, weight: .heavy, design: .rounded))
                    .foregroundStyle(Color(uiColor: .pageDotOther))
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                if showPetStats { PetStatsLine(device: device, read: petStats) }
            }
            // Counts as empty space (EmptySpaceHold).
            .allowsHitTesting(false)
        }
    }
}

/// Under the name (Settings > Display > Pet Stats): hunger, happiness
/// (Digimon: strength) and care mistakes, small and faint. Empty for an egg
/// or a toy with no pet. Android: PetStatsLine in Shell.kt.
private struct PetStatsLine: View {
    let device: TamaDevice
    let read: () -> Int32
    @State private var stats: PetStats?

    var body: some View {
        HStack(spacing: 13) {
            if let stats {
                part("fork.knife", stats.hunger.formatted(.percent))
                part(isDigimon ? "dumbbell.fill" : "heart.fill", stats.happiness.formatted(.percent))
                if let mistakes = stats.mistakes {
                    part("exclamationmark.triangle.fill", mistakes.formatted())
                }
            }
        }
        .font(.system(size: 12, weight: .semibold, design: .rounded).monospacedDigit())
        .foregroundStyle(Color(uiColor: UIColor.label.withAlphaComponent(0.4)))
        .lineLimit(1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: spoken))
        .accessibilityHidden(stats == nil)
        .onAppear { stats = PetStats.latest(device.id, now: read()) }
        .task(id: device.id) {
            while !Task.isCancelled {
                let now = PetStats.latest(device.id, now: read())
                if now != stats { stats = now }
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }

    private var isDigimon: Bool { device.modelID.hasPrefix("digimon") }

    private func part(_ symbol: String, _ value: String) -> some View {
        HStack(spacing: 3) {
            Image(systemName: symbol).font(.system(size: 9, weight: .semibold))
            Text(verbatim: value)
        }
    }

    private var spoken: String {
        guard let stats else { return "" }
        let happy = isDigimon ? String(localized: "Strength") : String(localized: "Happiness")
        var parts = ["\(String(localized: "Hunger")) \(stats.hunger.formatted(.percent))", "\(happy) \(stats.happiness.formatted(.percent))"]
        if let mistakes = stats.mistakes { parts.append("\(String(localized: "Care mistakes")) \(mistakes.formatted())") }
        return parts.joined(separator: ", ")
    }
}
