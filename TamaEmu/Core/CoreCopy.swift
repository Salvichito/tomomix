import CMixEmu
import CPixEmu
import CSmartEmu
import CT18Emu
import CT7Emu
import CTamaLib
import CV3Emu
import Foundation
import TamaCore

/// Every core but the color toys' keeps its toy in C globals, so it can run
/// only one. Each is therefore built twice (Tools/two_copies.py), and two
/// toys of a family can play at once, connected with each other on this phone
/// (LocalLink). A call goes to the copy its thread last entered: the first,
/// unless told otherwise. Which copy a toy has is up to its EngineGate.
enum CoreCopy {
    static let both: [Int32] = [0, 1]

    /// From here on this thread's calls go to `copy`. Returns the one before,
    /// to put back.
    @discardableResult
    static func enter(_ copy: Int32) -> Int32 {
        _ = ios_t7_use_copy(copy)
        _ = ios_t18_use_copy(copy)
        _ = ios_v3_use_copy(copy)
        _ = ios_mix_use_copy(copy)
        _ = ios_smart_use_copy(copy)
        _ = ios_pix_use_copy(copy)
        return ios_hal_use_copy(copy)
    }

    static func run<T>(_ copy: Int32, _ body: () throws -> T) rethrows -> T {
        let before = enter(copy)
        defer { enter(before) }
        return try body()
    }
}

/// Settings > Display > "Pet Stats": hunger and happiness (0-100) and care
/// mistakes (nil where the toy's count isn't known), for the line under the
/// device's name. The cores hand them over in one number (pet_stats.h).
/// Android: PetStats in HeartsFill.kt.
struct PetStats: Equatable {
    var hunger: Int
    var happiness: Int
    var mistakes: Int?

    /// Not now: the toy isn't running, is off, or still waking up.
    static let unreadable: Int32 = -1
    static let noPet: Int32 = 0

    init?(packed: Int32) {
        guard packed > 0 else { return nil }
        hunger = Int(packed & 0xFF)
        happiness = Int(packed >> 8 & 0xFF)
        let count = Int(packed >> 16 & 0xFF)
        mistakes = count > 0 ? count - 1 : nil
    }

    static func pack(hunger: Int, happiness: Int, mistakes: Int) -> Int32 {
        Int32(1 << 24 | (min(254, max(0, mistakes)) + 1) << 16 | happiness << 8 | hunger)
    }

    static func key(_ id: TamaDevice.ID) -> String { "petStats.\(id)" }

    /// What `now` says, or while it can't be read (paused, catching up)
    /// what was last seen.
    static func latest(_ id: TamaDevice.ID, now: Int32) -> PetStats? {
        let last = Int32(truncatingIfNeeded: UserDefaults.standard.integer(forKey: key(id)))
        guard now >= 0 else { return PetStats(packed: last) }
        if now != last { UserDefaults.standard.set(Int(now), forKey: key(id)) }
        return PetStats(packed: now)
    }

    /// Its hearts were filled while it wasn't running.
    static func filled(_ id: TamaDevice.ID) {
        let last = UserDefaults.standard.integer(forKey: key(id))
        if last > 0 { UserDefaults.standard.set(last & ~0xFFFF | 100 << 8 | 100, forKey: key(id)) }
    }
}

/// An engine's PetStats: its thread looks twice a second, between frames,
/// and the page reads the result. It only looks while the page asks, so
/// nothing is read with the line off.
final class PetStatsReader: @unchecked Sendable {
    private let lock = NSLock()
    private var packed = PetStats.unreadable
    /// Looks left since the page last asked (every second): three seconds.
    private var asked = 0
    /// Engine thread only.
    private var seen = PetStats.unreadable
    private var nextLook: UInt64 = 0

    var latest: Int32 {
        lock.lock(); defer { lock.unlock() }
        asked = 6
        return packed
    }

    func look(_ read: () -> Int32) {
        let now = DispatchTime.now().uptimeNanoseconds
        guard now >= nextLook else { return }
        nextLook = now + 500_000_000
        lock.lock()
        let wanted = asked > 0
        if wanted { asked -= 1 }
        lock.unlock()
        guard wanted else { return }
        let value = read()
        // A change counts once two looks agree: a toy that just woke up
        // still has old memory for a moment.
        if value >= 0, value == seen {
            lock.lock(); packed = value; lock.unlock()
        }
        seen = value
    }
}
