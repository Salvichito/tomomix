import SwiftUI
import TamaCore

/// Lets the player drag Tamas into a new gallery order. A plain List's
/// move handles only show up once edit mode is active, and there's nothing
/// else to edit here, so edit mode is just forced on for this sheet's
/// lifetime rather than exposed as a separate toggle.
struct ReorderTamasView: View {
    let gallery: GalleryViewModel

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                ForEach(gallery.ownedDevices) { device in
                    Text(device.title)
                }
                .onMove { gallery.moveDevices(fromOffsets: $0, toOffset: $1) }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("Rearrange Devices")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }
}

// MARK: - Device switcher (5 or more devices)

/// From this many devices, the page dots get a grid button that opens
/// `DeviceSwitcherView`: swiping through that many pages one by one gets
/// tedious. Android's GalleryScreen uses the same number.
let deviceSwitcherThreshold = 5

/// The gallery's page dots, drawn by hand (in place of the system's) once
/// there are enough devices for the switcher, so the grid button can sit
/// right after them. Same colors as the system dots (`pageDotCurrent` /
/// `pageDotOther`).
struct PageDotsWithSwitcher: View {
    let devices: [TamaDevice]
    /// Synced pets that need a ROM here (faded pages after the others):
    /// hollow dots.
    var missingIDs: [String] = []
    let selectedID: TamaDevice.ID?
    var showsSwitcher = true
    let onOpenSwitcher: () -> Void

    var body: some View {
        // Smaller dots once there are many, so the row still fits a phone.
        let count = devices.count + missingIDs.count
        let dot: CGFloat = count > 12 ? 5 : 7
        HStack(spacing: count > 12 ? 6 : 9) {
            ForEach(devices) { device in
                Circle()
                    .fill(Color(uiColor: device.id == selectedID ? .pageDotCurrent : .pageDotOther))
                    .frame(width: dot, height: dot)
            }
            ForEach(missingIDs, id: \.self) { id in
                Circle()
                    .strokeBorder(Color(uiColor: id == selectedID ? .pageDotCurrent : .pageDotOther), lineWidth: 1.5)
                    .frame(width: dot, height: dot)
            }
            if showsSwitcher { Button(action: onOpenSwitcher) {
                Image(systemName: "square.grid.2x2.fill")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Color(uiColor: .pageDotCurrent))
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("All Devices")
            .padding(.leading, -8)   // the 44 pt target, not a wide gap
            }
        }
        .frame(height: 26)
        // The grid's 44 pt tap target is wider than its 13 pt icon, which
        // leaves ~15.5 pt of empty space after it, so the row looked
        // shifted left. Nudge it by half that so the visible dots + icon
        // are centered (the offset moves the tap areas with it).
        .offset(x: showsSwitcher ? 7.75 : 0)
        .accessibilityElement(children: .contain)
    }
}

/// Swipe up anywhere on the play page opens "All Devices" (any number of
/// devices from 2, not only once the grid button shows). A UIKit swipe
/// recognizer that runs alongside everything else, for the same reason as
/// `ScreenPress`: since iOS 18 a SwiftUI drag over the paging TabView takes
/// the touch from the pager. It never cancels touches, so device buttons and
/// screen taps work as before, and sideways swipes still turn the page.
/// The Home indicator's own swipe starts at the bottom edge, which the
/// system keeps for itself. Android: GalleryScreen's pager does the same.
struct SwipeUpGesture: UIGestureRecognizerRepresentable {
    var onSwipe: () -> Void

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            if let pix = touch.view as? PixPadSurface { return !pix.pads.contains(touch.location(in: pix)) }
            return !(touch.view is SmartTouchSurface)
        }
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
    }

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UISwipeGestureRecognizer {
        let recognizer = UISwipeGestureRecognizer()
        recognizer.direction = .up
        recognizer.cancelsTouchesInView = false
        recognizer.delegate = context.coordinator
        return recognizer
    }

    func handleUIGestureRecognizerAction(_ recognizer: UISwipeGestureRecognizer, context: Context) {
        if recognizer.state == .ended { onSwipe() }
    }
}

