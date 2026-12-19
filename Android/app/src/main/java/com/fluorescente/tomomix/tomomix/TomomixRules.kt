package com.fluorescente.tomomix.tomomix

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import kotlinx.serialization.Serializable

/** Port of TomomixRules.swift (the rulebook's numbers; see Docs/Tomomix/Rulebook.md). */
@Serializable
enum class TomoCharacter {
    baby,
    childGood, childBad,
    teenExcellent, teenGood, teenBad,
    adult1A, adult1B, adult1C, adult1D,
    adult2A, adult2B, adult2C, adult2D,
    adult3A, adult3B, adult3C, adult3D;

    enum class Stage { baby, child, teen, adult }

    val stage: Stage
        get() = when (this) {
            baby -> Stage.baby
            childGood, childBad -> Stage.child
            teenExcellent, teenGood, teenBad -> Stage.teen
            else -> Stage.adult
        }

    val label: String
        get() = when (this) {
            baby -> tr(R.string.baby)
            childGood -> tr(R.string.good_child)
            childBad -> tr(R.string.bad_child)
            teenExcellent -> tr(R.string.excellent_teen)
            teenGood -> tr(R.string.good_teen)
            teenBad -> tr(R.string.bad_teen)
            else -> name.removePrefix("adult")
        }

    val params: TomoParams
        get() = when (this) {
            baby -> TomoParams(null, null, 3, 4, 5..5, 2, 45, 60, 4)
            childGood, childBad -> TomoParams(9, 20, 50, 60, 10..99, 2, 990, 1380, 4)
            teenExcellent -> TomoParams(9, 21, 75, 85, 20..99, 2, 1656, 2220, 2)
            teenGood -> TomoParams(9, 21, 75, 85, 20..99, 2, 1158, 1800, 2)
            teenBad -> TomoParams(9, 21, 75, 85, 20..99, 2, 660, 1380, 4)
            adult1A -> TomoParams(9, 22, 81, 91, 30..99, 1, 3900, 7560, 2)
            adult1B -> TomoParams(9, 22, 81, 91, 30..99, 1, 2808, 5760, 2)
            adult1C, adult1D -> TomoParams(11, 23, 55, 65, 30..99, 1, 2592, 5760, 2)
            adult2A -> TomoParams(9, 22, 70, 80, 25..99, 2, 2535, 5220, 2)
            adult2B -> TomoParams(9, 22, 70, 80, 25..99, 2, 1989, 4320, 2)
            adult2C -> TomoParams(10, 22, 57, 67, 20..99, 2, 1476, 3660, 2)
            adult2D -> TomoParams(10, 22, 50, 57, 25..99, 2, 1626, 4320, 2)
            adult3A, adult3B -> TomoParams(9, 22, 60, 70, 20..99, 2, 1170, 2880, 2)
            adult3C -> TomoParams(9, 22, 60, 70, 10..99, 3, 360, 1440, 4)
            adult3D -> TomoParams(10, 22, 45, 50, 20..99, 2, 660, 2880, 2)
        }
}

data class TomoParams(
    val wake: Int?, val sleep: Int?, val hunger: Int, val happy: Int, val weight: IntRange,
    val doses: Int, val healthy: Int, val lifetime: Int, val bites: Int,
)

