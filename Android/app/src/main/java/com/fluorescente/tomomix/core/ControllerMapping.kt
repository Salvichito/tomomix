package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import com.fluorescente.tomomix.TomomixApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * What a controller button can do (same list and ids as iOS
 * ControllerAction). Stored by id, so the order here is only the order
 * the Controller screen lists them in.
 */
enum class ControllerAction(val id: String, val title: String, val detail: String?) {
    A("a", tr(R.string.left_button_a), null),
    B("b", tr(R.string.middle_button_b), null),
    C("c", tr(R.string.right_button_c), null),
    SPECIAL("special", tr(R.string.tap_left_soft_key), tr(R.string.taps_the_shell_on_devices_with_a_tap_sen)),
    MENU("menu", tr(R.string.right_soft_key), "Tamagotchi Monster"),
    PREVIOUS("previous", tr(R.string.previous_device), null),
    NEXT("next", tr(R.string.next_device), null),
    FAST_FORWARD("fastForward", tr(R.string.fast_forward_hold), "Premium"),
}

/** Where a face button sits, whatever is printed on it. */
enum class FacePosition { SOUTH, EAST, WEST, NORTH }

/**
 * How a controller's face buttons reach the app.
 *
 * STANDARD: Android's rule, by position (bottom button = BUTTON_A, right =
 * BUTTON_B, left = BUTTON_X, top = BUTTON_Y). Xbox, PlayStation and Switch
 * Pro pads all arrive this way (Android's key layout files see to it).
 *
 * BY_LABEL: the keycode follows the letter printed on a Nintendo-style
 * pad (right "A" = BUTTON_A, bottom "B" = BUTTON_B...). Built-in controls on
 * Android handhelds (AYN Thor/Odin "Standard/Odin style", some Retroid and
 * Anbernic modes) do this, which is what scrambled the face buttons there.
 */
enum class FaceLayout { STANDARD, BY_LABEL }

/** What the face buttons have printed on them, for showing the right names. */
enum class ControllerStyle { XBOX, PLAYSTATION, NINTENDO, GENERIC }

/**
 * One controller's buttons: per action, up to two keycodes (a main one
 * and a spare, by default the face button and the D-pad direction).
 * D-pads that report as a hat axis and triggers that report only as an
 * axis arrive as the D-pad and L2/R2 keycodes (see GamepadInput).
 */
data class ControllerProfile(
    val key: String,
    val name: String,
    val layout: FaceLayout,
    /** False until the layout was confirmed (layout check or Skip). */
    val layoutConfirmed: Boolean,
    val bindings: Map<ControllerAction, List<Int>>,
) {
    fun actionsFor(keyCode: Int): List<ControllerAction> =
        bindings.filterValues { keyCode in it }.keys.toList()
}

/**
 * Controller profiles: one per controller model (vendor, product and
 * name), so a Thor's built-in controls and a Bluetooth Xbox pad keep their
 * own mappings. Saved in their own preferences file.
 */
object ControllerMapping {
    private val prefs: SharedPreferences by lazy {
        TomomixApp.instance.getSharedPreferences("controllers", Context.MODE_PRIVATE)
    }
    private val _version = MutableStateFlow(0)
    /** Bumps on every change, for screens showing a profile. */
    val version: StateFlow<Int> = _version.asStateFlow()
    private val cache = mutableMapOf<String, ControllerProfile>()

    fun key(device: InputDevice): String =
        "%04x:%04x:%s".format(device.vendorId, device.productId, device.name)

    private val knownBrands = setOf(0x045e, 0x054c, 0x057e)

    /**
     * Built-in controls of an Android handheld (not a pad that connects).
     * Android's isExternal can't be trusted on handhelds (their built-in
     * pad often sits on an internal USB bus and reads as external), so on
     * a handheld anything that isn't a known Xbox, PlayStation or Nintendo
     * pad counts too. At worst that asks for one extra press.
     */
    fun isBuiltIn(device: InputDevice): Boolean =
        !device.isExternal || isHandheld() && device.vendorId !in knownBrands &&
            listOf("xbox", "dualsense", "dualshock", "pro controller", "joy-con").none { device.name.contains(it, true) }

