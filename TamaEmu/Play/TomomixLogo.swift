import CoreMotion
import SwiftUI
import UIKit

/// Salvador's Tomomix wordmark above every screen, in embossed silver
/// plastic with an iridescent sheen that follows the phone's tilt (like
/// the Apple Card in Wallet). The art is the vector asset "TomomixLogo";
/// the finish is the Metal shader `tomomixLogoFinish`. Android draws the
/// same thing (TomomixLogo.kt).
struct ShellLogo: View {
    /// Optical alignment (Salvador): the word's main body, from the T's
    /// stem to the X's right edge, is 80% as wide as the three-button row
    /// and centered over it; the T's long arm overhangs to the left.
    /// Centering the whole art made the word look shifted right. Body
    /// edges in art units (viewBox x 40...1720, 488 tall); Android uses
    /// the same numbers (LogoArt in TomomixLogo.kt).
    static let bodyLeft: CGFloat = 222.7
    static let bodyRight: CGFloat = 1714.15
    private static let scale = ButtonPad.rowWidth * 0.8 / (bodyRight - bodyLeft)
    static let width: CGFloat = 1680 * scale
    static let height: CGFloat = 488 * scale
    /// Slides the art left so the body, not the whole art, is centered.
    static let offsetX: CGFloat = -((bodyLeft + bodyRight) / 2 - 880) * scale

    /// Sticker edge (experiment, 2026-12-07): a thin rim just outside the
    /// letters that deepens whatever shell colour is behind it (multiply
    /// with a near-neutral tint, so it takes the shell's own hue), like the backing of a die-cut sticker, so the
    /// pale logo never melts into a pale shell. Not grey, not a shadow.
    /// Set to false to remove it (Android: LogoArt.STICKER_EDGE).
    static let stickerEdge = false
    static let stickerEdgeWidth: CGFloat = 0.7
    static let stickerEdgeTint = Color(red: 0.9, green: 0.9, blue: 0.91)

    /// A fixed style instead of the setting (the Logo picker's previews).
    let styleOverride: LogoStyle?
    @AppStorage(LogoStyle.key) private var styleRaw = LogoStyle.default.rawValue

    init(styleOverride: LogoStyle? = nil) {
        self.styleOverride = styleOverride
    }

    var body: some View {
        // Whoever places the logo leaves it out for No Logo; where it always
        // shows (Welcome), No Logo falls back to the default finish.
        let picked = styleOverride ?? LogoStyle(rawValue: styleRaw) ?? .default
        let style = picked == .hidden ? .default : picked
        Group {
            // Classic never touches the shader or the motion sensor.
            if style == .classic { ClassicLogo() } else { LogoFace(style: style) }
        }
            .frame(width: Self.width, height: Self.height)
            .offset(x: Self.offsetX)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Tomomix")
            .accessibilityAddTraits(.isImage)
            .allowsHitTesting(false)
    }
}

/// The logo itself. Only this view reads the tilt, so the 60-a-second
/// updates redraw the logo and nothing around it.
private struct LogoFace: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let style: LogoStyle
    private let tilt = LogoTilt.shared

    /// Room around the art for the outline samples.
    private let pad: CGFloat = 3
    /// How far in from the edge the outline's sheen reaches.
    private let edge: CGFloat = 0.7
    /// The holographic glitter's grain spacing.
    private let flakeSize: CGFloat = 2.2

    /// Between onAppear and onDisappear. A pager can keep a neighbouring
    /// page's view alive off screen; reading the tilt only while shown
    /// keeps those copies from redrawing with every movement.
    @State private var shown = false

    var body: some View {
        let t = reduceMotion || !shown ? .zero : tilt.value
        // No cast shadows: the finish alone (glowing outline, foil, glitter).
        ZStack {
            if ShellLogo.stickerEdge && scheme != .dark { stickerEdge }
            mark
                .foregroundStyle(.white)
                .padding(pad)
                .layerEffect(
                    ShaderLibrary.tomomixLogoFinish(
                        .float4(pad, pad, ShellLogo.width, ShellLogo.height),
                        .float2(t.x, t.y),
                        .float(edge),
                        .float(scheme == .dark ? 1 : 0),
                        .float(flakeSize),
                        .float(style.glitter),
                        .float(style.colorful)
                    ),
                    maxSampleOffset: CGSize(width: edge + 1, height: edge + 1)
                )
                .padding(-pad)
        }
        .onAppear { shown = true; tilt.retain() }
        .onDisappear { shown = false; tilt.release() }
    }

    /// The sticker edge (see ShellLogo.stickerEdge): the logo's shape
    /// spread outward by stamping it around a small circle, multiplied
    /// onto the shell behind.
    private var stickerEdge: some View {
        let r = ShellLogo.stickerEdgeWidth
        return ZStack {
            ForEach(0..<12, id: \.self) { i in
                let a = Double(i) * .pi / 6
                mark
                    .foregroundStyle(ShellLogo.stickerEdgeTint)
                    .offset(x: cos(a) * r, y: sin(a) * r)
            }
        }
        .compositingGroup()
        .blendMode(.multiply)
    }

    private var mark: some View {
        Image("TomomixLogo")
            .renderingMode(.template)
            .resizable()
            .aspectRatio(contentMode: .fit)
            .frame(width: ShellLogo.width, height: ShellLogo.height)
    }
}

