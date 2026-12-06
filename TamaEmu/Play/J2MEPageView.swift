import SwiftUI

/// A phone game's page (Tamagotchi Monster): the same shell as every Tama.
/// Tap the screen to pause, hold it to fast-forward (Premium, as on every
/// Tama); tap the bottom corners of the phone screen for its soft keys
/// (their labels are drawn there); A/B/C are the device's three buttons.
struct J2MEPageView: View {
    let viewModel: J2MEPlayViewModel

    @Environment(PurchaseManager.self) private var purchases
    @State private var showingPaywall = false
    @State private var holdTask: Task<Void, Never>?
    @State private var heldForPaywall = false

    private static let holdThreshold: Duration = .milliseconds(180)

    var body: some View {
        PlayPageStack {
            ZStack {
                J2MEScreenView(screen: viewModel.screen,
                               onSoftKey: { viewModel.tapSoftKey(left: $0) },
                               onTapElsewhere: { viewModel.togglePause() },
                               onPressBegan: beginPress,
                               onPressEnded: endPress,
                               onSwipe: { holdTask?.cancel() })
                .frame(width: ScreenSize.side, height: ScreenSize.side)
                .glassScreenFrame(cornerRadius: ScreenSize.side * LCDView.cornerRadiusRatio, glare: true)
                .shellLogo()
                .overlay(alignment: .topTrailing) {
                    if viewModel.isFastForwarding && !viewModel.isPaused {
                        FastForwardIndicator()
                    }
                }

                if viewModel.isPaused {
                    PausedBadge().allowsHitTesting(false)
                } else if viewModel.isLoading {
                    ProgressView().tint(.white)
                        .padding(14)
                        .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
            }
        } controls: {
            DeviceNameLabel(title: viewModel.selectedDevice.title)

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
        .sheet(isPresented: $showingPaywall) {
            PaywallView()
        }
    }

    /// Same hold as every other Tama's page (V1PageView): past the
    /// threshold it fast-forwards, or offers Premium on the free tier.
    private func beginPress() {
        guard holdTask == nil, !viewModel.isPaused, !viewModel.isLoading else { return }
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

    /// True if the press was a hold (fast-forward or the Premium offer),
    /// so it isn't also a tap.
    private func endPress() -> Bool {
        let wasHeld = viewModel.isFastForwarding || heldForPaywall
        heldForPaywall = false
        holdTask?.cancel()
        holdTask = nil
        if viewModel.isFastForwarding { viewModel.endFastForward() }
        return wasHeld
    }
}

/// The game's screen: just the virtual device's LCD (square) while it's
/// showing, otherwise the whole phone screen (240x320 or 128x128), fitted.
struct J2MEScreenView: View {
    let screen: J2MEScreen?
    let onSoftKey: (Bool) -> Void
    let onTapElsewhere: () -> Void
    var onPressBegan: () -> Void = {}
    /// True when the press was a hold, not a tap.
    var onPressEnded: () -> Bool = { false }
    /// The finger moved away: a swipe, so drop a hold still waiting to start.
    var onSwipe: () -> Void = {}

    @State private var pressing = false

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            ZStack {
                Color(red: 0.11, green: 0.10, blue: 0.13)
                if let screen {
                    Image(decorative: screen.shownImage, scale: 1)
                        .resizable()
                        .interpolation(screen.cropped ? .none : .medium)
                        .aspectRatio(contentMode: .fit)
                        .frame(width: side, height: side)
                }
            }
            .frame(width: side, height: side)
            .clipShape(RoundedRectangle(cornerRadius: side * LCDView.cornerRadiusRatio, style: .continuous))
            .contentShape(Rectangle())
            // Simultaneous, like the other pages' hold, so the gallery's
            // swipe between Tamas still works over the screen.
            .simultaneousGesture(
                DragGesture(minimumDistance: 0, coordinateSpace: .local)
                    .onChanged { v in
                        // A swipe never starts (or keeps waiting on) a hold.
                        if !v.isTapLike { onSwipe(); return }
                        guard !pressing else { return }
                        pressing = true
                        onPressBegan()
                    }
                    .onEnded { v in
                        pressing = false
                        // A swipe to the next Tama isn't a tap.
                        if !onPressEnded() && v.isTapLike { tap(at: v.startLocation, side: side) }
                    }
            )
        }
        .aspectRatio(1, contentMode: .fit)
    }

    private func tap(at p: CGPoint, side: CGFloat) {
        guard let screen, !screen.cropped else { onTapElsewhere(); return }
        let aspect = CGFloat(screen.layout.width) / CGFloat(screen.layout.height)
        let w = side * min(1, aspect), h = side * min(1, 1 / aspect)
        let x = (p.x - (side - w) / 2) / w, y = (p.y - (side - h) / 2) / h
        if y > 0.88 && (0...0.3).contains(x) { onSoftKey(true) }
        else if y > 0.88 && (0.7...1).contains(x) { onSoftKey(false) }
        else { onTapElsewhere() }
    }
}
