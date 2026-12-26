package com.fluorescente.tomomix.core

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.data.Paths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Whether a Tama's ROM can put Japanese on its screen, so Live Translation is
 * only offered where it helps. Read from the ROM's own contents: file names
 * say nothing, and English patches keep the Japanese ROM's jump address.
 * Anything not positively recognized as English counts as Japanese, so the
 * button never goes missing where it's needed. Same rules as iOS RomLanguage.
 * Each ROM is read once, off the main thread, and the answer kept until the
 * file changes.
 */
object RomLanguage {
    /** Part of the stored answer; raise it when the rules in [RomText] change. */
    private const val RULES_VERSION = 5

    private val prefs by lazy { TomomixApp.instance.getSharedPreferences("romLanguage", Context.MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val reading = HashSet<String>()

    /** Bumped when an answer comes in, so whatever asked is drawn again. */
    private var revision by mutableIntStateOf(0)

    fun mayBeJapanese(d: TamaDevice): Boolean {
        when (d.family) {
            // Never released with Japanese text, or not a ROM at all.
            Family.T7, Family.PIX, Family.J2ME, Family.TOMOMIX -> return false
            Family.CTAMA, Family.V1, Family.T18, Family.V3, Family.MIX, Family.SMART -> {}
        }
        @Suppress("UNUSED_EXPRESSION") revision
        val file = Paths.rom(d.id)
        val stamp = "$RULES_VERSION-${file.length()}-${file.lastModified()}:"
        val known = prefs.getString(d.id, null)
        if (known != null && known.startsWith(stamp)) return known != stamp + "en"
        if (file.exists() && reading.add(d.id + stamp)) scope.launch {
            val english = withContext(Dispatchers.IO) {
                runCatching { RomText.isEnglish(file.readBytes(), d.family) }.getOrNull()
            }
            reading.remove(d.id + stamp)
            if (english != null) {
                prefs.edit { putString(d.id, stamp + if (english) "en" else "ja") }
                revision++
            }
        }
        return true
    }
}

/**
 * The rules themselves. Checked 2026-12-22 on 54 dumps (Japanese, English,
 * Spanish and fan-translated). Where A-Z words are counted, the English ROMs
 * have 229 or more and the Japanese ones 18 or fewer.
 */
internal object RomText {
    private const val PRIME = 0x100000001B3L

    fun isEnglish(rom: ByteArray, family: Family): Boolean = when (family) {
        // Santaclautchi (written in English), P1 (English), our patches
        Family.V1 -> rom.size == 0x20000 || fingerprint(rom) == 0xEF932FA1.toInt() || hasEnglishMark(rom)
        Family.V3 -> fingerprint(rom) == 0x01E1CFB3 || RomLayout.isUratamaEnglish(rom) // Connection V3 (US/EU)
        Family.SMART -> hasWords(rom, 0xCC..0xE5, 2, 0x00, 0x00, length = 4, count = 100)
        Family.T18, Family.MIX -> hasWords(rom, 0xE0..0xF9, 2, 0x04, 0x08, length = 5, count = 100)
        Family.CTAMA ->
            hasWords(rom, 0xE0..0xF9, 2, 0x04, 0x08, length = 5, count = 100) || // 4U, 4U+
                hasWords(rom, 0xE0..0xF9, 1, 0, 0, length = 6, count = 60) || // iD L
                !hasKanaFont(rom) // Plus Color: the patch draws A-Z over the kana
        Family.T7, Family.PIX, Family.J2ME, Family.TOMOMIX -> true
    }

    /**
     * The mark our English patches of first-gen toys carry in unused program
     * space, one letter per 16-bit word. They keep the Japanese ROM's
     * fingerprint, so that can't tell them apart. The second mark is from the
     * first patches.
     */
    private fun hasEnglishMark(rom: ByteArray): Boolean = listOf("EN VERSION", "TOMOMIX EN").any { text ->
        val mark = text.flatMap { listOf(0.toByte(), it.code.toByte()) }
        (0..rom.size - mark.size step 2).any { at -> mark.indices.all { rom[at + it] == mark[it] } }
    }

    /** 32-bit FNV-1a, as in [Catalog]. */
    private fun fingerprint(rom: ByteArray): Int {
        var h = 0x811C9DC5.toInt()
        for (b in rom) h = (h xor (b.toInt() and 0xFF)) * 16777619
        return h
    }

    /**
     * Whether the ROM holds at least [count] different runs of [length] or more
     * A-Z codes, not counting runs of four or fewer different letters (picture
     * data). [step] 2: each letter is followed by a byte that is [page1] or [page2].
     */
    private fun hasWords(rom: ByteArray, letters: IntRange, step: Int, page1: Int, page2: Int, length: Int, count: Int): Boolean {
        val first = letters.first
        val last = letters.last
        val words = HashSet<Long>()
        var i = 0
        while (i + step <= rom.size) {
            var at = i
            var found = 0
            var hash = 0L
            var seen = 0
            while (at + step <= rom.size) {
                val c = rom[at].toInt() and 0xFF
                if (c < first || c > last) break
                if (step == 2) { val p = rom[at + 1].toInt(); if (p != page1 && p != page2) break }
                hash = (hash xor c.toLong()) * PRIME + 1
                seen = seen or (1 shl (c - first))
                found++
                at += step
            }
            if (found >= length && Integer.bitCount(seen) > 4 && words.add(hash) && words.size >= count) return true
            i = maxOf(at, i + 1)
        }
        return false
    }

    /**
     * Four letters of the font every untouched color ROM shares, found by hash
     * (the font itself is never stored in the app).
     */
    private fun hasKanaFont(rom: ByteArray): Boolean {
        val size = 336
        val target = 0xF21AE38D03539E65uL.toLong()
        if (rom.size < size) return false
        var out = 1L
        repeat(size) { out *= PRIME }
        var hash = 0L
        for (i in rom.indices) {
            hash = hash * PRIME + (rom[i].toLong() and 0xFF) + 1
            if (i >= size) hash -= ((rom[i - size].toLong() and 0xFF) + 1) * out
            if (i >= size - 1 && hash == target) return true
        }
        return false
    }
}
