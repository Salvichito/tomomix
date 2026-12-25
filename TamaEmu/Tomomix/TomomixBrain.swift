import Foundation

/// Tomomix Settings → Care. Read by the brain wherever its rules use them.
enum TomoCareSettings {
    static let noDeathsKey = "tomomix.noDeaths"
    static let difficultyKey = "tomomix.difficulty"
    static let notificationsKey = "tomomix.notifications"
    static let hintsKey = "tomomix.hints"

    /// Short words on screen that say what it needs and why something
    /// didn't work (on by default). Off: the classic, wordless care.
    static var hints: Bool { UserDefaults.standard.object(forKey: hintsKey) as? Bool ?? true }

    /// No endings: neglect, untreated sickness and old age never end its life.
    static var noDeaths: Bool { UserDefaults.standard.bool(forKey: noDeathsKey) }

    /// Call reminders on (the default) or off.
    static var notifications: Bool { UserDefaults.standard.object(forKey: notificationsKey) as? Bool ?? true }

    enum Difficulty: String, CaseIterable, Identifiable {
        case easy, classic, hard
        var id: String { rawValue }
        var label: String { switch self { case .easy: String(localized: "Easy"); case .classic: String(localized: "Classic"); case .hard: String(localized: "Hard") } }
        /// How much longer (or shorter) its timers run: meters, deadlines, health.
        var pace: Double { switch self { case .easy: 1.5; case .classic: 1; case .hard: 0.75 } }
    }

    static var difficulty: Difficulty {
        UserDefaults.standard.string(forKey: difficultyKey).flatMap(Difficulty.init) ?? .classic
    }

    /// `minutes` stretched (or shrunk) by the difficulty; never below 1.
    static func paced(_ minutes: Int) -> Int { max(1, Int((Double(minutes) * difficulty.pace).rounded())) }
}

/// Everything about one tomomix's life, and the rules that move it forward.
/// Pure logic: no UI, no clock of its own. The caller says "it's now
/// time T" and the brain plays every minute up to T, so catching up after
/// the app was closed for hours is the same code as staying open.
///
/// Rules live in Docs/Tomomix/Rulebook.md (§ numbers below point there).
/// All timers count **awake minutes** unless stated otherwise.
struct TomoBrain: Codable, Sendable {
    enum Phase: String, Codable, Sendable {
        /// The fallen star pulsing on the ground (§3).
        case star
        case alive
        /// The fixed star in the night sky (§12).
        case departed
    }

    enum DepartureCause: String, Codable, Sendable {
        case neglect, sickness, critical, oldAge
    }

    enum CallKind: String, Sendable { case hunger, happiness, bedtime, misbehavior, critical }

    /// Things that happened while the brain moved forward, for the screen
    /// (animations, beeps) and later for notifications.
    enum Event: Equatable, Sendable {
        case born
        case evolved(from: TomoCharacter, to: TomoCharacter)
        case callStarted(CallKind)
        case careMistake
        case disciplineMistake
        /// A new poop, on that floor spot (see `piles(outdoors:)`).
        case pooped(spot: Int)
        case gotSick
        case becameOld
        case fellAsleep
        case wokeUp
        case departed(DepartureCause)
    }

    // MARK: - State

    var rng: TomoRandom
    /// Simulated time the brain has played up to. Moves in whole minutes.
    private(set) var clock: Date
    private(set) var phase: Phase = .star
    private(set) var bornAt: Date
    private(set) var character: TomoCharacter = .baby
    private(set) var departureCause: DepartureCause?
    /// When it left, on its clock (for the album; nil in older saves).
    private(set) var departedAt: Date?

    private(set) var ageYears = 0
    /// Minutes lived, asleep or awake, toward the next year (§9). Paused
    /// time is skipped. nil in older saves, which start counting from now.
    private var yearMinutes: Int?
    /// When it last grew up, on its clock. Lets the app replay a change it
    /// missed while closed (optional, so older saves load as nil).
    private(set) var evolvedAt: Date?
    private(set) var evolvedFrom: TomoCharacter?
    private(set) var weight = 5
    /// 0-4 each (§4).
    private(set) var hunger = 0
    private(set) var happiness = 0
    /// 0-100 in steps of 10 (§8).
    private(set) var discipline = 0
    /// The two hidden counts growth depends on (§11).
    private(set) var careMistakes = 0
    private(set) var disciplineMistakes = 0

