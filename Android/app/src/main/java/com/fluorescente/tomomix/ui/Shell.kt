package com.fluorescente.tomomix.ui

import androidx.compose.ui.graphics.toArgb
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fluorescente.tomomix.data.AppTheme
import com.fluorescente.tomomix.data.Settings
import kotlin.math.max

/** One screen size for every Tama (iOS ScreenSize.side), plus its rim. */
object ScreenSize {
    val side = 300.dp
    val bezel = 10.dp
    const val cornerRatio = 0.08f
}

/**
 * The per-Tama backdrop (iOS ThemeBackground / BlurredLCDBackground).
 * [deviceId] is whose picture to show for Your Photo.
 */
@Composable
fun ThemeBackdrop(theme: AppTheme, ambient: Bitmap?, modifier: Modifier = Modifier, deviceId: String? = null) {
    val dark = isAppDark()
    if (theme == AppTheme.AMBIENT) {
        AmbientBackdrop(ambient, dark, modifier)
        return
    }
    if (theme == AppTheme.PHOTO) {
        PhotoBackdrop(deviceId, dark, modifier)
        return
    }
    val stops = (if (dark) theme.dark else theme.light) ?: return
    val top = Color(0xFF000000 or stops.first)
    val bottom = Color(0xFF000000 or stops.second)
    Canvas(modifier.fillMaxSize()) {
        val long = max(size.width, size.height)
        drawRect(Brush.verticalGradient(listOf(top, bottom)))
        val c = Offset(size.width * 0.35f, size.height * 0.05f)
        drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = if (dark) 0.10f else 0.45f), Color.Transparent), c, long * 0.6f))
        drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = if (dark) 0.06f else 0.30f), Color.Transparent), c, long * 0.45f))
        drawRect(Brush.radialGradient(
            0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = if (dark) 0.30f else 0.10f),
            center = Offset(size.width * 0.5f, size.height * 0.4f), radius = long * 0.85f,
        ))
    }
}

/**
 * Your Photo: the picture filling the page, with a light wash so the logo,
 * name and buttons on top stay readable (iOS ThemeBackground). Before a
 * picture is picked, a soft grey placeholder.
 */
@Composable
fun PhotoBackdrop(deviceId: String?, dark: Boolean, modifier: Modifier = Modifier) {
    val version by com.fluorescente.tomomix.core.ThemePhotos.version.collectAsState()
    val photo = remember(deviceId, version) { deviceId?.let { com.fluorescente.tomomix.core.ThemePhotos.image(it)?.asImageBitmap() } }
    Box(modifier.fillMaxSize()) {
        if (photo != null) {
            androidx.compose.foundation.Image(photo, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(if (dark) Color.Black.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.12f)))
        } else {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                if (dark) listOf(Color(0xFF2C2A35), Color(0xFF17161C)) else listOf(Color(0xFFE9E6F2), Color(0xFFC9C4D8)))))
        }
    }
}

/**
 * Tomomix's own sky, edge to edge, behind its page (iOS TomoAmbientSky):
 * toned down for dark mode and lifted for light mode. With no [model], the
 * plain starry night of the welcome screen.
 */
@Composable
fun TomoSkyBackdrop(model: com.fluorescente.tomomix.tomomix.TomomixController?, tint: Boolean = true, modifier: Modifier = Modifier) {
    val renderer = remember { com.fluorescente.tomomix.tomomix.TomoSceneRenderer() }
    val dark = isAppDark()
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis(), model) {
        while (true) {
            if (model?.paused != true) value = System.currentTimeMillis()
            kotlinx.coroutines.delay(66)
        }
    }
    Canvas(modifier.fillMaxSize()) {
        drawIntoCanvas { renderer.backdrop(it.nativeCanvas, size.width, size.height, model, now) }
        if (tint) {
            if (dark) drawRect(Color.Black.copy(alpha = 0.45f))
            else drawRect(Color.White.copy(alpha = 0.5f), blendMode = androidx.compose.ui.graphics.BlendMode.Screen)
        }
    }
}

/**
 * The screen itself, hugely blurred, filling the background. Blurring by
 * shrinking to a handful of pixels and stretching back with filtering looks
 * the same as a real blur, costs nothing, and works on every Android version.
 */
