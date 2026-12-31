package com.fluorescente.tomomix.core

/** Which emulator core plays a device (the iOS TamaDeviceFamily). */
enum class Family(val code: Int, val hasColorScreen: Boolean) {
    CTAMA(0, true), V1(1, false), T7(2, false), T18(3, true), V3(4, false), J2ME(5, true), MIX(6, true), SMART(7, true), PIX(8, true), TOMOMIX(9, true);

    /** The color devices: Sharp pixels and LCD Screen Effect apply to them, in the app and on
     *  the widget (iOS TamaDeviceFamily.usesLCDView). A new color family belongs here. */
    val usesLcdView: Boolean get() = this == CTAMA || this == T18 || this == MIX || this == SMART || this == PIX

    /** Settings → Speed runs the whole device faster (up to 60×) rather than just its clock. */
    val hasWholeDeviceSpeed: Boolean get() = this == V1 || this == T7 || this == V3 || this == J2ME

    /** Speed stops at 60×: the whole-device ones, the m!x (its game can't take in its clock's
     *  seconds faster) and the Smart (its clock up to 10×, the whole toy beyond). */
    val speedStopsAt60: Boolean get() = hasWholeDeviceSpeed || this == MIX || this == SMART
}

/**
 * One Tama. [id] is this Tama's own name on disk (ROM, saves, backups, settings):
 * a model's first Tama uses the model's id, a second copy of the same model is
 * "<model>~2", and so on. [modelID] says which toy it is, the same for every copy:
 * every per-model rule (icons, link pairs, owner name, downloads) keys on it.
 * [title] is the player's own name for it, else the model's name (plus a number
 * on later copies). Same as iOS TamaDevice.
 */
data class TamaDevice(
    val id: String, val title: String, val romSize: Int, val family: Family,
    val modelID: String = id, val modelTitle: String = title, val copyNumber: Int = 1,
) {
    /** Tamagotchi Some, the Korean Meets: Korean text, and no phone app (so no app marriages or Mixing Meets). */
    val isSome: Boolean get() = modelID.startsWith("some-")

    /** One of the stations that stood in Japanese shops (CTama's station.c). No pet lives in it: nothing
     *  to look after, catch up on or be told about. */
    val isStation: Boolean get() = modelID.startsWith("station-")
    /** The P's Pocket Designer: a station inside, but the player's own toy, with a touch screen, one button
     *  (the heart, our A) and a clock. */
    val isDesigner: Boolean get() = modelID == "station-designer"
    /** Its clock is the player's to set, and goes on while the app is closed. A shop's station has none. */
    val keepsClock: Boolean get() = !isStation || isDesigner
    /** The picture CTama draws, in its own pixels (emu.h PANEL_W, PANEL_MAX_W). A station's is wide. */
    val lcdWidth: Int get() = if (isStation) 220 else 128
    val lcdHeight: Int get() = if (isStation) 176 else 128
    /** Width over height of the screen as its page shows it. */
    val lcdAspect: Float get() = lcdWidth.toFloat() / lcdHeight

    /** The name shown when the player hasn't named this Tama. */
    val defaultTitle: String get() = if (copyNumber > 1) "$modelTitle $copyNumber" else modelTitle

    /** The same Tama shown under [name] (null or blank: its default name). */
    fun withTitle(name: String?): TamaDevice = copy(title = name?.trim()?.takeIf { it.isNotEmpty() } ?: defaultTitle)
}

/** Port of the iOS DeviceCatalog + DeviceDetector. */
object Catalog {
    val tomomix = TamaDevice("tomomix", "Tomomix Original", 0, Family.TOMOMIX)

