import SwiftUI
import TamaCore
import UIKit

/// The Smart LCD owns touches. The rest of the shell still pages through pets.
struct SmartPageView: View {
    let viewModel: SmartPlayViewModel

    @Environment(PurchaseManager.self) private var purchases
    /// This Tama's theme; the screen glows only when it's Ambient.
    @AppStorage private var themeRaw: String?
    @State private var showingPaywall = false
    init(viewModel: SmartPlayViewModel) {
        self.viewModel = viewModel
        _themeRaw = AppStorage(AppSettings.Keys.theme(for: viewModel.selectedDevice))
    }

    private var ambientBackgroundEnabled: Bool {
        let device = viewModel.selectedDevice
        return AppTheme.stored(themeRaw, for: device)
            .effective(isPremium: purchases.isPremium, device: device) == .ambient
    }

    var body: some View {
        pageContent
            .sheet(isPresented: $showingPaywall) {
                PaywallView()
            }
    }

    private var pageContent: some View {
        PlayPageStack {
            ZStack {
                SmartLiveLCD(viewModel: viewModel, glow: ambientBackgroundEnabled)
                    .shellLogo()
                    .overlay(alignment: .topTrailing) {
                        if viewModel.isFastForwarding && !viewModel.isPaused {
                            FastForwardIndicator()
                        }
                    }

                if viewModel.isPaused {
                    PausedBadge()
                } else if viewModel.isLoading {
                    VStack(spacing: 6) {
                        ProgressView()
                            .tint(.white)
                        Text("Catching up…")
                            .font(.caption2)
                    }
                    .foregroundStyle(.white)
                    .padding(10)
                    .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
            }
        } controls: {
            DeviceNameLabel(title: viewModel.selectedDevice.title)

            ButtonPad(
                onPress: { button in
                    if button == .c {
                        if purchases.isPremium { viewModel.beginFastForward() }
                        else { showingPaywall = true }
                    } else {
                        viewModel.pressButton(button)
                    }
                },
                onRelease: { viewModel.releaseButton($0) },
                smartPaused: viewModel.isPaused
            )
            .disabled(viewModel.isLoading)
            .onDisappear { viewModel.endFastForward() }
            if let errorMessage = viewModel.errorMessage {
                Text(errorMessage)
                    .font(.footnote)
                    .foregroundStyle(.red)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal)
            }
        }
        .padding()
    }
}

/// The live screen on its own, so a new picture re-renders only this view
/// and not the glass buttons next to it (see T18PageView's T18LiveLCD).
private struct SmartLiveLCD: View {
    let viewModel: SmartPlayViewModel
    let glow: Bool

    static let width = ScreenSize.side
    private static let corner = width * LCDView.cornerRadiusRatio

    var body: some View {
        let framed = LCDView(image: viewModel.screenImage)
            .frame(maxWidth: Self.width)
            .overlay {
                SmartTouchLayer { viewModel.gesture($0) }
                    .allowsHitTesting(!viewModel.isPaused && !viewModel.isLoading)
            }
            .glassScreenFrame(cornerRadius: Self.corner)
        if glow {
            framed.rimGlow(color: viewModel.glowColor, cornerRadius: Self.corner + GlassScreenFrame.bezel)
        } else {
            framed
        }
    }
}

private struct SmartTouchLayer: UIViewRepresentable {
    let send: (Int) -> Void
    func makeUIView(context: Context) -> SmartTouchSurface { SmartTouchSurface() }
    func updateUIView(_ view: SmartTouchSurface, context: Context) { view.send = send }
}

/// Claim the touch on contact, before the enclosing TabView starts scrolling.
/// A quick lift is one tap on that corner. A finger that rests holds the
/// corner down until it lifts. A drag before that is one swipe.
final class SmartTouchSurface: UIView {
    var send: ((Int) -> Void)?
    private var start = CGPoint.zero
    private var sent = false
    private var holding = false
    private var pendingCorner = 0

    override init(frame: CGRect) {
        super.init(frame: frame)
        let press = UILongPressGestureRecognizer(target: self, action: #selector(track(_:)))
        press.minimumPressDuration = 0
        press.allowableMovement = .greatestFiniteMagnitude
        addGestureRecognizer(press)
    }
    required init?(coder: NSCoder) { nil }

    private func corner(_ point: CGPoint) -> Int {
        1 + (point.x >= bounds.midX ? 1 : 0) + (point.y >= bounds.midY ? 2 : 0)
    }

    @objc private func track(_ press: UILongPressGestureRecognizer) {
        let point = press.location(in: self)
        switch press.state {
        case .began:
            start = point
            sent = false
            holding = false
            pendingCorner = corner(point)
            NSObject.cancelPreviousPerformRequests(withTarget: self)
            perform(#selector(beginHold), with: nil, afterDelay: 0.25)
        case .changed:
            guard !sent else { return }
            let dx = point.x - start.x, dy = point.y - start.y
            if hypot(dx, dy) >= max(10, bounds.width * 0.09) {
                NSObject.cancelPreviousPerformRequests(withTarget: self)
                let horizontal = abs(dx) > abs(dy)
                send?(horizontal ? (dx > 0 ? 5 : 6) : (dy > 0 ? 7 : 8))
                sent = true
            }
        case .ended, .cancelled, .failed:
            NSObject.cancelPreviousPerformRequests(withTarget: self)
            if holding {
                send?(13)
            } else if !sent && press.state == .ended {
                send?(corner(start))
            }
            sent = true
            holding = false
        default: break
        }
    }

    @objc private func beginHold() {
        guard !sent else { return }
        sent = true
        holding = true
        send?(8 + pendingCorner)
    }
}
