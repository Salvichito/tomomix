import SwiftUI
import TamaCore
import UIKit

/// How the ⋯/toolbar Photo and Video buttons save the screen. "Clean" is
/// just the screen (what they always did); "With Tomomix Frame" puts it on
/// a card made for sharing: the logo, the screen in its rim, the Tama's
/// name and its buttons, on that Tama's own background. Android has the
/// same setting with the same words (CaptureFrame.kt).
enum CaptureStyle: String, CaseIterable, Identifiable {
    case clean
    case framed

    static let key = "settings.captureStyle"
    static let `default`: CaptureStyle = .framed

    var id: String { rawValue }

    var label: String {
        switch self {
        case .clean: String(localized: "Clean")
        case .framed: String(localized: "With Tomomix Frame")
        }
    }

    static var current: CaptureStyle {
        UserDefaults.standard.string(forKey: key).flatMap(CaptureStyle.init(rawValue:)) ?? .default
    }
}

/// The shareable card around a captured screen. Always drawn off-screen at
/// one fixed layout (1080 × 1566, about 0.7, cropped tight around the
/// logo, screen, name and buttons like a trimmed phone screenshot), never
/// a screenshot of the live page, so it looks the same on every phone,
/// iPad and orientation.
///
/// Everything but the screen is rendered once, when the photo is taken or
/// the recording starts: a backdrop picture (background, logo, rim, name,
/// buttons) and a thin overlay (the rim's inner shadow). Each video frame
/// is then just two image draws around the live screen, so recording
/// costs about the same as before.
@MainActor
struct CaptureFrame {
    /// The layout, in points; `scale` turns it into the 1080 × 1566 output.
    nonisolated static let canvas = CGSize(width: 400, height: 580)
    nonisolated static let scale: CGFloat = 2.7

    /// The output size, in pixels.
    let pixelSize: CGSize
    /// Where the screen goes, in pixels, top-left origin.
    let screenRect: CGRect
    /// The screen's own corner radius, in pixels.
    let screenCorner: CGFloat
    /// The screen's longer side, in points, for asking a Tama for a frame.
    let screenSidePoints: CGFloat
    private let backdrop: CGImage
    private let overlay: CGImage

    /// `sample` is a current frame of the screen: an Ambient Tama's
    /// background is drawn from it, as on the page.
    init?(device: TamaDevice, sample: CGImage?, isPremium: Bool, tomomix: TomomixViewModel? = nil) {
        let scheme = Self.currentScheme()
        let theme = AppTheme
            .stored(UserDefaults.standard.string(forKey: AppSettings.Keys.theme(for: device)), for: device)
            .effective(isPremium: isPremium, device: device)

        // The screen is square, like every page but a station's; a wide
        // picture (the Monster game) is letterboxed inside it, as
        // J2MEPageView does.
        let side = ScreenSize.side
        let screen = CGSize(width: side, height: (side / device.lcdAspect).rounded())
        let corner = min(screen.width, screen.height) * LCDView.cornerRadiusRatio
        let bezel = GlassScreenFrame.bezel

        // Top to bottom: logo, rim + screen, name, buttons. The gaps are
        // the page's own (the logo hangs 26 pt above the rim there).
        let logoGap: CGFloat = 26, nameGap: CGFloat = 22, buttonGap: CGFloat = 18
        let nameHeight: CGFloat = 24
        // No Logo hides it on the play screen only; the shared card keeps a
        // small plain one.
        let smallLogo = LogoStyle.effective(UserDefaults.standard.string(forKey: LogoStyle.key), isPremium: isPremium) == .hidden
        let logoScale: CGFloat = smallLogo ? 0.5 : 1
        let logoHeight = ShellLogo.height * logoScale
        let total = logoHeight + logoGap + screen.height + 2 * bezel + nameGap + nameHeight + buttonGap + ButtonPad.buttonSide
        let top = ((Self.canvas.height - total) / 2).rounded()
        let rimTop = top + logoHeight + logoGap
        let screenOrigin = CGPoint(x: ((Self.canvas.width - screen.width) / 2).rounded(), y: rimTop + bezel)

        // Tomomix's page shows its own sky (TomoAmbientSky), frozen here
        // at this moment.
        let sky: CaptureFrameLayout.Sky? = tomomix.map { model in
            let now = model.frozenAt ?? Date()
            return .init(simNow: model.simTime(at: now), lightsOn: model.brain.phase == .alive && !model.waitingForStar)
        }

        let layout = CaptureFrameLayout(
            theme: theme,
            deviceID: device.id,
            sky: sky,
            ambientSample: theme == .ambient ? sample : nil,
            title: device.title,
            buttonTints: (device.family == .v1 ? V1IconProfile.padButtons(for: device.modelID) : [.a, .b, .c]).map { isPremium ? ButtonColor.storedColor(for: $0, deviceID: device.id) : nil },
            buttonGloss: ButtonGloss.stored(deviceID: device.id),
            screen: CGRect(origin: screenOrigin, size: screen),
            corner: corner,
            logoTop: top,
            logoScale: logoScale,
            nameTop: rimTop + screen.height + 2 * bezel + nameGap,
            nameHeight: nameHeight,
            buttonsTop: rimTop + screen.height + 2 * bezel + nameGap + nameHeight + buttonGap
        )

        guard let backdrop = Self.render(layout.backdrop, scheme: scheme),
              let overlay = Self.render(layout.overlay, scheme: scheme)
        else { return nil }

        let s = Self.scale
        self.backdrop = backdrop
        self.overlay = overlay
        self.pixelSize = CGSize(width: Self.canvas.width * s, height: Self.canvas.height * s)
        self.screenRect = CGRect(x: screenOrigin.x * s, y: screenOrigin.y * s, width: screen.width * s, height: screen.height * s)
        self.screenCorner = corner * s
        self.screenSidePoints = max(screen.width, screen.height)
    }