/// "Devices": every owned device as a card, in gallery order, to jump
/// straight to one. Cards show each device's last published frame (the
/// same PNG the widget reads), read again only when one is replaced, so
/// this adds no per-frame work. Opening it, the refresh button, and every
/// minute it stays open catch the pets up (GalleryViewModel.refreshDevices): a spinner while
/// one is still at it, a bell on the ones calling.
struct DeviceSwitcherView: View {
    let devices: [TamaDevice]
    /// Synced pets that aren't playable here yet, as faded cards.
    var missing: [SyncManager.MissingPet] = []
    let selectedID: TamaDevice.ID?
    let onPick: (TamaDevice) -> Void
    var onPickMissing: (SyncManager.MissingPet) -> Void = { _ in }
    let onRearrange: () -> Void
    var onRefresh: (DeviceRefresh.Reason) -> Void = { _ in }
    /// Archived devices (not shown as cards): a button below the grid
    /// opens their list.
    var archivedCount = 0
    var onShowArchived: () -> Void = {}
    /// "Fill Every Heart", at the very end: Premium, and asked twice.
    var isPremium = true
    var onFillHearts: () -> Void = {}
    var onPremium: () -> Void = {}
    /// "⏸ All" / "▶ All", last: ▶ when every device is paused.
    var allPaused = false
    var onPauseAll: () -> Void = {}
    var onResumeAll: () -> Void = {}
    /// The + square after the last card.
    var onAdd: () -> Void = {}
    /// Holding a card offers Delete; called once that's confirmed.
    var onDelete: (TamaDevice) -> Void = { _ in }

    @State private var deleting: TamaDevice?
    @State private var confirmingHearts = false
    /// What Pause All / Resume All just did, until the drawer reopens
    /// (pause state isn't observable); also redraws the cards' pause marks.
    @State private var pausedNow: Bool?
    private let hearts = HeartsFillStatus.shared
    @State private var frames: [TamaDevice.ID: UIImage] = [:]
    private let refresh = DeviceRefresh.shared