    private val v1 = listOf(
        TamaDevice("p1", "Tamagotchi (Original)", 12288, Family.V1),
        TamaDevice("angel", "Tamagotchi Angel", 16384, Family.V1),
        TamaDevice("morino", "Tamagotchi Morino", 16384, Family.V1),
        TamaDevice("umino", "Tamagotchi Umino", 16384, Family.V1),
        TamaDevice("genjintch", "Genjintch", 16384, Family.V1),
        TamaDevice("tamaotch", "Tamaotch", 16384, Family.V1),
        TamaDevice("mothra", "Mothra Tamagotchi", 16384, Family.V1),
        TamaDevice("yasashii", "Yasashii Tamagotchi", 16384, Family.V1),
        TamaDevice("digimon-v1", "Digital Monster Ver. 1", 16384, Family.V1),
        TamaDevice("digimon-v2", "Digital Monster Ver. 2", 16384, Family.V1),
        TamaDevice("digimon-v3", "Digital Monster Ver. 3", 16384, Family.V1),
        // Rurounik's own 128 KB program for the same chip, not a dump of the 1998 toy.
        TamaDevice("santaclautchi", "Santaclautchi", 131072, Family.V1),
    )
    private val v1Fingerprints = mapOf(
        0x1A03E02AL to "p1", 0xEF932FA1L to "p1", 0xF0A58E57L to "p1", 0xD1BF093BL to "angel",
        0x4E0B9922L to "morino", 0x0809B7FAL to "umino", 0x02E0C792L to "genjintch",
        0x5E1091E3L to "tamaotch", 0x9EBAAAF8L to "mothra", 0xDFEA1952L to "yasashii",
        0x58200E73L to "digimon-v1", 0x55DF2A89L to "digimon-v2", 0xD32D442CL to "digimon-v3",
        0x9F36140CL to "santaclautchi",
        // Fan translations into English that go around online.
        0x93602DF4L to "angel",
        0xB77A4634L to "morino",
        0x98AF5FBDL to "umino",
        0x0557F5CDL to "genjintch",
        0xB1D75AA1L to "tamaotch",
        0x7F9045CBL to "mothra",
    )
    private val t7 = listOf(
        TamaDevice("tamago", "Tama-Go", 640 * 1024, Family.T7),
        TamaDevice("tamagotchi-friends", "Tamagotchi Friends", 768 * 1024, Family.T7),
    )
    private val t18 = listOf(
        TamaDevice("on-fairy", "Tamagotchi On (Fairy)", 0x800000, Family.T18),
        TamaDevice("on-magic", "Tamagotchi On (Magic)", 0x800000, Family.T18),
        TamaDevice("on-wonder-garden", "Tamagotchi On (Wonder Garden)", 0x800000, Family.T18),
        TamaDevice("meets-fairy", "Tamagotchi Meets (Fairy)", 0x800000, Family.T18),
        TamaDevice("meets-magical", "Tamagotchi Meets (Magical)", 0x800000, Family.T18),
        TamaDevice("meets-magical-v61", "Tamagotchi Meets (Magical v61)", 0x800000, Family.T18),
        TamaDevice("meets-pastel", "Tamagotchi Meets (Pastel)", 0x800000, Family.T18),
        TamaDevice("meets-sanrio", "Tamagotchi Meets (Sanrio)", 0x800000, Family.T18),
        TamaDevice("meets-sweets", "Tamagotchi Meets (Sweets)", 0x800000, Family.T18),
        TamaDevice("meets-fantasy", "Tamagotchi Meets (Fantasy)", 0x800000, Family.T18),
        // The Korean edition: its own letters, and no APP entry in its connection menu.
        TamaDevice("some-fairy", "Tamagotchi Some (Fairy)", 0x800000, Family.T18),
        TamaDevice("some-magical", "Tamagotchi Some (Magical)", 0x800000, Family.T18),
    )
    private val t18Fingerprints = mapOf(
        0xD780545288_33EB90uL.toLong() to "on-fairy", 0x831324F3B2FA6768uL.toLong() to "on-magic",
        0xA38D22B676C53108uL.toLong() to "on-wonder-garden", 0x7056A91CC05E227FuL.toLong() to "meets-fairy",
        0x40899249C2E46D53uL.toLong() to "meets-magical", 0x6EC1D7DD380F3378uL.toLong() to "meets-magical-v61",
        0xA6FF6D0328E70278uL.toLong() to "meets-pastel", 0x3A68A53E2DB164B2uL.toLong() to "meets-sanrio",
        0x28AD63C34FA9E369uL.toLong() to "meets-sweets", 0xEA187BF0CBFA04F3uL.toLong() to "meets-fantasy",
        0x7E5538CD5BFCA4B6L to "some-fairy", 0x46180DCBFEBF4D27L to "some-magical",
        // Fan translations into English that go around online.
        0x7C17D59A2D001BF7uL.toLong() to "meets-fairy",
        0xEE14938BC89A315EuL.toLong() to "meets-magical",
        0xF2A934C0D124DC69uL.toLong() to "meets-pastel",
        0xCE424CA15AD9B377uL.toLong() to "meets-sanrio",
        0x60BCF33C1E6D841AuL.toLong() to "meets-sweets",
        0xA25E163747F3D418uL.toLong() to "meets-fantasy",
    )
    private val v3 = listOf(
        TamaDevice("connection-v3", "Tamagotchi Connection V3", 0x80000, Family.V3),
        TamaDevice("uratama", "Tamagotchi Uratama", 0x80000, Family.V3),
    )
    private val smart = listOf(TamaDevice("smart", "Tamagotchi Smart", 0x1000000, Family.SMART))
    private val pix = listOf(
        TamaDevice("pix", "Tamagotchi Pix", 0x800000, Family.PIX),
        TamaDevice("pix-party", "Tamagotchi Pix Party", 0x800000, Family.PIX),
    )
    /** Tamagotchi m!x (TryTheSauceBoss's tamagotchi-libretro core): 8 MB, told apart by content ([isMix]). */
    private val mix = listOf(TamaDevice("mix", "Tamagotchi m!x", 0x800000, Family.MIX))

