package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import com.fluorescente.tomomix.data.Paths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Each device's Your Photo theme picture (iOS ThemePhotos), picked from
 * the photo picker or Files. Saved once, downscaled (longest side 2048 px)
 * and upright, as a JPEG in tomomix/ThemePhotos/<device id>.jpg. The
 * picture stays on this device: Sync only carries the theme's name.
 */
object ThemePhotos {
    private const val MAX = 2048
    // Filled on the main thread while drawing, written from the picker's
    // background thread, so synchronized.
    private val cache: MutableMap<String, Bitmap?> = java.util.Collections.synchronizedMap(mutableMapOf())
    private val present: MutableMap<String, Boolean> = java.util.Collections.synchronizedMap(mutableMapOf())
    private val _version = MutableStateFlow(0)
    /** Bumps on every change, so screens redraw. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private fun file(id: String) = File(File(Paths.root, "ThemePhotos"), "$id.jpg")

    /** Asked on every draw (AppTheme.effective), so remembered. */
    fun exists(id: String): Boolean = present.getOrPut(id) { file(id).exists() }

    // Cached, including "none".
    fun image(id: String): Bitmap? =
        if (id in cache) cache[id] else file(id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }.also { cache[id] = it }

    /** Call off the main thread. ImageDecoder applies the photo's rotation. */
    fun set(ctx: Context, id: String, uri: Uri) {
        val bitmap = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { decoder, info, _ ->
                val long = max(info.size.width, info.size.height)
                if (long > MAX) {
                    val scale = MAX.toFloat() / long
                    decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
                }
                // Software, so screenshots can draw it onto their own canvas.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull() ?: error(tr(R.string.that_image_couldn_t_be_opened))
        val f = file(id)
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        if (!tmp.renameTo(f)) error(tr(R.string.that_image_couldn_t_be_opened))
        cache[id] = bitmap
        present[id] = true
        _version.value++
    }

    fun remove(id: String) { file(id).delete(); cache[id] = null; present[id] = false; _version.value++ }
}