    var body: some View {
        // The closed iPhone Duo keeps a strip down the right edge for its
        // clock, and the sheet's content was laid out only left of it,
        // so the title and grid sat off-center in a full-width drawer.
        // Lay out over the whole drawer instead, keeping only as much
        // side inset as both edges share (a landscape notch, say).
        GeometryReader { geo in
            let shared = min(geo.safeAreaInsets.leading, geo.safeAreaInsets.trailing)
            let side = 16 + shared
            VStack(spacing: 0) {
                header(clearLeading: geo.safeAreaInsets.leading - shared,
                       clearTrailing: geo.safeAreaInsets.trailing - shared)
                    .padding(.horizontal, side)
                ScrollView {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 100, maximum: 150), spacing: 14, alignment: .top)], spacing: 18) {
                        ForEach(devices) { device in
                            deviceButton(device)
                        }
                        ForEach(missing) { pet in
                            Button { onPickMissing(pet) } label: { missingCard(pet) }
                                .buttonStyle(.plain)
                                .accessibilityLabel(pet.title)
                                .accessibilityValue(pet.hasROMHere ? String(localized: "Not on this device") : String(localized: "Needs ROM"))
                        }
                        Button(action: onAdd) { addCard }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Add a Device")
                    }
                    .padding(.vertical, 16)
                    .padding(.horizontal, side)
                    .id(pausedNow)
                    // Side by side where both fit on one line.
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 12) { bottomButtons }
                        VStack(spacing: 12) { bottomButtons }
                    }
                    .buttonStyle(.bordered)
                    .padding(.horizontal, side)
                    .padding(.bottom, 20)
                }
            }
            .ignoresSafeArea(.container, edges: .horizontal)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .alert("Don't be lazy!", isPresented: $confirmingHearts) {
            Button("I'll Do It Myself", role: .cancel) {}
            Button("Fill Them Anyway", action: onFillHearts)
        } message: {
            Text("This fills hunger and happiness on every device that isn't archived. But your pets would much rather be looked after by you.")
        }
        .alert(String(localized: "Pets with full hearts: \(hearts.result?.filled ?? 0)"), isPresented: Binding(
            get: { hearts.result != nil },
            set: { if !$0 { hearts.result = nil } }), presenting: hearts.result) { _ in
            Button("OK") {}
        } message: { result in
            Text(leftOut(result))
        }
        .confirmationDialog(
            deleting.map { $0.family == .tomomix ? String(localized: "Delete your tomomix?") : String(localized: "Delete \($0.title)?") } ?? "",
            isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
            titleVisibility: .visible,
            presenting: deleting
        ) { device in
            Button("Delete", role: .destructive) { withAnimation { onDelete(device) } }
            Button("Cancel", role: .cancel) {}
        } message: { device in
            if device.family == .tomomix {
                Text("Your tomomix and its progress will be gone. You can add a new one later from the ⋯ menu.")
            } else {
                Text("This deletes its firmware and save data from this device. It can be re-imported later, but progress will be lost.")
            }
        }
        .onDisappear { hearts.result = nil }
        .task {
            // Once the drawer is up, so its animation stays smooth.
            try? await Task.sleep(for: .milliseconds(450))
            if !Task.isCancelled { onRefresh(.opened) }
            // Left open: again every minute, unless still at it.
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(60))
                if !Task.isCancelled, refresh.working.isEmpty,
                   UIApplication.shared.applicationState == .active { onRefresh(.timer) }
            }
        }
        .task(id: refresh.pictures) {
            let list = devices
            let loaded = await Task.detached(priority: .userInitiated) {
                var out: [TamaDevice.ID: UIImage] = [:]
                for d in list {
                    if let url = WidgetSharedState.latestFramePath(for: d),
                       let image = UIImage(contentsOfFile: url.path) { out[d.id] = image }
                }
                return out
            }.value
            if !Task.isCancelled { frames = loaded }
        }
    }

    @ViewBuilder private var bottomButtons: some View {
        if archivedCount > 0 {
            Button(action: onShowArchived) {
                Label(String(localized: "Archived (\(archivedCount))"), systemImage: "archivebox.fill")
            }
        }
        Button {
            if isPremium { confirmingHearts = true } else { onPremium() }
        } label: {
            if hearts.isRunning {
                HStack(spacing: 8) {
                    ProgressView()
                    Text("Filling Hearts…")
                }
            } else {
                Label(String(localized: "All", comment: "Short button text after an icon: the heart fills every pet's hearts, pause/play pauses or resumes every pet"),
                      systemImage: isPremium ? "heart.fill" : "star.fill")
            }
        }
        .disabled(hearts.isRunning)
        .accessibilityLabel(isPremium ? String(localized: "Fill Every Heart") : String(localized: "Fill Every Heart (Premium)"))
        let paused = pausedNow ?? allPaused
        Button {
            if paused { onResumeAll() } else { onPauseAll() }
            pausedNow = !paused
        } label: {
            Label(String(localized: "All", comment: "Short button text after an icon: the heart fills every pet's hearts, pause/play pauses or resumes every pet"),
                  systemImage: paused ? "play.fill" : "pause.fill")
        }
        .accessibilityLabel(paused ? String(localized: "Resume All") : String(localized: "Pause All"))
    }

    /// Who didn't get their hearts, and why.
    private func leftOut(_ result: HeartsFillStatus.Result) -> String {
        var lines: [String] = []
        if result.skipped > 0 {
            lines.append(String(localized: "Skipped: \(result.skipped). Eggs, pets that have left and pets on another device don't get hearts."))
        }
        if result.waiting > 0 {
            lines.append(String(localized: "Still catching up: \(result.waiting). They get their hearts as soon as they're done."))
        }
        return lines.joined(separator: "\n\n")
    }

    private func isCalling(_ device: TamaDevice) -> Bool {
        refresh.calling.contains(device.id) && !DevicePauseState.isPaused(device)
    }

    /// What VoiceOver adds after the name.
    private func status(of device: TamaDevice) -> String {
        if DevicePauseState.isPaused(device) { return String(localized: "Paused") }
        if isCalling(device) { return String(localized: "a11y.attention.on", defaultValue: "Calling for you") }
        return refresh.working.contains(device.id) ? String(localized: "Catching up…") : ""
    }

    /// Title centered on the whole sheet, Rearrange laid over the left
    /// edge. A navigation bar centers the title only in the space the
    /// buttons leave, so on a narrow screen (iPhone Duo outer display)
    /// the Rearrange pill pushed "Devices" off-center. Only the buttons
    /// step in from the Duo's clock strip, which would cover them.
    private func header(clearLeading: CGFloat, clearTrailing: CGFloat) -> some View {
        ZStack {
            Text("Devices")
                .font(.headline)
                .frame(maxWidth: .infinity)
                .accessibilityAddTraits(.isHeader)
            HStack {
                rearrangeButton
                Spacer(minLength: 0)
                refreshButton
            }
            .padding(.leading, clearLeading)
            .padding(.trailing, clearTrailing)
        }
        .padding(.top, 18)
        .padding(.bottom, 4)
    }

    @ViewBuilder private var rearrangeButton: some View {
        if #available(iOS 26, *) {
            Button("Rearrange", action: onRearrange).buttonStyle(.glass)
        } else {
            Button("Rearrange", action: onRearrange).buttonStyle(.bordered)
        }
    }

    @ViewBuilder private var refreshButton: some View {
        let button = Button { onRefresh(.button) } label: {
            Label("Refresh", systemImage: "arrow.clockwise").labelStyle(.iconOnly)
        }
        .disabled(!refresh.working.isEmpty)
        if #available(iOS 26, *) {
            button.buttonStyle(.glass)
        } else {
            button.buttonStyle(.bordered)
        }
    }

    /// A synced pet that isn't playable here yet: faded, dashed, with a
    /// "Needs ROM" badge when this device doesn't have its ROM.
    private func missingCard(_ pet: SyncManager.MissingPet) -> some View {
        let current = pet.id == selectedID
        return VStack(spacing: 6) {
            ZStack(alignment: .topTrailing) {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .strokeBorder(style: StrokeStyle(lineWidth: current ? 3 : 1.5, dash: [6, 4]))
                    .foregroundStyle(current ? Color.accentColor : Color.secondary)
                    .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color.secondary.opacity(0.08)))
                    .overlay {
                        Image(systemName: pet.hasROMHere ? "plus.circle" : "externaldrive.badge.questionmark")
                            .font(.title2)
                            .foregroundStyle(.secondary)
                    }
                if !pet.hasROMHere {
                    Text("Needs ROM")
                        .font(.system(size: 10, weight: .bold))
                        .padding(.horizontal, 6)
                        .padding(.vertical, 3)
                        .background(.orange.opacity(0.9), in: Capsule())
                        .foregroundStyle(.white)
                        .padding(6)
                }
            }
            .aspectRatio(1, contentMode: .fit)
            .opacity(0.8)
            Text(pet.title)
                .font(.system(.footnote, design: .rounded, weight: current ? .bold : .medium))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .lineLimit(2, reservesSpace: true)
                .minimumScaleFactor(0.8)
        }
    }

    /// A tap opens the device; holding it offers Delete.
    private func deviceButton(_ device: TamaDevice) -> some View {
        Button { onPick(device) } label: { card(device) }
            .buttonStyle(.plain)
            .accessibilityLabel(device.title)
            .accessibilityValue(status(of: device))
            .accessibilityAddTraits(device.id == selectedID ? .isSelected : [])
            .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: 16, style: .continuous))
            .contextMenu {
                Button(role: .destructive) {
                    deleting = device
                } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
    }

    /// The last square: add another device, as in ⋯.
    private var addCard: some View {
        VStack(spacing: 6) {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Color(uiColor: .secondarySystemBackground))
                .overlay {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .strokeBorder(Color.primary.opacity(0.08), lineWidth: 1)
                }
                .overlay {
                    Image(systemName: "plus")
                        .font(.system(size: 32, weight: .medium))
                        .foregroundStyle(Color.accentColor)
                }
                .aspectRatio(1, contentMode: .fit)
            Text("Add a Device")
                .font(.system(.footnote, design: .rounded, weight: .medium))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .lineLimit(2, reservesSpace: true)
                .minimumScaleFactor(0.8)
        }
        .contentShape(Rectangle())
    }

    private func card(_ device: TamaDevice) -> some View {
        let current = device.id == selectedID
        return VStack(spacing: 6) {
            ZStack {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Color(uiColor: .secondarySystemBackground))
                if let image = frames[device.id] {
                    Image(uiImage: image)
                        .resizable()
                        .interpolation(device.family.hasDotGrid ? .high : .none)
                        .scaledToFit()
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .padding(8)
                } else {
                    Image(systemName: device.family == .tomomix ? "sparkles" : "gamecontroller")
                        .font(.title2)
                        .foregroundStyle(.secondary)
                }
                if DevicePauseState.isPaused(device) {
                    Image(systemName: "pause.circle.fill")
                        .font(.body)
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, .black.opacity(0.55))
                        .padding(6)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                        .accessibilityLabel("Paused")
                }
                if isCalling(device) {
                    Image(systemName: "bell.fill")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundStyle(.white)
                        .frame(width: 22, height: 22)
                        .background(.red, in: Circle())
                        .padding(6)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                }
                if refresh.working.contains(device.id) {
                    ProgressView()
                        .controlSize(.mini)
                        .padding(5)
                        .background(.regularMaterial, in: Circle())
                        .padding(6)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                }
            }
            .aspectRatio(1, contentMode: .fit)
            .overlay {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .strokeBorder(current ? Color.accentColor : Color.primary.opacity(0.08), lineWidth: current ? 3 : 1)
            }
            Text(device.title)
                .font(.system(.footnote, design: .rounded, weight: current ? .bold : .medium))
                .foregroundStyle(.primary)
                .multilineTextAlignment(.center)
                // Every name takes two lines' room, so one-line and
                // two-line names keep the screens above them in a row.
                .lineLimit(2, reservesSpace: true)
                .minimumScaleFactor(0.8)
        }
    }
}

