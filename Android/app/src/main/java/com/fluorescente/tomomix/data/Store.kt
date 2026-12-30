package com.fluorescente.tomomix.data

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.core.TamaDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Where everything lives. Same layout as the iOS app's Application
 * Support/TamaEmu, so a device's files mean the same thing on both:
 *   roms/<id>.bin         the imported firmware, never changed
 *   saves/<id>.*          the save files (each family its own)
 *   backups/<id>/<time>/  snapshots of the save files
 */
object Paths {
    val root: File by lazy { File(TomomixApp.instance.filesDir, "tomomix").apply { mkdirs() } }
    val roms: File get() = File(root, "roms").apply { mkdirs() }
    val saves: File get() = File(root, "saves").apply { mkdirs() }
    val frames: File get() = File(root, "frames").apply { mkdirs() }
    fun rom(id: String) = File(roms, "$id.bin")
    fun backups(id: String) = File(File(root, "backups"), id)

    /** Moves a Tama's firmware, saves, backups and last frame to another id. Its engine must be stopped. */
    fun move(from: String, to: String) {
        val pairs = listOf(rom(from) to rom(to), frame(from) to frame(to), backups(from) to backups(to)) +
            saveFiles(from).zip(saveFiles(to))
        for ((a, b) in pairs) if (a.exists()) {
            b.deleteRecursively()
            b.parentFile?.mkdirs()
            if (!a.renameTo(b)) { a.copyRecursively(b, overwrite = true); a.deleteRecursively() }
        }
        // Backed-up files carry the Tama's id in their names.
        backups(to).listFiles()?.forEach { folder ->
            folder.listFiles()?.filter { it.name.startsWith("$from.") }?.forEach { f ->
                f.renameTo(File(folder, to + f.name.removePrefix(from)))
            }
        }
    }
    fun frame(id: String) = File(frames, "$id.png")

    /** Every save file a device of any family may have. */
    fun saveFiles(id: String): List<File> = listOf(
        ".sav", ".state", ".lock", ".v1state", ".t7state", ".t7eeprom", ".t18state", ".t18flash",
        ".v3state", ".v3eeprom", ".mixstate", ".mixsav", ".smartstate", ".smartsav", ".pixstate", ".pixsav", ".j2me", ".j2clock",
    ).map { File(saves, id + it) }
}

/** App-wide and per-Tama settings, mirroring the iOS AppSettings. */
object Settings {
    private val prefs: SharedPreferences by lazy {
        TomomixApp.instance.getSharedPreferences("tomomix", Context.MODE_PRIVATE).also {
            // The glare used to be part of LCD Screen Effect: whoever had turned
            // that off starts with it off too, then the two are independent.
            if (!it.contains("screenGlare")) it.edit { putBoolean("screenGlare", it.getBoolean("lcdEffect", true)) }
        }
    }

    val speedLadder = listOf(1, 2, 5, 10, 30, 60, 120, 300, 600)
    /** First-gen, Tama-Go/Friends, V3 and Monster: no separate clock chip (or a game
     *  that follows its clock), so Speed runs the whole device faster; 60× is as far
     *  as a phone runs it steadily. Same as iOS AppSettings.wholeDeviceSpeedLadder. */
    val wholeDeviceSpeedLadder = listOf(1, 2, 5, 10, 30, 60)
    val reminderIntervalOptions = listOf(4.0, 8.0, 12.0, 24.0)

    private val _changes = MutableStateFlow(0)
    /** Bumps on every change, so screens can recompose. */
    val changes: StateFlow<Int> = _changes.asStateFlow()
    /**
     * The same counter as Compose state: every getter reads it, so any
     * composable showing a setting redraws when that setting changes, even
     * inside a list whose rows Compose would otherwise skip.
     */
    private val version = androidx.compose.runtime.mutableIntStateOf(0)
    private fun bump() { _changes.value++; version.intValue++ }
    private fun <T> tracked(read: () -> T): T { version.intValue; return read() }

