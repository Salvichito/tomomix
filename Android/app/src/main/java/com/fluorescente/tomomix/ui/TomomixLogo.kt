package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.core.tr
import android.content.Context
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fluorescente.tomomix.BuildConfig
import com.fluorescente.tomomix.R
import java.lang.ref.WeakReference
import kotlin.math.cos
import kotlin.math.abs
import kotlin.math.sin


/**
 * Salvador's Tomomix wordmark above every screen, in embossed silver
 * plastic with an iridescent sheen that follows the phone's tilt (like the
 * Apple Card in Wallet). Port of iOS ShellLogo (TomomixLogo.swift). On
 * Android 13+ the finish is the same shader as iOS, in AGSL; older
 * versions get a silver gradient that still slides with the tilt.
 */
@Composable
fun ShellLogo(
    rowWidth: Dp = ButtonPadSize.regular.width(),
    modifier: Modifier = Modifier,
    /** Force the dark finish on a screen that is always dark (Welcome). */
    forceDark: Boolean = false,
    /** A fixed style instead of the setting (the Logo picker's previews). */
    styleOverride: String? = null,
) {
    // Optically aligned: the word's body is 80% of the button row and is
    // centered over it; the T's arm overhangs left (see LogoArt).
    val width = LogoArt.width(rowWidth.value).dp
    val height = LogoArt.height(rowWidth.value).dp
    val dark = forceDark || isAppDark()
    // Whoever places the logo leaves it out for No Logo; where it always
    // shows (Welcome), No Logo falls back to the default finish.
    val style = (styleOverride ?: LogoStyle.current).let { if (it == LogoStyle.HIDDEN) LogoStyle.HOLO_SPARKLY else it }
    val art = painterResource(R.drawable.tomomix_logo)
    Box(
        modifier
            .offset(x = LogoArt.shift(rowWidth.value).dp)
            .padding(bottom = 4.dp)
            .size(width, height)
            .semantics { contentDescription = "Tomomix"; role = Role.Image },
    ) {
        if (style == LogoStyle.CLASSIC) {
            // Classic never runs the shader or the motion sensor.
            ClassicFace(art, dark)
        } else {
            val tilt = rememberLogoTilt()
            if (LogoArt.STICKER_EDGE && !dark) StickerEdge(art)
            // No cast shadows: the finish alone (glowing outline, foil, glitter).
            if (Build.VERSION.SDK_INT >= 33) ShaderFace(art, tilt, dark, style) else GradientFace(art, tilt, dark)
        }
    }
}

/**
 * The sticker edge (LogoArt.STICKER_EDGE, iOS ShellLogo.stickerEdge): the
 * logo's shape spread outward by stamping it around a small circle, then
 * multiplied onto the shell behind, so it deepens the shell's own colour.
 */
@Composable
private fun BoxScope.StickerEdge(art: Painter) {
    val tint = ColorFilter.tint(LogoArt.STICKER_EDGE_TINT)
    Box(
        Modifier.matchParentSize()
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                blendMode = BlendMode.Multiply
            }
            .drawBehind {
                val r = LogoArt.STICKER_EDGE_WIDTH.dp.toPx()
                for (i in 0 until 12) {
                    val a = i * Math.PI / 6
                    translate((cos(a) * r).toFloat(), (sin(a) * r).toFloat()) {
                        with(art) { draw(size, colorFilter = tint) }
                    }
                }
            },
    )
}

/** The finish from the shared shader (iOS TomomixLogoFinish.metal). */
@RequiresApi(33)
@Composable
private fun BoxScope.ShaderFace(art: Painter, tilt: State<Offset>, dark: Boolean, style: String) {
    // AGSL is only compiled when the app runs; if a device rejects it,
    // fall back to the gradient finish instead of crashing.
    val shader = remember { runCatching { RuntimeShader(FINISH_AGSL) }.getOrNull() }
    if (shader == null) { GradientFace(art, tilt, dark); return }
    Image(
        art, null,
        Modifier.matchParentSize().graphicsLayer {
            val t = tilt.value
            shader.setFloatUniform("box", 0f, 0f, size.width, size.height)
            shader.setFloatUniform("tilt", t.x, t.y)
            shader.setFloatUniform("edge", 0.7.dp.toPx())
            shader.setFloatUniform("flakeSize", 2.2.dp.toPx())
            shader.setFloatUniform("dark", if (dark) 1f else 0f)
            shader.setFloatUniform("glitter", LogoStyle.glitter(style))
            shader.setFloatUniform("colorful", LogoStyle.colorful(style))
            renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
        },
        colorFilter = ColorFilter.tint(Color.White),
    )
}