    private(set) var hungerInterval = 3
    private(set) var happyInterval = 4
    private(set) var hungerCountdown = 1
    private(set) var happyCountdown = 2
    /// Minutes left to answer a hunger/happiness call; nil when no call (§7).
    private(set) var careDeadline: Int?
    /// Meter drops left before the next misbehavior; nil for the Baby (§8).
    private(set) var misbehaviorCountdown: Int?
    private(set) var misbehaving = false
    private(set) var disciplineDeadline: Int?

    private(set) var poop = 0
    private(set) var poopCountdown = TomoRules.firstPoop
    /// The poop on the floor's four spots, right to left (see `PoopPile`):
    /// 0 none, 1 small, 2 big (two poops). The room and the grass each have
    /// their own; `poop` counts both. nil in older saves, where all of
    /// `poop` was in the room.
    private var roomPiles: [Int]?
    private var grassPiles: [Int]?
    /// Out on the grass, so new poop lands there. The screen keeps it up to
    /// date; it always goes back in to sleep or when the light goes off.
    private var outside: Bool?
    /// Taps on it since its last heart from them (`pet()`).
    private var pets: Int?
    /// When taps last filled a heart, on its clock (nil in older saves).
    private var petHeartAt: Date?
    private(set) var healthyLeft: Double = 45
    private(set) var sick = false
    private(set) var dosesGiven = 0
    private(set) var sicknessesThisForm = 0
    private(set) var sickMinutes = 0
    /// Minutes until the end, while in critical condition (§12).
    private(set) var criticalLeft: Int?
    private(set) var emptyMinutes = 0

    /// Until the next stage, or for an adult until it's old.
    private(set) var lifetimeLeft = 60
    private(set) var isOld = false
    private(set) var oldAgeMistakes = 0

    private(set) var asleep = false
    private(set) var lightsOn = true
    /// Baby only: awake minutes until its nap, then minutes of nap left.
    private(set) var napCountdown: Int?
    private(set) var napLeft: Int?
    private(set) var bedtimeMinutes = 0
    private(set) var bedtimeMistakeCounted = false

    // MARK: - Starting a life

    /// A new shooting star, landing at `now`. It's born `wait` seconds later.
    init(now: Date, wait: TimeInterval = TomoRules.starPulseSeconds,
         seed: UInt64 = UInt64.random(in: .min ... .max)) {
        rng = TomoRandom(state: seed)
        clock = now
        bornAt = now.addingTimeInterval(wait)
        starSeconds = wait
    }

    /// How long its star pulses from landing to birth (nil in older saves).
    private var starSeconds: Double?
    /// Taps on the pulsing star, each a second off its wait (nil: none).
    private var starTaps: Int?

    var starWait: TimeInterval { starSeconds ?? TomoRules.starPulseSeconds }

    /// Seconds since its star landed at `now` (taps don't move this).
    func sinceLanding(at now: Date) -> TimeInterval {
        starWait - Double(starTaps ?? 0) - bornAt.timeIntervalSince(now)
    }

    /// A tap on the pulsing star: it's born a second sooner. Not in its
    /// last moments (the hop and burst), and not before it has landed.
    mutating func hurryStar(at now: Date) -> Bool {
        let left = bornAt.timeIntervalSince(now)
        guard phase == .star, left > TomoRules.starHurryFloor, left <= starWait else { return false }
        bornAt = bornAt.addingTimeInterval(-1)
        starTaps = (starTaps ?? 0) + 1
        return true
    }

    /// When the fallen star becomes the Baby.
    var birthTime: Date { bornAt }

    /// §16 pause: the clock jumps to `date` without living through the gap
    /// (no hunger, poop, sickness or growing). A star still waiting to be
    /// born keeps its remaining wait.
    /// Moves its clock (and its star's birth time) by `delta` without
    /// living anything: used to keep it on the phone's real time after
    /// fast-forwarding.
    mutating func shiftClock(by delta: TimeInterval) {
        clock = clock.addingTimeInterval(delta)
        bornAt = bornAt.addingTimeInterval(delta)
        petHeartAt = petHeartAt?.addingTimeInterval(delta)
    }

