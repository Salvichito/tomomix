package com.fluorescente.tomomix.core

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class PixImportTest {
    @Test fun rejectUnknownOrShortSonixImages() {
        val bytes = ByteArray(0x800000)
        "SNC7320A".toByteArray().copyInto(bytes)
        assertEquals(Catalog.PixIssue.UNSUPPORTED, Catalog.detect(bytes).pixIssue)
        val short = bytes.copyOf(bytes.size - 1)
        assertSame(short, Catalog.padShortDump(short))
        assertTrue(Catalog.detect(short).candidates.isEmpty())
    }

    @Test fun detectLocalPixEditions() {
        fun load(key: String): ByteArray {
            val path = System.getenv(key)
            assumeTrue(!path.isNullOrBlank())
            return File(path!!).readBytes()
        }
        val wave = Catalog.detect(load("PIX_WAVE2_ROM"))
        val party = Catalog.detect(load("PIX_PARTY_ROM"))
        val gp = Catalog.detect(load("PIX_GENERALPLUS_ROM"))
        assertTrue(wave.certain && party.certain)
        assertEquals("pix", wave.candidates.single().modelID)
        assertEquals("pix-party", party.candidates.single().modelID)
        assertEquals(Catalog.PixIssue.GENERAL_PLUS, gp.pixIssue)
        assertTrue(gp.candidates.isEmpty())
    }
}
