import SwiftUI
import TamaCore

/// One gallery page for a Tamagotchi m!x: its 128x128 color screen in the
/// same frame the color Tamas use, and the A/B/C buttons. Same gestures as
/// every page: tap the screen to pause, hold it to fast-forward (Premium).
/// Same shape as T18PageView, without the Meets/On extras.
struct MixPageView: View {
    let viewModel: MixPlayViewModel

    @Environment(PurchaseManager.self) private var purchases
    /// This Tama's theme; the screen glows only when it's Ambient.
    @AppStorage private var themeRaw: String?
    @State private var showingPaywall = false
    @State private var holdTask: Task<Void, Never>?
    @State private var heldForPaywall = false

    private static let holdThreshold: Duration = .milliseconds(180)

    init(viewModel: MixPlayViewModel) {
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
                MixLiveLCD(viewModel: viewModel, glow: ambientBackgroundEnabled)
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
            .contentShape(Rectangle())
            .gesture(
                ScreenPress(
                    onChanged: { if $0.isTapLike { beginPress() } else { holdTask?.cancel() } },
                    onEnded: { endPress(tap: $0.isTapLike) }
                )
            )
            .screenTranslationBubble(deviceID: viewModel.selectedDevice.id)
        } controls: {
            DeviceNameLabel(title: viewModel.selectedDevice.title)

            if let peerName = viewModel.linkPeerName {
                Label("Connected to \(peerName)", systemImage: "antenna.radiowaves.left.and.right")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(.green.opacity(0.85), in: Capsule())
                    .transition(.opacity)
            }

            ButtonPad(
                onPress: { viewModel.pressButton($0) },
                onRelease: { viewModel.releaseButton($0) }
            )
            .disabled(viewModel.isLoading || viewModel.isPaused)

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

    private func beginPress() {
        guard holdTask == nil, !viewModel.isPaused else { return }
        holdTask = Task {
            try? await Task.sleep(for: Self.holdThreshold)
            guard !Task.isCancelled else { return }
            guard purchases.isPremium else {
                heldForPaywall = true
                showingPaywall = true
                return
            }
            viewModel.beginFastForward()
        }
    }

    private func endPress(tap: Bool) {
        let wasFastForwarding = viewModel.isFastForwarding
        let wasHeldForPaywall = heldForPaywall
        heldForPaywall = false
        holdTask?.cancel()
        holdTask = nil
        if wasFastForwarding {
            viewModel.endFastForward()
        } else if !wasHeldForPaywall && tap {
            viewModel.togglePause()
        }
    }
}

/// The live screen on its own, so a new picture re-renders only this view
/// and not the glass buttons next to it (see T18PageView's T18LiveLCD).
private struct MixLiveLCD: View {
    let viewModel: MixPlayViewModel
    let glow: Bool

    var body: some View {
        let framed = LCDView(image: viewModel.screenImage)
            .glassScreenFrame()
        if glow {
            framed.rimGlow(color: viewModel.glowColor)
        } else {
            framed
        }
    }
}
