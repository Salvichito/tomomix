package com.fluorescente.tomomix.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.core.Catalog
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.core.tr
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

/**
 * Global Clock (iOS GlobalClock): the time the devices keep, Tomomix
 * included. App-wide it's Real Time (the default) or Shifted, a whole
 * number of hours ahead of or behind the phone; each device can instead
 * keep its Own Offset (0 = the phone's real time).
 *
 * Stored as a shift rather than a fixed time, so the clock keeps moving
 * and daylight-saving changes carry over on their own.
 *
 * An emulated device keeps its own clock once set, as the real toy does,
 * so a new shift reaches it when its clock is next set: Sync Clock to Now,
 * a new toy's first boot, or a sync asked for in Settings
 * ([requestSyncForAll]), which each device takes the next time its engine
 * starts. Tomomix has no clock of its own and follows at once.
 */
object GlobalClock {
    private val prefs: SharedPreferences by lazy {
        TomomixApp.instance.getSharedPreferences("tomomix", Context.MODE_PRIVATE)
    }
    private const val SHIFTED = "globalClock.shifted"
    private const val OFFSET_HOURS = "globalClock.offsetHours"
    private const val LEGACY_OFFSET_MINUTES = "globalClock.offsetMinutes"
    private const val GENERATION = "globalClock.syncGeneration"
    private const val LEGACY_REAL_TIME = "globalClock.usesRealTime."
    private fun ownKey(id: String) = "globalClock.ownOffset.$id"
    private fun ownHoursKey(id: String) = "globalClock.ownOffsetHours.$id"
    private fun syncedKey(d: TamaDevice) = "globalClock.syncedGeneration.${d.id}"

    /** Compose state, so Settings redraws when the clock changes. */
    private val version = androidx.compose.runtime.mutableIntStateOf(0)
    private fun <T> tracked(read: () -> T): T { version.intValue; return read() }
    private fun bump() { version.intValue++ }

    /** Half a day either way reaches every time of day. */
    val hourRange = -12..12
    fun clampedHours(h: Int) = h.coerceIn(hourRange)

    /** Settings written by the first version (minutes, Use Real Time) as hours and Own Offset. */
    fun migrate() {
        prefs.edit {
            if (!prefs.contains(OFFSET_HOURS) && prefs.contains(LEGACY_OFFSET_MINUTES)) {
                putInt(OFFSET_HOURS, clampedHours(Math.round(prefs.getInt(LEGACY_OFFSET_MINUTES, 0) / 60.0).toInt()))
                remove(LEGACY_OFFSET_MINUTES)
            }
            for ((key, value) in prefs.all) if (key.startsWith(LEGACY_REAL_TIME)) {
                val id = key.removePrefix(LEGACY_REAL_TIME)
                if (value == true) { putBoolean(ownKey(id), true); putInt(ownHoursKey(id), 0) }
                remove(key)
            }
        }
    }

    /** Off (Real Time) by default. */
    var isShifted: Boolean
        get() = tracked { prefs.getBoolean(SHIFTED, false) }
        set(v) { prefs.edit { putBoolean(SHIFTED, v) }; bump() }

    /** The app-wide shift, kept while Real Time is on. Positive: devices run ahead. */
    var offsetHours: Int
        get() = tracked { clampedHours(prefs.getInt(OFFSET_HOURS, 0)) }
        set(v) { prefs.edit { putInt(OFFSET_HOURS, clampedHours(v)) }; bump() }

    /** Whether [d] keeps its own offset instead of the app-wide one (0 = the phone's real time). */
    fun hasOwnOffset(d: TamaDevice): Boolean = tracked { prefs.getBoolean(ownKey(d.id), false) }
    fun setOwnOffset(d: TamaDevice, v: Boolean) { prefs.edit { putBoolean(ownKey(d.id), v) }; bump() }
    fun ownOffsetHours(d: TamaDevice): Int = tracked { clampedHours(prefs.getInt(ownHoursKey(d.id), 0)) }
    fun setOwnOffsetHours(d: TamaDevice, h: Int) { prefs.edit { putInt(ownHoursKey(d.id), clampedHours(h)) }; bump() }

    /** The shift in effect app-wide, in ms (0 while Real Time). */
    val appOffsetMs: Long get() = if (isShifted) offsetHours * 3_600_000L else 0L

    /** The shift [d] follows, in ms. */
    fun offsetMs(d: TamaDevice): Long = if (hasOwnOffset(d)) ownOffsetHours(d) * 3_600_000L else appOffsetMs

    /** What time it is for [d]: what its clock is set to. */
    fun now(d: TamaDevice): Long = System.currentTimeMillis() + offsetMs(d)

    /**
     * A calendar whose hours are [d]'s hours, for code that asks what hour
     * a real moment falls in (Tomomix's day and night). The phone's own
     * while there's no shift. Always a new instance.
     */
    fun calendar(d: TamaDevice): Calendar {
        val shift = offsetMs(d)
        if (shift == 0L) return Calendar.getInstance()
        val zone = TimeZone.getDefault()
        val raw = zone.getOffset(System.currentTimeMillis()) + shift
        // Java's custom zones reach ±23:59, so any phone zone plus ±12 h fits.
        // Kept between calls: the Tomomix scene asks every frame.
        val cached = zoneCache
        val tz = if (cached != null && cached.first == raw) cached.second else {
            val id = "GMT" + (if (raw < 0) "-" else "+") + "%02d:%02d".format(abs(raw) / 3_600_000, abs(raw) / 60_000 % 60)
            TimeZone.getTimeZone(id).also { zoneCache = raw to it }
        }
        return Calendar.getInstance(tz)
    }
    @Volatile private var zoneCache: Pair<Long, TimeZone>? = null

    /** Tomomix's hours (it has no clock of its own, so it follows a new shift at once). */
    fun tomomixCalendar(): Calendar = calendar(Catalog.tomomix)

    /** "Set every device's clock now": each device takes it the next time its engine starts. */
    fun requestSyncForAll() { prefs.edit { putInt(GENERATION, prefs.getInt(GENERATION, 0) + 1) } }

    /** Just this device (its own offset changed). */
    fun requestSync(d: TamaDevice) { prefs.edit { putInt(syncedKey(d), -1) } }

    fun needsSync(d: TamaDevice): Boolean = prefs.getInt(syncedKey(d), 0) < prefs.getInt(GENERATION, 0)

    fun markSynced(d: TamaDevice) { prefs.edit { putInt(syncedKey(d), prefs.getInt(GENERATION, 0)) } }

    /**
     * What to set [d]'s clock to as its engine starts: its time for Sync
     * Clock to Now ([syncingNow]) or a sync it still owes, else null (the
     * clock stays as it was). Either way nothing is owed after.
     */
    fun clockTime(d: TamaDevice, syncingNow: Boolean): Long? {
        if (!syncingNow && !needsSync(d)) return null
        markSynced(d)
        return now(d)
    }

    /** "+3 h", "−2 h", "Real time". */
    fun describe(hours: Int): String = when {
        hours == 0 -> tr(R.string.real_time_lower)
        hours > 0 -> tr(R.string.plus_x_h, hours)
        else -> tr(R.string.minus_x_h, -hours)
    }

    /** The phone's time now moved by [hours], as the phone shows times. */
    fun preview(hours: Int, at: Long = System.currentTimeMillis()): String =
        android.text.format.DateFormat.getTimeFormat(TomomixApp.instance).format(java.util.Date(at + hours * 3_600_000L))
}