extension View {
    /// Puts the Tomomix logo centered above a framed screen without
    /// moving anything: it hangs above the rim (an overlay, not layout), so
    /// the screen, name and buttons stay where they are on every page.
    func shellLogo() -> some View {
        modifier(ShellLogoOverlay())
    }
}

/// Side by side (landscape, see PlayPageStack) the logo sits in the right
/// column instead, so the overlay above the screen steps aside.
private struct ShellLogoOverlay: ViewModifier {
    @Environment(\.playLayout) private var playLayout
    @Environment(PurchaseManager.self) private var purchases
    @AppStorage(LogoStyle.key) private var styleRaw = LogoStyle.default.rawValue

    func body(content: Content) -> some View {
        content.overlay(alignment: .top) {
            if !playLayout.sideBySide && !playLayout.logoPlacedByPage
                && LogoStyle.effective(styleRaw, isPremium: purchases.isPremium) != .hidden {
                // A plain offset rather than an alignment guide, which
                // didn't take effect on device (the logo sat on the screen).
                ShellLogo()
                    .offset(y: -(ShellLogo.height + 26))
            }
        }
    }
}

/// How far the phone is tilted from the way it's being held, for the
/// logo's sheen: x is left/right, y is toward/away (screen y, down is
/// positive), each -1...1, where 1 is about 15° from rest. "Rest" slowly
/// follows the hand, so the sheen answers small movements wherever the
/// phone is held, and settles back when it's still.
///
/// Battery: motion only runs while a logo is on screen and the app is
/// active, and is off entirely with Reduce Motion. In the Simulator, which
/// has no motion, the sheen drifts gently on its own instead.
@MainActor @Observable
final class LogoTilt {
    static let shared = LogoTilt()

    private(set) var value: CGPoint = .zero

    @ObservationIgnored private var users = 0
    @ObservationIgnored private var appActive = UIApplication.shared.applicationState == .active
    @ObservationIgnored private var motionToken: UUID?
    @ObservationIgnored private var idleTimer: Timer?
    @ObservationIgnored private var smoothed: SIMD2<Double>?
    @ObservationIgnored private var rest = SIMD2<Double>(0, 0)
    @ObservationIgnored private var orientation: UIInterfaceOrientation = .portrait
    @ObservationIgnored private var samples = 0

