package com.fluorescente.tomomix.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize

/**
 * Scanlines plus a glass-reflection sweep over a screen (port of the iOS
 * LCDScreenEffect), each with its own switch: one scanline per emulated pixel row. The stripes are
 * drawn once into a bitmap and reused, so a still decoration costs a
 * texture draw per frame, not 128 rectangles.
 */
@Composable
fun LcdEffect(modifier: Modifier, rows: Int = 128, lines: Boolean = true, glare: Boolean) {
    if (!lines && !glare) return
    val stripes = if (lines) scanlines(rows) else null
    Canvas(modifier) {
        if (stripes != null) drawImage(stripes, dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = FilterQuality.Low, blendMode = BlendMode.Multiply)
        if (glare) drawRect(
            Brush.linearGradient(
                0f to Color.White.copy(alpha = 0.22f), 0.4f to Color.White.copy(alpha = 0.04f), 0.6f to Color.Transparent,
                start = Offset.Zero, end = Offset(size.width, size.height),
            ),
            blendMode = BlendMode.Screen,
        )
    }
}

/**
 * The black-and-white toys' glare (iOS GlassScreenFrame): a faint
 * reflection that ends in a crisp diagonal edge, like printed glass.
 */
@Composable
fun GlassGlare(modifier: Modifier) {
    Canvas(modifier) {
        drawRect(
            Brush.linearGradient(
                0f to Color.White.copy(alpha = 0.22f), 0.45f to Color.White.copy(alpha = 0.05f), 0.46f to Color.White.copy(alpha = 0f),
                start = Offset.Zero, end = Offset(size.width, size.height),
            ),
        )
    }
}

/**
 * [LcdEffect] drawn into a still picture, for the widget (Glance can't
 * blend layers): one stripe per emulated row of the 128-row screen, then the sheen.
 */
fun bakeLcdEffect(bitmap: Bitmap, rows: Int = 128, lines: Boolean, glare: Boolean) {
    val c = Canvas(bitmap)
    val w = bitmap.width.toFloat()
    val h = bitmap.height.toFloat()
    val stripe = Paint().apply { color = android.graphics.Color.argb(56, 0, 0, 0) } // 22% black
    val spacing = h / rows
    if (lines) for (row in 0 until rows) c.drawRect(0f, row * spacing, w, row * spacing + maxOf(1f, spacing * 0.35f), stripe)
    if (!glare) return
    val sheen = Paint().apply {
        shader = android.graphics.LinearGradient(0f, 0f, w, h,
            intArrayOf(0x38FFFFFF, 0x0AFFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.4f, 0.6f), android.graphics.Shader.TileMode.CLAMP)
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SCREEN)
    }
    c.drawRect(0f, 0f, w, h, sheen)
}

private val cache = mutableMapOf<Int, ImageBitmap>()
private const val REF = 512

private fun scanlines(rows: Int): ImageBitmap = cache.getOrPut(rows) {
    // Opaque white with grey stripes: multiplied over the screen, white
    // leaves it as it is.
    val b = Bitmap.createBitmap(REF, REF, Bitmap.Config.ARGB_8888)
    val c = Canvas(b)
    c.drawColor(android.graphics.Color.WHITE)
    val p = Paint().apply { color = android.graphics.Color.argb(255, 199, 199, 199) } // 22% black over white
    val spacing = REF.toFloat() / rows
    var y = 0f
    while (y < REF) { c.drawRect(0f, y, REF.toFloat(), y + maxOf(0.5f, spacing * 0.35f), p); y += spacing }
    b.asImageBitmap()
}