    /**
     * AYN (Thor, Odin), Retroid and Anbernic print Nintendo letters, and in
     * their default controller style send keycodes by those letters: on a
     * Thor the top button arrived as A, the right as B, the bottom as C.
     * So that's their starting point; the one-press check corrects it if
     * the owner switched the device to Xbox style.
     */
    private fun startsByLabel(device: InputDevice): Boolean = isBuiltIn(device) &&
        Build.MANUFACTURER.lowercase().let { m -> listOf("ayn", "retroid", "moorechip", "anbernic").any { m.contains(it) } }

    private val handheldMakers = setOf("ayn", "retroid", "moorechip", "anbernic", "ayaneo", "gpd")

    private fun isHandheld(): Boolean {
        val maker = Build.MANUFACTURER.lowercase()
        val brand = Build.BRAND.lowercase()
        return handheldMakers.any { maker.contains(it) || brand.contains(it) }
    }

    fun style(device: InputDevice): ControllerStyle = when {
        device.vendorId == 0x045e -> ControllerStyle.XBOX
        device.vendorId == 0x054c -> ControllerStyle.PLAYSTATION
        device.vendorId == 0x057e -> ControllerStyle.NINTENDO
        device.name.contains("xbox", true) -> ControllerStyle.XBOX
        device.name.contains("dualsense", true) || device.name.contains("dualshock", true) -> ControllerStyle.PLAYSTATION
        device.name.contains("pro controller", true) || device.name.contains("joy-con", true) -> ControllerStyle.NINTENDO
        // AYN, Retroid and Anbernic print a Nintendo-style A/B/X/Y (A on the
        // right); AYANEO and GPD print Xbox's.
        isBuiltIn(device) && Build.MANUFACTURER.lowercase().let { m ->
            m.contains("ayn") || m.contains("retroid") || m.contains("moorechip") || m.contains("anbernic")
        } -> ControllerStyle.NINTENDO
        isBuiltIn(device) && isHandheld() -> ControllerStyle.XBOX
        else -> ControllerStyle.GENERIC
    }

    /**
     * True when the face-button layout can't be known in advance and the
     * app should ask for one press: built-in handheld controls, whose
     * firmware lets the owner send keycodes by position or by label.
     */
    fun needsLayoutCheck(device: InputDevice): Boolean =
        isBuiltIn(device) && !profile(device).layoutConfirmed

    fun profile(device: InputDevice): ControllerProfile {
        val key = key(device)
        cache[key]?.let { return it }
        val json = prefs.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        // Profiles from before version 2 on built-in controls were often
        // "confirmed" by mistake (the check's Dialog took B as Back = Skip),
        // so those start over and the check runs again.
        val stale = json != null && json.optInt("v", 1) < PROFILE_VERSION && isBuiltIn(device)
        val loaded = json?.takeUnless { stale }?.let { runCatching { decode(key, it) }.getOrNull() }
        val p = loaded ?: defaults(key, device.name,
            if (startsByLabel(device)) FaceLayout.BY_LABEL else FaceLayout.STANDARD, confirmed = !isBuiltIn(device))
        cache[key] = p
        return p
    }

    private fun save(p: ControllerProfile) {
        cache[p.key] = p
        prefs.edit().putString(p.key, encode(p).toString()).apply()
        _version.value++
    }

    fun faceKey(position: FacePosition, layout: FaceLayout): Int = when (layout) {
        FaceLayout.STANDARD -> when (position) {
            FacePosition.SOUTH -> KeyEvent.KEYCODE_BUTTON_A
            FacePosition.EAST -> KeyEvent.KEYCODE_BUTTON_B
            FacePosition.WEST -> KeyEvent.KEYCODE_BUTTON_X
            FacePosition.NORTH -> KeyEvent.KEYCODE_BUTTON_Y
        }
        FaceLayout.BY_LABEL -> when (position) {
            FacePosition.SOUTH -> KeyEvent.KEYCODE_BUTTON_B
            FacePosition.EAST -> KeyEvent.KEYCODE_BUTTON_A
            FacePosition.WEST -> KeyEvent.KEYCODE_BUTTON_Y
            FacePosition.NORTH -> KeyEvent.KEYCODE_BUTTON_X
        }
    }

