import SwiftUI
import TamaCore

/// Tomomix's page in the gallery: the screen and the A/B/C buttons. The
/// gallery starts and stops it like any other Tama's page, and its ⋯ menu
/// holds Pause and a new star.
struct TomomixPageView: View {
    let model: TomomixViewModel
    /// Same title style as the other Tamas' pages (TamaPageView).
    var ambientBackgroundEnabled = false

    var body: some View {
        // Laid out like the other Tamas' pages (TamaPageView): one block,
        // 16 points apart, centered on the page, with the same screen size
        // and the same glass rim (ScreenSize).
        GeometryReader { geo in
            let side = min(ScreenSize.side, geo.size.width - 32 - 2 * GlassScreenFrame.bezel)
            let corner = side * LCDView.cornerRadiusRatio
            PlayPageStack {
                TomoScreen(model: model)
                    .frame(width: side, height: side)
                    .glassScreenFrame(cornerRadius: corner)
                    .modifier(TomoScreenGlow(cornerRadius: corner + GlassScreenFrame.bezel))
                    .shellLogo()
            } controls: {
                DeviceNameLabel(title: DeviceCatalog.tomomix.title)
                ButtonPad(
                    onPress: { model.press($0) },
                    onRelease: { model.release($0) }
                )
            }
            .padding()
            .frame(width: geo.size.width, height: geo.size.height)
        }
    }
}

/// Hosts the game screen in its own UIKit view, so screenshots and video
/// can draw exactly that square (full corners, nothing around it).
private struct TomoCaptureHost<Content: View>: UIViewControllerRepresentable {
    let model: TomomixViewModel
    let content: Content

    func makeUIViewController(context: Context) -> UIHostingController<Content> {
        let host = UIHostingController(rootView: content)
        host.view.backgroundColor = .clear
        model.captureView = host.view
        return host
    }

    func updateUIViewController(_ host: UIHostingController<Content>, context: Context) {
        host.rootView = content
        model.captureView = host.view
    }
}

/// Sets the framed screen apart from the full-screen sky behind it: a
/// soft, warm halo behind the glass rim. Kept small and faint (it read as
/// smoke when it was big and white, and the closed iPhone Duo's clock
/// strip cut it off with a hard edge).
private struct TomoScreenGlow: ViewModifier {
    let cornerRadius: CGFloat

    func body(content: Content) -> some View {
        content
            .background {
                GeometryReader { geo in
                    let side = min(geo.size.width, geo.size.height)
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .fill(Color(red: 1, green: 0.96, blue: 0.86))
                        .blur(radius: side * 0.06)
                        .opacity(0.45)
                }
                .allowsHitTesting(false)
            }
    }
}

// MARK: - The screen: the room, with 8 icons floating on top (§2)

/// A widget can run with no window or hosting controller. Draw the scene
/// first, then put the sharp icons, text and menus over the valid picture.
/// Only the scene is pixelated in Retro Screen, just like the live page.
private struct TomoStill {
    let date: Date
    let scene: CGImage
    let retro: Bool

    @MainActor static func render(_ model: TomomixViewModel) -> (full: CGImage, home: CGImage)? {
        let defaults = UserDefaults.standard
        let retro = defaults.bool(forKey: TomoRetroScreen.settingKey)
        let paper = defaults.object(forKey: TomoPaperCut.settingKey) as? Bool ?? true
        let scheme = AppSettings.appearanceMode.colorScheme
            ?? (UITraitCollection.current.userInterfaceStyle == .dark ? .dark : .light)
        let date = model.frozenAt ?? Date()
        let side = ScreenSize.side

        func draw<V: View>(_ view: V, pixels: CGFloat) -> CGImage? {
            let scale = pixels / side
            let renderer = ImageRenderer(content: view
                .frame(width: side, height: side)
                .environment(\.displayScale, scale)
                .environment(\.colorScheme, scheme)
                .environment(\.tomoPaper, paper))
            renderer.scale = scale
            // Preserve transparency so an incomplete render can be rejected.
            return renderer.cgImage
        }

        let scene = TomoScene(model: model, side: side, stillDate: date)
            .environment(\.tomoRetro, retro)
        guard let image = draw(scene, pixels: retro ? TomoRetroScreen.pixelsAcross : 512),
              !WidgetSharedState.isScreenOff(image, requireFullFrame: true) else { return nil }
        let still = TomoStill(date: date, scene: image, retro: retro)
        // Reuse the scene, timestamp and Retro Screen treatment for both pictures.
        guard let full = draw(TomoScreen(model: model, still: still), pixels: 512),
              let home = draw(TomoScreen(model: model, still: still, widgetIconsOnly: true), pixels: 512) else { return nil }
        return (full, home)
    }
}

extension TomomixViewModel {
    func widgetImages() -> (full: CGImage, home: CGImage)? { TomoStill.render(self) }
}

/// A still needs one consistent instant, even when iOS has suspended the
/// animation and icon timers on the live screen.
private struct TomoTimeline<Schedule: TimelineSchedule, Content: View>: View {
    let date: Date?
    let schedule: Schedule
    @ViewBuilder let content: (Date) -> Content