    /** Old-phone Java games (.jar), told apart by their MIDlet-Name. */
    private val j2me = listOf(TamaDevice("tamagotchi-monster", "Tamagotchi Monster", 0, Family.J2ME))
    private val j2meNames = mapOf("Tamagotchi Monster" to "tamagotchi-monster")

    /** The MIDlet-Name of a .jar, or null if the bytes aren't a phone game. */
    private fun midletName(bytes: ByteArray): String? {
        if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte()) return null
        return runCatching {
            java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: return@use null
                    if (e.name.equals("META-INF/MANIFEST.MF", ignoreCase = true)) {
                        return@use z.readBytes().toString(Charsets.UTF_8).lineSequence()
                            .firstOrNull { it.startsWith("MIDlet-Name:") }?.substringAfter(':')?.trim()
                    }
                }
                @Suppress("UNREACHABLE_CODE") null
            }
        }.getOrNull()
    }

    private val ctama: List<TamaDevice> by lazy {
        NativeEngine.nCtamaDevices().map {
            val (id, title, size) = it.split('|')
            TamaDevice(id, title, size.toInt(), Family.CTAMA)
        }
    }

    /** Devices a firmware can be imported for. */
    fun all(): List<TamaDevice> = ctama + v1 + t7 + t18 + v3 + mix + smart + pix + j2me

    /** Between a model's id and the copy number in a later copy's id ("idl~2"). */
    const val COPY_SEPARATOR = "~"

    /** A Tama's id split into its model's id and its copy number. */
    fun parse(id: String): Pair<String, Int> {
        val at = id.lastIndexOf(COPY_SEPARATOR)
        val n = if (at > 0) id.substring(at + 1).toIntOrNull() else null
        return if (n != null && n > 1) id.substring(0, at) to n else id to 1
    }

    /** Copy [number] of a model (1 is its first Tama), under the name the player gave it, if any. */
    fun copyOf(model: TamaDevice, number: Int): TamaDevice {
        val n = number.coerceAtLeast(1)
        val id = if (n > 1) model.modelID + COPY_SEPARATOR + n else model.modelID
        val d = model.copy(id = id, copyNumber = n, modelID = model.modelID, modelTitle = model.modelTitle)
        return d.withTitle(com.fluorescente.tomomix.data.Settings.tamaName(id))
    }

    /** The model itself, by its own id. */
    fun findModel(id: String): TamaDevice? =
        if (id == tomomix.id) tomomix else all().firstOrNull { it.id == id }

    /** The Tama with this id (a model's first Tama or a later copy), under the player's name for it. */
    fun find(id: String): TamaDevice? {
        val (modelID, n) = parse(id)
        val model = findModel(modelID) ?: return null
        if (model.family == Family.TOMOMIX) return if (n == 1) tomomix else null
        return copyOf(model, n)
    }

    /** Every Tama of this model with a firmware on disk, in copy order. */
    fun owned(model: TamaDevice): List<TamaDevice> {
        val names = com.fluorescente.tomomix.data.Paths.roms.list().orEmpty()
        return names.filter { it.endsWith(".bin") }
            .map { parse(it.removeSuffix(".bin")) }
            .filter { it.first == model.modelID }
            .map { it.second }.distinct().sorted()
            .map { copyOf(model, it) }
    }

    /** What "Add Another" creates for this model: the lowest copy number nobody uses. */
    fun nextCopy(model: TamaDevice): TamaDevice {
        val used = owned(model).map { it.copyNumber }.toSet()
        var n = 1
        while (n in used) n++
        return copyOf(model, n)
    }

    private fun fnv32(b: ByteArray): Long {
        var h = 2166136261L
        for (x in b) h = ((h xor (x.toLong() and 0xFF)) * 16777619L) and 0xFFFFFFFFL
        return h
    }

    private fun t18Id(rom: ByteArray): String? {
        if (!isT18(rom)) return null
        var h = 0xCBF29CE484222325uL
        val n = minOf(rom.size, 0x1E0000)
        for (i in 0 until n) h = (h xor (rom[i].toULong() and 0xFFu)) * 0x100000001B3uL
        return t18Fingerprints[h.toLong()]
    }

    private fun isT18(rom: ByteArray) = rom.size == 0x800000 &&
        rom[0] == 0x53.toByte() && rom[1] == 0x50.toByte() && rom[2] == 0x49.toByte() && rom[3] == 0x49.toByte() &&
        rom[4] == 0x0C.toByte() && rom[5] == 0.toByte() && rom[6] == 0.toByte() && rom[7] == 0x20.toByte()

    /** An 8 MB m!x flash dump: vectors at the start of the flash (0x2000000), not at
     *  0x400000 as on the iD / P's / 4U. Same as iOS DeviceCatalog.isMixFirmware. */
    private fun isMix(rom: ByteArray): Boolean {
        if (rom.size != 0x800000) return false
        fun le32(o: Int): Long = (0 until 4).fold(0L) { a, i -> a or ((rom[o + i].toLong() and 0xFF) shl (8 * i)) }
        val idReset = le32(0x400000); val idDefault = le32(0x400004)
        if (idReset in 0x2400000L until 0x2800000L && idReset and 1L == 0L && idDefault in 0x2400000L until 0x2800000L) return false
        val reset = le32(0); val fallback = le32(4)
        return reset in 0x2000000L until 0x2800000L && reset and 1L == 0L && fallback in 0x2000000L until 0x2800000L
    }

    private fun isV3(rom: ByteArray): Boolean {
        if (rom.size != 0x80000) return false
        val reset = (rom[0x7FFC].toInt() and 0xFF) or ((rom[0x7FFD].toInt() and 0xFF) shl 8)
        return reset in 0xC000 until 0xFFFA
    }

    private val knownResetVectors = mapOf(
        0x024F6256L to "4u", 0x024C680AL to "4u-plain", 0x024FDFE6L to "ps", 0x024BD18AL to "idl",
        0x024C14F6L to "idl", 0x024CAA72L to "idl" /* English v53, "IDLE" */, 0x00C907FAL to "id", 0x00C939EAL to "id-melody",
        0x00C2F0ECL to "plus-color", 0x00C4215EL to "plus-color-hexa",
    )

    private val knownStations = mapOf(0x00D40692L to "station-idl", 0x00CEA40AL to "station-ps")

    private fun contains(hay: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    private fun le32(rom: ByteArray, o: Int): Long = (0 until 4).fold(0L) { a, i -> a or ((rom[o + i].toLong() and 0xFF) shl (8 * i)) }

    /** Whether the power-up addresses at [at] point into the flash at [base]. */
    private fun boots(rom: ByteArray, at: Int, base: Long, end: Long) =
        le32(rom, at) in base until end && le32(rom, at) and 1L == 0L && le32(rom, at + 4) in base until end

    /** An 8 MB in-store station: it starts halfway into the chip like the iD L and the P's, but at the
     *  address the 4 MB toys use. One of those stored twice looks the same there, and in the first half too. */
    fun isStationRom(rom: ByteArray) = rom.size == 0x800000 &&
        boots(rom, 0x400000, 0xC00000L, 0x1000000L) && !boots(rom, 0, 0xC00000L, 0x1000000L)

    /** The P's Pocket Designer starts where the iD L and the P's do, so it's told by the exact address. */
    fun isDesignerRom(rom: ByteArray) = rom.size == 0x800000 && le32(rom, 0x400000) == 0x02409F94L

    /** Whether the file is exactly one chip of a toy that can be told by its contents: a 4 MB or
     *  8 MB color toy (where its power-up addresses point), a station, m!x, Meets/On, Smart. */
    private fun isWholeChip(rom: ByteArray): Boolean {
        return when (rom.size) {
            0x400000 -> boots(rom, 0, 0xC00000L, 0x1000000L)
            0x800000 -> boots(rom, 0x400000, 0x2400000L, 0x2800000L) || isStationRom(rom) || isMix(rom) || isT18(rom)
            0x1000000 -> isSmart(rom)
            else -> false
        }
    }

    /**
     * The chip's own contents out of a dump that holds more. Modded
     * and older dumps come as the ROM repeated to fill a bigger chip (a 4 MB Plus Color
     * twice in 8 MB), with blank filler after it, or with a few extra bytes at either
     * end. Only when what's left is clearly a known toy; anything else comes back
     * unchanged. Same as iOS DeviceCatalog.wholeDump.
     */
    fun wholeDump(rom: ByteArray): ByteArray {
        if (hasPixHeader(rom) || hasHeader(rom, "PK") || isWholeChip(rom)) return rom
        for (size in listOf(0x400000, 0x800000, 0x1000000)) {
            val extra = rom.size - size
            if (extra <= 0) break
            val blank = rom[size]
            if (extra <= 0x1000 || (blank == 0.toByte() || blank == 0xFF.toByte()) && (size until rom.size).all { rom[it] == blank } ||
                (size until rom.size).all { rom[it] == rom[it - size] }) {
                rom.copyOf(size).let { if (isWholeChip(it)) return it }
            }
            if (extra <= 0x1000) rom.copyOfRange(extra, rom.size).let { if (isWholeChip(it)) return it }
        }
        return rom
    }

    /**
     * A color-Tama dump a little short of the chip size, filled out with erased
     * flash (0xFF). Some dumps stop before the end of the chip (the "IDLE" iD L
     * EN v53 is 2 KB short of 8 MB); the missing tail is 0xFF on every full dump,
     * and original TamaEmu loads such files as they are. Same as iOS
     * DeviceDetector.paddedSize. Anything else comes back unchanged.
     */
    fun padShortDump(rom: ByteArray): ByteArray {
        if (hasPixHeader(rom) || all().any { it.romSize == rom.size }) return rom
        val target = ctama.map { it.romSize }.filter { it > rom.size && it - rom.size <= 0x10000 }.minOrNull() ?: return rom
        return rom.copyOf(target).also { it.fill(0xFF.toByte(), rom.size, target) }
    }

    enum class PixIssue { GENERAL_PLUS, UNSUPPORTED }
    data class Detection(val candidates: List<TamaDevice>, val certain: Boolean, val pixIssue: PixIssue? = null)

    private fun hasHeader(rom: ByteArray, header: String) =
        rom.size >= header.length && header.indices.all { rom[it] == header[it].code.toByte() }

    private fun hasPixHeader(rom: ByteArray) = hasHeader(rom, "SNC7320A") || hasHeader(rom, "PGpssiipps")

    // Same boot region and IDs as ios_pix_firmware. Decide before the
    // generic 8 MB fallback can offer an unrelated model.
    private fun detectPix(rom: ByteArray): Detection {
        val unknown = Detection(emptyList(), false, PixIssue.UNSUPPORTED)
        if (rom.size != 0x800000) return unknown
        val crc = java.util.zip.CRC32().apply { update(rom, 0x1000, 0x20000) }.value
        if (hasHeader(rom, "PGpssiipps")) {
            return if (crc == 0xEE60E4A1L) Detection(emptyList(), false, PixIssue.GENERAL_PLUS) else unknown
        }
        val id = when (crc) {
            0x81450A54L -> "pix"
            0x58DBBBD0L -> "pix-party"
            else -> return unknown
        }
        return Detection(pix.filter { it.modelID == id }, true)
    }

    // English SmacardVer has a 1 KiB prefix. Validate before replacing a pet.
    fun isSmart(rom: ByteArray): Boolean {
        if (rom.size != 0x1000000) return false
        val header = "GP-SPIF-HEADER--".toByteArray(Charsets.US_ASCII)
        val base = listOf(0, 1024).firstOrNull { offset ->
            header.indices.all { rom[offset + it] == header[it] }
        } ?: return false
        fun byte(i: Int) = rom[base + i].toInt() and 255
        val expected = (0..3).fold(0) { sum, i -> sum or (byte(32 + i) shl (8 * i)) }
        return expected == (0x80 until 0xe000).sumOf { byte(it) }
    }

    /** A Tamagotchi Paradise dump. No core plays it, but it's as big as a Smart's, so the
     *  import says what it is instead of calling it damaged. */
    fun isParadise(rom: ByteArray) = hasHeader(rom, "SONIXDEV")

    /** What a firmware dump most likely is: certain, or a short list to pick from. */
    fun detect(rom: ByteArray): Detection {
        if (rom.size == 0x1000000) return if (isSmart(rom)) Detection(smart, true) else Detection(emptyList(), false)
        midletName(rom)?.let { name ->
            val d = j2meNames[name]?.let { id -> j2me.firstOrNull { it.id == id } }
            return Detection(listOfNotNull(d), d != null)
        }
        if (hasPixHeader(rom)) return detectPix(rom)
        if (rom.size == 0x80000) {
            if (!isV3(rom)) return Detection(emptyList(), false)
            // Same test as ios_v3_is_uratama: v16.0's three start addresses,
            // which translations and mods don't move.
            val vectors = intArrayOf(0xED, 0xDF, 0x00, 0xC8, 0xB5, 0xDF)
            val uratama = vectors.indices.all { rom[0x7FFA + it].toInt() and 0xFF == vectors[it] }
            val id = if (uratama) "uratama" else "connection-v3"
            return Detection(v3.filter { it.modelID == id }, true)
        }
        var bySize = all().filter { it.romSize == rom.size && it.family != Family.PIX }
        if (bySize.any { it.family == Family.MIX }) {
            if (isMix(rom)) return Detection(bySize.filter { it.family == Family.MIX }, true)
            bySize = bySize.filter { it.family != Family.MIX }
        }
        if (bySize.any { it.family == Family.T18 }) {
            if (isT18(rom)) {
                val editions = bySize.filter { it.family == Family.T18 }
                t18Id(rom)?.let { id -> editions.firstOrNull { it.id == id }?.let { return Detection(listOf(it), true) } }
                return Detection(editions, editions.size == 1)
            }
            bySize = bySize.filter { it.family != Family.T18 }
        }
        // The in-store stations start at an address no 8 MB toy does.
        if (rom.size == 0x800000) {
            if (isDesignerRom(rom)) {
                val matches = bySize.filter { it.isDesigner }
                return Detection(matches, matches.size == 1)
            }
            bySize = bySize.filter { !it.isDesigner }
            val station = isStationRom(rom)
            bySize = bySize.filter { it.isStation == station }
            if (station) {
                val known = knownStations[le32(rom, 0x400000)]
                val matches = if (known == null) bySize else bySize.filter { it.modelID == known }
                return Detection(matches, matches.size == 1)
            }
        }
        if (bySize.size <= 1) return Detection(bySize, bySize.size == 1)
        if (bySize.all { it.family == Family.V1 }) {
            v1Fingerprints[fnv32(rom)]?.let { id -> bySize.firstOrNull { it.id == id }?.let { return Detection(listOf(it), true) } }
            return Detection(bySize, false)
        }
        val offset = when (rom.size) { 0x400000 -> 0; 0x800000 -> 0x400000; else -> return Detection(bySize, false) }
        var vector = 0L
        for (i in 0 until 4) vector = vector or ((rom[offset + i].toLong() and 0xFF) shl (8 * i))
        val ids = bySize.map { it.id }.toSet()
        val family: Set<String>? = when (rom.size) {
            0x800000 -> when {
                contains(rom, "t4u_".toByteArray()) -> setOf("4u", "4u-plain")
                contains(rom, "idn_".toByteArray()) -> setOf("ps")
                contains(rom, "id2_".toByteArray()) -> setOf("idl")
                else -> null
            }
            else -> {
                val tag = "ODL_MDP".flatMap { listOf(it.code.toByte(), 0.toByte()) }.toByteArray()
                if (contains(rom, tag)) setOf("id", "id-melody") else setOf("plus-color", "plus-color-hexa")
            }
        }
        val narrowed = if (family != null && family.any { it in ids }) family.intersect(ids) else ids
        val known = knownResetVectors[vector]?.takeIf { it in narrowed }
        fun distance(id: String) = knownResetVectors.filter { it.value == id }.keys.minOfOrNull { kotlin.math.abs(it - vector) } ?: Long.MAX_VALUE
        val best = known ?: if (narrowed.size == 1) narrowed.first() else narrowed.minByOrNull { distance(it) }
        val certain = known != null || narrowed.size == 1
        val ordered = bySize.sortedBy { if (it.id == best) 0 else if (it.id in narrowed) 1 else 2 }
        return Detection(if (certain) listOf(ordered[0]) else ordered, certain)
    }
}