    fun facePosition(keyCode: Int, layout: FaceLayout): FacePosition? =
        FacePosition.entries.firstOrNull { faceKey(it, layout) == keyCode }

    /** Same rule as iOS: by position, so it matches the on-screen A/B/C. */
    private fun defaults(key: String, name: String, layout: FaceLayout, confirmed: Boolean): ControllerProfile {
        fun f(p: FacePosition) = faceKey(p, layout)
        return ControllerProfile(key, name, layout, confirmed, mapOf(
            ControllerAction.A to listOf(f(FacePosition.WEST), KeyEvent.KEYCODE_DPAD_LEFT),
            ControllerAction.B to listOf(f(FacePosition.SOUTH), KeyEvent.KEYCODE_DPAD_DOWN),
            ControllerAction.C to listOf(f(FacePosition.EAST), KeyEvent.KEYCODE_DPAD_RIGHT),
            ControllerAction.SPECIAL to listOf(f(FacePosition.NORTH), KeyEvent.KEYCODE_DPAD_UP),
            ControllerAction.MENU to listOf(KeyEvent.KEYCODE_BUTTON_START),
            ControllerAction.PREVIOUS to listOf(KeyEvent.KEYCODE_BUTTON_L1),
            ControllerAction.NEXT to listOf(KeyEvent.KEYCODE_BUTTON_R1),
            ControllerAction.FAST_FORWARD to listOf(KeyEvent.KEYCODE_BUTTON_R2),
        ))
    }

