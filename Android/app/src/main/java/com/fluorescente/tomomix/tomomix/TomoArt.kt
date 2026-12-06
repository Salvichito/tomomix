package com.fluorescente.tomomix.tomomix

import android.annotation.SuppressLint
import android.graphics.Bitmap

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.util.LruCache
import androidx.core.content.res.ResourcesCompat
import com.fluorescente.tomomix.TomomixApp
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class TomoPose(val slug: String) {
    idle("idle"), blink("blink"), eat("eat"), refuse("refuse"), happy("happy"), sad("sad"), sleep("sleep"),
    sick("sick"), look("look"), call("call"), pout("pout"), scolded("scolded"), lookRight("look-right");

    val frameCount get() = if (this == idle || this == eat) 2 else 1
    val fallback: TomoPose?
        get() = when (this) {
            blink -> idle
            sleep -> eat
            pout, scolded -> refuse
            call -> sad
            sad -> sick
            else -> null
        }
}

val TomoCharacter.slug: String
    get() = when (this) {
        TomoCharacter.baby -> "baby"
        TomoCharacter.childGood -> "child-good"
        TomoCharacter.childBad -> "child-bad"
        TomoCharacter.teenExcellent -> "teen-excellent"
        TomoCharacter.teenGood -> "teen-good"
        TomoCharacter.teenBad -> "teen-bad"
        else -> label.lowercase()
    }

val TomoCharacter.placeholderScale: Float
    get() = when (stage) {
        TomoCharacter.Stage.baby -> 0.38f
        TomoCharacter.Stage.child -> 0.48f
        TomoCharacter.Stage.teen -> 0.58f
        TomoCharacter.Stage.adult -> 0.7f
    }

/** Ink box of a drawing, as fractions of its canvas. */
data class InkBox(val minX: Float, val minY: Float, val width: Float, val height: Float) {
    val maxX get() = minX + width
    val maxY get() = minY + height
    val midX get() = minX + width / 2
    val midY get() = minY + height / 2
}

/**
 * The iOS asset catalog's art, as Android vector drawables (converted by
 * tools/svg2vd.py; "tomo-1a-idle-1" is R.drawable.tomo_1a_idle_1), and a
 * cache of ready-to-draw bitmaps: each is rasterised once per size, with the
 * paper-cut look (white rim + soft purple shadow) baked in.
 */
object TomoArt {
    private val res get() = TomomixApp.instance.resources
    private val ids = HashMap<String, Int>()
    private val boxes = HashMap<String, InkBox?>()
    val shadowColor = 0xFF5A3B8C.toInt()

    @SuppressLint("DiscouragedApi")
    fun id(name: String): Int = ids.getOrPut(name) {
        res.getIdentifier(name.replace('-', '_'), "drawable", TomomixApp.instance.packageName)
    }

    fun has(name: String) = id(name) != 0

    fun name(c: TomoCharacter, pose: TomoPose, frame: Int): String {
        val base = "tomo-${c.slug}-${pose.slug}"
        return if (pose.frameCount > 1) "$base-${frame.coerceIn(1, pose.frameCount)}" else base
    }

    fun imageName(c: TomoCharacter, pose: TomoPose, frame: Int): String? {
        var p: TomoPose? = pose
        var f = frame
        while (p != null) {
            val n = name(c, p, f)
            if (has(n)) return n
            if (f > 1 && has(name(c, p, 1))) return name(c, p, 1)
            p = p.fallback
            f = 1
        }
        return null
    }

    fun item(name: String): String? = if (has(name)) name else if (has("$name-1")) "$name-1" else null

    fun inkBounds(name: String): InkBox? = boxes.getOrPut(name) {
        val n = 64
        val bmp = raster(name, n, n) ?: return@getOrPut null
        var minX = n; var minY = n; var maxX = -1; var maxY = -1
        for (y in 0 until n) for (x in 0 until n) {
            if ((bmp.getPixel(x, y) ushr 24) > 40) {
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
        }
        if (maxX < 0) null else InkBox(minX / 64f, minY / 64f, (maxX - minX + 1) / 64f, (maxY - minY + 1) / 64f)
    }

    /** The drawing at w x h pixels (stretched to fill, like `.resizable()`). */
    fun raster(name: String, w: Int, h: Int, tint: Int? = null): Bitmap? {
        val id = id(name)
        if (id == 0 || w <= 0 || h <= 0) return null
        val d = ResourcesCompat.getDrawable(res, id, null)?.mutate() ?: return null
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, w, h)
        if (tint != null) d.colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
        d.draw(Canvas(bmp))
        return bmp
    }

    /** A drawing scaled to fit a w x h box, keeping its aspect (`.scaledToFit()`). */
    fun aspect(name: String): Float {
        val d = ResourcesCompat.getDrawable(res, id(name), null) ?: return 1f
        val iw = d.intrinsicWidth.toFloat(); val ih = d.intrinsicHeight.toFloat()
        return if (iw > 0 && ih > 0) iw / ih else 1f
    }

    class Sprite(val bitmap: Bitmap, val pad: Float)

