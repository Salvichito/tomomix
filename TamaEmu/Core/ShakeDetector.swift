import CoreMotion
import Foundation

/// Turns a sharp jolt of the phone into one "tap" on a first-gen toy's tap
/// sensor (see V1IconProfile.hasTapSensor). The Angel, Morino and Umino
/// have a small sensor inside the shell that notices taps and shakes; you
/// use it to scare off bats and predators.
///
/// Battery: the motion sensor only runs while a sensor model's page is on
/// screen and live (V1PageView starts and stops it), through the app's one
/// shared DeviceMotionHub, and nothing else is computed.
@MainActor
final class ShakeDetector {
    /// Acceleration on top of gravity, in g. Walking or turning the phone
    /// over stays well under 1 g; a deliberate shake or a knock on the
    /// case passes 1.3 g.
    private static let threshold = 1.3
    /// One shake swings back and forth several times; count it once.
    private static let cooldown: TimeInterval = 0.5

    private var lastJolt = Date.distantPast
    private var token: UUID?

    func start(onShake: @escaping @MainActor () -> Void) {
        guard token == nil else { return }
        token = DeviceMotionHub.shared.add { [weak self] motion in
            guard let self else { return }
            let a = motion.userAcceleration
            let g = (a.x * a.x + a.y * a.y + a.z * a.z).squareRoot()
            let now = Date()
            guard g > Self.threshold, now.timeIntervalSince(self.lastJolt) > Self.cooldown else { return }
            self.lastJolt = now
            onShake()
        }
    }

    func stop() {
        guard let token else { return }
        DeviceMotionHub.shared.remove(token)
        self.token = nil
    }
}

/// One CMMotionManager for the whole app, shared by everything that wants
/// device motion (the shake sensor and the logo's tilt sheen), as Apple
/// recommends: several managers running at once slow each other down.
/// Motion runs only while at least one listener is added.
@MainActor
final class DeviceMotionHub {
    static let shared = DeviceMotionHub()

    private let manager = CMMotionManager()
    private var listeners: [UUID: @MainActor (CMDeviceMotion) -> Void] = [:]

    var isAvailable: Bool { manager.isDeviceMotionAvailable }

    func add(_ listener: @escaping @MainActor (CMDeviceMotion) -> Void) -> UUID? {
        guard manager.isDeviceMotionAvailable else { return nil }
        let id = UUID()
        listeners[id] = listener
        if listeners.count == 1 {
            manager.deviceMotionUpdateInterval = 1.0 / 60.0
            manager.startDeviceMotionUpdates(to: .main) { [weak self] motion, _ in
                guard let motion else { return }
                MainActor.assumeIsolated {
                    guard let self else { return }
                    for listener in self.listeners.values { listener(motion) }
                }
            }
        }
        return id
    }

    func remove(_ id: UUID) {
        guard listeners.removeValue(forKey: id) != nil, listeners.isEmpty else { return }
        manager.stopDeviceMotionUpdates()
    }
}
