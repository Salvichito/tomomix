package com.fluorescente.tomomix.tomomix

import com.fluorescente.tomomix.core.tr
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Shared birth-scene numbers (iOS TomoBirthScene statics). */
object TomoBirth {
    const val fallStart = 3.5
    const val partingJoyStart = 1.2
    const val partingJoyEnd = 3.6
    const val partingGone = 6.0
    val hover = 0.5 to 0.17
    val landing = 0.5 to 367.0 / 596
    /** The tilt up to the sky (fractions of skyPanSeconds): the yard's sky has
     *  turned to night by panFadeEnd; the view starts rising at panTiltStart,
     *  slowly, so the two overlap without a jolt. */
    const val panFadeEnd = 0.35
    const val panTiltStart = 0.2
    /** It bursts (and all goes white) this long before it's born. */
    const val burstSeconds = 0.9
    /** The whole seconds the pulsing star's countdown shows with [left] seconds to go: 15, 14, … 1, reaching 0 just as it bursts (null from then). */
    fun countdown(left: Double): Int? =
        if (left <= burstSeconds) null else max(1, ceil(left - burstSeconds).toInt())
    /** 0…1 eased in and out (smootherstep), clamped. */
    fun smooth(x: Double): Double { val t = min(1.0, max(0.0, x)); return t * t * t * (t * (t * 6 - 15) + 10) }

    data class Star(val point: Pair<Double, Double>, val leftward: Boolean, val angle: Double)

    fun shootingStar(t: Double): Star? {
        val period = 3.2; val flight = 1.6
        val n = floor(t / period).toLong()
        val e = t - n * period
        if (e >= flight) return null
        val rng = TomoRandom(n.toULong() * 0x9E3779B97F4A7C15uL + 17uL)
        val leftward = rng.unit() < 0.5
        val y0 = 0.3 + rng.unit() * 0.22
        val lift = 0.14 + rng.unit() * 0.06
        val p = e / flight
        val q = if (p < 0.5) 4 * p * p * p else 1 - (-2 * p + 2).pow(3) / 2
        val x = -0.1 + 1.2 * q
        val y = y0 - lift * 4 * q * (1 - q) + 0.08 * q
        val angle = atan2(-lift * 4 * (1 - 2 * q) + 0.08, 1.2)
        return Star((if (leftward) 1 - x else x) to y, leftward, angle)
    }

    fun caughtStar(px: Double, py: Double, t: Double): Pair<Double, Double>? {
        for (lag in listOf(0.0, 0.12, 0.24, 0.36)) {
            val s = shootingStar(t - lag) ?: continue
            if (hypot(px - s.point.first, py - s.point.second) < 0.14) return shootingStar(t)?.point ?: s.point
        }
        return null
    }
}

private fun shuffle(n: Long): ULong {
    var z = n.toULong() + 0x9E3779B97F4A7C15uL
    z = (z xor (z shr 30)) * 0xBF58476D1CE4E5B9uL
    z = (z xor (z shr 27)) * 0x94D049BB133111EBuL
    return z xor (z shr 31)
}

private class Look(
    var character: TomoCharacter, var pose: TomoPose = TomoPose.idle, var frame: Int = 1,
    var mirrored: Boolean = false, var x: Float = 0f, var y: Float = 0f, var scale: Float = 1f, var opacity: Float = 1f,
)

data class Wander(val x: Float, val depth: Int, val jump: Int /* 0 none, 1 up, 2 landed */, val heading: Int)

/** Where a grumpy step puts it, as a distance across the stage of width [w] (like [wander]). */
fun grumpyX(step: Int, w: Float): Float = step * 0.06f * w

fun wander(t: Double, slow: Boolean, jumpChance: Double): Wander {
    val beat = if (slow) 1.0 else 0.5
    val stepsPerLeg = 8; val reach = 4; val stepSize = 0.06f
    val beats = floor(t / beat).toLong()
    val leg = Math.floorDiv(beats, stepsPerLeg.toLong())
    val into = (beats - leg * stepsPerLeg).toInt()
    val from = (shuffle(leg - 1) % (2u * reach.toUInt() + 1u).toULong()).toInt() - reach
    val to = (shuffle(leg) % (2u * reach.toUInt() + 1u).toULong()).toInt() - reach
    val distance = to - from
    val moved = min(abs(distance), into) * (if (distance < 0) -1 else 1)
    val x = (from + moved) * stepSize
    fun depthSpot(n: Long) = (shuffle(n * 31 + 5) % 5uL).toInt() - 2
    val fromDepth = depthSpot(leg - 1)
    val depthDistance = depthSpot(leg) - fromDepth
    val depth = fromDepth + min(abs(depthDistance), into) * (if (depthDistance < 0) -1 else 1)
    val travel = max(abs(distance), abs(depthDistance))
    val heading = if (into < abs(distance)) (if (distance < 0) -1 else 1) else 0
    val wait = stepsPerLeg - travel
    if (jumpChance <= 0 || wait < 2) return Wander(x, depth, 0, heading)
    val roll = shuffle(leg * 7919 + 1)
    if ((roll % 1000uL).toDouble() / 1000 >= jumpChance) return Wander(x, depth, 0, heading)
    val start = travel + ((roll / 1000uL) % (wait - 1).toULong()).toInt()
    return when (into - start) { 0 -> Wander(x, depth, 1, heading); 1 -> Wander(x, depth, 2, heading); else -> Wander(x, depth, 0, heading) }
}

/**
 * Draws Tomomix's whole screen (port of TomoScene + TomoStage + TomoRoom +
 * the birth and ending scenes) onto an Android canvas, [side] px square.
 */
