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
    /// Its Pause is off then: connected to another toy.
    var pauseLocked = false
    /// The middle one then: the Smart's Home, the Pocket Designer's heart.
    var homeSymbol = "house.fill"

    /// One button's size, and the gap between buttons.
    static let buttonSide: CGFloat = 56
    static let gap: CGFloat = 28
    /// The full three-button row, outer edge to outer edge. The logo above
    /// the screen is exactly this wide, so the two line up (ShellLogo).
    static let rowWidth: CGFloat = buttonSide * 3 + gap * 2

    /// Whose Button Colors to use (set per gallery page); none is glass.
    @Environment(\.buttonColorDeviceID) private var deviceID
    /// Read only to redraw when any device's colors change.
    @AppStorage(AppSettings.Keys.buttonColorChanges) private var colorChanges = 0
    /// Colors are Premium, like themes: a lapsed pick stays stored and
    /// shows as glass until Premium is back.
    @Environment(PurchaseManager.self) private var purchases

    private func tint(_ button: InputController.Button) -> Color? {
        _ = colorChanges
        guard purchases.isPremium else { return nil }
        return deviceID.flatMap { ButtonColor.storedColor(for: button, deviceID: $0) }
    }

    private var gloss: ButtonGloss {
        _ = colorChanges
        return deviceID.map { ButtonGloss.stored(deviceID: $0) } ?? .soft
    }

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
                              : button == .b ? homeSymbol : "forward.fill")
                            .font(.system(size: 19, weight: .medium))
                            .foregroundStyle(Color(uiColor: .label))
                            .opacity(isOff(button) ? 0.35 : 0.85)
                            .frame(width: Self.buttonSide, height: Self.buttonSide)
                    }
                }
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            }
        }
    }

    private func isOff(_ button: InputController.Button) -> Bool {
        button == .a ? pauseLocked : smartPaused == true
    }

    private var row: some View {
        HStack(spacing: ButtonPad.gap) {
            ForEach(buttons, id: \.self) { button in
                ButtonView(button: button, onPress: onPress, onRelease: onRelease, smartPaused: smartPaused, tint: tint(button), gloss: gloss)
                    .disabled(isOff(button))
            }
        }
    }
}

private struct ButtonView: View {
    let button: InputController.Button
    let onPress: (InputController.Button) -> Void
    let onRelease: (InputController.Button) -> Void

    let smartPaused: Bool?
    /// Settings > Display > Button Colors; nil is the plain glass.
    let tint: Color?
    /// Settings > Display > Button Style, for a colored button.
    let gloss: ButtonGloss

    /// The Toy cap sinks into its own hole, so the disc itself stays put.
    private var sinksInPlace: Bool { tint != nil && gloss == .toy && !ButtonGloss.systemGlass }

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
            .background { ButtonDisc(tint: tint, pressed: isPressed, gloss: gloss).allowsHitTesting(false) }
            .contentShape(Circle())
            .scaleEffect(isPressed && !sinksInPlace ? 0.9 : 1)
            .animation(.easeOut(duration: 0.08), value: isPressed)
            .sensoryFeedback(trigger: isPressed) { _, new in
                hapticsEnabled && new ? .impact(weight: .light) : nil
            }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in
                        guard !isPressed else { return }
                        isPressed = true
                        FriendsManager.shared.touched()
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
                FriendsManager.shared.touched()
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
}

