package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.core.tr
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.FrameDecoder
import com.fluorescente.tomomix.core.ScreenFrame
import com.fluorescente.tomomix.core.TamaDevice
import kotlin.math.roundToInt

internal val ONCOLOR = Color(0xFF2B2A28)
internal val V1_BG = listOf(Color(0xFFDBE3CC), Color(0xFFBDC9B0))
private val T7_BG = listOf(Color(0xFFCCCCC7), Color(0xFFB0B0AB))

/** How a toy with a ring of ten icons looks: the page and saved pictures (ScreenPicture) share it. */
internal class RingLook(val icons: List<Int>, val paper: List<Color>, val ink: Color, val gridWidth: Float, val levels: Boolean)

internal fun ringLook(device: TamaDevice): RingLook = when {
    device.family == Family.T7 -> RingLook(if (device.modelID == "tamagotchi-friends") IconProfiles.friends else IconProfiles.tamaGo, T7_BG, ONCOLOR, 1f, levels = true)
    device.modelID == "uratama" -> RingLook(IconProfiles.uratama, listOf(Color(0xFFDBE6ED), Color(0xFFB8C9D9)), Color(0xFF203974), 0.78f, levels = false)
    else -> RingLook(IconProfiles.v3, T7_BG, ONCOLOR, 0.78f, levels = false)
}

/** An icon's strength for its light [v] (0..3). */
internal fun ringIconAlpha(v: Int, levels: Boolean): Float = if (v <= 0) 0.12f else if (levels) v / 3f * 0.65f + 0.35f else 1f

/** One icon slot around a dot-matrix screen (iOS V1IconProfile.Slot). */
data class IconSlot(val light: Int, val label: String, val icon: Int, val x: Float, val y: Float, val lamp: Int = 0, val button: Int? = null) {
    /** The label in the app's language (the English label is the lookup key). */
    val displayLabel: String get() = ICON_LABELS[label]?.let { tr(it) } ?: label
}

private val ICON_LABELS = mapOf(
    "food" to R.string.icon_food,
    "light" to R.string.icon_light,
    "game" to R.string.icon_game,
    "medicine" to R.string.icon_medicine,
    "bathroom" to R.string.icon_bathroom,
    "status" to R.string.icon_status,
    "training" to R.string.icon_training,
    "attention" to R.string.icon_attention,
    "praise" to R.string.icon_praise,
    "calling box" to R.string.icon_calling_box,
    "toilet" to R.string.icon_toilet,
    "? box" to R.string.icon_question_box,
    "first aid" to R.string.icon_first_aid,
    "lights" to R.string.icon_lights,
    "discipline" to R.string.icon_discipline,
    "treatment" to R.string.icon_treatment,
    "rest break" to R.string.icon_rest_break,
    "slots" to R.string.icon_slots,
    "rehearsal" to R.string.icon_rehearsal,
    "battle" to R.string.icon_battle,
    "call" to R.string.icon_call,
    "meal" to R.string.icon_meal,
    "happiness" to R.string.icon_happiness,
    "affection" to R.string.icon_affection,
    "presents" to R.string.icon_presents,
    "call Santa" to R.string.icon_call_santa,
    "Advent calendar" to R.string.icon_advent_calendar,
    "TV" to R.string.icon_tv
)

object IconProfiles {
    private fun grid(icons: List<Pair<String, Int>>) = icons.mapIndexed { i, (label, res) ->
        IconSlot(i, label, res, listOf(0.17f, 0.39f, 0.61f, 0.83f)[i % 4], if (i < 4) 0.14f else 0.86f)
    }

