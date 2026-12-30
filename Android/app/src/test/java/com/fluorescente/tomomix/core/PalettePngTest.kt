package com.fluorescente.tomomix.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream

class PalettePngTest {
    /** The pixels back out of the file, each part's checksum checked. */
    private fun read(png: ByteArray, width: Int, height: Int): IntArray {
        val parts = HashMap<String, ByteArray>()
        val file = DataInputStream(ByteArrayInputStream(png, 8, png.size - 8))
        while (file.available() > 0) {
            val body = ByteArray(file.readInt())
            val name = ByteArray(4).also(file::readFully)
            file.readFully(body)
            assertEquals(CRC32().apply { update(name); update(body) }.value.toInt(), file.readInt())
            parts[String(name)] = body
        }
        val header = DataInputStream(ByteArrayInputStream(parts["IHDR"]))
        assertEquals(width, header.readInt())
        assertEquals(height, header.readInt())
        assertNotNull(parts["IEND"])
        val colors = parts["PLTE"]!!
        val rows = InflaterInputStream(ByteArrayInputStream(parts["IDAT"])).readBytes()
        assertEquals((width + 1) * height, rows.size)
        return IntArray(width * height) { i ->
            val c = (rows[i / width * (width + 1) + 1 + i % width].toInt() and 0xFF) * 3
            (0..2).fold(0xFF) { a, k -> (a shl 8) or (colors[c + k].toInt() and 0xFF) }
        }
    }

    @Test fun keepsEveryPixel() {
        val pixels = IntArray(220 * 176) { 0xFF000000.toInt() or ((it * 7 % 256) * 0x010203) }
        assertArrayEquals(pixels, read(PalettePng.encode(pixels, 220, 176)!!, 220, 176))
        val white = IntArray(4) { -1 }
        assertArrayEquals(white, read(PalettePng.encode(white, 2, 2)!!, 2, 2))
    }

    @Test fun leavesMoreColorsToTheOthers() {
        assertNull(PalettePng.encode(IntArray(257) { it }, 257, 1))
    }
}