/**
 * Classic (iOS ClassicLogo/FrostedLogo): the frosted moulded look the
 * title had before the holo finish, on the logo art. Static: no shader,
 * no sensor. Android has no Liquid Glass, so it's the frosted look on
 * every version.
 */
@Composable
private fun BoxScope.ClassicFace(art: Painter, dark: Boolean) {
    Image(
        art, null,
        Modifier.matchParentSize().graphicsLayer { translationY = 2.dp.toPx() },
        colorFilter = ColorFilter.tint(Color.Black.copy(alpha = if (dark) 0.35f else 0.22f)),
    )
    val stops = if (dark) listOf(Color.White.copy(alpha = 0.5f), Color.White.copy(alpha = 0.22f))
        else listOf(Color.White.copy(alpha = 0.95f), Color.White.copy(alpha = 0.55f))
    Image(
        art, null,
        Modifier.matchParentSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(stops), blendMode = BlendMode.SrcIn)
            },
        colorFilter = ColorFilter.tint(Color.White),
    )
}

/** Android 12 and older: no runtime shaders, so a pearly silver gradient that slides with the tilt. */
@Composable
private fun BoxScope.GradientFace(art: Painter, tilt: State<Offset>, dark: Boolean) {
    val shade = if (dark) 0.86f else 1f
    val stops = remember(dark) {
        listOf(0xFFF4F4F7, 0xFFE6DCE8, 0xFFC5C7CF, 0xFFD6E3E8, 0xFFF1F1F4, 0xFFC9C9D2).map {
            val c = Color(it)
            Color(c.red * shade, c.green * shade, c.blue * shade)
        }
    }
    Image(
        art, null,
        Modifier.matchParentSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val t = tilt.value
                val shift = size.width * (t.x * 0.35f + t.y * 0.15f)
                drawRect(
                    Brush.linearGradient(stops, Offset(shift - size.width * 0.2f, 0f), Offset(shift + size.width * 1.2f, size.height)),
                    blendMode = BlendMode.SrcIn,
                )
            },
        colorFilter = ColorFilter.tint(Color.White),
    )
}

/**
 * How far the phone is tilted from the way it's held (iOS LogoTilt): x
 * left/right, y toward/away (down positive), each -1..1. Runs only while a
 * logo is on screen and the app is resumed, and not at all when animations
 * are turned off (Settings > Accessibility > Remove animations).
 */
@Composable
private fun rememberLogoTilt(): State<Offset> {
    val ctx = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val still = remember { mutableStateOf(Offset.Zero) }
    val reduceMotion = remember {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    DisposableEffect(lifecycle, reduceMotion) {
        if (reduceMotion) return@DisposableEffect onDispose {}
        var held = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (!held) { LogoTilt.acquire(ctx, view); held = true }
                Lifecycle.Event.ON_PAUSE -> if (held) { LogoTilt.release(); held = false }
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (held) LogoTilt.release()
        }
    }
    return if (reduceMotion) still else LogoTilt.value
}

/** One gravity listener shared by every logo on screen. */
private object LogoTilt : SensorEventListener {
    val value = mutableStateOf(Offset.Zero)

    private var users = 0
    private var sensors: SensorManager? = null
    private var view = WeakReference<View>(null)
    private val main = Handler(Looper.getMainLooper())
    private var idleStart = 0L
    private var smoothed: FloatArray? = null
    private val rest = FloatArray(2)
    private var samples = 0
    private var rotation = Surface.ROTATION_0

    /** The emulator has no tilt, so Debug builds there drift the sheen on their own. */
    private val idle = BuildConfig.DEBUG && (Build.FINGERPRINT.startsWith("generic") ||
        Build.HARDWARE.contains("ranchu") || Build.PRODUCT.contains("sdk"))

    private val drift = object : Runnable {
        override fun run() {
            val t = (SystemClock.uptimeMillis() - idleStart) / 1000.0
            value.value = Offset((sin(t * 0.55) * 0.7).toFloat(), (sin(t * 0.37 + 1) * 0.35).toFloat())
            main.postDelayed(this, 33)
        }
    }