// MARK: - Side-by-side play pages (wider than tall)

/// What a play page needs to lay itself out side by side: set on the
/// gallery's pager from its size (TamaGalleryView.updatePlayLayout, with
/// some slack around square), read by PlayPageStack and the logo overlay.
/// Plain values only (Equatable, no closures), so the pages re-render
/// when the layout actually changes, not on every gallery update.
struct PlayLayoutInfo: Equatable {
    var sideBySide = false
    /// The page's usable area (inside the safe area and toolbars).
    var area: CGSize = .zero
    /// Set by PlayPageStack: the page lays the logo out itself, so the
    /// floating one over the screen (shellLogo()) stays hidden.
    var logoPlacedByPage = false
    /// Where the Mixing Meets browser's top edge is, in window points,
    /// while it is open and docked along the bottom (nil otherwise). The
    /// page then fits itself into the space above it (PlayPageStack).
    var browserTop: CGFloat?
    /// Set by PlayPageStack in its compact browser layout (screen and
    /// buttons only): the device name steps aside (DeviceNameLabel).
    var compactForBrowser = false
    /// Set by PlayPageStack: the screen is to the left of the buttons, not
    /// above them (PixPadLayer).
    var besideScreen = false
}

private struct PlayLayoutKey: EnvironmentKey {
    static let defaultValue = PlayLayoutInfo()
}

