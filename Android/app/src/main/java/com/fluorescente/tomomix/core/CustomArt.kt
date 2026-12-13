package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import com.fluorescente.tomomix.data.Paths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.abs
import kotlin.math.min

/**
 * The player's own background and icon sheet for each first-gen model
 * (port of the iOS P1CustomArt). Nothing branded ships with the app.
 * An icon sheet is one image with 8 equal slots, 4 across and 2 down, in
 * the order of that model's icon slots; a transparent PNG works best.
 */
object CustomArt {
    private const val MAX = 1024
    private val backgrounds = mutableMapOf<String, Bitmap?>()
    private val icons = mutableMapOf<String, List<Bitmap>?>()
    private val _version = MutableStateFlow(0)
    /** Bumps on every change, so screens redraw. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private fun dir(id: String) = File(File(Paths.root, "P1CustomArt"), id)
    private fun bgFile(id: String) = File(dir(id), "background.png")
    private fun sheetFile(id: String) = File(dir(id), "icons.png")

    // Cached, including "none" (a plain getOrPut would retry a missing file every time).
    fun background(id: String): Bitmap? =
        if (id in backgrounds) backgrounds[id] else bgFile(id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }.also { backgrounds[id] = it }
    fun icons(id: String): List<Bitmap>? =
        if (id in icons) icons[id] else sheetFile(id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path)?.let(::slice) }.also { icons[id] = it }

    private fun decode(ctx: Context, uri: Uri): Bitmap {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error(tr(R.string.that_image_couldn_t_be_opened))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX && bounds.outHeight / (sample * 2) >= MAX / 2) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error(tr(R.string.that_image_couldn_t_be_opened))
    }

    /** Centre-cropped to a square, since the screen is square. */
    fun setBackground(ctx: Context, id: String, uri: Uri) {
        val img = decode(ctx, uri)
        val side = min(min(img.width, img.height), MAX)
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val fill = maxOf(side.toFloat() / img.width, side.toFloat() / img.height)
        val w = img.width * fill; val h = img.height * fill
        Canvas(out).drawBitmap(img, null, RectF((side - w) / 2, (side - h) / 2, (side + w) / 2, (side + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        write(out, bgFile(id))
        backgrounds[id] = out
        _version.value++
    }

    fun setIconSheet(ctx: Context, id: String, uri: Uri) {
        val img = decode(ctx, uri)
        if (abs(img.width.toFloat() / img.height - 2f) >= 0.1f)
            error(tr(R.string.an_icon_sheet_needs_to_be_twice_as_wide))
        // A multiple of 8 so every slot is a whole number of pixels.
        val width = min(img.width, MAX) / 8 * 8
        var sheet = Bitmap.createBitmap(width, width / 2, Bitmap.Config.ARGB_8888)
        Canvas(sheet).drawBitmap(img, null, Rect(0, 0, sheet.width, sheet.height), Paint(Paint.FILTER_BITMAP_FLAG))
        if (!img.hasAlpha()) sheet = inkOnly(sheet)
        val sliced = slice(sheet) ?: error(tr(R.string.that_image_couldn_t_be_opened))
        write(sheet, sheetFile(id))
        icons[id] = sliced
        _version.value++
    }

    fun resetBackground(id: String) { bgFile(id).delete(); backgrounds[id] = null; _version.value++ }
    fun resetIcons(id: String) { sheetFile(id).delete(); icons[id] = null; _version.value++ }

    private fun write(b: Bitmap, f: File) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tmp.renameTo(f)
    }

    private fun slice(sheet: Bitmap): List<Bitmap>? {
        val w = sheet.width / 4; val h = sheet.height / 2
        if (w <= 0 || h <= 0) return null
        return (0 until 8).map { i -> Bitmap.createBitmap(sheet, (i % 4) * w, (i / 4) * h, w, h) }
    }

    /** A sheet with no transparency (dark icons on a light page, e.g. a JPEG): keep the ink, drop the page. */
    private fun inkOnly(b: Bitmap): Bitmap {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (i in px.indices) {
            val c = px[i]
            val lum = (((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000
            px[i] = (255 - lum) shl 24
        }
        return Bitmap.createBitmap(px, b.width, b.height, Bitmap.Config.ARGB_8888)
    }
}