    /**
     * The slider position on the dB volume curve (audio.c; iOS VolumeCurve).
     * Stored under a new key: the old "volume" was on the old, much louder
     * curve, so until the slider is moved it's read back at the same
     * loudness it played at before. Default 100%, an ordinary app level.
     */
    var volume: Float
        get() = tracked {
            if (prefs.contains("volumeDb")) prefs.getFloat("volumeDb", 1f).coerceIn(0f, 1f)
            else migratedVolume(prefs.getFloat("volume", 0.6f).coerceIn(0f, 1f))
        }
        set(v) { prefs.edit { putFloat("volumeDb", v.coerceIn(0f, 1f)) }; bump() }

    /** iOS VolumeCurve.migrated: old 0.8·v² amplitude -> new slider position. */
    private fun migratedVolume(old: Float): Float {
        val level = (0.8 * old * old / 0.045).coerceAtMost(1.0)
        return (kotlin.math.log10(1 + 99 * level) / 2).toFloat().coerceIn(0f, 1f)
    }

    var haptics: Boolean
        get() = tracked { prefs.getBoolean("haptics", true) }
        set(v) { prefs.edit { putBoolean("haptics", v) }; bump() }

    /** "system", "light" or "dark". */
    var appearance: String
        get() = tracked { prefs.getString("appearance", "system") ?: "system" }
        set(v) { prefs.edit { putString("appearance", v) }; bump() }

    /** Settings > Display > Logo (iOS LogoStyle): see ui.LogoStyle for the ids. */
    var logoStyle: String
        get() = tracked { prefs.getString("logoStyle", "holoSparkly") ?: "holoSparkly" }
        set(v) { prefs.edit { putString("logoStyle", v) }; bump() }

    /** Settings > Display: the play screen's camera/video and translate buttons (iOS: same, on by default). */
    var showCaptureButtons: Boolean
        get() = tracked { prefs.getBoolean("showCaptureButtons", true) }
        set(v) { prefs.edit { putBoolean("showCaptureButtons", v) }; bump() }

    /** Settings > Display: the friends list's avatar on the play screen (there only once Friends is set up). */
    var showFriendsAvatar: Boolean
        get() = tracked { prefs.getBoolean("showFriendsAvatar", true) }
        set(v) { prefs.edit { putBoolean("showFriendsAvatar", v) }; bump() }

    /** Settings > Display: hunger, happiness and care mistakes under the device's name (off by default). */
    var showPetStats: Boolean
        get() = tracked { prefs.getBoolean("showPetStats", false) }
        set(v) { prefs.edit { putBoolean("showPetStats", v) }; bump() }
    /** What was last seen of a pet (core.PetStats), for when it isn't running. */
    fun petStats(id: String): Int = prefs.getInt("petStats.$id", 0)
    fun setPetStats(id: String, packed: Int) = prefs.edit { putInt("petStats.$id", packed) }

    var showTranslateButton: Boolean
        get() = tracked { prefs.getBoolean("showTranslateButton", true) }
        set(v) { prefs.edit { putBoolean("showTranslateButton", v) }; bump() }

    /** Settings > Display: a picture taken in the app is also copied (iOS: same, on by default; never videos). */
    var copyPicturesToClipboard: Boolean
        get() = tracked { prefs.getBoolean("copyPicturesToClipboard", true) }
        set(v) { prefs.edit { putBoolean("copyPicturesToClipboard", v) }; bump() }

    /** Settings > Display: the copied picture gets the Tomomix frame too (iOS: same, off by default: just the screen). */
    var copyWithFrame: Boolean
        get() = tracked { prefs.getBoolean("copyWithFrame", false) }
        set(v) { prefs.edit { putBoolean("copyWithFrame", v) }; bump() }