    fun acquire(ctx: Context, v: View) {
        if (users++ > 0) return
        view = WeakReference(v)
        val sm = ctx.applicationContext.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (idle || sensor == null) {
            idleStart = SystemClock.uptimeMillis()
            main.post(drift)
        } else {
            sensors = sm
            smoothed = null
            samples = 0
            sm.registerListener(this, sensor, 16_666, main)
        }
    }

    fun release() {
        if (--users > 0) return
        users = 0
        sensors?.unregisterListener(this)
        sensors = null
        main.removeCallbacks(drift)
        value.value = Offset.Zero
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (samples++ % 60 == 0) rotation = view.get()?.display?.rotation ?: Surface.ROTATION_0
        // Android reports the push against gravity; flip it to match iOS
        // (x right, y toward the top of the phone, in g).
        val gx = -e.values[0] / SensorManager.GRAVITY_EARTH
        val gy = -e.values[1] / SensorManager.GRAVITY_EARTH
        // Into the screen's own axes (x right, y up).
        val (sx, sy) = when (rotation) {
            Surface.ROTATION_90 -> -gy to gx
            Surface.ROTATION_270 -> gy to -gx
            Surface.ROTATION_180 -> -gx to -gy
            else -> gx to gy
        }
        val last = smoothed
        if (last == null) {
            smoothed = floatArrayOf(sx, sy)
            rest[0] = sx; rest[1] = sy
            return
        }
        last[0] += (sx - last[0]) * 0.25f
        last[1] += (sy - last[1]) * 0.25f
        // Rest follows the hand over a couple of seconds.
        rest[0] += (last[0] - rest[0]) / 150f
        rest[1] += (last[1] - rest[1]) / 150f
        val next = Offset(
            ((last[0] - rest[0]) / 0.25f).coerceIn(-1f, 1f),
            (-(last[1] - rest[1]) / 0.25f).coerceIn(-1f, 1f),
        )
        // Battery (iOS LogoTilt.minStep): every change redraws the shader,
        // and the sensor reports 60 times a second even on a desk. A step
        // under MIN_STEP (about 0.05° of tilt) can't be seen, so skip it.
        val now = value.value
        if (abs(next.x - now.x) >= MIN_STEP || abs(next.y - now.y) >= MIN_STEP) value.value = next
    }

    /** Smallest tilt change worth a redraw (1 ≈ 15°). Same as iOS. */
    private const val MIN_STEP = 0.003f

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}

/**
 * Optical alignment of the logo (Salvador; same numbers as iOS ShellLogo):
 * the word's main body, from the T's stem to the X's right edge, is 80%
 * as wide as the three-button row and centered over it, and the T's long arm
 * overhangs to the left. Centering the whole art made the word look
 * shifted right. In art units: viewBox x 40..1720, 488 tall. Functions
 * take the button row's width in any unit and answer in the same unit.
 */
/**
 * The logo's finish, Settings > Display > Logo (iOS LogoStyle, same
 * words). The finishes are free for everyone, No Logo is Premium; Holo is
 * the default and Classic is the cheapest (no shader, no motion sensor).
 */
object LogoStyle {
    const val HOLO_SPARKLY = "holoSparkly"
    const val HOLO = "holo"
    const val SILVER_SPARKLY = "silverSparkly"
    const val SILVER = "silver"
    const val CLASSIC = "classic"
    /** No logo on the play screens (Premium). Framed pictures and videos keep a small one (CaptureFrame). */
    const val HIDDEN = "hidden"
    val ids = listOf(HOLO_SPARKLY, HOLO, SILVER_SPARKLY, SILVER, CLASSIC, HIDDEN)
    val labels = listOf(tr(R.string.holo_sparkly), tr(R.string.holo), tr(R.string.silver_sparkly), tr(R.string.silver), tr(R.string.classic), tr(R.string.no_logo))
    fun label(id: String) = labels[ids.indexOf(id).coerceAtLeast(0)]

    /** What actually shows: No Logo without Premium is the default finish (the pick stays stored, like a locked theme). */
    var current: String
        get() = com.fluorescente.tomomix.data.Settings.logoStyle
            .takeIf { it in ids && (it != HIDDEN || Premium.isPremium) } ?: HOLO_SPARKLY
        set(v) { com.fluorescente.tomomix.data.Settings.logoStyle = v }

    /** Shader switches (FINISH_AGSL). */
    fun glitter(style: String) = if (style == HOLO_SPARKLY || style == SILVER_SPARKLY) 1f else 0f
    fun colorful(style: String) = if (style == HOLO_SPARKLY || style == HOLO) 1f else 0f
}

