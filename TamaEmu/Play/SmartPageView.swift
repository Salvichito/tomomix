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
                        if let percent = viewModel.catchUpPercent {
                            Text(verbatim: "\(percent)%")
                                .font(.caption2.monospacedDigit())
                        }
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
                SmartTouchLayer { viewModel.touch($0) }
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
/// Like the toy, the screen is four touch pads, one per quarter: report the
/// quarter under the finger as it moves, and 0 when it lifts.
final class SmartTouchSurface: UIView {
    var send: ((Int) -> Void)?
    private var quarter = 0

    override init(frame: CGRect) {
        super.init(frame: frame)
        let press = UILongPressGestureRecognizer(target: self, action: #selector(track(_:)))
        press.minimumPressDuration = 0
        press.allowableMovement = .greatestFiniteMagnitude
        addGestureRecognizer(press)
    }
    required init?(coder: NSCoder) { nil }

    @objc private func track(_ press: UILongPressGestureRecognizer) {
        var next = 0
        if press.state == .began || press.state == .changed {
            let point = press.location(in: self)
            next = 1 + (point.x >= bounds.midX ? 1 : 0) + (point.y >= bounds.midY ? 2 : 0)
        }
        guard next != quarter else { return }
        quarter = next
        send?(next)
    }
}
