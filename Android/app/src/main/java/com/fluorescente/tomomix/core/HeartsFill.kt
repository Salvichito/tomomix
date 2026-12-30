package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Devices drawer → "Fill Every Heart" (Premium): hunger and happiness to full
 * on every pet that isn't archived. The page on screen fills its own
 * ([Gallery.fillEveryHeart]); the others are noted here as owed, and
 * [ForegroundCatchUp] fills each one's save right after catching it up, or
 * its page does if it's opened first. Filling before the time away was
 * played would only empty them again. iOS: HeartsFill.
 */
object HeartsFill {
    enum class Outcome {
        FILLED,
        /** An egg, a pet that's gone, or no pet yet. */
        NOTHING_TO_FILL,
        /** Its time away isn't over: still owed. */
        BEHIND,
    }

    /** Played after filling, so the toy sees it and puts its call out. */
    private const val SETTLE_SECS = 3.0
    /** Left waiting longer than this (another device took it), it's dropped: nobody expects it anymore. */
    private const val PATIENCE_MS = 12 * 3600_000L

    fun owes(id: String) = Settings.heartsOwedSince(id)?.let { System.currentTimeMillis() - it < PATIENCE_MS } ?: false
    fun set(id: String, owed: Boolean) {
        if (owed || Settings.heartsOwedSince(id) != null) Settings.setHeartsOwedSince(id, if (owed) System.currentTimeMillis() else null)
    }

    /** It has been played, and here: not one another synced device holds. */
    fun canFill(d: TamaDevice): Boolean {
        val played = if (d.family == Family.J2ME) File(Paths.saves, d.id + ".j2me").exists() else Settings.caughtUpTo(d.id) != null
        return played && Paths.rom(d.id).exists() && Sync.mayRunInBackground(d.id)
    }

    /** Fills an owed pet and saves it. [e] is booted and saved, as far as it could be caught up. */
    fun fill(d: TamaDevice, e: NativeEngine) = finish(d, fillAndSave(d, e))

    private fun fillAndSave(d: TamaDevice, e: NativeEngine): Outcome {
        val paused = Settings.isPaused(d.id)
        val savedAt = Settings.caughtUpTo(d.id)
        // A paused pet's clock stands still, so it's never behind.
        if (!paused && savedAt != null && System.currentTimeMillis() - savedAt > 120_000) return Outcome.BEHIND
        val ran = e.fillHeartsClosed()
        if (ran < 0) return if (ran == -2.0) Outcome.BEHIND else Outcome.NOTHING_TO_FILL
        e.takeCatchUpCall()
        e.takeCatchUpAgain()
        val total = ran + e.catchUp(SETTLE_SECS, 5.0)
        if (!e.save()) return Outcome.BEHIND
        if (!paused && savedAt != null) Settings.setCaughtUpTo(d.id, savedAt + (total * 1000).toLong())
        // The color ones only sing: the drawer's mark for the call this answered goes out,
        // unless it keeps calling for something else. (The others' icons say so.)
        val called = e.takeCatchUpCall()
        val again = e.takeCatchUpAgain()
        if (PetCalls.isHeard(d)) PetCalls.set(d.id, called || again)
        return Outcome.FILLED
    }

    /** Tamagotchi Monster, whose save closes the game ([ForegroundCatchUp] fills it). */
    fun finishPhoneGame(d: TamaDevice, filled: Boolean) = finish(d, if (filled) Outcome.FILLED else Outcome.NOTHING_TO_FILL)

    private fun finish(d: TamaDevice, outcome: Outcome) {
        if (outcome == Outcome.BEHIND) return
        set(d.id, false)
        if (outcome == Outcome.FILLED) {
            PetStats.filled(d.id)
            NextCallAlerts.forget(d.id)
            Sync.petStopped(d) // the other devices get this copy
        }
        HeartsFillStatus.report(d.id, outcome)
    }
}

/**
 * How "Fill Every Heart" is getting on, for the Devices drawer: its button
 * spins meanwhile, and at the end the drawer says who was left out, if anyone
 * was. iOS: HeartsFillStatus.
 */
object HeartsFillStatus {
    data class Result(val filled: Int, val skipped: Int, val waiting: Int)

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    private val _result = MutableStateFlow<Result?>(null)
    /** Set at the end if a pet was skipped or is still waiting. */
    val result: StateFlow<Result?> = _result.asStateFlow()

    private val waiting = mutableSetOf<String>()
    private var filled = 0
    private var skipped = 0

    @Synchronized
    fun begin(filled: Int, skipped: Int, waiting: Collection<String>) {
        this.filled = filled
        this.skipped = skipped
        this.waiting.clear()
        this.waiting += waiting
        _result.value = null
        _running.value = true
    }

    @Synchronized
    fun report(id: String, outcome: HeartsFill.Outcome) {
        if (!_running.value || outcome == HeartsFill.Outcome.BEHIND || !waiting.remove(id)) return
        if (outcome == HeartsFill.Outcome.FILLED) filled++ else skipped++
    }

    /** Everyone had their turn, or ([tell] false) the app was left: whoever is still owed gets them at the next opening. */
    @Synchronized
    fun end(tell: Boolean) {
        _running.value = false
        if (tell && (skipped > 0 || waiting.isNotEmpty())) _result.value = Result(filled, skipped, waiting.size)
    }

    fun dismiss() { _result.value = null }
}

/**
 * Settings > Display > "Pet Stats": hunger and happiness (0-100) and care
 * mistakes (null where the toy's count isn't known), for the line under the
 * device's name. The cores hand them over in one number (pet_stats.h). iOS: PetStats.
 */
data class PetStats(val hunger: Int, val happiness: Int, val mistakes: Int?) {
    companion object {
        /** Not now: the toy isn't running, is off, or still waking up. */
        const val UNREADABLE = -1
        const val NO_PET = 0

        fun of(packed: Int): PetStats? = if (packed <= 0) null else
            PetStats(packed and 0xFF, packed shr 8 and 0xFF, (packed shr 16 and 0xFF).takeIf { it > 0 }?.minus(1))

        fun pack(hunger: Int, happiness: Int, mistakes: Int) =
            1 shl 24 or (mistakes.coerceIn(0, 254) + 1 shl 16) or (happiness shl 8) or hunger

        /** What [now] says, or while it can't be read (paused, catching up) what was last seen. */
        fun latest(id: String, now: Int): PetStats? {
            val last = Settings.petStats(id)
            if (now >= 0 && now != last) Settings.setPetStats(id, now)
            return of(if (now >= 0) now else last)
        }

        /** Its hearts were filled while it wasn't running. */
        fun filled(id: String) {
            val last = Settings.petStats(id)
            if (last > 0) Settings.setPetStats(id, last and 0xFFFF.inv() or (100 shl 8) or 100)
        }
    }
}
