package com.fluorescente.tomomix.core

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.data.CatchUpLimit
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.ui.Notifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Alerts at the moment a pet calls, without waiting for the next background
 * check (every few hours, and a baby needs something within minutes). When the
 * app is left, a throwaway copy of the save is played ahead to its next call,
 * and an alarm shows the alert then. The pet itself isn't touched; opening the
 * app takes the alarm back.
 *
 * Every toy that calls (checked headless, Dec 2026: played ahead or live, the
 * same save calls at the same times; the Smart, m!x and Pix within a minute).
 * An hour ahead takes up to a few seconds, so everyone's next hour comes first:
 * that's where eggs and babies call. What was worked out is kept, and a pet that
 * wasn't opened since costs nothing (Meets/On: or was left untouched). Tomomix
 * schedules its own.
 *
 * Growing up (baby to child, and so on) gets an alert of its own on the way, that
 * doesn't say who the pet became. iOS: NextCallAlerts.
 */
object NextCallAlerts {
    /**
     * What a pet's saved state is known to do next. Holds only for exactly the
     * save it was made from: anything else that replaces or plays that save
     * moves Settings.caughtUpTo, and the forecast no longer matches.
     * [callAt] 0: it doesn't call before [lookedTo]. [visits]: times it was
     * opened and left untouched since. [madeAt]: when it was worked out.
     * [grewAt]: when it next grows up, 0 if that wasn't seen.
     */
    private data class Forecast(val savedAt: Long, val callAt: Long, val lookedTo: Long, val visits: Int, val madeAt: Long, val grewAt: Long)

    private const val WORK = "next-call"
    /** Switching away and straight back shouldn't start anything. */
    private const val SETTLE_SECS = 3L
    private const val BUDGET_SECS = 20.0
    private const val HORIZON_SECS = 12 * 3600.0
    /** With several pets, how far ahead each is looked at before any further. Also how far growing up is
     *  looked for past the first call: a newborn calls at once and grows up just over an hour later. */
    private const val FIRST_LOOK_SECS = 4800.0
    /** Per pet, for CatchUpWorker, which has them all to go through. */
    private const val BACKGROUND_BUDGET_SECS = 8.0
    /** A forecast without a call is worked out again once this little is left of it. */
    private const val SHORT_SIGHT_MS = 3 * 3_600_000L
    /** Being on screen can shift its calls by a minute each time. */
    private const val MAX_VISITS = 3

    private val prefs by lazy { TomomixApp.instance.getSharedPreferences("next_call", Context.MODE_PRIVATE) }

    private fun canLook(d: TamaDevice) = when (d.family) {
        Family.TOMOMIX -> false
        Family.J2ME -> d.modelID == "tamagotchi-monster"
        else -> !d.isStation
    }

    private fun pets() = Settings.ownedOrder().mapNotNull { Catalog.find(it) }.filter {
        canLook(it) && !Settings.isPaused(it.id) && Paths.rom(it.id).exists() && Sync.mayRunInBackground(it.id)
    }

    // ---- Leaving and coming back