    /// The finished card around one screen picture.
    func compose(_ screen: CGImage) -> CGImage? {
        guard let context = CGContext(
            data: nil,
            width: Int(pixelSize.width),
            height: Int(pixelSize.height),
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        ) else { return nil }
        draw(screen, in: context)
        return context.makeImage()
    }

    /// Draws the card into a context exactly `pixelSize` big (a video
    /// frame's pixel buffer, or `compose`'s own).
    func draw(_ screen: CGImage, in context: CGContext) {
        let full = CGRect(origin: .zero, size: pixelSize)
        context.interpolationQuality = .high
        context.draw(backdrop, in: full)

        // CGContext is bottom-left; screenRect is top-left.
        let rect = CGRect(
            x: screenRect.minX,
            y: pixelSize.height - screenRect.maxY,
            width: screenRect.width,
            height: screenRect.height
        )
        context.saveGState()
        context.addPath(CGPath(roundedRect: rect, cornerWidth: screenCorner, cornerHeight: screenCorner, transform: nil))
        context.clip()
        // J2MEPageView's letterbox color; other screens fill the box.
        context.setFillColor(CGColor(srgbRed: 0.11, green: 0.10, blue: 0.13, alpha: 1))
        context.fill(rect)
        context.draw(screen, in: Self.fit(CGSize(width: screen.width, height: screen.height), in: rect))
        context.restoreGState()

        context.draw(overlay, in: full)
    }

    private static func fit(_ size: CGSize, in rect: CGRect) -> CGRect {
        guard size.width > 0, size.height > 0 else { return rect }
        let k = min(rect.width / size.width, rect.height / size.height)
        let w = size.width * k, h = size.height * k
        return CGRect(x: rect.midX - w / 2, y: rect.midY - h / 2, width: w, height: h)
    }

    private static func render<V: View>(_ view: V, scheme: ColorScheme) -> CGImage? {
        let renderer = ImageRenderer(content:
            view
                .frame(width: canvas.width, height: canvas.height)
                .environment(\.colorScheme, scheme)
                .environment(\.displayScale, scale)
        )
        renderer.scale = scale
        renderer.isOpaque = false
        return renderer.cgImage
    }

    /// Light or dark as the app is showing right now (it can be forced
    /// either way in Settings).
    private static func currentScheme() -> ColorScheme {
        let window = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first(where: \.isKeyWindow)
        let style = window?.traitCollection.userInterfaceStyle ?? UITraitCollection.current.userInterfaceStyle
        return style == .dark ? .dark : .light
    }
}

/// The card's two layers as SwiftUI views, placed by absolute position so
/// the screen lands exactly where CaptureFrame draws it.
private struct CaptureFrameLayout {
    struct Sky {
        let simNow: Date
        let lightsOn: Bool
    }

    let theme: AppTheme
    let deviceID: String
    let sky: Sky?
    let ambientSample: CGImage?
    let title: String
    /// One per button, left to right: its Button Colors pick (nil = glass).
    let buttonTints: [Color?]
    /// How the colored ones are drawn.
    let buttonGloss: ButtonGloss
    let screen: CGRect
    let corner: CGFloat
    let logoTop: CGFloat
    /// 1, or smaller when No Logo is picked (then in plain silver).
    let logoScale: CGFloat
    let nameTop: CGFloat
    let nameHeight: CGFloat
    let buttonsTop: CGFloat

    private var canvas: CGSize { CaptureFrame.canvas }
    private var bezel: CGFloat { GlassScreenFrame.bezel }
    private var rim: CGRect { screen.insetBy(dx: -bezel, dy: -bezel) }

