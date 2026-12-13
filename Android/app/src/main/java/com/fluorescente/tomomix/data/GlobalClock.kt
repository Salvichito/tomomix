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
 * Global Clock (iOS GlobalClock): one time for every device, Tomomix
 * included. Automatic (the default) is the phone's own time; Custom runs
 * every device's clock that many minutes ahead of or behind it.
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
    private const val OFFSET = "globalClock.offsetMinutes"
    private const val GENERATION = "globalClock.syncGeneration"
    private fun realTimeKey(d: TamaDevice) = "globalClock.usesRealTime.${d.id}"
    private fun syncedKey(d: TamaDevice) = "globalClock.syncedGeneration.${d.id}"

    /** Compose state, so Settings redraws when the clock changes. */
    private val version = androidx.compose.runtime.mutableIntStateOf(0)
    private fun <T> tracked(read: () -> T): T { version.intValue; return read() }
    private fun bump() { version.intValue++ }

    /** Half a day either way reaches every time of day. */
    const val MAX_OFFSET_MINUTES = 12 * 60

    /** Off (Automatic) by default. */
    var isShifted: Boolean
        get() = tracked { prefs.getBoolean(SHIFTED, false) }
        set(v) { prefs.edit { putBoolean(SHIFTED, v) }; bump() }

    /** The chosen shift, kept while Automatic is on. Positive: devices run ahead. */
    var offsetMinutes: Int
        get() = tracked { normalized(prefs.getInt(OFFSET, 0)) }
        set(v) { prefs.edit { putInt(OFFSET, normalized(v)) }; bump() }

    /** Any number of minutes, as the same time of day within ±12 hours. */
    fun normalized(minutes: Int): Int {
        val day = 24 * 60
        var m = ((minutes % day) + day) % day
        if (m > MAX_OFFSET_MINUTES) m -= day
        return m
    }

    /** A device can opt out and keep the phone's real time. */
    fun usesRealTime(d: TamaDevice): Boolean = tracked { prefs.getBoolean(realTimeKey(d), false) }
    fun setUsesRealTime(d: TamaDevice, v: Boolean) { prefs.edit { putBoolean(realTimeKey(d), v) }; bump() }

    /** The shift in effect app-wide, in ms (0 while Automatic). */
    val appOffsetMs: Long get() = if (isShifted) offsetMinutes * 60_000L else 0L

    /** The shift [d] follows, in ms. */
    fun offsetMs(d: TamaDevice): Long = if (usesRealTime(d)) 0L else appOffsetMs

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

    /** Just this device (its Use Real Time switch changed). */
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

    /** "2 h 15 min behind", "1 h ahead", "Same as your phone". */
    fun describe(minutes: Int): String {
        if (minutes == 0) return tr(R.string.same_as_your_phone)
        val m = abs(minutes)
        val amount = when {
            m / 60 > 0 && m % 60 > 0 -> tr(R.string.x_h_x_min, m / 60, m % 60)
            m / 60 > 0 -> tr(R.string.x_h, m / 60)
            else -> tr(R.string.x_min, m % 60)
        }
        return tr(if (minutes > 0) R.string.x_ahead else R.string.x_behind, amount)
    }
}