extension EnvironmentValues {
    var playLayout: PlayLayoutInfo {
        get { self[PlayLayoutKey.self] }
        set { self[PlayLayoutKey.self] = newValue }
    }
}

/// Every play page's layout. Taller than wide: the screen above (logo
/// floating over it), then the name and buttons, 16 pt apart, exactly as
/// before. Wider than tall: the screen on the left; on the right, top to
/// bottom, the logo, the name and the buttons, the whole row centered on
/// the page. The page dots stay at the bottom either way (Android puts
/// them in its top bar, as in its portrait layout). The
/// screen keeps its usual size when it fits and is scaled down as a unit
/// when the window is short (iPhone landscape), and the logo gives up its
/// room in very short windows. One layout switching between stack
/// directions (AnyLayout), so turning the device keeps every view's state.
///
/// Half open (a foldable partly folded, iOS 27.1+): the page splits at the
/// fold, as Salvador asked: the screen centered in one half, the logo,
/// name and buttons in the other. Fold across (tabletop, propped on a
/// table): screen in the upper half, buttons on the lower one. Fold down
/// the middle (held like a book): screen left, buttons right. The fold is
/// read from the system's division region (active only while the device
/// is partly open), so flat or closed the page is laid out as above.
struct PlayPageStack<Screen: View, Controls: View>: View {
    @Environment(\.playLayout) private var info
    @Environment(PurchaseManager.self) private var purchases
    @AppStorage(LogoStyle.key) private var logoStyleRaw = LogoStyle.default.rawValue
    @ViewBuilder let screen: Screen
    @ViewBuilder let controls: Controls
    /// The framed screen's own size, before any scaling.
    @State private var natural: CGSize = .zero
    /// The fold, while the device is half open (nil otherwise).
    @State private var fold: FoldSplit?

    init(@ViewBuilder screen: () -> Screen, @ViewBuilder controls: () -> Controls) {
        self.screen = screen()
        self.controls = controls()
    }

    /// The page's own frame in window points, and how far it reaches
    /// under the bars; only read while the Mixing Meets browser is open.
    @State private var placement = PagePlacement()
    /// The name, buttons and anything else under the screen, measured, so
    /// the compact browser layout knows how much room the screen has.
    @State private var controlsHeight: CGFloat = 0
    /// The friend's screen is open among the controls (LinkBadge).
    @State private var friendPanel = false