internal object LogoArt {
    /**
     * Sticker edge (experiment, 2026-12-07; iOS ShellLogo.stickerEdge): a
     * thin rim outside the letters that deepens the shell colour behind it
     * (multiply with a near-neutral tint, so it takes the shell's own hue), so the pale logo never melts into a
     * pale shell. Set to false to remove it.
     */
    const val STICKER_EDGE = false
    const val STICKER_EDGE_WIDTH = 0.7f
    val STICKER_EDGE_TINT = Color(0.9f, 0.9f, 0.91f)
    private const val BODY_LEFT = 222.7f
    private const val BODY_RIGHT = 1714.15f
    private fun scale(row: Float) = row * 0.8f / (BODY_RIGHT - BODY_LEFT)
    fun width(row: Float) = 1680f * scale(row)
    fun height(row: Float) = 488f * scale(row)
    /** Horizontal shift (negative = left) so the body, not the whole art, is centered. */
    fun shift(row: Float) = -((BODY_LEFT + BODY_RIGHT) / 2f - 880f) * scale(row)
}

/** The glitter-sticker finish, line for line the same as iOS TomomixLogoFinish.metal. */
internal const val FINISH_AGSL = """
uniform shader content;
uniform float4 box;
uniform float2 tilt;
uniform float edge;
uniform float dark;
uniform float flakeSize;
uniform float glitter;
uniform float colorful;

float logoAlpha(float2 p) { return content.eval(p).a; }
float clamp01(float x) { return clamp(x, 0.0, 1.0); }
float flakeHash(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

// Apple's card shows soft pastel light, not a hard rainbow: a gentle
// pink, peach, mint, sky, lilac ramp (repeats every 1.0 of x).
float3 holoPastel(float x) {
    return float3(0.86, 0.84, 0.90) + float3(0.14, 0.13, 0.10) * cos(6.28318 * (x * 0.9 + float3(0.0, 0.3, 0.62)));
}

// A glitter flake's colour for light of wavelength `nm`: the pastel ramp
// across the visible band. Outside it (ultraviolet or infrared) nothing
// shows, so the flake stays silver.
float3 holoSpectrum(float nm) {
    float x = (nm - 400.0) / 300.0;
    float seen = smoothstep(0.0, 0.15, x) * (1.0 - smoothstep(0.85, 1.0, x));
    return holoPastel(x) * seen;
}

// Holographic foil is a diffraction grating: microscopic parallel grooves
// (spacing `d`, in nm, running at angle `phi`) that split white light into
// a rainbow. The colour you see is the wavelength that leaves toward your
// eye: d * |sin(in) - sin(out)| along the grooves' normal, for the first
// order. `k` is that sine
// difference in the surface plane (light minus view).
float3 holoGrating(float2 k, float phi, float d) {
    float s = abs(dot(k, float2(cos(phi), sin(phi))));
    return holoSpectrum(d * s);
}

half4 main(float2 pos) {
    float a = logoAlpha(pos);
    if (a < 0.003) return half4(0);

    // The outline: how much of a small ring around this pixel lies outside
    // the logo (0 deep inside, rising at the edge), and which way out is.
    float outside = 0.0;
    float2 dir = float2(0);
    for (int i = 0; i < 8; i++) {
        float ang = float(i) * 0.785398;
        float2 d = float2(cos(ang), sin(ang));
        float o = 1.0 - logoAlpha(pos + d * edge);
        outside += o;
        dir += d * o;
    }
    outside /= 8.0;
    float rim = smoothstep(0.04, 0.3, outside);
    float2 en = length(dir) > 0.001 ? normalize(dir) : float2(0);
    float2 uv = (pos - box.xy) / max(box.zw, float2(1));

    // Light from the upper left, swinging with the tilt.
    float3 L = normalize(float3(-0.45 + tilt.x * 0.9, -0.75 + tilt.y * 0.9, 0.9));

    // Forward/back tilt moves the phone's gravity less than side to
    // side, so it counts more.
    float2 tv = float2(tilt.x, tilt.y * 1.4);
    // Where the light comes from, in the surface plane, minus where the
    // eye is: barely off-axis at rest (so the foil looks silver), sweeping
    // out as the phone tilts. The eye sees each part of the logo from a
    // slightly different angle, so the colours also drift across it.
    float2 k = float2(0.15, -0.2) + tv * 0.75 - (uv - 0.5) * float2(0.12, 0.06);

    // The foil. Real holo stickers (Salvador's Pleaser video) show one or
    // two soft colours at a time, not the whole rainbow: the foil is
    // nearly flat, so the whole logo shifts colour together as it tilts,
    // with only a gentle drift (about a quarter of the pastel ramp) from
    // one end of the word to the other, slightly curved so it isn't a
    // straight band.
    float drift = uv.x * 0.8 + uv.y * 0.3 + 0.12 * sin(uv.x * 2.3 + uv.y * 1.7);
    float hx = 0.15 + dot(tv, float2(0.55, 0.4)) + 0.25 * drift;
    float3 spec = holoPastel(hx);
    // A faint pearl sheen stays even at rest, so the logo never melts into a
    // pale shell; tilting brings in more colour, mostly toward silver-white.
    float amount = 0.45 + 0.55 * smoothstep(0.2, 0.6, length(k));
    float3 silver = mix(float3(0.90, 0.90, 0.93), float3(0.98, 0.98, 0.99), 1.0 - uv.y);
    // Logo styles (ShellLogo): `colorful` 0 is plain silver (Silver), 1 the
    // pastel foil; `glitter` 0 skips the glitter entirely (Pearl).
    float3 col3 = mix(silver, spec, 0.65 * amount * colorful);

    // Glitter: two layers of tiny flakes (fine and denser, then bigger),
    // each a little grating of its own at a random angle and spacing, and
    // tipped a little, so each flashes its own pastel at its own angle, and
    // a few catch the light outright in a white sparkle. Placed at random
    // in small cells (some empty), so no grid shows.
    if (glitter > 0.5) {
        for (int n = 0; n < 2; n++) {
            float size = n == 0 ? flakeSize * 0.75 : flakeSize * 1.3;
            float keep = n == 0 ? 0.05 : 0.3;
            float2 home = floor(pos / size);
            float2 cell = home + float(n) * 31.7;
            float r1 = flakeHash(cell), r2 = flakeHash(cell + 17.3), r3 = flakeHash(cell + 41.7);
            float r4 = flakeHash(cell + 73.1), r5 = flakeHash(cell + 5.9);
            float2 c = (home + 0.5 + (float2(r4, r5) - 0.5) * 0.7) * size;
            float rad = mix(0.34, 0.48, r3) * size;
            float flake = (1.0 - smoothstep(rad * 0.55, rad, length(pos - c))) * step(keep, r1);
            float2 kk = k + (float2(r1, r2) - 0.5) * 0.12;
            float3 fspec = holoGrating(kk, r3 * 6.28318, mix(900.0, 2000.0, r4));
            float famt = max(fspec.r, max(fspec.g, fspec.b));
            float3 fn = normalize(float3((r1 - 0.5) * 2.0, (r2 - 0.5) * 2.0, 1.0));
            float3 Lg = normalize(float3(-0.3 + tv.x * 1.8, -0.5 + tv.y * 1.8, 0.9));
            float glint = smoothstep(0.93, 0.985, dot(fn, normalize(Lg + float3(0, 0, 1))));
            // Each grain flashes in the foil's own colour family (a little
            // either side of it), so the glitter adds sparkle, not more hues.
            float3 fcol = mix(float3(0.97), holoPastel(hx + (r3 - 0.5) * 0.2), colorful);
            float3 lit = mix(col3 * (0.97 + 0.06 * r5), fcol, famt * (n == 0 ? 0.8 : 1.0)) * 1.06 + glint * 1.6;
            col3 = mix(col3, lit, flake);
        }
    }

    // The outline's sheen: white light along the edges, strongest where
    // the edge faces the light and where a soft band sweeps past.
    float face = clamp01(dot(en, -normalize(L.xy)) * 0.5 + 0.5);
    float sw = uv.x * 0.85 + uv.y * 0.4 - (0.35 + tv.x * 0.8 + tv.y * 0.6);
    float sweep = exp(-sw * sw * 9.0);
    float glow = rim * (0.15 + 0.85 * max(pow(face, 4.0), sweep));
    col3 = mix(col3, float3(1.0), glow);
    // A short, crisp emboss: within the thin outline only, the edges
    // turned away from the light dip slightly, so the letters read as
    // raised without any cast shadow (the lit edges already glow above).
    float away = clamp(dot(en, normalize(L.xy)), 0.0, 1.0);
    col3 *= 1.0 - 0.13 * smoothstep(0.12, 0.3, outside) * away * away;
    col3 *= mix(1.0, 0.92, dark);
    return half4(half3(col3 * a), half(a));
}
"""