    var body: some View {
        if let date {
            content(date)
        } else {
            TimelineView(schedule) { content($0.date) }
        }
    }
}

private extension View {
    /// Accessibility focus needs a live host. ImageRenderer can drop the
    /// entire focused subtree when rendering a view without one.
    @ViewBuilder func tomoFocus(_ binding: AccessibilityFocusState<TomoScreen.Focus?>.Binding?,
                                equals value: TomoScreen.Focus) -> some View {
        if let binding { accessibilityFocused(binding, equals: value) }
        else { self }
    }
}

private struct TomoScreen: View {
    let model: TomomixViewModel
    var still: TomoStill? = nil
    var widgetIconsOnly = false
    @Environment(\.colorScheme) private var scheme

    // UIKit's live blur isn't available to ImageRenderer.
    private func backdrop(_ material: Material) -> AnyShapeStyle {
        guard still != nil else { return AnyShapeStyle(material) }
        let base = scheme == .dark ? Color(white: 0.12) : .white
        return AnyShapeStyle(base.opacity(0.88))
    }

    @AppStorage(TomoRetroScreen.settingKey) private var retro = false
    @AppStorage(TomoPaperCut.settingKey) private var paper = true

    /// Where VoiceOver goes when a panel opens or closes.
    enum Focus: Hashable { case scene, panel, icon(TomomixViewModel.Icon) }
    @AccessibilityFocusState private var focus: Focus?
    /// The icon that opened the panel up now, to go back to.
    @State private var opener: TomomixViewModel.Icon?

    /// Which panel is up (ignoring the choice inside it).
    private static func panelKind(_ screen: TomomixViewModel.Screen) -> TomomixViewModel.Icon? {
        switch screen {
        case .main: nil
        case .food: .food
        case .lights: .light
        case .status: .status
        case .game: .game
        case .newStar: .star
        case .album: .album
        }
    }

    /// A VoiceOver double-tap on the room: catch the star, help it hatch,
    /// or what a plain tap does (skip, close, a new star at the end).
    private func voiceOverTap() {
        if model.waitingForStar { model.catchPassingStar(); return }
        if model.brain.phase == .star, !model.paused, model.tapStar() { return }
        model.tapScreen()
    }

    var body: some View {
        if still != nil {
            screen(side: ScreenSize.side)
        } else {
            liveScreen
        }
    }