    private val original = grid(listOf("food" to R.drawable.p1_icon_food, "light" to R.drawable.p1_icon_light,
        "game" to R.drawable.p1_icon_game, "medicine" to R.drawable.p1_icon_medicine, "bathroom" to R.drawable.p1_icon_bathroom,
        "status" to R.drawable.p1_icon_status, "training" to R.drawable.p1_icon_training, "attention" to R.drawable.p1_icon_attention))
    private val angel = grid(listOf("status" to R.drawable.p1_icon_status, "food" to R.drawable.p1_icon_food,
        "game" to R.drawable.p1_icon_game, "bathroom" to R.drawable.p1_icon_bathroom, "praise" to R.drawable.p1_icon_praise,
        "medicine" to R.drawable.p1_icon_medicine, "light" to R.drawable.p1_icon_light, "attention" to R.drawable.p1_icon_attention))
    private val umino = grid(listOf("status" to R.drawable.p1_icon_status, "food" to R.drawable.p1_icon_food,
        "game" to R.drawable.p1_icon_game, "bathroom" to R.drawable.p1_icon_bathroom, "calling box" to R.drawable.p1_icon_call,
        "medicine" to R.drawable.p1_icon_medicine, "light" to R.drawable.p1_icon_light, "attention" to R.drawable.p1_icon_attention))
    private val morino = grid(listOf("status" to R.drawable.p1_icon_status, "food" to R.drawable.p1_icon_food,
        "game" to R.drawable.p1_icon_game, "toilet" to R.drawable.p1_icon_bathroom, "? box" to R.drawable.p1_icon_predator,
        "first aid" to R.drawable.p1_icon_medicine, "lights" to R.drawable.p1_icon_light, "attention" to R.drawable.p1_icon_attention))
    private val mothra = grid(listOf("status" to R.drawable.p1_icon_status, "food" to R.drawable.p1_icon_food,
        "game" to R.drawable.p1_icon_game, "toilet" to R.drawable.p1_icon_bathroom, "discipline" to R.drawable.p1_icon_training,
        "treatment" to R.drawable.p1_icon_medicine, "lights" to R.drawable.p1_icon_light, "attention" to R.drawable.p1_icon_attention))
    private val tamaotch = grid(listOf("status" to R.drawable.p1_icon_status, "rest break" to R.drawable.p1_icon_food,
        "slots" to R.drawable.p1_icon_game, "rehearsal" to R.drawable.p1_icon_rehearsal, "toilet" to R.drawable.p1_icon_bathroom,
        "medicine" to R.drawable.p1_icon_medicine, "lights" to R.drawable.p1_icon_light, "discipline" to R.drawable.p1_icon_training))
    private val digimon = grid(listOf("status" to R.drawable.p1_icon_status, "food" to R.drawable.p1_icon_food,
        "training" to R.drawable.p1_icon_workout, "battle" to R.drawable.p1_icon_battle, "toilet" to R.drawable.p1_icon_bathroom,
        "lights" to R.drawable.p1_icon_light, "treatment" to R.drawable.p1_icon_medicine, "call" to R.drawable.p1_icon_attention))
    private val genjintch = grid(listOf("status" to R.drawable.p1_icon_status, "food" to R.drawable.p1_icon_food,
        "game" to R.drawable.p1_icon_game, "toilet" to R.drawable.p1_icon_bathroom, "praise" to R.drawable.p1_icon_praise,
        "medicine" to R.drawable.p1_icon_medicine, "lights" to R.drawable.p1_icon_light, "attention" to R.drawable.p1_icon_attention))
    // Santaclautchi: "call Santa" brings him back when he runs away; the TV shows the Tamagotchi waiting for him.
    private val santaclautchi = grid(listOf("status" to R.drawable.p1_icon_status, "food" to R.drawable.p1_icon_food,
        "game" to R.drawable.p1_icon_game, "presents" to R.drawable.p1_icon_gift, "call Santa" to R.drawable.p1_icon_call,
        "Advent calendar" to R.drawable.p1_icon_christmas_tree, "TV" to R.drawable.p1_icon_tv, "attention" to R.drawable.p1_icon_attention))
    // Yasashii: six lit care buttons on the screen (lamp bit, button pin).
    private val yasashii = listOf(
        Triple("meal", R.drawable.p1_icon_food, 1 to 7), Triple("happiness", R.drawable.p1_icon_happiness, 2 to 6),
        Triple("affection", R.drawable.p1_icon_affection, 4 to 5), Triple("toilet", R.drawable.p1_icon_bathroom, 8 to 4),
        Triple("lights", R.drawable.p1_icon_light, 16 to 3), Triple("status", R.drawable.p1_icon_status, 32 to 0),
    ).mapIndexed { i, (label, res, lb) ->
        IconSlot(0, label, res, listOf(0.22f, 0.5f, 0.78f)[i % 3], if (i < 3) 0.13f else 0.87f, lamp = lb.first, button = lb.second)
    }

