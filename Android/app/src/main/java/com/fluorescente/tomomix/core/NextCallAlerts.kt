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
 * Meets/On only for now: untouched, the same save always calls at the same
 * times, and playing an hour ahead takes a second or two. What was worked out
 * is kept, so leaving again without having touched the pet costs nothing.
 * iOS: NextCallAlerts.
 */
object NextCallAlerts {
    /**
     * What a pet's saved state is known to do next. Holds only for exactly the
     * save it was made from: anything else that replaces or plays that save
     * moves Settings.caughtUpTo, and the forecast no longer matches.
     * [callAt] 0: it doesn't call before [lookedTo]. [visits]: times it was
     * opened and left untouched since.
     */
    private data class Forecast(val savedAt: Long, val callAt: Long, val lookedTo: Long, val visits: Int = 0)

    private const val WORK = "next-call"
    /** Switching away and straight back shouldn't start anything. */
    private const val SETTLE_SECS = 3L
    private const val BUDGET_SECS = 20.0
    private const val HORIZON_SECS = 12 * 3600.0
    /** A forecast without a call is worked out again once this little is left of it. */
    private const val SHORT_SIGHT_MS = 3 * 3_600_000L
    /** Being on screen can shift its calls by a minute each time. */
    private const val MAX_VISITS = 3

    private val prefs by lazy { TomomixApp.instance.getSharedPreferences("next_call", Context.MODE_PRIVATE) }

    private fun pets() = Settings.ownedOrder().mapNotNull { Catalog.find(it) }.filter {
        it.family == Family.T18 && !Settings.isPaused(it.id) && Paths.rom(it.id).exists() && Sync.mayRunInBackground(it.id)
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
        for (id in Settings.ownedOrder()) if (Catalog.find(id)?.family == Family.T18) alarms.cancel(alarm(ctx, id))
    }

    /** NextCallWorker: a few seconds after the app was left. */
    internal suspend fun lookAtAll() {
        val unknown = pets().filter { !scheduleKnown(it) }
        val end = System.nanoTime() + (BUDGET_SECS * 1e9).toLong()
        for ((i, d) in unknown.withIndex()) {
            // The page that was on screen saves and stops on its own thread.
            for (n in 0 until 5) { if (!isPlaying()) break; delay(1000) }
            val left = (end - System.nanoTime()) / 1e9
            if (left < 0.5 || inFront() || isPlaying()) return
            ForegroundCatchUp.borrow(d) { run -> look(d, left / (unknown.size - i), run) }
        }
    }

    private suspend fun inFront() = withContext(Dispatchers.Main) { Gallery.isForeground }

    private suspend fun isPlaying() = withContext(Dispatchers.Main) {
        Gallery.owned.value.any { d ->
            d.family == Family.T18 && (Gallery.controller(d) as? TamaController)?.let { it.isRunning() || it.isStarting } == true
        }
    }

    // ---- Keeping forecasts in step with the save

    /** Time away was played on the save, untouched: it still calls when it was going to. */
    fun advanced(id: String, from: Long, to: Long) {
        val f = load(id)?.takeIf { it.savedAt == from } ?: return
        store(id, f.copy(savedAt = to))
    }

    /** The pet was on screen in between and nobody touched it. */
    fun visited(id: String, from: Long, to: Long) {
        val f = load(id)?.takeIf { it.savedAt == from } ?: return
        store(id, f.copy(savedAt = to, visits = f.visits + 1).takeIf { it.visits <= MAX_VISITS })
    }