class TomoSceneRenderer {
    private val font: Typeface by lazy {
        val base = ResourcesCompat.getFont(TomomixApp.instance, R.font.nunito) ?: Typeface.DEFAULT
        Typeface.create(base, 800, false)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sceneryCache = LinkedHashMap<String, Bitmap>()

    private data class NightStar(val x: Float, val y: Float, val r: Float, val color: Int, val period: Double, val phase: Double)
    private val night: Triple<Int, Float, List<NightStar>> by lazy {
        val o = JSONObject(TomomixApp.instance.assets.open("tomo-starrynight.json").bufferedReader().readText())
        val rng = TomoRandom(7u)
        val stars = o.getJSONArray("stars").let { a ->
            (0 until a.length()).map { i ->
                val s = a.getJSONObject(i)
                NightStar(s.getDouble("x").toFloat(), s.getDouble("y").toFloat(), s.getDouble("r").toFloat(),
                    android.graphics.Color.parseColor(s.getString("color")), 5 + rng.unit() * 6, rng.unit() * 2 * PI)
            }
        }
        Triple(android.graphics.Color.parseColor(o.getString("background")), o.getDouble("size").toFloat(), stars)
    }

    companion object {
        const val FEET = 415f / 596
        const val CENTER = 306f / 596
        const val STAGE_W = 0.8f
        const val STAGE_H = 0.64f
        /** How many versions each of the meadow's flowers has besides the one as drawn. */
        private const val FLOWER_VERSIONS = 6

        /** The paper plant's shadow: how soft, and how far it falls (fractions of the screen, as in scenery()). */
        const val PLANT_SOFT = 0.045f
        const val PLANT_DROP = 0.02f
        const val BASELINE = 442f / 512
        const val INK = 0xFF1D173C.toInt()

        val blanketEdge = mapOf(
            TomoCharacter.baby to 169f, TomoCharacter.childGood to 159f, TomoCharacter.childBad to 141f,
            TomoCharacter.teenExcellent to 315f, TomoCharacter.teenGood to 351f, TomoCharacter.teenBad to 393f,
            TomoCharacter.adult1A to 612f, TomoCharacter.adult1B to 494f, TomoCharacter.adult1C to 486f, TomoCharacter.adult1D to 372f,
            TomoCharacter.adult2A to 465f, TomoCharacter.adult2B to 390f, TomoCharacter.adult2C to 528f, TomoCharacter.adult2D to 468f,
            TomoCharacter.adult3A to 492f, TomoCharacter.adult3B to 560f, TomoCharacter.adult3C to 304f, TomoCharacter.adult3D to 392f,
        )
        val markNudges = mapOf(
            TomoCharacter.adult1A to (-10f to 10f), TomoCharacter.adult1C to (0f to 10f), TomoCharacter.adult2C to (-20f to 0f),
            TomoCharacter.adult2D to (0f to 10f), TomoCharacter.adult3D to (-20f to 0f),
        )
        val bubbleNudges = mapOf(TomoCharacter.adult1A to (-10f to 10f))

        fun timeOfDay(at: Long, lightsOn: Boolean): String {
            if (!lightsOn) return "night"
            val h = com.fluorescente.tomomix.data.GlobalClock.tomomixCalendar().apply { timeInMillis = at }.get(Calendar.HOUR_OF_DAY)
            return when (h) { in 6..9 -> "morning"; in 10..16 -> "day"; in 17..19 -> "evening"; else -> "night" }
        }

        fun skyColors(time: String): IntArray = when (time) {
            "morning" -> intArrayOf(rgb(1.0, 0.85, 0.66), rgb(0.75, 0.88, 0.97))
            "day" -> intArrayOf(rgb(0.55, 0.80, 0.97), rgb(0.78, 0.91, 0.99))
            "evening" -> intArrayOf(rgb(0.98, 0.62, 0.48), rgb(0.55, 0.42, 0.70))
            else -> intArrayOf(rgb(0.08, 0.11, 0.27), rgb(0.18, 0.20, 0.42))
        }

        private fun rgb(r: Double, g: Double, b: Double) =
            android.graphics.Color.rgb((r * 255).roundToInt(), (g * 255).roundToInt(), (b * 255).roundToInt())

        /** Where the pet stands, for taps (iOS TomoScene.petFrame). */
        fun petHit(brain: TomoBrain, t: Double, side: Float, x: Float, y: Float, grumpyStep: Int = 0): Boolean =
            petCenterX(brain, t, side, grumpyStep).let { cx ->
                val size = side * STAGE_H * 0.86f
                val walk = if (brain.sick || (brain.misbehaving && !brain.asleep)) Wander(0f, 0, 0, 0)
                    else wander(t * (if (brain.isOld) 0.7 else 1.0), false, 0.0)
                val feet = side * FEET + walk.depth * size * 0.035f
                val body = size * brain.character.placeholderScale + size * 0.12f
                x in (cx - body * 0.6f)..(cx + body * 0.6f) && y in (feet - body)..(feet + size * 0.06f)
            }

        /** Roughly where the middle of its body is across the screen, for taps:
         *  sick it stands in the middle, misbehaving where it has stomped off to. */
        fun petCenterX(brain: TomoBrain, t: Double, side: Float, grumpyStep: Int = 0): Float {
            val x = when {
                brain.sick -> 0f
                brain.misbehaving && !brain.asleep -> grumpyStep * 0.06f
                else -> wander(t * (if (brain.isOld) 0.7 else 1.0), false, 0.0).x
            }
            return side * CENTER + x * side * STAGE_W
        }

        /** A tapped pile: squashes, then is flicked up and off the nearer side of the screen. */
        const val FLING_DURATION = 0.7

        /**
         * Where each poop's body sits, as fractions of the whole game screen
         * (from the mockup, made exactly symmetric about the middle), in the
         * order they appear, right to left (iOS PoopPile.spots).
         */
        val poopSpots = listOf(0.5f + 0.404f to 0.731f, 0.5f + 0.2296f to 0.806f, 0.5f - 0.2296f to 0.806f, 0.5f - 0.404f to 0.731f)

        /** The middle of the poop's body on spot i, in points of the whole game screen (its side). */
        fun bodyCenter(i: Int, big: Boolean, screen: Float): Pair<Float, Float> {
            val s = poopSpots[i % poopSpots.size]
            val side = screen * STAGE_H * 0.52f
            return (s.first * screen) to (s.second * screen - side * (if (big) 0.18f else 0.23f))
        }

        /** The pile a tap at (x, y) lands on, if any: the nearest one within reach of its body (iOS PoopPile.pile). */
        fun poopHit(piles: List<Int>, screen: Float, x: Float, y: Float): Int? {
            val side = screen * STAGE_H * 0.52f
            var best: Int? = null
            var bestD = Float.MAX_VALUE
            for ((i, n) in piles.withIndex()) {
                if (n <= 0) continue
                val b = bodyCenter(i, n > 1, screen)
                val d = hypot(x - b.first, y - b.second)
                if (d <= side * (if (n > 1) 0.34f else 0.28f) && d < bestD) { best = i; bestD = d }
            }
            return best
        }
    }

    // ---------------------------------------------------------------- entry

    fun draw(c: Canvas, side: Float, m: TomomixController, nowMs: Long, paper: Boolean = true) {
        val now = m.frozenAt ?: nowMs
        val brain = m.brain
        val moment = m.activeMoment(now)
        when (brain.phase) {
            TomoBrain.Phase.star -> birthScene(c, side, m, now, if (moment?.isBirthIntro == true) moment else null, paper)
            TomoBrain.Phase.departed -> endingScene(c, side, m, now, moment?.progress(now))
            TomoBrain.Phase.alive -> {
                room(c, side, m.simTime(now), m.outdoors, paper, plantDown = brain.misbehaving, nowMs = nowMs,
                    flowersLeft = brain.careMistakes, flowersRight = brain.disciplineMistakes)
                stage(c, side, m, brain, moment, now, paper)
                if (!brain.lightsOn && !m.outdoors) {
                    fill.color = INK; fill.alpha = ((if (brain.asleep) 0.7f else 0.55f) * 255).roundToInt()
                    c.drawRect(0f, 0f, side, side, fill)
                }
                val wo = moment?.whiteout(now) ?: 0.0
                if (wo > 0) { fill.color = -0x1; fill.alpha = (wo * 255).roundToInt(); c.drawRect(0f, 0f, side, side, fill) }
                // Captions and hints: on the floor in front of the tomomix, just
                // above the bottom icons, so they never cover it. Not while a
                // panel is up: both at once can't be read.
                // (With Retro Screen on, the screen draws them on top instead, sharp.)
                if (!retro) wordsLayer(c, side, m, nowMs)
            }
        }
    }

    /**
     * The sky alone, filling [w]×[h] (iOS TomoSky): behind the whole gallery
     * page while Tomomix is on screen, and the welcome screen's starry night
     * when [m] is null. Night for the birth, the ending, and while a star is
     * awaited; the light switch doesn't change the time of day outside.
     */
    fun backdrop(c: Canvas, w: Float, h: Float, m: TomomixController?, nowMs: Long) {
        if (m == null) { nightSky(c, w, h, nowMs); return }
        val now = m.frozenAt ?: nowMs
        val lit = m.brain.phase == TomoBrain.Phase.alive && !m.waitingForStar
        if (lit) sky(c, max(w, h), m.simTime(now), w, h) else nightSky(c, w, h, now)
    }

    // ---------------------------------------------------------------- room

    /** [nightFade]: how far the sky behind has faded to the starry night (0…1),
     *  the dusk before the view tilts up for a new star. */
    private fun room(c: Canvas, side: Float, simNow: Long, outdoors: Boolean, paper: Boolean, nightFade: Double = 0.0,
                     plantDown: Boolean = false, nowMs: Long = 0L, flowersLeft: Int = 0, flowersRight: Int = 0) {
        sky(c, side, simNow, side, side)
        if (nightFade > 0) {
            c.saveLayerAlpha(0f, 0f, side, side, (nightFade * 255).roundToInt())
            nightSky(c, side, side, System.currentTimeMillis())
            c.restore()
        }
        val name = if (outdoors) "tomo-outdoors" else "tomo-room"
        val art = if (outdoors) scenery(name, side.roundToInt(), paper, flowersLeft, flowersRight) else scenery(name, side.roundToInt(), paper)
        c.drawBitmap(art, 0f, 0f, null)
        if (paper) plant(c, name, side.roundToInt(), plantDown, nowMs)
    }

    /** The bottom-left corner of the plant's pot in its 596-point drawing: what it tips over on (iOS TomoPaperScenery.potCorner). */
    private val potCorner = 469.5f / 596f to 373f / 596f
    private var plantWasDown = false
    private var plantChangedAt = 0L
    /** The paper plant and its soft shadow, drawn apart from the rest of the room so it can tip over. */
    private var plantArt: Triple<String, Bitmap, Bitmap>? = null

    /** Takes over the screen's plant, standing, falling or down, so a picture shows it the same way. */
    fun matchPlant(live: TomoSceneRenderer) { plantWasDown = live.plantWasDown; plantChangedAt = live.plantChangedAt }

    /**
     * The room's plant (Paper Cut, where it's its own layer). A misbehaving
     * tomomix knocks it over onto its side; it stands back up once it behaves.
     */
    private fun plant(c: Canvas, name: String, side: Int, down: Boolean, nowMs: Long) {
        val key = "$name|$side"
        val art = plantArt?.takeIf { it.first == key } ?: run {
            val item = TomoArt.item("$name-plant") ?: return
            val bmp = TomoArt.raster(item, side, side) ?: return
            val shadow = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val alpha = bmp.extractAlpha()
            Canvas(shadow).drawBitmap(alpha, 0f, 0f, Paint().apply {
                color = (0x59 shl 24) or (TomoArt.shadowColor and 0xFFFFFF)
                maskFilter = BlurMaskFilter(side * PLANT_SOFT, BlurMaskFilter.Blur.NORMAL)
            })
            alpha.recycle()
            Triple(key, bmp, shadow).also { plantArt = it }
        }
        if (down != plantWasDown) { plantWasDown = down; plantChangedAt = nowMs }
        // Falls in 0.4 s (speeding up), gets back up in 0.5 s (slowing down).
        val e = (nowMs - plantChangedAt) / 1000.0
        val angle = if (down) { val q = min(1.0, e / 0.4); -90.0 * q * q }
            else { val q = min(1.0, e / 0.5); -90.0 * (1 - q) * (1 - q) }
        val px = side * potCorner.first; val py = side * potCorner.second
        val drop = side * PLANT_DROP
        val tip = if (angle != 0.0) leafTip(side.toFloat()) else null
        c.save(); c.translate(drop * 0.4f, drop); c.rotate(angle.toFloat(), px, py)
        tip?.let { c.clipPath(it) }
        c.drawBitmap(art.third, 0f, 0f, null); c.restore()
        c.save(); c.rotate(angle.toFloat(), px, py)
        tip?.let { c.clipPath(it) }
        c.drawBitmap(art.second, 0f, 0f, null); c.restore()
    }

    /**
     * The plant's right leaf runs off the edge of its 596-point drawing, which
     * shows as a flat cut once it tips over: this rounds that end off (the
     * whole drawing, minus the cut strip, plus half an ellipse, even-odd;
     * iOS PlantLeafTip).
     */
    private fun leafTip(side: Float): android.graphics.Path {
        val s = side / 596f
        val k = 0.5523f
        return android.graphics.Path().apply {
            fillType = android.graphics.Path.FillType.EVEN_ODD
            addRect(0f, 0f, side, side, android.graphics.Path.Direction.CW)
            addRect(576 * s, 200 * s, 616 * s, 290 * s, android.graphics.Path.Direction.CW)
            moveTo(576 * s, 216 * s)
            cubicTo((576 + 20 * k) * s, 216 * s, 596 * s, (245.5f - 29.5f * k) * s, 596 * s, 245.5f * s)
            cubicTo(596 * s, (245.5f + 29.5f * k) * s, (576 + 20 * k) * s, 275 * s, 576 * s, 275 * s)
            close()
        }
    }

    private fun sky(c: Canvas, side: Float, simNow: Long, w: Float, h: Float) {
        val time = timeOfDay(simNow, true)
        if (time == "night") { nightSky(c, w, h, System.currentTimeMillis()); return }
        val colors = skyColors(time)
        if (retro) {
            // Retro Screen: flat bands, so nothing dithers when blown up.
            val bands = 16
            fill.alpha = 255
            for (i in 0 until bands) {
                val f = i / (bands - 1f)
                fill.color = android.graphics.Color.rgb(
                    mixC(colors[0] shr 16, colors[1] shr 16, f), mixC(colors[0] shr 8, colors[1] shr 8, f), mixC(colors[0], colors[1], f))
                c.drawRect(0f, h * i / bands, w, h * (i + 1) / bands + 1, fill)
            }
            return
        }
        fill.shader = LinearGradient(0f, 0f, 0f, h, colors[0], colors[1], Shader.TileMode.CLAMP)
        fill.alpha = 255
        c.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

    private fun mixC(a: Int, b: Int, f: Float) = ((a and 255) + ((b and 255) - (a and 255)) * f).roundToInt()

    /** Retro Screen is on: flat colours instead of smooth gradients. */
    var retro = false

    /** The paper scenery layers, composited once per size.
     *  [flowersLeft], [flowersRight]: which version of the meadow's flowers to draw (0 = as drawn). */
    private fun scenery(name: String, side: Int, paper: Boolean, flowersLeft: Int = 0, flowersRight: Int = 0): Bitmap {
        val left = flowersLeft.coerceIn(0, FLOWER_VERSIONS); val right = flowersRight.coerceIn(0, FLOWER_VERSIONS)
        val key = "$name|$side|$paper|$left|$right"
        sceneryCache[key]?.let { return it }
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        val layered = TomoArt.item("$name-hill") != null || TomoArt.item("$name-plant") != null
        if ((paper || left > 0 || right > 0) && layered) {
            val layers = listOf("base" to (0f to 0f), "hill" to (0.05f to 0.012f), "bush-right" to (0.04f to 0.015f),
                "bush-left" to (0.04f to 0.015f), "plant" to (0.045f to 0.02f), "flowers-right" to (0.02f to 0.01f),
                "flowers-left" to (0.02f to 0.01f))
            for ((layer, sd) in layers) {
                if (layer == "plant") continue   // drawn on its own, so it can tip over (plant())
                val version = when (layer) { "flowers-left" -> left; "flowers-right" -> right; else -> 0 }
                val art = (if (version > 0) TomoArt.item("$name-$layer-$version") else null)
                    ?: TomoArt.item("$name-$layer") ?: continue
                val bmp = TomoArt.raster(art, side, side) ?: continue
                if (paper && sd.first > 0) {
                    val alpha = bmp.extractAlpha()
                    val p = Paint().apply {
                        color = (0x59 shl 24) or (TomoArt.shadowColor and 0xFFFFFF)
                        maskFilter = BlurMaskFilter(side * sd.first, BlurMaskFilter.Blur.NORMAL)
                    }
                    cv.drawBitmap(alpha, side * sd.second * 0.4f, side * sd.second, p)
                    alpha.recycle()
                }
                cv.drawBitmap(bmp, 0f, 0f, null)
                bmp.recycle()
            }
            if (!paper) cv.drawColor(0x80FFFFFF.toInt())   // Paper Cut off: the flat drawing's white veil
        } else {
            TomoArt.item(name)?.let { TomoArt.raster(it, side, side) }?.let { cv.drawBitmap(it, 0f, 0f, null); it.recycle() }
        }
        sceneryCache[key] = out
        while (sceneryCache.size > 4) sceneryCache.remove(sceneryCache.keys.first())
        return out
    }

    private fun nightSky(c: Canvas, w: Float, h: Float, nowMs: Long) {
        val (bg, size, stars) = night
        fill.shader = null; fill.color = bg; fill.alpha = 255
        c.drawRect(0f, 0f, w, h, fill)
        val t = nowMs / 1000.0
        val scale = max(w, h) / size
        val dx = (w - size * scale) / 2; val dy = (h - size * scale) / 2
        for (s in stars) {
            val glow = (sin(2 * PI * t / s.period + s.phase) + 1) / 2
            fill.color = s.color
            fill.alpha = ((0.15 + 0.85 * glow) * 255).roundToInt()
            c.drawCircle(dx + s.x * scale, dy + s.y * scale, s.r * scale, fill)
        }
    }

    // ---------------------------------------------------------------- stage

    private fun stage(c: Canvas, side: Float, m: TomomixController, brain: TomoBrain, moment: TomoMoment?, now: Long, paper: Boolean) {
        val w = side * STAGE_W
        val h = side * STAGE_H
        val size = h * 0.86f
        val bottom = side * FEET + size * (1 - BASELINE)
        c.save()
        c.translate(side * CENTER - w / 2, bottom - h)
        val game = (m.screen as? TomomixController.Screen.Game)?.g
        grumpyStep = m.grumpyStep
        val look = liveLook(brain, moment, game, now, w, size, side)
        val head = (w / 2 + look.x) to (h - size * (look.character.placeholderScale + 0.2f) + look.y)
        val edge = if (paper) size * 0.012f else 0f

        if (moment?.kind is TomoMoment.Kind.Eat) {
            val k = moment.kind
            foodProp(c, k.snack, k.bites, moment, now, w / 2 - size * 0.5f, h - size * 0.23f, size * 0.44f, edge)
        }
        if (moment?.kind is TomoMoment.Kind.Poop) poopLayer(c, m, brain, moment, now, w, h, behindOnly = true, paper = paper)

        val art = spriteName(look.character, look.pose, look.frame)
        val flip = look.mirrored != art.second
        val breath = if (look.pose == TomoPose.sleep) 1 + 0.025f * sin(now / 1000.0 * 2 * PI / 3.2).toFloat() else 1f
        val sc = look.scale * breath
        val sizeI = size.roundToInt()
        c.drawSprite(art.first?.let { TomoArt.sprite(it, sizeI, sizeI, edge) }, w / 2 + look.x, h - size / 2 + look.y,
            size, size, scaleX = sc * (if (flip) -1 else 1), scaleY = sc, pivotY = 1f, alpha = look.opacity)

        if (look.pose == TomoPose.sleep) blanket(c, look, size, w, h, edge)
        effects(c, brain, moment, game, now, head, size, w, h, side, paper)
        // The room and the grass each have their own poop.
        poopLayer(c, m, brain, moment, now, w, h, behindOnly = false, paper = paper)
        if (brain.phase == TomoBrain.Phase.alive && brain.poop(!m.outdoors) > 0) otherRoomSmell(c, brain.poop(!m.outdoors), now, w, h)
        momentOverlay(c, moment, now, w, h)
        c.restore()
    }

    /** (drawable, needs mirroring): look-right falls back to a mirrored look. */
    private fun spriteName(ch: TomoCharacter, pose: TomoPose, frame: Int): Pair<String?, Boolean> {
        if (pose == TomoPose.lookRight) {
            val own = TomoArt.imageName(ch, TomoPose.lookRight, 1)
            if (own != null && own.endsWith("look-right")) return own to false
            return TomoArt.imageName(ch, TomoPose.look, 1) to true
        }
        return TomoArt.imageName(ch, pose, frame) to false
    }

    private fun inkBox(ch: TomoCharacter): InkBox {
        val k = ch.placeholderScale
        return TomoArt.imageName(ch, TomoPose.idle, 1)?.let { TomoArt.inkBounds(it) }
            ?: InkBox(0.5f - k / 2, BASELINE - k, k, k)
    }

    private fun liveLook(brain: TomoBrain, moment: TomoMoment?, game: TomomixController.GameState?, nowMs: Long, w: Float, size: Float, side: Float): Look {
        val now = nowMs / 1000.0
        val t = now * (if (brain.isOld) 0.7 else 1.0)
        val l = Look(brain.character)
        if (brain.asleep) {
            l.pose = TomoPose.sleep
            l.y = sleepDrop(brain.character, size, side)
        } else if (brain.sick) l.pose = TomoPose.sick
        else if (brain.misbehaving) grumpy(l, t, grumpyStep, w, size)
        else if (brain.needsCare) l.pose = TomoPose.call
        else {
            l.frame = if (floor(t * 2).toLong() % 2 == 0L) 1 else 2
            if (t % 3.7 < 0.15) { l.pose = TomoPose.blink; l.frame = 1 }
        }
        if (brain.sick && !brain.asleep) {
            val period = 2.2
            val n = floor(t / period).toLong()
            val into = t - n * period
            val start = (shuffle(n * 977 + 3) % 100uL).toDouble() / 100 * 1.2
            if (into >= start && into < start + 0.36) l.x = (if (((into - start) / 0.06).toInt() % 2 == 0) 1 else -1) * size * 0.025f
        }
        if (!brain.asleep && !brain.sick && !brain.misbehaving) {
            val calm = l.pose == TomoPose.idle || l.pose == TomoPose.blink
            val chance = if (!calm) 0.0 else if (brain.happiness >= TomoRules.maxLevel) 0.6 else if (brain.happiness * 2 > TomoRules.maxLevel) 0.35 else 0.0
            val walk = wander(t, brain.sick, chance)
            l.x = walk.x * w
            l.y = walk.depth * size * 0.035f
            when (walk.jump) {
                1 -> { l.pose = TomoPose.happy; l.frame = 1; l.y -= size * 0.12f }
                2 -> { l.pose = TomoPose.happy; l.frame = 1 }
                else -> if (calm && walk.heading != 0) {
                    val step = floor(t / 0.5).toLong()
                    val glance = shuffle(step * 131 + 7) % 4uL == 0uL
                    if (!glance) { l.pose = if (walk.heading < 0) TomoPose.look else TomoPose.lookRight; l.frame = 1 }
                }
            }
        }
        if (game != null) {
            l.x = 0f; l.y = 0f; l.mirrored = false; l.frame = 1
            val bounce = (now * 4).toLong() % 2 == 0L
            if (game.intro) { l.pose = TomoPose.happy; if (bounce) l.y = -size * 0.1f; return l }
            game.cheerAt?.let { at ->
                // A round copied right: two jumps for joy (the same steps as when it's tapped), a break before the next sequence.
                l.pose = TomoPose.happy
                val e = ((nowMs - at) / 1000.0) % 0.5
                l.y = if (e < 0.1) -size * 0.08f else if (e < 0.22) -size * 0.13f else if (e < 0.34) -size * 0.06f else 0f
                return l
            }
            val step = game.step
            when {
                step is TomomixController.GameState.Step.Result && step.score == TomoRules.gameRounds -> { l.pose = TomoPose.happy; if (bounce) l.y = -size * 0.1f }
                step is TomomixController.GameState.Step.Result && step.reward > 0 -> l.pose = TomoPose.happy
                step is TomomixController.GameState.Step.Result -> l.pose = TomoPose.sad
                else -> l.pose = when (game.lit) { null -> TomoPose.idle; true -> TomoPose.lookRight; false -> TomoPose.look }
            }
            return l
        }
        val m = moment ?: return l
        val e = m.elapsed(nowMs)
        val p = m.progress(nowMs)
        if (m.kind is TomoMoment.Kind.Clean) return l
        if (m.kind == TomoMoment.Kind.Poke) {
            // Right where it stands, happy: a jump in steps (up, higher, half way, landed), while hearts float up.
            l.pose = TomoPose.happy; l.frame = 1
            l.y -= if (e < 0.1) size * 0.08f else if (e < 0.22) size * 0.13f else if (e < 0.34) size * 0.06f else 0f
            return l
        }
        l.x = 0f; l.y = 0f; l.mirrored = false; l.frame = 1
        when (val k = m.kind) {
            is TomoMoment.Kind.Eat -> if (e >= 0.4) { l.pose = TomoPose.eat; l.frame = if (((e - 0.4) / 0.25).toInt() % 2 == 0) 1 else 2 } else l.pose = TomoPose.idle
            TomoMoment.Kind.Refuse -> { l.pose = TomoPose.refuse; l.x = (sin(e * 30) * size * 0.04 * (1 - p)).toFloat() }
            TomoMoment.Kind.Happy -> { l.pose = TomoPose.happy; l.y = (-abs(sin(p * PI * 3)) * size * 0.1).toFloat() }
            TomoMoment.Kind.Sad -> l.pose = TomoPose.sad
            is TomoMoment.Kind.Medicine -> {
                val toot = TomoFrogTiming.toot
                if (e < toot) l.pose = TomoPose.sick
                else if (e < toot + 0.7) { l.pose = TomoPose.refuse; l.x = (sin(e * 30) * size * 0.02).toFloat() }
                else if (k.cured) { l.pose = TomoPose.happy; l.y = (-abs(sin((e - toot - 0.7) / 1.2 * PI * 2)) * size * 0.08).toFloat() }
                else l.pose = TomoPose.sick
            }
            is TomoMoment.Kind.Poop -> l.pose = TomoPose.idle
            TomoMoment.Kind.Scold -> when {
                e < 0.7 -> { l.pose = TomoPose.refuse; l.x = (if ((e / 0.06).toInt() % 2 == 0) 1 else -1) * size * 0.025f }
                e < 1.5 -> { l.pose = TomoPose.sad; l.x = (if ((e / 0.09).toInt() % 2 == 0) 1 else -1) * size * 0.012f }
                else -> { l.pose = TomoPose.happy; if (e < 1.85) l.y = -size * 0.1f }
            }
            is TomoMoment.Kind.Evolve -> if (p < 0.5) {
                l.character = k.from; l.pose = TomoPose.happy
                val up = min(1.0, p / 0.2)
                l.y = (-size * 0.1 * (1 - (1 - up) * (1 - up))).toFloat()
            } else { l.character = k.to; l.pose = TomoPose.happy }
            TomoMoment.Kind.Burst -> l.pose = TomoPose.happy
            TomoMoment.Kind.Confused -> l.pose = TomoPose.sad
            is TomoMoment.Kind.Huff -> {
                // Shakes its head, angry, then hops one step away.
                l.pose = TomoPose.refuse
                val from = grumpyX(k.from, w)
                if (e < 0.45) l.x = from + (if ((e / 0.06).toInt() % 2 == 0) 1 else -1) * size * 0.03f
                else {
                    val q = min(1.0, (e - 0.45) / 0.25)
                    l.x = from + (grumpyX(k.to, w) - from) * q.toFloat()
                    l.y = (-sin(q * PI) * size * 0.1).toFloat()
                }
            }
            else -> {}
        }
        return l
    }

    /**
     * Misbehaving: it stays put with its angry face and, every 3 seconds,
     * stomps twice, shakes with rage, sulks, then turns its face away (left
     * one time, right the next). No new drawings: the refuse and look ones.
     */
    private fun grumpy(l: Look, t: Double, step: Int, w: Float, size: Float) {
        l.x = grumpyX(step, w)
        l.pose = TomoPose.refuse
        val period = 3.0
        val n = floor(t / period).toLong()
        val into = t - n * period
        when {
            into < 0.5 -> if ((into / 0.125).toInt() % 2 == 0) l.y = -size * 0.05f
            into < 0.9 -> l.x += (if (((into - 0.5) / 0.06).toInt() % 2 == 0) 1 else -1) * size * 0.025f
            into < 1.9 -> {}
            else -> l.pose = if (n % 2 == 0L) TomoPose.look else TomoPose.lookRight
        }
    }

    /** Misbehaving: set before each frame from the controller (grumpy steps). */
    private var grumpyStep = 0

    private fun sleepDrop(ch: TomoCharacter, size: Float, side: Float): Float {
        val top = side * FEET - size * BASELINE + size * inkBox(ch).minY
        return max(0f, side * 0.33f - top)
    }

    private fun blanket(c: Canvas, look: Look, size: Float, w: Float, h: Float, edge: Float) {
        val art = TomoArt.item("tomo-blanket") ?: return
        val box = inkBox(look.character)
        val s = size * 1.163f
        val top = h - size + look.y + size * box.minY
        val edgeY = top + size * (blanketEdge[look.character] ?: 300f) / 1025
        val si = s.roundToInt()
        c.drawSprite(TomoArt.sprite(art, si, si, edge), w / 2 + look.x + size * (box.midX - 0.5f), edgeY - s * 185.5f / 596 + s / 2, s, s)
    }

    private fun headCorner(ch: TomoCharacter, head: Pair<Float, Float>, size: Float): Pair<Float, Float> {
        val box = inkBox(ch)
        val top = head.second - size * (0.8f - ch.placeholderScale)
        return (head.first + size * (box.maxX - 0.5f)) to (top + size * box.minY)
    }

    private fun besideHead(ch: TomoCharacter, head: Pair<Float, Float>, size: Float, side: Float): Pair<Float, Float> {
        val c = headCorner(ch, head, size)
        val n = markNudges[ch] ?: (0f to 0f)
        return (c.first + size * 0.1f + side * n.first / 596) to (c.second - size * 0.05f + side * n.second / 596)
    }

    private fun mark(c: Canvas, name: String?, at: Pair<Float, Float>, size: Float, paper: Boolean) {
        name ?: return
        val s = size * 0.4f
        c.drawSprite(TomoArt.sprite(name, s.roundToInt(), s.roundToInt(), if (paper) size * 0.008f else 0f), at.first, at.second, s, s)
    }

    private fun effects(c: Canvas, brain: TomoBrain, moment: TomoMoment?, game: TomomixController.GameState?, nowMs: Long,
                        head: Pair<Float, Float>, size: Float, w: Float, h: Float, side: Float, paper: Boolean) {
        val t = nowMs / 1000.0
        val ch = brain.character
        if (brain.asleep && moment == null) {
            val e = t % 3
            val s = size * 0.5f
            for (i in 1..3) {
                if (e >= (i - 1) * 0.6 && e < 2.4) {
                    TomoArt.item("tomo-zzz-$i")?.let {
                        c.drawSprite(TomoArt.sprite(it, s.roundToInt(), s.roundToInt(), if (paper) size * 0.008f else 0f),
                            head.first + size * 0.32f, head.second - size * 0.2f, s, s)
                    }
                }
            }
        }
        if (brain.sick) mark(c, TomoArt.item("tomo-sick-${(t / 0.22).toLong() % 3 + 1}"), besideHead(ch, head, size, side), size, paper)
        if (!brain.asleep && brain.needsCare && !brain.sick && moment == null && game == null) {
            mark(c, TomoArt.item("tomo-needy-${(t / 0.22).toLong() % 3 + 1}"), besideHead(ch, head, size, side), size, paper)
        } else if (!brain.asleep && !brain.sick && moment == null && game == null && (brain.hunger == 1 || brain.happiness == 1)) {
            thoughtBubble(c, ch, brain.hunger == 1, brain.happiness == 1, head, size, w, h, side, nowMs)
        }
        if (moment != null) momentEffects(c, moment, ch, head, size, w, side, nowMs, paper)
    }

    private fun thoughtBubble(c: Canvas, ch: TomoCharacter, meal: Boolean, snack: Boolean, head: Pair<Float, Float>, size: Float,
                              w: Float, h: Float, side: Float, nowMs: Long) {
        val art = TomoArt.item("tomo-thought") ?: return
        val s = size * 0.13f * 4
        val corner = headCorner(ch, head, size)
        val tail = (corner.first + size * 0.04f) to (corner.second + size * 0.1f)
        val n = bubbleNudges[ch] ?: (0f to 0f)
        var x = tail.first + s * (0.5f - 23f / 256) + side * n.first / 596
        var y = tail.second - s * (248f / 256 - 0.5f) + side * n.second / 596
        x = min(x, w * 1.1f - s / 2)
        y = max(y, s / 2 - h * 0.12f)
        c.drawSprite(TomoArt.sprite(art, s.roundToInt(), s.roundToInt()), x, y, s, s, alpha = 0.75f)
        val showMeal = meal && (!snack || (nowMs / 800) % 2 == 0L)
        val food = TomoArt.item(if (showMeal) "tomo-meal-1" else "tomo-snack-1") ?: return
        val d = size * 0.13f * 1.7f
        c.drawSprite(TomoArt.sprite(food, d.roundToInt(), d.roundToInt()), x - s / 2 + s * 129 / 256, y - s / 2 + s * 112 / 256, d, d)
    }

    private fun momentEffects(c: Canvas, m: TomoMoment, ch: TomoCharacter, head: Pair<Float, Float>, size: Float, w: Float, side: Float, nowMs: Long, paper: Boolean) {
        val e = m.elapsed(nowMs)
        val p = m.progress(nowMs)
        when (val k = m.kind) {
            TomoMoment.Kind.Happy, TomoMoment.Kind.Poke -> hearts(c, p, head, size)
            is TomoMoment.Kind.Medicine -> {
                frog(c, e, faceLeft(ch, head, size), w, size, paper)
                val toot = TomoFrogTiming.toot
                if (k.cured && e >= toot + 0.7 && e < toot + 2.3) sparkles(c, (e - toot - 0.7) / 1.6, ch, head, size, nowMs)
            }
            TomoMoment.Kind.Sad -> {
                fill.shader = null; fill.color = 0xFF4A90E2.toInt(); fill.alpha = 220
                c.drawOval(head.first + size * 0.16f, head.second + (p * size * 0.05f).toFloat(),
                    head.first + size * 0.2f, head.second + (p * size * 0.05f).toFloat() + size * 0.06f, fill)
            }
            TomoMoment.Kind.Confused -> {
                val frames = listOf("tomo-confused-1", "tomo-confused-2", "tomo-confused-2-1")
                mark(c, TomoArt.item(frames[((nowMs / 220) % 3).toInt()]), besideHead(ch, head, size, side), size, paper)
            }
            is TomoMoment.Kind.Evolve -> if (p >= 0.15 && p < 0.55) {
                val box = inkBox(ch)
                val top = head.second - size * (0.8f - ch.placeholderScale)
                explosion(c, (p - 0.15) / 0.4, size * 0.9f, head.first + size * (box.midX - 0.5f), top + size * box.midY)
            }
            else -> {}
        }
    }

    private fun explosion(c: Canvas, q: Double, s: Float, cx: Float, cy: Float) {
        val art = TomoArt.item("tomo-evolution") ?: return
        val sc = (0.25 + 1.6 * q).toFloat()
        c.drawSprite(TomoArt.sprite(art, s.roundToInt(), s.roundToInt()), cx, cy, s, s, scaleX = sc, scaleY = sc, rotation = (40 * q).toFloat())
    }

    private fun faceLeft(ch: TomoCharacter, head: Pair<Float, Float>, size: Float): Pair<Float, Float> {
        val box = inkBox(ch)
        val top = head.second - size * (0.8f - ch.placeholderScale)
        return (head.first + size * (box.minX - 0.5f)) to (top + size * (box.minY + box.height * 0.4f))
    }

    private fun hearts(c: Canvas, p: Double, head: Pair<Float, Float>, size: Float) {
        val art = TomoArt.item("tomo-heart") ?: return
        val s = size * 0.24f
        val sp = TomoArt.sprite(art, s.roundToInt(), s.roundToInt())
        for (i in 0 until 3) {
            val local = min(1.0, max(0.0, p * 1.4 - i * 0.2))
            if (local <= 0) continue
            c.drawSprite(sp, head.first + (i - 1) * size * 0.18f, head.second - (local * size * 0.35).toFloat(), s, s, alpha = (1 - local).toFloat())
        }
    }

    private fun sparkles(c: Canvas, p: Double, ch: TomoCharacter, head: Pair<Float, Float>, size: Float, nowMs: Long) {
        val art = TomoArt.item("tomo-sparkle") ?: TomoArt.item("tomo-star-fallen") ?: return
        val box = inkBox(ch)
        val top = head.second - size * (0.8f - ch.placeholderScale)
        val t = nowMs / 1000.0
        val fade = min(1.0, max(0.0, if (p < 0.2) p / 0.2 else (1 - p) / 0.3))
        for (i in 0 until 9) {
            val rx = (shuffle(i * 37L + 11) % 1000uL).toDouble() / 1000
            val ry = (shuffle(i * 53L + 29) % 1000uL).toDouble() / 1000
            val x = head.first + size * (box.minX - 0.05f + (box.width + 0.1f) * rx.toFloat() - 0.5f)
            val y = top + size * (box.minY - 0.05f + (box.height + 0.05f) * ry.toFloat())
            val speed = 4.0 + (i % 4) * 1.7
            val shine = max(0.0, sin(t * speed + i * 2.3))
            val s = size * (0.06f + 0.07f * (shuffle(i * 71L) % 100uL).toFloat() / 100)
            val sc = (0.3 + 0.9 * shine).toFloat()
            c.drawSprite(TomoArt.sprite(art, s.roundToInt().coerceAtLeast(2), (s * 1.25f).roundToInt().coerceAtLeast(2)), x, y, s, s * 1.25f,
                scaleX = sc, scaleY = sc, alpha = (shine * fade).toFloat())
        }
    }

    private fun foodProp(c: Canvas, snack: Boolean, bites: Int, m: TomoMoment, nowMs: Long, cx: Float, cy: Float, s: Float, edge: Float) {
        val e = m.elapsed(nowMs)
        val eaten = max(0, ((e - 0.4) / 0.5).toInt() + (if (e >= 0.4) 1 else 0))
        val left = 1 - min(eaten, bites).toDouble() / bites
        val stage = if (left > 0.6) 1 else if (left > 0) 2 else 3
        val art = TomoArt.item("tomo-${if (snack) "snack" else "meal"}-$stage") ?: return
        c.drawSprite(TomoArt.sprite(art, s.roundToInt(), s.roundToInt(), edge), cx, cy, s, s)
    }

    /**
     * The scene's words alone, at full size: captions and hints, the sky's
     * "Catch a shooting star", the farewell's name and age. Retro Screen
     * draws them over its big pixels so they stay readable, as iOS does.
     */
    fun wordsLayer(c: Canvas, side: Float, m: TomomixController, nowMs: Long) {
        val now = m.frozenAt ?: nowMs
        when (m.brain.phase) {
            TomoBrain.Phase.alive ->
                if (!m.panelUp) (m.caption ?: m.needHint)?.let { caption(c, it, side, side * 0.785f, side) }
            TomoBrain.Phase.star -> {
                // Same rule as birthScene: once the tilt up to the sky is done, until a star is caught.
                val panning = m.skyPanAt?.let { (now - it) / 1000.0 / TomomixController.skyPanSeconds < 1 } ?: false
                if (m.waitingForStar && m.caughtStar == null && !panning) catchText(c, side, m, now)
                else m.starCountdown(now)?.let { countdownText(c, side, it) }
            }
            TomoBrain.Phase.departed -> endingWords(c, side, m, now, m.activeMoment(now)?.progress(now))
        }
    }

    private fun caption(c: Canvas, text: String, w: Float, cyCenter: Float, side: Float) {
        textPaint.typeface = font
        textPaint.textSize = side * 0.045f
        // Longer hints shrink to fit inside the screen rather than run off it.
        val room = w * 0.9f - side * 0.07f
        textPaint.measureText(text).let { if (it > room) textPaint.textSize *= room / it }
        val tw = textPaint.measureText(text)
        val ph = side * 0.035f; val pv = side * 0.014f
        val cy = cyCenter
        fill.shader = null; fill.color = -0x1; fill.alpha = 215
        c.drawRoundRect(w / 2 - tw / 2 - ph, cy - textPaint.textSize / 2 - pv, w / 2 + tw / 2 + ph, cy + textPaint.textSize / 2 + pv,
            side, side, fill)
        textPaint.color = INK
        c.drawText(text, w / 2, cy + textPaint.textSize * 0.35f, textPaint)
    }

    // ---------------------------------------------------------------- poop

    private fun poopLayer(c: Canvas, m: TomomixController, brain: TomoBrain, moment: TomoMoment?, nowMs: Long, w: Float, h: Float, behindOnly: Boolean, paper: Boolean) {
        var piles = brain.piles(m.outdoors)
        var grabX: Float? = null
        var flight: Double? = null
        var newest = 0
        when (val k = moment?.kind) {
            is TomoMoment.Kind.Clean -> { piles = k.piles; grabX = swooshX(moment.progress(nowMs), w, h) }
            is TomoMoment.Kind.Poop -> { flight = moment.elapsed(nowMs); newest = k.spot }
            else -> {}
        }
        val size = h * 0.86f
        val side = h * 0.52f
        val launch = (w / 2 + size * 0.05f) to (h - size * 0.38f)
        val screen = w / 0.8f
        fun spotCenter(i: Int, big: Boolean): Pair<Float, Float> {
            val b = bodyCenter(i, big, screen)
            return (b.first - 0.1134f * screen) to (b.second - 0.1316f * screen)
        }
        val dur = 1.4; val settled = 1.3; val wallHit = 0.3
        val e = flight ?: dur
        val landed = piles.getOrElse(newest) { 0 }
        val flying = e < dur && landed > 0
        val early = e < wallHit
        // On a small one, it lands on top of it and they turn into a big one once it has settled.
        val merging = flying && landed > 1
        val merged = merging && e >= settled
        // The flying one is always small; where it lands.
        val landing = spotCenter(newest, false).let { if (merging) it.first to (it.second - side * 0.17f) else it }
        if (!behindOnly) {
            for (i in piles.indices) {
                val big = piles[i] > 1
                val ctr = spotCenter(i, big)
                if (piles[i] == 0 || (i == newest && flying && !merging)) continue
                if (i == newest && merging && !merged) {
                    val sc = spotCenter(i, false)
                    piece(c, false, i, sc.first, sc.second, side, nowMs, paper)
                } else if (i == newest && merged) {
                    val u = (e - settled) / (dur - settled)
                    val k = (1 + 0.3 * (1 - u)).toFloat()
                    piece(c, true, i, ctr.first, ctr.second, side, nowMs, paper, k, k, 0.5f, 1f, 0f)
                } else {
                    piece(c, big, i, max(ctr.first, grabX ?: Float.NEGATIVE_INFINITY), ctr.second, side, nowMs, paper)
                }
            }
            // Piles tapped away, still flying off the screen.
            for (f in m.flings) {
                if (f.outdoors != m.outdoors) continue
                val fe = (nowMs - f.start) / 1000.0
                if (fe < 0 || fe >= FLING_DURATION) continue
                val ctr = spotCenter(f.spot, f.big)
                val squash = 0.08
                if (fe < squash) {
                    piece(c, f.big, f.spot, ctr.first, ctr.second, side, nowMs, paper, 1.25f, 0.75f, 0.5f, 1f, 0f)
                } else {
                    // Flicked up and off the nearer side of the game screen, spinning.
                    val u = (fe - squash) / (FLING_DURATION - squash)
                    val right = ctr.first > (0.5f - 0.1134f) * screen
                    val target = if (right) (1 - 0.1134f) * screen + screen * 0.2f else -0.1134f * screen - screen * 0.2f
                    val x = ctr.first + (target - ctr.first) * u.toFloat()
                    val y = ctr.second - h * 0.7f * u.toFloat() + h * 0.4f * (u * u).toFloat()
                    piece(c, f.big, f.spot, x, y, side, nowMs, paper, spin = ((if (right) 1 else -1) * 600 * u).toFloat())
                }
            }
        }
        if (flying && !merged && behindOnly == early) {
            val wall = (0.985f - 0.1134f) * screen - side * 0.3f
            val f = flightPose(e, launch, wall, landing, h, wallHit, settled)
            piece(c, false, newest, f.x, f.y, side, nowMs, paper, f.sx * f.grow, f.sy * f.grow, f.ax, f.ay, f.spin)
        }
    }

    /**
     * Poop in the other room: its smell lines drift in from the left edge of
     * the screen, rise and fade, over and over (a second stream with more
     * than 4 poops there).
     */
    private fun otherRoomSmell(c: Canvas, n: Int, nowMs: Long, w: Float, h: Float) {
        val screen = w / 0.8f
        val side = h * 0.52f
        val si = side.roundToInt()
        val t = nowMs / 1000.0
        val cycle = 3.2
        for (s in 0 until (if (n > 4) 2 else 1)) {
            val u = (t / cycle + s * 0.5) % 1.0
            val fade = if (u < 0.25) u / 0.25 else max(0.0, (1 - u) / 0.75)
            val cx = -0.1134f * screen + side * (0.1 + 0.45 * u).toFloat()
            val cy = h * (0.5 - 0.15 * u + 0.16 * s).toFloat()
            for (wave in 1..3) {
                val flipped = floor(t * 1.1 + wave * 0.37 + s * 0.5).toLong() % 2 == 1L
                TomoArt.item("tomo-poop-small-wave-$wave${if (flipped) "-flip" else ""}")?.let {
                    c.drawSprite(TomoArt.sprite(it, si, si), cx, cy, side, side, alpha = fade.toFloat())
                }
            }
        }
    }

    private class Flight(val x: Float, val y: Float, val sx: Float, val sy: Float, val ax: Float, val ay: Float, val spin: Float, val grow: Float)

    private fun flightPose(e: Double, a: Pair<Float, Float>, wall: Float, b: Pair<Float, Float>, h: Float, wallHit: Double, still: Double): Flight {
        val hit = wall to (a.second - h * 0.18f)
        fun lerp(p: Float, q: Float, u: Double) = p + (q - p) * u.toFloat()
        val splat = 0.38; val land = 0.82; val b1 = 0.9; val b2 = 1.12; val b3 = 1.17
        if (e < wallHit) {
            val u = e / wallHit
            val y = lerp(a.second, hit.second, u) - h * 0.12f * (4 * u * (1 - u)).toFloat()
            return Flight(lerp(a.first, wall, u), y, 1f, 1f, 0.5f, 0.5f, (u * 540).toFloat(), (0.45 + 0.55 * min(1.0, u * 2.5)).toFloat())
        }
        if (e < splat) return Flight(hit.first, hit.second, 0.55f, 1.3f, 1f, 0.5f, 0f, 1f)
        if (e < land) {
            val u = (e - splat) / (land - splat)
            val pop = h * 0.12f
            val y = hit.second - pop * u.toFloat() + (b.second - hit.second + pop) * (u * u).toFloat()
            return Flight(lerp(wall, b.first, u), y, 1f, 1f, 0.5f, 0.5f, (-u * 360).toFloat(), 1f)
        }
        if (e < b1) return Flight(b.first, b.second, 1.35f, 0.65f, 0.5f, 1f, 0f, 1f)
        if (e < b2) {
            val u = (e - b1) / (b2 - b1)
            return Flight(b.first, b.second - h * 0.14f * (4 * u * (1 - u)).toFloat(), 0.9f, 1.1f, 0.5f, 1f, 0f, 1f)
        }
        if (e < b3) return Flight(b.first, b.second, 1.15f, 0.85f, 0.5f, 1f, 0f, 1f)
        if (e < still) {
            val u = (e - b3) / (still - b3)
            return Flight(b.first, b.second - h * 0.045f * (4 * u * (1 - u)).toFloat(), 1f, 1f, 0.5f, 1f, 0f, 1f)
        }
        return Flight(b.first, b.second, 1f, 1f, 0.5f, 0.5f, 0f, 1f)
    }

    private fun piece(c: Canvas, big: Boolean, index: Int, cx: Float, cy: Float, side: Float, nowMs: Long, paper: Boolean,
                      sx: Float = 1f, sy: Float = 1f, ax: Float = 0.5f, ay: Float = 0.5f, spin: Float = 0f) {
        val name = if (big) "tomo-poop-big" else "tomo-poop-small"
        val art = TomoArt.item(name) ?: return
        val si = side.roundToInt()
        c.drawSprite(TomoArt.sprite(art, si, si, if (paper) side * 0.02f else 0f), cx, cy, side, side, sx, sy, ax, ay, rotation = spin)
        val t = nowMs / 1000.0
        for (wave in 1..3) {
            val flipped = floor(t * 1.1 + wave * 0.37 + index * 0.5).toLong() % 2 == 1L
            TomoArt.item("$name-wave-$wave${if (flipped) "-flip" else ""}")?.let {
                c.drawSprite(TomoArt.sprite(it, si, si), cx, cy, side, side, sx, sy, ax, ay, rotation = spin)
            }
        }
    }

    // ---------------------------------------------------------------- clean swoosh

    private fun swooshHeight(h: Float) = h / 0.64f * 1.08f
    private fun swooshX(p: Double, w: Float, h: Float): Float {
        val q = if (p < 0.5) 2 * p * p else 1 - (-2 * p + 2).pow(2) / 2
        val band = swooshHeight(h) * 481 / 1075
        val from = -w * 0.15f - band / 2; val to = w * 1.15f + band / 2
        return from + (to - from) * q.toFloat()
    }

    private fun momentOverlay(c: Canvas, m: TomoMoment?, nowMs: Long, w: Float, h: Float) {
        if (m?.kind !is TomoMoment.Kind.Clean) return
        val p = m.progress(nowMs)
        val x = swooshX(p, w, h)
        val sh = swooshHeight(h)
        val sw = sh * 481 / 1075
        val cy = h * (0.5f - 0.1316f) / 0.64f
        TomoArt.item("tomo-swoosh")?.let { c.drawSprite(TomoArt.sprite(it, sw.roundToInt(), sh.roundToInt(), fill = true), x, cy, sw, sh) }
        val t = nowMs / 1000.0
        for (i in 1..8) {
            val name = TomoArt.item("tomo-swoosh-sparkle-$i") ?: continue
            val box = TomoArt.inkBounds(name) ?: InkBox(0.4f, 0.4f, 0.2f, 0.2f)
            val speed = 5.0 + ((i * 7) % 5) * 1.6
            val shine = abs(sin(t * speed + i * 1.7)) * (0.75 + 0.25 * sin(t * 2.3 + i))
            val sc = (0.35 + 0.75 * shine).toFloat()
            c.drawSprite(TomoArt.sprite(name, sw.roundToInt(), sh.roundToInt(), fill = true), x, cy, sw, sh, sc, sc, box.midX, box.midY)
        }
    }

    // ---------------------------------------------------------------- frog

    private fun frog(c: Canvas, e: Double, face: Pair<Float, Float>, stageWidth: Float, petSize: Float, paper: Boolean) {
        val screen = stageWidth / 0.8f
        val side = petSize * 1.35f * 0.8f
        val paneScale = screen * 0.12f / side
        fun stage(x: Float, y: Float) = ((x - 0.1134f) * screen) to ((y - 0.1316f) * screen)
        val spot = (face.first - screen * 0.03f - side * 0.1f) to (face.second - side * 0.12f)
        val home = stage(0.2325f, 0.397f)
        val toot = TomoFrogTiming.toot; val dur = TomoFrogTiming.duration
        val out = 0.45; val there = toot - 0.15; val leave = toot + 0.9; val gone = dur - 0.45
        val hopH = petSize * 0.12f
        fun lerp(a: Pair<Float, Float>, b: Pair<Float, Float>, q: Double) = (a.first + (b.first - a.first) * q.toFloat()) to (a.second + (b.second - a.second) * q.toFloat())
        fun hops(q: Double): Pair<Int, Boolean> { val f = q * 3; val step = min(3, f.toInt() + 1); return step to (f - (step - 1) < 0.45) }
        val pos: Pair<Float, Float>; val scale: Float; val facingRight: Boolean; val hop: Float
        when {
            e < out -> { pos = home; scale = paneScale * (if (e < out / 2) 0.5f else 1f); facingRight = true; hop = 0f }
            e < there -> { val hh = hops((e - out) / (there - out)); pos = lerp(home, spot, hh.first / 3.0); scale = 1f; facingRight = true; hop = if (hh.second) hopH else 0f }
            e < leave -> { pos = spot; scale = 1f; facingRight = false; hop = 0f }
            e < gone -> { val hh = hops((e - leave) / (gone - leave)); pos = lerp(spot, home, hh.first / 3.0); scale = if (hh.first == 3) paneScale else 1f; facingRight = false; hop = if (hh.second) hopH else 0f }
            else -> { pos = home; scale = paneScale * (if (e < gone + (dur - gone) / 2) 0.5f else 0f); facingRight = false; hop = 0f }
        }
        val fade = when { e < out -> e / out; e >= gone -> max(0.0, 1 - (e - gone) / (dur - gone)); else -> 1.0 }
        val si = side.roundToInt()
        TomoArt.item("tomo-healing-frog")?.let {
            c.drawSprite(TomoArt.sprite(it, si, si, if (paper) petSize * 0.012f else 0f), pos.first, pos.second - hop, side, side,
                scaleX = if (facingRight) -scale else scale, scaleY = scale, alpha = fade.toFloat())
        }
        if (e >= toot && e < toot + 1.1) {
            TomoArt.item("tomo-healing-cloud")?.let {
                val q = (e - toot) / 1.1
                val glide = 1 - (1 - q) * (1 - q)
                val sc = (0.2 + 0.9 * glide).toFloat()
                c.drawSprite(TomoArt.sprite(it, si, si), spot.first + side * 0.3f * glide.toFloat(), spot.second, side, side,
                    sc, sc, 0.6f, 0.62f, alpha = (if (q < 0.65) 1.0 else (1 - q) / 0.35).toFloat())
            }
        }
    }

    // ---------------------------------------------------------------- birth

    private fun starSprite(size: Float, paper: Boolean): Pair<TomoArt.Sprite?, Pair<Float, Float>> {
        val w = size * 1.5f; val h = size * 1.9f
        return TomoArt.item("tomo-star-fallen")?.let { TomoArt.sprite(it, w.roundToInt(), h.roundToInt(), if (paper) 2f * size / 26 else 0f) } to (w to h)
    }

    private fun drawStar(c: Canvas, size: Float, cx: Float, cy: Float, paper: Boolean, scale: Float = 1f) {
        val (sp, wh) = starSprite(size, paper)
        c.drawSprite(sp, cx, cy, wh.first, wh.second, scale, scale)
    }

    private fun starTrail(c: Canvas, width: Float, w: Float, h: Float, point: (Double) -> Pair<Double, Double>?) {
        val pts = ArrayList<Pair<Float, Float>>()
        for (i in 0..24) {
            val p = point(0.4 * i / 24) ?: break
            pts += (p.first * w).toFloat() to (p.second * h).toFloat()
        }
        if (pts.size < 2) return
        val yellow = 0xF9FA93
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        for (i in 1 until pts.size) {
            val fade = 1 - i.toFloat() / pts.size
            stroke.color = (((0.25f * fade) * 255).roundToInt() shl 24) or yellow
            stroke.strokeWidth = width * fade
            c.drawLine(pts[i - 1].first, pts[i - 1].second, pts[i].first, pts[i].second, stroke)
            stroke.color = (((0.55f * fade) * 255).roundToInt() shl 24) or yellow
            stroke.strokeWidth = width * 0.4f * fade
            c.drawLine(pts[i - 1].first, pts[i - 1].second, pts[i].first, pts[i].second, stroke)
        }
    }

    private fun meadow(c: Canvas, side: Float, paper: Boolean) {
        c.drawBitmap(scenery("tomo-outdoors-birth", side.roundToInt(), paper), 0f, 0f, null)
    }

    private fun partingAdult(c: Canvas, ch: TomoCharacter, pose: TomoPose, x: Float, hop: Float, w: Float, h: Float, paper: Boolean) {
        val size = h * 0.64f * 0.86f
        val feet = h * 415 / 596
        val art = spriteName(ch, pose, 1)
        val si = size.roundToInt()
        c.drawSprite(art.first?.let { TomoArt.sprite(it, si, si, if (paper) size * 0.012f else 0f) }, w * x,
            feet - size * (BASELINE - 0.5f) - size * hop, size, size, scaleX = if (art.second) -1f else 1f)
    }

    /** "Catch a shooting star", low on the sky. Fades in once the view has reached the sky. */
    private fun catchText(c: Canvas, side: Float, m: TomomixController, nowMs: Long) {
        val k = side / 300f
        textPaint.typeface = font; textPaint.textSize = 13 * k
        val shown = m.skyPanAt?.let { TomoBirth.smooth(((nowMs - it) / 1000.0 - TomomixController.skyPanSeconds) / 0.6) } ?: 1.0
        textPaint.color = -0x1; textPaint.alpha = ((0.55 + 0.2 * sin(nowMs / 1000.0 * 1.5)) * shown * 255).roundToInt()
        c.drawText(tr(R.string.catch_a_shooting_star), side / 2, side * 0.88f + textPaint.textSize * 0.35f, textPaint)
    }

    private fun birthScene(c: Canvas, side: Float, m: TomomixController, nowMs: Long, intro: TomoMoment?, paper: Boolean) {
        val w = side; val h = side
        val k = side / 300f
        val now = nowMs / 1000.0
        nightSky(c, w, h, nowMs)
        val pan = m.skyPanAt?.let { min(1.0, max(0.0, (nowMs - it) / 1000.0 / TomomixController.skyPanSeconds)) }
        val caught = m.caughtStar
        if (pan != null && pan < 1 && m.waitingForStar && caught == null) {
            // First the sky over the yard fades to the starry night, then the
            // view tilts smoothly up from the grass to it: the yard slides
            // down, more night comes in from above, with no seam between them.
            val fade = TomoBirth.smooth(pan / TomoBirth.panFadeEnd)
            val e = TomoBirth.smooth((pan - TomoBirth.panTiltStart) / (1 - TomoBirth.panTiltStart))
            c.save(); c.translate(0f, (h * e).toFloat())
            room(c, side, m.simTime(nowMs), true, paper, fade)
            m.parting?.let { partingAdult(c, it, TomoPose.look, 0.5f, 0f, w, h, paper) }
            c.restore()
            c.save(); c.translate(0f, (-h * (1 - e)).toFloat()); nightSky(c, w, h, nowMs); c.restore()
        } else if (m.waitingForStar) {
            if (caught != null) {
                val p = min(1.0, max(0.0, (nowMs - (m.caughtAt ?: nowMs)) / 1000.0 / 0.6))
                val ee = 1 - (1 - p) * (1 - p)
                val x = caught.first + (TomoBirth.hover.first - caught.first) * ee
                val y = caught.second + (TomoBirth.hover.second - caught.second) * ee
                drawStar(c, 26 * k, (x * w).toFloat(), (y * h).toFloat(), true, (1 + 0.12 * sin(now * 5)).toFloat())
            } else {
                TomoBirth.shootingStar(now)?.let { s ->
                    starTrail(c, 22 * 0.75f * k, w, h) { age -> TomoBirth.shootingStar(now - age)?.point }
                    drawStar(c, 22 * k, (s.point.first * w).toFloat(), (s.point.second * h).toFloat(), false)
                }
                // (With Retro Screen on, the screen draws it on top instead, sharp.)
                if (!retro) catchText(c, side, m, nowMs)
            }
        } else if (intro != null) {
            val e = intro.elapsed(nowMs)
            if (e >= TomoBirth.fallStart) {
                val p = min(1.0, (e - TomoBirth.fallStart) / (intro.duration - TomoBirth.fallStart))
                val from = if (caught == null) 0.5 to -0.1 else TomoBirth.hover
                val to = TomoBirth.landing
                meadow(c, side, paper)
                val fall = intro.duration - TomoBirth.fallStart
                fun spot(q: Double) = (from.first + (to.first - from.first) * q) to (from.second + (to.second - from.second) * q * q)
                val trailAlpha = 1 - max(0.0, p - 0.85) / 0.15
                if (trailAlpha > 0) {
                    c.saveLayerAlpha(0f, 0f, w, h, (trailAlpha * 255).roundToInt())
                    starTrail(c, ((26 + 8 * p) * 0.75 * k).toFloat(), w, h) { age ->
                        val q = (e - age - TomoBirth.fallStart) / fall
                        if (q < 0) null else spot(min(1.0, q))
                    }
                    c.restore()
                }
                val sp = spot(p)
                drawStar(c, ((26 + 8 * p) * k).toFloat(), (w * sp.first).toFloat(), (h * sp.second).toFloat(), true)
                m.parting?.let { partingAdult(c, it, TomoPose.lookRight, 0.2f, 0f, w, h, paper) }
            }
        } else {
            val left = (m.brain.birthTime - m.simTime(nowMs)) / 1000.0
            val total = m.brain.starWait
            val skyAlpha = min(1.0, max(0.0, (total - left) / total))
            c.saveLayerAlpha(0f, 0f, w, h, (skyAlpha * 255).roundToInt())
            sky(c, side, m.simTime(nowMs), w, h)
            c.restore()
            meadow(c, side, paper)
            val hop = min(1.0, max(0.0, (1.3 - left) / 0.3))
            val burst = min(1.0, max(0.0, (TomoBirth.burstSeconds - left) / TomoBirth.burstSeconds))
            // A tap flares it up, fading over half a second.
            val flare = m.starTapAt?.let { max(0.0, 1 - (nowMs - it) / 500.0) } ?: 0.0
            pulsingStar(c, left, total, flare.toFloat(), (w * TomoBirth.landing.first).toFloat(),
                (h * TomoBirth.landing.second - h * 0.08 * (1 - (1 - hop) * (1 - hop))).toFloat(), k, paper)
            m.parting?.let { partingScene(c, it, m.brain.sinceLanding(m.simTime(nowMs)), w, h, paper) }
            // (With Retro Screen on, the screen draws it on top instead, sharp.)
            if (!retro) TomoBirth.countdown(left)?.let { countdownText(c, side, it) }
            if (burst > 0) {
                explosion(c, burst, w * 0.5f, (w * TomoBirth.landing.first).toFloat(), (h * (TomoBirth.landing.second - 0.08)).toFloat())
                fill.shader = null; fill.color = -0x1; fill.alpha = (burst * 255).roundToInt()
                c.drawRect(0f, 0f, w, h, fill)
            }
        }
    }

    private fun partingScene(c: Canvas, ch: TomoCharacter, s: Double, w: Float, h: Float, paper: Boolean) {
        when {
            s < TomoBirth.partingJoyStart -> partingAdult(c, ch, TomoPose.lookRight, 0.2f, 0f, w, h, paper)
            s < TomoBirth.partingJoyEnd -> {
                val up = ((s - TomoBirth.partingJoyStart) / 0.3).toInt() % 2 == 0
                partingAdult(c, ch, TomoPose.happy, 0.2f, if (up) 0.1f else 0f, w, h, paper)
            }
            s < TomoBirth.partingGone -> {
                val step = ((s - TomoBirth.partingJoyEnd) / 0.3).toInt()
                partingAdult(c, ch, TomoPose.look, (0.2 - 0.09 * (step + 1)).toFloat(), if (step % 2 == 0) 0.06f else 0f, w, h, paper)
            }
        }
    }

    /** "A new tomomix will be born in" and the seconds left, up in the sky. */
    private fun countdownText(c: Canvas, side: Float, seconds: Int) {
        val k = side / 300f
        textPaint.typeface = font; textPaint.color = -0x1; textPaint.alpha = 255
        textPaint.setShadowLayer(2 * k, 0f, k, 0x73000000)
        textPaint.textSize = 13 * k
        c.drawText(tr(R.string.a_new_tomomix_will_be_born_in), side / 2, side * 0.235f + textPaint.textSize * 0.35f, textPaint)
        textPaint.textSize = 28 * k
        c.drawText("$seconds", side / 2, side * 0.38f + textPaint.textSize * 0.35f, textPaint)
        textPaint.clearShadowLayer()
    }

    /** [flare]: 0…1 just after a tap, brighter and a little bigger. */
    private fun pulsingStar(c: Canvas, timeLeft: Double, total: Double, flare: Float, cx: Float, bottomY: Float, k: Float, paper: Boolean) {
        val elapsed = max(0.0, total - max(0.0, timeLeft))
        val f0 = 0.5; val f1 = 4.0
        val phase = 2 * PI * (f0 * elapsed + (f1 - f0) * elapsed * elapsed / (2 * total))
        val glow = ((sin(phase) + 1) / 2).toFloat()
        val s = 60 * k
        val art = TomoArt.item("tomo-star-fallen") ?: return
        // glow
        fill.shader = null; fill.color = 0xFFFFE14D.toInt(); fill.alpha = (110 * glow).roundToInt()
        fill.maskFilter = BlurMaskFilter((4 + 14 * glow) * k, BlurMaskFilter.Blur.NORMAL)
        c.drawCircle(cx, bottomY, s * 0.3f, fill)
        if (flare > 0) {
            fill.alpha = (230 * flare).roundToInt()
            fill.maskFilter = BlurMaskFilter((10 + 22 * flare) * k, BlurMaskFilter.Blur.NORMAL)
            c.drawCircle(cx, bottomY - s * 0.3f, s * 0.45f, fill)
            fill.color = -0x1; fill.alpha = (150 * flare).roundToInt()
            fill.maskFilter = BlurMaskFilter(10 * flare * k, BlurMaskFilter.Blur.NORMAL)
            c.drawCircle(cx, bottomY - s * 0.3f, s * 0.3f, fill)
        }
        fill.maskFilter = null
        val sc = 0.85f + 0.25f * glow + 0.12f * flare
        c.drawSprite(TomoArt.sprite(art, s.roundToInt(), s.roundToInt(), if (paper) 2 * k else 0f), cx, bottomY, s, s, sc, sc, 0.5f, 1f)
    }

    // ---------------------------------------------------------------- ending

    private fun endingScene(c: Canvas, side: Float, m: TomomixController, nowMs: Long, transition: Double?) {
        val w = side; val h = side
        val k = side / 300f
        val size = h * 0.86f
        val p = transition ?: 1.0
        val t = nowMs / 1000.0
        val glow = ((sin(t * 1.8) + 1) / 2).toFloat()
        val bob = (sin(t * 1.2) * h * 0.02).toFloat()
        val shown = max(0.0, (p - 0.5) * 2).toFloat()
        fill.shader = null; fill.color = INK; fill.alpha = 255
        c.drawRect(0f, 0f, w, h, fill)
        c.saveLayerAlpha(0f, 0f, w, h, (p * 255).roundToInt()); nightSky(c, w, h, nowMs); c.restore()
        val ch = m.brain.character
        val box = TomoArt.imageName(ch, TomoPose.idle, 1)?.let { TomoArt.inkBounds(it) } ?: InkBox(0f, 0f, 1f, 1f)
        val centered = (w / 2 - (box.midX - 0.5f) * size) to (h / 2 - (box.midY - 0.5f) * size)
        val standing = (w / 2) to (h - size / 2)
        val pf = p.toFloat()
        val si = size.roundToInt()
        c.drawSprite(TomoArt.imageName(ch, TomoPose.idle, 1)?.let { TomoArt.sprite(it, si, si) },
            standing.first + (centered.first - standing.first) * pf, standing.second + (centered.second - standing.second) * pf,
            size, size, alpha = 1 - 0.75f * pf)
        if (shown > 0) {
            val sw = h * 0.16f; val shh = h * 0.2f
            TomoArt.item("tomo-star-fallen")?.let {
                fill.color = 0xFFFFEB61.toInt(); fill.alpha = (230 * shown).roundToInt()
                fill.maskFilter = BlurMaskFilter((6 + 14 * glow) * k, BlurMaskFilter.Blur.NORMAL)
                c.drawCircle(w / 2, h / 2 + bob, sw * 0.3f, fill); fill.maskFilter = null
                val sc = 0.96f + 0.06f * glow
                c.drawSprite(TomoArt.sprite(it, sw.roundToInt(), shh.roundToInt()), w / 2, h / 2 + bob, sw, shh, sc, sc, alpha = shown)
            }
        }
        // (With Retro Screen on, the screen draws the words on top instead, sharp.)
        if (!retro) endingWords(c, side, m, nowMs, transition)
    }

    /** The ending's name, age and tap hint, alone. */
    private fun endingWords(c: Canvas, side: Float, m: TomomixController, nowMs: Long, transition: Double?) {
        val w = side; val h = side
        val k = side / 300f
        val shown = max(0.0, ((transition ?: 1.0) - 0.5) * 2).toFloat()
        if (shown > 0) {
            textPaint.typeface = font; textPaint.color = -0x1
            val name = m.petName ?: ""
            if (name.isNotEmpty()) {
                textPaint.textSize = 34 * k; textPaint.alpha = (255 * shown).roundToInt()
                c.drawText(name, w / 2, h * 0.23f + textPaint.textSize * 0.35f, textPaint)
            }
            val age = m.brain.ageYears
            textPaint.textSize = 17 * k; textPaint.alpha = (255 * 0.75f * shown).roundToInt()
            c.drawText(if (age == 1) tr(R.string.n_1_year_old) else tr(R.string.x_years_old, age), w / 2, h * 0.79f + textPaint.textSize * 0.35f, textPaint)
        }
        m.endingHintUntil?.let { until ->
            if (nowMs < until) {
                textPaint.typeface = font; textPaint.color = -0x1; textPaint.textSize = 13 * k
                textPaint.alpha = (255 * 0.9 * min(1.0, (until - nowMs) / 500.0)).roundToInt()
                c.drawText(tr(R.string.tap_again_to_shoot_a_new_star), w / 2, h * 0.72f + textPaint.textSize * 0.35f, textPaint)
            }
        }
    }
}
