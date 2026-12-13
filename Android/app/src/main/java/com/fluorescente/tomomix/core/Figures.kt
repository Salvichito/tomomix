package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.data.Paths
import java.io.File

/** A Tama-Go figure the player imported: their own dump of its flash chip. */
data class TamaFigure(val id: String, val name: String, val isFullDump: Boolean, val file: File)

/**
 * Gotchi Figures for the Tama-Go (port of the iOS FigureLibrary). Nothing
 * is bundled: files live in <root>/figures, shared by every Tama-Go, and
 * each Tama-Go remembers which one is plugged in (it stays plugged across
 * launches and catch-up, like on the toy).
 */
object Figures {
    private const val FULL_DUMP = 1024 * 1024
    private const val MAX_SIZE = 16 * 1024 * 1024
    private val dir get() = File(Paths.root, "figures").apply { mkdirs() }
    private val prefs by lazy { TomomixApp.instance.getSharedPreferences("tomomix", Context.MODE_PRIVATE) }

    fun supports(d: TamaDevice) = d.modelID == "tamago"

    fun all(): List<TamaFigure> = (dir.listFiles() ?: emptyArray())
        .filter { it.extension == "bin" }
        .map { TamaFigure(it.nameWithoutExtension, it.nameWithoutExtension, it.length() > FULL_DUMP, it) }
        .sortedBy { it.name.lowercase() }

    /** Checks it's a figure dump (AA 55 at byte 1, as the toy does) and copies it in. */
    fun import(ctx: Context, uri: Uri): TamaFigure {
        var data = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error(tr(R.string.the_file_couldn_t_be_read))
        if (data.size < 3 || data.size > MAX_SIZE || data[1] != 0xAA.toByte() || data[2] != 0x55.toByte())
            error(tr(R.string.this_isn_t_a_tama_go_figure_dump))
        // Some dumping tools add a text trailer ("DONE") past the 4 MB chip.
        val chip = 4 * 1024 * 1024
        if (data.size in (chip + 1)..(chip + 16)) data = data.copyOf(chip)
        val full = data.size > FULL_DUMP
        var base = cleanName(displayName(ctx, uri).substringBeforeLast('.'))
        if (base.isEmpty()) base = "Figure ${if (data.size > 0x13) data[0x13].toInt() and 0xFF else 0}"
        val id = (if (full) "$base (full)" else base).replace('/', '-')
        val dest = File(dir, "$id.bin")
        val tmp = File(dir, "$id.bin.tmp")
        tmp.writeBytes(data)
        tmp.renameTo(dest)
        return TamaFigure(id, id, full, dest)
    }

    fun delete(f: TamaFigure) {
        f.file.delete()
        // Unplug it from any Tama-Go that had it.
        prefs.all.keys.filter { it.startsWith("figure.plugged.") && prefs.getString(it, null) == f.id }
            .forEach { k -> prefs.edit { remove(k) } }
    }

    fun pluggedId(deviceId: String): String? = prefs.getString("figure.plugged.$deviceId", null)
    fun setPluggedId(deviceId: String, id: String?) = prefs.edit {
        if (id == null) remove("figure.plugged.$deviceId") else putString("figure.plugged.$deviceId", id)
    }

    /** The plugged-in figure's dump, or null (none, or its file is gone). */
    fun pluggedData(d: TamaDevice): ByteArray? {
        if (!supports(d)) return null
        val id = pluggedId(d.id) ?: return null
        return File(dir, "$id.bin").takeIf { it.exists() }?.readBytes()
    }

    /** "(03)_Tama-Go_Mametchi" or "Tama-Go_Mametchi_Figure" -> "Mametchi". */
    private fun cleanName(raw: String): String = raw.replace('_', ' ')
        .replace(Regex("^\\(\\d+\\)\\s*"), "")
        .replace(Regex("(?i)^tama-?go\\s*"), "")
        .replace(Regex("(?i)\\s*figure$"), "")
        .trim()

    private fun displayName(ctx: Context, uri: Uri): String =
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: ""
}