    /// Jumps over paused time without living through it. Lands one minute
    /// short of `date`, so the very next `advance` steps one real minute and
    /// runs the usual checks (bedtime, waking up) right away. Landing exactly
    /// on `date` left a pet paused overnight asleep for up to a minute after
    /// unpausing in the afternoon.
    mutating func skipPause(to date: Date) {
        let target = date.addingTimeInterval(-60)
        let gap = target.timeIntervalSince(clock)
        guard gap > 0 else { return }
        clock = target
        if phase == .star { bornAt = bornAt.addingTimeInterval(gap) }
    }

    private mutating func beBorn(events: inout [Event]) {
        let p = TomoCharacter.baby.params
        phase = .alive
        character = .baby
        ageYears = 0
        yearMinutes = 0
        weight = p.weight.lowerBound
        hunger = 0
        happiness = 0
        discipline = 0
        hungerInterval = p.hunger
        happyInterval = p.happy
        // §3 classic first intervals: hunger runs out right away.
        hungerCountdown = 1
        happyCountdown = 2
        healthyLeft = Double(p.healthy)
        lifetimeLeft = p.lifetime
        napCountdown = TomoRules.babyNapAfter
        poopCountdown = TomoRules.firstPoop
        lightsOn = true
        events.append(.born)
        // §3: it's born with both meters empty, so it calls right away
        // instead of waiting for the first drop a minute later.
        careDeadline = TomoCareSettings.paced(TomoRules.careDeadline)
        events.append(.callStarted(.hunger))
    }

    // MARK: - Moving time forward

    /// Plays every whole minute up to `target`. Returns what happened.
    @discardableResult
    mutating func advance(to target: Date, calendar: Calendar = GlobalClock.tomomixCalendar) -> [Event] {
        var events: [Event] = []
        if phase == .star {
            guard target >= bornAt else { return events }
            clock = bornAt
            beBorn(events: &events)
        }
        // A Clock setting just changed its hours: sleep or wake now rather
        // than at the next whole minute. (Otherwise this matches what the
        // last minute already decided, so nothing happens.)
        if phase == .alive, criticalLeft == nil, character.stage != .baby {
            let night = isSleepTime(clock, calendar: calendar)
            if night && !asleep { fallAsleep(events: &events) }
            if !night && asleep && napLeft == nil { wakeUp(events: &events) }
        }
        while phase == .alive, target.timeIntervalSince(clock) >= 60 {
            clock.addTimeInterval(60)
            stepMinute(calendar: calendar, events: &events)
        }
        return events
    }

    private mutating func stepMinute(calendar: Calendar, events: inout [Event]) {
        // §9: it ages gradually, one year every few hours of its life.
        let lived = (yearMinutes ?? 0) + 1
        if lived >= TomoRules.minutesPerYear { ageYears += 1; yearMinutes = 0 } else { yearMinutes = lived }

        // Critical condition: nothing else happens, and it ends (§12).
        if let left = criticalLeft {
            criticalLeft = left - 1
            if left - 1 <= 0 { depart(.critical, events: &events) }
            return
        }

        if character.stage != .baby {
            let night = isSleepTime(clock, calendar: calendar)
            if night && !asleep { fallAsleep(events: &events) }
            if !night && asleep { wakeUp(events: &events) }
        }

        if asleep {
            sleepMinute(events: &events)
        } else {
            awakeMinute(events: &events)
        }
    }

    func isSleepTime(_ date: Date, calendar: Calendar = GlobalClock.tomomixCalendar) -> Bool {
        let p = character.params
        guard let wake = p.wake, let sleep = p.sleep else { return false }
        let hour = calendar.component(.hour, from: date)
        return sleep > wake ? (hour >= sleep || hour < wake) : (hour >= sleep && hour < wake)
    }

