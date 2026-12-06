package com.fluorescente.tomomix.tomomix

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.fluorescente.tomomix.data.Settings

/**
 * Tomomix's piezo-style beeps (iOS TomoBeeper): each sound is a short
 * square-wave melody, rendered once and played as a one-shot clip. Nothing
 * runs between beeps, so a quiet Tomomix costs no audio power at all.
 */
class TomoBeeper {
    enum class Sound { click, call, left, right, fanfare, happy, sad, scary, magic, toot, farewell, gameStart, okay, birth }

    private val rate = 44100
    private val cache = HashMap<Sound, ShortArray>()
    private var track: AudioTrack? = null

    /** Last rendered samples (for video capture). */
    @Volatile var onPlay: ((ShortArray, Int) -> Unit)? = null

    private fun pattern(s: Sound): List<Pair<Int, Double>> = when (s) {
        Sound.click -> listOf(2093 to 0.04)
        Sound.call -> listOf(1397 to 0.12, 0 to 0.06, 1175 to 0.12, 0 to 0.06, 1397 to 0.12)
        Sound.left -> listOf(784 to 0.3)
        Sound.right -> listOf(1175 to 0.3)
        Sound.fanfare -> listOf(1047 to 0.1, 1319 to 0.1, 1568 to 0.1, 2093 to 0.2)
        Sound.happy -> listOf(1568 to 0.08, 0 to 0.03, 1976 to 0.08, 0 to 0.03, 2349 to 0.08, 0 to 0.03, 3136 to 0.2)
        Sound.birth -> listOf(1047 to 0.08, 1319 to 0.08, 1568 to 0.08, 2093 to 0.16, 0 to 0.05,
            1568 to 0.08, 2093 to 0.08, 2637 to 0.08, 3136 to 0.3, 0 to 0.05, 2637 to 0.08, 3136 to 0.22)
        Sound.okay -> listOf(1319 to 0.1, 0 to 0.04, 1568 to 0.2)
        Sound.sad -> listOf(784 to 0.16, 0 to 0.04, 698 to 0.16, 0 to 0.04, 622 to 0.16, 0 to 0.04, 523 to 0.4)
        Sound.gameStart -> listOf(1047 to 0.09, 1319 to 0.09, 1568 to 0.09, 1319 to 0.09, 2093 to 0.12, 0 to 0.05,
            1568 to 0.09, 2093 to 0.25)
        Sound.farewell -> listOf(587 to 0.24, 0 to 0.06, 523 to 0.24, 0 to 0.06, 466 to 0.24, 0 to 0.06, 392 to 0.6)
        Sound.scary -> listOf(247 to 0.16, 0 to 0.05, 233 to 0.16, 0 to 0.05, 220 to 0.07, 208 to 0.07, 220 to 0.07, 208 to 0.07, 196 to 0.3)
        Sound.toot -> listOf(131 to 0.05, 117 to 0.05, 139 to 0.05, 110 to 0.05, 123 to 0.05, 98 to 0.05, 110 to 0.05, 87 to 0.12)
        Sound.magic -> listOf(1047 to 0.045, 1319 to 0.045, 1568 to 0.045, 2093 to 0.045, 2637 to 0.045,
            3136 to 0.045, 2637 to 0.045, 3136 to 0.045, 4186 to 0.08, 3136 to 0.06, 4186 to 0.16)
    }

    private fun render(s: Sound): ShortArray = cache.getOrPut(s) {
        val p = pattern(s)
        val total = p.sumOf { (it.second * rate).toInt() }
        val out = ShortArray(total)
        var i = 0
        var phase = 0.0
        for ((hz, secs) in p) {
            val n = (secs * rate).toInt()
            for (k in 0 until n) {
                if (hz > 0) {
                    out[i] = if (phase < 0.5) 12000 else -12000
                    phase += hz.toDouble() / rate
                    if (phase >= 1) phase -= 1
                }
                i++
            }
        }
        out
    }

    fun play(s: Sound) {
        val v = if (com.fluorescente.tomomix.core.SoundPolicy.silenced) 0f else Settings.volume
        // The cores' dB volume curve (audio.c / iOS VolumeCurve), relative to
        // the clip's own level (12000/32768). Tomomix plays at the plain
        // square tone's level, like on iOS.
        val curve = (Math.pow(10.0, 2.0 * v) - 1) / 99
        val gain = (0.045 * curve / (12000.0 / 32768)).toFloat()
        if (gain <= 0f) return
        val pcm = render(s)
        track?.release()
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build().apply {
                write(pcm, 0, pcm.size)
                setVolume(gain.coerceAtMost(1f))
                play()
            }
        onPlay?.invoke(pcm, rate)
    }

    fun stop() { track?.release(); track = null }
}
