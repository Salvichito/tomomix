package com.fluorescente.tomomix.core

import org.junit.Assert.*
import org.junit.Test

class WholeDumpTest {
    /** The start of a 4 MB color toy: power-up addresses inside its flash. */
    private fun colorROM() = ByteArray(0x400000) { (it * 31 shr 3).toByte() }.also {
        byteArrayOf(0x10, 0, 0xC2.toByte(), 0, 0x16, 0, 0xC3.toByte(), 0).copyInto(it)
    }

    @Test fun takesOneCopyOutOfBiggerFiles() {
        val rom = colorROM()
        assertArrayEquals(rom, Catalog.wholeDump(rom + rom))
        assertArrayEquals(rom, Catalog.wholeDump(rom + ByteArray(0x400000)))
        assertArrayEquals(rom, Catalog.wholeDump(rom + ByteArray(0x400000) { -1 }))
        assertArrayEquals(rom, Catalog.wholeDump(ByteArray(512) + rom))
        assertArrayEquals(rom, Catalog.wholeDump(rom + ByteArray(15) { 7 }))
    }

    @Test fun leavesOtherFilesAlone() {
        val two = colorROM() + colorROM().also { it[0x1000] = 1; it[0x1001] = 2 }
        assertSame(two, Catalog.wholeDump(two))
    }

    @Test fun moddedUratamaIsStillUratama() {
        val rom = ByteArray(0x80000) { (it * 7).toByte() }
        intArrayOf(0xED, 0xDF, 0x00, 0xC8, 0xB5, 0xDF).forEachIndexed { i, b -> rom[0x7FFA + i] = b.toByte() }
        assertEquals("uratama", Catalog.detect(rom).candidates.single().modelID)
    }
}
