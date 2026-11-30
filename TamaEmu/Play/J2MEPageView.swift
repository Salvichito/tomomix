import SwiftUI

/// A phone game's page (Tamagotchi Monster): the same shell as every Tama.
/// Tap the screen to pause; tap the bottom corners of the phone screen for
/// its soft keys (their labels are drawn there); A/B/C are the device's
/// three buttons.
struct J2MEPageView: View {
    let viewModel: J2MEPlayViewModel

    var body: some View {
        VStack(spacing: 16) {
            ZStack {
                J2MEScreenView(screen: viewModel.screen) { left in
                    viewModel.tapSoftKey(left: left)
                } onTapElsewhere: {
                    viewModel.togglePause()
                }
                .frame(width: ScreenSize.side, height: ScreenSize.side)
                .glassScreenFrame(cornerRadius: ScreenSize.side * LCDView.cornerRadiusRatio, glare: true)
                .shellLogo()

                if viewModel.isPaused {
                    PausedBadge().allowsHitTesting(false)
                } else if viewModel.isLoading {
                    ProgressView().tint(.white)
                        .padding(14)
                        .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
            }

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
    }
}

/// The game's screen: just the virtual device's LCD (square) while it's
/// showing, otherwise the whole phone screen (240x320 or 128x128), fitted.
struct J2MEScreenView: View {
    let screen: J2MEScreen?
    let onSoftKey: (Bool) -> Void
    let onTapElsewhere: () -> Void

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
            .onTapGesture(coordinateSpace: .local) { p in
                guard let screen, !screen.cropped else { onTapElsewhere(); return }
                let aspect = CGFloat(screen.layout.width) / CGFloat(screen.layout.height)
                let w = side * min(1, aspect), h = side * min(1, 1 / aspect)
                let x = (p.x - (side - w) / 2) / w, y = (p.y - (side - h) / 2) / h
                if y > 0.88 && (0...0.3).contains(x) { onSoftKey(true) }
                else if y > 0.88 && (0.7...1).contains(x) { onSoftKey(false) }
                else { onTapElsewhere() }
            }
        }
        .aspectRatio(1, contentMode: .fit)
    }
}
