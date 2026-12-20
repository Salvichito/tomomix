package com.fluorescente.tomomix.core

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class UratamaTest {
    @Test fun sameSizeAloneDoesNotSelectUratama() {
        val rom = ByteArray(0x80000)
        assertTrue(Catalog.detect(rom).candidates.isEmpty())
        rom[0x7FFD] = 0xC8.toByte()
        assertEquals("connection-v3", Catalog.detect(rom).candidates.single().modelID)
    }

    @Test fun detectLocalV16() {
        val path = System.getenv("URATAMA_ROM")
        assumeTrue(!path.isNullOrEmpty())
        val result = Catalog.detect(File(path!!).readBytes())
        assertTrue(result.certain)
        val model = result.candidates.single()
        assertEquals("uratama", model.modelID)
        assertEquals(Family.V3, model.family)
    }
}