    /// The space above the Mixing Meets browser, when it is open over this
    /// page (nil otherwise, or once the browser covers nearly all of it).
    private var browserArea: CGSize? {
        guard let top = info.browserTop, placement.frame.width > 0 else { return nil }
        let height = top - placement.frame.minY - placement.topInset - 8
        return CGSize(width: placement.frame.width, height: max(0, height))
    }

    var body: some View {
        // Mixing Meets open: the page fits into the space above the
        // browser. Wider than tall there, it goes side by side (iPhone Duo
        // open, landscape); otherwise compact: a smaller screen with only
        // the three buttons under it, no logo or name.
        let browser = browserArea
        let browserWide = browser.map { $0.width > $0.height * 1.05 } ?? false
        let compact = browser != nil && !browserWide
        let area = browser ?? info.area
        // Split at the fold: the screen and the column (logo, name,
        // buttons) as in the side-by-side layout, each in its own half.
        let split = browser == nil ? fold : nil
        let wide = (browser == nil && info.sideBySide) || browserWide || split != nil
        // Half open with the fold across, the buttons are under the screen.
        let beside = split.map { $0.fold.width < $0.fold.height } ?? wide
        let gap: CGFloat = area.width < 700 ? 28 : 48
        // The right column: logo, name, three buttons (~250 pt wide).
        let column: CGFloat = friendPanel ? 300 : 250
        // The column is ~240 pt tall with the logo; below this it hides.
        // No Logo (Settings > Display > Logo): the rest centers without it.
        let logoHidden = LogoStyle.effective(logoStyleRaw, isPremium: purchases.isPremium) == .hidden
        let logoRoom: CGFloat = friendPanel ? 420 : 280
        let showLogo = !logoHidden && (split.map { $0.second.height >= logoRoom } ?? (area.height >= logoRoom))
        // Compact: the buttons row (and anything else under the screen)
        // keeps its size; the screen takes what is left.
        let compactGap: CGFloat = 12
        // Stacked with the friend's screen open: this one gives up what it
        // takes, and the logo goes if it would be any smaller for it.
        let stacked = !wide && !compact
        let roomy = min(28, max(16, 16 + (info.area.height - 640) * 0.06))
        let stackGap = stacked && friendPanel ? 12 : roomy
        let left = max(120, info.area.height - 52 - controlsHeight - 3 * stackGap)
        let withLogo = left - ShellLogo.height - stackGap
        let stackedLogo = !logoHidden && (!friendPanel || withLogo >= (natural.height > 0 ? natural.height : ScreenSize.side + 2 * GlassScreenFrame.bezel))
        let limit: CGSize = if let split {
            CGSize(width: max(120, split.first.width - 32), height: max(120, split.first.height - 32))
        } else if compact {
            CGSize(width: max(80, area.width - 32), height: max(80, area.height - controlsHeight - compactGap))
        } else if stacked {
            CGSize(width: .infinity, height: stackedLogo ? withLogo : left)
        } else {
            CGSize(width: max(120, area.width - column - gap - 32), height: max(120, area.height - 24))
        }
        // Scaled as one piece: side by side, split, compact, or under the
        // friend's screen.
        let scaled = wide || compact || friendPanel
        let k: CGFloat = (scaled && natural.width > 0 && natural.height > 0)
            ? min(1, limit.width / natural.width, limit.height / natural.height) : 1
        // Stacked: logo, screen, name and buttons as one group, centered in
        // the page between equal flexible spaces (the page dots sit in the
        // band at the bottom), with the same gap between each part. The gap
        // grows a little on taller screens: 16 pt up to about 640 pt of
        // usable height, then +6 pt per 100 pt, at most 28 pt. The screen
        // keeps its size; only the space around it moves.
        let layout = split.map { AnyLayout(FoldSplitLayout(fold: $0.fold)) }
            ?? (wide ? AnyLayout(HStackLayout(spacing: gap))
                : AnyLayout(VStackLayout(spacing: compact ? compactGap : stackGap)))
        layout {
            if !wide && !compact {
                Spacer(minLength: 0)
                // Counts as empty space (EmptySpaceHold).
                if stackedLogo { ShellLogo().allowsHitTesting(false) }
            }
            screen
                .transformEnvironment(\.playLayout) { $0.logoPlacedByPage = true }
                // Wide or compact: at its designed width, so its own size
                // can be read and scaled as one piece (gestures scale with
                // it).
                .frame(width: scaled ? ScreenSize.side + 2 * GlassScreenFrame.bezel : nil)
                .fixedSize(horizontal: false, vertical: scaled)
                .onGeometryChange(for: CGSize.self) { $0.size } action: { natural = $0 }
                .scaleEffect(k)
                .frame(width: scaled && natural.width > 0 ? natural.width * k : nil,
                       height: scaled && natural.height > 0 ? natural.height * k : nil)
            VStack(spacing: wide ? 16 : (compact ? compactGap : stackGap)) {
                // The page dots stay at the bottom of the pager in both
                // modes, as iOS has them; this column is the logo, name and
                // buttons.
                if wide && showLogo { ShellLogo().allowsHitTesting(false) }
                controls
            }
            .transformEnvironment(\.playLayout) {
                $0.compactForBrowser = compact
                $0.besideScreen = beside
            }
            .fixedSize(horizontal: false, vertical: compact)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { controlsHeight = $0 }
            .onPreferenceChange(FriendPanelKey.self) { open in
                MainActor.assumeIsolated { friendPanel = open }
            }
            if !wide && !compact { Spacer(minLength: 0) }
        }
        // Stacked: keep the group clear of the page dots' band, so the
        // space under the buttons matches the space over the logo.
        .padding(.bottom, wide || browser != nil ? 0 : 20)
        // With the browser open: the space above it, at the top of the page.
        .frame(height: browser?.height)
        .padding(.top, browser != nil ? placement.topInset : 0)
        // The whole page (the group stays centered in it, as before), so
        // the fold, read in this same space, lines up with the halves and
        // reads the same whichever layout is showing.
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: browser != nil ? .top : .center)
        .animation(.snappy(duration: 0.25), value: browser == nil)
        .animation(.snappy(duration: 0.25), value: friendPanel)
        .onGeometryChange(for: PagePlacement.self) { proxy in
            PagePlacement(frame: proxy.frame(in: .global), topInset: proxy.safeAreaInsets.top)
        } action: { placement = $0 }
        .background {
            // Re-read whenever the fold opens or closes (the region turns
            // active or inactive) and whenever the page's size changes.
            GeometryReader { proxy in
                Color.clear.onChange(of: FoldSplit(proxy), initial: true) { _, new in
                    if fold != new { fold = new }
                }
            }
        }
    }
}

