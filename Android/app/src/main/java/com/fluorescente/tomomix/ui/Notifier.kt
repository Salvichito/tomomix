package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.core.tr
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.provider.Settings as SystemSettings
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
    /** Before the app had its own tune (up to 1.16). */
    private const val OLD_CALLS = "calls"
    private const val CALLS = "calls.tune"
    private const val REMINDERS = "reminders"

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        // Android never lets an app change a channel's sound, so our own tune
        // needs a new channel. It takes over what the player had chosen for the
        // old one: alerts turned off stay off, a sound they picked stays theirs.
        val old = nm.getNotificationChannel(OLD_CALLS)
        nm.createNotificationChannel(
            NotificationChannel(CALLS, tr(R.string.calls_for_attention), old?.importance ?: NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = tr(R.string.when_a_device_needs_you_while_the_app_is)
                    if (old == null || old.sound == SystemSettings.System.DEFAULT_NOTIFICATION_URI) {
                        // By name: the system keeps this address, and resource
                        // numbers can change from one version to the next.
                        setSound(
                            Uri.parse("android.resource://${ctx.packageName}/raw/alert_tune"),
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build(),
                        )
                    } else {
                        setSound(old.sound, old.audioAttributes)
                    }
                    if (old != null) enableVibration(old.shouldVibrate())
                },
        )
        if (old != null) nm.deleteNotificationChannel(OLD_CALLS)
        nm.createNotificationChannel(
            NotificationChannel(REMINDERS, tr(R.string.check_in_reminders), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = tr(R.string.a_gentle_nudge_to_visit_your_devices) },
        )
    }

    private fun appInForeground() =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    fun calling(device: TamaDevice, force: Boolean = false) {
        // No in-app switch, like iOS: the "Calls for attention" channel can be
        // turned off in the system's notification settings.
        if (!force && appInForeground()) return
        post(device.id.hashCode(), CALLS, tr(R.string.your_x_is_calling, device.title), tr(R.string.it_needs_your_attention), device.id)
        // A real call is the better heads-up: no plain reminder on top of it.
        com.fluorescente.tomomix.core.ReminderWorker.cancel(TomomixApp.instance)
    }

    /** It became a child, a teen... Doesn't say who: that's for the player to see. */
    fun grown(device: TamaDevice) {
        if (appInForeground()) return
        post("grown.${device.id}".hashCode(), CALLS, tr(R.string.your_x_is_growing_up, device.title), tr(R.string.come_see_who_they_became), device.id)
        com.fluorescente.tomomix.core.ReminderWorker.cancel(TomomixApp.instance)
    }

    /** Tomomix's own scheduled calls (already timed for when the app is away). */
    fun tomomix(title: String, text: String, id: Int = 4242) {
        if (appInForeground()) return
        post(id, CALLS, title, text, "tomomix")
    }

    fun reminder() = post(1, REMINDERS, tr(R.string.check_on_your_devices), tr(R.string.it_s_been_a_while_since_you_last_opened), null)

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
            // No category: as a "reminder" it would sound in Do Not Disturb on
            // phones that let reminders through, and a pet can wait.
            .build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }
}