    private mutating func fallAsleep(events: inout [Event]) {
        asleep = true
        bedtimeMinutes = 0
        bedtimeMistakeCounted = false
        outside = false                                    // it sleeps in the room
        events.append(.fellAsleep)
        if lightsOn { events.append(.callStarted(.bedtime)) }
    }

    private mutating func wakeUp(events: inout [Event]) {
        asleep = false
        napLeft = nil
        lightsOn = true                                    // §9
        if isOld {
            // §12: each interval becomes ¾ of the last, never below 10.
            hungerInterval = max(TomoRules.oldAgeIntervalFloor, hungerInterval - hungerInterval / 4)
            happyInterval = max(TomoRules.oldAgeIntervalFloor, happyInterval - happyInterval / 4)
        }
        events.append(.wokeUp)
        // §11, §12: an evolution or old age that came due during sleep happens now.
        if lifetimeLeft <= 0 {
            if character.stage != .adult { evolve(events: &events) }
            else if !isOld { isOld = true; events.append(.becameOld) }
        }
    }

    private mutating func sleepMinute(events: inout [Event]) {
        // §11, §12: sleep counts toward lifetime (classic P1/P2), but it
        // never evolves or grows old in its sleep; that waits for wake-up.
        if lifetimeLeft > 0 { lifetimeLeft -= 1 }
        if let left = napLeft {
            // The Baby's nap (§3). No bedtime rules for a 5-minute nap.
            if left <= 1 { wakeUp(events: &events) } else { napLeft = left - 1 }
            return
        }
        // §7: lights left on after bedtime.
        if lightsOn {
            bedtimeMinutes += 1
            if bedtimeMinutes >= TomoRules.bedtimeDeadline && !bedtimeMistakeCounted {
                bedtimeMistakeCounted = true
                addCareMistake(events: &events)
            }
        }
    }

    /// One awake minute, in the classic order (research §12).
    private mutating func awakeMinute(events: inout [Event]) {
        // 1. Baby nap.
        if let left = napCountdown {
            if left <= 1 {
                napCountdown = nil
                napLeft = TomoRules.babyNapLength
                asleep = true
                events.append(.fellAsleep)
                return
            }
            napCountdown = left - 1
        }

        // 2-3. Hunger and happiness drop on their own wobbly timers (§4).
        hungerCountdown -= 1
        if hungerCountdown <= 0 {
            hungerCountdown = rng.wobble(TomoCareSettings.paced(hungerInterval))
            dropMeter(isHunger: true, events: &events)
        }
        happyCountdown -= 1
        if happyCountdown <= 0 {
            happyCountdown = rng.wobble(TomoCareSettings.paced(happyInterval))
            dropMeter(isHunger: false, events: &events)
        }

        // 4. Deadlines (§7, §8).
        if let left = careDeadline {
            if hunger > 0 && happiness > 0 {
                careDeadline = nil
            } else if left <= 1 {
                careDeadline = nil
                addCareMistake(events: &events)
                if phase != .alive { return }
            } else {
                careDeadline = left - 1
            }
        }
        if misbehaving, let left = disciplineDeadline {
            if left <= 1 {
                misbehaving = false
                disciplineDeadline = nil
                disciplineMistakes = min(TomoRules.mistakeCap, disciplineMistakes + 1)
                events.append(.disciplineMistake)
            } else {
                disciplineDeadline = left - 1
            }
        }

        // 5. Poop (§10).
        poopCountdown -= 1
        if poopCountdown <= 0 {
            poopCountdown = character == .baby ? TomoRules.babyPoopEvery : TomoRules.poopEvery
            // In whichever room it's in: a free spot first (right to left),
            // then a small one turns big. Up to `maxPoop` in each room.
            let there = outside == true
            var p = piles(outdoors: there)
            if poop(outdoors: there) < TomoRules.maxPoop, let spot = p.firstIndex(of: 0) ?? p.firstIndex(of: 1) {
                p[spot] += 1
                setPiles(p, outdoors: there)
                events.append(.pooped(spot: spot))
            }
        }

        // 6. An empty meter for too long (§12).
        if hunger == 0 || happiness == 0 {
            emptyMinutes += 1
            if emptyMinutes >= TomoRules.emptyMeterDeath {
                depart(.neglect, events: &events)
                return
            }
        } else {
            emptyMinutes = 0
        }

        // 7. Sickness (§10, §12).
        if sick {
            sickMinutes += 1
            if sickMinutes >= TomoRules.untreatedSicknessDeath {
                depart(.sickness, events: &events)
                return
            }
        } else {
            healthyLeft -= (1 + TomoRules.poopSicknessSpeedup * Double(poop)) / TomoCareSettings.difficulty.pace
            if healthyLeft <= 0 {
                getSick(events: &events)
                if criticalLeft != nil { return }
            }
        }

        // 8. Growing up, or getting old (§11, §12).
        lifetimeLeft -= 1
        if lifetimeLeft <= 0 {
            if character.stage == .adult {
                if !isOld {
                    isOld = true
                    events.append(.becameOld)
                }
            } else {
                evolve(events: &events)
            }
        }
    }

