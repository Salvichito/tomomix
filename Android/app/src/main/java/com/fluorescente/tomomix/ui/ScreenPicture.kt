package com.fluorescente.tomomix.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import com.fluorescente.tomomix.core.CustomArt
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.FrameDecoder
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.core.ScreenFrame
import com.fluorescente.tomomix.core.TamaController
import kotlin.math.roundToInt

/**
 * A Tama's screen as Photo and Video save it (iOS renderP1Snapshot,
 * renderT7Snapshot, renderV3Snapshot). A dot toy's own frame is only its
 * dots on a see-through picture, so its screen color and icons are drawn
 * here, as [TamaScreen] does on the page. Without them the dots sat on the
 * card's dark letterbox color. One per photo or recording.
 */
class ScreenPicture(private val ctx: Context, private val c: PageController) {
    private val device = c.device
    private val drawables = mutableMapOf<Int, Drawable?>()
    // Two, taken in turn, so a recording never changes the picture just handed out.
    private val pictures = arrayOfNulls<Bitmap>(2)
    private var next = 0
    private var last: ScreenFrame? = null
    private var lastPicture: Bitmap? = null

    /** The screen right now, or null if there is nothing to show yet. */
    fun current(): Bitmap? {
        val frame = (c as? TamaController)?.frame?.value ?: return c.currentFrameBitmap()
        return when (device.family) {
            Family.V1, Family.T7, Family.V3 -> {
                if (frame !== last) {
                    val out = pictures[next] ?: Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).also { pictures[next] = it }
                    next = (next + 1) % pictures.size
                    if (device.family == Family.V1) drawFirstGen(Canvas(out), frame) else drawRing(Canvas(out), frame)
                    last = frame; lastPicture = out
                }
                lastPicture
            }
            // Just the virtual device's own screen while it is showing, as on the page.
            Family.J2ME -> if (!frame.crop) frame.bitmap else frame.phoneLayout.let {
                Bitmap.createBitmap(frame.bitmap, it.lcdX, it.lcdY, it.lcdW, it.lcdH)
            }
            else -> frame.bitmap
        }
    }

    private fun paper(k: Canvas, colors: List<Color>) {
        k.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, S, colors[0].toArgb(), colors[1].toArgb(), Shader.TileMode.CLAMP) })
    }

    /** The dots on whole pixels, evenly spaced (the page's SmallDotGrid rule). */
    private fun dots(k: Canvas, frame: ScreenFrame, left: Float, top: Float, width: Float) {
        val (cols, rows, cell) = FrameDecoder.gridFor(device.family) ?: return
        val bmp = frame.bitmap
        if (bmp.width != cols * cell || bmp.height != rows * cell) return
        val step = width / cols
        val gap = (step / (if (cell == 24) 24 else 16)).roundToInt().coerceAtLeast(1)
        val p = Paint()
        for (y in 0 until rows) for (x in 0 until cols) {
            val color = bmp.getPixel(x * cell + cell / 2, y * cell + cell / 2)
            if (color ushr 24 == 0) continue
            p.color = color
            k.drawRect((left + x * step).roundToInt().toFloat(), (top + y * step).roundToInt().toFloat(),
                ((left + (x + 1) * step).roundToInt() - gap).toFloat(), ((top + (y + 1) * step).roundToInt() - gap).toFloat(), p)
        }
    }

    /** One icon, or the player's own [art] for it (a 128 px slot with a 96 px safe area). */
    private fun icon(k: Canvas, res: Int, x: Float, y: Float, size: Float, alpha: Float, ink: Color, art: Bitmap? = null) {
        val a = (alpha * 255).roundToInt()
        if (art != null) {
            val h = size * 128 / 96 / 2
            k.drawBitmap(art, null, RectF(x - h, y - h, x + h, y + h), Paint(Paint.FILTER_BITMAP_FLAG).apply { this.alpha = a })
            return
        }
        val d = drawables.getOrPut(res) { ContextCompat.getDrawable(ctx, res)?.mutate() } ?: return
        d.setTint(ink.toArgb())
        d.alpha = a
        val h = size / 2
        d.setBounds((x - h).roundToInt(), (y - h).roundToInt(), (x + h).roundToInt(), (y + h).roundToInt())
        d.draw(k)
    }

    /** The first-gen toys (V1Screen). */
    private fun drawFirstGen(k: Canvas, frame: ScreenFrame) {
        paper(k, V1_BG)
        CustomArt.background(device.modelID)?.let { k.drawBitmap(it, null, RectF(0f, 0f, S, S), Paint(Paint.FILTER_BITMAP_FLAG)) }
        dots(k, frame, 0f, S / 4, S)
        val custom = CustomArt.icons(device.modelID)
        IconProfiles.v1(device.modelID).forEachIndexed { i, slot ->
            val x = S * slot.x; val y = S * slot.y
            val art = custom?.getOrNull(i)
            if (slot.button != null) {
                // The Yasashii's lit care buttons (LampButton).
                val r = S * 0.193f / 2
                val lit = frame.lamps and slot.lamp != 0
                k.drawCircle(x, y, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (if (lit) Color(0xFFFFD159) else Color.White.copy(alpha = 0.35f)).toArgb() })
                val line = S / 300
                k.drawCircle(x, y, r - line / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE; strokeWidth = line; color = ONCOLOR.copy(alpha = 0.3f).toArgb()
                })
                icon(k, slot.icon, x, y, r * 2 * 0.62f, 1f, ONCOLOR, art)
            } else {
                val lit = (frame.icons.getOrNull(slot.light) ?: 0) > 0
                icon(k, slot.icon, x, y, S * 0.12f, if (lit) 1f else 0.35f, ONCOLOR, art)
            }
        }
    }

    /** Tama-Go, Friends, Connection V3 and Uratama (RingScreen). */
    private fun drawRing(k: Canvas, frame: ScreenFrame) {
        val look = ringLook(device)
        paper(k, look.paper)
        val (cols, rows, _) = FrameDecoder.gridFor(device.family) ?: return
        val width = S * look.gridWidth
        val band = (S - width * rows / cols) / 2
        dots(k, frame, (S - width) / 2, band, width)
        look.icons.forEachIndexed { i, res ->
            icon(k, res, S * (0.1f + i % 5 * 0.2f), if (i < 5) band / 2 else S - band / 2, band * 0.6f,
                ringIconAlpha(frame.icons.getOrNull(i) ?: 0, look.levels), look.ink)
        }
    }

    private companion object {
        /** The screen's size on the Tomomix card, so it lands there pixel for pixel. */
        const val SIDE = 810
        const val S = SIDE.toFloat()
    }
}
