import Foundation
import GameController

/// Game controllers (Xbox, PlayStation, Switch, MFi, 8BitDo…) play the Tama
/// on screen. A controller that connects just works; Settings → Controller
/// remaps it (ControllerMapping holds the profiles and defaults).
///
/// Default buttons go by position, not by the letter printed on them, so
/// one mapping fits every brand (iOS reports face buttons by position):
/// left / bottom / right face button = A / B / C, top = tap or left soft
/// key, D-pad = the same, L / R = previous / next device, right trigger
/// held = fast-forward (Premium), Menu = right soft key.
///
/// Every controller is read the same way: one change handler on its
/// physical input profile, then a diff of which buttons are down. That
/// covers any button a controller has (D-pads, sticks, extra buttons), so
/// anything can be remapped.
///
/// Battery: GameController calls back only when a value changes; nothing
/// polls. iOS stops delivering input while the app is in the background.
@MainActor
final class GamepadInput: ObservableObject {
    static let shared = GamepadInput()

    /// The gallery, for switching Tamas with the shoulder buttons.
    weak var gallery: GalleryViewModel?
    /// For the Premium check on fast-forward (set by TamaEmuApp).
    weak var purchases: PurchaseManager?
    private weak var current: WatchMirrorable?
    /// Sources (controller + button) currently held, per Tama button, so A
    /// held on both the face button and the D-pad releases only when both
    /// let go, and a page change can release whatever was held.
    private var holders: [InputController.Button: Set<String>] = [:]
    private var ffHolders: Set<String> = []
    private var started = false
    /// True while the trigger is holding fast-forward on `current`.
    private var fastForwarding = false

    /// Buttons down now, per controller.
    private var down: [ObjectIdentifier: Set<String>] = [:]
    /// Buttons whose press went to `capture`: their release is ignored too.
    private var captured: Set<String> = []

    /// Buttons held now (on `lastController`), for the Controller screen's live test.
    @Published private(set) var held: Set<String> = []
    /// The controller that last sent anything.
    @Published private(set) var lastController: GCController?

    /// While set, the next button pressed on any controller goes here
    /// instead of the game (remapping in Settings → Controller).
    var capture: ((GCController, String) -> Void)? {
        didSet { if capture != nil { releaseAll() } }
    }

    func start() {
        guard !started else { return }
        started = true
        let nc = NotificationCenter.default
        nc.addObserver(forName: .GCControllerDidConnect, object: nil, queue: .main) { note in
            guard let c = note.object as? GCController else { return }
            MainActor.assumeIsolated {
                GamepadInput.shared.attach(c)
                ControllerMapping.shared.refreshControllers()
            }
        }
        nc.addObserver(forName: .GCControllerDidDisconnect, object: nil, queue: .main) { note in
            MainActor.assumeIsolated {
                if let c = note.object as? GCController { GamepadInput.shared.down[ObjectIdentifier(c)] = nil }
                GamepadInput.shared.releaseAll()
                ControllerMapping.shared.refreshControllers()
            }
        }
        GCController.controllers().forEach(attach)
        ControllerMapping.shared.refreshControllers()
    }

    /// A page came on screen (GalleryViewModel.pageDidAppear).
    func show(_ page: WatchMirrorable) {
        if current !== page { releaseAll() }
        current = page
    }

    /// A page left the screen.
    func hide(_ page: WatchMirrorable) {
        guard current === page else { return }
        releaseAll()
        current = nil
    }

    // MARK: - Wiring

    private func attach(_ controller: GCController) {
        guard controller.extendedGamepad != nil || controller.microGamepad != nil else { return }
        controller.microGamepad?.reportsAbsoluteDpadValues = true
        controller.microGamepad?.allowsRotation = true
        let inputs = ControllerMapping.inputs(of: controller)
        controller.physicalInputProfile.valueDidChangeHandler = { [weak controller] _, _ in
            MainActor.assumeIsolated {
                guard let controller else { return }
                GamepadInput.shared.changed(controller, inputs: inputs)
            }
        }
    }

    /// Something moved on `c`: work out which buttons went down or up.
    private func changed(_ c: GCController, inputs: [(id: String, button: GCControllerButtonInput)]) {
        let key = ObjectIdentifier(c)
        let now = Set(inputs.filter { $0.button.isPressed }.map(\.id))
        let before = down[key] ?? []
        guard now != before else { return }
        down[key] = now
        lastController = c
        held = now
        for id in before.subtracting(now) { input(c, id, down: false) }
        for id in now.subtracting(before) { input(c, id, down: true) }
    }