    private var liveScreen: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            // Hosted in its own UIKit view so screenshots and video can draw
            // just this square, without the rounded corners cut below.
            TomoCaptureHost(model: model, content: screen(side: side))
                .frame(width: side, height: side)
                .clipShape(RoundedRectangle(cornerRadius: side * LCDView.cornerRadiusRatio, style: .continuous))
        }
        .onChange(of: Self.panelKind(model.screen)) { old, new in
            if let new {
                opener = new
                if new != .game { focus = .panel }
            } else if model.foodMenuReturning {
                // Eating: the food menu comes back by itself; stay put.
            } else if let back = opener ?? old {
                focus = .icon(back)
                opener = nil
            }
        }
        .onChange(of: model.waitingForStar) { _, waiting in
            if waiting {
                model.announce(String(localized: "a11y.star.cue", defaultValue: "Shooting stars are flying by. Double-tap the screen to catch one."))
                focus = .scene
            }
        }
    }

    private func screen(side: CGFloat) -> some View {
        ZStack {
            // The room and the tomomix: what the retro screen turns into
            // big pixels. The icons and menus stay sharp on top.
            if let still {
                Image(decorative: still.scene, scale: 1)
                    .resizable()
                    .interpolation(.none)
                    .frame(width: side, height: side)
                    .lcdScreenEffect(rows: TomoRetroScreen.pixelsAcross, enabled: still.retro)
            } else {
                TomoScene(model: model, side: side)
                    // Tap anywhere on the screen to skip or dismiss (§2),
                    // catch a shooting star, or poke the tomomix. The
                    // icons, menu items and game sides keep their own taps.
                    // (Inside the retro layer, as before, so taps still land.)
                    .contentShape(Rectangle())
                    .onTapGesture(coordinateSpace: .local) { tap(at: $0, side: side) }
                    .environment(\.tomoPaper, paper)
                    .modifier(TomoRetroScreen(enabled: retro, side: side))
                    // VoiceOver: the room is one element that describes the
                    // tomomix; a double-tap does what a tap on the screen does.
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(model.displayName)
                    .accessibilityValue(model.accessibilityDescription)
                    .accessibilityAction { voiceOverTap() }
                    .accessibilityAction(named: String(localized: "a11y.action.pet", defaultValue: "Pet")) {
                        if model.brain.phase == .alive, model.tapPet() { return }
                        model.tapScreen()
                    }
                    .accessibilityFocused($focus, equals: .scene)
            }
            // Retro Screen: the sky's and the farewell's words stay sharp on
            // top of the big pixels (the scene leaves them out there).
            if still?.retro ?? retro {
                TomoSceneWords(model: model, side: side, stillDate: still?.date)
                    .allowsHitTesting(false)
            }
            // Twice a second, so a stuck player's needed icon can blink.
            TomoTimeline(date: still?.date, schedule: .periodic(from: .now, by: 0.5)) { now in
                ZStack {
                    if widgetIconsOnly {
                        // A suggested action can blink in the app without being selected.
                        if let icon = model.cursor, icon != .attention {
                            TomoIcon(icon: icon, lit: true, onDark: iconsOnDark(top: true))
                                .widgetIndicator(side: side, attention: false)
                        }
                        if model.brain.attention {
                            TomoIcon(icon: .attention, lit: true, onDark: iconsOnDark(top: false))
                                .widgetIndicator(side: side, attention: true)
                        }
                    } else {
                        VStack(spacing: 0) {
                            iconRow([.food, .light, .game, .medicine, .star], top: true, side: side, now: now)
                            Spacer(minLength: 0)
                            iconRow([.clean, .status, .discipline, .album, .attention], top: false, side: side, now: now)
                        }
                    }
                    // Captions and hints: on the floor in front of the tomomix,
                    // just above the bottom icons, so they never cover it.
                    // Not while a panel is up: both at once can't be read.
                    if !model.panelUp, let text = model.caption ?? model.needHint {
                        Text(text)
                            .font(.tomo(.footnote))
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                            .minimumScaleFactor(0.75)
                            .padding(.horizontal, 10).padding(.vertical, 4)
                            .background(backdrop(.thinMaterial), in: Capsule())
                            .frame(maxWidth: side * 0.9)
                            .position(x: side / 2, y: side * 0.785)
                            .allowsHitTesting(false)
                    }
                }
            }
            .opacity(model.waitingForStar ? 0 : 1)
            .accessibilityHidden(model.waitingForStar)
            // Fade the icons out as the view tilts up to the sky, and back in.
            .animation(.easeInOut(duration: 0.5), value: model.waitingForStar)
            .allowsHitTesting(!model.waitingForStar)
            if case .game(let game) = model.screen {
                TomoGameArrows(game: game, side: side, onSide: { model.tapGameSide(right: $0) })
                    .environment(\.tomoPaper, paper)
            } else if case .album(let page) = model.screen {
                TomoAlbumView(entries: model.albumEntries, missing: model.albumMissing, page: page, onPage: { model.turnAlbum(to: $0) },
                              onRemove: { model.removeFromAlbum($0) })
                    .environment(\.tomoPaper, paper)
                    .frame(width: side * 0.92, height: side * 0.66)
                    .background(backdrop(.regularMaterial), in: RoundedRectangle(cornerRadius: 20))
                    .clipShape(RoundedRectangle(cornerRadius: 20))
            } else if model.screen != .main {
                overlay
                    .environment(\.tomoPaper, paper)
                    .frame(width: side * 0.8, height: side * 0.56)
                    .background(backdrop(.regularMaterial), in: RoundedRectangle(cornerRadius: 20))
                    .clipShape(RoundedRectangle(cornerRadius: 20))
                    .accessibilityElement(children: .contain)
                    .tomoFocus(still == nil ? $focus : nil, equals: .panel)
                    .accessibilityAction(.escape) { model.closePanel() }
            }
            if let prompt = model.prompt {
                // A text field needs a keyboard and can't be edited on a widget.
                if still != nil {
                    Text(prompt == .playerName ? String(localized: "Your name?") : String(localized: "Name your baby"))
                        .font(.tomo(.headline))
                        .foregroundStyle(TomoColors.panelInk)
                        .padding()
                        .background(backdrop(.regularMaterial), in: RoundedRectangle(cornerRadius: 20))
                        .offset(y: side * (prompt == .playerName ? 0.1 : -0.14))
                } else {
                    TomoNamePrompt(prompt: prompt) { name in
                        withAnimation(.easeInOut(duration: 0.4)) {
                            if prompt == .playerName { model.answerPlayerName(name) } else { model.answerPetName(name) }
                        }
                    }
                    .frame(width: side * 0.84)
                    // Your name: below the star waiting at the top. Its
                    // name: above the baby, so you see who you're naming.
                    .offset(y: side * (prompt == .playerName ? 0.1 : -0.14))
                    .transition(.opacity)
                }
            }
            if let page = model.welcomePage {
                TomoWelcomeCard(page: page, name: model.welcomeName)
                    .frame(width: side * 0.84, height: side * 0.56)
                    .background(backdrop(.regularMaterial), in: RoundedRectangle(cornerRadius: 20))
                    .clipShape(RoundedRectangle(cornerRadius: 20))
                    .contentShape(Rectangle())
                    .onTapGesture { model.nextWelcomePage() }
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.8), value: model.prompt)
        .animation(.easeInOut(duration: 0.3), value: model.welcomePage)
        .frame(width: side, height: side)
        // Any text without its own font is Tomomix lettering too.
        .fontDesign(.rounded)
        .fontWeight(.heavy)
    }

    private func tap(at location: CGPoint, side: CGFloat) {
        if model.paused { model.tapScreen(); return }
        let t = (model.frozenAt ?? Date()).timeIntervalSinceReferenceDate
        if model.waitingForStar {
            // Anywhere on the screen catches the star flying by.
            model.catchPassingStar()
            return
        }
        // The fallen star pulsing: a tap makes it glow and takes a second
        // off its countdown (anywhere on the screen, like catching it).
        if model.brain.phase == .star, model.tapStar() { return }
        // A poop pile first (it's drawn in front of the tomomix), then the tomomix.
        if model.brain.phase == .alive,
           let spot = PoopPile.pile(at: location, piles: model.brain.piles(outdoors: model.outdoors), screen: side),
           model.tapPoop(spot) { return }
        let pet = TomoScene.petFrame(brain: model.brain, at: t, side: side, outdoors: model.outdoors, grumpyStep: model.grumpyStep)
        if pet.contains(location), model.tapPet(awayRight: location.x < pet.midX) { return }
        model.tapScreen()
    }

    /// Light icons over anything dark: the night of the birth and ending,
    /// the room with the light off, and outdoors the night sky behind the
    /// top row (the bottom row is on the grass).
    private func iconsOnDark(top: Bool) -> Bool {
        let brain = model.brain
        if brain.phase != .alive || !brain.lightsOn { return true }
        return model.outdoors && top
            && TomoRoom.timeOfDay(model.simTime(at: Date()), lightsOn: true) == .night
    }

    private func iconRow(_ icons: [TomomixViewModel.Icon], top: Bool, side: CGFloat, now: Date) -> some View {
        let onDark = iconsOnDark(top: top)
        // Stuck on a call: the icon that fixes it blinks.
        let blink = Int(now.timeIntervalSinceReferenceDate * 2) % 2 == 0 ? model.suggestedIcon : nil
        return HStack {
            ForEach(icons, id: \.self) { icon in
                TomoIcon(icon: icon, lit: isLit(icon) || icon == blink, onDark: onDark,
                         available: icon != .star || model.canCatchNewStar)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .contentShape(Rectangle())
                    .onTapGesture { model.tapIcon(icon) }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(icon.hintName)
                    .accessibilityAddTraits(icon == .attention ? [] : .isButton)
                    .accessibilityAddTraits(isLit(icon) ? .isSelected : [])
                    .accessibilityValue(iconValue(icon))
                    .accessibilityAction { if icon != .attention { model.tapIcon(icon) } }
                    .tomoFocus(still == nil ? $focus : nil, equals: .icon(icon))
            }
        }
        .frame(height: side * 0.16)
        .padding(.horizontal, side * 0.04)
    }

    private func iconValue(_ icon: TomomixViewModel.Icon) -> String {
        if icon == .attention {
            return model.brain.attention ? String(localized: "a11y.attention.on", defaultValue: "Calling for you") : ""
        }
        if icon == .star && !model.canCatchNewStar { return String(localized: "a11y.unavailable", defaultValue: "Not available yet") }
        if icon == model.suggestedIcon { return String(localized: "a11y.suggested", defaultValue: "Needed now") }
        return ""
    }

    private func isLit(_ icon: TomomixViewModel.Icon) -> Bool {
        icon == .attention ? model.brain.attention : model.cursor == icon
    }

    @ViewBuilder
    private var overlay: some View {
        switch model.screen {
        case .main:
            EmptyView()
        case .food(let choice):
            TomoChoiceMenu(
                options: [("fork.knife", String(localized: "Meal"), "tomo-meal-1"), ("birthday.cake", String(localized: "Snack"), "tomo-snack-1")],
                selected: choice,
                onTap: { model.tapFood(snack: $0 == 1) }
            )
        case .lights(let choice):
            TomoChoiceMenu(
                options: [("lightbulb.fill", String(localized: "tomomix.light.on", defaultValue: "On"), "tomo-light-on"), ("lightbulb", String(localized: "tomomix.light.off", defaultValue: "Off"), "tomo-light-off")],
                selected: choice,
                onTap: { model.tapLights(on: $0 == 0) }
            )
        case .status:
            TomoStatusView(brain: model.brain, name: model.petName ?? "")
        case .game, .album:
            EmptyView()                       // played in the room (TomoGameArrows); the album has its own card
        case .newStar(let choice):
            VStack(spacing: 4) {
                Text("Catch a new star?")
                    .font(.tomo(.headline))
                // What happens, in the panel itself rather than a caption behind it.
                Text(model.newStarText)
                    .font(.tomo(.caption))
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.7)
                    .padding(.horizontal, 14)
                TomoChoiceMenu(
                    options: [("checkmark", String(localized: "Yes"), nil), ("xmark", String(localized: "No"), nil)],
                    selected: choice,
                    onTap: { model.tapNewStarAnswer(yes: $0 == 0) },
                    tints: [TomoColors.green, TomoColors.red]
                )
            }
            .foregroundStyle(TomoColors.panelInk)
        }
    }
}

