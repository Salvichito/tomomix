package com.fluorescente.tomomix.data

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.content.Context
import android.net.Uri
import com.fluorescente.tomomix.core.Catalog
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.NativeEngine
import com.fluorescente.tomomix.core.TamaDevice
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * A Tama's save as one file the player can keep or move to another phone.
 * Exactly the iOS app's export formats, so a file moves between an iPhone
 * and an Android phone either way. The firmware is never included.
 *
 *   Colour Tamas: "TAMACTSV" 01, id length, id, u32le flash size, u32le
 *     block count, per block u32le offset + 8 KiB, u32le length + CPU
 *     snapshot (.colorsave). The blocks are the parts of the flash that
 *     differ from the Tama's own firmware file (what the game and Downloads
 *     wrote); the firmware never travels, so an import keeps the receiving
 *     Tama's firmware (an English patch, a newer dump). The snapshot matters:
 *     the flash only holds what the game last wrote to it, which can be days
 *     old. It loads when both have the same firmware; on another build its
 *     flash check refuses it and the Tama boots from its game save. A bare
 *     flash image (.sav, earlier versions) still imports and boots fresh.
 *   First-gen:    "TAMAV1S" 01, id length, id, CPU state (.v1save)
 *   Tama-Go/Friends, Meets/On, Connection V3: magic 01, id length, id,
 *     u32le length + game save, u32le length + CPU state (0 = none)
 *     (.t7save "TAMAT7SV", .t18save "TAMAT18S", .v3save "TAMAV3SV", .mixsave "TAMAMXSV", .smartsave "TAMASMSV")
 *   Phone games:  the record store as is ("RMS1", .j2me)
 *
 * Files from earlier Android test builds (a zip with device.txt) still import.
 */
object SaveTransfer {
    const val MIME = "application/octet-stream"

    private class Format(val ext: String, val magic: String, val game: String, val state: String?)

    private val formats = mapOf(
        Family.V1 to Format("v1save", "TAMAV1S", ".v1state", null),
        Family.T7 to Format("t7save", "TAMAT7SV", ".t7eeprom", ".t7state"),
        Family.T18 to Format("t18save", "TAMAT18S", ".t18flash", ".t18state"),
        Family.V3 to Format("v3save", "TAMAV3SV", ".v3eeprom", ".v3state"),
        Family.SMART to Format("smartsave", "TAMASMSV", ".smartsav", ".smartstate"),
        Family.PIX to Format("pixsave", "TAMAPXSV", ".pixsav", ".pixstate"),
        Family.MIX to Format("mixsave", "TAMAMXSV", ".mixsav", ".mixstate"),
    )

    private fun file(d: TamaDevice, ext: String) = File(Paths.saves, d.id + ext)