    private func input(_ c: GCController, _ id: String, down isDown: Bool) {
        let source = "\(ObjectIdentifier(c).hashValue):\(id)"
        if let capture {
            if isDown { captured.insert(source); capture(c, id) }
            return
        }
        if captured.contains(source) {
            if !isDown { captured.remove(source) }
            return
        }
        guard let page = current else { return }
        for action in ControllerMapping.shared.actions(for: id, on: c) {
            switch action {
            case .a: set(.a, source: source, down: isDown)
            case .b: set(.b, source: source, down: isDown)
            case .c: set(.c, source: source, down: isDown)
            case .special: if isDown { page.gamepadExtra(.top) }
            case .menu: if isDown { page.gamepadExtra(.menu) }
            case .previous: if isDown { switchPage(by: -1) }
            case .next: if isDown { switchPage(by: 1) }
            case .fastForward:
                if isDown { ffHolders.insert(source) } else { ffHolders.remove(source) }
                setFastForward(!ffHolders.isEmpty)
            }
        }
    }

    // MARK: - Presses

    private func set(_ button: InputController.Button, source: String, down: Bool) {
        guard let page = current else { return }
        var set = holders[button] ?? []
        let wasHeld = !set.isEmpty
        if down { set.insert(source) } else { set.remove(source) }
        holders[button] = set
        if !wasHeld && !set.isEmpty { page.watchPress(button) }
        if wasHeld && set.isEmpty { page.watchRelease(button) }
    }

    private func releaseAll() {
        if let page = current {
            for (button, set) in holders where !set.isEmpty { page.watchRelease(button) }
            if fastForwarding { page.gamepadFastForward(false) }
        }
        holders.removeAll()
        ffHolders.removeAll()
        fastForwarding = false
    }

    /// Free tier: the trigger does nothing (no paywall popping up mid-play).
    private func setFastForward(_ on: Bool) {
        guard let page = current, on != fastForwarding else { return }
        if on && purchases?.isPremium != true { return }
        fastForwarding = on
        page.gamepadFastForward(on)
    }

    private func switchPage(by delta: Int) {
        guard let gallery, !gallery.ownedDevices.isEmpty else { return }
        let ids = gallery.ownedDevices.map(\.id)
        let i = gallery.selectedPage.flatMap { ids.firstIndex(of: $0) } ?? 0
        let next = i + delta
        guard ids.indices.contains(next) else { return }
        releaseAll()
        gallery.selectedPage = ids[next]
    }
}

/// The controller buttons beyond A/B/C.
enum GamepadExtra { case top, menu }

extension WatchMirrorable {
    /// Same as holding the Tama's screen. Tomomix has no fast-forward, so
    /// the trigger does nothing there.
    func gamepadFastForward(_ on: Bool) {
        switch self {
        case let m as PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as V1PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as T7PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as T18PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as V3PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as MixPlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as SmartPlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as PixPlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as J2MEPlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        default: break
        }
    }

    /// Whether holding the empty space may fast-forward now: only while the
    /// Tama is running, caught up and not connected to another one.
    var canHoldToFastForward: Bool {
        guard !watchIsLoading else { return false }
        return switch self {
        case let m as PlayViewModel: m.engineIsLive && m.linkPeerName == nil
        case let m as V1PlayViewModel: m.engineIsLive && m.linkPeerName == nil
        case let m as T7PlayViewModel: m.engineIsLive && m.linkPeerName == nil
        case let m as T18PlayViewModel: m.engineIsLive && m.linkPeerName == nil
        case let m as V3PlayViewModel: m.engineIsLive && m.linkPeerName == nil
        case let m as MixPlayViewModel: m.engineIsLive && m.linkPeerName == nil
        case let m as SmartPlayViewModel: m.engineIsLive && m.linkPeerName == nil
        case let m as PixPlayViewModel: m.engineIsLive && m.linkPeerName == nil
        case let m as J2MEPlayViewModel: m.engineIsLive
        default: false
        }
    }

    /// Default: the extra buttons do nothing on this kind of Tama.
    func gamepadExtra(_ extra: GamepadExtra) {
        if let v1 = self as? V1PlayViewModel, extra == .top {
            v1.tapSensor()
        } else if let j2me = self as? J2MEPlayViewModel {
            j2me.tapSoftKey(left: extra == .top)
        }
    }
}
