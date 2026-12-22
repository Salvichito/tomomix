package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.icu.text.Transliterator

/**
 * "Your Name": the owner's name written into the toy's own memory, in its
 * own letter codes (port of the iOS OwnerName). The colour core takes the
 * bytes prefixed with their offset in its state (see fam_ctama.c).
 */
object OwnerName {
    private sealed class Format {
        data class Kana5(val offset: Int) : Format()
        data class Latin5(val offset: Int) : Format()
        data class Pairs8(val offset: Int) : Format()
        data object TamaGo : Format()
        data class T18(val page: Int, val latinOnly: Boolean) : Format()
        data object V3 : Format()
        data object Mix : Format()
        data object Smart : Format()
        data object Pix : Format()
    }

    private fun format(id: String): Format? = when (id) {
        "plus-color" -> Format.Kana5(45841)
        "plus-color-hexa" -> Format.Kana5(45845)
        "id", "id-melody" -> Format.Kana5(45986)
        "idl" -> Format.Kana5(46085)
        // English iD L ("IDLE"): its own build, memory 32 bytes further on.
        RomLayout.IDL_ENGLISH -> Format.Latin5(46117)
        "ps" -> Format.Kana5(5295) // A0 RAM 0x1307; see ps_repair_month in periph.c
        "4u" -> Format.Pairs8(5044)
        "4u-plain" -> Format.Pairs8(5308)
        "tamago" -> Format.TamaGo
        "connection-v3" -> Format.V3
        "mix" -> Format.Mix
        "smart" -> Format.Smart
        "pix" -> Format.Pix
        "on-fairy", "on-magic", "on-wonder-garden" -> Format.T18(8, true)
        "meets-fairy", "meets-magical", "meets-magical-v61", "meets-pastel", "meets-sanrio", "meets-sweets", "meets-fantasy" -> Format.T18(4, false)
        else -> null
    }

    fun supports(id: String) = format(id) != null

    fun hint(id: String): String = when (val f = format(id)) {
        is Format.Kana5 -> tr(R.string.up_to_5_letters_this_device_only_has_hir)
        is Format.Latin5 -> tr(R.string.up_to_5_letters_a_z_numbers_and)
        is Format.Pairs8, Format.Mix, Format.Smart -> tr(R.string.up_to_8_letters_a_z_numbers_hiragana_or)
        is Format.T18 -> if (f.latinOnly) tr(R.string.up_to_8_letters_a_z_and_numbers) else tr(R.string.up_to_8_letters_a_z_numbers_hiragana_or)
        Format.Pix -> tr(R.string.up_to_8_letters_a_z_and_numbers)
        Format.TamaGo -> tr(R.string.up_to_8_letters_a_z_numbers_and)
        Format.V3 -> tr(R.string.up_to_5_letters_a_z_and)
        null -> ""
    }

    /** The bytes to write, or an error message for the player. */
    fun encode(text: String, id: String): Result<ByteArray> {
        val f = format(id) ?: return Result.failure(IllegalArgumentException(tr(R.string.this_device_doesn_t_keep_a_name)))
        val t = text.trim()
        if (t.isEmpty()) return Result.failure(IllegalArgumentException(tr(R.string.type_a_name_first)))
        return when (f) {
            is Format.Kana5 -> {
                var kana = t.lowercase().replace('v', 'b')
                kana = runCatching { Transliterator.getInstance("Latin-Hiragana").transliterate(kana) }.getOrDefault(kana)
                kana = kana.replace("ゐ", "い").replace("ゑ", "え")
                kana = runCatching { Transliterator.getInstance("Katakana-Hiragana").transliterate(kana) }.getOrDefault(kana)
                codes(kana, kanaTable, 5).map { c ->
                    val body = c.map { it.toByte() } + List(5 - c.size) { 108.toByte() }
                    withOffset(f.offset, body)
                }
            }
            is Format.Latin5 -> codes(t.uppercase(), idlEnglishTable, 5).map { c ->
                withOffset(f.offset, c.map { it.toByte() } + List(5 - c.size) { 108.toByte() })
            }
            is Format.Pairs8 -> codes(t.uppercase(), fourUTable, 8).map { c ->
                withOffset(f.offset, pairs(4, c))
            }
            is Format.T18 -> codes(t.uppercase(), if (f.latinOnly) onTable else fourUTable, 8).map { c -> pairs(f.page, c).toByteArray() }
            Format.TamaGo -> codes(t.uppercase(), tamaGoTable, 8).map { c -> (c.map { it.toByte() } + List(8 - c.size) { 0.toByte() }).toByteArray() }
            Format.V3 -> codes(t.uppercase(), v3Table, 5).map { c -> (c.map { it.toByte() } + List(5 - c.size) { 0.toByte() }).toByteArray() }
            // The m!x core finds the spot itself, so no offset in front.
            Format.Mix -> codes(t.uppercase(), fourUTable, 8).map { c -> pairs(4, c).toByteArray() }
            Format.Smart -> codes(t.uppercase(), smartTable, 8).map { c -> (c.map { it.toByte() } + List(8 - c.size) { 0.toByte() }).toByteArray() }
            Format.Pix -> codes(t.uppercase(), pixTable, 8).map { c -> (c.map { it.toByte() } + List(8 - c.size) { 0.toByte() }).toByteArray() }
        }
    }

    private fun pairs(page: Int, c: List<Int>): List<Byte> {
        val out = ArrayList<Byte>()
        for (code in c) { out += page.toByte(); out += code.toByte() }
        while (out.size < 18) out += 0
        return out
    }