    /** CatchUpWorker's turn for a Meets/On: catch up and save, alert if it called and no alarm
     *  did, then look on from there if what was known has been used up. */
    internal suspend fun backgroundPass(d: TamaDevice) {
        if (isPlaying()) return
        ForegroundCatchUp.borrow(d) { run ->
            // This stretch's call was worked out ahead: the alarm shows its alert.
            val announced = current(d.id)?.let { it.callAt > 0 && it.callAt < System.currentTimeMillis() + 5 * 60_000 } == true
            val e = NativeEngine(d.family, d.id, Paths.root.absolutePath)
            try {
                e.setOptions(Settings.speed(d), true)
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
                    if (e.takeCatchUpCall() && !announced) Notifier.calling(d)
                }
                e.releaseCore()
            } finally {
                run(null)
                e.destroy()
            }
            val savedAt = Settings.caughtUpTo(d.id) ?: return@borrow
            if (System.currentTimeMillis() - savedAt < 60_000 && !scheduleKnown(d)) look(d, BUDGET_SECS, run)
        }
    }

    // ---- Looking ahead

    /** False if it has to be worked out. */
    private fun scheduleKnown(d: TamaDevice): Boolean {
        val f = current(d.id) ?: return false
        val now = System.currentTimeMillis()
        if (f.callAt == 0L) return f.lookedTo > now + SHORT_SIGHT_MS
        if (f.callAt <= now) return false
        schedule(d, f.callAt)
        return true
    }

    /** On a borrowed core (ForegroundCatchUp.borrow). */
    private fun look(d: TamaDevice, budgetSecs: Double, run: (NativeEngine?) -> Boolean) {
        store(d.id, null)
        val savedAt = Settings.caughtUpTo(d.id) ?: return
        val started = System.currentTimeMillis()
        val behind = maxOf(0.0, (started - savedAt) / 1000.0)
        val e = NativeEngine(d.family, d.id, Paths.root.absolutePath)
        val found = try {
            if (!run(e) || !e.boot()) return
            e.t18NextCall(behind, behind + HORIZON_SECS, budgetSecs).also { e.releaseCore() }
        } finally {
            run(null)
            e.destroy()
        } ?: return
        val (call, looked) = found
        val callAt = if (call >= 0) savedAt + (call * 1000).toLong() else 0L
        store(d.id, Forecast(savedAt, callAt, savedAt + (looked * 1000).toLong()))
        Log.i("NextCall", "${d.id}: ${if (callAt > 0) "calls at ${java.util.Date(callAt)}" else "no call"}, looked " +
            "${(looked / 60).toInt()} min ahead in ${System.currentTimeMillis() - started} ms")
        // Stopped meanwhile: the player is back.
        if (callAt > 0 && run(null)) schedule(d, callAt)
    }

    private fun alarm(ctx: Context, id: String): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0,
        Intent(ctx, NextCallReceiver::class.java).setData(Uri.fromParts("nextcall", id, null)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun schedule(d: TamaDevice, at: Long) {
        // Goes off in Doze too, give or take a few minutes; to the second would need a permission.
        val ctx = TomomixApp.instance
        ctx.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(at, System.currentTimeMillis() + 1000), alarm(ctx, d.id))
    }

    // ---- Storage

    private fun load(id: String): Forecast? {
        val v = prefs.getString(id, null)?.split('|')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 4 } ?: return null
        return Forecast(v[0], v[1], v[2], v[3].toInt())
    }

    private fun store(id: String, f: Forecast?) = prefs.edit {
        if (f == null) remove(id) else putString(id, "${f.savedAt}|${f.callAt}|${f.lookedTo}|${f.visits}")
    }

    /** The forecast, if it was made from the save as it is now. */
    private fun current(id: String): Forecast? = load(id)?.takeIf { it.savedAt == Settings.caughtUpTo(id) }
}

class NextCallWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        NextCallAlerts.lookAtAll()
        Result.success()
    }
}

/** The alarm: the pet is calling now. Quiet if the app is open (Notifier). */
class NextCallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val d = intent.data?.schemeSpecificPart?.let { Catalog.find(it) } ?: return
        if (!Settings.isPaused(d.id) && Sync.mayRunInBackground(d.id)) Notifier.calling(d)
    }
}
