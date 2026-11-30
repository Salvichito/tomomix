package com.fluorescente.tomomix.core

/**
 * Downloads (DLC) for the colour Tamas that had them (P's, iD L, iD, iD
 * Melody, 4U, 4U+; Plus Color used codes instead). Port of the iOS
 * DownloadStore: upstream's installer (dlc.c) knows where everything goes;
 * this only reads its answers (dlc_jni.c) and words them for people.
 */
object Downloads {
    data class Slot(val kind: Int, val index: Int, val occupied: Boolean, val name: String, val english: String?, val itemId: String) {
        val displayName: String get() = english?.takeIf { it.isNotEmpty() } ?: name.ifEmpty { itemId.ifEmpty { "Unnamed download" } }
    }
    data class Category(val kind: Int, val label: String, val slots: List<Slot>) {
        val used get() = slots.count { it.occupied }
    }
    data class Result(val fileName: String, val itemName: String, val category: String?, val failure: String?)

    fun supported(id: String) = runCatching { NativeEngine.nDlcSupported(id) }.getOrDefault(false)

    private const val FS = '\u001f'
    private const val RS = '\u001e'

    fun parseList(raw: String?): List<Category> {
        if (raw.isNullOrEmpty()) return emptyList()
        val slots = raw.split(RS).filter { it.isNotEmpty() }.mapNotNull { r ->
            val f = r.split(FS)
            if (f.size < 7) return@mapNotNull null
            f[1] to Slot(f[0].toInt(), f[2].toInt(), f[3] == "1", f[5], f[6].ifEmpty { null }, f[4])
        }
        return slots.groupBy { it.second.kind }.map { (kind, l) -> Category(kind, l.first().first, l.map { it.second }) }
    }

    fun parseResult(fileName: String, raw: String?): Result {
        val f = (raw ?: "0$FS$FS$FS$FS${FS}cannot open").split(FS)
        val ok = f.getOrNull(0) == "1"
        val name = f.getOrNull(3)?.ifEmpty { null } ?: f.getOrNull(2).orEmpty()
        val category = f.getOrNull(4)?.ifEmpty { null }
        val error = f.getOrNull(5).orEmpty()
        return Result(fileName, name, category, if (ok) null else friendly(error, category))
    }

    /** The installer's own wording is for its developers; these are the cases people meet. */
    private fun friendly(error: String, category: String?): String = when {
        error.startsWith("mismatch:") -> "This Tama's save looks like a ${error.removePrefix("mismatch:")}. Nothing was changed."
        "store full" in error -> if (category != null) "No free $category slot. Remove one first, then try again."
            else "No free slot for this. Remove a download first, then try again."
        "already installed" in error -> "Already installed."
        "no TAMAGO payload" in error || "empty file" in error -> "This isn't a Tamagotchi download file."
        "MAC mismatch" in error -> "This download file is damaged."
        "no route" in error -> "This download isn't made for this Tama."
        "cannot open" in error || "short read" in error -> "The file couldn't be read."
        else -> error.replaceFirstChar { it.uppercase() }
    }
}