    /** Settings > Button Colors (iOS ButtonColor): each device keeps one pick per button, 0 = A, 1 = B, 2 = C, like its theme. */
    /** The preset picked for a button, or null when it has a Custom color (stored as "#RRGGBB", as on iOS). */
    fun buttonColor(deviceId: String, button: Int): ButtonColor? = tracked {
        val raw = prefs.getString(buttonKey(deviceId, button), null)
        if (raw?.startsWith("#") == true) null else ButtonColor.fromId(raw)
    }
    /** A button's Custom color as ARGB, or null when it uses a preset. */
    fun buttonCustom(deviceId: String, button: Int): Int? = tracked {
        prefs.getString(buttonKey(deviceId, button), null)?.takeIf { it.startsWith("#") }
            ?.drop(1)?.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
    }
    /** What a button draws: its preset's or Custom color, null for glass. */
    fun buttonArgb(deviceId: String, button: Int): Int? = buttonCustom(deviceId, button) ?: buttonColor(deviceId, button)?.argb
    fun setButtonColor(deviceId: String, button: Int, c: ButtonColor) { prefs.edit { putString(buttonKey(deviceId, button), c.id) }; bump() }
    fun setButtonCustom(deviceId: String, button: Int, argb: Int) {
        prefs.edit { putString(buttonKey(deviceId, button), "#%06X".format(argb and 0xFFFFFF)) }; bump()
    }
    /** Button Colors > Button Style (iOS ButtonGloss): one per device, for all its colored buttons. */
    fun buttonGloss(deviceId: String): ButtonGloss = tracked { ButtonGloss.fromId(prefs.getString("buttonStyle.$deviceId", null)) }
    fun setButtonGloss(deviceId: String, g: ButtonGloss) { prefs.edit { putString("buttonStyle.$deviceId", g.id) }; bump() }
    private fun buttonKey(deviceId: String, button: Int) = "buttonColor.$deviceId." + when (button) { 0 -> "a"; 1 -> "b"; else -> "c" }

    var sharpPixels: Boolean
        get() = tracked { prefs.getBoolean("sharpPixels", true) }
        set(v) { prefs.edit { putBoolean("sharpPixels", v) }; bump() }

    /** Tamagotchi Smart: hide the game's fade to black between scenes (iOS: same, off by default). */
    var smartSkipFades: Boolean
        get() = tracked { prefs.getBoolean("smartSkipFades", false) }
        set(v) {
            prefs.edit { putBoolean("smartSkipFades", v) }; bump()
            com.fluorescente.tomomix.core.NativeEngine.nSmartSkipFades(v)
        }

    /** Scanlines over the colour screens (iOS: on by default). */
    var lcdEffect: Boolean
        get() = tracked { prefs.getBoolean("lcdEffect", true) }
        set(v) { prefs.edit { putBoolean("lcdEffect", v) }; bump() }

    /** The light reflection over the colour screens and Tomomix's Retro Screen (iOS: every screen). */
    var screenGlare: Boolean
        get() = tracked { prefs.getBoolean("screenGlare", true) }
        set(v) { prefs.edit { putBoolean("screenGlare", v) }; bump() }


    /** Tomomix: big pixels and scan lines, like an old screen. */
    var tomoRetro: Boolean
        get() = tracked { prefs.getBoolean("tomomix.retroScreen", false) }
        set(v) { prefs.edit { putBoolean("tomomix.retroScreen", v) }; bump() }

    /** Tomomix: drawings look cut out of paper, with soft shadows. */
    var tomoPaper: Boolean
        get() = tracked { prefs.getBoolean("tomomix.paperCut", true) }
        set(v) { prefs.edit { putBoolean("tomomix.paperCut", v) }; bump() }

    /** Mute while the phone's ringer is on silent or vibrate. */
    var respectSilentMode: Boolean
        get() = tracked { prefs.getBoolean("respectSilent", true) }
        set(v) { prefs.edit { putBoolean("respectSilent", v) }; bump() }

    /** Ask other apps' music to pause while a Tama makes sound. */
    var pauseOtherAudio: Boolean
        get() = tracked { prefs.getBoolean("pauseOtherAudio", false) }
        set(v) { prefs.edit { putBoolean("pauseOtherAudio", v) }; bump() }

    var callNotifications: Boolean
        get() = tracked { prefs.getBoolean("callNotifications", true) }
        set(v) { prefs.edit { putBoolean("callNotifications", v) }; bump() }

    var remindersEnabled: Boolean
        get() = tracked { prefs.getBoolean("reminders", false) }
        set(v) { prefs.edit { putBoolean("reminders", v) }; bump() }

    var reminderIntervalHours: Double
        get() = tracked { prefs.getFloat("reminderHours", 8f).toDouble().takeIf { it in reminderIntervalOptions } ?: 8.0 }
        set(v) { prefs.edit { putFloat("reminderHours", v.toFloat()) }; bump() }

    /** Test builds only, until Google Play billing exists. */
    var premiumOverride: Boolean
        get() = tracked { prefs.getBoolean("premiumOverride", true) }
        set(v) { prefs.edit { putBoolean("premiumOverride", v) }; bump() }