    private init() {
        let center = NotificationCenter.default
        center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.appActive = true; self?.refresh() }
        }
        center.addObserver(forName: UIApplication.willResignActiveNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.appActive = false; self?.refresh() }
        }
        center.addObserver(forName: UIAccessibility.reduceMotionStatusDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.refresh() }
        }
    }

    func retain() { users += 1; refresh() }
    func release() { users = max(0, users - 1); refresh() }

    private func refresh() {
        let want = users > 0 && appActive && !UIAccessibility.isReduceMotionEnabled
        let hub = DeviceMotionHub.shared
        // Device motion is never available in the Simulator, so this
        // also picks the idle drift there.
        let useMotion = hub.isAvailable
        if want, useMotion, motionToken == nil {
            smoothed = nil
            samples = 0
            motionToken = hub.add { [weak self] motion in self?.take(motion.gravity) }
        } else if !want, let token = motionToken {
            hub.remove(token)
            motionToken = nil
        }
        if want, !useMotion, idleTimer == nil {
            let start = Date()
            idleTimer = Timer.scheduledTimer(withTimeInterval: 1.0 / 30.0, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated {
                    let t = Date().timeIntervalSince(start)
                    self?.value = CGPoint(x: sin(t * 0.55) * 0.7, y: sin(t * 0.37 + 1) * 0.35)
                }
            }
        } else if !want, let timer = idleTimer {
            timer.invalidate()
            idleTimer = nil
        }
        if !want { value = .zero }
    }

    private func take(_ g: CMAcceleration) {
        if samples % 60 == 0, let scene = UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene }).first(where: { $0.activationState == .foregroundActive }) {
            orientation = scene.effectiveGeometry.interfaceOrientation
        }
        samples += 1
        // Gravity in the screen's own axes: x right, y up.
        let screen: SIMD2<Double>
        switch orientation {
        case .landscapeRight: screen = [-g.y, g.x]
        case .landscapeLeft: screen = [g.y, -g.x]
        case .portraitUpsideDown: screen = [-g.x, -g.y]
        default: screen = [g.x, g.y]
        }
        guard let last = smoothed else {
            smoothed = screen
            rest = screen
            return
        }
        let now = last + (screen - last) * 0.25
        smoothed = now
        // Rest follows the hand over a couple of seconds.
        rest += (now - rest) * (1.0 / 150.0)
        let d = (now - rest) / 0.25
        let next = CGPoint(x: min(1, max(-1, d.x)), y: min(1, max(-1, -d.y)))
        // Battery: every change of `value` redraws the logo's shader, and
        // the sensor reports 60 times a second even when the phone lies
        // still. Measured on the iPhone Duo (Release, 2026-12-07) that
        // kept the app at ~20% of a core instead of ~8%. A step under
        // `minStep` (about 0.05° of tilt) can't be seen in the sheen, so
        // it's skipped; real movement still updates every sample.
        if abs(next.x - value.x) >= Self.minStep || abs(next.y - value.y) >= Self.minStep {
            value = next
        }
    }

    /// Smallest tilt change worth a redraw (value units, 1 ≈ 15°).
    /// Android: LogoTilt.MIN_STEP in TomomixLogo.kt.
    private static let minStep: CGFloat = 0.003
}


// MARK: - Logo styles

/// The logo's finish, picked in Settings > Display > Logo. The finishes are
/// free for everyone; No Logo is Premium. Holo is the default. Classic is the cheapest: no shader and
/// no motion sensor at all. Android has the same choice with the same
/// words (LogoStyle in TomomixLogo.kt).
enum LogoStyle: String, CaseIterable, Identifiable {
    /// The pastel holo foil with glitter (Salvador's approved look).
    case holoSparkly
    /// The same foil without the glitter.
    case holo
    /// Plain silver with white glitter, no colours.
    case silverSparkly
    /// Plain silver, no glitter.
    case silver
    /// The look from before the holo finish: Liquid Glass on iOS 27 and
    /// later, frosted moulded plastic before that. Static, so it uses
    /// almost no CPU or battery.
    case classic
    /// No logo on the play screens (Premium). Framed pictures and videos
    /// keep a small one (CaptureFrame).
    case hidden

    static let key = "settings.logoStyle"
    static let `default`: LogoStyle = .holoSparkly

    var id: String { rawValue }

    var label: String {
        switch self {
        case .holoSparkly: String(localized: "Holo Sparkly")
        case .holo: String(localized: "Holo")
        case .silverSparkly: String(localized: "Silver Sparkly")
        case .silver: String(localized: "Silver")
        case .classic: String(localized: "Classic")
        case .hidden: String(localized: "No Logo")
        }
    }