    fun v1(id: String): List<IconSlot> = when (id) {
        "angel" -> angel; "morino" -> morino; "umino" -> umino; "genjintch" -> genjintch; "tamaotch" -> tamaotch
        "mothra" -> mothra; "yasashii" -> yasashii; "digimon-v1", "digimon-v2", "digimon-v3" -> digimon
        "santaclautchi" -> santaclautchi
        else -> original
    }

    fun padButtons(id: String) = if (id == "yasashii") listOf(1, 2) else listOf(0, 1, 2)

    fun tappableLights(id: String): Int? =
        if (id in listOf("p1", "angel", "morino", "umino", "genjintch", "tamaotch", "mothra",
            "digimon-v1", "digimon-v2", "digimon-v3", "santaclautchi")) 7 else null

    fun isTappable(light: Int, id: String): Boolean {
        val n = tappableLights(id) ?: return false
        return light < n && !(id == "morino" && light == 4)
    }

    val tamaGo = listOf(R.drawable.p1_icon_status, R.drawable.p1_icon_food, R.drawable.p1_icon_bathroom, R.drawable.t7_icon_door,
        R.drawable.t7_icon_figure, R.drawable.t7_icon_talk, R.drawable.p1_icon_medicine, R.drawable.t7_icon_connect,
        R.drawable.t7_icon_memory, R.drawable.p1_icon_attention)
    val friends = listOf(R.drawable.p1_icon_status, R.drawable.p1_icon_food, R.drawable.p1_icon_bathroom, R.drawable.t7_icon_door,
        R.drawable.t7_icon_connect, R.drawable.t7_icon_text, R.drawable.t7_icon_jewelry, R.drawable.t7_icon_memory,
        R.drawable.p1_icon_medicine, R.drawable.p1_icon_attention)
    val uratama = listOf(R.drawable.p1_icon_status, R.drawable.p1_icon_food, R.drawable.p1_icon_bathroom, R.drawable.p1_icon_game,
        R.drawable.t7_icon_connect, R.drawable.t7_icon_text, R.drawable.p1_icon_medicine, R.drawable.t7_icon_jewelry,
        R.drawable.t7_icon_memory, R.drawable.p1_icon_attention)  // same order as iOS V3ScreenView.uraAssets
    val v3 = listOf(R.drawable.p1_icon_status, R.drawable.p1_icon_food, R.drawable.p1_icon_bathroom, R.drawable.p1_icon_game,
        R.drawable.t7_icon_connect, R.drawable.t7_icon_talk, R.drawable.p1_icon_medicine, R.drawable.p1_icon_light,
        R.drawable.t7_icon_memory, R.drawable.p1_icon_attention)
}

/**
 * A Tama's screen at [side], whatever its family: the colour panel, or the
 * dot matrix with its ring of icons (tap an icon to jump to that menu).
 */