object TomoRules {
    const val starPulseSeconds = 15.0
    /** A tap takes a second off the star's wait, but never once it has less than this left (its hop and burst play out as usual). */
    const val starHurryFloor = 2.9
    const val birthIntroSeconds = 5.0
    const val maxLevel = 4
    const val disciplineStep = 10
    const val timerWobble = 0.2
    const val babyNapAfter = 40
    const val babyNapLength = 5
    const val careDeadline = 30
    const val bedtimeDeadline = 60
    const val disciplineDeadline = 30
    val childTeenMisbehavior = 5..7
    val adultMisbehavior = 6..8
    const val firstPoop = 15
    const val babyPoopEvery = 25
    const val poopEvery = 180
    const val maxPoop = 8
    const val poopSicknessSpeedup = 0.25
    /** Taps on it that fill one heart of happiness. */
    const val petsPerHeart = 10
    /** After taps fill a heart, taps don't count toward the next one for this long (ms of its clock). It still hops for joy. */
    const val petHeartCooldownMs = 15 * 60_000L
    const val snackSicknessPenalty = 15.0
    const val sicknessesBeforeCritical = 3
    const val criticalMinutes = 10
    const val emptyMeterDeath = 720
    const val untreatedSicknessDeath = 350
    const val oldAgeMistakesDeath = 5
    const val oldAgeIntervalFloor = 10
    const val mistakeCap = 15
    const val minutesPerYear = 240   // §9: 6 years a day
    const val gameRounds = 5
    const val gameIdleSeconds = 5.0
    const val gameResultSeconds = 2.5
    const val gameWeightPerRound = 2

    fun gameReward(score: Int) = when (score) { 5 -> 3; 3, 4 -> 2; 1, 2 -> 1; else -> 0 }

    fun child(careMistakes: Int) = if (careMistakes == 0) TomoCharacter.childGood else TomoCharacter.childBad

    fun tier(careMistakes: Int) = when (careMistakes) { in 0..2 -> 1; in 3..5 -> 2; else -> 3 }

    fun teen(careMistakes: Int) =
        listOf(TomoCharacter.teenExcellent, TomoCharacter.teenGood, TomoCharacter.teenBad)[tier(careMistakes) - 1]

    fun adult(careMistakes: Int, disciplineMistakes: Int): TomoCharacter {
        val type = when (disciplineMistakes) { 0 -> 0; 1 -> 1; 2, 3 -> 2; else -> 3 }
        val table = listOf(
            listOf(TomoCharacter.adult1A, TomoCharacter.adult1B, TomoCharacter.adult1C, TomoCharacter.adult1D),
            listOf(TomoCharacter.adult2A, TomoCharacter.adult2B, TomoCharacter.adult2C, TomoCharacter.adult2D),
            listOf(TomoCharacter.adult3A, TomoCharacter.adult3B, TomoCharacter.adult3C, TomoCharacter.adult3D),
        )
        return table[tier(careMistakes) - 1][type]
    }

    fun startingDiscipline(c: TomoCharacter, disciplineMistakes: Int): Int = when (c.stage) {
        TomoCharacter.Stage.baby, TomoCharacter.Stage.child -> 0
        TomoCharacter.Stage.teen -> if (disciplineMistakes <= 2) 50 else 0
        TomoCharacter.Stage.adult -> when (c) {
            TomoCharacter.adult1A, TomoCharacter.adult2A, TomoCharacter.adult3A -> 100
            TomoCharacter.adult1B, TomoCharacter.adult2B, TomoCharacter.adult3B -> 80
            TomoCharacter.adult1C, TomoCharacter.adult2C, TomoCharacter.adult3C -> 20
            else -> 0
        }
    }
}

/** SplitMix64, identical to the iOS TomoRandom so a shared seed plays the same. */
@Serializable
data class TomoRandom(var state: ULong) {
    fun next(): ULong {
        state += 0x9E3779B97F4A7C15uL
        var z = state
        z = (z xor (z shr 30)) * 0xBF58476D1CE4E5B9uL
        z = (z xor (z shr 27)) * 0x94D049BB133111EBuL
        return z xor (z shr 31)
    }

    fun unit(): Double = (next() shr 11).toDouble() / (1uL shl 53).toDouble()

    fun int(range: IntRange): Int = range.first + (next() % (range.last - range.first + 1).toULong()).toInt()

    fun wobble(minutes: Int): Int {
        val factor = 1 + (unit() * 2 - 1) * TomoRules.timerWobble
        return maxOf(1, Math.round(minutes * factor).toInt())
    }
}
