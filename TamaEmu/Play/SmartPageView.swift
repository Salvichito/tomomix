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
/// A quick lift is one tap on that corner. A finger that rests still holds the
/// corner down until it lifts. A drag is one swipe, even after a hold began.
final class SmartTouchSurface: UIView {
    var send: ((Int) -> Void)?
    private var start = CGPoint.zero
    private var swiped = false
    private var holding = false
    private var moved = false
    private var pendingCorner = 0
    private var lockedScrollViews: [UIScrollView] = []

    override init(frame: CGRect) {
        super.init(frame: frame)
        let press = UILongPressGestureRecognizer(target: self, action: #selector(track(_:)))
        press.minimumPressDuration = 0
        press.allowableMovement = .greatestFiniteMagnitude
        press.cancelsTouchesInView = false
        addGestureRecognizer(press)
    }
    required init?(coder: NSCoder) { nil }

    override func willMove(toWindow newWindow: UIWindow?) {
        super.willMove(toWindow: newWindow)
        if newWindow == nil { lockPaging(false) }
    }

    private func corner(_ point: CGPoint) -> Int {
        1 + (point.x >= bounds.midX ? 1 : 0) + (point.y >= bounds.midY ? 2 : 0)
    }

    /// A slightly diagonal swipe used to start the page scroll, which
    /// cancelled the touch and lost the swipe. The LCD keeps the finger.
    private func lockPaging(_ lock: Bool) {
        if lock {
            var view = superview
            while let v = view {
                if let scroll = v as? UIScrollView, scroll.isScrollEnabled {
                    scroll.isScrollEnabled = false
                    lockedScrollViews.append(scroll)
                }
                view = v.superview
            }
        } else {
            lockedScrollViews.forEach { $0.isScrollEnabled = true }
            lockedScrollViews.removeAll()
        }
    }

    @objc private func track(_ press: UILongPressGestureRecognizer) {
        let point = press.location(in: self)
        switch press.state {
        case .began:
            start = point
            swiped = false
            holding = false
            moved = false
            pendingCorner = corner(point)
            lockPaging(true)
            NSObject.cancelPreviousPerformRequests(withTarget: self)
            perform(#selector(beginHold), with: nil, afterDelay: 0.3)
        case .changed:
            guard !swiped else { return }
            let dx = point.x - start.x, dy = point.y - start.y
            let distance = hypot(dx, dy)
            if !moved && distance >= 10 {
                // A moving finger is a swipe on its way, never a hold.
                moved = true
                if !holding { NSObject.cancelPreviousPerformRequests(withTarget: self) }
            }
            if distance >= max(16, bounds.width * 0.06) {
                NSObject.cancelPreviousPerformRequests(withTarget: self)
                if holding { send?(13); holding = false }
                let horizontal = abs(dx) > abs(dy)
                send?(horizontal ? (dx > 0 ? 5 : 6) : (dy > 0 ? 7 : 8))
                swiped = true
            }
        case .ended, .cancelled, .failed:
            NSObject.cancelPreviousPerformRequests(withTarget: self)
            lockPaging(false)
            if holding {
                send?(13)
            } else if !swiped && press.state == .ended {
                if moved {
                    // A short flick that lifted before the swipe distance.
                    let dx = point.x - start.x, dy = point.y - start.y
                    send?(abs(dx) > abs(dy) ? (dx > 0 ? 5 : 6) : (dy > 0 ? 7 : 8))
                } else {
                    send?(corner(start))
                }
            }
            swiped = true
            holding = false
        default: break
        }
    }

    @objc private func beginHold() {
        guard !swiped, !moved else { return }
        holding = true
        send?(8 + pendingCorner)
    }
}
