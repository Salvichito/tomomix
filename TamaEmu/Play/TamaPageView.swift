import SwiftUI
import TamaCore

/// One gallery page: a single Tama's LCD + buttons. The overflow menu
/// (pause, settings, delete) lives on the enclosing NavigationStack in
/// TamaGalleryView, not here — a `.toolbar` defined per page would attach to
/// every page the page-style TabView keeps alive for swiping, and right
/// after launch (before the TabView settles on its initial selection) that
/// could show two pages' toolbars — and so two overflow buttons — at once.
/// Tapping the LCD toggles pause; holding it down fast-forwards at 2x for
/// as long as the hold lasts. Both can only ever happen on the page
/// currently on screen, so PlayViewModel's togglePause()/beginFastForward()/
/// endFastForward() are safe to act on its own engine directly.
struct TamaPageView: View {
    let viewModel: PlayViewModel

    @Environment(PurchaseManager.self) private var purchases
    /// This Tama's theme; the screen glows only when it's Ambient (the
    /// gallery draws the matching backdrop, see DeviceThemeBackground).
    @AppStorage private var themeRaw: String?

    init(viewModel: PlayViewModel) {
        self.viewModel = viewModel
        _themeRaw = AppStorage(AppSettings.Keys.theme(for: viewModel.selectedDevice))
    }

    private var ambientBackgroundEnabled: Bool {
        let device = viewModel.selectedDevice
        return AppTheme.stored(themeRaw, for: device)
            .effective(isPremium: purchases.isPremium, device: device) == .ambient
    }
    @State private var showingPaywall = false

    /// Set once a press has been held long enough to count as "hold" rather
    /// than "tap" — nil while no finger is down. Distinguishing the two
    /// needs a delay before committing to fast-forward, since a tap starts
    /// out looking identical to the first moment of a hold.
    @State private var holdTask: Task<Void, Never>?

    /// Set when a hold was long enough to fire but got turned into a
    /// paywall prompt instead of fast-forward (free tier) — endPress()
    /// checks this so releasing the hold doesn't also toggle pause, which
    /// would otherwise happen since isFastForwarding never went true.
    @State private var heldForPaywall = false

    /// How long a press must be held before it counts as "hold" instead of
    /// "tap" — long enough that a normal tap-to-pause never triggers it,
    /// short enough that fast-forward still feels immediate.
    private static let holdThreshold: Duration = .milliseconds(180)

    var body: some View {
        pageContent
            .sheet(isPresented: $showingPaywall) {
                PaywallView()
            }
    }

    /// The screen in its glass rim; with Ambient Background on it also
    /// glows into the blurred backdrop.
    @ViewBuilder
    private var screen: some View {
        LiveLCD(viewModel: viewModel, glow: ambientBackgroundEnabled)
            .shellLogo()
    }