@Composable
private fun AmbientBackdrop(frame: Bitmap?, dark: Boolean, modifier: Modifier) {
    val small = remember(frame?.generationId, frame) {
        frame?.let {
            val crop = (it.width / 1.7f).toInt().coerceAtLeast(1)
            val off = (it.width - crop) / 2
            val cut = Bitmap.createBitmap(it, off, off, crop, crop)
            Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(cut, 12, 12, true), 6, 6, true).asImageBitmap()
        }
    }
    Canvas(modifier.fillMaxSize()) {
        drawRect(if (dark) Color(0xFF15121C) else Color(0xFFF6F1FF))
        if (small != null) {
            val side = max(size.width, size.height)
            drawImage(small, srcOffset = IntOffset.Zero, srcSize = IntSize(small.width, small.height),
                dstOffset = IntOffset(((size.width - side) / 2).toInt(), ((size.height - side) / 2).toInt()),
                dstSize = IntSize(side.toInt(), side.toInt()), filterQuality = FilterQuality.High)
            if (!dark) drawRect(Color.White.copy(alpha = 0.5f), blendMode = androidx.compose.ui.graphics.BlendMode.Screen)
            else drawRect(Color.Black.copy(alpha = 0.25f))
        }
    }
}

/** The glass rim around every screen (iOS GlassScreenFrame). */
@Composable
fun GlassRim(side: Dp, glow: (() -> Color?)? = null, glowStrength: Float = 1f, height: Dp = side, content: @Composable () -> Unit) {
    val corner = side * ScreenSize.cornerRatio
    val outer = RoundedCornerShape(corner + ScreenSize.bezel)
    val inner = RoundedCornerShape(corner)
    val dark = isAppDark()
    Box(
        Modifier
            .drawBehind {
                val glow = glow?.invoke()
                if (glow != null) {
                    drawRoundRect(
                        Brush.radialGradient(listOf(glow.copy(alpha = 0.55f * glowStrength), glow.copy(alpha = 0.25f * glowStrength), Color.Transparent),
                            center = Offset(size.width / 2, size.height / 2), radius = size.width * 0.65f),
                        topLeft = Offset(-size.width * 0.15f, -size.height * 0.15f),
                        size = Size(size.width * 1.3f, size.height * 1.3f),
                    )
                }
            }
            .shadow(8.dp, outer, ambientColor = Color.Black.copy(alpha = 0.2f), spotColor = Color.Black.copy(alpha = 0.2f))
            .clip(outer)
            .background(
                Brush.verticalGradient(
                    if (dark) listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.06f))
                    else listOf(Color.White.copy(alpha = 0.62f), Color.White.copy(alpha = 0.34f)),
                ),
            )
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.7f), Color.White.copy(alpha = 0.12f))), outer)
            .padding(ScreenSize.bezel),
    ) {
        Box(Modifier.size(side, height).clip(inner)) {
            content()
            // Sunk in: a soft shadow from the bezel's top lip, and a crisp seam.
            Canvas(Modifier.fillMaxSize()) {
                drawRoundRect(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.30f), Color.Black.copy(alpha = 0.05f))),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx()),
                )
            }
            Box(Modifier.fillMaxSize().border(0.75.dp, Color.Black.copy(alpha = 0.18f), inner))
        }
    }
}

/**
 * The page dots' colors: the theme's own text color, faded, so they are dark
 * in light mode and light in dark mode by themselves (iOS pageDotCurrent /
 * pageDotOther). The device name uses the other-pages color so they match.
 */
@Composable
fun pageDotColor(current: Boolean): Color =
    MaterialTheme.colorScheme.onSurface.copy(alpha = if (current) 0.75f else 0.22f)

/** The device's name under the screen, flat, in the other-pages dot color (iOS DeviceNameLabel). */
@Composable
fun DeviceName(title: String) {
    Text(title, style = tomoStyle(17f).copy(fontWeight = FontWeight.Black), maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = pageDotColor(current = false), textAlign = TextAlign.Center)
}