    private mutating func dropMeter(isHunger: Bool, events: inout [Event]) {
        let before = isHunger ? hunger : happiness
        if before > 0 {
            if isHunger { hunger -= 1 } else { happiness -= 1 }
            if before - 1 > 0 {
                // §8: only drops that don't empty a meter count toward
                // misbehavior (research DS06).
                countMisbehaviorDrop(events: &events)
                return
            }
        }
        // Meter is empty: open a call if one isn't already open (§7).
        if careDeadline == nil {
            careDeadline = TomoCareSettings.paced(TomoRules.careDeadline)
            events.append(.callStarted(isHunger ? .hunger : .happiness))
        }
    }

    private mutating func countMisbehaviorDrop(events: inout [Event]) {
        guard var left = misbehaviorCountdown, !misbehaving, discipline < 100 else { return }
        left -= 1
        if left <= 0 {
            misbehaving = true
            disciplineDeadline = TomoCareSettings.paced(TomoRules.disciplineDeadline)
            events.append(.callStarted(.misbehavior))
            left = rng.int(in: misbehaviorRange)
        }
        misbehaviorCountdown = left
    }

    private var misbehaviorRange: ClosedRange<Int> {
        character.stage == .adult ? TomoRules.adultMisbehavior : TomoRules.childTeenMisbehavior
    }

    private mutating func addCareMistake(events: inout [Event]) {
        careMistakes = min(TomoRules.mistakeCap, careMistakes + 1)
        events.append(.careMistake)
        if isOld {
            oldAgeMistakes += 1
            if oldAgeMistakes >= TomoRules.oldAgeMistakesDeath {
                depart(.oldAge, events: &events)
            }
        }
    }

    private mutating func getSick(events: inout [Event]) {
        sick = true
        dosesGiven = 0
        sickMinutes = 0
        sicknessesThisForm += 1
        events.append(.gotSick)
        if sicknessesThisForm >= TomoRules.sicknessesBeforeCritical, !TomoCareSettings.noDeaths {
            criticalLeft = TomoRules.criticalMinutes
            events.append(.callStarted(.critical))
        }
    }

    private mutating func evolve(events: inout [Event]) {
        let from = character
        let next: TomoCharacter
        switch from.stage {
        case .baby: next = TomoRules.child(careMistakes: careMistakes)
        case .child: next = TomoRules.teen(careMistakes: careMistakes)
        case .teen: next = TomoRules.adult(careMistakes: careMistakes, disciplineMistakes: disciplineMistakes)
        case .adult: return
        }
        let p = next.params
        character = next
        // §4: timers keep their time left; the new intervals apply from
        // the next restart.
        hungerInterval = p.hunger
        happyInterval = p.happy
        weight = min(max(weight, p.weight.lowerBound), p.weight.upperBound)
        discipline = TomoRules.startingDiscipline(for: next, disciplineMistakes: disciplineMistakes)
        // §11: mistakes count per stage; each new form starts clean.
        careMistakes = 0
        disciplineMistakes = 0
        lifetimeLeft = p.lifetime
        sicknessesThisForm = 0                              // §10
        if !sick { healthyLeft = Double(p.healthy) }
        napCountdown = nil
        if misbehaviorCountdown == nil || from.stage == .teen {
            misbehaviorCountdown = rng.int(in: misbehaviorRange)
        }
        evolvedAt = clock
        evolvedFrom = from
        events.append(.evolved(from: from, to: next))
    }