/// One button's disc, shared by the play screen and the Button Colors
/// preview.
///
/// Three looks, by OS (untinted; a Button Colors pick tints the glass,
/// or fills the frosted disc with that color):
///
/// iOS 27+: real, untinted system Liquid Glass — matches the toolbar's
/// "..." button and follows light/dark mode. Deliberately not
/// .interactive(): that variant's own live touch tracking, next to the
/// 60Hz-updating LCD, froze the whole screen on real hardware. Disabled
/// (loading/paused) is shown by thinning to the clear variant, never by
/// fading: `.opacity()` on Liquid Glass falls back to a flat grey disc.
///
/// iOS 26: NOT system glass. There, regular glass picks light or dark
/// by itself from whatever is behind it, and over the constantly
/// changing ambient backdrop these three kept flipping white <-> black
/// on a real iPad. The SDK has no switch to pin that, so iOS 26 gets a
/// hand-drawn frosted disc instead (blur material + bright rim + soft
/// shadow): it only ever follows the app's light/dark appearance.
///
/// iOS 18 gets the same frosted disc. Don't bring back the old faint
/// fill it used to have there: the buttons were nearly invisible.
struct ButtonDisc: View {
    let tint: Color?
    /// A held button: its dome looks pushed in (shading flips).
    var pressed: Bool = false
    /// Which colored look to draw below iOS 27.
    var gloss: ButtonGloss = .soft
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        if #available(iOS 27.0, *) {
            if let tint {
                Circle()
                    .fill(.clear)
                    // Just lightly tinted clear glass, no dome on top: that's
                    // the look Salvador picked on the play screen
                    // (2026-12-20). There ButtonPad's GlassEffectContainer
                    // draws the glass over anything attached to the disc, so
                    // a dome overlay never showed; it did show in the Button
                    // Colors preview (no container), which made the two
                    // differ. Paused/loading is a thinner tint.
                    .glassEffect(Glass.clear.tint(tint.opacity(isEnabled ? 0.5 : 0.32)), in: Circle())
            } else {
                Circle()
                    .fill(.clear)
                    .glassEffect(isEnabled ? .regular : .clear, in: Circle())
            }
        } else if let tint, gloss == .toy {
            ButtonToyCap(tint: tint, pressed: pressed)
                .opacity(isEnabled ? 1 : 0.45)
        } else {
            Circle()
                .fill(tint.map { AnyShapeStyle(LinearGradient(colors: [$0.opacity(0.95), $0.opacity(0.78)], startPoint: .top, endPoint: .bottom)) }
                      ?? AnyShapeStyle(.ultraThinMaterial))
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
                .overlay { if tint != nil { ButtonDome(pressed: pressed) } }
                .background { if let tint { ButtonDomeShadow(tint: tint, pressed: pressed) } }
                .shadow(color: .black.opacity(tint == nil ? 0.14 : 0), radius: 6, y: 2)
                .opacity(isEnabled ? 1 : 0.45)
        }
    }
}

/// The Soft look: what makes a colored button read as a rounded, pressable
/// cap rather than a flat disc: light falling from the top left, the edge
/// turning away into shade and a lit top rim. No glossy highlight on the
/// upper half: Salvador found it ugly (2026-12-27). Pressed, the shading flips so the cap looks pushed in.
/// Plain gradients, so it also draws off-screen (framed captures).
struct ButtonDome: View {
    var pressed: Bool = false

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            ZStack {
                // Shade toward the edge, lit from the top left.
                Circle().fill(EllipticalGradient(
                    colors: [.white.opacity(pressed ? 0 : 0.10), .clear, .black.opacity(pressed ? 0.14 : 0.26)],
                    center: pressed ? UnitPoint(x: 0.55, y: 0.62) : UnitPoint(x: 0.40, y: 0.32),
                    startRadiusFraction: 0, endRadiusFraction: 0.78
                ))
                // Lit top rim, shaded bottom rim (reversed when pressed).
                Circle().strokeBorder(
                    LinearGradient(colors: pressed ? [.black.opacity(0.22), .white.opacity(0.35)]
                                                   : [.white.opacity(0.70), .clear, .black.opacity(0.22)],
                                   startPoint: .top, endPoint: .bottom),
                    lineWidth: max(1, side * 0.03)
                )
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .allowsHitTesting(false)
        .animation(.easeOut(duration: 0.08), value: pressed)
    }
}

/// The colored button's footprint: a soft glow of its own color under it
/// and a tight dark contact shadow, so it sits up off the backdrop. Lower
/// and smaller while pressed.
struct ButtonDomeShadow: View {
    let tint: Color
    var pressed: Bool = false

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            ZStack {
                Circle().fill(tint.opacity(0.45))
                    .blur(radius: side * (pressed ? 0.06 : 0.12))
                    .offset(y: side * (pressed ? 0.03 : 0.09))
                Circle().fill(.black.opacity(pressed ? 0.12 : 0.20))
                    .scaleEffect(0.92)
                    .blur(radius: side * 0.04)
                    .offset(y: side * (pressed ? 0.02 : 0.05))
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .allowsHitTesting(false)
        .animation(.easeOut(duration: 0.08), value: pressed)
    }
}

