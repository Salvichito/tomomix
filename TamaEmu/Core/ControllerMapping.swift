import Foundation
import GameController

/// What a controller button can do (same list and ids as Android's
/// ControllerAction). Stored by raw value.
enum ControllerAction: String, CaseIterable, Codable, Identifiable {
    case a, b, c, special, menu, previous, next, fastForward

    var id: String { rawValue }

    var title: String {
        switch self {
        case .a: String(localized: "Left button (A)")
        case .b: String(localized: "Middle button (B)")
        case .c: String(localized: "Right button (C)")
        case .special: String(localized: "Tap / left soft key")
        case .menu: String(localized: "Right soft key")
        case .previous: String(localized: "Previous device")
        case .next: String(localized: "Next device")
        case .fastForward: String(localized: "Fast-forward (hold)")
        }
    }

    var detail: String? {
        switch self {
        case .special: String(localized: "Taps the shell on devices with a tap sensor; left soft key on Tamagotchi Monster")
        case .menu: "Tamagotchi Monster"
        case .fastForward: String(localized: "Premium")
        default: nil
        }
    }
}

/// Controller profiles: per controller model, per action, up to two
/// buttons (a main one and a spare, by default the face button and the
/// D-pad direction). Buttons are named the way GameController names them
/// ("Button X", "Right Trigger"); D-pad directions as "Direction Pad/left".
///
/// iOS reports face buttons by position on every controller (Apple maps
/// Switch and PlayStation pads that way), so unlike Android there's no
/// layout check: the defaults are right from the first press. Remapping
/// here sits on top of whatever iOS Settings → General → Game Controller
/// already changed.
@MainActor
final class ControllerMapping: ObservableObject {
    static let shared = ControllerMapping()

    /// Controllers attached now.
    @Published private(set) var controllers: [GCController] = []
    /// Bumps on every change, for views showing a profile.
    @Published private(set) var version = 0

    private let defaultsKey = "controllerProfiles"
    private var profiles: [String: [ControllerAction: [String]]] = [:]

    private init() {
        if let data = UserDefaults.standard.data(forKey: defaultsKey),
           let stored = try? JSONDecoder().decode([String: [String: [String]]].self, from: data) {
            profiles = stored.mapValues { dict in
                Dictionary(uniqueKeysWithValues: dict.compactMap { k, v in ControllerAction(rawValue: k).map { ($0, v) } })
            }
        }
    }

    func refreshControllers() {
        controllers = GCController.controllers().filter { $0.extendedGamepad != nil || $0.microGamepad != nil }
    }

    /// One profile per model: two Xbox pads share theirs.
    func key(_ c: GCController) -> String {
        "\(c.vendorName ?? "Controller")|\(c.productCategory)"
    }

    func name(_ c: GCController) -> String { c.vendorName ?? c.productCategory }

    func bindings(_ c: GCController) -> [ControllerAction: [String]] {
        profiles[key(c)] ?? Self.defaults(for: c)
    }

    func actions(for input: String, on c: GCController) -> [ControllerAction] {
        bindings(c).filter { $0.value.contains(input) }.map(\.key)
    }

    /// Same rule as Android: by position, so it matches the on-screen A/B/C.
    static func defaults(for c: GCController) -> [ControllerAction: [String]] {
        let pad = GCInputDirectionPad
        if c.extendedGamepad != nil {
            return [
                .a: [GCInputButtonX, "\(pad)/left"],
                .b: [GCInputButtonA, "\(pad)/down"],
                .c: [GCInputButtonB, "\(pad)/right"],
                .special: [GCInputButtonY, "\(pad)/up"],
                .menu: [GCInputButtonMenu],
                .previous: [GCInputLeftShoulder],
                .next: [GCInputRightShoulder],
                .fastForward: [GCInputRightTrigger],
            ]
        }
        // Micro profile (e.g. a single Joy-Con held sideways): Button A is
        // the bottom/first button, Button X the right/second one.
        return [
            .a: ["\(pad)/left"],
            .b: [GCInputButtonA, "\(pad)/down"],
            .c: [GCInputButtonX, "\(pad)/right"],
            .menu: [GCInputButtonMenu],
        ]
    }

    /// Puts `input` in `action`'s `slot` (0 main, 1 spare). A button does one
    /// thing: if another action had it, it comes off there, and that action
    /// is returned so the screen can say so.
    @discardableResult
    func bind(_ c: GCController, action: ControllerAction, slot: Int, input: String) -> ControllerAction? {
        var b = bindings(c)
        var movedFrom: ControllerAction?
        for (other, inputs) in b where other != action && inputs.contains(input) {
            b[other] = inputs.filter { $0 != input }
            movedFrom = other
        }
        var mine = (b[action] ?? []).filter { $0 != input }
        if slot < mine.count { mine[slot] = input } else { mine.append(input) }
        b[action] = Array(mine.prefix(2))
        save(c, b)
        return movedFrom
    }

    func clear(_ c: GCController, action: ControllerAction, slot: Int) {
        var b = bindings(c)
        var mine = b[action] ?? []
        if mine.indices.contains(slot) { mine.remove(at: slot) }
        b[action] = mine
        save(c, b)
    }

    func reset(_ c: GCController) {
        profiles[key(c)] = nil
        persist()
    }

    private func save(_ c: GCController, _ b: [ControllerAction: [String]]) {
        profiles[key(c)] = b
        persist()
    }

    private func persist() {
        let plain = profiles.mapValues { dict in Dictionary(uniqueKeysWithValues: dict.map { ($0.key.rawValue, $0.value) }) }
        if let data = try? JSONEncoder().encode(plain) { UserDefaults.standard.set(data, forKey: defaultsKey) }
        version += 1
    }

    // MARK: - Inputs

    /// Every button on the controller with its stored name, D-pad and stick
    /// directions included. D-pad parts are listed once, as directions.
    static func inputs(of c: GCController) -> [(id: String, button: GCControllerButtonInput)] {
        let profile = c.physicalInputProfile
        var out: [(id: String, button: GCControllerButtonInput)] = []
        var dpadParts = Set<ObjectIdentifier>()
        for (name, pad) in profile.dpads {
            for (dir, b) in [("up", pad.up), ("down", pad.down), ("left", pad.left), ("right", pad.right)] {
                out.append(("\(name)/\(dir)", b))
                dpadParts.insert(ObjectIdentifier(b))
            }
        }
        for (name, b) in profile.buttons where !dpadParts.contains(ObjectIdentifier(b)) {
            out.append((name, b))
        }
        return out
    }

    static func element(_ id: String, on c: GCController) -> GCControllerButtonInput? {
        inputs(of: c).first { $0.id == id }?.button
    }

    /// The name printed on this controller ("Y" on a Switch pad, "Square"
    /// on a PlayStation pad), straight from GameController.
    static func label(_ id: String, on c: GCController) -> String {
        if let e = element(id, on: c), let name = e.localizedName { return name }
        let parts = id.split(separator: "/")
        if parts.count == 2 {
            let arrow = ["up": "↑", "down": "↓", "left": "←", "right": "→"][String(parts[1])] ?? ""
            return parts[0] == Substring(GCInputDirectionPad) ? String(localized: "D-pad \(arrow)") : "\(parts[0]) \(arrow)"
        }
        return id
    }

    /// SF Symbol for the button as drawn on this controller, if iOS has one.
    static func symbol(_ id: String, on c: GCController) -> String? {
        element(id, on: c)?.sfSymbolsName
    }
}