/** The [PetStats][com.fluorescente.tomomix.core.PetStats] to show under the name, or null: the switch is off, an egg, a toy with no pet. */
@Composable
fun rememberPetStats(c: com.fluorescente.tomomix.core.PageController): com.fluorescente.tomomix.core.PetStats? {
    if (!Settings.showPetStats) return null
    val id = c.device.id
    var stats by remember(id) { mutableStateOf(com.fluorescente.tomomix.core.PetStats.latest(id, c.petStats())) }
    androidx.compose.runtime.LaunchedEffect(c) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            stats = com.fluorescente.tomomix.core.PetStats.latest(id, c.petStats())
        }
    }
    return stats
}

/** Under the name: hunger, happiness (Digimon: strength) and care mistakes, small and faint (iOS PetStatsLine). */
@Composable
fun PetStatsLine(stats: com.fluorescente.tomomix.core.PetStats, digimon: Boolean) {
    val percent = remember { java.text.NumberFormat.getPercentInstance() }
    val parts = listOfNotNull(
        Triple(androidx.compose.material.icons.Icons.Rounded.Restaurant, tr(R.string.hunger), percent.format(stats.hunger / 100.0)),
        if (digimon) Triple(androidx.compose.material.icons.Icons.Rounded.FitnessCenter, tr(R.string.pet_stats_strength), percent.format(stats.happiness / 100.0))
        else Triple(androidx.compose.material.icons.Icons.Rounded.Favorite, tr(R.string.happiness), percent.format(stats.happiness / 100.0)),
        stats.mistakes?.let { Triple(androidx.compose.material.icons.Icons.Rounded.Warning, tr(R.string.pet_stats_mistakes), it.toString()) },
    )
    val spoken = parts.joinToString(", ") { "${it.second} ${it.third}" }
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 2.dp).clearAndSetSemantics { contentDescription = spoken }) {
        parts.forEachIndexed { i, (icon, _, value) ->
            if (i > 0) Spacer(Modifier.width(3.dp)) // 13 dp between the values, as iOS
            androidx.compose.material3.Icon(icon, null, Modifier.size(11.dp), tint = color)
            Text(value, style = tomoStyle(12f).copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), maxLines = 1, color = color)
        }
    }
}

/** Whose Button Colors the ButtonPads below use (each device keeps its own); none is plain glass. */
val LocalButtonColorDevice = androidx.compose.runtime.staticCompositionLocalOf<String?> { null }

/**
 * Three round, unlabeled buttons standing in for the toy's A/B/C. Reports
 * finger down and finger up separately (the core needs real holds), with a
 * light haptic tick on press.
 */
@Composable
fun ButtonPad(
    enabled: Boolean,
    onPress: (Int) -> Unit,
    onRelease: (Int) -> Unit,
    buttons: List<Int> = listOf(0, 1, 2),
    labels: List<String> = listOf("A", "B", "C"),
    icons: List<androidx.compose.ui.graphics.vector.ImageVector> = emptyList(),
    disabledButtons: Set<Int> = emptySet(),
    size: ButtonPadSize = ButtonPadSize.regular,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(size.spacing), verticalAlignment = Alignment.CenterVertically) {
        buttons.forEachIndexed { i, b ->
            // The universal three-button convention: A cycles, B confirms, C goes back.
            val hint = when (labels.getOrElse(i) { "" }) {
                "A" -> tr(R.string.a11y_button_a_hint); "B" -> tr(R.string.a11y_button_b_hint); "C" -> tr(R.string.a11y_button_c_hint); else -> null
            }
            RoundButton(enabled && b !in disabledButtons, labels.getOrElse(i) { "" }, size.button, { onPress(b) }, { onRelease(b) }, hint, icons.getOrNull(i),
                // Premium, like themes: a lapsed pick stays stored and shows as glass.
                LocalButtonColorDevice.current?.takeIf { Premium.isPremium }?.let { Settings.buttonArgb(it, b) }?.let { Color(it) },
                LocalButtonColorDevice.current?.let { Settings.buttonGloss(it) } ?: com.fluorescente.tomomix.data.ButtonGloss.SOFT)
        }
    }
}