    var backdrop: some View {
        ZStack(alignment: .topLeading) {
            background
            ShellLogo(styleOverride: logoScale < 1 ? .silver : nil)
                .scaleEffect(logoScale)
                .position(x: canvas.width / 2, y: logoTop + ShellLogo.height * logoScale / 2)
            FrostedShape(shape: RoundedRectangle(cornerRadius: corner + bezel, style: .continuous))
                .frame(width: rim.width, height: rim.height)
                .position(x: rim.midX, y: rim.midY)
            CaptureNameLabel(title: title)
                .frame(width: canvas.width - 60, height: nameHeight)
                .position(x: canvas.width / 2, y: nameTop + nameHeight / 2)
            HStack(spacing: ButtonPad.gap) {
                ForEach(buttonTints.indices, id: \.self) { i in
                    Group {
                        if let tint = buttonTints[i], buttonGloss == .toy {
                            ButtonToyCap(tint: tint)
                        } else {
                            FrostedShape(shape: Circle(), tint: buttonTints[i])
                                .overlay { if buttonTints[i] != nil { ButtonDome() } }
                                .background { if let tint = buttonTints[i] { ButtonDomeShadow(tint: tint) } }
                        }
                    }
                    .frame(width: ButtonPad.buttonSide, height: ButtonPad.buttonSide)
                }
            }
            .position(x: canvas.width / 2, y: buttonsTop + ButtonPad.buttonSide / 2)
        }
        .frame(width: canvas.width, height: canvas.height)
    }

    /// What sits on top of the screen: the same sunk-in shadow and seam
    /// as GlassScreenFrame.
    var overlay: some View {
        let shape = RoundedRectangle(cornerRadius: corner, style: .continuous)
        return ZStack {
            shape
                .strokeBorder(
                    LinearGradient(
                        colors: [.black.opacity(0.32), .black.opacity(0.06)],
                        startPoint: .top,
                        endPoint: .bottom
                    ),
                    lineWidth: 2.5
                )
                .blur(radius: 1.5)
            shape.strokeBorder(.black.opacity(0.18), lineWidth: 0.75)
        }
        .clipShape(shape)
        .frame(width: screen.width, height: screen.height)
        .position(x: screen.midX, y: screen.midY)
        .frame(width: canvas.width, height: canvas.height)
    }

    @ViewBuilder
    private var background: some View {
        if let sky {
            CaptureSky(sky: sky)
                .frame(width: canvas.width, height: canvas.height)
        } else if theme == .ambient {
            BlurredLCDBackground(image: ambientSample)
                .frame(width: canvas.width, height: canvas.height)
        } else {
            ThemeBackground(theme: theme, deviceID: deviceID)
                .frame(width: canvas.width, height: canvas.height)
        }
    }
}

/// Tomomix's sky with the same light/dark wash as its page.
private struct CaptureSky: View {
    let sky: CaptureFrameLayout.Sky
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        ZStack {
            TomoSky(simNow: sky.simNow, lightsOn: sky.lightsOn)
            if scheme == .dark {
                Color.black.opacity(0.45)
            } else {
                Color.white.opacity(0.5).blendMode(.screen)
            }
        }
    }
}

/// The name under the screen, as DeviceNameLabel draws it, with its color
/// pinned to the card's light/dark (the app's own dynamic color would
/// follow the phone instead).
private struct CaptureNameLabel: View {
    let title: String
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        Text(title)
            .font(.system(size: 17, weight: .heavy, design: .rounded))
            .foregroundStyle((scheme == .dark ? Color.white : Color.black).opacity(0.2))
            .lineLimit(1)
            .minimumScaleFactor(0.7)
    }
}

/// The rim and the buttons. Liquid Glass and blur materials don't draw
/// off-screen, so this is a hand-drawn frosted look in their place (the
/// same recipe the app uses below iOS 27).
private struct FrostedShape<S: Shape>: View {
    let shape: S
    /// A Button Colors pick fills the disc with that color instead.
    var tint: Color? = nil
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let dark = scheme == .dark
        shape
            .fill(tint.map { AnyShapeStyle(LinearGradient(colors: [$0.opacity(0.95), $0.opacity(0.78)], startPoint: .top, endPoint: .bottom)) }
                  ?? AnyShapeStyle(Color.white.opacity(dark ? 0.10 : 0.38)))
            .overlay {
                shape.stroke(
                    LinearGradient(
                        colors: [.white.opacity(dark ? 0.35 : 0.75), .white.opacity(dark ? 0.04 : 0.15)],
                        startPoint: .top,
                        endPoint: .bottom
                    ),
                    lineWidth: 1
                )
            }
            .shadow(color: .black.opacity(dark ? 0.30 : 0.14), radius: 8, y: 3)
    }
}