    var ownerName: String
        get() = tracked { prefs.getString("ownerName", "") ?: "" }
        set(v) { prefs.edit { putString("ownerName", v) }; bump() }

    fun speed(d: TamaDevice): Int = tracked { prefs.getInt("speed.${d.id}", 1).takeIf { it in speedLadder } ?: 1 }
    fun wholeDeviceSpeed(d: TamaDevice): Int = speed(d).takeIf { it in wholeDeviceSpeedLadder } ?: 1
    fun setSpeed(d: TamaDevice, v: Int) { prefs.edit { putInt("speed.${d.id}", v) }; bump() }

    fun stayAwake(d: TamaDevice): Boolean = tracked { prefs.getBoolean("stayAwake.${d.id}", true) }
    fun setStayAwake(d: TamaDevice, v: Boolean) { prefs.edit { putBoolean("stayAwake.${d.id}", v) }; bump() }

    fun theme(d: TamaDevice): AppTheme = tracked { prefs.getString("theme.${d.id}", null)?.let { AppTheme.fromId(it) } ?: AppTheme.defaultFor(d) }
    fun setTheme(d: TamaDevice, t: AppTheme) { prefs.edit { putString("theme.${d.id}", t.id) }; bump() }
    /** The stored theme as its id (iOS AppTheme raw value), for Sync; null when never picked. */
    fun themeId(d: TamaDevice): String? = prefs.getString("theme.${d.id}", null)
    fun setThemeId(d: TamaDevice, id: String) { if (AppTheme.fromId(id) != null) { prefs.edit { putString("theme.${d.id}", id) }; bump() } }

    // --- per-device bookkeeping (not user-facing settings) ---

    fun isPaused(id: String) = prefs.getBoolean("paused.$id", false)
    fun setPaused(id: String, v: Boolean) = prefs.edit {
        putBoolean("paused.$id", v)
        if (v) putLong("pausedAt.$id", System.currentTimeMillis())
    }
    /** Forgets when it was paused: unpausing then owes nothing (as for pets paused before Dec 2026). */
    fun forgetPauseMoment(id: String) = prefs.edit { remove("pausedAt.$id") }

    /**
     * The real moment (epoch ms) this device's saved state is caught up to.
     * The next start owes everything after it. Absent = nothing owed.
     */
    fun caughtUpTo(id: String): Long? = prefs.getLong("caughtUpTo.$id", -1).takeIf { it > 0 }
    fun setCaughtUpTo(id: String, ms: Long) = prefs.edit { putLong("caughtUpTo.$id", ms) }
    /** When "Fill Every Heart" was asked for this pet and it's still waiting (epoch ms), or null (HeartsFill). */
    fun heartsOwedSince(id: String): Long? = prefs.getLong("heartsOwed.$id", -1).takeIf { it > 0 }
    fun setHeartsOwedSince(id: String, ms: Long?) = prefs.edit { if (ms != null) putLong("heartsOwed.$id", ms) else remove("heartsOwed.$id") }
    fun markSyncedNow(id: String) { setCaughtUpTo(id, System.currentTimeMillis()); forgetPauseMoment(id) }

    /**
     * Unpausing: only the time it was paused is skipped. Time away it still owed when it was paused
     * (its page was left while it caught up) stays owed. iOS: SavePaths.skipPause.
     */
    fun skipPause(id: String) {
        val pausedAt = prefs.getLong("pausedAt.$id", -1)
        val savedAt = caughtUpTo(id)
        val paused = System.currentTimeMillis() - pausedAt
        if (pausedAt <= 0 || savedAt == null || paused < 0) return markSyncedNow(id)
        setCaughtUpTo(id, savedAt + paused)
        forgetPauseMoment(id)
    }

    fun ownedOrder(): List<String> =
        prefs.getString("owned", "")!!.split(',').filter { it.isNotBlank() }
    fun setOwnedOrder(ids: List<String>) { prefs.edit { putString("owned", ids.joinToString(",")) } }

    /** Archived pets (Premium), oldest first: paused and off the pages. iOS: ArchivedDevices. */
    fun archivedIds(): List<String> =
        prefs.getString("archived", "")!!.split(',').filter { it.isNotBlank() }
    fun setArchivedIds(ids: List<String>) { prefs.edit { putString("archived", ids.joinToString(",")) } }

