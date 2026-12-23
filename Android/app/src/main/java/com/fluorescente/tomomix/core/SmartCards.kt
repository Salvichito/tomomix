package com.fluorescente.tomomix.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.data.Paths
import java.io.File

/** A TamaSma Card the player imported: their own dump of its flash chip. Its id is its file's name. */
data class SmartCard(val id: String)

/**
 * TamaSma Cards for the Smart (port of the iOS SmartCardLibrary). Nothing is
 * bundled: files live in <root>/smacards, shared by every Smart, and each
 * Smart remembers which one is in its slot. The core works on a copy, so a
 * card file never changes and its "max 3 uses" never run out.
 */
object SmartCards {
    private const val MAX_SIZE = 16 * 1024 * 1024
    private val dir get() = File(Paths.root, "smacards").apply { mkdirs() }
    private val prefs by lazy { TomomixApp.instance.getSharedPreferences("tomomix", Context.MODE_PRIVATE) }
    private fun file(id: String) = File(dir, "$id.bin")

    fun supports(d: TamaDevice) = d.family == Family.SMART

    fun all(): List<SmartCard> = (dir.listFiles() ?: emptyArray())
        .filter { it.extension == "bin" }
        .map { SmartCard(it.nameWithoutExtension) }
        .sortedBy { it.id.lowercase() }

    /**
     * Checks the file is a whole card (ios_smart_card_check) and copies it in; null if it
     * isn't. Importing the same name again replaces it.
     */
    fun import(ctx: Context, uri: Uri): SmartCard? = runCatching {
        val data = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (data.size > MAX_SIZE || NativeEngine.nSmartCardCheck(data) != 1) return null
        val id = displayName(ctx, uri).substringBeforeLast('.').replace('_', ' ').replace('/', '-').trim()
            .ifEmpty { "TamaSma Card" }
        val tmp = File(dir, "$id.bin.tmp")
        tmp.writeBytes(data)
        if (tmp.renameTo(file(id))) SmartCard(id) else null
    }.getOrNull()

    fun delete(c: SmartCard) { file(c.id).delete() }

    fun insertedId(deviceId: String): String? =
        prefs.getString("smacard.inserted.$deviceId", null)?.takeIf { file(it).exists() }
    fun setInsertedId(deviceId: String, id: String?) = prefs.edit {
        if (id == null) remove("smacard.inserted.$deviceId") else putString("smacard.inserted.$deviceId", id)
    }

    /** The inserted card's dump, or null (none, or its file is gone). */
    fun insertedData(d: TamaDevice): ByteArray? {
        if (!supports(d)) return null
        val id = insertedId(d.id) ?: return null
        return runCatching { file(id).readBytes() }.getOrNull()
    }

    fun displayName(ctx: Context, uri: Uri): String =
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: ""
}
