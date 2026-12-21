package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.widget.WidgetLights
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class WidgetLightsTest {
    // The full catalog loads native firmware support, unavailable in local JVM tests.
    private fun fixture(id: String): TamaDevice {
        val (model, copy) = Catalog.parse(id)
        val family = when (model) {
            "tamago", "tamagotchi-friends" -> Family.T7
            "connection-v3", "uratama" -> Family.V3
            else -> Family.V1
        }
        return TamaDevice(id, model, 0, family, modelID = model, copyNumber = copy)
    }

    private fun lights(model: String, vararg active: Int, lamps: Int = 0): WidgetLights {
        val device = fixture(model)
        val levels = IntArray(if (device.family == Family.V1) 8 else 10)
        active.forEach { levels[it] = 3 }
        return WidgetLights.lcd(device, levels, lamps)
    }

    @Test fun selectionAndAttentionAreIndependent() {
        for (model in listOf("p1", "angel", "digimon-v1", "connection-v3", "uratama", "tamago", "tamagotchi-friends")) {
            val attention = if (fixture(model).family == Family.V1) 7 else 9
            assertEquals(model, WidgetLights(), lights(model))
            assertEquals(model, WidgetLights(attention = true), lights(model, attention))
            for (i in 0 until attention) {
                assertEquals(model, WidgetLights(i), lights(model, i))
                assertEquals(model, WidgetLights(i, true), lights(model, i, attention))
            }
        }
    }

    @Test fun specialLayoutsAndCopies() {
        assertEquals(WidgetLights(7), lights("tamaotch", 7))
        assertEquals(WidgetLights(2), lights("yasashii", lamps = 4))
        assertEquals(WidgetLights(3, true), lights("p1~2", 3, 7))
        assertEquals(WidgetLights(6, true), lights("uratama~2", 6, 9))
    }

    @Test fun brightestSelectionIsUsedDuringTransitions() {
        val levels = intArrayOf(1, 3, 0, 0, 0, 0, 0, 0, 0, 1)
        assertEquals(WidgetLights(1, true), WidgetLights.lcd(fixture("tamago"), levels, 0))
    }

    @Test fun widgetStateRoundTrips() {
        for (value in listOf(WidgetLights(), WidgetLights(2, true),
            WidgetLights(attention = true, tomoArt = "tomo-icon-food", lightInk = true))) {
            assertEquals(value, Json.decodeFromString<WidgetLights>(Json.encodeToString(value)))
        }
    }
}
