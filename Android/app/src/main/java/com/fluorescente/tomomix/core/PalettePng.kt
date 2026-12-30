package com.fluorescente.tomomix.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * A toy's picture as a PNG with a color table: nothing lost, about half the size of
 * the full-color one Bitmap.compress makes. Same as iOS WatchRemote.palettePNG.
 */
internal object PalettePng {
    /** [pixels] row by row, their alpha ignored; null with more than 256 colors. */
    fun encode(pixels: IntArray, width: Int, height: Int): ByteArray? {
        // Every row starts with its filter type: 0, none.
        val rows = ByteArray((width + 1) * height)
        val palette = ByteArray(256 * 3)
        val indexes = HashMap<Int, Int>()
        var lastColor = -1 // never one: they have no alpha here
        var lastIndex = 0
        var at = 0
        for (y in 0 until height) {
            at++
            for (x in 0 until width) {
                val color = pixels[y * width + x] and 0xFFFFFF
                if (color != lastColor) {
                    lastIndex = indexes[color] ?: indexes.size.also { i ->
                        if (i == 256) return null
                        indexes[color] = i
                        palette[i * 3] = (color shr 16).toByte()
                        palette[i * 3 + 1] = (color shr 8).toByte()
                        palette[i * 3 + 2] = color.toByte()
                    }
                    lastColor = color
                }
                rows[at++] = lastIndex.toByte()
            }
        }
        val packed = ByteArrayOutputStream()
        val deflater = Deflater()
        try { DeflaterOutputStream(packed, deflater).use { it.write(rows) } } finally { deflater.end() }

        val png = ByteArrayOutputStream()
        val out = DataOutputStream(png)
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        // 8 bits per pixel, color type 3 (palette).
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply { writeInt(width); writeInt(height); write(byteArrayOf(8, 3, 0, 0, 0)) }
        chunk(out, "IHDR", header.toByteArray())
        chunk(out, "PLTE", palette.copyOf(indexes.size * 3))
        chunk(out, "IDAT", packed.toByteArray())
        chunk(out, "IEND", ByteArray(0))
        return png.toByteArray()
    }

    private fun chunk(out: DataOutputStream, type: String, body: ByteArray) {
        val name = type.toByteArray(Charsets.US_ASCII)
        out.writeInt(body.size)
        out.write(name)
        out.write(body)
        out.writeInt(CRC32().apply { update(name); update(body) }.value.toInt())
    }
}