    /** Moves a Tama's own settings to another id (Sync keeping two of the same pet). */
    fun moveId(from: String, to: String) {
        val all = prefs.all
        prefs.edit {
            for (prefix in listOf("theme.", "tamaName.", "paused.", "pausedAt.", "caughtUpTo.", "stayAwake.", "speed.", "figure.plugged.",
                "globalClock.ownOffset.", "globalClock.ownOffsetHours.", "globalClock.syncedGeneration.", "globalClock.usesRealTime.")) {
                when (val v = all[prefix + from] ?: continue) {
                    is String -> putString(prefix + to, v)
                    is Boolean -> putBoolean(prefix + to, v)
                    is Long -> putLong(prefix + to, v)
                    is Int -> putInt(prefix + to, v)
                    is Float -> putFloat(prefix + to, v)
                    else -> continue
                }
                remove(prefix + from)
            }
        }
        bump()
    }

    fun clearDevice(id: String) = prefs.edit {
        remove("paused.$id"); remove("pausedAt.$id"); remove("caughtUpTo.$id"); remove("speed.$id"); remove("stayAwake.$id")
        remove("theme.$id"); remove("tamaName.$id"); remove("heartsOwed.$id"); remove("petStats.$id")
    }

    /** The name the player gave this Tama (keyed by its own id, so each copy has its own), or null. */
    fun tamaName(id: String): String? = prefs.getString("tamaName.$id", null)?.takeIf { it.isNotBlank() }
    fun setTamaName(id: String, name: String?) = prefs.edit {
        val n = name?.trim().orEmpty()
        if (n.isEmpty()) remove("tamaName.$id") else putString("tamaName.$id", n)
    }

    var tomomixRemovedByPlayer: Boolean
        get() = prefs.getBoolean("tomomixRemoved", false)
        set(v) { prefs.edit { putBoolean("tomomixRemoved", v) } }

    /** When the app last left the screen (the widget's neglect timer, iOS WidgetSharedState.appClosedAt). */
    var appClosedAt: Long?
        get() = prefs.getLong("appClosedAt", -1).takeIf { it > 0 }
        set(v) { prefs.edit { if (v == null) remove("appClosedAt") else putLong("appClosedAt", v) } }

    var welcomed: Boolean
        get() = prefs.getBoolean("welcomed", false)
        set(v) { prefs.edit { putBoolean("welcomed", v) } }
}

/**
 * Settings > Display > Button Colors: what each on-screen button can be.
 * Glass is the default look; the rest tint it. Same ids and colors as iOS.
 */
enum class ButtonColor(val id: String, @androidx.annotation.StringRes private val labelRes: Int, val rgb: Long?) {
    GLASS("glass", R.string.bc_glass, null),
    RED("red", R.string.bc_red, 0xF2545B),
    ORANGE("orange", R.string.bc_orange, 0xFF9F45),
    YELLOW("yellow", R.string.bc_yellow, 0xFFD447),
    GREEN("green", R.string.bc_green, 0x5CCB6F),
    TURQUOISE("turquoise", R.string.bc_turquoise, 0x4FC3D0),
    BLUE("blue", R.string.bc_blue, 0x4C8DF6),
    PURPLE("purple", R.string.bc_purple, 0x9F7AEA),
    PINK("pink", R.string.bc_pink, 0xF27BB5),
    WHITE("white", R.string.bc_white, 0xF7F7F7),
    BLACK("black", R.string.bc_black, 0x2B2B2E);

    val label: String get() = tr(labelRes)
    /** The color as ARGB, or null for glass. */
    val argb: Int? get() = rgb?.let { (0xFF000000 or it).toInt() }

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: GLASS
    }
}

/** How a colored button is drawn (Settings > Display > Button Colors > Button Style). Same ids as iOS. */
enum class ButtonGloss(val id: String, @androidx.annotation.StringRes private val labelRes: Int) {
    SOFT("soft", R.string.button_style_soft),
    TOY("toy", R.string.button_style_toy);

    val label: String get() = tr(labelRes)

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: SOFT
    }
}

