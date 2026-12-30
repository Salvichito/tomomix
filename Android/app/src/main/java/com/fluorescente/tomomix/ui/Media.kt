package com.fluorescente.tomomix.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pictures of a Tama's screen, saved to the phone's photo library. */
object Media {
    fun upscale(src: Bitmap, side: Int = 1024): Bitmap {
        // Square, but for a station's wide screen.
        val height = if (src.width == 220 && src.height == 176) side * src.height / src.width else side
        val out = Bitmap.createBitmap(side, height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, null, android.graphics.Rect(0, 0, side, height), Paint().apply { isFilterBitmap = false })
        return out
    }

    /** What became of a picture: [copied] is false when copying is off or the system refused. */
    class Saved(val copied: Boolean)

    /** Saves the picture and, unless turned off in Settings, copies it. Null if it could not be saved. */
    suspend fun savePicture(ctx: Context, device: TamaDevice, c: PageController): Saved? = withContext(Dispatchers.IO) {
        val bmp = c.currentFrameBitmap() ?: return@withContext null
        // Settings → Photos & Videos: just the screen, or on the Tomomix card.
        val saveStyle = CaptureStyle.current
        val big = styled(ctx, c, bmp, saveStyle)
        // The copy has its own choice: just the screen unless Settings adds the frame.
        // Drawn now, so both show the same moment; null when it's the saved picture itself.
        val copyStyle = if (Settings.copyWithFrame) CaptureStyle.FRAMED else CaptureStyle.CLEAN
        val copy = Settings.copyPicturesToClipboard
        val other = if (copy && copyStyle != saveStyle) styled(ctx, c, bmp, copyStyle) else null
        val stamp = SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "${device.title} $stamp.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Tomomix")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
        val saved = runCatching {
            ctx.contentResolver.openOutputStream(uri)!!.use { big.compress(Bitmap.CompressFormat.PNG, 100, it) }
            values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
            uri
        }.getOrNull() ?: return@withContext null
        val toCopy = if (other == null) saved else runCatching { clipboardFile(ctx, "${device.title} $stamp.png", other) }.getOrNull()
        Saved(copied = copy && toCopy != null && withContext(Dispatchers.Main) { copyPicture(ctx, toCopy) })
    }

    /** The screen on the Tomomix card, or on its own. */
    private fun styled(ctx: Context, c: PageController, screen: Bitmap, style: String): Bitmap =
        CaptureFrame.forStyle(style, ctx, c, screen)?.compose(screen) ?: upscale(screen)

    /**
     * The clipboard holds a link to a picture, not the picture, so a copy that differs from the
     * saved one needs a file of its own. Only the last is kept, in the app's cache, out of Photos.
     */
    private fun clipboardFile(ctx: Context, name: String, picture: Bitmap): Uri {
        val folder = File(ctx.cacheDir, "copied").apply { deleteRecursively(); mkdirs() }
        val file = File(folder, name.replace('/', '-'))
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.copied", file)
    }

    /** Copies a picture, so it can be pasted into another app. False if the system refused. */
    private fun copyPicture(ctx: Context, picture: Uri): Boolean = runCatching {
        ctx.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newUri(ctx.contentResolver, "Tomomix", picture))
    }.isSuccess
}