/// A play page's frame in window points, and how far it reaches under the
/// top bar, for fitting it above the Mixing Meets browser.
struct PagePlacement: Equatable {
    var frame: CGRect = .zero
    var topInset: CGFloat = 0
}

/// Where a half-open fold crosses a page, in the page's own space, and the
/// two halves either side of it (first = top or left, for the screen;
/// second = bottom or right, for the buttons).
struct FoldSplit: Equatable {
    var fold: CGRect
    var first: CGSize
    var second: CGSize

    /// The active fold, if the device is half open and the fold runs right
    /// across the page (not near an edge, where splitting would leave one
    /// half too small to use). Always nil before iOS 27.1.
    init?(_ proxy: GeometryProxy) {
        let size = proxy.size
        guard size.width > 0, size.height > 0 else { return nil }
        var found: CGRect?
        if #available(iOS 27.1, *) {
            found = proxy.reservedRegions(kind: .division).first(where: { $0.isActive })?.frame
        }
        guard let r = found?.intersection(CGRect(origin: .zero, size: size)), !r.isNull else { return nil }
        if r.width >= r.height {
            // Across: top and bottom halves.
            guard r.midY > size.height * 0.25, r.midY < size.height * 0.75 else { return nil }
            fold = CGRect(x: 0, y: r.minY, width: size.width, height: r.height)
            first = CGSize(width: size.width, height: r.minY)
            second = CGSize(width: size.width, height: size.height - r.maxY)
        } else {
            // Down the middle: left and right halves.
            guard r.midX > size.width * 0.25, r.midX < size.width * 0.75 else { return nil }
            fold = CGRect(x: r.minX, y: 0, width: r.width, height: size.height)
            first = CGSize(width: r.minX, height: size.height)
            second = CGSize(width: size.width - r.maxX, height: size.height)
        }
    }
}

/// The half-open layout: the first view centered in the half before the
/// fold (top or left), the second in the half after it. Any other views
/// (none today) go with the second.
struct FoldSplitLayout: Layout {
    var fold: CGRect

