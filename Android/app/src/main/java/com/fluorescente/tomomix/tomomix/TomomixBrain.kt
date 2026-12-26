package com.fluorescente.tomomix.tomomix

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import com.fluorescente.tomomix.TomomixApp
import kotlinx.serialization.Serializable
import java.util.Calendar
import kotlin.random.Random

/** Tomomix's own options (iOS TomoCareSettings). */
object TomoCareSettings {
    private val prefs get() = TomomixApp.instance.getSharedPreferences("tomomix", 0)

    enum class Difficulty(val label: String, val pace: Double) { easy(tr(R.string.easy), 1.5), classic(tr(R.string.classic), 1.0), hard(tr(R.string.hard), 0.75) }

    var noDeaths: Boolean
        get() = prefs.getBoolean("tomomix.noDeaths", false)
        set(v) { prefs.edit().putBoolean("tomomix.noDeaths", v).apply() }

    /** Short words on screen: what it needs and why it says no (on by default). */
    var hints: Boolean
        get() = prefs.getBoolean("tomomix.hints", true)
        set(v) { prefs.edit().putBoolean("tomomix.hints", v).apply() }

    var notifications: Boolean
        get() = prefs.getBoolean("tomomix.notifications", true)
        set(v) { prefs.edit().putBoolean("tomomix.notifications", v).apply() }

    var difficulty: Difficulty
        get() = prefs.getString("tomomix.difficulty", null)?.let { s -> Difficulty.entries.firstOrNull { it.name == s } } ?: Difficulty.classic
        set(v) { prefs.edit().putString("tomomix.difficulty", v.name).apply() }

    /** Settings > Growth Chart: the characters turned over so far. */
    var chartRevealed: Set<String>
        get() = prefs.getStringSet("tomomix.chartRevealed", null)?.toSet() ?: emptySet()
        set(v) { prefs.edit().putStringSet("tomomix.chartRevealed", v).apply() }

    fun paced(minutes: Int) = maxOf(1, Math.round(minutes * difficulty.pace).toInt())
}

/**
 * The pet itself: a pure, minute-stepped simulation (port of TomomixBrain.swift).
 * No UI, no timers: [advance] replays whatever minutes passed.
 */
