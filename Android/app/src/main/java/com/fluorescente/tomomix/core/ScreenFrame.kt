package com.fluorescente.tomomix.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import java.nio.ByteBuffer

/**
 * One picture of a Tama's screen, ready to draw: the dot matrix or colour
 * panel as a bitmap, plus the menu icons and lamps drawn around it.
 */
class ScreenFrame(
    val bitmap: Bitmap,
    val icons: IntArray,      // 0..3 brightness per icon (0 = off)
    val lamps: Int,           // Yasashii care lamps
    val screenOn: Boolean,
    val glow: Int,            // average colour, ARGB (ambient theme)
    val seq: Int,
    /** Phone games: the virtual device is on screen, so show just its LCD. */
    val crop: Boolean = false,
) {
    /** Phone games: the screen size and where the device's LCD sits. */
    val phoneLayout: PhoneLayout get() = PhoneLayout.of(bitmap.width, bitmap.height)
}

/**
 * Tamagotchi Monster comes in two builds: one for 240x320 phones and a
 * Nokia one for 128x128 (fam_j2me.c tells them apart). Each keeps its
 * virtual device's LCD at a fixed place (same numbers as iOS J2MELayout).
 */
data class PhoneLayout(val width: Int, val height: Int, val lcdX: Int, val lcdY: Int, val lcdW: Int, val lcdH: Int) {
    /** The LCD's pink frame, checked just inside its corners. */
    fun deviceShowing(pixel: (Int, Int) -> Int): Boolean {
        val xs = listOf(lcdX + 2, lcdX + lcdW - 3); val ys = listOf(lcdY + 2, lcdY + lcdH - 3)
        return ys.sumOf { y -> xs.count { x ->
            val c = pixel(x, y); val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
            r > 200 && g > 150 && b > 160 && r > g + 15
        } } >= 3
    }

    companion object {
        val big = PhoneLayout(240, 320, 60, 91, 123, 124)
        val small = PhoneLayout(128, 128, 34, 34, 62, 61)
        fun of(width: Int, height: Int) = if (width == small.width && height == small.height) small else big
        fun known(width: Int, height: Int) = listOf(big, small).any { it.width == width && it.height == height }
    }
}

/**
 * Turns a family's raw frame bytes (see host.h) into a [ScreenFrame].
 * Keeps two bitmaps and alternates, so the one on screen is never the one
 * being written. Called on the emulator thread.
 */
class FrameDecoder(private val device: TamaDevice) {
    private val family = device.family
    private val uratama = device.modelID == "uratama"
    companion object {
        private const val INK = 0xEB222120.toInt() // the iOS onColor, 92% (dot screens)

        fun gridFor(family: Family): Triple<Int, Int, Int>? = when (family) {
            Family.V1 -> Triple(32, 16, 24)  // cols, rows, cell px (gap = 1/24)
            Family.T7 -> Triple(48, 31, 16)
            Family.V3 -> Triple(32, 30, 16)
            else -> null
        }
        fun frameBytes(device: TamaDevice): Int = when (device.family) {
            Family.CTAMA -> device.lcdWidth * device.lcdHeight * 4
            Family.T18, Family.MIX, Family.SMART, Family.PIX -> 128 * 128 * 4
            Family.J2ME -> 240 * 320 * 4 + 2
            Family.V1 -> 32 * 16 + 8 + 1
            Family.T7 -> 48 * 31 + 10
            Family.V3 -> 32 * 30 + 10 + 1
            Family.TOMOMIX -> 0
        }
    }

    private val grid = gridFor(family)
    private val bitmaps = Array(3) {
        if (family == Family.J2ME) Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        else if (grid == null) Bitmap.createBitmap(device.lcdWidth, device.lcdHeight, Bitmap.Config.ARGB_8888)
        else Bitmap.createBitmap(grid.first * grid.third, grid.second * grid.third, Bitmap.Config.ARGB_8888)
    }
    private var next = 0
    /** Phone games: the small Nokia build's 128x128 screens. */
    private val smallPhone by lazy { Array(3) { Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888) } }
    private val paints = IntArray(4) { level ->
        // T7 grey levels 1..3; dot screens use level 3
        val a = (level / 3.0 * 0.92 * 255).toInt()
        (a shl 24) or 0x222120
    }
    private val paint = Paint().apply { isAntiAlias = false }

    fun decode(raw: ByteArray, seq: Int): ScreenFrame {
        val bmp = bitmaps[next]
        next = (next + 1) % bitmaps.size
        return when (family) {
            Family.CTAMA, Family.T18, Family.MIX, Family.SMART, Family.PIX -> {
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(raw, 0, frameBytes(device)))
                ScreenFrame(bmp, IntArray(0), 0, true, averageColor(raw), seq)
            }
            Family.V1 -> {
                drawGrid(bmp, raw, 32, 16, 24) { v -> if (v != 0.toByte()) 3 else 0 }
                val icons = IntArray(8) { if (raw[512 + it] != 0.toByte()) 3 else 0 }
                ScreenFrame(bmp, icons, raw[520].toInt() and 0xFF, true, 0, seq)
            }
            Family.T7 -> {
                drawGrid(bmp, raw, 48, 31, 16) { v -> v.toInt() and 3 }
                val icons = IntArray(10) { raw[48 * 31 + it].toInt() and 3 }
                ScreenFrame(bmp, icons, 0, true, 0, seq)
            }
            Family.V3 -> {
                val on = raw[32 * 30 + 10] != 0.toByte()
                drawGrid(bmp, raw, 32, 30, 16) { v -> if (on && v != 0.toByte()) 3 else 0 }
                val icons = IntArray(10) { if (on && raw[32 * 30 + it] != 0.toByte()) 3 else 0 }
                ScreenFrame(bmp, icons, 0, on, 0, seq)
            }
            Family.J2ME -> {
                // After the pixels (w*h RGBA): "device showing", then the layout (1 = 128x128).
                val small = raw[240 * 320 * 4 + 1] != 0.toByte()
                val out = if (small) smallPhone[(next + 2) % 3] else bmp
                out.copyPixelsFromBuffer(ByteBuffer.wrap(raw, 0, out.width * out.height * 4))
                ScreenFrame(out, IntArray(0), 0, true, 0, seq, crop = raw[240 * 320 * 4] != 0.toByte())
            }
            Family.TOMOMIX -> error("no core")
        }
    }

    private inline fun drawGrid(bmp: Bitmap, raw: ByteArray, cols: Int, rows: Int, cell: Int, level: (Byte) -> Int) {
        bmp.eraseColor(0)
        val c = Canvas(bmp)
        val gap = maxOf(1, cell / (if (family == Family.V1) 24 else 16))
        for (y in 0 until rows) for (x in 0 until cols) {
            val l = level(raw[y * cols + x])
            if (l == 0) continue
            paint.color = when {
                family == Family.T7 -> paints[l]
                uratama -> 0xEB203974.toInt()
                else -> INK
            }
            c.drawRect(
                (x * cell).toFloat(), (y * cell).toFloat(),
                ((x + 1) * cell - gap).toFloat(), ((y + 1) * cell - gap).toFloat(), paint,
            )
        }
    }

    private fun averageColor(rgba: ByteArray): Int {
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        var i = 0
        while (i < frameBytes(device)) {
            r += rgba[i].toInt() and 0xFF; g += rgba[i + 1].toInt() and 0xFF; b += rgba[i + 2].toInt() and 0xFF
            n++; i += 4 * 37
        }
        return (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
    }
}