    /// What actually shows: No Logo without Premium is the default finish
    /// (the pick stays stored, like a locked theme). The last known
    /// Premium state counts too, so the logo doesn't flash at launch
    /// before the purchase check answers.
    static func effective(_ raw: String?, isPremium: Bool) -> LogoStyle {
        let style = raw.flatMap(LogoStyle.init(rawValue:)) ?? .default
        return style == .hidden && !isPremium && !WidgetSharedState.isPremium ? .default : style
    }

    /// Shader switches (TomomixLogoFinish.metal).
    var glitter: Float { self == .holoSparkly || self == .silverSparkly ? 1 : 0 }
    var colorful: Float { self == .holoSparkly || self == .holo ? 1 : 0 }
}

/// Settings > Display > Logo: a gallery like the theme picker, each tile
/// the live logo in that style over the current Tama's own backdrop.
struct LogoStylePickerView: View {
    let theme: AppTheme
    /// Whose photo to show when the theme is Your Photo.
    var deviceID: String? = nil
    @AppStorage(LogoStyle.key) private var styleRaw = LogoStyle.default.rawValue
    @Environment(PurchaseManager.self) private var purchases
    @State private var showingPaywall = false

    private let columns = [GridItem(.adaptive(minimum: 150), spacing: 14)]

    var body: some View {
        ScrollView {
            LazyVGrid(columns: columns, spacing: 16) {
                ForEach(LogoStyle.allCases) { tile($0) }
            }
            .padding()

            VStack(spacing: 8) {
                Text("Tilt your phone to see the holo and sparkle. Classic stays still and uses the least battery.")
                Text("No Logo is part of Premium. Pictures and videos saved With Tomomix Frame keep a small logo.")
            }
            .font(.footnote)
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
            .padding(.horizontal)
            .padding(.bottom)
        }
        .navigationTitle("Logo")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showingPaywall) {
            PaywallView()
        }
    }

    private func tile(_ style: LogoStyle) -> some View {
        let isSelected = LogoStyle.effective(styleRaw, isPremium: purchases.isPremium) == style
        let locked = style == .hidden && !purchases.isPremium
        return Button {
            if locked { showingPaywall = true } else { styleRaw = style.rawValue }
        } label: {
            VStack(spacing: 6) {
                ThemeBackground(theme: theme, deviceID: deviceID)
                    .frame(height: 90)
                    .overlay {
                        if style != .hidden {
                            ShellLogo(styleOverride: style)
                                .scaleEffect(0.62)
                        }
                    }
                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .overlay(alignment: .topTrailing) {
                        if locked {
                            Image(systemName: "lock.fill")
                                .font(.caption2.weight(.bold))
                                .foregroundStyle(.white)
                                .padding(5)
                                .background(.black.opacity(0.55), in: Circle())
                                .padding(6)
                        }
                    }
                    .overlay {
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .strokeBorder(
                                isSelected ? Color.accentColor : Color.primary.opacity(0.12),
                                lineWidth: isSelected ? 3 : 1
                            )
                    }
                Text(style.label)
                    .font(.caption)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(style.label)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityHint(locked ? String(localized: "Premium") : "")
    }
}

/// Classic: the treatment the font title had before the holo finish,
/// on the logo art.
private struct ClassicLogo: View {
    var body: some View {
        if #available(iOS 27.0, *) {
            Color.clear
                .frame(width: ShellLogo.width, height: ShellLogo.height)
                .glassEffect(.regular, in: LogoShape())
        } else {
            FrostedLogo()
        }
    }
}

/// Frosted moulded plastic: a soft drop and a crisp lower edge under
/// translucent white letters with an inner top highlight.
private struct FrostedLogo: View {
    var body: some View {
        ZStack {
            ZStack {
                LogoShape()
                    .fill(.black.opacity(0.14))
                    .offset(y: 3)
                    .blur(radius: 3)
                LogoShape()
                    .fill(.black.opacity(0.3))
                    .offset(y: 1.2)
                    .blur(radius: 0.3)
            }
            // Cut out from under the letters so the shadows don't darken
            // the see-through plastic.
            .mask {
                Rectangle()
                    .padding(-20)
                    .overlay { LogoShape().blendMode(.destinationOut) }
                    .compositingGroup()
            }
            LogoShape()
                .fill(
                    Color.white.opacity(0.5)
                        .shadow(.inner(color: .white, radius: 0.2, y: 1.4))
                        .shadow(.inner(color: .white.opacity(0.7), radius: 2.5, y: 3))
                        .shadow(.inner(color: .black.opacity(0.22), radius: 0.4, y: -1.2))
                )
        }
        .compositingGroup()
        .frame(width: ShellLogo.width, height: ShellLogo.height)
    }
}

