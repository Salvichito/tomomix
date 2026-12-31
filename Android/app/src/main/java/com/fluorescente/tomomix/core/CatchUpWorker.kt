package com.fluorescente.tomomix.core

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomomixStore
import com.fluorescente.tomomix.ui.Notifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Every few hours, when the phone allows it: let closed Tamas live through
 * the time that passed (a short, budgeted pass each), so a call for
 * attention can still reach the player. Nothing stays running in between.
 */
class CatchUpWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        val inFront = withContext(Dispatchers.Main) {
            ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        if (inFront) return@withContext Result.success()
        // A synced pet another of the player's devices holds is that device's to run.
        if (TomomixStore.exists() && Sync.mayRunInBackground(Catalog.tomomix.id) && TomomixStore.catchUp()) { /* Tomomix schedules its own calls */ }
        // The Smart replays far slower than the rest, so it goes last (iOS BackgroundRefresh).
        for (id in Settings.ownedOrder().sortedBy { Catalog.find(it)?.family == Family.SMART }) {
            val d = Catalog.find(id) ?: continue
            if (d.family == Family.TOMOMIX || d.isStation || Settings.isPaused(id) || !Paths.rom(id).exists()) continue
            if (!Sync.mayRunInBackground(id)) continue
            if (d.family == Family.J2ME) { checkPhoneGame(d); NextCallAlerts.renewPhoneGame(d); continue }
            NextCallAlerts.backgroundPass(d)
        }
        // The player's other devices get the caught-up copies.
        withContext(Dispatchers.Main) { Sync.uploadAfterBackgroundPass() }
        Result.success()
    }

    /**
     * Tamagotchi Monster: the game works out the time away itself when it
     * starts, so booting its save at "now" and reading its attention icon
     * (fam_j2me.c) is the whole check. Nothing is saved. The icon stays lit
     * until the pet is cared for, so a call is announced once
     * ([PhoneGameAlerts]), like iOS's J2MEAlertState.
     */
    private fun checkPhoneGame(d: TamaDevice) {
        if (d.modelID != "tamagotchi-monster" || !java.io.File(Paths.saves, d.id + ".j2me").exists()) return
        val announced = NextCallAlerts.hasAnnounced(d)
        val growthAnnounced = NextCallAlerts.hasAnnouncedGrowth(d)
        val left = java.io.File(Paths.saves, d.id + ".j2me").lastModified()
        val e = NativeEngine(d.family, d.id, Paths.root.absolutePath)
        try {
            if (!e.boot()) return
            // From when it was left, to see if it grew up; told once per save, as nothing is saved.
            val away = (System.currentTimeMillis() - left) / 1000.0
            e.catchUp(if (left > 0 && away > 1 && !PhoneGameAlerts.toldGrown(d.id, left)) away else 1.0, 5.0)
            val calling = e.takeCatchUpCall()
            if (e.takeCatchUpGrew()) {
                if (!growthAnnounced) Notifier.grown(d)
                PhoneGameAlerts.setToldGrown(d.id, left)
            }
            PetCalls.set(d.id, calling)
            if (calling) {
                if (!PhoneGameAlerts.alerted(d.id)) {
                    if (!announced) Notifier.calling(d)
                    PhoneGameAlerts.set(d.id, true)
                }
            } else {
                PhoneGameAlerts.set(d.id, false)
            }
            e.releaseCore()
        } finally {
            e.destroy()
        }
    }

    companion object {
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<CatchUpWorker>(4, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("catch-up", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

/** Whether Tamagotchi Monster's current call was already announced (see CatchUpWorker.checkPhoneGame). */
object PhoneGameAlerts {
    private val prefs by lazy {
        com.fluorescente.tomomix.TomomixApp.instance.getSharedPreferences("phone_game_alerts", Context.MODE_PRIVATE)
    }
    fun alerted(id: String) = prefs.getBoolean(id, false)
    fun set(id: String, on: Boolean) { prefs.edit().apply { if (on) putBoolean(id, true) else remove(id) }.apply() }

    /** Growing up since the save of [savedAt] was announced already. Any newer save starts afresh. */
    fun toldGrown(id: String, savedAt: Long) = prefs.getLong("grown.$id", 0L) == savedAt
    fun setToldGrown(id: String, savedAt: Long) { prefs.edit().putLong("grown.$id", savedAt).apply() }
}
