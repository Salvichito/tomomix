package com.fluorescente.tomomix.core

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.fluorescente.tomomix.tomomix.TomomixController
import com.fluorescente.tomomix.ui.Premium
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Game controllers play the Tama on screen (port of iOS GamepadInput).
 * A controller that connects just works; Settings → Controller remaps it.
 *
 * Default buttons go by position, not by the letter printed on them, so
 * one mapping fits every brand (see ControllerMapping for the defaults):
 * left / bottom / right face button = A / B / C, top = tap or left soft
 * key, D-pad = the same, L1 / R1 = previous / next device, R2 held =
 * fast-forward (Premium), Start = right soft key.
 *
 * Android pads normally report face buttons by position. Built-in controls
 * on Android handhelds (AYN Thor and Odin, Retroid, Anbernic) can instead
 * report them by printed label, depending on a system setting the app
 * can't read. So the first press on built-in controls opens a one-press
 * layout check (press the bottom face button) and the profile remembers it.
 *
 * Input is taken only while a device's page is on screen ([playing]);
 * elsewhere the D-pad and face buttons move around the app as usual.
 *
 * Battery: Android delivers events only when a button changes; nothing
 * polls. Events only reach the app while it is in front.
 */
object GamepadInput {
    /** Set by MainActivity: true while the gallery is the screen in front. */
    @Volatile var playing = true

    /** Controllers attached now (device ids), for showing Settings → Controller. */
    private val _controllers = MutableStateFlow<List<Int>>(emptyList())
    val controllers: StateFlow<List<Int>> = _controllers.asStateFlow()

    /** A built-in controller whose face layout should be checked (see above). */
    private val _layoutCheck = MutableStateFlow<Int?>(null)
    val layoutCheck: StateFlow<Int?> = _layoutCheck.asStateFlow()
    fun dismissLayoutCheck() { _layoutCheck.value = null }

    /** The last controller that sent anything, for the Controller screen. */
    private val _lastDevice = MutableStateFlow<Int?>(null)
    val lastDevice: StateFlow<Int?> = _lastDevice.asStateFlow()

    /**
     * While set, the next button pressed on any controller goes here
     * instead of the game (remapping and the layout check).
     */
    var capture: ((InputDevice, Int) -> Unit)? = null
        set(value) { field = value; if (value != null) releaseAll() }

    /** Page and button each held source is pressing. */
    private var page: PageController? = null
    private val holders = mutableMapOf<Int, MutableSet<String>>()
    /** Held fast-forward bindings. */
    private val ffHolders = mutableSetOf<String>()
    private var ffPage: TamaController? = null
    /**
     * Pressed (device, keycode) pairs and what is pressing them: a key
     * event, an axis (hat D-pad, analog trigger), or both, since some
     * controllers send both for the same button.
     */
    private val down = mutableMapOf<Pair<Int, Int>, MutableSet<Char>>()
    private val hat = mutableMapOf<Int, Pair<Int, Int>>()
    /** Buttons whose press went to [capture]: their release is swallowed too. */
    private val captured = mutableSetOf<Pair<Int, Int>>()

    /** The last button pressed (device id, keycode), for the Controller screen's live test. */
    private val _lastPress = MutableStateFlow<Pair<Int, Int>?>(null)
    val lastPress: StateFlow<Pair<Int, Int>?> = _lastPress.asStateFlow()
    /** Buttons held now (device id, keycode). */
    private val _held = MutableStateFlow<Set<Pair<Int, Int>>>(emptySet())
    val held: StateFlow<Set<Pair<Int, Int>>> = _held.asStateFlow()

