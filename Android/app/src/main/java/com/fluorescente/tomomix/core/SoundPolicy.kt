package com.fluorescente.tomomix.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.fluorescente.tomomix.data.Settings

/**
 * How Tamas share the speaker (iOS Respect Silent Mode / Other Audio):
 * silent while the ringer is on silent or vibrate (if the player wants),
 * and optionally ask other apps' music to pause while one is on screen.
 */
object SoundPolicy {
    private lateinit var am: AudioManager
    private var focus: AudioFocusRequest? = null

    fun install(ctx: Context) {
        am = ctx.getSystemService(AudioManager::class.java)
        ctx.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = apply()
        }, IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION))
        apply()
    }

    /** Pushes the effective volume to the cores. */
    fun apply() {
        val silenced = Settings.respectSilentMode && ::am.isInitialized && am.ringerMode != AudioManager.RINGER_MODE_NORMAL
        NativeEngine.nSetVolume(if (silenced) 0f else Settings.volume)
    }

    val silenced get() = Settings.respectSilentMode && ::am.isInitialized && am.ringerMode != AudioManager.RINGER_MODE_NORMAL

    fun foreground(on: Boolean) {
        if (!::am.isInitialized) return
        if (on && Settings.pauseOtherAudio) {
            if (focus == null) {
                focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build())
                    .setOnAudioFocusChangeListener { }
                    .build().also { am.requestAudioFocus(it) }
            }
        } else {
            focus?.let { am.abandonAudioFocusRequest(it) }
            focus = null
        }
    }
}
