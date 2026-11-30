import Foundation
import GameController

/// Game controllers (Xbox, PlayStation, Switch, MFi, 8BitDo…) play the Tama
/// on screen. Nothing to set up: a controller that connects just works.
///
/// Buttons go by position, not by the letter printed on them, so one
/// mapping fits every brand (iOS reports face buttons by position):
///
///   left face button   (Square / X / Y)  → A
///   bottom face button (Cross  / A / B)  → B
///   right face button  (Circle / B / A)  → C
///   top face button    (Triangle / Y / X) → extra: tap the shell on Tamas
///                                          with a tap sensor; left soft
///                                          key on Tamagotchi Monster
///   D-pad left / down / right / up       → same as the face buttons
///   shoulder buttons L / R               → previous / next Tama
///   right trigger (R2 / RT / ZR), held   → fast-forward (Premium), like
///                                          holding the screen
///   Menu (Start / Options / +)           → right soft key (Monster)
///
/// People who want something else can remap per app in iOS Settings →
/// General → Game Controller.
///
/// Battery: GameController calls back only when a button changes; nothing
/// polls. iOS stops delivering input while the app is in the background.
@MainActor
final class GamepadInput {
    static let shared = GamepadInput()

    /// The gallery, for switching Tamas with the shoulder buttons.
    weak var gallery: GalleryViewModel?
    /// For the Premium check on fast-forward (set by TamaEmuApp).
    weak var purchases: PurchaseManager?
    private weak var current: WatchMirrorable?
    /// Sources (face button or D-pad direction) currently held, per button,
    /// so A held on both the face button and the D-pad releases only when
    /// both let go, and a page change can release whatever was held.
    private var holders: [InputController.Button: Set<String>] = [:]
    private var started = false
    /// True while the trigger is holding fast-forward on `current`.
    private var fastForwarding = false

    func start() {
        guard !started else { return }
        started = true
        let nc = NotificationCenter.default
        nc.addObserver(forName: .GCControllerDidConnect, object: nil, queue: .main) { note in
            guard let c = note.object as? GCController else { return }
            MainActor.assumeIsolated { GamepadInput.shared.attach(c) }
        }
        nc.addObserver(forName: .GCControllerDidDisconnect, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { GamepadInput.shared.releaseAll() }
        }
        GCController.controllers().forEach(attach)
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
        guard let pad = controller.extendedGamepad else {
            // Older, simpler controllers (e.g. a single Joy-Con held sideways
            // on some iOS versions) still have the basic micro profile.
            if let micro = controller.microGamepad { attachMicro(micro) }
            return
        }
        bind(pad.buttonX, "west", to: .a)
        bind(pad.buttonA, "south", to: .b)
        bind(pad.buttonB, "east", to: .c)
        bind(pad.dpad.left, "left", to: .a)
        bind(pad.dpad.down, "down", to: .b)
        bind(pad.dpad.right, "right", to: .c)
        onPress(pad.buttonY) { $0.gamepadExtra(.top) }
        onPress(pad.dpad.up) { $0.gamepadExtra(.top) }
        onPress(pad.buttonMenu) { $0.gamepadExtra(.menu) }
        pad.rightTrigger.pressedChangedHandler = { _, _, pressed in
            MainActor.assumeIsolated { GamepadInput.shared.setFastForward(pressed) }
        }
        pad.leftShoulder.pressedChangedHandler = { _, _, pressed in
            if pressed { MainActor.assumeIsolated { GamepadInput.shared.switchPage(by: -1) } }
        }
        pad.rightShoulder.pressedChangedHandler = { _, _, pressed in
            if pressed { MainActor.assumeIsolated { GamepadInput.shared.switchPage(by: 1) } }
        }
    }

    /// Micro profile: buttonX is the right/second button, buttonA the
    /// bottom/first one; the D-pad gives the third.
    private func attachMicro(_ pad: GCMicroGamepad) {
        pad.reportsAbsoluteDpadValues = true
        pad.allowsRotation = true
        bind(pad.dpad.left, "left", to: .a)
        bind(pad.buttonA, "south", to: .b)
        bind(pad.dpad.down, "down", to: .b)
        bind(pad.buttonX, "east", to: .c)
        bind(pad.dpad.right, "right", to: .c)
        onPress(pad.buttonMenu) { $0.gamepadExtra(.menu) }
    }

    private func bind(_ input: GCControllerButtonInput, _ source: String, to button: InputController.Button) {
        input.pressedChangedHandler = { _, _, pressed in
            MainActor.assumeIsolated { GamepadInput.shared.set(button, source: source, down: pressed) }
        }
    }

    private func onPress(_ input: GCControllerButtonInput?, _ action: @escaping @MainActor (WatchMirrorable) -> Void) {
        input?.pressedChangedHandler = { _, _, pressed in
            guard pressed else { return }
            MainActor.assumeIsolated {
                if let page = GamepadInput.shared.current { action(page) }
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
    /// Same as holding the Tama's screen. Tomomix and Tamagotchi Monster
    /// have no fast-forward, so the trigger does nothing there.
    func gamepadFastForward(_ on: Bool) {
        switch self {
        case let m as PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as V1PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as T7PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as T18PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        case let m as V3PlayViewModel: on ? m.beginFastForward() : m.endFastForward()
        default: break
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
