package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.util.zip.ZipInputStream

/**
 * The player's MyMeets character parts (MyMeets' assets/characters files), copied into the app once for the Meets/On
 * marriage designer. Nothing of MyMeets ships with the app. Port of the iOS MyMeetsParts: the core
 * (ios_t18_marry.c) reads and draws them; this keeps the files and caches pictures.
 */
object MyMeetsParts {
    /** Body, face, head, back: the core's part letters in its order. */
    enum class Part(val letter: Char, val title: String) { BODY('B', tr(R.string.body)), FACE('M', tr(R.string.face)), HEAD('A', tr(R.string.head)), BACK('K', tr(R.string.back)) }

    private val partFile = Regex("""^\d+c\d+_(Offset|Tbl|TBL|Char)_[BMAK](_en)?\.txt$""")
    fun isPartFile(name: String) = partFile.matches(name)

    var ids: List<Int> = emptyList(); private set
    private var loaded = false
    private val cache = HashMap<String, Bitmap>()

    fun folder(ctx: Context) = File(ctx.filesDir, "mymeets/characters")
    fun isInstalled(ctx: Context) = folder(ctx).list()?.any { isPartFile(it) } == true

    /** Copies the part files out of a picked MyMeets folder (any level of it, a SAF tree) or .zip. Returns how many. */
    fun importParts(ctx: Context, uri: Uri, isTree: Boolean): Int {
        val staging = File(ctx.filesDir, "mymeets/incoming").apply { deleteRecursively(); mkdirs() }
        var n = 0
        if (isTree) {
            fun walk(docId: String) {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, docId)
                ctx.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0); val name = c.getString(1); val mime = c.getString(2)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) walk(id)
                        else if (isPartFile(name)) {
                            ctx.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(uri, id))?.use { input ->
                                File(staging, name).outputStream().use { input.copyTo(it) }
                            }
                            n++
                        }
                    }
                }
            }
            walk(DocumentsContract.getTreeDocumentId(uri))
        } else {
            ctx.contentResolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(raw).use { zip ->
                    var e = zip.nextEntry
                    while (e != null) {
                        val name = e.name.substringAfterLast('/')
                        if (!e.isDirectory && isPartFile(name)) { File(staging, name).outputStream().use { zip.copyTo(it) }; n++ }
                        e = zip.nextEntry
                    }
                }
            }
        }
        if (n == 0) { staging.deleteRecursively(); throw IllegalArgumentException(
            tr(R.string.no_mymeets_character_files_were_found_ch)) }
        val dest = folder(ctx)
        dest.deleteRecursively()
        dest.parentFile?.mkdirs()
        staging.renameTo(dest)
        loaded = false; cache.clear()
        return n
    }

    fun remove(ctx: Context) { folder(ctx).deleteRecursively(); ids = emptyList(); loaded = false; cache.clear() }

    /** Loads the parts into the core (once). */
    fun load(ctx: Context): Boolean {
        if (loaded && ids.isNotEmpty()) return true
        if (!isInstalled(ctx)) return false
        NativeEngine.nMmLoad(folder(ctx).path)
        ids = NativeEngine.nMmIds().toList()
        loaded = true; cache.clear()
        return ids.isNotEmpty()
    }

    fun usable(id: Int, p: Part) = NativeEngine.nMmUsable(id, p.letter)
    fun colorable(id: Int, p: Part) = NativeEngine.nMmColorable(id, p.letter)
    fun choices(p: Part) = ids.filter { usable(it, p) }
    val paletteCount: Int get() = NativeEngine.nMmPaletteCount()
    fun swatch(i: Int): Int = NativeEngine.nMmSwatch(i)

    fun partImage(id: Int, p: Part, palette: Int): Bitmap? =
        cache.getOrPut("$id-${p.ordinal}-$palette") { NativeEngine.nMmPart(id, p.letter, palette)?.let(::bitmap) ?: return null }

    fun partnerImage(ids: List<Int>, palettes: List<Int>): Bitmap? =
        NativeEngine.nMmPartner(ids.toIntArray(), palettes.toIntArray())?.let(::bitmap)

    private fun bitmap(argb: IntArray) = Bitmap.createBitmap(argb, 64, 64, Bitmap.Config.ARGB_8888)
}
