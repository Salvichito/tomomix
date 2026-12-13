package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R

/**
 * Downloads (DLC) for the colour Tamas that had them (P's, iD L, iD, iD
 * Melody, 4U, 4U+; Plus Color used codes instead). Port of the iOS
 * DownloadStore: upstream's installer (dlc.c) knows where everything goes;
 * this only reads its answers (dlc_jni.c) and words them for people.
 */
object Downloads {
    data class Slot(val kind: Int, val index: Int, val occupied: Boolean, val name: String, val english: String?, val itemId: String) {
        val displayName: String get() = english?.takeIf { it.isNotEmpty() } ?: name.ifEmpty { itemId.ifEmpty { tr(R.string.unnamed_download) } }
    }
    data class Category(val kind: Int, val label: String, val slots: List<Slot>) {
        val used get() = slots.count { it.occupied }
    }
    data class Result(val fileName: String, val itemName: String, val category: String?, val failure: String?)

    fun supported(id: String) = runCatching { NativeEngine.nDlcSupported(id) }.getOrDefault(false)

    /** The files inside a .zip (to a folder next to it), or the file itself. */
    fun unzipIfZip(file: java.io.File): List<java.io.File> {
        // Not readNBytes: that is Android 13+ and crashes on 10–12.
        val head = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(4); var n = 0
                while (n < 4) { val r = input.read(buf, n, 4 - n); if (r < 0) break; n += r }
                buf.copyOf(n)
            }
        }.getOrNull() ?: return listOf(file)
        if (!(head.size == 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte())) return listOf(file)
        val dir = java.io.File(file.parentFile, file.name + ".unzipped").apply { deleteRecursively(); mkdirs() }
        val out = mutableListOf<java.io.File>()
        runCatching {
            java.util.zip.ZipInputStream(file.inputStream()).use { zip ->
                var entry = zip.nextEntry
                var n = 0
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val f = java.io.File(dir, "${n++}_" + entry.name.substringAfterLast('/'))
                        f.outputStream().use { zip.copyTo(it) }
                        out += f
                    }
                    entry = zip.nextEntry
                }
            }
        }
        return out.ifEmpty { listOf(file) }
    }

    private const val FS = '\u001f'
    private const val RS = '\u001e'

    /** The installer's category names (dlc.c), in the app's language. */
    private val KIND_LABELS = mapOf(
        "Accessories" to R.string.kind_accessories,
        "Backdrop" to R.string.kind_backdrop,
        "Bingo" to R.string.kind_bingo,
        "Characters" to R.string.kind_characters,
        "Clothes" to R.string.kind_clothes,
        "Clothing" to R.string.kind_clothing,
        "Coupon" to R.string.kind_coupon,
        "Daily Items" to R.string.kind_daily_items,
        "Decorations" to R.string.kind_decorations,
        "Destinations" to R.string.kind_destinations,
        "Door Icon" to R.string.kind_door_icon,
        "Game Center" to R.string.kind_game_center,
        "Games" to R.string.kind_games,
        "Gashapon" to R.string.kind_gashapon,
        "Gotchi Interior" to R.string.kind_gotchi_interior,
        "Happy Mail" to R.string.kind_happy_mail,
        "Interior" to R.string.kind_interior,
        "Items" to R.string.kind_items,
        "Letters" to R.string.kind_letters,
        "Mailbox" to R.string.kind_mailbox,
        "Meals" to R.string.kind_meals,
        "Outfits" to R.string.kind_outfits,
        "Seeds" to R.string.kind_seeds,
        "Snacks" to R.string.kind_snacks,
        "TamaDepa" to R.string.kind_tamadepa,
        "TamaMori" to R.string.kind_tamamori,
        "Toys" to R.string.kind_toys,
        "VDP Pierces" to R.string.kind_vdp_pierces,
        "VDP destinations" to R.string.kind_vdp_destinations,
        "VDP recipes" to R.string.kind_vdp_recipes,
        "Wallpapers" to R.string.kind_wallpapers
    )
    private fun kindLabel(label: String) = KIND_LABELS[label]?.let { tr(it) } ?: label

    fun parseList(raw: String?): List<Category> {
        if (raw.isNullOrEmpty()) return emptyList()
        val slots = raw.split(RS).filter { it.isNotEmpty() }.mapNotNull { r ->
            val f = r.split(FS)
            if (f.size < 7) return@mapNotNull null
            f[1] to Slot(f[0].toInt(), f[2].toInt(), f[3] == "1", f[5], f[6].ifEmpty { null }, f[4])
        }
        return slots.groupBy { it.second.kind }.map { (kind, l) -> Category(kind, kindLabel(l.first().first), l.map { it.second }) }
    }

    fun parseResult(fileName: String, raw: String?): Result {
        val f = (raw ?: "0$FS$FS$FS$FS${FS}cannot open").split(FS)
        val ok = f.getOrNull(0) == "1"
        val name = f.getOrNull(3)?.ifEmpty { null } ?: f.getOrNull(2).orEmpty()
        val category = f.getOrNull(4)?.ifEmpty { null }?.let(::kindLabel)
        val error = f.getOrNull(5).orEmpty()
        return Result(fileName, name, category, if (ok) null else friendly(error, category))
    }

    /** The installer's own wording is for its developers; these are the cases people meet. */
    private fun friendly(error: String, category: String?): String = when {
        error.startsWith("mismatch:") -> tr(R.string.this_device_s_save_looks_like_a_x_nothin, error.removePrefix("mismatch:"))
        "store full" in error -> if (category != null) tr(R.string.no_free_x_slot_remove_one_first_then_try, category)
            else tr(R.string.no_free_slot_for_this_remove_a_download)
        "already installed" in error -> tr(R.string.already_installed)
        "no TAMAGO payload" in error || "empty file" in error -> tr(R.string.this_isn_t_a_tamagotchi_download_file)
        "MAC mismatch" in error -> tr(R.string.this_download_file_is_damaged)
        "no route" in error -> tr(R.string.this_download_isn_t_made_for_this_device)
        "cannot open" in error || "short read" in error -> tr(R.string.the_file_couldn_t_be_read)
        "set up first" in error -> tr(R.string.set_up_this_device_first_name_birthday_t)
        "cannot read" in error -> tr(R.string.this_item_couldn_t_be_read)
        else -> error.replaceFirstChar { it.uppercase() }
    }
}
