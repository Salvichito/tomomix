package com.fluorescente.tomomix.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.ui.IconProfiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * The friend's toy on this phone while two are connected, this toy on
 * theirs, and the six words (iOS FriendScreen). [FriendScreenLogic] decides;
 * this keeps the time, draws and carries. One connection at a time, so one
 * of these. Main thread, except where it says otherwise.
 */
object FriendScreen {
    data class State(
        val shown: Boolean = true,
        val picture: Bitmap? = null,
        val camera: Boolean = false,
        val word: Int? = null,
        /** The friend's app is too old for this. */
        val old: Boolean = false,
    )

    /** In the order of the messages: never reorder (iOS FriendScreen.words). */
    val words = listOf(R.string.word_wait, R.string.word_now, R.string.word_go, R.string.word_again, R.string.word_bye, R.string.word_other)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var logic = FriendScreenLogic()
    private var controller: TamaController? = null
    private var loop: Job? = null
    private var drawn: ByteArray? = null

    @Volatile private var lastUse = 0L
    /** Someone pressed something on this toy. Any thread. */
    fun used() { lastUse = SystemClock.elapsedRealtime() }

    /** [c] connected; [send] carries one message to the other phone. Any thread. */
    fun start(c: TamaController, port: LinkPort, send: (ByteArray) -> Unit) = main.post {
        val again = controller === c
        controller = c
        used()
        val mine = logic
        // Coming back from a drop leaves it as it was.
        mine.start(now(), !again || _state.value.shown, send)
        publish()
        loop?.cancel()
        loop = scope.launch {
            var last: ScreenFrame? = null
            while (isActive) {
                mine.tick(now(), port.transmitted, c.device.family == Family.PIX && c.isRunning() && NativeEngine.nPixCameraActive())
                val frame = c.frame.value
                if (frame != null && mine.wantsPicture(now(), lastUse) && (frame !== last || mine.pictureForgotten)) {
                    last = frame
                    val png = withContext(Dispatchers.Default) { runCatching { png(c.device, frame) }.getOrNull() }
                    // The camera may have come on while it was being drawn.
                    mine.tick(now(), port.transmitted, c.device.family == Family.PIX && c.isRunning() && NativeEngine.nPixCameraActive())
                    if (png != null) mine.sendPicture(png, now())
                }
                publish()
                delay(100)
            }
        }
    }

    /** The connection of [c] ended, or dropped and may come back ([lost]). Any thread. */
    fun stop(c: TamaController, lost: Boolean) = main.post {
        if (controller !== c) return@post
        loop?.cancel()
        loop = null
        logic = FriendScreenLogic()
        drawn = null
        if (lost) _state.value = State(shown = _state.value.shown)
        else { controller = null; _state.value = State() }
    }

    /** A message from the other phone. Any thread. */
    fun receive(message: ByteArray) = main.post { logic.receive(message, now()); if (controller != null) publish() }

    fun toggle() { used(); logic.toggle(); publish() }
    fun send(word: Int) { used(); logic.sendWord(word) }

    private fun now() = SystemClock.elapsedRealtime()

    private fun publish() {
        val was = _state.value
        val png = logic.picture
        val picture = when {
            png == null -> null
            png === drawn -> was.picture
            else -> decode(png)
        }
        drawn = png
        _state.value = State(logic.shown, picture, logic.friendCamera, logic.word, logic.friendIsOld(now()))
    }

    /** From another phone: only a small picture is one of ours. */
    private fun decode(png: ByteArray): Bitmap? = runCatching {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(png, 0, png.size, size)
        if (size.outWidth !in 1..512 || size.outHeight !in 1..512) null else BitmapFactory.decodeByteArray(png, 0, png.size)
    }.getOrNull()

    // ---- This toy's screen, small ----

    private const val SIDE = 160
    private const val INK = 0xFF222120.toInt()

    private fun png(device: TamaDevice, frame: ScreenFrame): ByteArray {
        val picture = if (FrameDecoder.gridFor(device.family) == null) frame.bitmap else dots(device, frame)
        return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** A dot matrix with its icons, which the frame's bitmap leaves out and the instructions talk about. */
    private fun dots(device: TamaDevice, frame: ScreenFrame): Bitmap {
        val (cols, rows, from) = FrameDecoder.gridFor(device.family)!!
        val out = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(0xFFE9EFD9.toInt())
        val cell = if (device.family == Family.V1) 5 else 3
        val left = (SIDE - cols * cell) / 2
        val top = (SIDE - rows * cell) / 2
        val paint = Paint()
        for (y in 0 until rows) for (x in 0 until cols) {
            val dot = frame.bitmap.getPixel(x * from + from / 2, y * from + from / 2)
            if (dot ushr 24 == 0) continue
            paint.color = dot
            c.drawRect((left + x * cell).toFloat(), (top + y * cell).toFloat(),
                (left + (x + 1) * cell).toFloat(), (top + (y + 1) * cell).toFloat(), paint)
        }
        if (device.family == Family.V1) IconProfiles.v1(device.modelID).forEach { slot ->
            val lit = if (slot.button != null) frame.lamps and slot.lamp != 0 else (frame.icons.getOrNull(slot.light) ?: 0) > 0
            icon(c, slot.icon, SIDE * slot.x, SIDE * slot.y, 20, if (lit) 1f else 0.25f)
        } else {
            val icons = when {
                device.modelID == "tamagotchi-friends" -> IconProfiles.friends
                device.family == Family.T7 -> IconProfiles.tamaGo
                device.modelID == "uratama" -> IconProfiles.uratama
                else -> IconProfiles.v3
            }
            val band = top / 2f
            icons.forEachIndexed { i, res ->
                icon(c, res, SIDE * (0.1f + i % 5 * 0.2f), if (i < 5) band else SIDE - band, 20,
                    if ((frame.icons.getOrNull(i) ?: 0) > 0) 1f else 0.15f)
            }
        }
        return out
    }

    private fun icon(c: Canvas, res: Int, x: Float, y: Float, size: Int, alpha: Float) {
        val art = ContextCompat.getDrawable(TomomixApp.instance, res)?.mutate() ?: return
        art.colorFilter = PorterDuffColorFilter(INK, PorterDuff.Mode.SRC_IN)
        art.alpha = (alpha * 255).toInt()
        art.bounds = Rect((x - size / 2).toInt(), (y - size / 2).toInt(), (x + size / 2).toInt(), (y + size / 2).toInt())
        art.draw(c)
    }
}
