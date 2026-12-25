package com.fluorescente.tomomix.tomomix

// The app's half of compare_rules.sh. compare_rules.cpp does exactly the same steps.
import java.util.Calendar
import java.util.TimeZone

object R { object string {
    const val baby = 0; const val good_child = 0; const val bad_child = 0
    const val excellent_teen = 0; const val good_teen = 0; const val bad_teen = 0
} }
@Suppress("UNUSED_PARAMETER") fun tr(id: Int) = ""
object GlobalClock { fun tomomixCalendar(): Calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")) }
object TomoCareSettings {
    enum class Difficulty(val pace: Double) { easy(1.5), classic(1.0), hard(0.75) }
    var noDeaths = false
    var difficulty = Difficulty.classic
    fun paced(minutes: Int) = maxOf(1, Math.round(minutes * difficulty.pace).toInt())
}

fun b(v: Boolean) = if (v) 1 else 0

fun main() {
    val out = StringBuilder()
    for (life in 0 until 240) {
        TomoCareSettings.difficulty = TomoCareSettings.Difficulty.entries[life % 3]
        TomoCareSettings.noDeaths = life % 4 == 0
        val dice = TomoRandom((life * 1000 + 7).toULong())
        val care = life % 6 * 20
        var now = 1_766_000_000_000L + life * 3_333_333L
        val p = TomoBrain.new(now, seed = (life * 77 + 1).toULong())
        var steps = 0
        while (steps < 2500 && p.phase != TomoBrain.Phase.departed) {
            steps++
            now += when (dice.int(0..39)) { 0 -> dice.int(100..700) * 60_000L; in 1..12 -> dice.int(1..59) * 1000L; else -> dice.int(1..25) * 60_000L }
            if (dice.int(0..99) == 0) { val gap = dice.int(1..900) * 60_000L; now += gap; p.skipPause(now) }
            if (dice.int(0..199) == 0) { p.shiftClock(-3_600_000L); now -= 3_600_000L }
            val ev = p.advance(now)
            var got = 0
            if (p.phase == TomoBrain.Phase.star) got += b(p.hurryStar(now))
            if (dice.int(0..99) < 3 + care) {
                if (p.wantsLightOff) p.setLights(false)
                while (p.hunger < 4 && p.feedMeal() == TomoBrain.FoodResult.ate) got++
                while (p.happiness < 4 && p.feedSnack() == TomoBrain.FoodResult.ate) got++
                if (p.sick) got += p.giveMedicine().ordinal
                got += b(p.clean(dice.int(0..1) == 1))
                if (dice.int(0..99) < life % 4 * 33) got += 1 - p.scold().ordinal
            }
            when (dice.int(0..9)) {
                0 -> got += 10 * p.finishGame(dice.int(0..5))
                1 -> got += p.cleanPile(dice.int(0..3), dice.int(0..1) == 1)
                2 -> repeat(12) { got += b(p.pet()) }
                3 -> p.setOutdoors(dice.int(0..1) == 1 && !p.asleep && p.lightsOn)
                4 -> got += b(p.feedSnack() == TomoBrain.FoodResult.ate)
                5 -> if (dice.int(0..5) == 0) p.setLights(!p.lightsOn)
            }
            out.append("$life $steps ${ev.size} ${p.character.ordinal} ${p.phase.ordinal} ${p.clock} ${p.birthTime} ${p.rng.state} ${p.ageYears} ")
            out.append("${p.weight} ${p.hunger} ${p.happiness} ${p.discipline} ${p.careMistakes} ${p.disciplineMistakes} ${p.hungerInterval} ${p.happyInterval} ")
            out.append("${p.hungerCountdown} ${p.happyCountdown} ${p.careDeadline ?: -1} ${p.misbehaviorCountdown ?: -1} ${b(p.misbehaving)} ${p.disciplineDeadline ?: -1} ")
            out.append("${p.poopCountdown} ${p.piles(false).joinToString("")} ${p.piles(true).joinToString("")} ${Math.floor(p.healthyLeft * 1000 + 0.5).toLong()} ${b(p.sick)} ${p.dosesGiven} ")
            out.append("${p.sicknessesThisForm} ${p.sickMinutes} ${p.criticalLeft ?: -1} ${p.emptyMinutes} ${p.lifetimeLeft} ${b(p.isOld)} ${p.oldAgeMistakes} ${b(p.asleep)} ")
            out.append("${b(p.lightsOn)} ${p.napCountdown ?: -1} ${p.napLeft ?: -1} ${p.bedtimeMinutes} ${b(p.bedtimeMistakeCounted)} ${p.evolvedAt ?: -1} ")
            out.append("${b(p.attention)}${b(p.needsCare)}${b(p.petCoolingDown)}${b(p.canPlay)} $got${if (p.phase == TomoBrain.Phase.departed) " END ${p.departureCause!!.ordinal}" else ""}\n")
        }
    }
    print(out)
}