    private mutating func depart(_ cause: DepartureCause, events: inout [Event]) {
        // No deaths (Settings): it carries on instead. Old age just stays
        // old; being left empty makes it sick.
        if TomoCareSettings.noDeaths {
            switch cause {
            case .neglect:
                emptyMinutes = 0
                if !sick { getSick(events: &events) }
            case .sickness: sickMinutes = 0
            case .oldAge: oldAgeMistakes = 0
            case .critical: criticalLeft = nil
            }
            return
        }
        phase = .departed
        departureCause = cause
        departedAt = clock
        criticalLeft = nil
        careDeadline = nil
        misbehaving = false
        events.append(.departed(cause))
    }

    // MARK: - What the screen shows

    /// The attention icon (§2, §7, §8). Unlike the classic toy, it stays
    /// lit while a meter is empty, even after the 30 minutes run out (§7).
    /// A real need: everything that lights the attention icon except
    /// misbehaving (which, as on the classic toy, only lights the icon).
    var needsCare: Bool {
        guard phase == .alive else { return false }
        return careDeadline != nil || criticalLeft != nil
            || (asleep && lightsOn && napLeft == nil)
            || (!asleep && (hunger == 0 || happiness == 0))
    }

    var attention: Bool {
        guard phase == .alive else { return false }
        return careDeadline != nil || misbehaving || criticalLeft != nil
            || (asleep && lightsOn && napLeft == nil)
            || (!asleep && (hunger == 0 || happiness == 0))
    }

    /// The poop piles in the room, or out on the grass.
    func piles(outdoors: Bool) -> [Int] {
        if outdoors { return grassPiles ?? Self.noPiles }
        return roomPiles ?? Self.piles(from: poop)
    }

    /// How many poops are in the room, or out on the grass.
    func poop(outdoors: Bool) -> Int { piles(outdoors: outdoors).reduce(0, +) }

    static let noPiles = [0, 0, 0, 0]

    /// `n` poops laid out the way they come: small ones right to left,
    /// then big ones replacing them in the same order (older saves).
    static func piles(from n: Int) -> [Int] {
        let n = min(max(n, 0), TomoRules.maxPoop)
        return (0..<4).map { i in i < n ? (i < n - 4 ? 2 : 1) : 0 }
    }

    private mutating func setPiles(_ p: [Int], outdoors: Bool) {
        if roomPiles == nil { roomPiles = Self.piles(from: poop) }    // an older save: it was all inside
        if outdoors { grassPiles = p } else { roomPiles = p }
        poop = (roomPiles ?? Self.noPiles).reduce(0, +) + (grassPiles ?? Self.noPiles).reduce(0, +)
    }

    /// Where it is now, so new poop lands there (set by the screen).
    mutating func setOutdoors(_ on: Bool) {
        outside = on
    }

    /// Care actions are possible: alive, not in critical condition.
    var canCare: Bool { phase == .alive && criticalLeft == nil }

    var canPlay: Bool { canCare && !asleep && !sick && !misbehaving }

    /// Asleep with the light still on (the bedtime call). A nap doesn't count.
    var wantsLightOff: Bool { phase == .alive && asleep && lightsOn && napLeft == nil }

    /// Doses still to give before it's cured (0 when not sick).
    var dosesLeft: Int { sick ? max(0, character.params.doses - dosesGiven) : 0 }

    // MARK: - Care actions

    enum FoodResult: Equatable, Sendable { case ate, refused }

    /// Devices drawer → "Fill Every Heart": like Fill Hearts on the other
    /// toys, asleep or not. False for a star, or a tomomix that's leaving.
    mutating func fillHearts() -> Bool {
        guard canCare else { return false }
        hunger = TomoRules.maxLevel
        happiness = TomoRules.maxLevel
        careAnswered()
        return true
    }

    /// §5. Refuses when full, sick, asleep or misbehaving.
    mutating func feedMeal() -> FoodResult {
        guard canCare, !asleep, !sick, !misbehaving, hunger < TomoRules.maxLevel else { return .refused }
        hunger += 1
        weight = clampWeight(weight + 1)
        careAnswered()
        return .ate
    }

