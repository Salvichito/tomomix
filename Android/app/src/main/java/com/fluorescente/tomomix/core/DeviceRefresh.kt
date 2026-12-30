package com.fluorescente.tomomix.core

import android.content.Context
import android.graphics.Bitmap
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.widget.TamaWidget
import com.fluorescente.tomomix.widget.WidgetLights
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileOutputStream

/**
 * What the Devices drawer shows while pets catch up behind it: who is still
 * on it, and when to read the pictures again. iOS: DeviceRefresh.
 */
object DeviceRefresh {
    /** The drawer opened, its button was tapped, or it has been open for another minute. A pet
     *  [minAwaySecs] away is worth catching up: for the timer, well under its minute, as the last
     *  pass brought everyone up to then. */
    enum class Reason(val minAwaySecs: Double) { OPENED(60.0), BUTTON(1.0), TIMER(30.0) }

    private val _working = MutableStateFlow<Set<String>>(emptySet())
    /** Catching up now, or waiting for their turn. */
    val working: StateFlow<Set<String>> = _working.asStateFlow()
    private val _pictures = MutableStateFlow(0)
    /** Goes up whenever a saved picture was replaced. */
    val pictures: StateFlow<Int> = _pictures.asStateFlow()

    fun began(ids: Collection<String>) = _working.update { it + ids }
    fun ended(ids: Collection<String>) = _working.update { it - ids.toSet() }
    fun pictureChanged() = _pictures.update { it + 1 }
}

/**
 * Which pets are calling, for the mark on their card in the Devices drawer.
 * Toys with an attention icon: whether it's lit in their latest picture. The
 * color ones only sing, so there it means "called since you last opened it"
 * ([isHeard]); opening the page clears it. Any thread. iOS: PetCalls.
 */
object PetCalls {
    private const val KEY = "ids"
    private val prefs by lazy { TomomixApp.instance.getSharedPreferences("pet_calls", Context.MODE_PRIVATE) }
    private val _ids by lazy { MutableStateFlow<Set<String>>(prefs.getStringSet(KEY, null)?.toSet() ?: emptySet()) }
    val ids: StateFlow<Set<String>> get() = _ids

    fun isHeard(d: TamaDevice) = when (d.family) {
        Family.CTAMA, Family.MIX, Family.SMART, Family.PIX -> !d.isStation
        else -> d.modelID == "yasashii" || d.modelID == "tamaotch" // no attention icon
    }

    @Synchronized
    fun set(id: String, calling: Boolean) {
        val now = _ids.value
        val next = if (calling) now + id else now - id
        if (next == now) return
        _ids.value = next
        prefs.edit().putStringSet(KEY, next).apply()
    }
}

/** The picture each pet's card, widget and backups show (Paths.frame). */
object SavedFrames {
    /** Saves [f] as [device]'s picture. Any thread. */
    fun save(device: TamaDevice, f: ScreenFrame) {
        // A Pix turns its screen off when left alone: keep the last lit
        // picture for the gallery, Devices grid and widget, not a black one.
        if (device.family == Family.PIX && isScreenOff(f.bitmap)) return
        runCatching {
            val out = Paths.frame(device.id)
            val tmp = File(out.path + ".tmp")
            FileOutputStream(tmp).use { f.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(out)) return
            if (!device.family.hasColorScreen) {
                val lights = WidgetLights.lcd(device, f.icons, f.lamps)
                lights.save(device.id)
                if (!PetCalls.isHeard(device)) PetCalls.set(device.id, lights.attention)
                else if (f.lamps != 0) PetCalls.set(device.id, true)
            }
            DeviceRefresh.pictureChanged()
            TamaWidget.refresh()
        }
    }

    /** True when (nearly) every pixel is black: a sleeping Pix screen. Samples a 32x32 grid. */
    fun isScreenOff(bmp: Bitmap): Boolean {
        val w = bmp.width; val h = bmp.height
        if (w == 0 || h == 0) return false
        var lit = 0
        for (gy in 0 until 32) for (gx in 0 until 32) {
            val c = bmp.getPixel(gx * w / 32, gy * h / 32)
            if (maxOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF) > 24 && ++lit > 4) return false
        }
        return true
    }
}
