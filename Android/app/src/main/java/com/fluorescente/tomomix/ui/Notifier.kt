package com.fluorescente.tomomix.ui

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.fluorescente.tomomix.MainActivity
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.data.Settings

/**
 * "Your <device> is calling". Only while the app is in the background: a Tama
 * on screen is already being looked at, so an alert there is just noise.
 */
object Notifier {
    private const val CALLS = "calls"
    private const val REMINDERS = "reminders"

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CALLS, "Calls for attention", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "When a device needs you while the app is closed." },
        )
        nm.createNotificationChannel(
            NotificationChannel(REMINDERS, "Check-in reminders", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "A gentle nudge to visit your devices." },
        )
    }

    private fun appInForeground() =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    fun calling(device: TamaDevice, force: Boolean = false) {
        // No in-app switch, like iOS: the "Calls for attention" channel can be
        // turned off in the system's notification settings.
        if (!force && appInForeground()) return
        post(device.id.hashCode(), CALLS, "Your ${device.title} is calling", "It needs your attention.", device.id)
        // A real call is the better heads-up: no plain reminder on top of it.
        com.fluorescente.tomomix.core.ReminderWorker.cancel(TomomixApp.instance)
    }

    /** Tomomix's own scheduled calls (already timed for when the app is away). */
    fun tomomix(title: String, text: String, id: Int = 4242) {
        if (appInForeground()) return
        post(id, CALLS, title, text, "tomomix")
    }

    fun reminder() = post(1, REMINDERS, "Check on your devices", "It's been a while since you last opened Tomomix.", null)

    private fun post(id: Int, channel: String, title: String, text: String, deviceId: String?) {
        val ctx = TomomixApp.instance
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            deviceId?.let { putExtra(MainActivity.EXTRA_DEVICE, it) }
        }
        val pi = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }
}