/// The logo art as a shape (Liquid Glass needs one): the asset's SVG
/// paths (viewBox 40 26 1680 488), scaled to fit. Keep in step with
/// TomomixLogo.imageset if the art ever changes.
struct LogoShape: Shape {
    private static let unit: Path = {
        var path = Path()
        for d in svgPaths {
            let tokens = d.matches(of: /[MLCZ]|-?[0-9]*\.?[0-9]+/).map { String($0.output) }
            var i = 0
            var op = "M"
            func num() -> CGFloat { defer { i += 1 }; return CGFloat(Double(tokens[i]) ?? 0) }
            func pt() -> CGPoint { let x = num() - 40; let y = num() - 26; return CGPoint(x: x, y: y) }
            while i < tokens.count {
                if let c = tokens[i].first, c.isLetter { op = tokens[i]; i += 1; if op == "Z" { path.closeSubpath(); continue } }
                switch op {
                case "M": path.move(to: pt()); op = "L"
                case "L": path.addLine(to: pt())
                case "C": let a = pt(), b = pt(), c = pt(); path.addCurve(to: c, control1: a, control2: b)
                default: i += 1
                }
            }
        }
        return path
    }()

    func path(in rect: CGRect) -> Path {
        let s = min(rect.width / 1680, rect.height / 488)
        let dx = rect.midX - 840 * s, dy = rect.midY - 244 * s
        return Self.unit.applying(CGAffineTransform(a: s, b: 0, c: 0, d: s, tx: dx, ty: dy))
    }