    fun fileName(d: TamaDevice): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val base = "${d.title} $stamp".replace('/', '-')
        return when (d.family) {
            Family.CTAMA -> "$base.$COLOR_EXT"
            Family.J2ME -> "${d.title} save.j2me"
            else -> "$base.${formats.getValue(d.family).ext}"
        }
    }

    /** Writes the save to [uri]. Call with the engine stopped and saved. */
    fun export(ctx: Context, d: TamaDevice, uri: Uri) {
        val bytes = exportBytes(d) ?: error(tr(R.string.there_s_no_save_to_export_yet))
        ctx.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
    }

    /** The save as one export file's bytes (never the firmware), or null if there's none yet. Engine stopped. Also what Sync uploads. */
    fun exportBytes(d: TamaDevice): ByteArray? = when (d.family) {
        Family.J2ME -> file(d, ".j2me").takeIf { it.exists() }?.readBytes()
        Family.CTAMA -> encodeColor(d)
        Family.TOMOMIX -> null
        else -> encode(d, formats.getValue(d.family))
    }

    private fun encode(d: TamaDevice, f: Format): ByteArray? {
        val game = file(d, f.game).takeIf { it.exists() }?.readBytes() ?: return null
        val out = ByteArrayOutputStream()
        out.write(f.magic.toByteArray(Charsets.US_ASCII))
        out.write(1)
        val id = d.modelID.toByteArray(Charsets.UTF_8).take(255).toByteArray()
        out.write(id.size); out.write(id)
        if (f.state == null) { out.write(game); return out.toByteArray() } // first-gen: the state is the save
        val state = file(d, f.state).takeIf { it.exists() }?.readBytes()
        out.write(u32(game.size)); out.write(game)
        out.write(u32(state?.size ?: 0)); state?.let { out.write(it) }
        return out.toByteArray()
    }

    private const val COLOR_EXT = "colorsave"
    private const val COLOR_MAGIC = "TAMACTSV"
    private const val BLOCK = 0x2000

    /** The Tama's firmware file, filled out to [size] with erased flash. */
    private fun firmware(d: TamaDevice, size: Int): ByteArray? {
        val rom = Paths.rom(d.id).takeIf { it.exists() }?.readBytes() ?: return null
        return if (rom.size >= size) rom else rom.copyOf(size).also { it.fill(0xFF.toByte(), rom.size, size) }
    }

    private fun encodeColor(d: TamaDevice): ByteArray? {
        val flash = file(d, ".sav").takeIf { it.exists() }?.readBytes() ?: return null
        val base = firmware(d, flash.size) ?: return null
        val changed = ArrayList<Int>()
        var off = 0
        while (off < flash.size) {
            val end = minOf(off + BLOCK, flash.size)
            var k = off
            while (k < end && flash[k] == base[k]) k++
            if (k < end) changed += off
            off += BLOCK
        }
        val state = file(d, ".state").takeIf { it.exists() }?.readBytes()
        val out = ByteArrayOutputStream()
        out.write(COLOR_MAGIC.toByteArray(Charsets.US_ASCII))
        out.write(1)
        val id = d.modelID.toByteArray(Charsets.UTF_8).take(255).toByteArray()
        out.write(id.size); out.write(id)
        out.write(u32(flash.size)); out.write(u32(changed.size))
        for (off in changed) { out.write(u32(off)); out.write(flash, off, minOf(BLOCK, flash.size - off)) }
        out.write(u32(state?.size ?: 0)); state?.let { out.write(it) }
        return out.toByteArray()
    }

    /** The new flash is this Tama's own firmware with the save's written parts laid over it. */
    private fun decodeColor(d: TamaDevice, b: ByteArray): Map<String, ByteArray?> {
        val notASave = tr(R.string.this_isn_t_a_save_file_for_the_x, d.title)
        val size = runCatching { NativeEngine.nCtamaRomSize(d.modelID) }.getOrDefault(0)
        require(size > 0) { notASave }
        val flash = firmware(d, size)?.takeIf { it.size == size } ?: error(tr(R.string.this_tama_s_firmware_is_missing_or_damag))
        val isBundle = b.size >= COLOR_MAGIC.length && String(b, 0, COLOR_MAGIC.length, Charsets.US_ASCII) == COLOR_MAGIC
        if (!isBundle) {
            // A whole-chip .sav from earlier versions. On the Plus Color the
            // game's save is the top 64 KiB, so only that is taken; other
            // models keep the whole image as before (their saves are spread
            // over the chip and no list of those areas has been checked).
            require(b.isNotEmpty() && b.size <= size) { notASave }
            val image = if (b.size == size) b else b.copyOf(size).also { it.fill(0xFF.toByte(), b.size, size) }
            if (!d.modelID.startsWith("plus-color") || size <= 0x10000) return mapOf(".sav" to image, ".state" to null, ".lock" to null)
            System.arraycopy(image, size - 0x10000, flash, size - 0x10000, 0x10000)
            return mapOf(".sav" to flash, ".state" to null, ".lock" to null)
        }
        var i = 0
        fun take(n: Int): ByteArray {
            require(n >= 0 && n <= b.size - i) { notASave }
            return b.copyOfRange(i, i + n).also { i += n }
        }
        fun u32in() = ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int
        take(COLOR_MAGIC.length)
        require(take(1)[0].toInt() == 1) { tr(R.string.this_save_was_made_by_a_newer_version_of) }
        val id = String(take(take(1)[0].toInt() and 0xFF), Charsets.UTF_8)
        require(Catalog.parse(id).first == d.modelID) { tr(R.string.this_save_is_from_x_not_x, Catalog.find(id)?.modelTitle ?: tr(R.string.another_device), d.modelTitle) }
        require(u32in() == size) { notASave }
        val count = u32in()
        require(count >= 0 && count <= size / BLOCK) { notASave }
        repeat(count) {
            val off = u32in()
            require(off >= 0 && off % BLOCK == 0 && off + BLOCK <= size) { notASave }
            System.arraycopy(take(BLOCK), 0, flash, off, BLOCK)
        }
        val stateLen = u32in()
        // A snapshot checks itself against the flash on load: one made on
        // other firmware is refused and the Tama boots from its game save.
        return mapOf(".sav" to flash, ".state" to if (stateLen > 0) take(stateLen) else null, ".lock" to null)
    }

    private fun u32(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()

    /** Replaces the save (after backing it up). Call with the engine stopped. */
    fun import(ctx: Context, d: TamaDevice, uri: Uri) {
        val data = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        importBytes(d, data, SaveBackup.Reason.BEFORE_IMPORT)
        Settings.markSyncedNow(d.id)
    }

    /**
     * Checks [data] (an export file's bytes) and puts it in place of the
     * save, after backing that up. Call with the engine stopped. The caller
     * decides how the clock carries on (an import skips the gap; Sync lives it).
     */
    fun importBytes(d: TamaDevice, data: ByteArray, reason: SaveBackup.Reason) {
        // Check everything before touching the Tama's files.
        val writes: Map<String, ByteArray?> = when {
            d.family != Family.SMART && d.family != Family.PIX && data.size > 2 && data[0] == 'P'.code.toByte() && data[1] == 'K'.code.toByte() -> legacyZip(d, data)
            d.family == Family.CTAMA -> decodeColor(d, data)
            d.family == Family.J2ME -> {
                require(data.size >= 8 && String(data, 0, 4, Charsets.US_ASCII) == "RMS1") { tr(R.string.this_isn_t_a_save_from_this_game) }
                mapOf(".j2me" to data)
            }
            else -> decode(d, formats.getValue(d.family), data)
        }
        Backups.make(d.id, reason)
        for ((ext, bytes) in writes) {
            val target = file(d, ext)
            if (bytes == null) { target.delete(); continue }
            val tmp = File(target.path + ".tmp"); tmp.writeBytes(bytes); tmp.renameTo(target)
        }
    }

    private fun decode(d: TamaDevice, f: Format, b: ByteArray): Map<String, ByteArray?> {
        val notASave = tr(R.string.this_isn_t_a_save_file_for_the_x, d.title)
        var i = 0
        fun take(n: Int): ByteArray {
            require(n >= 0 && n <= b.size - i) { notASave }
            return b.copyOfRange(i, i + n).also { i += n }
        }
        fun length() = ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int
        require(take(f.magic.length).contentEquals(f.magic.toByteArray(Charsets.US_ASCII))) { notASave }
        require(take(1)[0].toInt() == 1) { tr(R.string.this_save_was_made_by_a_newer_version_of) }
        val id = String(take(take(1)[0].toInt() and 0xFF), Charsets.UTF_8)
        require(Catalog.parse(id).first == d.modelID) { tr(R.string.this_save_is_from_x_not_x, Catalog.find(id)?.modelTitle ?: tr(R.string.another_device), d.modelTitle) }
        if (f.state == null) {
            require(i < b.size) { notASave }
            return mapOf(f.game to take(b.size - i))
        }
        val game = take(length())
        require(game.isNotEmpty()) { notASave }
        val stateLen = length()
        if (d.family == Family.V3) {
            val expected = if (d.modelID == "uratama") 2048 else 1024
            require(game.size == expected && stateLen == b.size - i) { notASave }
        }
        if (d.family == Family.SMART) {
            require(stateLen == b.size - i) { notASave }
            val state = if (stateLen > 0) take(stateLen) else null
            require(NativeEngine.nSmartValidateSave(Paths.rom(d.id).readBytes(), game, state)) { notASave }
            return mapOf(f.game to game, f.state to state)
        }
        if (d.family == Family.PIX) {
            require(stateLen == b.size - i) { notASave }
            val state = if (stateLen > 0) take(stateLen) else null
            require(NativeEngine.nPixValidateSave(Paths.rom(d.id).readBytes(), game, state)) { notASave }
            return mapOf(f.game to game, f.state to state)
        }
        // No CPU state: the toy boots fresh from its game save, like after a battery change.
        return mapOf(f.game to game, f.state to if (stateLen > 0) take(stateLen) else null)
    }

    /** Earlier Android test builds: a zip of the save files plus device.txt. */
    private fun legacyZip(d: TamaDevice, data: ByteArray): Map<String, ByteArray?> {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(data.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory) entries[File(e.name).name] = z.readBytes()
            }
        }
        val id = entries["device.txt"]?.toString(Charsets.UTF_8) ?: throw IllegalArgumentException(tr(R.string.this_isn_t_a_tomomix_save_file))
        require(Catalog.parse(id).first == d.modelID) { tr(R.string.this_save_is_from_x_not_x, Catalog.find(id)?.modelTitle ?: tr(R.string.another_device), d.modelTitle) }
        val result = LinkedHashMap<String, ByteArray?>()
        for (f in Paths.saveFiles(d.id)) f.name.removePrefix(d.id).let { ext -> result[ext] = entries[id + ext] }
        return result
    }
}
