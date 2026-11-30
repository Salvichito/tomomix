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
        if (inFront || Settings.catchUpCapHours == 0.0) return@withContext Result.success()
        if (TomomixStore.exists() && TomomixStore.catchUp()) { /* Tomomix schedules its own calls */ }
        for (id in Settings.ownedOrder()) {
            val d = Catalog.find(id) ?: continue
            if (d.family == Family.TOMOMIX || Settings.isPaused(id) || !Paths.rom(id).exists()) continue
            val e = NativeEngine(d.family, d.id, Paths.root.absolutePath)
            try {
                e.setOptions(Settings.speed(d), Settings.stayAwake(d))
                Figures.pluggedData(d)?.let { e.setFigure(it) }
                if (!e.boot()) continue
                val now = System.currentTimeMillis()
                var caughtUpTo = Settings.caughtUpTo(id) ?: now
                val capMs = (Settings.catchUpCapHours * 3_600_000).toLong()
                if (now - caughtUpTo > capMs) caughtUpTo = now - capMs
                val owed = (now - caughtUpTo) / 1000.0
                if (owed > 1) {
                    val adv = e.catchUp(owed, 20.0)
                    if (adv > 0 && e.save()) Settings.setCaughtUpTo(id, caughtUpTo + (adv * 1000).toLong())
                    if (e.takeCatchUpCall()) Notifier.calling(d)
                }
                e.releaseCore()
            } finally {
                e.destroy()
            }
        }
        Result.success()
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