    private static let svgPaths = [
        "M68.6332 96.8597C82.8558 82.6048 102.146 76.3147 122.26 78.2552C130.814 79.0692 139.369 79.8836 147.923 80.6976C301.903 95.3495 455.882 110.001 609.862 124.653C618.416 125.467 626.971 126.281 635.525 127.095C642.036 127.723 648.282 131.118 652.886 136.171C657.491 141.245 660.078 147.563 660.078 154.096C660.077 160.628 657.49 166.945 652.886 172.019C648.282 177.072 642.036 180.467 635.525 181.095C626.971 181.909 618.416 182.723 609.862 183.537C524.764 191.635 439.666 199.731 354.569 207.828C354.567 207.842 354.566 207.855 354.564 207.868C353.9 212.484 353.237 217.101 352.573 221.717L316.718 470.993C316.054 475.61 315.39 480.226 314.726 484.842C313.821 491.047 310.183 496.997 305.135 501.384C300.057 505.771 293.982 508.237 287.726 508.237C281.47 508.237 275.395 505.771 270.317 501.384C265.269 496.997 261.631 491.047 260.726 484.842C260.062 480.226 259.398 475.61 258.734 470.993L222.879 221.717C222.815 221.271 222.75 220.825 222.686 220.378C197.765 222.75 172.844 225.121 147.923 227.492C139.369 228.306 130.814 229.121 122.26 229.935C102.146 231.875 82.8559 225.585 68.6332 211.33C54.4106 197.14 46.4203 176.149 46.4203 154.095C46.4204 132.041 54.4106 111.05 68.6332 96.8597Z",
        "M756.807 137.822C770.631 100.109 824.005 109.678 824.095 149.844C822.862 245.322 820.777 340.801 817.842 436.279C817.375 451.467 816.886 466.655 816.376 481.842C816.139 488.884 813.266 495.638 808.225 500.617C803.185 505.596 796.416 508.393 789.376 508.393C782.337 508.393 775.568 505.596 770.529 500.617C765.487 495.638 762.614 488.884 762.376 481.842C761.866 466.655 761.378 451.467 760.912 436.279C759.908 403.649 759.006 371.019 758.202 338.389C755.908 344.627 753.612 350.864 751.311 357.099C748.927 363.558 746.533 370.015 744.131 376.467C732.763 407.055 699.923 411.531 681.012 384.937C676.455 378.522 671.908 372.1 667.371 365.671C666.582 389.206 665.686 412.743 664.679 436.279C664.03 451.467 663.335 466.655 662.594 481.842C662.251 488.831 659.365 495.533 654.334 500.474C649.305 505.416 642.581 508.192 635.594 508.192C628.608 508.192 621.883 505.416 616.854 500.474C611.823 495.533 608.937 488.831 608.594 481.842C607.854 466.655 607.159 451.467 606.509 436.279C603.987 377.316 602.149 318.352 600.995 259.389C600.66 222.309 641.918 209.299 663.747 239.275C675.869 255.559 687.925 271.891 699.915 288.269C718.628 238.027 737.592 187.878 756.807 137.822Z",
        "M1177.74 137.822C1163.91 100.109 1110.54 109.678 1110.45 149.844C1111.68 245.322 1113.77 340.801 1116.7 436.279C1117.17 451.467 1117.66 466.655 1118.17 481.842C1118.41 488.884 1121.28 495.638 1126.32 500.617C1131.36 505.596 1138.13 508.393 1145.17 508.393C1152.21 508.393 1158.98 505.596 1164.02 500.617C1169.06 495.638 1171.93 488.884 1172.17 481.842C1172.68 466.655 1173.17 451.467 1173.63 436.279C1174.64 403.649 1175.54 371.019 1176.34 338.389C1178.64 344.627 1180.93 350.864 1183.24 357.099C1185.62 363.558 1188.01 370.015 1190.42 376.467C1201.78 407.055 1234.62 411.531 1253.53 384.937C1258.09 378.522 1262.64 372.1 1267.18 365.671C1267.96 389.206 1268.86 412.743 1269.87 436.279C1270.52 451.467 1271.21 466.655 1271.95 481.842C1272.3 488.831 1275.18 495.533 1280.21 500.474C1285.24 505.416 1291.97 508.192 1298.95 508.192C1305.94 508.192 1312.66 505.416 1317.69 500.474C1322.72 495.533 1325.61 488.831 1325.95 481.842C1326.69 466.655 1327.39 451.467 1328.04 436.279C1330.56 377.316 1332.4 318.352 1333.55 259.389C1333.89 222.309 1292.63 209.299 1270.8 239.275C1258.68 255.559 1246.62 271.891 1234.63 288.269C1215.92 238.027 1196.95 187.878 1177.74 137.822Z",
        "M1406.01 292.61C1416.5 292.61 1426.51 296.516 1433.45 303.469C1440.42 310.423 1443.75 319.853 1443.09 329.687C1442.92 332.223 1442.75 334.759 1442.58 337.294C1439.56 382.941 1436.54 428.588 1433.51 474.235C1433.34 476.771 1433.18 479.306 1433.01 481.842C1432.56 488.545 1429.32 494.972 1424.26 499.711C1419.19 504.451 1412.72 507.113 1406.01 507.113C1399.3 507.113 1392.82 504.451 1387.75 499.711C1382.7 494.972 1379.46 488.545 1379.01 481.842C1378.84 479.306 1378.67 476.771 1378.5 474.235C1375.48 428.588 1372.46 382.941 1369.43 337.294C1369.27 334.759 1369.1 332.223 1368.93 329.687C1368.27 319.853 1371.6 310.423 1378.56 303.469C1385.5 296.516 1395.51 292.61 1406.01 292.61Z",
        "M1392.21 48.2459C1394.86 32.7273 1417.15 32.7273 1419.81 48.2459L1428.23 97.4621C1430.57 111.156 1439.53 122.805 1452.17 128.579L1480.14 141.363C1491.05 146.348 1491.05 161.845 1480.14 166.83L1452.17 179.615C1439.53 185.389 1430.57 197.038 1428.23 210.731L1419.81 259.946C1417.15 275.464 1394.86 275.464 1392.21 259.946L1383.79 210.731C1381.44 197.038 1372.48 185.389 1359.85 179.615L1331.87 166.83C1320.96 161.845 1320.96 146.348 1331.87 141.363L1359.85 128.579C1372.48 122.805 1381.44 111.156 1383.79 97.4621L1392.21 48.2459Z",
        "M1653.95 112.626C1664.83 108.969 1677.12 109.99 1687.87 115.333C1698.61 120.676 1706.85 129.865 1710.49 140.746C1714.15 151.634 1712.93 163.322 1707.35 173.372C1704.39 178.713 1701.43 184.056 1698.47 189.397C1669.96 240.861 1641.44 292.325 1612.93 343.789L1683.02 454.271C1685.52 458.206 1688.01 462.141 1690.51 466.076C1694.13 471.793 1695.32 478.917 1694 485.748C1692.68 492.586 1688.95 498.57 1683.46 502.518C1677.98 506.466 1671.12 508.095 1664.21 507.178C1657.32 506.254 1650.94 502.861 1646.67 497.611C1643.74 493.993 1640.8 490.376 1637.86 486.758C1617.23 461.343 1596.59 435.928 1575.96 410.512C1563.52 432.955 1551.09 455.398 1538.65 477.841C1535.69 483.183 1532.73 488.524 1529.78 493.866C1526.45 499.861 1520.73 504.356 1514.05 506.44C1507.35 508.519 1500.23 508.018 1494.1 504.967C1487.97 501.916 1483.27 496.542 1480.89 489.949C1478.52 483.36 1478.65 476.091 1481.42 469.821C1483.9 464.238 1486.37 458.654 1488.84 453.071C1503.16 420.752 1517.48 388.433 1531.8 356.114C1514.29 334.547 1496.78 312.981 1479.27 291.415C1476.33 287.797 1473.39 284.179 1470.46 280.562C1463.2 271.639 1459.99 260.384 1461.85 249.046C1463.69 237.722 1470.45 227.24 1480.32 220.138C1490.19 213.037 1502.28 209.961 1513.6 211.817C1524.94 213.66 1534.59 220.282 1540.74 230C1543.24 233.934 1545.73 237.869 1548.23 241.803L1568.37 273.55C1586.38 232.89 1604.4 192.229 1622.41 151.569C1624.88 145.986 1627.35 140.402 1629.83 134.819C1634.48 124.308 1643.06 116.277 1653.95 112.626Z",
        "M471.727 234.772C522.286 234.772 563.272 271.482 563.272 371.402C563.272 471.321 522.286 508.032 471.727 508.032C421.168 508.032 380.182 471.321 380.182 371.402C380.182 271.482 421.168 234.772 471.727 234.772ZM482.015 299.64C480.035 289.119 463.418 289.119 461.439 299.64L455.161 333.006C453.414 342.29 446.732 350.188 437.311 354.103L416.454 362.77C408.322 366.15 408.322 376.656 416.454 380.036L437.311 388.703C446.731 392.617 453.414 400.515 455.161 409.798L461.439 443.164C463.418 453.685 480.035 453.685 482.015 443.164L488.293 409.798C490.04 400.515 496.722 392.617 506.143 388.703L526.999 380.036C535.132 376.656 535.132 366.15 526.999 362.77L506.143 354.103C496.722 350.188 490.04 342.29 488.293 333.006L482.015 299.64Z",
        "M967.566 113.91C1025.07 113.91 1071.68 166.857 1071.68 310.97C1071.68 455.084 1025.07 508.032 967.566 508.032C910.065 508.032 863.451 455.084 863.451 310.97C863.451 166.857 910.065 113.91 967.566 113.91ZM979.267 207.468C977.015 192.294 958.116 192.294 955.865 207.468L948.725 255.593C946.738 268.983 939.138 280.374 928.424 286.02L904.703 298.521C895.454 303.395 895.454 318.548 904.703 323.422L928.424 335.923C939.138 341.57 946.738 352.96 948.725 366.35L955.865 414.473C958.116 429.647 977.015 429.647 979.267 414.473L986.407 366.35C988.393 352.96 995.993 341.57 1006.71 335.923L1030.43 323.422C1039.68 318.548 1039.68 303.395 1030.43 298.521L1006.71 286.02C995.993 280.374 988.393 268.983 986.407 255.593L979.267 207.468Z"
    ]
}
