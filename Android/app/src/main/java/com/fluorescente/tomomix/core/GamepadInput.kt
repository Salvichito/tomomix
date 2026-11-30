package com.fluorescente.tomomix.core

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.fluorescente.tomomix.tomomix.TomomixController

/**
 * Game controllers play the Tama on screen (port of iOS GamepadInput).
 * Nothing to set up: a controller that connects just works.
 *
 * Buttons go by position, not by the letter printed on them, so one
 * mapping fits every brand. Android reports face buttons by position
 * (its Switch Pro layout sends the bottom "B" as BUTTON_A on purpose):
 *
 *   left face button   (Square / X / Y)   → A
 *   bottom face button (Cross  / A / B)   → B
 *   right face button  (Circle / B / A)   → C
 *   top face button    (Triangle / Y / X) → extra: tap the shell on Tamas
 *                                           with a tap sensor; left soft
 *                                           key on Tamagotchi Monster
 *   D-pad left / down / right / up        → same as the face buttons
 *   shoulder buttons L1 / R1              → previous / next Tama
 *   right trigger (R2 / RT / ZR), held    → fast-forward (Premium), like
 *                                           holding the screen
 *   Start (Options / Menu / +)            → right soft key (Monster)
 *
 * Battery: Android delivers key events only when a button changes; nothing
 * polls. Events only reach the app while it is in front.
 */
object GamepadInput {
    /** Page and button each held source is pressing. */
    private var page: PageController? = null
    private val holders = mutableMapOf<Int, MutableSet<String>>()
    /** Current D-pad hat position, for D-pads that report as an axis. */
    private var hatX = 0
    private var hatY = 0
    /** True while the trigger is holding fast-forward on [page]. */
    private var fastForwarding = false
    private var ffPage: TamaController? = null

    private fun fromGamepad(source: Int) =
        source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
            source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
            source and InputDevice.SOURCE_DPAD == InputDevice.SOURCE_DPAD

    /** From Activity.dispatchKeyEvent. True if the controller event was used. */
    fun onKey(event: KeyEvent): Boolean {
        if (!fromGamepad(event.source) || !KeyEvent.isGamepadButton(event.keyCode) &&
            event.keyCode !in DPAD_KEYS) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return true
        val first = down && event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_X -> set(0, "west", down)
            KeyEvent.KEYCODE_BUTTON_A -> set(1, "south", down)
            KeyEvent.KEYCODE_BUTTON_B -> set(2, "east", down)
            KeyEvent.KEYCODE_DPAD_LEFT -> set(0, "left", down)
            KeyEvent.KEYCODE_DPAD_DOWN -> set(1, "down", down)
            KeyEvent.KEYCODE_DPAD_RIGHT -> set(2, "right", down)
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_DPAD_UP -> if (first) extra(top = true)
            KeyEvent.KEYCODE_BUTTON_START -> if (first) extra(top = false)
            KeyEvent.KEYCODE_BUTTON_L1 -> if (first) switchPage(-1)
            KeyEvent.KEYCODE_BUTTON_R1 -> if (first) switchPage(1)
            KeyEvent.KEYCODE_BUTTON_R2 -> if (down == !fastForwarding) setFastForward(down)
            else -> return false
        }
        return true
    }

    /** From Activity.dispatchGenericMotionEvent: D-pads that report as a hat axis. */
    fun onMotion(event: MotionEvent): Boolean {
        if (!fromGamepad(event.source) || event.action != MotionEvent.ACTION_MOVE) return false
        // Triggers that report only as an axis (no R2 key event).
        val trigger = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
        val triggerDown = if (fastForwarding) trigger > 0.3f else trigger > 0.5f
        if (triggerDown != fastForwarding) setFastForward(triggerDown)
        val x = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_X))
        val y = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_Y))
        if (x == hatX && y == hatY) return false
        set(0, "hatLeft", x < 0)
        set(2, "hatRight", x > 0)
        set(1, "hatDown", y > 0)
        if (y < 0 && hatY >= 0) extra(top = true)
        hatX = x; hatY = y
        return true
    }

    private fun set(button: Int, source: String, down: Boolean) {
        val current = Gallery.current() ?: return
        if (current !== page) { releaseAll(); page = current }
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

    /** Lets go of everything held (page changed, controller gone). */
    fun releaseAll() {
        page?.let { p -> holders.forEach { (b, s) -> if (s.isNotEmpty()) press(p, b, false) } }
        holders.clear()
        if (fastForwarding) { ffPage?.endFastForward(); fastForwarding = false; ffPage = null }
    }

    /** Same as holding the screen. Free tier: nothing (no paywall mid-play). */
    private fun setFastForward(on: Boolean) {
        if (!on) { ffPage?.endFastForward(); ffPage = null; fastForwarding = false; return }
        if (!com.fluorescente.tomomix.ui.Premium.isPremium) return
        val c = Gallery.current() as? TamaController ?: return
        if (c !== page) { releaseAll(); page = c }
        c.beginFastForward()
        ffPage = c
        fastForwarding = true
    }

    private fun extra(top: Boolean) {
        val c = Gallery.current() as? TamaController ?: return
        when {
            c.device.family == Family.J2ME -> c.tapKey(if (top) 3 else 4)
            top && ShakeDetector.hasTapSensor(c.device.id) -> c.tapKey(3)
        }
    }

    private fun switchPage(delta: Int) {
        val ids = Gallery.owned.value.map { it.id }
        val i = ids.indexOf(Gallery.selected.value).coerceAtLeast(0)
        val next = ids.getOrNull(i + delta) ?: return
        releaseAll()
        Gallery.select(next)
    }

    private val DPAD_KEYS = setOf(
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
    )
}