@Composable
fun TamaScreen(
    device: TamaDevice, frame: ScreenFrame?, side: Dp, sharp: Boolean,
    onIcon: ((Int, Int) -> Unit)? = null, onButton: ((Int, Boolean) -> Unit)? = null,
    /** A small still copy (drawer, Settings): dot screens redraw their grid to fit. */
    thumbnail: Boolean = false,
) {
    when (device.family) {
        Family.CTAMA, Family.T18, Family.MIX, Family.SMART, Family.PIX -> {
            val img = remember(frame?.seq, frame) { frame?.bitmap?.asImageBitmap() }
            val screen = Modifier.size(side, side / device.lcdAspect)
            Box(screen) {
                Canvas(screen.background(Color.Black)) {
                    if (img != null) drawImage(img, dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                        filterQuality = if (sharp) FilterQuality.None else FilterQuality.Low)
                }
                LcdEffect(screen, rows = device.lcdHeight, lines = com.fluorescente.tomomix.data.Settings.lcdEffect, glare = com.fluorescente.tomomix.data.Settings.screenGlare)
            }
        }
        Family.V1 -> V1Screen(device, frame, side, onIcon, onButton, thumbnail)
        Family.T7 -> RingScreen(frame, side, 48f / 31f, ringLook(device), menuCount = 9, onIcon = onIcon, skip = if (device.modelID == "tamago") setOf(4) else emptySet(), thumbnail = thumbnail)
        Family.V3 -> RingScreen(frame, side, 32f / 30f, ringLook(device), menuCount = 9, onIcon = onIcon, thumbnail = thumbnail)
        Family.J2ME -> PhoneGameScreen(frame, side, onButton)
        Family.TOMOMIX -> {}
    }
}

/**
 * A phone game: when its virtual device is showing, just that device's LCD,
 * square; otherwise (menus, help, title) the whole phone screen.
 */
@Composable
private fun PhoneGameScreen(frame: ScreenFrame?, side: Dp, onButton: ((Int, Boolean) -> Unit)?) {
    val img = remember(frame?.seq, frame) { frame?.bitmap?.asImageBitmap() }
    val crop = frame?.crop == true
    val layout = frame?.phoneLayout ?: com.fluorescente.tomomix.core.PhoneLayout.big
    val aspect = layout.width.toFloat() / layout.height
    Canvas(Modifier.size(side).background(Color(0xFF1C1A22)).pointerInput(crop, onButton, layout) {
        // The phone's soft keys: their labels sit in the bottom corners of
        // the phone screen, so a tap there presses them.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (crop || onButton == null) return@awaitEachGesture
            val w = size.width * minOf(1f, aspect); val h = size.height * minOf(1f, 1f / aspect)
            val x = (down.position.x - (size.width - w) / 2) / w
            val y = (down.position.y - (size.height - h) / 2) / h
            val key = if (y > 0.88f && x in 0f..0.3f) 3 else if (y > 0.88f && x in 0.7f..1f) 4 else -1
            if (key < 0) return@awaitEachGesture
            down.consume()
            onButton(key, true)
            waitForUpOrCancellation()?.consume()
            onButton(key, false)
        }
    }) {
        val i = img ?: return@Canvas
        if (frame?.crop == true) {
            drawImage(i, srcOffset = androidx.compose.ui.unit.IntOffset(layout.lcdX, layout.lcdY), srcSize = IntSize(layout.lcdW, layout.lcdH),
                dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Low)
        } else {
            val w = size.width * minOf(1f, aspect); val h = size.height * minOf(1f, 1f / aspect)
            drawImage(i, dstOffset = androidx.compose.ui.unit.IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt()),
                dstSize = IntSize(w.toInt(), h.toInt()), filterQuality = FilterQuality.Low)
        }
    }
}

/** [small]: the family, when this is a thumbnail; null on the play screen. */
@Composable
private fun DotGrid(frame: ScreenFrame?, small: Family?, modifier: Modifier) {
    val grid = small?.let { FrameDecoder.gridFor(it) }
    val saved = frame?.bitmap
    if (grid != null && saved != null && saved.width == grid.first * grid.third && saved.height == grid.second * grid.third) {
        SmallDotGrid(saved, grid, modifier)
        return
    }
    val img = remember(frame?.seq, frame) { frame?.bitmap?.asImageBitmap() }
    Canvas(modifier) {
        if (img != null) drawImage(img, dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Low)
    }
}

/**
 * The dots drawn again at the thumbnail's own size, on whole device pixels
 * with a gap of at least one (iOS PixelGridBitmap's rule). Shrinking the big
 * picture this far keeps some of its hairline gaps and loses others.
 */