/// The welcome after naming a first tomomix: three short pages on its care.
private struct TomoWelcomeCard: View {
    let page: Int
    let name: String
    @Environment(\.colorScheme) private var scheme

    private static let ink = TomoColors.panelInk

    var body: some View {
        let (icons, text): ([TomomixViewModel.Icon], String) = switch page {
        case 0: ([.food, .game], String(localized: "Feed \(name) and play together to fill the hearts."))
        case 1: ([.clean, .medicine], String(localized: "Clean up the poop, and give medicine when \(name) is sick."))
        default: ([.light, .attention], String(localized: "Turn off the light at bedtime. When this icon lights up, \(name) needs you."))
        }
        VStack(spacing: 12) {
            HStack(spacing: 22) {
                ForEach(icons, id: \.self) { TomoIcon(icon: $0, lit: true, onDark: scheme == .dark) }
            }
            Text(text)
                .font(.tomo(.subheadline))
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 6) {
                ForEach(0..<TomomixViewModel.welcomePages, id: \.self) { i in
                    Circle().fill(Self.ink.opacity(i == page ? 0.8 : 0.2)).frame(width: 6, height: 6)
                }
            }
            Text(page + 1 < TomomixViewModel.welcomePages ? String(localized: "Tap to continue") : String(localized: "Tap to start"))
                .font(.tomo(.caption))
                .opacity(0.6)
        }
        .padding(18)
        .foregroundStyle(Self.ink)
    }
}