    fun init(context: Context) {
        val im = context.getSystemService(InputManager::class.java) ?: return
        fun refresh() {
            _controllers.value = im.inputDeviceIds.filter { id -> im.getInputDevice(id)?.let(::isController) == true }
        }
        im.registerInputDeviceListener(object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) = refresh()
            override fun onInputDeviceChanged(id: Int) = refresh()
            override fun onInputDeviceRemoved(id: Int) {
                refresh()
                if (down.keys.any { it.first == id }) releaseAll()
            }
        }, Handler(Looper.getMainLooper()))
        refresh()
    }

    fun device(id: Int?): InputDevice? = id?.let { InputDevice.getDevice(it) }

    private fun has(sources: Int, s: Int) = sources and s == s

    fun isController(d: InputDevice): Boolean =
        !d.isVirtual && (has(d.sources, InputDevice.SOURCE_GAMEPAD) || has(d.sources, InputDevice.SOURCE_JOYSTICK))

    /** Keys a controller never gets to take over. */
    private fun isSystemKey(k: Int) = k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_HOME ||
        k == KeyEvent.KEYCODE_POWER || k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN ||
        k == KeyEvent.KEYCODE_VOLUME_MUTE || k == KeyEvent.KEYCODE_APP_SWITCH || k == KeyEvent.KEYCODE_MENU

    /** From Activity.dispatchKeyEvent. True if the controller event was used. */
    fun onKey(event: KeyEvent, onFastForwardLocked: () -> Unit): Boolean {
        val d = event.device ?: return false
        val k = event.keyCode
        // Gamepad buttons count from any source: some handhelds tag their
        // built-in buttons as keyboard keys. D-pad keys count only from a
        // controller or D-pad, so a keyboard's arrows still move focus.
        val fromPad = isController(d) || has(event.source, InputDevice.SOURCE_GAMEPAD) ||
            has(event.source, InputDevice.SOURCE_JOYSTICK) || has(event.source, InputDevice.SOURCE_DPAD)
        // Some handhelds send Back from a face button. While remapping it's
        // just another button; on a device page it counts if it was mapped.
        val padBack = k == KeyEvent.KEYCODE_BACK && isController(d) &&
            (capture != null || d.id to k in captured || playing && ControllerMapping.profile(d).actionsFor(k).isNotEmpty())
        if (!padBack && (isSystemKey(k) || !(KeyEvent.isGamepadButton(k) || fromPad && k in DPAD_KEYS))) return false
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return true
        return input(d, k, 'k', event.action == KeyEvent.ACTION_DOWN, event.repeatCount > 0, onFastForwardLocked)
    }

    /** From Activity.dispatchGenericMotionEvent: hat D-pads and analog triggers. */
    fun onMotion(event: MotionEvent, onFastForwardLocked: () -> Unit): Boolean {
        val d = event.device ?: return false
        if (!has(event.source, InputDevice.SOURCE_JOYSTICK) && !has(event.source, InputDevice.SOURCE_GAMEPAD) ||
            event.action != MotionEvent.ACTION_MOVE) return false
        var used = false
        fun axisKey(k: Int, pressed: Boolean) {
            val held = down[d.id to k]?.contains('x') == true
            if (pressed != held) used = input(d, k, 'x', pressed, false, onFastForwardLocked) || used
        }
        // Triggers that report only as an axis (no L2/R2 key event).
        val r = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
        val l = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
        fun pressed(v: Float, k: Int) = v > (if (down[d.id to k]?.contains('x') == true) 0.3f else 0.5f)
        axisKey(KeyEvent.KEYCODE_BUTTON_R2, pressed(r, KeyEvent.KEYCODE_BUTTON_R2))
        axisKey(KeyEvent.KEYCODE_BUTTON_L2, pressed(l, KeyEvent.KEYCODE_BUTTON_L2))
        val x = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_X))
        val y = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_Y))
        if (hat[d.id] != (x to y)) {
            hat[d.id] = x to y
            axisKey(KeyEvent.KEYCODE_DPAD_LEFT, x < 0)
            axisKey(KeyEvent.KEYCODE_DPAD_RIGHT, x > 0)
            axisKey(KeyEvent.KEYCODE_DPAD_UP, y < 0)
            axisKey(KeyEvent.KEYCODE_DPAD_DOWN, y > 0)
            used = true
        }
        return used
    }

    /** One button changed. [via] is 'k' (key event) or 'x' (axis). */
    private fun input(d: InputDevice, k: Int, via: Char, isDown: Boolean, repeat: Boolean, onFastForwardLocked: () -> Unit): Boolean {
        _lastDevice.value = d.id
        val sources = down.getOrPut(d.id to k) { mutableSetOf() }
        val wasDown = sources.isNotEmpty()
        if (isDown) sources += via else sources -= via
        val nowDown = sources.isNotEmpty()
        if (!nowDown) down.remove(d.id to k)
        if (nowDown != wasDown) {
            _held.value = down.keys.toSet()
            if (nowDown) _lastPress.value = d.id to k
        }
        capture?.let { c ->
            if (nowDown && !wasDown && !repeat) { captured += d.id to k; c(d, k) }
            return true
        }
        if (d.id to k in captured) {
            if (!nowDown) captured -= d.id to k
            return true
        }
        if (!playing || Gallery.current() == null) return false
        if (ControllerMapping.needsLayoutCheck(d)) {
            if (nowDown) _layoutCheck.value = d.id
            return true
        }
        if (repeat || nowDown == wasDown) return true
        val source = "${d.id}:$k"
        for (action in ControllerMapping.profile(d).actionsFor(k)) when (action) {
            ControllerAction.A -> set(0, source, nowDown)
            ControllerAction.B -> set(1, source, nowDown)
            ControllerAction.C -> set(2, source, nowDown)
            ControllerAction.SPECIAL -> if (nowDown) extra(top = true)
            ControllerAction.MENU -> if (nowDown) extra(top = false)
            ControllerAction.PREVIOUS -> if (nowDown) switchPage(-1)
            ControllerAction.NEXT -> if (nowDown) switchPage(1)
            ControllerAction.FAST_FORWARD -> {
                val wasHeld = ffHolders.isNotEmpty()
                if (nowDown) ffHolders += source else ffHolders -= source
                updateFastForward(wasHeld, onFastForwardLocked)
            }
        }
        // Unbound buttons are still swallowed on a device page, so B can't
        // fall back to Back and leave the app mid-game.
        return true
    }

    private fun set(button: Int, source: String, down: Boolean) {
        val current = Gallery.current() ?: return
        if (current !== page) { releasePageInputs(); page = current }
        val set = holders.getOrPut(button) { mutableSetOf() }
        val wasHeld = set.isNotEmpty()
        if (down) set += source else set -= source
        if (!wasHeld && set.isNotEmpty()) press(current, button, true)
        if (wasHeld && set.isEmpty()) press(current, button, false)
    }

    private fun press(c: PageController, button: Int, down: Boolean) {
        when (c) {
            is TamaController -> if (down) c.press(button) else c.release(button)
            is TomomixController -> if (down) c.press(button) else c.release(button)
        }
    }

    /** Lets go of everything held (page changed, controller gone, app left). */
    fun releaseAll() {
        releasePageInputs()
        down.clear()
        hat.clear()
        _held.value = emptySet()
    }

    private fun releasePageInputs() {
        page?.let { p -> holders.forEach { (b, s) -> if (s.isNotEmpty()) press(p, b, false) } }
        holders.clear()
        ffHolders.clear()
        stopFastForward()
    }

    private fun stopFastForward() {
        ffPage?.endFastForward()
        ffPage = null
    }

    private fun updateFastForward(wasHeld: Boolean, onFastForwardLocked: () -> Unit) {
        val held = ffHolders.isNotEmpty()
        if (wasHeld == held) return
        if (!held) { stopFastForward(); return }
        val c = Gallery.current() as? TamaController ?: return
        val current = c.state.value
        if (current.paused || current.loading || current.error != null) return
        if (Premium.isPremium) {
            if (c !== page) { val keep = ffHolders.toSet(); releasePageInputs(); ffHolders += keep; page = c }
            c.beginFastForward()
            ffPage = c
        } else {
            onFastForwardLocked()
        }
    }

    private fun extra(top: Boolean) {
        val c = Gallery.current() as? TamaController ?: return
        when {
            c.device.family == Family.J2ME -> c.tapKey(if (top) 3 else 4)
            top && ShakeDetector.hasTapSensor(c.device.modelID) -> c.tapSensor()
        }
    }

    private fun switchPage(delta: Int) {
        val ids = Gallery.owned.value.map { it.id }
        val i = ids.indexOf(Gallery.selected.value).coerceAtLeast(0)
        val next = ids.getOrNull(i + delta) ?: return
        releasePageInputs()
        Gallery.select(next)
    }

    private val DPAD_KEYS = setOf(
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER,
    )
}
