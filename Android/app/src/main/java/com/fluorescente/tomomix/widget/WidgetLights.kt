package com.fluorescente.tomomix.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.unit.ColorProvider
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.core.CustomArt
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.tomomix.TomoArt
import com.fluorescente.tomomix.tomomix.TomoBrain
import com.fluorescente.tomomix.tomomix.TomoSceneRenderer
import com.fluorescente.tomomix.tomomix.TomomixController
import com.fluorescente.tomomix.tomomix.iconArt
import com.fluorescente.tomomix.ui.IconProfiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Separate from the LCD bitmap, which is also used by the gallery and backups. */
@Serializable
internal data class WidgetLights(
    val slot: Int? = null,
    val attention: Boolean = false,
    val tomoArt: String? = null,
    val lightInk: Boolean = false,
    val lightAttention: Boolean = false,
) {
    fun save(id: String) {
        prefs.edit().putString(id, Json.encodeToString(this))
            .putLong("time.$id", Paths.frame(id).lastModified()).apply()
    }

    companion object {
        private val prefs get() = TomomixApp.instance.getSharedPreferences("widgetLights", Context.MODE_PRIVATE)

        fun load(id: String, modified: Long): WidgetLights {
            // Restoring a backup replaces the image without restoring its old cursor.
            if (modified != 0L && prefs.getLong("time.$id", 0L) == modified) {
                prefs.getString(id, null)?.let { json ->
                    runCatching { Json.decodeFromString<WidgetLights>(json) }.getOrNull()?.let { return it }
                }
            }
            return WidgetLights()
        }

        fun lcd(device: TamaDevice, icons: IntArray, lamps: Int): WidgetLights {
            if (device.family == Family.V1) {
                val slots = IconProfiles.v1(device.modelID)
                val lit = slots.indices.filter { i ->
                    val slot = slots[i]
                    if (slot.button != null) lamps and slot.lamp != 0 else icons[slot.light] > 0
                }
                // Tamaotch uses all eight for menus. Digimon's "call" uses the attention art.
                val call = lit.firstOrNull { slots[it].icon == R.drawable.p1_icon_attention }
                return WidgetLights(lit.firstOrNull { it != call }, call != null)
            }
            // V3 and Tama-Go/Friends: the tenth light is independent of the menu.
            val selected = (0..8).maxBy { icons[it] }.takeIf { icons[it] > 0 }
            return WidgetLights(selected, icons[9] > 0)
        }

        fun tomo(m: TomomixController): WidgetLights {
            if (m.waitingForStar) return WidgetLights()
            val dark = m.brain.phase != TomoBrain.Phase.alive || !m.brain.lightsOn
            val night = m.outdoors && TomoSceneRenderer.timeOfDay(m.simTime(System.currentTimeMillis()), true) == "night"
            return WidgetLights(
                attention = m.brain.attention,
                tomoArt = m.cursor?.takeUnless { it == TomomixController.Icon.attention }?.let(::iconArt),
                lightInk = dark || night, lightAttention = dark,
            )
        }
    }
}

/** Anchor to the host edges, so a rectangular widget never crops the indicators with the LCD. */
@Composable
internal fun WidgetIndicators(device: TamaDevice, lights: WidgetLights, buttons: Boolean) {
    val model = device.modelID
    val tomo = device.family == Family.TOMOMIX
    val ink = when {
        tomo -> Color(0xFF1D173C)
        model == "uratama" -> Color(0xFF203974)
        else -> Color(0xFF2B2A28)
    }
    val menu = when (device.family) {
        Family.TOMOMIX -> lights.tomoArt?.let(TomoArt::id)?.takeIf { it != 0 }
        Family.V1 -> lights.slot?.let { IconProfiles.v1(model).getOrNull(it)?.icon }
        Family.T7 -> lights.slot?.let { (if (model == "tamagotchi-friends") IconProfiles.friends else IconProfiles.tamaGo).getOrNull(it) }
        Family.V3 -> lights.slot?.let { (if (model == "uratama") IconProfiles.uratama else IconProfiles.v3).getOrNull(it) }
        else -> null
    }
    if (menu == null && !lights.attention) return
    val custom = if (device.family == Family.V1) CustomArt.icons(model) else null
    if (menu != null) {
        val art = lights.slot?.let { custom?.getOrNull(it) }
        Box(GlanceModifier.fillMaxSize().padding(start = 37.dp, top = 8.dp), contentAlignment = Alignment.TopStart) {
            Image(if (art != null) ImageProvider(art) else ImageProvider(menu), null, GlanceModifier.size(19.dp),
                colorFilter = if (art != null) null else ColorFilter.tint(ColorProvider(if (lights.lightInk) Color.White else ink)))
        }
    }
    if (lights.attention) {
        val art = custom?.getOrNull(7)
        val res = if (tomo) R.drawable.tomo_icon_attention else R.drawable.p1_icon_attention
        Box(GlanceModifier.fillMaxSize().padding(end = 8.dp, bottom = if (buttons) 35.dp else 9.dp),
            contentAlignment = Alignment.BottomEnd) {
            Image(if (art != null) ImageProvider(art) else ImageProvider(res), null, GlanceModifier.size(19.dp),
                colorFilter = if (art != null) null else ColorFilter.tint(ColorProvider(if (lights.lightAttention) Color.White else ink)))
        }
    }
}
