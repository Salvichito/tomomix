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

    var body: some View {
        LogoFace()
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
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private let tilt = LogoTilt.shared

    /// Room around the art for the bevel samples and the shadows.
    private let pad: CGFloat = 6
    private let bevel: CGFloat = 0.8
    /// The holographic glitter's grain spacing.
    private let flakeSize: CGFloat = 2.2

    var body: some View {
        let t = reduceMotion ? .zero : tilt.value
        let strong = contrast == .increased
        ZStack {
            // Cast onto the shell: a soft shadow that leans away from the
            // light, and a crisp 1-point one right under the edge.
            mark
                .foregroundStyle(.black.opacity(strong ? 0.25 : 0.12))
                .offset(x: -t.x, y: 2 - t.y * 0.6)
                .blur(radius: 2)
            mark
                .foregroundStyle(.black.opacity(strong ? 0.45 : 0.22))
                .offset(y: 0.8)
                .blur(radius: 0.3)
            mark
                .foregroundStyle(.white)
                .padding(pad)
                .layerEffect(
                    ShaderLibrary.tomomixLogoFinish(
                        .float4(pad, pad, ShellLogo.width, ShellLogo.height),
                        .float2(t.x, t.y),
                        .float(bevel),
                        .float(scheme == .dark ? 1 : 0),
                        .float(flakeSize)
                    ),
                    maxSampleOffset: CGSize(width: bevel + 1, height: bevel + 1)
                )
                .padding(-pad)
        }
        .onAppear { tilt.retain() }
        .onDisappear { tilt.release() }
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

    func body(content: Content) -> some View {
        content.overlay(alignment: .top) {
            if !playLayout.sideBySide && !playLayout.logoPlacedByPage {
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
        #if targetEnvironment(simulator)
        let useMotion = false
        #else
        let useMotion = hub.isAvailable
        #endif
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
        value = CGPoint(x: min(1, max(-1, d.x)), y: min(1, max(-1, -d.y)))
    }
}