private struct TomoIcon: View {
    let icon: TomomixViewModel.Icon
    let lit: Bool
    /// Over the night sky or a dark room, the icons turn light.
    let onDark: Bool
    /// Fainter still when it can't be used yet (the new star, before it's grown up).
    var available = true

    /// The ink color of the room drawing.
    private static let ink = Color(red: 0x1D / 255, green: 0x17 / 255, blue: 0x3C / 255)

    var body: some View {
        let color = onDark ? Color.white : Self.ink
        Group {
            // Your drawing (`tomo-icon-*`, one color, tinted here), or a stand-in.
            if let art = TomoArt.item(artName) {
                Image(art).renderingMode(.template).resizable().scaledToFit()
                    .frame(width: 30, height: 30)
            } else {
                Image(systemName: symbol).font(.system(size: 22, weight: .semibold))
            }
        }
        .foregroundStyle(color.opacity(lit ? 1 : available ? 0.28 : 0.12))
    }

    private var artName: String {
        switch icon {
        case .food: return "tomo-icon-food"
        case .light: return "tomo-icon-light"
        case .game: return "tomo-icon-game"
        case .medicine: return "tomo-icon-medicine"
        case .clean: return "tomo-icon-clean"
        case .status: return "tomo-icon-status"
        case .discipline: return "tomo-icon-discipline"
        case .attention: return "tomo-icon-attention"
        case .star: return "tomo-icon-star"
        case .album: return "T7IconMemory"           // the Tama-Go / Friends book
        }
    }

    private var symbol: String {
        switch icon {
        case .food: return "fork.knife"
        case .light: return "lightbulb.fill"
        case .game: return "gamecontroller.fill"
        case .medicine: return "cross.case.fill"
        case .clean: return "shower.fill"
        case .status: return "chart.bar.fill"
        case .discipline: return "hand.raised.fill"
        case .attention: return "exclamationmark.bubble.fill"
        case .star: return "star.fill"
        case .album: return "book.fill"
        }
    }
}

// MARK: - The scene (TomomixAnimation.swift draws it)

/// The birth and ending scenes' words alone, for Retro Screen to draw above
/// its big pixels. Same clock as TomoScene, so they move in step.
private struct TomoSceneWords: View {
    let model: TomomixViewModel
    let side: CGFloat
    var stillDate: Date? = nil

    var body: some View {
        TomoTimeline(date: stillDate, schedule: .animation(minimumInterval: 1.0 / 30, paused: model.paused || !model.isRunning)) { date in
            let now = model.frozenAt ?? date
            let brain = model.brain
            ZStack {
                switch brain.phase {
                case .star:
                    TomoBirthScene.words(now: now, waiting: model.waitingForStar,
                                         caught: model.caughtStar, panStart: model.skyPanAt,
                                         countdown: model.starCountdown(at: now))
                case .departed:
                    TomoEndingScene.words(name: model.petName ?? "", ageYears: brain.ageYears, now: now,
                                          hintUntil: model.endingHintUntil,
                                          transition: model.activeMoment(at: now).map { $0.progress(at: now) },
                                          size: CGSize(width: side, height: side))
                case .alive:
                    EmptyView()
                }
            }
            .frame(width: side, height: side)
        }
    }
}

private struct TomoScene: View {
    let model: TomomixViewModel
    let side: CGFloat
    var stillDate: Date? = nil

