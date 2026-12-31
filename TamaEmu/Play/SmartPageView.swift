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
    @Environment(\.scenePhase) private var scenePhase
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
            // The toy's motion sensor (SmartSensors) runs only while this
            // page is live and the app is in front.
            .onChange(of: sensorsOn, initial: true) { _, on in
                if on { SmartSensors.shared.start(copy: viewModel.coreCopy) } else { SmartSensors.shared.stop(copy: viewModel.coreCopy) }
            }
            .onDisappear { if sensorsOn { SmartSensors.shared.stop(copy: viewModel.coreCopy) } }
    }

    private var sensorsOn: Bool {
        viewModel.engineIsLive && !viewModel.isQuiet && !viewModel.isPaused && !viewModel.isLoading && scenePhase == .active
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
            .screenTranslationBubble(deviceID: viewModel.selectedDevice.id)
        } controls: {
            DeviceNameLabel(device: viewModel.selectedDevice) { viewModel.petStats }

            LinkBadge(isConnectedToy: viewModel.linkPeerName != nil)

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
                smartPaused: viewModel.isPaused,
                pauseLocked: !viewModel.canTogglePause
            )
            .disabled(viewModel.isLoading && !viewModel.isPaused)
            .onDisappear { viewModel.endFastForward() }
            SmartSensorButtons()
                .disabled(!sensorsOn)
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

/// Shake and Noise, held: Shake for when shaking the phone isn't handy;
/// Noise is what the toy's microphone hears (it only listens for noise).
private struct SmartSensorButtons: View {
    var body: some View {
        HStack(spacing: 12) {
            HoldButton(title: "Shake", systemImage: "iphone.radiowaves.left.and.right") {
                SmartSensors.shared.holdShake($0)
            }
            HoldButton(title: "Noise", systemImage: "waveform") {
                SmartSensors.shared.holdNoise($0)
            }
        }
    }
}

private struct HoldButton: View {
    let title: LocalizedStringKey
    let systemImage: String
    let hold: (Bool) -> Void

    @Environment(\.isEnabled) private var isEnabled
    @State private var held = false
    @GestureState private var pressing = false

    var body: some View {
        Label(title, systemImage: systemImage)
            .font(.footnote.weight(.semibold))
            .foregroundStyle(Color(uiColor: .label).opacity(isEnabled ? 0.85 : 0.35))
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(.ultraThinMaterial, in: Capsule())
            .scaleEffect(held ? 0.94 : 1)
            .animation(.easeOut(duration: 0.1), value: held)
            .contentShape(Capsule())
            // @GestureState resets itself when the touch ends or is taken
            // away (a page swipe), so a hold can never get stuck on.
            .gesture(DragGesture(minimumDistance: 0).updating($pressing) { _, state, _ in state = true })
            .onChange(of: pressing) { _, down in
                let on = down && isEnabled
                guard on != held else { return }
                held = on
                hold(on)
            }
            .onChange(of: isEnabled) { _, enabled in
                if !enabled, held { held = false; hold(false) }
            }
            .onDisappear { if held { held = false; hold(false) } }
            .accessibilityAddTraits(.isButton)
            .accessibilityAction {
                hold(true)
                DispatchQueue.main.asyncAfter(deadline: .now() + 2) { hold(false) }
            }
    }
}

/// The live screen on its own, so a new picture re-renders only this view
/// and not the glass buttons next to it (see T18PageView's T18LiveLCD).
private struct SmartLiveLCD: View {
    let viewModel: SmartPlayViewModel
    let glow: Bool

    var body: some View {
        let framed = LCDView(image: viewModel.screenImage)
            .overlay {
                SmartTouchLayer { viewModel.touch($0) }
                    .allowsHitTesting(!viewModel.isPaused && !viewModel.isLoading)
            }
            .glassScreenFrame()
        if glow {
            framed.rimGlow(color: viewModel.glowColor)
        } else {
            framed
        }
    }
}

struct SmartTouchLayer: UIViewRepresentable {
    /// The pads: the Smart's quarters, or the Pocket Designer's 4 by 3.
    var columns = 2
    var rows = 2
    let send: (Int) -> Void
    func makeUIView(context: Context) -> SmartTouchSurface { SmartTouchSurface() }
    func updateUIView(_ view: SmartTouchSurface, context: Context) {
        view.columns = columns
        view.rows = rows
        view.send = send
    }
}

/// Claim the touch on contact, before the enclosing TabView starts scrolling.
/// Like the toy, the screen is four touch pads, one per quarter: report the
/// quarter under the finger as it moves, and 0 when it lifts.
final class SmartTouchSurface: UIView {
    var send: ((Int) -> Void)?
    var columns = 2
    var rows = 2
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
            func pad(_ at: CGFloat, _ length: CGFloat, _ count: Int) -> Int {
                length > 0 ? min(max(Int(at / length * CGFloat(count)), 0), count - 1) : 0
            }
            next = 1 + pad(point.x, bounds.width, columns) + pad(point.y, bounds.height, rows) * columns
        }
        guard next != quarter else { return }
        quarter = next
        send?(next)
    }
}