/** ButtonPad's button size and gap: regular everywhere, compact on near-square screens. */
data class ButtonPadSize(val button: Dp, val spacing: Dp) {
    /** Width of three buttons in a row. */
    fun width(): Dp = button * 3 + spacing * 2
    companion object {
        val regular = ButtonPadSize(64.dp, 28.dp)
        val compact = ButtonPadSize(54.dp, 16.dp)
        /** Small split-screen windows. Still above the 44 dp minimum touch size. */
        val mini = ButtonPadSize(46.dp, 12.dp)
        fun width(): Dp = regular.width()
    }
}

@Composable
private fun RoundButton(enabled: Boolean, label: String, diameter: Dp, onPress: () -> Unit, onRelease: () -> Unit, hint: String? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, tint: Color? = null, gloss: com.fluorescente.tomomix.data.ButtonGloss = com.fluorescente.tomomix.data.ButtonGloss.SOFT) {
    var pressed by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    // The Toy cap sinks into its own hole, so the disc itself stays put and
    // needs no shadow under it.
    val toy = tint != null && gloss == com.fluorescente.tomomix.data.ButtonGloss.TOY
    val scale by animateFloatAsState(if (pressed && !toy) 0.88f else 1f, spring(dampingRatio = 0.5f, stiffness = 900f), label = "press")
    val dark = isAppDark()
    Box(
        Modifier
            .size(diameter)
            .scale(scale)
            .drawBehind {
                if (toy) return@drawBehind
                // Soft contact shadow under the disc.
                drawCircle(
                    Brush.radialGradient(listOf(Color.Black.copy(alpha = if (pressed) 0.10f else 0.18f), Color.Transparent),
                        center = Offset(size.width / 2, size.height / 2 + 4.dp.toPx()), radius = size.width * 0.62f),
                    radius = size.width * 0.62f, center = Offset(size.width / 2, size.height / 2 + 4.dp.toPx()),
                )
            }
            .buttonDisc(tint, dark, pressed, gloss)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            // TalkBack: one labeled button that presses and releases once per
            // double-tap (its synthesized touch can't be relied on for that).
            .semantics {
                contentDescription = tr(R.string.button_x, label)
                role = androidx.compose.ui.semantics.Role.Button
                if (!enabled) disabled()
                onClick(label = hint) { if (enabled) { onPress(); onRelease() }; enabled }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    // Consumed, so a press never also counts as a tap on the
                    // shell's sensor around it (Angel, Morino, Umino), as on iOS.
                    awaitFirstDown(requireUnconsumed = false).consume()
                    pressed = true
                    if (Settings.haptics) haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                    com.fluorescente.tomomix.core.Friends.touched()
                    onPress()
                    try {
                        waitForUpOrCancellation()?.consume()
                    } finally {
                        pressed = false
                        onRelease()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) androidx.compose.material3.Icon(icon, null,
            tint = if (dark) Color.White else Color.Black.copy(alpha = 0.78f), modifier = Modifier.size(diameter * 0.4f))
    }
}

/**
 * One A/B/C disc's face: frosted white, or filled with its Button Colors
 * pick (Settings > Display). Shared by the play screen and the picker.
 */
fun Modifier.buttonDisc(tint: Color?, dark: Boolean, pressed: Boolean = false,
    gloss: com.fluorescente.tomomix.data.ButtonGloss = com.fluorescente.tomomix.data.ButtonGloss.SOFT): Modifier = if (tint != null && gloss == com.fluorescente.tomomix.data.ButtonGloss.TOY) drawBehind {
    drawIntoCanvas {
        val r = size.minDimension / 2
        drawToyCap(it.nativeCanvas, size.width / 2, size.height / 2, r, tint.toArgb(), pressed)
    }
} else this
    // A colored cap sits up off the backdrop: a soft glow of its own color
    // under it (lower and tighter while pressed).
    .then(if (tint == null) Modifier else Modifier.drawBehind {
        val r = size.minDimension / 2
        val c = Offset(size.width / 2, size.height / 2 + r * (if (pressed) 0.06f else 0.18f))
        val glow = r * (if (pressed) 1.08f else 1.25f)
        drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = 0.50f), tint.copy(alpha = 0.18f), Color.Transparent), c, glow), glow, c)
    })
    .clip(CircleShape)
    .background(
        Brush.verticalGradient(
            when {
                tint != null -> listOf(tint.copy(alpha = 0.95f), tint.copy(alpha = 0.78f))
                dark -> listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.10f))
                else -> listOf(Color.White.copy(alpha = 0.92f), Color.White.copy(alpha = 0.55f))
            },
        ),
    )
    .then(if (tint == null) Modifier else Modifier.buttonDome(pressed))
    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.9f), Color.Black.copy(alpha = 0.06f))), CircleShape)

