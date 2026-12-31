package com.fluorescente.tomomix.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.tomomix.TomomixController
import com.fluorescente.tomomix.ui.IconProfiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
        /** Who the badge says this phone is connected to; null when it isn't. */
        val peer: String? = null,
        /** The connection dropped and is being picked up again. */
        val lost: Boolean = false,
        /** Both players can move the connection to another toy ([LinkSwitch]), so
         *  the badge and the panel are on every page, not just the connected one. */
        val everywhere: Boolean = false,
        /** The connected toy on this phone. */
        val device: TamaDevice? = null,
        /** The name in the friends list, if the connection came from there. */
        val friendName: String? = null,
        val friendModel: String? = null,
        /** The two toys can connect with each other. */
        val fits: Boolean = true,
        /** No friend: this phone's other toy ([LocalLink]). */
        val local: TamaDevice? = null,
        /** [local] is still starting, or one of the two is paused. */
        val waiting: Boolean = false,
    ) {
        /** "Salvi's Uratama"; just the screen's owner if the friend's app is older, or on a toy this one doesn't know. */
        val title: String get() {
            local?.let { return it.title }
            val toy = friendModel?.takeIf { everywhere }?.let { Catalog.findModel(it) }?.modelTitle?.removePrefix("Tamagotchi ")
            return when {
                toy == null -> friendName?.let { tr(R.string.x_s_screen, it) } ?: tr(R.string.friend_screen)
                friendName == null -> tr(R.string.friend_s_x, toy)
                else -> tr(R.string.x_s_y, friendName, toy)
            }
        }
    }

    /** In the order of the messages: never reorder (iOS FriendScreen.words). */
    val words = listOf(R.string.word_wait, R.string.word_now, R.string.word_go, R.string.word_again, R.string.word_bye, R.string.word_other)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var logic = FriendScreenLogic()
    private var controller: PageController? = null
    private var port: LinkPort? = null
    private var loop: Job? = null
    private var drawn: ByteArray? = null

    @Volatile private var lastUse = 0L
    /** Someone pressed something on this toy. Any thread. */
    fun used() { lastUse = SystemClock.elapsedRealtime() }

    /** The friend's app can move the connection to another toy. */
    val friendSwitches get() = logic.friendSwitches
    val friendIsQuickNearby get() = logic.friendIsQuickNearby

    /** [c] connected; [send] carries one message to the other phone. [switches]: its hello said so already. */
    fun start(c: PageController, friendName: String? = null, switches: Boolean = false, send: (ByteArray) -> Unit) {
        used()
        logic.moveTo(c.device.id)
        // Coming back from a drop leaves it as it was.
        logic.start(now(), _state.value.shown, send)
        controller = c
        _state.update { it.copy(friendName = friendName, everywhere = it.everywhere || switches, lost = false, device = c.device) }
        publish()
        watch(c)
    }

    /** The two toys there are now, and their port, null if they can't connect ([LiveLink]). */
    fun linked(port: LinkPort?, peer: String, friendModel: String?, fits: Boolean) {
        this.port = port
        _state.update { it.copy(peer = peer, friendModel = friendModel, fits = fits) }
    }

    /** This player's toy is [c] now. */
    fun moved(c: PageController) {
        controller = c
        logic.moveTo(c.device.id)
        _state.update { it.copy(device = c.device) }
        watch(c)
    }

    /** The friend's toy is another one now, or said again to be the same. */
    fun friendMoved() {
        logic.friendMoved()
        publish()
    }

    private fun watch(c: PageController) {
        val mine = logic
        loop?.cancel()
        loop = scope.launch {
            var last: ScreenFrame? = null
            fun tick() = mine.tick(now(), port?.transmitted ?: 0,
                c is TamaController && c.pixCameraActive())
            while (isActive) {
                tick()
                if (mine.wantsPicture(now(), lastUse)) {
                    val frame = (c as? TamaController)?.frame?.value
                    val picture = if (frame != null && (frame !== last || mine.pictureForgotten)) {
                        last = frame
                        withContext(Dispatchers.Default) { runCatching { png(c.device, frame) }.getOrNull() }
                    } else if (c is TomomixController) c.smallFrame(SIDE)?.let { withContext(Dispatchers.Default) { jpeg(it) } }
                    else null
                    // The camera may have come on while it was being drawn.
                    tick()
                    if (picture != null) mine.sendPicture(picture, now())
                }
                publish()
                delay(100)
            }
        }
    }

    /** Two toys on this phone ([LocalLink]): [here] is on screen, [other]'s own screen shows small. */
    fun local(here: TamaController, other: TamaController, connected: Boolean) {
        val same = _state.value.local?.id == other.device.id
        _state.value = State(shown = _state.value.shown, picture = if (same) _state.value.picture else null, peer = other.device.title,
            device = here.device, friendModel = other.device.modelID, local = other.device, waiting = !connected)
        if (same && loop?.isActive == true) return
        loop?.cancel()
        loop = scope.launch {
            var last: ScreenFrame? = null
            while (isActive) {
                val frame = other.frame.value
                if (frame != null && frame !== last && _state.value.shown) {
                    last = frame
                    val picture = withContext(Dispatchers.Default) {
                        if (FrameDecoder.gridFor(other.device.family) != null) dots(other.device, frame)
                        else frame.bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    }
                    _state.update { it.copy(picture = picture) }
                }
                delay(50)
            }
        }
    }

    /** The connection ended, or dropped and may come back ([lost]): then it is left as it was. */
    fun stop(lost: Boolean) {
        loop?.cancel()
        loop = null
        logic = FriendScreenLogic()
        drawn = null
        port = null
        controller = null
        _state.value = if (!lost) State() else _state.value.copy(picture = null, camera = false, word = null, old = false, lost = true)
    }

    /** While waiting for the friend to return, this player went on to [c]. */
    fun waitingOn(c: PageController) = _state.update { it.copy(device = c.device) }

    /** A message from the other phone. */
    fun receive(message: ByteArray) { logic.receive(message, now()); if (controller != null) publish() }

    fun toggle() {
        used()
        if (_state.value.local != null) { _state.update { it.copy(shown = !it.shown) }; return }
        logic.toggle()
        publish()
    }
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
        _state.value = was.copy(shown = logic.shown, picture = picture, camera = logic.friendCamera, word = logic.word,
            old = logic.friendIsOld(now()), everywhere = was.everywhere || logic.friendSwitches)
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
        val pixels = IntArray(picture.width * picture.height)
        picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
        PalettePng.encode(pixels, picture.width, picture.height)?.let { return it }
        return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** Tomomix is a painting, not pixels: many times smaller this way. */
    private fun jpeg(picture: Bitmap): ByteArray =
        ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()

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