/// The Toy look: a molded plastic cap sitting in a snug dark hole, after a
/// photo of real toy buttons: soft shade from above, light gathered on the
/// lower edge and two small glints near the bottom. Pressed, the cap sinks
/// while the hole stays put. Plain gradients, so it also draws off-screen
/// (framed captures). Same numbers as Android's drawToyCap.
struct ButtonToyCap: View {
    let tint: Color
    var pressed: Bool = false

    /// The cap's color, and how strongly its lower edge catches light. A
    /// near-white cap is toned down a little, or its glints wouldn't show.
    private var face: (color: Color, shoulder: Double) {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(tint).getRed(&r, green: &g, blue: &b, alpha: &a)
        let nearWhite = min(r, g, b) > 0.89
        let isDark = 0.299 * r + 0.587 * g + 0.114 * b < 0.25
        return (nearWhite ? Color(red: r * 0.911, green: g * 0.927, blue: b * 0.931) : tint, isDark ? 0.20 : 0.38)
    }

    var body: some View {
        GeometryReader { geo in
            let r = min(geo.size.width, geo.size.height) / 2
            ZStack {
                // The hole: a faint shadow and a dark seam, heavier at the top.
                Circle().fill(RadialGradient(
                    stops: [.init(color: .black.opacity(0.22), location: 0), .init(color: .black.opacity(0.16), location: 0.9),
                            .init(color: .black.opacity(0), location: 1)],
                    center: .center, startRadius: 0, endRadius: r * 1.10
                ))
                .frame(width: r * 2.20, height: r * 2.20)
                .offset(y: r * 0.05)
                Circle().fill(LinearGradient(
                    stops: [.init(color: .black.opacity(0.72), location: 0), .init(color: .black.opacity(0.50), location: 0.55),
                            .init(color: .black.opacity(0.16), location: 1)],
                    startPoint: .top, endPoint: .bottom
                ))
                .frame(width: r * 2.07, height: r * 2.07)
                .offset(y: -r * 0.024)
                cap(r)
                    .frame(width: r * 2, height: r * 2)
                    .scaleEffect(pressed ? 0.95 : 1)
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .allowsHitTesting(false)
        .animation(.easeOut(duration: 0.08), value: pressed)
    }

    private func cap(_ r: CGFloat) -> some View {
        let face = self.face
        return ZStack {
            Circle().fill(face.color)
            // Soft shade from above, deeper when pushed in.
            Circle().fill(LinearGradient(
                stops: [.init(color: .black.opacity(pressed ? 0.24 : 0.13), location: 0),
                        .init(color: .black.opacity(pressed ? 0.10 : 0.03), location: 0.32),
                        .init(color: .black.opacity(pressed ? 0.06 : 0), location: 0.55),
                        .init(color: .black.opacity(pressed ? 0.05 : 0), location: 1)],
                startPoint: .top, endPoint: .bottom
            ))
            // Light gathered on the lower edge.
            Circle().fill(RadialGradient(
                stops: [.init(color: .white.opacity(0), location: 0), .init(color: .white.opacity(0), location: 0.72),
                        .init(color: .white.opacity(pressed ? 0.12 : face.shoulder), location: 1)],
                center: UnitPoint(x: 0.5, y: 0.45), startRadius: 0, endRadius: r * 1.12
            ))
            // The edge rolling away.
            Circle().fill(RadialGradient(
                stops: [.init(color: .black.opacity(0), location: 0), .init(color: .black.opacity(0), location: 0.9),
                        .init(color: .black.opacity(0.20), location: 1)],
                center: .center, startRadius: 0, endRadius: r
            ))
            glint(r, angle: 2.72, length: 0.25, strength: pressed ? 0.45 : 0.95)
            glint(r, angle: 0.5, length: 0.22, strength: pressed ? 0.35 : 0.80)
        }
    }

    /// One small reflection near the edge, `angle` radians clockwise from
    /// the right.
    private func glint(_ r: CGFloat, angle: Double, length: CGFloat, strength: Double) -> some View {
        Circle()
            .fill(RadialGradient(
                stops: [.init(color: .white.opacity(strength), location: 0), .init(color: .white.opacity(strength * 0.75), location: 0.3),
                        .init(color: .white.opacity(0), location: 1)],
                center: .center, startRadius: 0, endRadius: r * length
            ))
            .frame(width: r * length * 2, height: r * length * 2)
            .scaleEffect(x: 0.42, y: 1)
            .offset(x: r * 0.76)
            .rotationEffect(.radians(angle))
    }
}

/// Settings > Display > Button Colors > Button Style: how a colored button
/// is drawn, one pick per device for all its buttons. Same ids as Android's
/// ButtonGloss. On iOS 27+ the buttons are Liquid Glass instead, so only
/// framed captures use it there.
enum ButtonGloss: String, CaseIterable, Identifiable {
    case soft, toy

    var id: String { rawValue }

    var label: String {
        switch self {
        case .soft: String(localized: "button.style.soft", defaultValue: "Soft")
        case .toy: String(localized: "button.style.toy", defaultValue: "Toy")
        }
    }

    /// Whether the system draws the buttons (Liquid Glass), not us.
    static var systemGlass: Bool {
        if #available(iOS 27.0, *) { return true } else { return false }
    }

    static func stored(deviceID: String) -> ButtonGloss {
        UserDefaults.standard.string(forKey: AppSettings.Keys.buttonStyle(for: deviceID)).flatMap(ButtonGloss.init(rawValue:)) ?? .soft
    }
}

/// Settings > Display > Button Colors: what each on-screen button can be.
/// Glass is the default look; the rest tint it. Same ids and colors as
/// Android's ButtonColor.
enum ButtonColor: String, CaseIterable, Identifiable {
    case glass, red, orange, yellow, green, turquoise, blue, purple, pink, white, black

    var id: String { rawValue }

    var label: String {
        switch self {
        case .glass: String(localized: "Glass")
        case .red: String(localized: "Red")
        case .orange: String(localized: "Orange")
        case .yellow: String(localized: "Yellow")
        case .green: String(localized: "Green")
        case .turquoise: String(localized: "Turquoise")
        case .blue: String(localized: "Blue")
        case .purple: String(localized: "Purple")
        case .pink: String(localized: "Pink")
        case .white: String(localized: "White")
        case .black: String(localized: "Black")
        }
    }

    var hex: UInt32? {
        switch self {
        case .glass: nil
        case .red: 0xF2545B
        case .orange: 0xFF9F45
        case .yellow: 0xFFD447
        case .green: 0x5CCB6F
        case .turquoise: 0x4FC3D0
        case .blue: 0x4C8DF6
        case .purple: 0x9F7AEA
        case .pink: 0xF27BB5
        case .white: 0xF7F7F7
        case .black: 0x2B2B2E
        }
    }

    var color: Color? {
        hex.map { Color(red: Double(($0 >> 16) & 0xFF) / 255, green: Double(($0 >> 8) & 0xFF) / 255, blue: Double($0 & 0xFF) / 255) }
    }

    static func key(for button: InputController.Button, deviceID: String) -> String {
        AppSettings.Keys.buttonColor(button == .a ? "a" : button == .b ? "b" : "c", for: deviceID)
    }

    /// A Custom pick is stored as "#RRGGBB" in place of a preset's id.
    static func isCustom(_ raw: String) -> Bool { raw.hasPrefix("#") }

    static func customHex(_ raw: String) -> UInt32? {
        isCustom(raw) ? UInt32(raw.dropFirst(), radix: 16) : nil
    }

    static func raw(custom color: Color) -> String {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(color).getRed(&r, green: &g, blue: &b, alpha: &a)
        func byte(_ v: CGFloat) -> Int { Int((min(max(v, 0), 1) * 255).rounded()) }
        return String(format: "#%02X%02X%02X", byte(r), byte(g), byte(b))
    }

    private static func color(hex: UInt32) -> Color {
        Color(red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }

    /// What a stored value draws: a preset's color, a Custom color, or nil
    /// (glass).
    static func color(raw: String) -> Color? {
        if let hex = customHex(raw) { return color(hex: hex) }
        return ButtonColor(rawValue: raw)?.color
    }

    /// The name for a stored value: the preset's, or Custom.
    static func label(raw: String) -> String {
        isCustom(raw) ? String(localized: "Custom") : (ButtonColor(rawValue: raw) ?? .glass).label
    }

    /// The stored color for one button (nil is glass).
    static func storedColor(for button: InputController.Button, deviceID: String) -> Color? {
        color(raw: UserDefaults.standard.string(forKey: key(for: button, deviceID: deviceID)) ?? ButtonColor.glass.rawValue)
    }
}

private struct ButtonColorDeviceIDKey: EnvironmentKey {
    static let defaultValue: String? = nil
}

extension EnvironmentValues {
    /// Which device's Button Colors the ButtonPads inside use.
    var buttonColorDeviceID: String? {
        get { self[ButtonColorDeviceIDKey.self] }
        set { self[ButtonColorDeviceIDKey.self] = newValue }
    }
}

/// Settings > Button Colors: a preview of the three buttons over this
/// device's theme, A/B/C/All to choose which to color, and a grid of
/// colors, like the Theme and Logo pickers. Free; each device keeps its
/// own, like its theme.
struct ButtonColorPickerView: View {
    let theme: AppTheme
    let deviceID: String
    @AppStorage private var colorA: String
    @AppStorage private var colorB: String
    @AppStorage private var colorC: String
    @AppStorage private var gloss: ButtonGloss
    @AppStorage(AppSettings.Keys.buttonColorChanges) private var colorChanges = 0

    init(theme: AppTheme, deviceID: String) {
        self.theme = theme
        self.deviceID = deviceID
        _colorA = AppStorage(wrappedValue: ButtonColor.glass.rawValue, ButtonColor.key(for: .a, deviceID: deviceID))
        _colorB = AppStorage(wrappedValue: ButtonColor.glass.rawValue, ButtonColor.key(for: .b, deviceID: deviceID))
        _colorC = AppStorage(wrappedValue: ButtonColor.glass.rawValue, ButtonColor.key(for: .c, deviceID: deviceID))
        _gloss = AppStorage(wrappedValue: .soft, AppSettings.Keys.buttonStyle(for: deviceID))
    }
    /// Which button the grid colors; nil is all three.
    @State private var target: InputController.Button?
    @Environment(PurchaseManager.self) private var purchases
    @State private var showingPaywall = false

    private static let buttons: [InputController.Button] = [.a, .b, .c]
    private let columns = [GridItem(.adaptive(minimum: 80), spacing: 14)]

    /// What a button shows: its pick, or glass for a free user (the pick
    /// stays stored, like a locked theme).
    private func raw(_ button: InputController.Button) -> String {
        guard purchases.isPremium else { return ButtonColor.glass.rawValue }
        return switch button { case .a: colorA; case .b: colorB; default: colorC }
    }

    private func set(_ raw: String, for button: InputController.Button) {
        switch button {
        case .a: colorA = raw
        case .b: colorB = raw
        default: colorC = raw
        }
        colorChanges &+= 1
    }

    /// Button Style only changes colored buttons, and Liquid Glass (iOS
    /// 27+) has no use for it, so it's there only when it does something.
    private var showsStyle: Bool {
        !ButtonGloss.systemGlass && Self.buttons.contains { ButtonColor.color(raw: raw($0)) != nil }
    }

    /// The buttons the grid colors right now.
    private var targets: [InputController.Button] { target.map { [$0] } ?? Self.buttons }

    /// The highlighted tile's stored value: the targeted button's, or with
    /// All, the one all three share (none when they differ). Any Custom
    /// color highlights the Custom tile.
    private var selected: String? {
        let picks = Set(targets.map { ButtonColor.isCustom(raw($0)) ? "#" : raw($0) })
        return picks.count == 1 ? picks.first : nil
    }

    /// The Custom tile's color well: the targeted button's Custom color
    /// (with All, the first that has one); picking sets every targeted
    /// button.
    private var customColor: Binding<Color> {
        Binding(
            get: {
                targets.lazy.compactMap { ButtonColor.isCustom(raw($0)) ? ButtonColor.color(raw: raw($0)) : nil }.first
                    ?? Color(red: 1, green: 0.55, blue: 0.75)
            },
            set: { color in
                let value = ButtonColor.raw(custom: color)
                targets.forEach { set(value, for: $0) }
            }
        )
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                preview
                if showsStyle {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Button Style")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                        Picker("Button Style", selection: $gloss) {
                            ForEach(ButtonGloss.allCases) { Text($0.label).tag($0) }
                        }
                        .pickerStyle(.segmented)
                        .labelsHidden()
                        .onChange(of: gloss) { colorChanges &+= 1 }
                    }
                }
                Picker("Button", selection: $target) {
                    Text("All").tag(InputController.Button?.none)
                    ForEach(Self.buttons, id: \.self) { button in
                        Text(verbatim: ButtonColorPickerView.name(button)).tag(Optional(button))
                    }
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                LazyVGrid(columns: columns, spacing: 16) {
                    ForEach(ButtonColor.allCases) { tile($0) }
                    customTile
                }
                Text("Tap a button to color just that one, or choose All. Each device keeps its own colors.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding()
        }
        .navigationTitle("Button Colors")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showingPaywall) {
            PaywallView()
        }
    }

    private static func name(_ button: InputController.Button) -> String {
        switch button { case .a: "A"; case .b: "B"; default: "C" }
    }

    private var preview: some View {
        ThemeBackground(theme: theme, deviceID: deviceID, showsAmbientIcon: false)
            .frame(height: 110)
            .overlay {
                HStack(spacing: ButtonPad.gap) {
                    ForEach(Self.buttons, id: \.self) { button in
                        Button {
                            target = target == button ? nil : button
                        } label: {
                            ButtonDisc(tint: ButtonColor.color(raw: raw(button)), gloss: gloss)
                                .frame(width: ButtonPad.buttonSide, height: ButtonPad.buttonSide)
                                .overlay {
                                    Circle()
                                        .strokeBorder(Color.accentColor, lineWidth: 3)
                                        .padding(-6)
                                        .opacity(target == button ? 1 : 0)
                                }
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(Text(verbatim: ButtonColorPickerView.name(button)))
                        .accessibilityValue(ButtonColor.label(raw: raw(button)))
                        .accessibilityAddTraits(target == button ? .isSelected : [])
                    }
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    /// The 12th tile: the system color picker, for any exact color.
    private var customTile: some View {
        let isSelected = selected == "#"
        return VStack(spacing: 6) {
            ThemeBackground(theme: theme, deviceID: deviceID, showsAmbientIcon: false)
                .frame(height: 64)
                .overlay {
                    ZStack {
                        // A rainbow ring says "any color" until one is picked.
                        Circle()
                            .strokeBorder(AngularGradient(colors: [.red, .yellow, .green, .cyan, .blue, .purple, .red], center: .center), lineWidth: 4)
                            .frame(width: 48, height: 48)
                        ColorPicker(selection: customColor, supportsOpacity: false) {
                            Text("Custom")
                        }
                        .labelsHidden()
                        .scaleEffect(1.25)
                        // Premium: a free tap opens the paywall instead.
                        if !purchases.isPremium {
                            Color.clear
                                .contentShape(Rectangle())
                                .onTapGesture { showingPaywall = true }
                                .accessibilityAddTraits(.isButton)
                                .accessibilityLabel(Text("Custom"))
                                .accessibilityHint(Text("Premium"))
                        }
                    }
                }
                .overlay(alignment: .topTrailing) {
                    if !purchases.isPremium {
                        Image(systemName: "lock.fill")
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(.white)
                            .padding(5)
                            .background(.black.opacity(0.55), in: Circle())
                            .padding(6)
                            .allowsHitTesting(false)
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .strokeBorder(
                            isSelected ? Color.accentColor : Color.primary.opacity(0.12),
                            lineWidth: isSelected ? 3 : 1
                        )
                        .allowsHitTesting(false)
                }
            Text("Custom")
                .font(.caption)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private func tile(_ choice: ButtonColor) -> some View {
        let isSelected = selected == choice.rawValue
        let locked = choice != .glass && !purchases.isPremium
        return Button {
            if locked { showingPaywall = true } else { targets.forEach { set(choice.rawValue, for: $0) } }
        } label: {
            VStack(spacing: 6) {
                ThemeBackground(theme: theme, deviceID: deviceID, showsAmbientIcon: false)
                    .frame(height: 64)
                    .overlay {
                        ButtonDisc(tint: choice.color, gloss: gloss)
                            .frame(width: 40, height: 40)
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
                Text(choice.label)
                    .font(.caption)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(choice.label)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityHint(locked ? String(localized: "Premium") : "")
    }
}