/**
 * The Toy look (iOS ButtonToyCap, same numbers): a molded plastic cap
 * sitting in a snug dark hole, after a photo of real toy buttons: soft
 * shade from above, light gathered on the lower edge and two small glints
 * near the bottom. Pressed, the cap sinks while the hole stays put. Shared
 * by the play screen, the picker and framed captures.
 */
internal fun drawToyCap(c: android.graphics.Canvas, cx: Float, cy: Float, r: Float, argb: Int, pressed: Boolean = false) {
    if (r <= 0f) return
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    fun black(a: Float) = (a * 255).toInt() shl 24
    fun white(a: Float) = black(a) or 0xFFFFFF
    fun disc(y: Float, radius: Float, shader: android.graphics.Shader) {
        paint.shader = shader
        c.drawCircle(0f, y, radius, paint)
    }
    val clamp = android.graphics.Shader.TileMode.CLAMP
    fun radial(y: Float, radius: Float, colors: IntArray, stops: FloatArray) = android.graphics.RadialGradient(0f, y, radius, colors, stops, clamp)
    fun vertical(colors: IntArray, stops: FloatArray) = android.graphics.LinearGradient(0f, -r, 0f, r, colors, stops, clamp)

    // A near-white cap is toned down a little, or its glints wouldn't show.
    val red = argb shr 16 and 0xFF; val green = argb shr 8 and 0xFF; val blue = argb and 0xFF
    val face = if (minOf(red, green, blue) > 227)
        android.graphics.Color.rgb((red * 0.911f).toInt(), (green * 0.927f).toInt(), (blue * 0.931f).toInt())
    else argb or (0xFF shl 24)
    val isDark = 0.299f * red + 0.587f * green + 0.114f * blue < 64f

    c.save()
    c.translate(cx, cy)
    // The hole: a faint shadow and a dark seam, heavier at the top.
    disc(r * 0.05f, r * 1.10f, radial(r * 0.05f, r * 1.10f, intArrayOf(black(0.22f), black(0.16f), black(0f)), floatArrayOf(0f, 0.9f, 1f)))
    disc(-r * 0.024f, r * 1.035f, vertical(intArrayOf(black(0.72f), black(0.50f), black(0.16f)), floatArrayOf(0f, 0.55f, 1f)))
    if (pressed) c.scale(0.95f, 0.95f)
    paint.shader = null
    paint.color = face
    c.drawCircle(0f, 0f, r, paint)
    paint.color = android.graphics.Color.BLACK
    // Soft shade from above, deeper when pushed in.
    disc(0f, r, vertical(
        if (pressed) intArrayOf(black(0.24f), black(0.10f), black(0.06f), black(0.05f)) else intArrayOf(black(0.13f), black(0.03f), black(0f), black(0f)),
        floatArrayOf(0f, 0.32f, 0.55f, 1f)))
    // Light gathered on the lower edge.
    disc(0f, r, radial(-r * 0.10f, r * 1.12f,
        intArrayOf(white(0f), white(0f), white(if (pressed) 0.12f else if (isDark) 0.20f else 0.38f)), floatArrayOf(0f, 0.72f, 1f)))
    // The edge rolling away.
    disc(0f, r, radial(0f, r, intArrayOf(black(0f), black(0f), black(0.20f)), floatArrayOf(0f, 0.9f, 1f)))
    // Two small reflections near the edge, degrees clockwise from the right.
    fun glint(degrees: Float, length: Float, strength: Float) {
        c.save()
        c.rotate(degrees)
        c.translate(r * 0.76f, 0f)
        c.scale(0.42f, 1f)
        disc(0f, r * length, radial(0f, r * length, intArrayOf(white(strength), white(strength * 0.75f), white(0f)), floatArrayOf(0f, 0.3f, 1f)))
        c.restore()
    }
    glint(155.8f, 0.25f, if (pressed) 0.45f else 0.95f)
    glint(28.6f, 0.22f, if (pressed) 0.35f else 0.80f)
    c.restore()
}