    /// Where the tomomix lives inside the room drawing (596 x 596): it
    /// stands with its feet in the middle of the rug (y = 415) and walks
    /// around on it. Fractions of the square's side.
    /// Outdoors (`tomo-outdoors`, same 596 square) it stands in the middle
    /// of the meadow, whose top edge is at y = 338.
    private struct Floor {
        let feet: CGFloat
        let center: CGFloat
        static let indoors = Floor(feet: 415.0 / 596, center: 306.0 / 596)
        static let outdoors = Floor(feet: 428.0 / 596, center: 298.0 / 596)
        /// The outdoors drawing is made to line up with the room, so the
        /// tomomix stands in the same place in both.
        static func at(outdoors: Bool) -> Floor { .indoors }
        /// The stage keeps the size it had in the prototype: 80% of the
        /// width, 64% of the height (the character is 86% of that).
        static let width: CGFloat = 0.8
        static let height: CGFloat = 0.64
    }

    var body: some View {
        // Redraws up to 30 times a second, only while this screen is shown.
        TomoTimeline(date: stillDate, schedule: .animation(minimumInterval: 1.0 / 30, paused: model.paused || !model.isRunning)) { date in
            // Paused: draw the frozen instant, so nothing moves (§16).
            let now = model.frozenAt ?? date
            let brain = model.brain
            let moment = model.activeMoment(at: now)
            ZStack {
                switch brain.phase {
                case .star:
                    TomoBirthScene(
                        bornAt: brain.birthTime,
                        simNow: model.simTime(at: now),
                        now: now,
                        intro: moment?.isBirthIntro == true ? moment : nil,
                        waiting: model.waitingForStar,
                        caught: model.caughtStar,
                        caughtAt: model.caughtAt,
                        parting: model.parting,
                        panStart: model.skyPanAt,
                        tapAt: model.starTapAt,
                        sinceLanding: brain.sinceLanding(at: model.simTime(at: now)),
                        wait: brain.starWait
                    )
                case .departed:
                    TomoEndingScene(
                        character: brain.character,
                        name: model.petName ?? "",
                        ageYears: brain.ageYears,
                        now: now,
                        hintUntil: model.endingHintUntil,
                        transition: moment.map { $0.progress(at: now) }
                    )
                case .alive:
                    TomoRoom(simNow: model.simTime(at: now), lightsOn: brain.lightsOn, asleep: brain.asleep,
                             outdoors: model.outdoors, plantDown: brain.misbehaving)
                    stage(brain: brain, moment: moment, now: now)
                    if !brain.lightsOn && !model.outdoors {
                        Color(red: 0x1D / 255, green: 0x17 / 255, blue: 0x3C / 255).opacity(brain.asleep ? 0.7 : 0.55)
                    }
                    // Born or evolving: the white of the burst, edge to edge.
                    if let m = moment, m.whiteout(at: now) > 0 {
                        Color.white.opacity(m.whiteout(at: now)).allowsHitTesting(false)
                    }
                }
                if model.paused {
                    PausedBadge()
                }
            }
            .frame(width: side, height: side)
        }
    }

    /// Roughly where the tomomix's body is at time `t`, for poking it:
    /// a little bigger than the drawing so it's easy to hit.
    static func petFrame(brain: TomoBrain, at t: TimeInterval, side: CGFloat, outdoors: Bool, grumpyStep: Int = 0) -> CGRect {
        let floor = Floor.at(outdoors: outdoors)
        let size = side * Floor.height * 0.86
        // Sick, it stands still in the middle; misbehaving, where it has
        // stomped off to (see TomoStage.liveLook).
        let walk = brain.sick ? (x: 0.0, depth: 0)
            : brain.misbehaving && !brain.asleep ? (x: CGFloat(grumpyStep) * 0.06, depth: 0) : {
            let w = TomoStage.wander(at: t * (brain.isOld ? 0.7 : 1), slow: false, jumpChance: 0)
            return (x: w.x, depth: w.depth)
        }()
        let x = side * floor.center + walk.x * side * Floor.width
        let feet = side * floor.feet + CGFloat(walk.depth) * size * 0.035
        let body = size * brain.character.placeholderScale + size * 0.12
        return CGRect(x: x - body * 0.6, y: feet - body, width: body * 1.2, height: body + size * 0.06)
    }

    private func stage(brain: TomoBrain, moment: TomoMoment?, now: Date) -> some View {
        let floor = Floor.at(outdoors: model.outdoors)
        let h = side * Floor.height
        // The sprite fills 86% of the stage's height and its feet sit at
        // y = 442 of its 512 artboard; line those feet up with the rug.
        let size = h * 0.86
        let bottom = side * floor.feet + size * (1 - TomoArtboard.baseline)
        var game: TomomixViewModel.GameState?
        if case .game(let g) = model.screen { game = g }
        return TomoStage(brain: brain, moment: moment, now: now, caption: nil,   // drawn by the screen, below the tomomix
                         outdoors: model.outdoors, flings: model.flings, game: game,
                         grumpyStep: model.grumpyStep)
            .frame(width: side * Floor.width, height: h)
            .position(x: side * floor.center, y: bottom - h / 2)
    }
}

// MARK: - Name questions (§3)

private struct TomoNamePrompt: View {
    let prompt: TomomixViewModel.Prompt
    let onAnswer: (String?) -> Void
    @State private var text = ""
    @FocusState private var focused: Bool

