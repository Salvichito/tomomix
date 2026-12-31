import SwiftUI
import WatchKit

/// The Tama's screen as big as the watch allows: edge to edge across the
/// full width (the screens are square and the watch is taller than wide,
/// so filling the height would cut off the icons at the left and right
/// edges), with the unlabeled A/B/C row floating over its lower part.
/// Swiping left or right on the screen changes device, like on the phone;
/// so does turning the crown, the way to do it on the Smart, whose screen
/// takes the touches itself.
struct WatchScreenView: View {
    @Environment(WatchLink.self) private var link
    @Environment(\.scenePhase) private var scenePhase
    @State private var crown = 0.0
    /// Where the crown was when this turn began, and whether the turn has
    /// changed device already: one per turn, however long.
    @State private var crownStart = 0.0
    @State private var crownUsed = false

    var body: some View {
        ZStack {
            Color.black
            screen
                .contentShape(Rectangle())
                // Under the A/B/C buttons, which keep their own touches.
                .gesture(
                    DragGesture(minimumDistance: 20)
                        .onEnded { drag in
                            let across = drag.translation.width
                            guard abs(across) > 30, abs(across) > abs(drag.translation.height) * 1.5 else { return }
                            link.swipe(across < 0 ? 1 : -1)
                        }
                )
                .onTapGesture { if link.paused { link.resume() } }
            if link.controls == "smart", link.live, !link.paused {
                SmartPads(touch: link.touch)
            }
            VStack {
                if link.controls == "pix" {
                    HStack(spacing: 4) {
                        WatchIconButton(icon: "hand.raised.fill", label: "Press All 3 Buttons", enabled: link.ready,
                                        hold: { if $0 { link.pressAll() } })
                        WatchIconButton(icon: "camera.fill", label: "Shutter", enabled: link.ready,
                                        hold: link.shutter)
                    }
                }
                Spacer()
                // Mostly in the black strip under the (square) screen, so
                // they hide as little of its bottom icon row as possible.
                switch link.controls {
                case "pix":
                    PixPads(enabled: link.ready, touch: link.touch)
                case "smart":
                    button(1).padding(.bottom, 2)
                default:
                    HStack(spacing: 22) {
                        ForEach(0..<3, id: \.self) { button($0) }
                    }
                    .padding(.bottom, 2)
                }
            }
        }
        .ignoresSafeArea()
        .focusable()
        .focusEffectDisabled()
        .digitalCrownRotation($crown, from: -1000, through: 1000, sensitivity: .low, isContinuous: true,
                              isHapticFeedbackEnabled: false, onIdle: {
            crownStart = crown
            crownUsed = false
        })
        .onChange(of: crown) { _, now in
            // Two notches, so that brushing against it does nothing. More
            // than half the range is the crown wrapping around.
            let turned = now - crownStart
            guard !crownUsed, abs(turned) >= 2, abs(turned) < 1000 else { return }
            crownUsed = true
            link.swipe(turned > 0 ? 1 : -1)
        }
        .toolbar(.hidden, for: .navigationBar)
        // scenePhase can already be .active when the screen first shows
        // (then onChange never fires): found 2026-11-26 when opening the app
        // from the watch's own app list never said hello to the phone.
        .onAppear { if scenePhase != .background { link.hello() } }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { link.hello() } else if phase == .background { link.bye() }
        }
    }

    private func button(_ i: Int) -> some View {
        WatchButton(enabled: link.ready, onPress: { link.press(i) }, onRelease: { link.release(i) })
    }

    private var message: String? {
        if link.switching { return nil }
        if link.live, link.paused { return String(localized: "Paused") }
        if link.live { return link.loading ? (link.name.isEmpty ? String(localized: "Waking your device…") : String(localized: "Waking your \(link.name)…")) : nil }
        if link.unreachable { return String(localized: "Can't reach your iPhone") }
        if link.phoneHasNoTama { return String(localized: "Add a device in Tomomix on your iPhone") }
        return String(localized: "Waking your iPhone…")
    }

    private var screen: some View {
        ZStack {
            if let image = link.image {
                Image(uiImage: image)
                    .resizable()
                    .interpolation(.none)
                    .scaledToFit()
                    .opacity(link.ready ? 1 : 0.35)
            }
            if let message {
                Text(message)
                    .font(.footnote.weight(.semibold))
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .background(.black.opacity(0.6), in: Capsule())
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct WatchButton: View {
    let enabled: Bool
    let onPress: () -> Void
    let onRelease: () -> Void
    @State private var isPressed = false

    var body: some View {
        WatchButtonFace(pressed: isPressed, enabled: enabled)
            .contentShape(Circle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in
                        guard enabled, !isPressed else { return }
                        isPressed = true
                        WKInterfaceDevice.current().play(.click)
                        onPress()
                    }
                    .onEnded { _ in
                        guard isPressed else { return }
                        isPressed = false
                        onRelease()
                    }
            )
    }
}

/// The Smart's screen is four touch pads, one per quarter. The picture is in
/// the middle of the watch's screen, so its quarters are the watch's too.
private struct SmartPads: View {
    let touch: (Int) -> Void
    /// Resets itself when the finger lifts or the touch is taken away.
    @GestureState private var finger: CGPoint?

    var body: some View {
        GeometryReader { area in
            Color.clear
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0).updating($finger) { drag, point, _ in point = drag.location })
                .onChange(of: finger) { _, point in
                    guard let point else { return touch(0) }
                    touch(1 + (point.x < area.size.width / 2 ? 0 : 1) + (point.y < area.size.height / 2 ? 0 : 2))
                }
        }
        .onDisappear { touch(0) }
    }
}