    /** The app was left, or a pet was played from the widget while it was closed. */
    fun appLeft(ctx: Context) {
        if (pets().isEmpty()) return
        val req = OneTimeWorkRequestBuilder<NextCallWorker>().setInitialDelay(SETTLE_SECS, TimeUnit.SECONDS).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, req)
    }

    /** The player is here: no alert needed. The forecasts stay. */
    fun appOpened(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(WORK)
        ForegroundCatchUp.stopAll() // a look ahead still going
        val alarms = ctx.getSystemService(AlarmManager::class.java)
        for (id in Settings.ownedOrder()) if (Catalog.find(id)?.let { canLook(it) } == true) {
            alarms.cancel(alarm(ctx, id, CALL))
            alarms.cancel(alarm(ctx, id, GROWN))
        }
    }

    /** NextCallWorker: a few seconds after the app was left. */
    internal suspend fun lookAtAll() {
        // Everyone gets a share of the time. The slow toys come last, for what the
        // fast ones leave of theirs; among equals, new pets and those that called
        // soonest last time (babies) go first.
        // With each pet, the time it ran out of last (0: it didn't). Pets that called or were
        // quick leave some of theirs, so one that ran out gets another try with more.
        var turn = pets().filter { !scheduleKnown(it) }.sortedWith(
            compareBy<TamaDevice> { when (it.family) { Family.SMART -> 2; Family.CTAMA -> 1; else -> 0 } }.thenBy { usualWait(it.id) },
        ).map { it to 0.0 }
        var spent = 0.0
        for (reach in if (turn.size > 1) listOf(FIRST_LOOK_SECS, HORIZON_SECS, HORIZON_SECS) else listOf(HORIZON_SECS)) {
            val next = mutableListOf<Pair<TamaDevice, Double>>()
            for ((i, pet) in turn.withIndex()) {
                val (d, tried) = pet
                // The page that was on screen saves and stops on its own thread.
                for (n in 0 until 5) { if (!isPlaying(d)) break; delay(1000) }
                val left = BUDGET_SECS - spent
                if (left < 0.5 || inFront()) return
                if (isPlaying(d)) continue
                val share = left / (turn.size - i)
                // It starts over, so barely more time wouldn't get it further.
                if (share <= tried * 1.5) { next += pet; continue }
                ForegroundCatchUp.borrow(d) { run ->
                    val started = System.nanoTime()
                    when (look(d, reach, share, run)) {
                        Look.STOPPED_SHORT -> next += d to share
                        Look.NO_CALL -> if (reach < HORIZON_SECS) next += d to 0.0
                        Look.FOUND -> {}
                    }
                    spent += (System.nanoTime() - started) / 1e9
                }
            }
            turn = next
        }
    }

    private suspend fun inFront() = withContext(Dispatchers.Main) { Gallery.isForeground }

    /** Something on screen (or the widget) has the core [pet] needs. */
    private suspend fun isPlaying(pet: TamaDevice) = withContext(Dispatchers.Main) {
        Gallery.owned.value.any { d ->
            (if (pet.family == Family.CTAMA) d.id == pet.id else d.family == pet.family) && (Gallery.controller(d) as? TamaController)?.let { it.isRunning() || it.isStarting } == true
        }
    }

    // ---- Keeping forecasts in step with the save

    /** Time away was played on the save, untouched: it still calls when it was going to. */
    fun advanced(id: String, from: Long, to: Long) {
        val f = load(id)?.takeIf { it.savedAt == from } ?: return
        store(id, f.copy(savedAt = to))
    }

    /** Its save was changed ([HeartsFill]): what was worked out is void. */
    fun forget(id: String) = store(id, null)

    /** The pet was on screen in between and nobody touched it. */
    fun visited(id: String, from: Long, to: Long) {
        val f = load(id)?.takeIf { it.savedAt == from } ?: return
        store(id, f.copy(savedAt = to, visits = f.visits + 1).takeIf { it.visits <= MAX_VISITS })
    }

    /** The alert for a call up to now was the alarm's to show, so finding that call while catching up isn't news.
     *  One the save is already past is over: the next call has no alarm of its own yet. (A few minutes' slack:
     *  played on screen, a call can move a little.) */
    fun hasAnnounced(d: TamaDevice) = current(d.id)?.let { isDue(it, it.callAt) } == true

    /** The same for growing up. */
    internal fun hasAnnouncedGrowth(d: TamaDevice) = current(d.id)?.let { isDue(it, it.grewAt) } == true

    private fun isDue(f: Forecast, at: Long) = at > 0 && at > f.savedAt - 3 * 60_000 && at < System.currentTimeMillis() + 5 * 60_000

    /** CatchUpWorker's turn for Tamagotchi Monster, after its check of now. */
    internal suspend fun renewPhoneGame(d: TamaDevice) {
        if (!canLook(d) || isPlaying(d) || scheduleKnown(d)) return
        ForegroundCatchUp.borrow(d) { run -> look(d, HORIZON_SECS, BACKGROUND_BUDGET_SECS, run) }
    }

    /** CatchUpWorker's turn for a pet: catch up and save, alert if it called and no alarm
     *  did, then look on from there if what was known has been used up. */
    internal suspend fun backgroundPass(d: TamaDevice) {
        if (isPlaying(d)) return
        ForegroundCatchUp.borrow(d) { run ->
            // This stretch's call was worked out ahead: the alarm shows its alert.
            val announced = hasAnnounced(d)
            val growthAnnounced = hasAnnouncedGrowth(d)
            val e = engine(d)
            try {
                if (!run(e) || !e.boot()) return@borrow
                val now = System.currentTimeMillis()
                val caughtUpTo = CatchUpLimit.start(Settings.caughtUpTo(d.id) ?: now, d, now)
                val owed = (now - caughtUpTo) / 1000.0
                if (owed > 1) {
                    val adv = e.catchUp(owed, 20.0)
                    if (adv > 0 && e.save()) {
                        val reached = caughtUpTo + (adv * 1000).toLong()
                        Settings.setCaughtUpTo(d.id, reached)
                        advanced(d.id, caughtUpTo, reached)
                    }
                    if (e.takeCatchUpGrew() && !growthAnnounced) Notifier.grown(d)
                    if (e.takeCatchUpCall()) {
                        if (PetCalls.isHeard(d)) PetCalls.set(d.id, true)
                        if (!announced) Notifier.calling(d)
                    } else if (e.takeCatchUpAgain() && PetCalls.isHeard(d)) {
                        PetCalls.set(d.id, true) // since before the app was left: only the drawer's mark
                    }
                }
                e.releaseCore()
            } finally {
                run(null)
                e.destroy()
            }
            val savedAt = Settings.caughtUpTo(d.id) ?: return@borrow
            if (canLook(d) && System.currentTimeMillis() - savedAt < 60_000 && !scheduleKnown(d)) look(d, HORIZON_SECS, BACKGROUND_BUDGET_SECS, run)
        }
    }

    // ---- Looking ahead

    /** False if it has to be worked out. */
    private fun scheduleKnown(d: TamaDevice): Boolean {
        val f = current(d.id) ?: return false
        val now = System.currentTimeMillis()
        if (f.grewAt > now) schedule(d, f.grewAt, GROWN)
        // A slow toy doesn't get that far: good for half of what it did reach.
        if (f.callAt == 0L) return f.lookedTo - now > minOf(SHORT_SIGHT_MS, maxOf(60_000L, (f.lookedTo - f.madeAt) / 2))
        if (f.callAt <= now) return false
        schedule(d, f.callAt, CALL)
        return true
    }

    /** With what's plugged into it, as ForegroundCatchUp. */
    private fun engine(d: TamaDevice) = NativeEngine(d.family, d.id, Paths.root.absolutePath).also { e ->
        e.setOptions(Settings.speed(d), d.family == Family.T18 || Settings.stayAwake(d))
        Figures.pluggedData(d)?.let { e.setFigure(it) }
        SmartCards.insertedData(d)?.let { e.setFigure(it) }
    }

    private enum class Look { FOUND, NO_CALL, STOPPED_SHORT }

    /** On a borrowed core (ForegroundCatchUp.borrow). NO_CALL: it got to look [reachSecs] ahead. */
    private fun look(d: TamaDevice, reachSecs: Double, budgetSecs: Double, run: (NativeEngine?) -> Boolean): Look {
        val savedAt = savedAt(d.id) ?: return Look.STOPPED_SHORT
        // The phone game's save stays as it was, and what's found now replaces what was known:
        // keep that its growing up was announced.
        if (d.family == Family.J2ME && hasAnnouncedGrowth(d)) PhoneGameAlerts.setToldGrown(d.id, savedAt)
        val started = System.currentTimeMillis()
        val behind = maxOf(0.0, (started - savedAt) / 1000.0)
        // The phone game works the time away out by itself, from now on.
        val from = if (d.family == Family.J2ME) 0.0 else behind
        val base = if (d.family == Family.J2ME) started else savedAt
        val e = engine(d)
        val found = try {
            if (!run(e) || !e.boot()) return Look.STOPPED_SHORT
            e.nextCall(from, from + reachSecs, FIRST_LOOK_SECS, budgetSecs).also { e.releaseCore() }
        } finally {
            run(null)
            e.destroy()
        } ?: return Look.STOPPED_SHORT
        val (call, looked, grew) = found
        val callAt = if (call >= 0) base + (call * 1000).toLong() else 0L
        val grewAt = if (grew >= 0) base + (grew * 1000).toLong() else 0L
        val lookedTo = base + (looked * 1000).toLong()
        // A second, longer look can run out of time before it gets as far.
        if (callAt > 0 || lookedTo > (current(d.id)?.lookedTo ?: 0L)) store(d.id, Forecast(savedAt, callAt, lookedTo, 0, started, grewAt))
        Log.i("NextCall", "${d.id}: ${if (callAt > 0) "calls at ${java.util.Date(callAt)}" else "no call"}, " +
            "${if (grewAt > 0) "grows up at ${java.util.Date(grewAt)}, " else ""}looked " +
            "${(looked / 60).toInt()} min ahead in ${System.currentTimeMillis() - started} ms")
        // Stopped meanwhile: the player is back.
        if (run(null)) {
            if (callAt > 0) schedule(d, callAt, CALL)
            if (grewAt > 0) schedule(d, grewAt, GROWN)
        }
        return when {
            callAt > 0 -> Look.FOUND
            looked > from + reachSecs - 60 -> Look.NO_CALL
            else -> Look.STOPPED_SHORT
        }
    }

    private const val CALL = "nextcall"
    internal const val GROWN = "nextgrown"

    /** [kind]: a pet can have one alarm of each. */
    private fun alarm(ctx: Context, id: String, kind: String): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0,
        Intent(ctx, NextCallReceiver::class.java).setData(Uri.fromParts(kind, id, null)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun schedule(d: TamaDevice, at: Long, kind: String) {
        // Goes off in Doze too, give or take a few minutes; to the second would need a permission.
        val ctx = TomomixApp.instance
        ctx.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(at, System.currentTimeMillis() + 1000), alarm(ctx, d.id, kind))
    }

    // ---- Storage

    private fun load(id: String): Forecast? {
        val v = prefs.getString(id, null)?.split('|')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size >= 5 } ?: return null
        return Forecast(v[0], v[1], v[2], v[3].toInt(), v[4], v.getOrElse(5) { 0L })
    }

    private fun store(id: String, f: Forecast?) = prefs.edit {
        if (f == null) remove(id) else putString(id, "${f.savedAt}|${f.callAt}|${f.lookedTo}|${f.visits}|${f.madeAt}|${f.grewAt}")
    }

    /** The forecast, if it was made from the save as it is now. */
    private fun current(id: String): Forecast? = load(id)?.takeIf { it.savedAt == savedAt(id) }

    /** The moment the pet's save has reached. The phone game keeps no such time (it works
     *  out the time away itself): when its save was written. */
    private fun savedAt(id: String): Long? =
        if (Catalog.find(id)?.family == Family.J2ME) java.io.File(Paths.saves, "$id.j2me").lastModified().takeIf { it > 0 }
        else Settings.caughtUpTo(id)

    /** How soon it called when it was last worked out: 0 if it never was. */
    private fun usualWait(id: String): Long {
        val f = load(id) ?: return 0
        return if (f.callAt > 0) f.callAt - f.madeAt else (HORIZON_SECS * 1000).toLong()
    }
}

class NextCallWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        NextCallAlerts.lookAtAll()
        Result.success()
    }
}

/** The alarm: the pet is calling now, or has just grown up. Quiet if the app is open (Notifier). */
class NextCallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val d = intent.data?.schemeSpecificPart?.let { Catalog.find(it) } ?: return
        if (Settings.isPaused(d.id) || !Sync.mayRunInBackground(d.id)) return
        if (intent.data?.scheme == NextCallAlerts.GROWN) Notifier.grown(d) else Notifier.calling(d)
    }
}