    /// §5. A snack at full happiness is still eaten, but brings sickness
    /// closer.
    mutating func feedSnack() -> FoodResult {
        guard canCare, !asleep, !sick, !misbehaving else { return .refused }
        if happiness >= TomoRules.maxLevel {
            healthyLeft -= TomoRules.snackSicknessPenalty
        } else {
            happiness += 1
        }
        weight = clampWeight(weight + 2)
        careAnswered()
        return .ate
    }

    mutating func setLights(on: Bool) {
        guard phase == .alive else { return }
        lightsOn = on
        if !on { outside = false }                         // lights out: it goes in
    }

    /// A tap on it. Every `TomoRules.petsPerHeart` taps fill one heart of
    /// happiness (not while asleep, sick or misbehaving, like a snack).
    /// For `TomoRules.petHeartCooldown` after a heart from taps, taps
    /// don't count. Returns true when this tap filled one.
    mutating func pet() -> Bool {
        guard canCare, !asleep, !sick, !misbehaving else { return false }
        if petCoolingDown { return false }
        let n = (pets ?? 0) + 1
        guard n >= TomoRules.petsPerHeart else { pets = n; return false }
        pets = 0
        guard happiness < TomoRules.maxLevel else { return false }
        happiness += 1
        petHeartAt = clock
        careAnswered()
        return true
    }

    /// Taps just filled a heart and won't fill another for a while.
    var petCoolingDown: Bool {
        guard let at = petHeartAt else { return false }
        return clock.timeIntervalSince(at) < TomoRules.petHeartCooldown
    }

    enum MedicineResult: Equatable, Sendable { case notSick, needsMore, cured }

    /// §10. Some characters need 2 or 3 doses.
    mutating func giveMedicine() -> MedicineResult {
        guard canCare, !asleep else { return .notSick }
        guard sick else { return .notSick }
        dosesGiven += 1
        guard dosesGiven >= character.params.doses else { return .needsMore }
        sick = false
        dosesGiven = 0
        sickMinutes = 0
        healthyLeft = Double(character.params.healthy)
        return .cured
    }

    /// §10. Removes all poop in the room, or out on the grass.
    mutating func clean(outdoors: Bool) -> Bool {
        guard canCare, !asleep, poop(outdoors: outdoors) > 0 else { return false }
        setPiles(Self.noPiles, outdoors: outdoors)
        return true
    }

    /// A tap on one pile flings it away. Returns how many poops it was
    /// (0 when there's none there or it can't be cleaned now).
    mutating func cleanPile(_ spot: Int, outdoors: Bool) -> Int {
        var p = piles(outdoors: outdoors)
        guard canCare, !asleep, p.indices.contains(spot), p[spot] > 0 else { return 0 }
        let n = p[spot]
        p[spot] = 0
        setPiles(p, outdoors: outdoors)
        return n
    }

    enum DisciplineResult: Equatable, Sendable { case scolded, noEffect }

    /// §8. Only works during misbehavior.
    mutating func scold() -> DisciplineResult {
        guard canCare, !asleep, misbehaving else { return .noEffect }
        misbehaving = false
        disciplineDeadline = nil
        discipline = min(100, discipline + TomoRules.disciplineStep)
        return .scolded
    }

    /// §6. A finished game (not quit). Returns the happiness steps given.
    @discardableResult
    mutating func finishGame(score: Int) -> Int {
        guard canPlay else { return 0 }
        let reward = TomoRules.gameReward(score: score)
        happiness = min(TomoRules.maxLevel, happiness + reward)
        weight = clampWeight(weight - TomoRules.gameWeightPerRound * max(0, score))
        careAnswered()
        return reward
    }

    private func clampWeight(_ value: Int) -> Int {
        let range = character.params.weight
        return min(max(value, range.lowerBound), range.upperBound)
    }

    /// One step is enough to answer a call (§7).
    private mutating func careAnswered() {
        if hunger > 0 && happiness > 0 { careDeadline = nil }
    }
}