@Composable
private fun SmallDotGrid(saved: android.graphics.Bitmap, grid: Triple<Int, Int, Int>, modifier: Modifier) {
    val (cols, rows, cell) = grid
    val dots = remember(saved) {
        IntArray(cols * rows) { saved.getPixel(it % cols * cell + cell / 2, it / cols * cell + cell / 2) }
    }
    Canvas(modifier) {
        val gap = (size.width / cols / (if (cell == 24) 24 else 16)).roundToInt().coerceAtLeast(1)
        for (y in 0 until rows) for (x in 0 until cols) {
            val color = dots[y * cols + x]
            if (color ushr 24 == 0) continue
            val left = (x * size.width / cols).roundToInt()
            val top = (y * size.height / rows).roundToInt()
            val right = ((x + 1) * size.width / cols).roundToInt() - gap
            val bottom = ((y + 1) * size.height / rows).roundToInt() - gap
            drawRect(Color(color), Offset(left.toFloat(), top.toFloat()),
                Size((right - left).coerceAtLeast(1).toFloat(), (bottom - top).coerceAtLeast(1).toFloat()))
        }
    }
}

@Composable
private fun V1Screen(device: TamaDevice, frame: ScreenFrame?, side: Dp, onIcon: ((Int, Int) -> Unit)?, onButton: ((Int, Boolean) -> Unit)?, thumbnail: Boolean) {
    val slots = IconProfiles.v1(device.modelID)
    val count = IconProfiles.tappableLights(device.modelID)
    // The player's own art (Screen Style), if any.
    val artVersion by com.fluorescente.tomomix.core.CustomArt.version.collectAsState()
    val bg = remember(device.modelID, artVersion) { com.fluorescente.tomomix.core.CustomArt.background(device.modelID)?.asImageBitmap() }
    val custom = remember(device.modelID, artVersion) { com.fluorescente.tomomix.core.CustomArt.icons(device.modelID)?.map { it.asImageBitmap() } }
    // TalkBack: what the icons say (the pixels themselves can't be read
    // yet); the A/B/C buttons below do the rest.
    val calling = (frame?.icons?.getOrNull(7) ?: 0) > 0
    LaunchedEffect(calling) { if (calling) com.fluorescente.tomomix.core.A11y.announce(tr(R.string.a11y_p1_calling)) }
    val lit = slots.filter { it.label != "attention" && it.button == null && (frame?.icons?.getOrNull(it.light) ?: 0) > 0 }
    val summary = listOfNotNull(
        if (lit.isEmpty()) tr(R.string.a11y_p1_no_icon) else tr(R.string.a11y_p1_selected, lit.joinToString(", ") { it.displayLabel }),
        if (calling) tr(R.string.a11y_p1_calling) else null,
    ).joinToString(". ")
    Box(Modifier.size(side).background(Brush.verticalGradient(V1_BG))) {
        if (bg != null) Image(bg, null, Modifier.size(side), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        DotGrid(frame, if (thumbnail) Family.V1 else null, Modifier.size(side, side / 2).offset(y = side / 4).semantics {
            contentDescription = tr(R.string.a11y_p1_screen); stateDescription = summary
        })
        slots.forEachIndexed { i, slot ->
            val art = custom?.getOrNull(i)
            if (slot.button != null) {
                val lit = (frame?.lamps ?: 0) and slot.lamp != 0
                LampButton(lit, slot, side, onButton, art)
            } else {
                val lit = (frame?.icons?.getOrNull(slot.light) ?: 0) > 0
                val tappable = onIcon != null && count != null && IconProfiles.isTappable(slot.light, device.modelID)
                IconAt(slot.icon, slot.displayLabel, side * slot.x, side * slot.y, side * 0.12f, if (lit) 1f else 0.35f,
                    if (tappable) ({ onIcon(slot.light, count) }) else null, art, selected = lit)
            }
        }
    }
}

@Composable
private fun LampButton(lit: Boolean, slot: IconSlot, side: Dp, onButton: ((Int, Boolean) -> Unit)?, art: androidx.compose.ui.graphics.ImageBitmap? = null) {
    val s = side * 0.193f
    Box(
        Modifier
            .offset(side * slot.x - s / 2, side * slot.y - s / 2)
            .size(s)
            .background(if (lit) Color(0xFFFFD159) else Color.White.copy(alpha = 0.35f), CircleShape)
            .border(1.dp, ONCOLOR.copy(alpha = 0.3f), CircleShape)
            .semantics { contentDescription = slot.displayLabel }
            .pointerInput(onButton) {
                val b = slot.button ?: return@pointerInput
                awaitEachGesture {
                    // Consumed, so the shell's tap sensor (Angel, Morino,
                    // Umino) doesn't also take the press as a tap on the shell.
                    awaitFirstDown().consume(); onButton?.invoke(b, true)
                    waitForUpOrCancellation()?.consume(); onButton?.invoke(b, false)
                }
            },
    ) {
        // A custom slot is 128 px with a 96 px safe area: drawn larger so its art matches.
        if (art != null) Image(art, null, Modifier.size(s * 0.62f * 128 / 96).offset(s * 0.19f - s * 0.62f / 6, s * 0.19f - s * 0.62f / 6))
        else Image(painterResource(slot.icon), null, colorFilter = ColorFilter.tint(ONCOLOR),
            modifier = Modifier.size(s * 0.62f).offset(s * 0.19f, s * 0.19f))
    }
}

@Composable
private fun IconAt(res: Int, label: String, x: Dp, y: Dp, s: Dp, alpha: Float, onTap: (() -> Unit)?, art: androidx.compose.ui.graphics.ImageBitmap? = null, selected: Boolean = false, ink: Color = ONCOLOR) {
    val hit = s * 1.5f
    Box(
        Modifier
            .offset(x - hit / 2, y - hit / 2)
            .size(hit)
            .semantics {
                contentDescription = label
                if (selected) this.selected = true
                if (onTap != null) role = androidx.compose.ui.semantics.Role.Button
            }
            .then(if (onTap != null) Modifier.clickable(remember { MutableInteractionSource() }, null, onClick = onTap) else Modifier),
    ) {
        if (art != null) {
            val a = s * 128 / 96
            Image(art, null, Modifier.size(a).offset((hit - a) / 2, (hit - a) / 2).alpha(alpha))
        } else Image(painterResource(res), null, colorFilter = ColorFilter.tint(ink),
            modifier = Modifier.size(s).offset((hit - s) / 2, (hit - s) / 2).alpha(alpha))
    }
}

@Composable
private fun RingScreen(
    frame: ScreenFrame?, side: Dp, aspect: Float, look: RingLook, menuCount: Int,
    onIcon: ((Int, Int) -> Unit)?, skip: Set<Int> = emptySet(),
    thumbnail: Boolean = false,
) {
    BoxWithConstraints(Modifier.size(side).background(Brush.verticalGradient(look.paper))) {
        val gw = side * look.gridWidth
        val gh = gw / aspect
        val band = (side - gh) / 2
        val iconSize = band * 0.6f
        DotGrid(frame, if (!thumbnail) null else if (look.levels) Family.T7 else Family.V3, Modifier.size(gw, gh).offset((side - gw) / 2, band))
        look.icons.forEachIndexed { i, res ->
            val col = i % 5
            val x = side * (0.1f + col * 0.2f)
            val y = if (i < 5) band / 2 else side - band / 2
            val v = frame?.icons?.getOrNull(i) ?: 0
            val alpha = ringIconAlpha(v, look.levels)
            val tappable = onIcon != null && i < menuCount && i !in skip
            IconAt(res, tr(R.string.icon_x, i + 1), x, y, iconSize, alpha, if (tappable) ({ onIcon(i, menuCount) }) else null, ink = look.ink)
        }
    }
}

@Suppress("unused") private val keepFill = Modifier.fillMaxSize()
