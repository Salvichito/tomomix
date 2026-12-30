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
        /** Plus Color, Hexagontchi: hiragana only; their name font has no A–Z. */
        data class Kana5(val offset: Int) : Format()
        /** iD family and P's: their name font also has katakana, A–Z and 0–9, English patch or not. */
        data class Color5(val offset: Int) : Format()
        /** Plus Color with the English patch: A–Z drawn over the first 26 kana. */
        data class Patched5(val offset: Int) : Format()
        data class Latin5(val offset: Int) : Format()
        data class Pairs8(val offset: Int) : Format()
        data object TamaGo : Format()
        data class T18(val page: Int, val latinOnly: Boolean) : Format()
        /** Some: T18's spot, with Hangul in KS X 1001 and the rest behind the byte 0xB0 (iOS Format.hangul). */
        data object Some : Format()
        data object V3 : Format()
        data object UratamaPet : Format()
        /** Uratama with the English patch: A–Z, a–z and 0–9 drawn over the kana. */
        data object PatchedUratamaPet : Format()
        data object Mix : Format()
        data object Smart : Format()
        data object Pix : Format()
    }

    private fun format(id: String): Format? = when (id) {
        "plus-color" -> Format.Kana5(45841)
        RomLayout.PLUS_COLOR_ENGLISH -> Format.Patched5(45841)
        "plus-color-hexa" -> Format.Kana5(45845)
        "id", "id-melody" -> Format.Color5(45986)
        "idl" -> Format.Color5(46085)
        // English iD L ("IDLE"): its own build, memory 32 bytes further on.
        RomLayout.IDL_ENGLISH -> Format.Latin5(46117)
        "ps" -> Format.Color5(5295) // A0 RAM 0x1307; see ps_repair_month in periph.c
        "4u" -> Format.Pairs8(5044)
        "4u-plain" -> Format.Pairs8(5308)
        "tamago" -> Format.TamaGo
        "connection-v3" -> Format.V3
        "mix" -> Format.Mix
        "smart" -> Format.Smart
        "pix" -> Format.Pix
        "on-fairy", "on-magic", "on-wonder-garden" -> Format.T18(8, true)
        "meets-fairy", "meets-magical", "meets-magical-v61", "meets-pastel", "meets-sanrio", "meets-sweets", "meets-fantasy" -> Format.T18(4, false)
        "some-fairy", "some-magical" -> Format.Some
        else -> null
    }

    /** Settings > Pet's Name: the V3's has its owner name's codes; the Uratama has a pet's name only. */
    private fun petFormat(id: String): Format? = when (id) {
        "uratama" -> Format.UratamaPet
        RomLayout.URATAMA_ENGLISH -> Format.PatchedUratamaPet
        else -> format(id)
    }

    fun supports(id: String) = format(id) != null

    fun hint(id: String, pet: Boolean = false): String = when (val f = if (pet) petFormat(id) else format(id)) {
        is Format.Kana5, Format.UratamaPet -> tr(R.string.up_to_5_letters_this_device_only_has_hir)
        is Format.Color5 -> tr(R.string.up_to_5_letters_a_z_numbers_hiragana_or)
        is Format.Latin5, is Format.Patched5, Format.PatchedUratamaPet -> tr(R.string.up_to_5_letters_a_z_numbers_and)
        is Format.Pairs8, Format.Mix, Format.Smart -> tr(R.string.up_to_8_letters_a_z_numbers_hiragana_or)
        is Format.T18 -> if (f.latinOnly) tr(R.string.up_to_8_letters_a_z_and_numbers) else tr(R.string.up_to_8_letters_a_z_numbers_hiragana_or)
        Format.Some -> tr(R.string.up_to_8_letters_hangul)
        Format.Pix -> tr(R.string.up_to_8_letters_a_z_and_numbers)
        Format.TamaGo -> tr(R.string.up_to_8_letters_a_z_numbers_and)
        Format.V3 -> tr(R.string.up_to_5_letters_a_z_and)
        null -> ""
    }

    /** The bytes to write, or an error message for the player. */
    fun encode(text: String, id: String, pet: Boolean = false): Result<ByteArray> {
        val f = (if (pet) petFormat(id) else format(id)) ?: return Result.failure(IllegalArgumentException(tr(R.string.this_device_doesn_t_keep_a_name)))
        val t = text.trim()
        if (t.isEmpty()) return Result.failure(IllegalArgumentException(tr(R.string.type_a_name_first)))
        return when (f) {
            is Format.Kana5 -> codes(hiragana(t), kanaTable, 5).map { c ->
                withOffset(f.offset, c.map { it.toByte() } + List(5 - c.size) { 108.toByte() })
            }
            Format.UratamaPet -> codes(hiragana(t), uratamaTable, 5).map { c -> (c.map { it.toByte() } + List(5 - c.size) { 0.toByte() }).toByteArray() }
            Format.PatchedUratamaPet -> codes(t, uratamaEnglishTable, 5).map { c -> (c.map { it.toByte() } + List(5 - c.size) { 0.toByte() }).toByteArray() }
            is Format.Color5 -> fiveLetters(t, colorTable, f.offset)
            is Format.Patched5 -> fiveLetters(t, plusColorEnglishTable, f.offset)
            is Format.Latin5 -> fiveLetters(t, idlEnglishTable, f.offset)
            is Format.Pairs8 -> codes(t.uppercase(), fourUTable, 8).map { c ->
                withOffset(f.offset, pairs(4, c))
            }
            is Format.T18 -> codes(t.uppercase(), if (f.latinOnly) onTable else fourUTable, 8).map { c -> pairs(f.page, c).toByteArray() }
            Format.Some -> some(t, 8)
            Format.TamaGo -> codes(t.uppercase(), tamaGoTable, 8).map { c -> (c.map { it.toByte() } + List(8 - c.size) { 0.toByte() }).toByteArray() }
            Format.V3 -> codes(t.uppercase(), v3Table, 5).map { c -> (c.map { it.toByte() } + List(5 - c.size) { 0.toByte() }).toByteArray() }
            // The m!x core finds the spot itself, so no offset in front.
            Format.Mix -> codes(t.uppercase(), fourUTable, 8).map { c -> pairs(4, c).toByteArray() }
            Format.Smart -> codes(t.uppercase(), smartTable, 8).map { c -> (c.map { it.toByte() } + List(8 - c.size) { 0.toByte() }).toByteArray() }
            Format.Pix -> codes(t.uppercase(), pixTable, 8).map { c -> (c.map { it.toByte() } + List(8 - c.size) { 0.toByte() }).toByteArray() }
        }
    }

    private fun fiveLetters(t: String, table: Map<Char, Int>, offset: Int) = codes(t.uppercase(), table, 5).map { c ->
        withOffset(offset, c.map { it.toByte() } + List(5 - c.size) { 108.toByte() })
    }

    /** Romaji and katakana to hiragana; "v" is read as "b" (Salvi becomes さるび). */
    private fun hiragana(text: String): String {
        var kana = text.lowercase().replace('v', 'b')
        kana = runCatching { Transliterator.getInstance("Latin-Hiragana").transliterate(kana) }.getOrDefault(kana)
        kana = kana.replace("ゐ", "い").replace("ゑ", "え")
        return runCatching { Transliterator.getInstance("Katakana-Hiragana").transliterate(kana) }.getOrDefault(kana)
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
        if (missing.isNotEmpty()) return cantShow(missing)
        if (out.size > max) return tooLong(max)
        return Result.success(out)
    }

    /** Hangul as the toy stores it (KS X 1001, its font's 2,350 syllables); the rest from [someTable], behind 0xB0. */
    private fun some(text: String, max: Int): Result<ByteArray> {
        val korean = java.nio.charset.Charset.forName("EUC-KR")
        val out = ArrayList<Byte>()
        val missing = LinkedHashSet<Char>()
        for (ch in java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC).uppercase()) {
            val code = someTable[ch]
            val pair = if (code != null) byteArrayOf(0xB0.toByte(), code.toByte()) else ch.toString().toByteArray(korean)
            if (code != null || (pair.size == 2 && (pair[0].toInt() and 0xFF) in 0xB0..0xC8 && (pair[1].toInt() and 0xFF) >= 0xA1)) {
                out += pair[0]; out += pair[1]
            } else missing.add(ch)
        }
        if (missing.isNotEmpty()) return cantShow(missing)
        if (out.size > max * 2) return tooLong(max)
        while (out.size < 18) out += 0
        return Result.success(out.toByteArray())
    }

    private fun <T> cantShow(missing: Collection<Char>): Result<T> = Result.failure(IllegalArgumentException(
        tr(R.string.this_device_can_t_show) + missing.joinToString(" ") { if (it == ' ') tr(R.string.spaces) else it.toString() }))

    private fun <T> tooLong(max: Int): Result<T> =
        Result.failure(IllegalArgumentException(tr(R.string.that_s_too_long_this_device_allows_x_let, max)))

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
    /** Uratama: the color kana, but no ・, so the symbols after it sit one lower (iOS uratamaTable). */
    private val uratamaTable = table(listOf(
        0 to " ", 0 to "　",
        1 to "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん",
        47 to "ぁぃぅぇぉっゃゅょ",
        56 to "がぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽ",
        81 to "ー〜…、。()「」.!?&○×♥",
        98 to "★@♪", 104 to "→←",
        81 to "-", 82 to "~", 86 to "（）", 90 to "．！？＆", 96 to "❤",
    ))
    /** Uratama with the English patch (iOS uratamaEnglishTable). Capitals and small letters are different codes. */
    private val uratamaEnglishTable = table(listOf(
        0 to " 　",
        1 to "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789",
        63 to "áéíóúüñç¿¡'+/:\"\$,=",
        81 to "ー〜…、。()「」.!?&○×♥",
        98 to "★@♪", 104 to "→←",
        81 to "-", 82 to "~", 86 to "（）", 90 to "．！？＆", 96 to "❤",
        63 to "ÁÉÍÓÚÜÑÇ", 73 to "’", 77 to "”", 77 to "“",
    ))
    private val kanaTable = table(kanaRuns + listOf(108 to " 　"))
    /** iD, iD L (Japanese) and P's: the 4U's codes, without ヴ, % and + (iOS colorTable). */
    private val colorTable = table(kanaRuns + listOf(
        97 to "♡", 108 to " 　", 109 to "0123456789",
        119 to "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン",
        165 to "ァィゥェォッャュョ",
        174 to "ガギグゲゴザジズゼゾダヂヅデドバビブベボパピプペポ",
        224 to "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
    ))
    /** Plus Color with the English patch (iOS plusColorEnglishTable). */
    private val plusColorEnglishTable = table(listOf(
        1 to "ABCDEFGHIJKLMNOPQRSTUVWXYZ", 108 to " 　", 109 to "0123456789",
        81 to "ー〜…、。()'」.・!?&○×♥", 99 to "★", 101 to "♪",
        81 to "-", 82 to "~", 84 to ",", 86 to "（）’", 90 to "．", 92 to "！？", 94 to "＆", 97 to "❤♡",
    ))
    private val fourUTable = table(kanaRuns + listOf(
        108 to " 　", 109 to "0123456789",
        119 to "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン",
        165 to "ァィゥェォッャュョ",
        174 to "ガギグゲゴザジズゼゾダヂヅデドバビブベボパピプペポヴ",
        224 to "ABCDEFGHIJKLMNOPQRSTUVWXYZ", 250 to "%", 252 to "+",
    ))
    /** Some: the codes behind 0xB0 (iOS someTable). */
    private val someTable = table(listOf(
        0x40 to "ABCDEFGHIJKLMNOPQRSTUVWXYZ%", 0x5C to "+",
        0x60 to "0123456789",
        0x70 to "ー〜…,.()「」。・!?&○×♡☀★@♪",
        0x8B to " 　",
        0x70 to "-", 0x71 to "~", 0x75 to "（）", 0x7B to "！？＆", 0x80 to "♥❤",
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
    /** Plus Color with the English patch: same memory, other letters, so only [nameID] tells it apart. */
    const val PLUS_COLOR_ENGLISH = "plus-color-en"
    /** Uratama with the English patch: same memory and other letters, like the Plus Color's. */
    const val URATAMA_ENGLISH = "uratama-en"
    private const val URATAMA_MARK_AT = 0x7FFE0
    private const val URATAMA_MARK_SIZE = 18
    /** The second one is from the first patches (until Patch 2). */
    private val URATAMA_MARKS = listOf("URATAMA EN VERSION", "TOMOMIX URATAMA EN").map { it.toByteArray(Charsets.US_ASCII) }
    private const val IDL_ENGLISH_RESET_VECTOR = 0x024CAA72L

    /**
     * [layoutID], or a more specific ID where a patch changed the letters (for
     * [OwnerName]). The Plus Color patches are known by the W-Z they draw over four
     * kana, by hash; any other patch counts as unpatched. The Uratama patch
     * carries a mark. Same as iOS.
     */
    fun nameID(device: TamaDevice): String {
        val id = layoutID(device)
        if (id == "uratama") {
            val mark = runCatching {
                java.io.RandomAccessFile(com.fluorescente.tomomix.data.Paths.rom(device.id), "r").use { f ->
                    f.seek(URATAMA_MARK_AT.toLong()); ByteArray(URATAMA_MARK_SIZE).also { f.readFully(it) }
                }
            }.getOrNull()
            return if (mark != null && URATAMA_MARKS.any { mark.contentEquals(it) }) URATAMA_ENGLISH else id
        }
        if (id != "plus-color") return id
        val glyphs = runCatching {
            java.io.RandomAccessFile(com.fluorescente.tomomix.data.Paths.rom(device.id), "r").use { f ->
                f.seek(0x29C37C); ByteArray(336).also { f.readFully(it) }
            }
        }.getOrNull() ?: return id
        var hash = 0L
        for (b in glyphs) hash = hash * 0x100000001B3L + (b.toLong() and 0xFF) + 1
        // EN Final and our patches up to 4; our Patch 5 on
        return if (hash == 0x36F67E83FA2FE142L || hash == 0xE85499BEA63A4378uL.toLong()) PLUS_COLOR_ENGLISH else id
    }

    /** Whether [rom] is an Uratama with the English patch, by the mark in its unused end. */
    fun isUratamaEnglish(rom: ByteArray): Boolean =
        rom.size == 0x80000 && URATAMA_MARKS.any { mark -> mark.indices.all { rom[URATAMA_MARK_AT + it] == mark[it] } }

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
