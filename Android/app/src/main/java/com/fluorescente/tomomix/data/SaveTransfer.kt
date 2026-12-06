package com.fluorescente.tomomix.data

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
 *   Colour Tamas: the live flash image itself (.sav); the CPU snapshot is
 *     left behind, so the Tama restarts from the game's own save.
 *   First-gen:    "TAMAV1S" 01, id length, id, CPU state (.v1save)
 *   Tama-Go/Friends, Meets/On, Connection V3: magic 01, id length, id,
 *     u32le length + game save, u32le length + CPU state (0 = none)
 *     (.t7save "TAMAT7SV", .t18save "TAMAT18S", .v3save "TAMAV3SV")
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
    )

    private fun file(d: TamaDevice, ext: String) = File(Paths.saves, d.id + ext)

    fun fileName(d: TamaDevice): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val base = "${d.title} $stamp".replace('/', '-')
        return when (d.family) {
            Family.CTAMA -> "$base.sav"
            Family.J2ME -> "${d.title} save.j2me"
            else -> "$base.${formats.getValue(d.family).ext}"
        }
    }

    /** Writes the save to [uri]. Call with the engine stopped and saved. */
    fun export(ctx: Context, d: TamaDevice, uri: Uri) {
        val bytes = when (d.family) {
            Family.CTAMA -> file(d, ".sav").takeIf { it.exists() }?.readBytes()
            Family.J2ME -> file(d, ".j2me").takeIf { it.exists() }?.readBytes()
            else -> encode(d, formats.getValue(d.family))
        } ?: error("There's no save to export yet.")
        ctx.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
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

    private fun u32(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()

    /** Replaces the save (after backing it up). Call with the engine stopped. */
    fun import(ctx: Context, d: TamaDevice, uri: Uri) {
        val data = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        // Check everything before touching the Tama's files.
        val writes: Map<String, ByteArray?> = when {
            data.size > 2 && data[0] == 'P'.code.toByte() && data[1] == 'K'.code.toByte() -> legacyZip(d, data)
            d.family == Family.CTAMA -> {
                val size = runCatching { NativeEngine.nCtamaRomSize(d.modelID) }.getOrDefault(0)
                require(size > 0 && data.size == size) { "This isn't a save file for the ${d.title}." }
                // The flash alone: the old CPU snapshot would not match it.
                mapOf(".sav" to data, ".state" to null, ".lock" to null)
            }
            d.family == Family.J2ME -> {
                require(data.size >= 8 && String(data, 0, 4, Charsets.US_ASCII) == "RMS1") { "This isn't a save from this game." }
                mapOf(".j2me" to data)
            }
            else -> decode(d, formats.getValue(d.family), data)
        }
        Backups.make(d.id, SaveBackup.Reason.BEFORE_IMPORT)
        for ((ext, bytes) in writes) {
            val target = file(d, ext)
            if (bytes == null) { target.delete(); continue }
            val tmp = File(target.path + ".tmp"); tmp.writeBytes(bytes); tmp.renameTo(target)
        }
        Settings.markSyncedNow(d.id)
    }

    private fun decode(d: TamaDevice, f: Format, b: ByteArray): Map<String, ByteArray?> {
        val notASave = "This isn't a save file for the ${d.title}."
        var i = 0
        fun take(n: Int): ByteArray {
            require(n >= 0 && i + n <= b.size) { notASave }
            return b.copyOfRange(i, i + n).also { i += n }
        }
        fun length() = ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int
        require(take(f.magic.length).contentEquals(f.magic.toByteArray(Charsets.US_ASCII))) { notASave }
        require(take(1)[0].toInt() == 1) { "This save was made by a newer version of the app." }
        val id = String(take(take(1)[0].toInt() and 0xFF), Charsets.UTF_8)
        require(Catalog.parse(id).first == d.modelID) { "This save is from ${Catalog.find(id)?.modelTitle ?: "another device"}, not ${d.modelTitle}." }
        if (f.state == null) {
            require(i < b.size) { notASave }
            return mapOf(f.game to take(b.size - i))
        }
        val game = take(length())
        require(game.isNotEmpty() && (d.family != Family.V3 || game.size == 1024)) { notASave }
        val stateLen = length()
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
        val id = entries["device.txt"]?.toString(Charsets.UTF_8) ?: throw IllegalArgumentException("This isn't a Tomomix save file.")
        require(Catalog.parse(id).first == d.modelID) { "This save is from ${Catalog.find(id)?.modelTitle ?: "another device"}, not ${d.modelTitle}." }
        val result = LinkedHashMap<String, ByteArray?>()
        for (f in Paths.saveFiles(d.id)) f.name.removePrefix(d.id).let { ext -> result[ext] = entries[id + ext] }
        return result
    }
}