/**
 * The per-Tama backdrop. Same set and colours as the iOS AppTheme. PHOTO is
 * the player's own picture (core/ThemePhotos), Premium like the colours; a
 * device without the picture (e.g. after Sync) shows the default instead.
 */
enum class AppTheme(val id: String, val label: String, val light: Pair<Long, Long>?, val dark: Pair<Long, Long>?) {
    AMBIENT("ambient", tr(R.string.ambient), null, null),
    PHOTO("photo", tr(R.string.your_photo), null, null),
    TOMOMIX("tomomix", tr(R.string.tomomix_purple), 0xD9D1FAL to 0x9F90E2L, 0x2E2658L to 0x16132CL),
    GAMEBOY("gameboy", tr(R.string.handheld_grey), 0xDEDBD5L to 0xB3AEA6L, 0x3B3A3FL to 0x1F1E22L),
    COTTON_CANDY("cottonCandy", tr(R.string.cotton_candy), 0xF6C3E8L to 0xA9D2F6L, 0x4C2549L to 0x1B2F4CL),
    SUNSHINE("sunshine", tr(R.string.sunshine), 0xFFEA9EL to 0xFFBE6AL, 0x4A3812L to 0x281A07L),
    PEACH("peach", tr(R.string.peach), 0xFFD6B3L to 0xFFA175L, 0x4E2C1CL to 0x28150CL),
    BUBBLEGUM("bubblegum", tr(R.string.bubblegum), 0xFBB8D6L to 0xEA78AAL, 0x521A36L to 0x2A0B1CL),
    CLEAR_BLUE("clearBlue", tr(R.string.clear_blue), 0xB4D0FFL to 0x5E8FEFL, 0x13295AL to 0x07122CL),
    SUNRISE("sunrise", tr(R.string.sunrise), 0xA6D1FFL to 0xFFE3A1L, 0x15315CL to 0x3D2F12L),
    MINT("mint", tr(R.string.mint), 0xCDF2DDL to 0x8DD3B0L, 0x173E30L to 0x0A1F17L),
    LAGOON("lagoon", tr(R.string.lagoon), 0xC2EEF2L to 0x5FC2CEL, 0x103C44L to 0x06191DL),
    CREAM("cream", tr(R.string.cream), 0xFAF6ECL to 0xE2D9C5L, 0x302D27L to 0x1A1815L);

    val isPremium get() = this != TOMOMIX

    fun effective(premium: Boolean, d: TamaDevice): AppTheme = when {
        isPremium && !premium -> TOMOMIX
        this == AMBIENT && !supportsAmbient(d) -> TOMOMIX
        this == PHOTO && !com.fluorescente.tomomix.core.ThemePhotos.exists(d.id) -> TOMOMIX
        else -> this
    }

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id }
        fun supportsAmbient(d: TamaDevice) = d.family in setOf(com.fluorescente.tomomix.core.Family.CTAMA, com.fluorescente.tomomix.core.Family.T18,
            com.fluorescente.tomomix.core.Family.MIX, com.fluorescente.tomomix.core.Family.SMART, com.fluorescente.tomomix.core.Family.PIX)
        fun defaultFor(d: TamaDevice) = if (supportsAmbient(d)) AMBIENT else TOMOMIX
    }
}

/**
 * Time away is replayed for at most 7 days (Salvador, Dec 2026, both apps;
 * the m!x, Smart and Pix cores have the same limit of their own). Anything
 * older is skipped, and the device sets its clock to its own time the next
 * time it starts (GlobalClock.requestSync). iOS: CatchUpLimit.
 */
object CatchUpLimit {
    const val MS = 7L * 86_400_000L

    /** Where catch-up for [device] starts: [saved], or 7 days ago if older. */
    fun start(saved: Long, device: TamaDevice, now: Long = System.currentTimeMillis()): Long {
        val earliest = now - MS
        if (saved >= earliest) return saved
        GlobalClock.requestSync(device)
        return earliest
    }

    /** How far a catch-up that began at [start] has come, 0-99 (iOS CatchUpLimit.percent). */
    fun percent(start: Long, reached: Long, now: Long = System.currentTimeMillis()): Int {
        val total = now - start
        if (total <= 0) return 99
        return ((reached - start) * 100 / total).toInt().coerceIn(0, 99)
    }
}
