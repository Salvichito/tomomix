package com.fluorescente.tomomix.tomomix

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToLong

/**
 * Tomomix export files in the iOS app's layout (TomomixExport.swift), so a
 * tomomix moves between an iPhone and an Android phone. The fields are the
 * same on both (the Kotlin is a line-by-line port); only time differs:
 * iOS writes dates as seconds since 1 Jan 2001 and the time offset in
 * seconds, Android keeps milliseconds since 1970.
 */
object TomomixTransfer {
    /** Seconds between 1970 and 2001 (Foundation's reference date). */
    private const val REF_2001 = 978_307_200L

    private val brainDates = setOf("clock", "bornAt", "departedAt", "evolvedAt", "petHeartAt")
    private val saveDates = setOf("pausedAt", "evolutionShown")
    private val albumDates = setOf("id", "from", "to")

    /** Android export JSON → iOS layout. */
    fun toIos(android: String): String {
        val root = TomomixStore.json.parseToJsonElement(android).jsonObject
        return convert(root, ::msToIos, ::msToSeconds).toString()
    }

    /** An export from either app → Android layout. */
    fun fromAny(text: String): String {
        val root = TomomixStore.json.parseToJsonElement(text).jsonObject
        if (!isIos(root)) return text
        return convert(root, ::iosToMs, ::secondsToMs).toString()
    }

    /** iOS clocks are ~10^9 (seconds since 2001); Android's ~10^12 (ms). */
    private fun isIos(root: JsonObject): Boolean {
        val clock = (root["save"] as? JsonObject)?.get("brain")?.let { it as? JsonObject }?.get("clock") as? JsonPrimitive
        val v = clock?.doubleOrNull ?: return false
        return v < 1e11
    }

    private fun convert(root: JsonObject, date: (JsonPrimitive) -> JsonPrimitive, interval: (JsonPrimitive) -> JsonPrimitive): JsonObject {
        fun map(o: JsonObject, keys: Set<String>, intervals: Set<String> = emptySet(), deeper: (String, JsonElement) -> JsonElement = { _, v -> v }) =
            JsonObject(o.mapValues { (k, v) ->
                when {
                    v is JsonPrimitive && v !is JsonNull && k in keys -> date(v)
                    v is JsonPrimitive && v !is JsonNull && k in intervals -> interval(v)
                    else -> deeper(k, v)
                }
            })
        return map(root, emptySet()) { k, v ->
            when {
                k == "save" && v is JsonObject -> map(v, saveDates, setOf("timeOffset")) { k2, v2 ->
                    if (k2 == "brain" && v2 is JsonObject) map(v2, brainDates) else v2
                }
                k == "album" && v is JsonArray -> JsonArray(v.map { e -> if (e is JsonObject) map(e, albumDates) else e })
                else -> v
            }
        }
    }

    private fun msToIos(p: JsonPrimitive) = JsonPrimitive(p.longOrNull!! / 1000.0 - REF_2001)
    private fun iosToMs(p: JsonPrimitive) = JsonPrimitive(((p.doubleOrNull!! + REF_2001) * 1000).roundToLong())
    private fun msToSeconds(p: JsonPrimitive) = JsonPrimitive(p.longOrNull!! / 1000.0)
    private fun secondsToMs(p: JsonPrimitive) = JsonPrimitive((p.doubleOrNull!! * 1000).roundToLong())
}