    private var pageContent: some View {
        PlayPageStack {
            ZStack {
                screen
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
            // On the whole stack, not just LCDView — otherwise tapping
            // directly on the "Paused — tap to resume" badge itself (the
            // single most likely place to tap) is swallowed by the badge's
            // own opaque background instead of reaching the gesture below it.
            .contentShape(Rectangle())
            .gesture(
                ScreenPress(
                    onChanged: { if $0.isTapLike { beginPress() } else { holdTask?.cancel() } },
                    onEnded: { endPress(tap: $0.isTapLike) }
                )
            )
            .colorTranslationBubble(viewModel)
        } controls: {
            DeviceNameLabel(device: viewModel.selectedDevice) { viewModel.petStats }

            LinkBadge(isConnectedToy: viewModel.linkPeerName != nil)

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

    /// Finger down. Idempotent — SwiftUI's DragGesture re-fires onChanged
    /// on every touch update, not just the first — so this only schedules
    /// the hold check once per press. Skipped entirely while paused: there's
    /// no running engine for fast-forward to speed up, so a hold there
    /// should behave exactly like a tap (handled by endPress below).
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

    /// Finger up (or the gesture otherwise ends). If the hold timer above
    /// already fired, this was a hold — end fast-forward. A hold that
    /// surfaced the paywall instead (free tier) isn't a tap either, so it
    /// skips the pause toggle too. Otherwise it was a plain tap — toggle
    /// pause, same as before this gesture existed.
    private func endPress(tap: Bool) {
        let wasFastForwarding = viewModel.isFastForwarding
        let wasHeldForPaywall = heldForPaywall
        heldForPaywall = false
        holdTask?.cancel()
        holdTask = nil
        if wasFastForwarding {
            viewModel.endFastForward()
        } else if !wasHeldForPaywall && tap {
            viewModel.togglePauseByHand()
        }
    }
}

/// The P's Pocket Designer: its screen takes the touches, as the Smart's
/// does, so pausing and fast-forward are on the buttons beside the heart.
struct DesignerPageView: View {
    let viewModel: PlayViewModel

    @Environment(PurchaseManager.self) private var purchases
    @AppStorage private var themeRaw: String?
    @State private var showingPaywall = false

    init(viewModel: PlayViewModel) {
        self.viewModel = viewModel
        _themeRaw = AppStorage(AppSettings.Keys.theme(for: viewModel.selectedDevice))
    }

    private var glows: Bool {
        let device = viewModel.selectedDevice
        return AppTheme.stored(themeRaw, for: device)
            .effective(isPremium: purchases.isPremium, device: device) == .ambient
    }

    var body: some View {
        PlayPageStack {
            ZStack {
                LiveLCD(viewModel: viewModel, glow: glows, takesTouches: true)
                    .shellLogo()
                    .overlay(alignment: .topTrailing) {
                        if viewModel.isFastForwarding && !viewModel.isPaused {
                            FastForwardIndicator()
                        }
                    }
                if viewModel.isPaused {
                    PausedBadge()
                } else if viewModel.isLoading {
                    ProgressView()
                        .tint(.white)
                        .padding(10)
                        .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
            }
            .colorTranslationBubble(viewModel)
        } controls: {
            DeviceNameLabel(device: viewModel.selectedDevice) { viewModel.petStats }

            LinkBadge(isConnectedToy: viewModel.linkPeerName != nil)

            ButtonPad(
                onPress: { button in
                    switch button {
                    case .a: viewModel.togglePauseByHand()
                    case .b: viewModel.pressButton(.a)
                    default:
                        if purchases.isPremium { viewModel.beginFastForward() } else { showingPaywall = true }
                    }
                },
                onRelease: { button in
                    switch button {
                    case .a: break
                    case .b: viewModel.releaseButton(.a)
                    default: viewModel.endFastForward()
                    }
                },
                smartPaused: viewModel.isPaused,
                pauseLocked: !viewModel.canTogglePause,
                homeSymbol: "heart.fill"
            )
            .disabled(viewModel.isLoading && !viewModel.isPaused)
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
        .sheet(isPresented: $showingPaywall) {
            PaywallView()
        }
    }
}

private extension View {
    func colorTranslationBubble(_ viewModel: PlayViewModel) -> some View {
        modifier(ColorTranslationBubble(viewModel: viewModel))
    }
}

private struct ColorTranslationBubble: ViewModifier {
    let viewModel: PlayViewModel

    func body(content: Content) -> some View {
        content
            // Floats above the LCD's own frame (overlay, not layout) so it
            // never shifts the title/ButtonPad position while visible.
            .overlay(alignment: .top) {
                if let translatedText = viewModel.translatedText {
                    TranslationBubble(text: translatedText, isError: viewModel.translationIsError) {
                        viewModel.dismissTranslation()
                    }
                    .offset(y: -64)
                    .task(id: viewModel.translationID) {
                        try? await Task.sleep(for: .seconds(5))
                        viewModel.dismissTranslation()
                    }
                    .transition(.scale(scale: 0.85, anchor: .bottom).combined(with: .opacity))
                    .zIndex(1)
                }
            }
            .animation(.spring(response: 0.35, dampingFraction: 0.8), value: viewModel.translatedText)
    }
}

/// The live screen, split out so the per-frame `lcdImage`/`lcdGlowColor`
/// reads re-render only this view. Read inline in the page body, every LCD
/// frame change also re-rendered the A/B/C buttons next to it, and their
/// Liquid Glass visibly flickered from being rebuilt that often.
private struct LiveLCD: View {
    let viewModel: PlayViewModel
    let glow: Bool
    /// The Pocket Designer's.
    var takesTouches = false

    // The glass rim is always on (same as every other Tama); with Ambient
    // the glow sits behind the rim instead of replacing it. The rim lives
    // here, not in the page, so the per-frame glow color never re-renders
    // the page (its glass only takes a number, so it isn't rebuilt).
    var body: some View {
        let aspect = viewModel.selectedDevice.lcdAspect
        let framed = LCDView(image: viewModel.lcdImage, aspect: aspect)
            .overlay {
                if takesTouches {
                    SmartTouchLayer(columns: 4, rows: 3) { viewModel.touch($0) }
                        .allowsHitTesting(!viewModel.isPaused && !viewModel.isLoading)
                }
            }
            .glassScreenFrame(aspect: aspect)
        if glow {
            framed.rimGlow(color: viewModel.lcdGlowColor)
        } else {
            framed
        }
    }
}

/// What a screen press reports: whether the finger has stayed put so far
/// (under 10 pt from where it went down, and never further away), and
/// where it went down.
struct ScreenPressValue {
    var isTapLike: Bool
    var startLocation: CGPoint
}

/// Press, hold and tap on a device's screen, without getting in the way of
/// swiping to the next device.
///
/// It used to be a SwiftUI DragGesture(minimumDistance: 0). Since iOS 18 a
/// SwiftUI drag over a paging TabView takes the touch for itself, even as a
/// simultaneous gesture, so a swipe that started on the screen never turned
/// the page (Android always did). This is a plain UIKit press recognizer
/// that says yes to running alongside the pager's own pan, so the pager
/// gets every swipe and this still sees taps and holds.
struct ScreenPress: UIGestureRecognizerRepresentable {
    var onChanged: (ScreenPressValue) -> Void
    var onEnded: (ScreenPressValue) -> Void

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var start: CGPoint = .zero
        /// Where the finger went down on the phone's screen (window
        /// coordinates). Movement is measured here, not in the page's own
        /// space: while the pager turns, the page slides along under the
        /// finger, so in local terms a swipe barely moves and used to end
        /// as a "tap", pausing or unpausing the Tama it left.
        var windowStart: CGPoint = .zero
        var moved = false
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
    }

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
        let recognizer = UILongPressGestureRecognizer()
        recognizer.minimumPressDuration = 0
        recognizer.allowableMovement = .greatestFiniteMagnitude
        recognizer.cancelsTouchesInView = false
        recognizer.delegate = context.coordinator
        return recognizer
    }

    func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        let c = context.coordinator
        let point = context.converter.localLocation
        let windowPoint = recognizer.location(in: nil)
        switch recognizer.state {
        case .began:
            c.start = point
            c.windowStart = windowPoint
            c.moved = false
            onChanged(ScreenPressValue(isTapLike: true, startLocation: point))
        case .changed:
            if hypot(windowPoint.x - c.windowStart.x, windowPoint.y - c.windowStart.y) > 10 { c.moved = true }
            onChanged(ScreenPressValue(isTapLike: !c.moved, startLocation: c.start))
        case .ended:
            if hypot(windowPoint.x - c.windowStart.x, windowPoint.y - c.windowStart.y) > 10 { c.moved = true }
            onEnded(ScreenPressValue(isTapLike: !c.moved, startLocation: c.start))
        case .cancelled, .failed:
            // The pager took the touch over: that was a swipe, not a tap.
            onEnded(ScreenPressValue(isTapLike: false, startLocation: c.start))
        default:
            break
        }
    }
}

/// The empty part of a play page, behind the screen and the buttons, which
/// keep their own touches. Held in place for half a second it fast-forwards
/// until the finger lifts (Premium, like holding the screen). A quick tap
/// taps the shell of the toys that feel it (Angel, Morino, Umino); a hold
/// never does. Swipes are left to the pager. Tomomix has no fast-forward.
/// Android: emptySpaceTouches in GalleryScreen.kt.
struct EmptySpaceHold: View {
    let gallery: GalleryViewModel
    let device: TamaDevice

    @Environment(PurchaseManager.self) private var purchases
    @State private var showingPaywall = false
    @State private var holdTask: Task<Void, Never>?
    /// Held long enough to count as a hold, whatever came of it.
    @State private var held = false
    @State private var fastForwarding = false

    /// Longer than on the screen, where a finger never rests by accident.
    private static let holdThreshold: Duration = .milliseconds(500)

    var body: some View {
        if device.family != .tomomix {
            Color.clear
                .contentShape(Rectangle())
                .gesture(
                    ScreenPress(
                        onChanged: { if $0.isTapLike { begin() } else { holdTask?.cancel() } },
                        onEnded: { end(tap: $0.isTapLike) }
                    )
                )
                .onDisappear { end(tap: false) }
                .sheet(isPresented: $showingPaywall) {
                    PaywallView()
                }
        }
    }

    private func begin() {
        guard holdTask == nil else { return }
        holdTask = Task {
            try? await Task.sleep(for: Self.holdThreshold)
            guard !Task.isCancelled else { return }
            held = true
            let page = gallery.mirrorablePage(for: device)
            guard page.canHoldToFastForward else { return }
            guard purchases.isPremium else {
                showingPaywall = true
                return
            }
            fastForwarding = true
            page.gamepadFastForward(true)
        }
    }

    private func end(tap: Bool) {
        holdTask?.cancel()
        holdTask = nil
        if fastForwarding {
            gallery.mirrorablePage(for: device).gamepadFastForward(false)
        } else if tap && !held && device.family == .v1 {
            // Does nothing on the toys without a tap sensor.
            gallery.v1ViewModel(for: device).tapSensor()
        }
        fastForwarding = false
        held = false
    }
}

/// The "Paused" square shown over the screen while a Tama is paused.
/// Same look as Tomomix's, shared by every model's page.
struct PausedBadge: View {
    var body: some View {
        VStack(spacing: 6) {
            Image(systemName: "pause.circle.fill").font(.system(size: 34))
            Text("Paused").font(.tomo(.footnote))
        }
        .foregroundStyle(.white)
        .frame(width: 96, height: 96)                    // a square
        .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 14))
        .accessibilityElement(children: .combine)
        .accessibilityHint("Tap to resume")
    }
}

/// Small "»" chip shown in the screen's top-right corner while
/// fast-forwarding. Kept tiny and off-center so the animations stay
/// visible. Shared by every model's page.
struct FastForwardIndicator: View {
    var body: some View {
        Image(systemName: "forward.fill")
            .font(.system(size: 11, weight: .bold))
            .foregroundStyle(.white)
            .padding(.horizontal, 6)
            .padding(.vertical, 4)
            .background(.black.opacity(0.45), in: Capsule())
            .padding(6)
            .allowsHitTesting(false)
            .accessibilityLabel("Fast-forwarding")
    }
}
