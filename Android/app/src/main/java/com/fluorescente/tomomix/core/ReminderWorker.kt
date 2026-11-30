package com.fluorescente.tomomix.core

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.ui.Notifier
import java.util.concurrent.TimeUnit

/**
 * The check-in reminder (port of the iOS ReminderNotificationScheduler): a
 * plain timer, set when the app leaves the screen and cleared when the
 * player comes back. It knows nothing about the Tamas themselves; the
 * real "calling" notifications come from CatchUpWorker.
 */
class ReminderWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        if (Settings.remindersEnabled) Notifier.reminder()
        return Result.success()
    }

    companion object {
        private const val NAME = "check-in-reminder"

        /** Call when the app goes to the background. Replaces any pending one. */
        fun scheduleIfEnabled(ctx: Context) {
            if (!Settings.remindersEnabled) return
            val req = OneTimeWorkRequestBuilder<ReminderWorker>()
                .setInitialDelay((Settings.reminderIntervalHours * 60).toLong(), TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, req)
        }

        /** Call when the player is back (or already got a real call). */
        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
        }
    }
}