    var body: some View {
        VStack(spacing: 12) {
            Text(prompt == .playerName ? String(localized: "Your name?") : String(localized: "Name your baby"))
                .font(.tomo(.headline))
            TextField(prompt == .playerName ? String(localized: "Your name") : String(localized: "Its name"), text: $text)
                .textFieldStyle(.roundedBorder)
                .multilineTextAlignment(.center)
                .textInputAutocapitalization(.words)
                .autocorrectionDisabled()
                .submitLabel(.done)
                .focused($focused)
                .onSubmit { if !trimmed.isEmpty { onAnswer(trimmed) } }
                .onChange(of: text) { _, new in
                    if new.count > TomomixViewModel.maxNameLength { text = String(new.prefix(TomomixViewModel.maxNameLength)) }
                }
            HStack(spacing: 10) {
                Button("Skip") { onAnswer(nil) }
                    .buttonStyle(.bordered)
                Button("OK") { onAnswer(trimmed) }
                    .buttonStyle(.borderedProminent)
                    .disabled(trimmed.isEmpty)
            }
            .font(.tomo(.footnote))
        }
        .padding(16)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
        .onAppear { focused = true }
    }

    private var trimmed: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
}

// MARK: - Menus

/// The color code the tomomix screens share (status meters: full → empty).
enum TomoColors {
    /// Text and one-color art on the tomomix's panels (menus, album, welcome):
    /// the room's dark ink on a light panel, near-white on a dark one, so they
    /// always read against `.regularMaterial` in either appearance.
    static let panelInk = Color(UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 0xF1 / 255, green: 0xEE / 255, blue: 0xFF / 255, alpha: 1)
        : UIColor(red: 0x1D / 255, green: 0x17 / 255, blue: 0x3C / 255, alpha: 1) })
    static let green = Color(red: 0x7B / 255, green: 0xC1 / 255, blue: 0x88 / 255)
    static let red = Color(red: 0xEC / 255, green: 0x46 / 255, blue: 0x46 / 255)
}

private struct TomoChoiceMenu: View {
    /// With `art` drawn, the choice is just the drawing, no words.
    let options: [(symbol: String, label: String, art: String?)]
    let selected: Int
    let onTap: (Int) -> Void
    /// Big colored symbols, paper cut (Yes green, No red), instead of
    /// the plain ink ones.
    var tints: [Color?] = []

    var body: some View {
        HStack(spacing: 18) {
            ForEach(options.indices, id: \.self) { i in
                // Each option says its own word under it, below the
                // selection ring so the ring never runs through the word.
                VStack(spacing: 10) {
                    ZStack {
                        // The chosen one sits in your scribbled circle (`tomo-selection`).
                        if i == selected {
                            if let art = TomoArt.item("tomo-selection") {
                                Image(art).resizable().scaledToFit().frame(width: 100, height: 100)
                            } else {
                                RoundedRectangle(cornerRadius: 14).fill(Color.accentColor.opacity(0.2))
                                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(Color.accentColor, lineWidth: 2))
                            }
                        }
                        if let art = options[i].art.flatMap({ TomoArt.item($0) }) {
                            // Full-color drawings (food) as they are; one-color
                            // ones (the light) in the ink color.
                            Image(art).resizable().scaledToFit()
                                .foregroundStyle(TomoColors.panelInk)
                                .frame(width: 62, height: 62)
                        } else if let tint = tints.indices.contains(i) ? tints[i] : nil {
                            Image(systemName: options[i].symbol)
                                .font(.system(size: 40, weight: .black))
                                .foregroundStyle(tint)
                                .modifier(TomoPaperCut(edge: 2.5))
                        } else {
                            Image(systemName: options[i].symbol).font(.system(size: 30))
                        }
                    }
                    .frame(width: 84, height: 84)
                    Text(options[i].label)
                        .font(.tomo(.footnote))
                        .foregroundStyle(TomoColors.panelInk)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(options[i].label)
                .accessibilityAddTraits(i == selected ? [.isButton, .isSelected] : .isButton)
                .accessibilityAction { onTap(i) }
                .frame(width: 96)
                .contentShape(Rectangle())
                .onTapGesture { onTap(i) }
            }
        }
    }
}

/// §15: everything on one screen, three meters with 5 levels each.
private struct TomoStatusView: View {
    let brain: TomoBrain
    let name: String

    /// Tomomix colors: full → empty.
    private static let green = TomoColors.green
    private static let yellow = Color(red: 0xFF / 255, green: 0xEA / 255, blue: 0x60 / 255)
    private static let orange = Color(red: 0xFF / 255, green: 0xA3 / 255, blue: 0x22 / 255)
    private static let red = TomoColors.red
    private static let blue = Color(red: 0x59 / 255, green: 0x89 / 255, blue: 0xA3 / 255)