/**
 * The Soft look: what makes a colored button read as a rounded, pressable
 * cap rather than a flat disc (iOS ButtonDome): light from the top left,
 * the edge turning away into shade and a lit top rim. Pressed, the shading
 * flips so the cap looks pushed in. No glossy highlight on the upper half:
 * Salvador found it ugly (2026-12-27).
 */
internal fun Modifier.buttonDome(pressed: Boolean): Modifier = drawWithContent {
    drawContent()
    val r = size.minDimension / 2
    val w = size.width; val h = size.height
    // Shade toward the edge.
    val lit = if (pressed) Offset(w * 0.55f, h * 0.62f) else Offset(w * 0.40f, h * 0.32f)
    drawCircle(Brush.radialGradient(
        0f to Color.White.copy(alpha = if (pressed) 0f else 0.10f), 0.45f to Color.Transparent,
        1f to Color.Black.copy(alpha = if (pressed) 0.14f else 0.26f), center = lit, radius = r * 1.56f), r, Offset(w / 2, h / 2))
    // Lit top rim, shaded bottom rim (reversed when pressed).
    val stroke = maxOf(1.dp.toPx(), r * 0.06f)
    drawCircle(Brush.verticalGradient(
        if (pressed) listOf(Color.Black.copy(alpha = 0.22f), Color.White.copy(alpha = 0.35f))
        else listOf(Color.White.copy(alpha = 0.70f), Color.Transparent, Color.Black.copy(alpha = 0.22f))),
        r - stroke / 2, Offset(w / 2, h / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
}

/** Draws a bitmap pixel-sharp (or smooth) into the whole box. */
@Composable
fun PixelImage(bitmap: ImageBitmap?, sharp: Boolean, modifier: Modifier = Modifier, seq: Int = 0) {
    Canvas(modifier) {
        @Suppress("UNUSED_EXPRESSION") seq
        if (bitmap != null) drawImage(bitmap, dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = if (sharp) FilterQuality.None else FilterQuality.Low)
    }
}

/** "Paused" square, shared by every page. */
@Composable
fun PausedBadge() {
    Box(
        Modifier.size(96.dp).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.material3.Icon(
                androidx.compose.material.icons.Icons.Rounded.PauseCircle, null, tint = Color.White,
                modifier = Modifier.size(36.dp),
            )
            Text(tr(R.string.paused), style = tomoStyle(13f), color = Color.White)
        }
    }
}

@Composable
fun LoadingBadge(text: String = tr(R.string.catching_up), percent: Int? = null) {
    Box(
        Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.material3.CircularWavyProgressIndicator(
                modifier = Modifier.size(28.dp), color = Color.White, trackColor = Color.White.copy(alpha = 0.2f),
            )
            Text(text, style = MaterialTheme.typography.labelSmall, color = Color.White, modifier = Modifier.padding(top = 6.dp))
            if (percent != null) Text("$percent%", style = MaterialTheme.typography.labelSmall, color = Color.White)
        }
    }
}

@Composable
fun FastForwardChip(modifier: Modifier = Modifier) {
    Box(modifier.padding(6.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape).padding(horizontal = 7.dp, vertical = 4.dp)) {
        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.FastForward, tr(R.string.fast_forwarding),
            tint = Color.White, modifier = Modifier.size(12.dp))
    }
}

@Suppress("unused")
private fun nativeDraw(scope: androidx.compose.ui.graphics.drawscope.DrawScope, body: (android.graphics.Canvas) -> Unit) =
    scope.drawIntoCanvas { body(it.nativeCanvas) }

@Suppress("unused") private val keepBoxWithConstraints: @Composable () -> Unit = { BoxWithConstraints { } }