    private val cache = object : LruCache<String, Sprite>(64 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Sprite) = value.bitmap.byteCount
    }

    /**
     * [name] fitted into a [w] x [h] box (px), with an optional paper-cut rim
     * of [edge] px. The returned bitmap is larger than the box by [Sprite.pad]
     * on every side (room for the rim and shadow).
     */
    fun sprite(name: String, w: Int, h: Int, edge: Float = 0f, outline: Boolean = true, tint: Int? = null, fill: Boolean = false): Sprite? {
        if (w <= 0 || h <= 0) return null
        val key = "$name|$w|$h|${(edge * 4).roundToInt()}|$outline|$tint|$fill"
        cache.get(key)?.let { return it }
        // Fit (or fill) inside the box.
        val a = aspect(name)
        var dw = w.toFloat(); var dh = h.toFloat()
        if (!fill) { if (dw / dh > a) dw = dh * a else dh = dw / a }
        val art = raster(name, dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1), tint) ?: return null
        val pad = if (edge > 0) edge * 7 else 0f
        val out = Bitmap.createBitmap((w + pad * 2).roundToInt(), (h + pad * 2).roundToInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val ox = pad + (w - dw) / 2
        val oy = pad + (h - dh) / 2
        if (edge > 0) {
            // Rim: the silhouette in white, nudged 8 ways.
            val rim = Bitmap.createBitmap(out.width, out.height, Bitmap.Config.ARGB_8888)
            val rc = Canvas(rim)
            val white = Paint().apply { colorFilter = PorterDuffColorFilter(-0x1, PorterDuff.Mode.SRC_IN) }
            if (outline) for (i in 0 until 8) {
                val ang = i * Math.PI / 4
                rc.drawBitmap(art, ox + (cos(ang) * edge).toFloat(), oy + (sin(ang) * edge).toFloat(), white)
            }
            rc.drawBitmap(art, ox, oy, null)
            // Shadows under the whole cut-out: a soft plum one down and to the
            // right, and a thin darker one right at the edge (iOS TomoPaperCut).
            // Blurred here by hand: BlurMaskFilter on a bitmap sometimes came
            // out unblurred (the baby's shadow was sharp while others were soft).
            val plum = softShadow(rim, edge * 3, 0x73, shadowColor)
            c.drawBitmap(plum, edge * 1.2f, edge * 2.4f, null)
            val dark = softShadow(rim, (edge * 0.5f).coerceAtLeast(0.5f), 0x24, 0)
            c.drawBitmap(dark, 0f, edge * 0.6f, null)
            c.drawBitmap(rim, 0f, 0f, null)
            plum.recycle(); dark.recycle(); rim.recycle()
        } else {
            c.drawBitmap(art, ox, oy, null)
        }
        art.recycle()
        return Sprite(out, pad).also { cache.put(key, it) }
    }

    fun clear() = cache.evictAll()

    /**
     * The silhouette of [src] in [color] at [alpha] (0-255), blurred like a
     * Gaussian of the same [radius] BlurMaskFilter would use (sigma =
     * 0.57735 r + 0.5), by three box blurs each way.
     */
    private fun softShadow(src: Bitmap, radius: Float, alpha: Int, color: Int): Bitmap {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val a = IntArray(w * h) { px[it] ushr 24 }
        val sigma = 0.57735 * radius + 0.5
        for (box in gaussBoxes(sigma)) {
            boxBlur(a, w, h, (box - 1) / 2, horizontal = true)
            boxBlur(a, w, h, (box - 1) / 2, horizontal = false)
        }
        val rgb = color and 0xFFFFFF
        for (i in px.indices) px[i] = ((a[i] * alpha / 255) shl 24) or rgb
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Widths of three box blurs that together approximate a Gaussian of [sigma]. */
    private fun gaussBoxes(sigma: Double): IntArray {
        val n = 3
        var wl = floor(sqrt(12 * sigma * sigma / n + 1)).toInt()
        if (wl % 2 == 0) wl--
        val wu = wl + 2
        val m = ((12 * sigma * sigma - n * wl * wl - 4 * n * wl - 3 * n) / (-4 * wl - 4)).roundToInt()
        return IntArray(n) { if (it < m) wl else wu }
    }

    /** One box blur of radius [r] along rows or columns; outside the bitmap counts as clear. */
    private fun boxBlur(a: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        if (r <= 0) return
        val len = if (horizontal) w else h
        val lines = if (horizontal) h else w
        val step = if (horizontal) 1 else w
        val d = 2 * r + 1
        val tmp = IntArray(len)
        for (line in 0 until lines) {
            val o = if (horizontal) line * w else line
            var sum = 0
            for (k in 0..minOf(r, len - 1)) sum += a[o + k * step]
            for (k in 0 until len) {
                tmp[k] = sum / d
                val add = k + r + 1
                val sub = k - r
                if (add < len) sum += a[o + add * step]
                if (sub >= 0) sum -= a[o + sub * step]
            }
            for (k in 0 until len) a[o + k * step] = tmp[k]
        }
    }
}

/** Draws a cached sprite centred at (cx, cy) in a box w x h, like SwiftUI `.position`. */
fun Canvas.drawSprite(
    sprite: TomoArt.Sprite?, cx: Float, cy: Float, w: Float, h: Float,
    scaleX: Float = 1f, scaleY: Float = 1f, pivotX: Float = 0.5f, pivotY: Float = 0.5f,
    alpha: Float = 1f, rotation: Float = 0f, paint: Paint = TomoPaint.plain,
) {
    if (sprite == null || alpha <= 0f) return
    save()
    val left = cx - w / 2; val top = cy - h / 2
    val px = left + w * pivotX; val py = top + h * pivotY
    translate(px, py)
    if (rotation != 0f) rotate(rotation)
    scale(scaleX, scaleY)
    translate(-px, -py)
    paint.alpha = (alpha.coerceIn(0f, 1f) * 255).roundToInt()
    canvasDst.set(left - sprite.pad, top - sprite.pad, left + w + sprite.pad, top + h + sprite.pad)
    drawBitmap(sprite.bitmap, null, canvasDst, paint)
    restore()
}

private val canvasDst = RectF()

object TomoPaint {
    val plain = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
}
