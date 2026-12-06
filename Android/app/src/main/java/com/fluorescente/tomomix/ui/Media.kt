package com.fluorescente.tomomix.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Environment
import android.provider.MediaStore
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.core.TamaDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pictures of a Tama's screen, saved to the phone's photo library. */
object Media {
    fun upscale(src: Bitmap, side: Int = 1024): Bitmap {
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, null, android.graphics.Rect(0, 0, side, side), Paint().apply { isFilterBitmap = false })
        return out
    }

    suspend fun savePicture(ctx: Context, device: TamaDevice, c: PageController): Boolean = withContext(Dispatchers.IO) {
        val bmp = c.currentFrameBitmap() ?: return@withContext false
        // Settings → Photos & Videos: just the screen, or on the Tomomix card.
        val big = CaptureFrame.forCurrentStyle(ctx, c, bmp)?.compose(bmp) ?: upscale(bmp)
        val stamp = SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "${device.title} $stamp.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Tomomix")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
        runCatching {
            ctx.contentResolver.openOutputStream(uri)!!.use { big.compress(Bitmap.CompressFormat.PNG, 100, it) }
            values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
        }.isSuccess
    }
}
