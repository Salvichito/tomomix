import SwiftUI

/// Three on-screen buttons mapped onto the firmware's physical A/B/C pins.
/// Dumb on purpose: all restyling happens here free of charge, without
/// touching InputController. Unlabeled, like the physical buttons they
/// stand in for.
struct ButtonPad: View {
    let onPress: (InputController.Button) -> Void
    let onRelease: (InputController.Button) -> Void
    /// Which pins get a button, left to right. The Yasashii has only
    /// select and cancel here (its other buttons are on the screen).
    var buttons: [InputController.Button] = [.a, .b, .c]

    /// Smart uses the same three discs for transport and Home.
    var smartPaused: Bool? = nil

    /// One button's size, and the gap between buttons.
    static let buttonSide: CGFloat = 56
    static let gap: CGFloat = 28
    /// The full three-button row, outer edge to outer edge. The logo above
    /// the screen is exactly this wide, so the two line up (ShellLogo).
    static let rowWidth: CGFloat = buttonSide * 3 + gap * 2

    var body: some View {
        // Several glass shapes side by side belong in one container: it
        // gives the three a single shared backdrop sample, so they always
        // agree with each other. The spacing is well under the 28pt gap,
        // so they never melt into one blob. iOS 27+ only — see
        // `ButtonView.shape` for why iOS 26 gets no system glass here.
        Group {
            if #available(iOS 27.0, *) {
                GlassEffectContainer(spacing: 8) { row }
            } else {
                row
            }
        }
        .overlay {
            // Keep the symbols outside the glass sampling group on iOS 27.
            if let paused = smartPaused {
                HStack(spacing: Self.gap) {
                    ForEach(buttons, id: \.self) { button in
                        Image(systemName: button == .a ? (paused ? "play.fill" : "pause.fill")
                              : button == .b ? "house.fill" : "forward.fill")
                            .font(.system(size: 19, weight: .medium))
                            .foregroundStyle(Color(uiColor: .label))
                            .opacity(paused && button != .a ? 0.35 : 0.85)
                            .frame(width: Self.buttonSide, height: Self.buttonSide)
                    }
                }
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            }
        }
    }

    private var row: some View {
        HStack(spacing: ButtonPad.gap) {
            ForEach(buttons, id: \.self) { button in
                ButtonView(button: button, onPress: onPress, onRelease: onRelease, smartPaused: smartPaused)
                    .disabled(smartPaused == true && button != .a)
            }
        }
    }
}

private struct ButtonView: View {
    let button: InputController.Button
    let onPress: (InputController.Button) -> Void
    let onRelease: (InputController.Button) -> Void

    let smartPaused: Bool?

    private var label: String {
        guard let smartPaused else { return Self.name(button) }
        switch button {
        case .a: return smartPaused ? String(localized: "Resume") : String(localized: "Pause")
        case .b: return String(localized: "smart.home", defaultValue: "Home")
        default: return String(localized: "Fast-forward (hold)")
        }
    }

    @AppStorage(AppSettings.Keys.hapticsEnabled) private var hapticsEnabled = true
    @Environment(\.isEnabled) private var isEnabled

    // DragGesture's onChanged fires repeatedly for one physical touch (even
    // with no movement); track whether we've already reported this touch as
    // pressed so periph_buttons sees one press edge per touch, not several.
    @State private var isPressed = false

    var body: some View {
        // The touch target is its own plain, explicitly-shaped layer and the
        // glass is only a non-hit-testable backdrop behind it. Attaching the
        // gesture straight to the glass view left the buttons dead on
        // iOS 26 (the glass layer either didn't hit-test or swallowed the
        // touch); this way the look can never affect input on any OS.
        Color.clear
            .frame(width: ButtonPad.buttonSide, height: ButtonPad.buttonSide)
            .background { shape.allowsHitTesting(false) }
            .contentShape(Circle())
            .scaleEffect(isPressed ? 0.9 : 1)
            .animation(.easeOut(duration: 0.08), value: isPressed)
            .sensoryFeedback(trigger: isPressed) { _, new in
                hapticsEnabled && new ? .impact(weight: .light) : nil
            }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in
                        guard !isPressed else { return }
                        isPressed = true
                        onPress(button)
                    }
                    .onEnded { _ in
                        isPressed = false
                        onRelease(button)
                    }
            )
            // VoiceOver: one labeled button that presses and releases once
            // per double-tap (the drag gesture above can't be relied on to
            // fire exactly once from VoiceOver's synthesized touch).
            .accessibilityElement()
            .accessibilityLabel(label)
            .accessibilityHint(smartPaused == nil ? Self.hint(button) : "")
            .accessibilityAddTraits(.isButton)
            .accessibilityAction {
                guard isEnabled else { return }
                onPress(button)
                onRelease(button)
            }
    }

    static func name(_ button: InputController.Button) -> String {
        switch button {
        case .a: String(localized: "a11y.button.a", defaultValue: "A")
        case .b: String(localized: "a11y.button.b", defaultValue: "B")
        default: String(localized: "a11y.button.c", defaultValue: "C")
        }
    }

    /// The universal three-button convention: A cycles, B confirms, C goes back.
    static func hint(_ button: InputController.Button) -> String {
        switch button {
        case .a: String(localized: "a11y.button.a.hint", defaultValue: "Moves to the next choice")
        case .b: String(localized: "a11y.button.b.hint", defaultValue: "Confirms")
        default: String(localized: "a11y.button.c.hint", defaultValue: "Cancels or goes back")
        }
    }

    // Three looks, by OS:
    //
    // iOS 27+: real, untinted system Liquid Glass — matches the toolbar's
    // "..." button and follows light/dark mode. Deliberately not
    // .interactive(): that variant's own live touch tracking, next to the
    // 60Hz-updating LCD, froze the whole screen on real hardware. Disabled
    // (loading/paused) is shown by thinning to the clear variant, never by
    // fading: `.opacity()` on Liquid Glass falls back to a flat grey disc.
    //
    // iOS 26: NOT system glass. There, regular glass picks light or dark
    // by itself from whatever is behind it, and over the constantly
    // changing ambient backdrop these three kept flipping white <-> black
    // on a real iPad. The SDK has no switch to pin that, so iOS 26 gets a
    // hand-drawn frosted disc instead (blur material + bright rim + soft
    // shadow): it only ever follows the app's light/dark appearance.
    //
    // iOS 18 gets the same frosted disc. Don't bring back the old faint
    // fill it used to have there: the buttons were nearly invisible.
    @ViewBuilder
    private var shape: some View {
        if #available(iOS 27.0, *) {
            Circle()
                .fill(.clear)
                .glassEffect(isEnabled ? .regular : .clear, in: Circle())
        } else {
            Circle()
                .fill(.ultraThinMaterial)
                .overlay {
                    Circle().strokeBorder(
                        LinearGradient(
                            colors: [.white.opacity(0.6), .white.opacity(0.1)],
                            startPoint: .top,
                            endPoint: .bottom
                        ),
                        lineWidth: 1
                    )
                }
                .shadow(color: .black.opacity(0.14), radius: 6, y: 2)
                .opacity(isEnabled ? 1 : 0.45)
        }
    }
}