    private fun withOffset(off: Int, body: List<Byte>) =
        (listOf((off and 0xFF).toByte(), (off shr 8 and 0xFF).toByte()) + body).toByteArray()

    private fun codes(text: String, table: Map<Char, Int>, max: Int): Result<List<Int>> {
        val out = ArrayList<Int>()
        val missing = LinkedHashSet<Char>()
        for (ch in text) table[ch]?.let { out += it } ?: missing.add(ch)
        if (missing.isNotEmpty()) return Result.failure(IllegalArgumentException(
            tr(R.string.this_device_can_t_show) + missing.joinToString(" ") { if (it == ' ') tr(R.string.spaces) else it.toString() }))
        if (out.size > max) return Result.failure(IllegalArgumentException(tr(R.string.that_s_too_long_this_device_allows_x_let, max)))
        return Result.success(out)
    }

    private fun table(runs: List<Pair<Int, String>>): Map<Char, Int> {
        val t = HashMap<Char, Int>()
        for ((start, chars) in runs) chars.forEachIndexed { i, ch -> if (ch !in t) t[ch] = start + i }
        return t
    }

    private val kanaRuns = listOf(
        1 to "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん",
        47 to "ぁぃぅぇぉっゃゅょ",
        56 to "がぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽ",
        81 to "ー〜…、。()「」.・!?&○×♥",
        99 to "★", 101 to "♪",
        81 to "-", 82 to "~", 86 to "（）", 90 to "．", 92 to "！？", 94 to "＆", 97 to "❤",
    )
    private val v3Table = table(listOf(0x51 to "ABCDEFGHIJ!?KLM", 0x60 to "NOPQRSTUVWXYZ", 0x5B to "！", 0x5C to "？"))
    private val kanaTable = table(kanaRuns + listOf(108 to " 　"))
    private val fourUTable = table(kanaRuns + listOf(
        108 to " 　", 109 to "0123456789",
        119 to "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン",
        165 to "ァィゥェォッャュョ",
        174 to "ガギグゲゴザジズゼゾダヂヅデドバビブベボパピプペポヴ",
        224 to "ABCDEFGHIJKLMNOPQRSTUVWXYZ", 250 to "%", 252 to "+",
    ))
    private val onTable = table(listOf(108 to " 　", 109 to "0123456789", 224 to "ABCDEFGHIJKLMNOPQRSTUVWXYZ"))
    /** English iD L: the 4U's A–Z and 0–9 codes plus the shared color symbols (iOS idlEnglishTable). */
    private val idlEnglishTable = table(listOf(
        108 to " 　", 109 to "0123456789", 224 to "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
        81 to "ー〜…、。()「」.・!?&○×♥", 99 to "★", 101 to "♪",
        81 to "-", 82 to "~", 84 to ",", 86 to "（）", 90 to "．", 92 to "！？", 94 to "＆", 97 to "❤♡",
    ))
    private val tamaGoTable = table(listOf(1 to "ABCDEFGHIJKLMNOPQRSTUVWXYZ", 27 to "0123456789", 37 to ".!?"))
    /** Smart: the kana are in the color toys' order, with codes of their own (iOS smartTable). */
    private val smartTable = table(listOf(
        1 to " 　",
        2 to "0123456789+-",
        15 to "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん",
        61 to "ぁぃぅぇぉっゃゅょ",
        70 to "がぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽ",
        95 to "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン",
        141 to "ァィゥェォッャュョ",
        150 to "ガギグゲゴザジズゼゾダヂヅデドバビブベボパピプペポヴー〜…、。()「」.・!?&○×♡",
        194 to "★",
        196 to "♪",
        204 to "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
        177 to "~",
        181 to "（）",
        185 to "．",
        187 to "！？＆",
        192 to "♥❤",
    ))
    /** Pix, same on both kinds of firmware; no kana (iOS pixTable). */
    private val pixTable = table(listOf(
        1 to " 　",
        2 to "0123456789+-ABCDEFGHIJKLMNOPQRSTUVWXYZÀÁÂÃÄÆÇÉÈÊËÎÏÓÔÕÖŒÙÚÛÜŸÍÑ",
        66 to "~…,:()",
        74 to ".'!?&○×♥",
        83 to "★",
        85 to "♪",
        75 to "’",
        81 to "❤♡",
    ))
}

/**
 * Which firmware build a Tama runs, for the name and points spots (port of
 * the iOS RomLayout): its model ID, or a more specific ID where one build
 * is laid out differently. Told apart by the ROM's power-up jump address.
 * The C side does the same for points (fam_ctama.c layout_of).
 */
object RomLayout {
    const val IDL_ENGLISH = "idl-en"
    private const val IDL_ENGLISH_RESET_VECTOR = 0x024CAA72L

    fun layoutID(device: TamaDevice): String {
        if (device.modelID != "idl") return device.modelID
        val b = runCatching {
            java.io.RandomAccessFile(com.fluorescente.tomomix.data.Paths.rom(device.id), "r").use { f ->
                f.seek(0x400000); ByteArray(4).also { f.readFully(it) }
            }
        }.getOrNull() ?: return device.modelID
        val v = (b[0].toLong() and 0xFF) or ((b[1].toLong() and 0xFF) shl 8) or
            ((b[2].toLong() and 0xFF) shl 16) or ((b[3].toLong() and 0xFF) shl 24)
        return if (v == IDL_ENGLISH_RESET_VECTOR) IDL_ENGLISH else device.modelID
    }
}