    var body: some View {
        // Sized from the card itself (80% of the game screen wide), so it
        // keeps the mockup's proportions on every phone.
        GeometryReader { geo in
            let side = geo.size.width / 0.8
            VStack(spacing: 0) {
                Spacer(minLength: 0)
                if !name.isEmpty {
                    Text(name)
                        .font(.system(size: side * 0.085, weight: .heavy, design: .rounded))
                        .lineLimit(1).minimumScaleFactor(0.5)
                        .padding(.horizontal, side * 0.04)
                }
                Spacer(minLength: 0)
                VStack(spacing: side * 0.022) {
                    meter("tomo-meter-hunger", "fork.knife", String(localized: "Hunger"), brain.hunger, of: TomoRules.maxLevel,
                          color: Self.stepColor, side: side)
                    meter("tomo-meter-happy", "heart.fill", String(localized: "Happiness"), brain.happiness, of: TomoRules.maxLevel,
                          color: Self.stepColor, side: side)
                    meter("tomo-meter-discipline", "brain.head.profile", String(localized: "Discipline"), brain.discipline / TomoRules.disciplineStep,
                          of: 100 / TomoRules.disciplineStep, color: { _ in Self.blue }, side: side)
                }
                .padding(.horizontal, side * 0.06)
                Spacer(minLength: 0)
                Text("\(weightText), \(brain.ageYears == 1 ? String(localized: "1 year old") : String(localized: "\(brain.ageYears) years old"))")
                    .font(.tomo(.callout))
                    .lineLimit(1).minimumScaleFactor(0.7)
                Spacer(minLength: 0)
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
    }

    /// Hunger and happiness: each step keeps its own color, red → orange →
    /// yellow → green from the left, so a fuller bar reaches further into green.
    private static func stepColor(_ step: Int) -> Color {
        switch step {
        case 0: return red
        case 1: return orange
        case 2: return yellow
        default: return green
        }
    }

    /// In the phone's own unit (kg, or lb where that's used).
    private var weightText: String {
        Measurement(value: Double(brain.weight), unit: UnitMass.kilograms)
            .formatted(.measurement(width: .abbreviated, usage: .personWeight,
                                    numberFormatStyle: .number.precision(.fractionLength(0))))
    }

    private func meter(_ art: String, _ symbol: String, _ name: String, _ level: Int, of segments: Int, color: @escaping (Int) -> Color, side: CGFloat) -> some View {
        HStack(spacing: side * 0.03) {
            Group {
                if let icon = TomoArt.item(art) {
                    // One color, following the text: dark in light mode, light in dark mode.
                    Image(icon).renderingMode(.template).resizable().scaledToFit()
                        .foregroundStyle(.primary)
                } else {
                    Image(systemName: symbol)
                }
            }
            .frame(width: side * 0.07, height: side * 0.07)
            // Drawn bigger than the space it takes, so nothing else moves.
            .scaleEffect(1.6)
            HStack(spacing: segments > 5 ? side * 0.008 : side * 0.013) {
                ForEach(0..<segments, id: \.self) { i in
                    RoundedRectangle(cornerRadius: side * 0.01)
                        .fill(i < level ? color(i) : Color.secondary.opacity(0.2))
                        .frame(height: side * 0.043)
                }
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(name)
        .accessibilityValue(String(localized: "a11y.meter.value", defaultValue: "\(level) of \(segments)"))
    }
}

/// §6 Follow Me: the two directions, lit while shown or pressed.
/// Follow Me (§6), played right in the room (or outdoors): the tomomix
/// itself shows the directions, and the two arrows (`tomo-arrow`, drawn
/// pointing left, mirrored for right) sit at the sides. Each half of the
/// screen between the icon rows is a big tap target for its arrow.
private struct TomoGameArrows: View {
    let game: TomomixViewModel.GameState
    let side: CGFloat
    let onSide: (Bool) -> Void

    var body: some View {
        ZStack {
            HStack(spacing: 0) {
                half(right: false)
                half(right: true)
            }
        }
        .frame(width: side, height: side)
        .accessibilityElement(children: .contain)
    }

    private func half(right: Bool) -> some View {
        let lit = game.lit == right
        let arrow = side * 0.17
        return ZStack {
            Color.clear
            Group {
                if let art = TomoArt.item("tomo-arrow") {
                    Image(art).resizable().scaledToFit()
                } else {
                    Image(systemName: "arrowshape.left.fill").resizable().scaledToFit()
                }
            }
            .frame(width: arrow, height: arrow)
            // Paper Cut: just the shadow; the arrow has its own white edge.
            .modifier(TomoPaperCut(edge: arrow * 0.04, outline: false))
            .scaleEffect(x: (right ? -1 : 1) * (lit ? 1.18 : 1), y: lit ? 1.18 : 1)
            .opacity(lit ? 1 : 0.6)
            .frame(maxWidth: .infinity, alignment: right ? .trailing : .leading)
            .padding(.horizontal, side * 0.1)
        }
        .frame(maxWidth: .infinity)
        .frame(height: side * 0.66)
        .contentShape(Rectangle())
        .onTapGesture { onSide(right) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(TomomixViewModel.sideName(right: right))
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { onSide(right) }
    }
}

extension Font {
    /// Tomomix's own lettering: SF Pro Rounded, Heavy, at a text style's size.
    static func tomo(_ style: Font.TextStyle) -> Font {
        .system(style, design: .rounded, weight: .heavy)
    }
}