    /**
     * The layout check: [keyCode] is what the bottom face button sent.
     * Returns false if that wasn't a face button (try again). Existing
     * bindings keep their positions: the face keycodes swap with the layout.
     */
    fun confirmLayout(device: InputDevice, keyCode: Int): Boolean {
        val layout = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> FaceLayout.STANDARD
            KeyEvent.KEYCODE_BUTTON_B -> FaceLayout.BY_LABEL
            else -> return false
        }
        setLayout(device, layout)
        return true
    }

    fun skipLayoutCheck(device: InputDevice) {
        save(profile(device).copy(layoutConfirmed = true))
    }

    fun setLayout(device: InputDevice, layout: FaceLayout) {
        val p = profile(device)
        val bindings = if (p.layout == layout) p.bindings else p.bindings.mapValues { (_, keys) ->
            keys.map { k -> facePosition(k, p.layout)?.let { faceKey(it, layout) } ?: k }
        }
        save(p.copy(layout = layout, layoutConfirmed = true, bindings = bindings))
    }

    /**
     * Puts [keyCode] in [action]'s [slot] (0 main, 1 spare). A button does
     * one thing: if another action had it, it comes off there. Returns that
     * other action, so the screen can say so.
     */
    fun bind(device: InputDevice, action: ControllerAction, slot: Int, keyCode: Int): ControllerAction? {
        val p = profile(device)
        var movedFrom: ControllerAction? = null
        val bindings = p.bindings.mapValues { (a, keys) ->
            if (a != action && keyCode in keys) { movedFrom = a; keys - keyCode } else keys
        }.toMutableMap()
        val mine = (bindings[action] ?: emptyList()).toMutableList()
        mine.remove(keyCode)
        if (slot < mine.size) mine[slot] = keyCode else mine += keyCode
        bindings[action] = mine.distinct().take(2)
        save(p.copy(bindings = bindings))
        return movedFrom
    }

    fun clear(device: InputDevice, action: ControllerAction, slot: Int) {
        val p = profile(device)
        val keys = (p.bindings[action] ?: emptyList()).filterIndexed { i, _ -> i != slot }
        save(p.copy(bindings = p.bindings + (action to keys)))
    }

    /** Back to the defaults; the face layout (a fact about the device) stays. */
    fun reset(device: InputDevice) {
        val p = profile(device)
        save(defaults(p.key, p.name, p.layout, p.layoutConfirmed))
    }

    /**
     * The button's name as printed on this controller: "Y" for the left
     * face button on a Switch-style pad, "□" on a PlayStation pad.
     */
    fun label(keyCode: Int, device: InputDevice?): String {
        val style = device?.let { style(it) } ?: ControllerStyle.GENERIC
        val layout = device?.let { profile(it).layout } ?: FaceLayout.STANDARD
        facePosition(keyCode, layout)?.let { pos ->
            return when (style) {
                ControllerStyle.PLAYSTATION -> when (pos) {
                    FacePosition.SOUTH -> "✕"; FacePosition.EAST -> "○"; FacePosition.WEST -> "□"; FacePosition.NORTH -> "△"
                }
                ControllerStyle.NINTENDO -> when (pos) {
                    FacePosition.SOUTH -> "B"; FacePosition.EAST -> "A"; FacePosition.WEST -> "Y"; FacePosition.NORTH -> "X"
                }
                else -> when (pos) {
                    FacePosition.SOUTH -> "A"; FacePosition.EAST -> "B"; FacePosition.WEST -> "X"; FacePosition.NORTH -> "Y"
                }
            }
        }
        val ps = style == ControllerStyle.PLAYSTATION
        val nin = style == ControllerStyle.NINTENDO
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> tr(R.string.d_pad_4)
            KeyEvent.KEYCODE_DPAD_RIGHT -> tr(R.string.d_pad_3)
            KeyEvent.KEYCODE_DPAD_UP -> tr(R.string.d_pad_2)
            KeyEvent.KEYCODE_DPAD_DOWN -> tr(R.string.d_pad)
            KeyEvent.KEYCODE_DPAD_CENTER -> tr(R.string.d_pad_center)
            KeyEvent.KEYCODE_BUTTON_L1 -> if (ps) "L1" else if (nin) "L" else "LB"
            KeyEvent.KEYCODE_BUTTON_R1 -> if (ps) "R1" else if (nin) "R" else "RB"
            KeyEvent.KEYCODE_BUTTON_L2 -> if (ps) "L2" else if (nin) "ZL" else "LT"
            KeyEvent.KEYCODE_BUTTON_R2 -> if (ps) "R2" else if (nin) "ZR" else "RT"
            KeyEvent.KEYCODE_BUTTON_THUMBL -> if (ps) "L3" else tr(R.string.left_stick_press)
            KeyEvent.KEYCODE_BUTTON_THUMBR -> if (ps) "R3" else tr(R.string.right_stick_press)
            KeyEvent.KEYCODE_BUTTON_START -> if (ps) "Options" else if (nin) "+" else "Menu"
            KeyEvent.KEYCODE_BUTTON_SELECT -> if (ps) "Create" else if (nin) "−" else "View"
            KeyEvent.KEYCODE_BUTTON_MODE -> "Home"
            KeyEvent.KEYCODE_BUTTON_C -> "C"
            KeyEvent.KEYCODE_BUTTON_Z -> "Z"
            else -> KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_").removePrefix("BUTTON_")
                .replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
        }
    }

    private const val PROFILE_VERSION = 2

    private fun encode(p: ControllerProfile) = JSONObject().apply {
        put("v", PROFILE_VERSION)
        put("name", p.name)
        put("layout", p.layout.name)
        put("confirmed", p.layoutConfirmed)
        put("bindings", JSONObject().apply {
            p.bindings.forEach { (a, keys) -> put(a.id, JSONArray(keys)) }
        })
    }

    private fun decode(key: String, o: JSONObject): ControllerProfile {
        val b = o.getJSONObject("bindings")
        val bindings = ControllerAction.entries.associateWith { a ->
            b.optJSONArray(a.id)?.let { arr -> List(arr.length()) { arr.getInt(it) } } ?: emptyList()
        }
        return ControllerProfile(key, o.optString("name"), FaceLayout.valueOf(o.optString("layout", "STANDARD")),
            o.optBoolean("confirmed", true), bindings)
    }
}