/// The Pix's three touch pads, across the whole width: they follow the
/// finger, so a slide over them is a slide on the toy.
private struct PixPads: View {
    let enabled: Bool
    let touch: (Int) -> Void
    @GestureState private var finger: CGFloat?
    @State private var pad = 0
    @State private var from: CGFloat = 0
    @State private var moved = false

    var body: some View {
        HStack(spacing: 22) {
            ForEach(1..<4, id: \.self) { WatchButtonFace(pressed: pad == $0, enabled: enabled) }
        }
        .padding(.bottom, 2)
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .bottom)
        .overlay {
            GeometryReader { area in
                Color.clear
                    .contentShape(Rectangle())
                    .gesture(DragGesture(minimumDistance: 0).updating($finger) { drag, x, _ in
                        x = drag.location.x / max(1, area.size.width)
                    })
            }
        }
        .onChange(of: finger) { _, x in follow(x) }
        .onDisappear { follow(nil) }
    }

    /// The same rules as ios_pix_touch in the iOS app's Pix core: once the
    /// finger moves, the outer pads reach further in.
    private func follow(_ x: CGFloat?) {
        var next = pad
        if let x {
            if pad == 0 {
                guard enabled else { return }
                next = x < 1 / 3 ? 1 : x < 2 / 3 ? 2 : 3
                from = x
                moved = false
            } else {
                if abs(x - from) > 0.1 { moved = true }
                if moved {
                    if x < 0.44 { next = 1 }
                    else if x > 0.56 { next = 3 }
                    else if (pad == 1 && x > 0.5) || (pad == 3 && x < 0.5) { next = 2 }
                }
            }
        } else {
            next = 0
        }
        guard next != pad else { return }
        pad = next
        touch(next)
    }
}

private struct WatchIconButton: View {
    let icon: String
    let label: LocalizedStringKey
    let enabled: Bool
    let hold: (Bool) -> Void
    @GestureState private var pressing = false
    @State private var held = false

    var body: some View {
        Image(systemName: icon)
            .font(.system(size: 13))
            .frame(width: 42, height: 24)
            .background(held ? Color.white.opacity(0.6) : Color.black.opacity(0.35), in: Capsule())
            .overlay(Capsule().strokeBorder(.white.opacity(0.7), lineWidth: 1.5))
            .opacity(enabled ? 1 : 0.4)
            .padding(.top, 2)
            // Easier to hit than it looks.
            .frame(width: 48, height: 36, alignment: .top)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0).updating($pressing) { _, state, _ in state = true })
            .onChange(of: pressing) { _, down in
                let on = down && enabled
                guard on != held else { return }
                held = on
                if on { WKInterfaceDevice.current().play(.click) }
                hold(on)
            }
            .onDisappear { if held { held = false; hold(false) } }
            .accessibilityElement()
            .accessibilityLabel(label)
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { if enabled { hold(true); hold(false) } }
    }
}

private struct WatchButtonFace: View {
    let pressed: Bool
    let enabled: Bool

    var body: some View {
        Circle()
            .fill(pressed ? Color.white.opacity(0.6) : Color.black.opacity(0.35))
            .overlay(Circle().strokeBorder(.white.opacity(0.7), lineWidth: 1.5))
            .shadow(color: .black.opacity(0.4), radius: 2)
            .frame(width: 34, height: 34)
            .scaleEffect(pressed ? 0.9 : 1)
            .animation(.easeOut(duration: 0.08), value: pressed)
            .opacity(enabled ? 1 : 0.4)
    }
}