    private var across: Bool { fold.width >= fold.height }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        proposal.replacingUnspecifiedDimensions()
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let halves: (CGRect, CGRect) = across
            ? (CGRect(x: bounds.minX, y: bounds.minY, width: bounds.width, height: fold.minY),
               CGRect(x: bounds.minX, y: bounds.minY + fold.maxY, width: bounds.width, height: max(0, bounds.height - fold.maxY)))
            : (CGRect(x: bounds.minX, y: bounds.minY, width: fold.minX, height: bounds.height),
               CGRect(x: bounds.minX + fold.maxX, y: bounds.minY, width: max(0, bounds.width - fold.maxX), height: bounds.height))
        for (i, view) in subviews.enumerated() {
            let half = i == 0 ? halves.0 : halves.1
            view.place(at: CGPoint(x: half.midX, y: half.midY), anchor: .center,
                       proposal: ProposedViewSize(half.size))
        }
    }
}

// MARK: - Archived devices (Premium)

/// The devices the player archived: paused and off the pages. Restore
/// brings one back to the end of the pages, still paused; Delete is the
/// same as Settings' delete. Opened from ⋯, the Devices grid, or the
/// welcome screen when everything is archived. Android: ArchivedSheet.
struct ArchivedDevicesView: View {
    let gallery: GalleryViewModel

    @Environment(\.dismiss) private var dismiss
    @State private var frames: [TamaDevice.ID: UIImage] = [:]
    @State private var deleting: TamaDevice?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(gallery.archivedDevices) { device in
                        row(device)
                            .swipeActions {
                                Button("Delete") { deleting = device }
                                    .tint(.red)
                            }
                            .contextMenu {
                                Button {
                                    restore(device)
                                } label: {
                                    Label("Restore", systemImage: "arrow.uturn.backward")
                                }
                                Button(role: .destructive) {
                                    deleting = device
                                } label: {
                                    Label("Delete", systemImage: "trash")
                                }
                            }
                    }
                } footer: {
                    if !gallery.archivedDevices.isEmpty {
                        Text("Archived devices are paused, so their time stops. A restored device comes back paused: resume it from the ⋯ menu.")
                    }
                }
            }
            .overlay {
                if gallery.archivedDevices.isEmpty {
                    ContentUnavailableView("No Archived Devices", systemImage: "archivebox")
                }
            }
            .navigationTitle("Archived")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .confirmationDialog(
                deleting.map { $0.family == .tomomix ? String(localized: "Delete your tomomix?") : String(localized: "Delete \($0.title)?") } ?? "",
                isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
                titleVisibility: .visible
            ) {
                Button("Delete", role: .destructive) {
                    if let device = deleting { gallery.removeDevice(device) }
                    deleting = nil
                }
                Button("Cancel", role: .cancel) { deleting = nil }
            } message: {
                if deleting?.family == .tomomix {
                    Text("Your tomomix and its progress will be gone. You can add a new one later from the ⋯ menu.")
                } else {
                    Text("This deletes its firmware and save data from this device. It can be re-imported later, but progress will be lost.")
                }
            }
        }
        .task {
            let list = gallery.archivedDevices
            frames = await Task.detached(priority: .userInitiated) {
                var out: [TamaDevice.ID: UIImage] = [:]
                for d in list {
                    if let url = WidgetSharedState.latestFramePath(for: d),
                       let image = UIImage(contentsOfFile: url.path) { out[d.id] = image }
                }
                return out
            }.value
        }
    }

    private func restore(_ device: TamaDevice) {
        gallery.restore(device)
        dismiss()
    }

    private func row(_ device: TamaDevice) -> some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(Color(uiColor: .secondarySystemBackground))
                if let image = frames[device.id] {
                    Image(uiImage: image)
                        .resizable()
                        .interpolation(device.family.hasDotGrid ? .high : .none)
                        .scaledToFit()
                        .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                        .padding(4)
                } else {
                    Image(systemName: device.family == .tomomix ? "sparkles" : "gamecontroller")
                        .foregroundStyle(.secondary)
                }
            }
            .frame(width: 52, height: 52)
            .opacity(0.75)
            .accessibilityHidden(true)
            Text(device.title)
                .font(.body.weight(.medium))
                .lineLimit(2)
            Spacer(minLength: 8)
            Button("Restore") { restore(device) }
                .buttonStyle(.bordered)
        }
    }
}