@Serializable
class TomoBrain(
    var rng: TomoRandom,
    var clock: Long,
    var bornAt: Long,
) {
    enum class Phase { star, alive, departed }
    enum class DepartureCause { neglect, sickness, critical, oldAge }
    enum class CallKind { hunger, happiness, bedtime, misbehavior, critical }

    sealed class Event {
        data object Born : Event()
        data class Evolved(val from: TomoCharacter, val to: TomoCharacter) : Event()
        data class CallStarted(val kind: CallKind) : Event()
        data object CareMistake : Event()
        data object DisciplineMistake : Event()
        /** A new poop, on that floor spot (see [piles]). */
        data class Pooped(val spot: Int) : Event()
        data object GotSick : Event()
        data object BecameOld : Event()
        data object FellAsleep : Event()
        data object WokeUp : Event()
        data class Departed(val cause: DepartureCause) : Event()
    }

    var phase = Phase.star; private set
    var character = TomoCharacter.baby; private set
    var departureCause: DepartureCause? = null; private set
    var departedAt: Long? = null; private set
    var ageYears = 0; private set
    /** Minutes lived, asleep or awake, toward the next year (§9). Paused
     *  time is skipped. null in older saves, which start counting from now. */
    private var yearMinutes: Int? = null
    var evolvedAt: Long? = null; private set
    var evolvedFrom: TomoCharacter? = null; private set
    var weight = 5; private set
    var hunger = 0; private set
    var happiness = 0; private set
    var discipline = 0; private set
    var careMistakes = 0; private set
    var disciplineMistakes = 0; private set
    var hungerInterval = 3; private set
    var happyInterval = 4; private set
    var hungerCountdown = 1; private set
    var happyCountdown = 2; private set
    var careDeadline: Int? = null; private set
    var misbehaviorCountdown: Int? = null; private set
    var misbehaving = false; private set
    var disciplineDeadline: Int? = null; private set
    var poop = 0; private set
    var poopCountdown = TomoRules.firstPoop; private set
    /**
     * The poop on the floor's four spots, right to left (see PoopPile):
     * 0 none, 1 small, 2 big (two poops). The room and the grass each have
     * their own; [poop] counts both. null in older saves, where all of
     * [poop] was in the room.
     */
    private var roomPiles: List<Int>? = null
    private var grassPiles: List<Int>? = null
    /** Out on the grass, so new poop lands there. The screen keeps it up to date; it always goes back in to sleep or when the light goes off. */
    private var outside: Boolean? = null
    /** Taps on it since its last heart from them ([pet]). */
    private var pets: Int? = null
    /** When taps last filled a heart, on its clock (null in older saves). */
    private var petHeartAt: Long? = null
    var healthyLeft = 45.0; private set
    var sick = false; private set
    var dosesGiven = 0; private set
    var sicknessesThisForm = 0; private set
    var sickMinutes = 0; private set
    var criticalLeft: Int? = null; private set
    var emptyMinutes = 0; private set
    var lifetimeLeft = 60; private set
    var isOld = false; private set
    var oldAgeMistakes = 0; private set
    var asleep = false; private set
    var lightsOn = true; private set
    var napCountdown: Int? = null; private set
    var napLeft: Int? = null; private set
    var bedtimeMinutes = 0; private set
    var bedtimeMistakeCounted = false; private set

    companion object {
        val noPiles = listOf(0, 0, 0, 0)

        /** n poops laid out the way they come: small ones right to left, then big ones replacing them in the same order (older saves). */
        fun piles(from: Int): List<Int> {
            val n = from.coerceIn(0, TomoRules.maxPoop)
            return (0 until 4).map { i -> if (i < n) (if (i < n - 4) 2 else 1) else 0 }
        }

        /** A new shooting star, landing at [now]. It's born [wait] seconds later (15 for the very first one, 30 after that). */
        fun new(now: Long, wait: Double = TomoRules.starPulseSeconds, seed: ULong = Random.nextLong().toULong()) =
            TomoBrain(TomoRandom(seed), now, now + (wait * 1000).toLong()).also { it.starSeconds = wait }
    }

    /** How long its star pulses from landing to birth (null in older saves: 30). */
    private var starSeconds: Double? = null
    /** Taps on the pulsing star, each a second off its wait (null: none). */
    private var starTaps: Int? = null

    val starWait get() = starSeconds ?: TomoRules.starPulseSeconds

    /** Seconds since its star landed at [now] (taps don't move this). */
    fun sinceLanding(now: Long) = starWait - (starTaps ?: 0) - (bornAt - now) / 1000.0

    /** A tap on the pulsing star: it's born a second sooner. Not in its last moments (the hop and burst), and not before it has landed. */
    fun hurryStar(now: Long): Boolean {
        val left = (bornAt - now) / 1000.0
        if (phase != Phase.star || left <= TomoRules.starHurryFloor || left > starWait) return false
        bornAt -= 1000
        starTaps = (starTaps ?: 0) + 1
        return true
    }

    val birthTime get() = bornAt

    fun shiftClock(deltaMs: Long) { clock += deltaMs; bornAt += deltaMs; petHeartAt = petHeartAt?.plus(deltaMs) }

    /**
     * Jumps over paused time without living through it. Lands one minute
     * short of [to], so the very next advance() steps one real minute and
     * runs the usual checks (bedtime, waking up) right away. Landing exactly
     * on [to] left a pet paused overnight asleep for up to a minute after
     * unpausing in the afternoon.
     */
    fun skipPause(to: Long) {
        val target = to - 60_000
        val gap = target - clock
        if (gap <= 0) return
        clock = target
        if (phase == Phase.star) bornAt += gap
    }

    private fun beBorn(ev: MutableList<Event>) {
        val p = TomoCharacter.baby.params
        phase = Phase.alive
        character = TomoCharacter.baby
        ageYears = 0
        yearMinutes = 0
        weight = p.weight.first
        hunger = 0; happiness = 0; discipline = 0
        hungerInterval = p.hunger; happyInterval = p.happy
        hungerCountdown = 1; happyCountdown = 2
        healthyLeft = p.healthy.toDouble()
        lifetimeLeft = p.lifetime
        napCountdown = TomoRules.babyNapAfter
        poopCountdown = TomoRules.firstPoop
        lightsOn = true
        ev += Event.Born
        careDeadline = TomoCareSettings.paced(TomoRules.careDeadline)
        ev += Event.CallStarted(CallKind.hunger)
    }

    fun advance(target: Long): List<Event> {
        val ev = mutableListOf<Event>()
        if (phase == Phase.star) {
            if (target < bornAt) return ev
            clock = bornAt
            beBorn(ev)
        }
        // Its hours are Global Clock's (Tomomix has no clock of its own).
        val cal = com.fluorescente.tomomix.data.GlobalClock.tomomixCalendar()
        // A Clock setting just changed its hours: sleep or wake now rather
        // than at the next whole minute. (Otherwise this matches what the
        // last minute already decided, so nothing happens.)
        if (phase == Phase.alive && criticalLeft == null && character.stage != TomoCharacter.Stage.baby) {
            cal.timeInMillis = clock
            val night = isSleepTime(clock, cal)
            if (night && !asleep) fallAsleep(ev)
            if (!night && asleep && napLeft == null) wakeUp(ev)
        }
        while (phase == Phase.alive && target - clock >= 60_000) {
            clock += 60_000
            stepMinute(cal, ev)
        }
        return ev
    }

    private fun stepMinute(cal: Calendar, ev: MutableList<Event>) {
        // §9: it ages gradually, one year every few hours of its life.
        val lived = (yearMinutes ?: 0) + 1
        if (lived >= TomoRules.minutesPerYear) { ageYears += 1; yearMinutes = 0 } else yearMinutes = lived

        criticalLeft?.let { left ->
            criticalLeft = left - 1
            if (left - 1 <= 0) depart(DepartureCause.critical, ev)
            return
        }
        if (character.stage != TomoCharacter.Stage.baby) {
            val night = isSleepTime(clock, cal)
            if (night && !asleep) fallAsleep(ev)
            if (!night && asleep) wakeUp(ev)
        }
        if (asleep) sleepMinute(ev) else awakeMinute(ev)
    }

    fun isSleepTime(at: Long, cal: Calendar = com.fluorescente.tomomix.data.GlobalClock.tomomixCalendar()): Boolean {
        val p = character.params
        val wake = p.wake ?: return false
        val sleep = p.sleep ?: return false
        cal.timeInMillis = at
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return if (sleep > wake) (hour >= sleep || hour < wake) else (hour >= sleep && hour < wake)
    }

    private fun fallAsleep(ev: MutableList<Event>) {
        asleep = true
        bedtimeMinutes = 0
        bedtimeMistakeCounted = false
        outside = false                                    // it sleeps in the room
        ev += Event.FellAsleep
        if (lightsOn) ev += Event.CallStarted(CallKind.bedtime)
    }

    private fun wakeUp(ev: MutableList<Event>) {
        asleep = false
        napLeft = null
        lightsOn = true
        if (isOld) {
            hungerInterval = maxOf(TomoRules.oldAgeIntervalFloor, hungerInterval - hungerInterval / 4)
            happyInterval = maxOf(TomoRules.oldAgeIntervalFloor, happyInterval - happyInterval / 4)
        }
        ev += Event.WokeUp
        // §11, §12: an evolution or old age that came due during sleep happens now.
        if (lifetimeLeft <= 0) {
            if (character.stage != TomoCharacter.Stage.adult) evolve(ev)
            else if (!isOld) { isOld = true; ev += Event.BecameOld }
        }
    }

    private fun sleepMinute(ev: MutableList<Event>) {
        // §11, §12: sleep counts toward lifetime (classic P1/P2), but it
        // never evolves or grows old in its sleep; that waits for wake-up.
        if (lifetimeLeft > 0) lifetimeLeft -= 1
        napLeft?.let { left ->
            if (left <= 1) wakeUp(ev) else napLeft = left - 1
            return
        }
        if (lightsOn) {
            bedtimeMinutes += 1
            if (bedtimeMinutes >= TomoRules.bedtimeDeadline && !bedtimeMistakeCounted) {
                bedtimeMistakeCounted = true
                addCareMistake(ev)
            }
        }
    }

    private fun awakeMinute(ev: MutableList<Event>) {
        napCountdown?.let { left ->
            if (left <= 1) {
                napCountdown = null
                napLeft = TomoRules.babyNapLength
                asleep = true
                ev += Event.FellAsleep
                return
            }
            napCountdown = left - 1
        }
        hungerCountdown -= 1
        if (hungerCountdown <= 0) {
            hungerCountdown = rng.wobble(TomoCareSettings.paced(hungerInterval))
            dropMeter(true, ev)
        }
        happyCountdown -= 1
        if (happyCountdown <= 0) {
            happyCountdown = rng.wobble(TomoCareSettings.paced(happyInterval))
            dropMeter(false, ev)
        }
        careDeadline?.let { left ->
            if (hunger > 0 && happiness > 0) careDeadline = null
            else if (left <= 1) {
                careDeadline = null
                addCareMistake(ev)
                if (phase != Phase.alive) return
            } else careDeadline = left - 1
        }
        if (misbehaving) disciplineDeadline?.let { left ->
            if (left <= 1) {
                misbehaving = false
                disciplineDeadline = null
                disciplineMistakes = minOf(TomoRules.mistakeCap, disciplineMistakes + 1)
                ev += Event.DisciplineMistake
            } else disciplineDeadline = left - 1
        }
        poopCountdown -= 1
        if (poopCountdown <= 0) {
            poopCountdown = if (character == TomoCharacter.baby) TomoRules.babyPoopEvery else TomoRules.poopEvery
            // In whichever room it's in: a free spot first (right to left),
            // then a small one turns big. Up to maxPoop in each room.
            val there = outside == true
            val p = piles(there).toMutableList()
            val spot = p.indexOf(0).takeIf { it >= 0 } ?: p.indexOf(1)
            if (poop(there) < TomoRules.maxPoop && spot >= 0) {
                p[spot] += 1
                setPiles(p, there)
                ev += Event.Pooped(spot)
            }
        }
        if (hunger == 0 || happiness == 0) {
            emptyMinutes += 1
            if (emptyMinutes >= TomoRules.emptyMeterDeath) { depart(DepartureCause.neglect, ev); return }
        } else emptyMinutes = 0
        if (sick) {
            sickMinutes += 1
            if (sickMinutes >= TomoRules.untreatedSicknessDeath) { depart(DepartureCause.sickness, ev); return }
        } else {
            healthyLeft -= (1 + TomoRules.poopSicknessSpeedup * poop) / TomoCareSettings.difficulty.pace
            if (healthyLeft <= 0) {
                getSick(ev)
                if (criticalLeft != null) return
            }
        }
        lifetimeLeft -= 1
        if (lifetimeLeft <= 0) {
            if (character.stage == TomoCharacter.Stage.adult) {
                if (!isOld) { isOld = true; ev += Event.BecameOld }
            } else evolve(ev)
        }
    }

    private fun dropMeter(isHunger: Boolean, ev: MutableList<Event>) {
        val before = if (isHunger) hunger else happiness
        if (before > 0) {
            if (isHunger) hunger -= 1 else happiness -= 1
            if (before - 1 > 0) { countMisbehaviorDrop(ev); return }
        }
        if (careDeadline == null) {
            careDeadline = TomoCareSettings.paced(TomoRules.careDeadline)
            ev += Event.CallStarted(if (isHunger) CallKind.hunger else CallKind.happiness)
        }
    }

    private fun countMisbehaviorDrop(ev: MutableList<Event>) {
        var left = misbehaviorCountdown ?: return
        if (misbehaving || discipline >= 100) return
        left -= 1
        if (left <= 0) {
            misbehaving = true
            disciplineDeadline = TomoCareSettings.paced(TomoRules.disciplineDeadline)
            ev += Event.CallStarted(CallKind.misbehavior)
            left = rng.int(misbehaviorRange)
        }
        misbehaviorCountdown = left
    }

    private val misbehaviorRange
        get() = if (character.stage == TomoCharacter.Stage.adult) TomoRules.adultMisbehavior else TomoRules.childTeenMisbehavior

    private fun addCareMistake(ev: MutableList<Event>) {
        careMistakes = minOf(TomoRules.mistakeCap, careMistakes + 1)
        ev += Event.CareMistake
        if (isOld) {
            oldAgeMistakes += 1
            if (oldAgeMistakes >= TomoRules.oldAgeMistakesDeath) depart(DepartureCause.oldAge, ev)
        }
    }

    private fun getSick(ev: MutableList<Event>) {
        sick = true
        dosesGiven = 0
        sickMinutes = 0
        sicknessesThisForm += 1
        ev += Event.GotSick
        if (sicknessesThisForm >= TomoRules.sicknessesBeforeCritical && !TomoCareSettings.noDeaths) {
            criticalLeft = TomoRules.criticalMinutes
            ev += Event.CallStarted(CallKind.critical)
        }
    }

    private fun evolve(ev: MutableList<Event>) {
        val from = character
        val next = when (from.stage) {
            TomoCharacter.Stage.baby -> TomoRules.child(careMistakes)
            TomoCharacter.Stage.child -> TomoRules.teen(careMistakes)
            TomoCharacter.Stage.teen -> TomoRules.adult(careMistakes, disciplineMistakes)
            TomoCharacter.Stage.adult -> return
        }
        val p = next.params
        character = next
        hungerInterval = p.hunger
        happyInterval = p.happy
        weight = weight.coerceIn(p.weight.first, p.weight.last)
        discipline = TomoRules.startingDiscipline(next, disciplineMistakes)
        // §11: mistakes count per stage; each new form starts clean.
        careMistakes = 0
        disciplineMistakes = 0
        lifetimeLeft = p.lifetime
        sicknessesThisForm = 0
        if (!sick) healthyLeft = p.healthy.toDouble()
        napCountdown = null
        if (misbehaviorCountdown == null || from.stage == TomoCharacter.Stage.teen) {
            misbehaviorCountdown = rng.int(misbehaviorRange)
        }
        evolvedAt = clock
        evolvedFrom = from
        ev += Event.Evolved(from, next)
    }

    private fun depart(cause: DepartureCause, ev: MutableList<Event>) {
        if (TomoCareSettings.noDeaths) {
            when (cause) {
                DepartureCause.neglect -> { emptyMinutes = 0; if (!sick) getSick(ev) }
                DepartureCause.sickness -> sickMinutes = 0
                DepartureCause.oldAge -> oldAgeMistakes = 0
                DepartureCause.critical -> criticalLeft = null
            }
            return
        }
        phase = Phase.departed
        departureCause = cause
        departedAt = clock
        criticalLeft = null
        careDeadline = null
        misbehaving = false
        ev += Event.Departed(cause)
    }

    val needsCare: Boolean
        get() = phase == Phase.alive && (careDeadline != null || criticalLeft != null ||
            (asleep && lightsOn && napLeft == null) || (!asleep && (hunger == 0 || happiness == 0)))

    val attention: Boolean
        get() = phase == Phase.alive && (careDeadline != null || misbehaving || criticalLeft != null ||
            (asleep && lightsOn && napLeft == null) || (!asleep && (hunger == 0 || happiness == 0)))

    /** The poop piles in the room, or out on the grass. */
    fun piles(outdoors: Boolean): List<Int> =
        if (outdoors) grassPiles ?: noPiles else roomPiles ?: piles(from = poop)

    /** How many poops are in the room, or out on the grass. */
    fun poop(outdoors: Boolean): Int = piles(outdoors).sum()

    private fun setPiles(p: List<Int>, outdoors: Boolean) {
        if (roomPiles == null) roomPiles = piles(from = poop)    // an older save: it was all inside
        if (outdoors) grassPiles = p else roomPiles = p
        poop = (roomPiles ?: noPiles).sum() + (grassPiles ?: noPiles).sum()
    }

    /** Where it is now, so new poop lands there (set by the screen). */
    fun setOutdoors(on: Boolean) { outside = on }

    val canCare get() = phase == Phase.alive && criticalLeft == null
    val canPlay get() = canCare && !asleep && !sick && !misbehaving

    /** Asleep with the light still on (the bedtime call). A nap doesn't count. */
    val wantsLightOff get() = phase == Phase.alive && asleep && lightsOn && napLeft == null

    /** Doses still to give before it's cured (0 when not sick). */
    val dosesLeft get() = if (sick) maxOf(0, character.params.doses - dosesGiven) else 0

    enum class FoodResult { ate, refused }

    /** Devices drawer → "Fill Every Heart": like Fill Hearts on the other toys, asleep or not.
     *  False for a star, or a tomomix that's leaving. */
    fun fillHearts(): Boolean {
        if (!canCare) return false
        hunger = TomoRules.maxLevel
        happiness = TomoRules.maxLevel
        careAnswered()
        return true
    }

    fun feedMeal(): FoodResult {
        if (!canCare || asleep || sick || misbehaving || hunger >= TomoRules.maxLevel) return FoodResult.refused
        hunger += 1
        weight = clampWeight(weight + 1)
        careAnswered()
        return FoodResult.ate
    }

    fun feedSnack(): FoodResult {
        if (!canCare || asleep || sick || misbehaving) return FoodResult.refused
        if (happiness >= TomoRules.maxLevel) healthyLeft -= TomoRules.snackSicknessPenalty else happiness += 1
        weight = clampWeight(weight + 2)
        careAnswered()
        return FoodResult.ate
    }

    fun setLights(on: Boolean) {
        if (phase != Phase.alive) return
        lightsOn = on
        if (!on) outside = false                           // lights out: it goes in
    }

    /**
     * A tap on it. Every TomoRules.petsPerHeart taps fill one heart of
     * happiness (not while asleep, sick or misbehaving, like a snack).
     * For TomoRules.petHeartCooldownMs after a heart from taps, taps
     * don't count. Returns true when this tap filled one.
     */
    fun pet(): Boolean {
        if (!canCare || asleep || sick || misbehaving) return false
        if (petCoolingDown) return false
        val n = (pets ?: 0) + 1
        if (n < TomoRules.petsPerHeart) { pets = n; return false }
        pets = 0
        if (happiness >= TomoRules.maxLevel) return false
        happiness += 1
        petHeartAt = clock
        careAnswered()
        return true
    }

    /** Taps just filled a heart and won't fill another for a while. */
    val petCoolingDown: Boolean
        get() = petHeartAt?.let { clock - it < TomoRules.petHeartCooldownMs } ?: false

    enum class MedicineResult { notSick, needsMore, cured }

    fun giveMedicine(): MedicineResult {
        if (!canCare || asleep || !sick) return MedicineResult.notSick
        dosesGiven += 1
        if (dosesGiven < character.params.doses) return MedicineResult.needsMore
        sick = false
        dosesGiven = 0
        sickMinutes = 0
        healthyLeft = character.params.healthy.toDouble()
        return MedicineResult.cured
    }

    /** §10. Removes all poop in the room, or out on the grass. */
    fun clean(outdoors: Boolean): Boolean {
        if (!canCare || asleep || poop(outdoors) <= 0) return false
        setPiles(noPiles, outdoors)
        return true
    }

    /** A tap on one pile flings it away. Returns how many poops it was (0 when there's none there or it can't be cleaned now). */
    fun cleanPile(spot: Int, outdoors: Boolean): Int {
        val p = piles(outdoors).toMutableList()
        if (!canCare || asleep || spot !in p.indices || p[spot] <= 0) return 0
        val n = p[spot]
        p[spot] = 0
        setPiles(p, outdoors)
        return n
    }

    enum class DisciplineResult { scolded, noEffect }

    fun scold(): DisciplineResult {
        if (!canCare || asleep || !misbehaving) return DisciplineResult.noEffect
        misbehaving = false
        disciplineDeadline = null
        discipline = minOf(100, discipline + TomoRules.disciplineStep)
        return DisciplineResult.scolded
    }

    fun finishGame(score: Int): Int {
        if (!canPlay) return 0
        val reward = TomoRules.gameReward(score)
        happiness = minOf(TomoRules.maxLevel, happiness + reward)
        weight = clampWeight(weight - TomoRules.gameWeightPerRound * maxOf(0, score))
        careAnswered()
        return reward
    }

    private fun clampWeight(v: Int): Int { val r = character.params.weight; return v.coerceIn(r.first, r.last) }

    private fun careAnswered() { if (hunger > 0 && happiness > 0) careDeadline = null }
}
