package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.core.tr
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.data.AppTheme
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomoSceneRenderer
import com.fluorescente.tomomix.tomomix.TomomixController
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * How Photo and Video save the screen (iOS CaptureStyle, same words):
 * "Clean" is just the screen; "With Tomomix Frame" puts it on a card made
 * for sharing.
 */
object CaptureStyle {
    const val CLEAN = "clean"
    const val FRAMED = "framed"
    val ids = listOf(CLEAN, FRAMED)
    val labels = listOf(tr(R.string.clean), tr(R.string.with_tomomix_frame))

    private val prefs get() = com.fluorescente.tomomix.TomomixApp.instance.getSharedPreferences("tomomix", Context.MODE_PRIVATE)
    var current: String
        get() = prefs.getString("captureStyle", FRAMED)?.takeIf { it in ids } ?: FRAMED
        set(v) { prefs.edit().putString("captureStyle", v).apply() }
}

/**
 * The shareable card around a captured screen (iOS CaptureFrame): the
 * logo, the screen in its rim, the Tama's name and its buttons, on that
 * Tama's own background. Always drawn off-screen at one fixed layout
 * (1080 × 1566, about 0.7, cropped tight), never a screenshot of the live page, so it looks the
 * same on every phone and orientation.
 *
 * Everything but the screen is drawn once ([backdrop], [overlay]); each
 * video frame is then just the live screen drawn between the two.
 */
class CaptureFrame private constructor(
    private val backdrop: Bitmap,
    private val overlay: Bitmap,
    /** Where the screen goes, in pixels. */
    val screenRect: RectF,
    private val screenCorner: Float,
) {
    val width get() = W
    val height get() = H

    private val sharp = Paint().apply { isFilterBitmap = false }
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val clip = Path().apply { addRoundRect(screenRect, screenCorner, screenCorner, Path.Direction.CW) }

    /** Draws the card around one screen picture into a canvas exactly [width] × [height]. */
    fun draw(c: Canvas, screen: Bitmap) {
        c.drawBitmap(backdrop, 0f, 0f, null)
        c.save()
        c.clipPath(clip)
        c.drawColor(0xFF1C1A22.toInt()) // the Monster page's letterbox color
        val k = minOf(screenRect.width() / screen.width, screenRect.height() / screen.height)
        val w = screen.width * k; val h = screen.height * k
        val dst = RectF(screenRect.centerX() - w / 2, screenRect.centerY() - h / 2, screenRect.centerX() + w / 2, screenRect.centerY() + h / 2)
        // Small pixel screens stay pixel-sharp; Tomomix's smooth art doesn't.
        c.drawBitmap(screen, null, dst, if (screen.width < 300) sharp else smooth)
        c.restore()
        c.drawBitmap(overlay, 0f, 0f, null)
    }

    fun compose(screen: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        draw(Canvas(out), screen)
        return out
    }

    companion object {
        const val W = 1080
        const val H = 1566
        /** Pixels per layout unit (the page's dp): the layout is 400 × 580. */
        private const val U = 2.7f

        /** The frame for [c]'s page when Settings asks for one, else null. */
        fun forCurrentStyle(ctx: Context, c: PageController, sample: Bitmap?): CaptureFrame? =
            forStyle(CaptureStyle.current, ctx, c, sample)

        /** The frame for [c]'s page when [style] is the framed one, else null. */
        fun forStyle(style: String, ctx: Context, c: PageController, sample: Bitmap?): CaptureFrame? =
            if (style == CaptureStyle.FRAMED) runCatching { build(ctx, c, sample) }.getOrNull() else null

        private fun build(ctx: Context, c: PageController, sample: Bitmap?): CaptureFrame {
            val device = c.device
            val dark = isDark(ctx)
            val theme = Settings.theme(device).effective(Premium.isPremium, device)

            // The screen is square, like every page but a station's; a wide
            // picture (the Monster game) is letterboxed inside it, as its page does.
            val sw = 300 * U
            val sh = 300 * U / device.lcdAspect
            val bezel = 10 * U
            val corner = minOf(sw, sh) * ScreenSize.cornerRatio

            val pad = ButtonPadSize.regular
            val button = pad.button.value * U
            val spacing = pad.spacing.value * U
            val row = (pad.button.value * 3 + pad.spacing.value * 2) * U
            // No Logo hides it on the play screen only; the shared card keeps
            // a small plain one.
            val smallLogo = LogoStyle.current == LogoStyle.HIDDEN
            val logoRow = if (smallLogo) row * 0.5f else row
            val logoStyle = if (smallLogo) LogoStyle.SILVER else LogoStyle.current
            val logoW = LogoArt.width(logoRow)
            val logoH = LogoArt.height(logoRow)
            val logoGap = 26 * U; val nameGap = 22 * U; val nameH = 24 * U; val buttonGap = 18 * U
            val total = logoH + logoGap + sh + 2 * bezel + nameGap + nameH + buttonGap + button
            val top = ((H - total) / 2).roundToInt().toFloat()
            val rimTop = (top + logoH + logoGap).roundToInt().toFloat() // whole pixels keep the dots crisp
            val screen = RectF((W - sw) / 2, rimTop + bezel, (W + sw) / 2, rimTop + bezel + sh)
            val rim = RectF(screen.left - bezel, screen.top - bezel, screen.right + bezel, screen.bottom + bezel)
            val nameTop = rim.bottom + nameGap
            val buttonsTop = nameTop + nameH + buttonGap

            val back = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            val k = Canvas(back)
            background(k, theme, dark, sample, c as? TomomixController, device.id)
            // The logo comes back with room for its shadows around it.
            logo(ctx, dark, logoStyle, logoW.roundToInt(), logoH.roundToInt())?.let { k.drawBitmap(it, (W - it.width) / 2f + LogoArt.shift(logoRow), top - (it.height - logoH.roundToInt()) / 2f, null) }
            frosted(k, rim, corner + bezel, dark)
            name(ctx, k, device.title, dark, nameTop, nameH)
            val pads = if (device.family == Family.V1) IconProfiles.padButtons(device.modelID) else listOf(0, 1, 2)
            val count = pads.size
            val rowW = count * button + (count - 1) * spacing
            for (i in 0 until count) {
                val x = (W - rowW) / 2 + i * (button + spacing)
                roundButton(k, RectF(x, buttonsTop, x + button, buttonsTop + button), dark, if (Premium.isPremium) Settings.buttonArgb(device.id, pads[i]) else null,
                    Settings.buttonGloss(device.id))
            }

            val over = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            val o = Canvas(over)
            val clip = Path().apply { addRoundRect(screen, corner, corner, Path.Direction.CW) }
            o.save(); o.clipPath(clip)
            val inner = RectF(screen).apply { inset(1.25f * U, 1.25f * U) }
            o.drawRoundRect(inner, corner - 1.25f * U, corner - 1.25f * U, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 2.5f * U
                shader = LinearGradient(0f, screen.top, 0f, screen.bottom, argb(0.30f, 0), argb(0.05f, 0), Shader.TileMode.CLAMP)
                // Soft, as on iPhone: a hard line showed on light screens.
                maskFilter = BlurMaskFilter(2.25f * U, BlurMaskFilter.Blur.NORMAL)
            })
            val seam = RectF(screen).apply { inset(0.375f * U, 0.375f * U) }
            o.drawRoundRect(seam, corner, corner, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 0.75f * U; color = argb(0.18f, 0)
            })
            o.restore()
            return CaptureFrame(back, over, screen, corner)
        }

        private fun isDark(ctx: Context) = when (Settings.appearance) {
            "light" -> false
            "dark" -> true
            else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }

        /** White (1) or black (0) at [alpha]. */
        private fun argb(alpha: Float, white: Int) = Color.argb((alpha * 255).roundToInt(), white * 255, white * 255, white * 255)

        /** The page's backdrop (ThemeBackdrop / AmbientBackdrop / TomoSkyBackdrop), frozen. */
        private fun background(c: Canvas, theme: AppTheme, dark: Boolean, sample: Bitmap?, tomomix: TomomixController?, deviceId: String) {
            val w = W.toFloat(); val h = H.toFloat()
            if (tomomix != null) {
                TomoSceneRenderer().backdrop(c, w, h, tomomix, System.currentTimeMillis())
                if (dark) c.drawColor(argb(0.45f, 0))
                else c.drawPaint(Paint().apply { color = argb(0.5f, 1); xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN) })
                return
            }
            if (theme == AppTheme.AMBIENT) {
                c.drawColor(if (dark) 0xFF15121C.toInt() else 0xFFF6F1FF.toInt())
                if (sample != null) {
                    val crop = (sample.width / 1.7f).toInt().coerceAtLeast(1)
                    val offX = (sample.width - crop) / 2; val offY = ((sample.height - crop) / 2).coerceAtLeast(0)
                    val cut = Bitmap.createBitmap(sample, offX, offY, crop, crop.coerceAtMost(sample.height))
                    val small = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(cut, 12, 12, true), 6, 6, true)
                    val side = max(w, h)
                    c.drawBitmap(small, null, RectF((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
                    if (!dark) c.drawPaint(Paint().apply { color = argb(0.5f, 1); xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN) })
                    else c.drawColor(argb(0.25f, 0))
                }
                return
            }
            if (theme == AppTheme.PHOTO) {
                // Your Photo, centre-cropped to fill, with the page's wash.
                val photo = com.fluorescente.tomomix.core.ThemePhotos.image(deviceId) ?: return
                val fill = max(w / photo.width, h / photo.height)
                val pw = photo.width * fill; val ph = photo.height * fill
                c.drawBitmap(photo, null, RectF((w - pw) / 2, (h - ph) / 2, (w + pw) / 2, (h + ph) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
                c.drawColor(if (dark) argb(0.30f, 0) else argb(0.12f, 1))
                return
            }
            val stops = (if (dark) theme.dark else theme.light) ?: return
            val long = max(w, h)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(0f, 0f, 0f, h, (0xFF000000 or stops.first).toInt(), (0xFF000000 or stops.second).toInt(), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
            val cx = w * 0.35f; val cy = h * 0.05f
            p.shader = RadialGradient(cx, cy, long * 0.6f, argb(if (dark) 0.10f else 0.45f, 1), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
            p.shader = RadialGradient(cx, cy, long * 0.45f, argb(if (dark) 0.06f else 0.30f, 1), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
            p.shader = RadialGradient(w * 0.5f, h * 0.4f, long * 0.85f,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, argb(if (dark) 0.30f else 0.10f, 0)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
        }

        /** The glass rim, as GlassRim draws it. */
        private fun frosted(c: Canvas, r: RectF, radius: Float, dark: Boolean) {
            val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb(0.16f, 0); maskFilter = BlurMaskFilter(8 * U, BlurMaskFilter.Blur.NORMAL) }
            c.drawRoundRect(RectF(r).apply { offset(0f, 3 * U) }, radius, radius, shadow)
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, r.top, 0f, r.bottom,
                    if (dark) argb(0.16f, 1) else argb(0.62f, 1), if (dark) argb(0.06f, 1) else argb(0.34f, 1), Shader.TileMode.CLAMP)
            }
            c.drawRoundRect(r, radius, radius, fill)
            val edge = RectF(r).apply { inset(0.5f * U, 0.5f * U) }
            c.drawRoundRect(edge, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 1 * U
                shader = LinearGradient(0f, r.top, 0f, r.bottom, argb(0.7f, 1), argb(0.12f, 1), Shader.TileMode.CLAMP)
            })
        }

        /** One A/B/C disc, as RoundButton draws it. */
        private fun roundButton(c: Canvas, r: RectF, dark: Boolean, tint: Int? = null, gloss: com.fluorescente.tomomix.data.ButtonGloss) {
            if (tint != null && gloss == com.fluorescente.tomomix.data.ButtonGloss.TOY) return drawToyCap(c, r.centerX(), r.centerY(), r.width() / 2, tint)
            val cx = r.centerX(); val cy = r.centerY() + 4 * U; val rad = r.width() * 0.62f
            fun withAlpha(color: Int, a: Float) = (color and 0xFFFFFF) or ((a * 255).roundToInt() shl 24)
            // A colored cap's glow of its own color (as buttonDisc).
            if (tint != null) {
                val gy = r.centerY() + r.width() * 0.09f; val g = r.width() * 0.625f
                c.drawCircle(r.centerX(), gy, g, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(r.centerX(), gy, g, intArrayOf(withAlpha(tint, 0.5f), withAlpha(tint, 0.18f), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                })
            }
            c.drawCircle(cx, cy, rad, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(cx, cy, rad, argb(0.18f, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            })
            c.drawOval(r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                // A Button Colors pick fills the disc with that color instead.
                val top = tint?.let { (it and 0xFFFFFF) or ((0.95f * 255).roundToInt() shl 24) } ?: if (dark) argb(0.24f, 1) else argb(0.92f, 1)
                val bottom = tint?.let { (it and 0xFFFFFF) or ((0.78f * 255).roundToInt() shl 24) } ?: if (dark) argb(0.10f, 1) else argb(0.55f, 1)
                shader = LinearGradient(0f, r.top, 0f, r.bottom, top, bottom, Shader.TileMode.CLAMP)
            })
            if (tint != null) {
                // The dome (Shell.kt buttonDome): edge shade lit from the top left.
                val w = r.width(); val rr = w / 2
                c.drawOval(r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(r.left + w * 0.40f, r.top + w * 0.32f, rr * 1.56f,
                        intArrayOf(argb(0.10f, 1), Color.TRANSPARENT, argb(0.26f, 0)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
                })
            }
            c.drawOval(RectF(r).apply { inset(0.5f * U, 0.5f * U) }, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 1 * U
                shader = LinearGradient(0f, r.top, 0f, r.bottom, argb(0.9f, 1), argb(0.06f, 0), Shader.TileMode.CLAMP)
            })
        }

        /** The name, in the other-pages dot color (DeviceName). */
        private fun name(ctx: Context, c: Canvas, title: String, dark: Boolean, top: Float, height: Float) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = ResourcesCompat.getFont(ctx, R.font.nunito) ?: Typeface.DEFAULT_BOLD
                fontVariationSettings = "'wght' 900"
                textSize = 17 * U
                textAlign = Paint.Align.CENTER
                val on = if (dark) 0xE6E0E9 else 0x1D1B20
                color = (((0.22f * 255).roundToInt()) shl 24) or on
            }
            val maxW = W - 60 * U
            if (p.measureText(title) > maxW) p.textSize *= maxW / p.measureText(title)
            val fm = p.fontMetrics
            c.drawText(title, W / 2f, top + height / 2 - (fm.ascent + fm.descent) / 2, p)
        }

        /** The logo with its shadows and glitter finish (ShellLogo), at rest. */
        private fun logo(ctx: Context, dark: Boolean, style: String, w: Int, h: Int): Bitmap? {
            val art = ContextCompat.getDrawable(ctx, R.drawable.tomomix_logo) ?: return null
            val padPx = (6 * U).roundToInt()
            val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            art.setBounds(0, 0, w, h)
            art.setTint(Color.WHITE)
            art.draw(Canvas(mask))

            val out = Bitmap.createBitmap(w + 2 * padPx, h + 2 * padPx, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.translate(padPx.toFloat(), padPx.toFloat())
            if (style == LogoStyle.CLASSIC) {
                // Classic (ShellLogo ClassicFace): a soft drop under frosted white.
                c.drawBitmap(mask, 0f, 2 * U, Paint().apply {
                    colorFilter = PorterDuffColorFilter(Color.argb(if (dark) 89 else 56, 0, 0, 0), PorterDuff.Mode.SRC_IN)
                })
                c.drawBitmap(classicFace(mask, dark), 0f, 0f, null)
                return out
            }
            // No cast shadows (same as ShellLogo): the finish alone.
            val face = (if (Build.VERSION.SDK_INT >= 33) runCatching { shaderFace(mask, dark, style) }.getOrNull() else null) ?: gradientFace(mask, dark)
            c.drawBitmap(face, 0f, 0f, null)
            return out
        }

        private fun classicFace(mask: Bitmap, dark: Boolean): Bitmap {
            val out = mask.copy(Bitmap.Config.ARGB_8888, true)
            val h = out.height.toFloat()
            val top = if (dark) Color.argb(128, 255, 255, 255) else Color.argb(242, 255, 255, 255)
            val bottom = if (dark) Color.argb(56, 255, 255, 255) else Color.argb(140, 255, 255, 255)
            Canvas(out).drawRect(0f, 0f, out.width.toFloat(), h, Paint().apply {
                shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP)
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            })
            return out
        }

        private fun gradientFace(mask: Bitmap, dark: Boolean): Bitmap {
            val shade = if (dark) 0.86f else 1f
            val stops = longArrayOf(0xFFF4F4F7, 0xFFE6DCE8, 0xFFC5C7CF, 0xFFD6E3E8, 0xFFF1F1F4, 0xFFC9C9D2).map {
                val r = ((it shr 16) and 0xFF) * shade; val g = ((it shr 8) and 0xFF) * shade; val b = (it and 0xFF) * shade
                Color.rgb(r.roundToInt(), g.roundToInt(), b.roundToInt())
            }.toIntArray()
            val out = mask.copy(Bitmap.Config.ARGB_8888, true)
            val w = out.width.toFloat(); val h = out.height.toFloat()
            Canvas(out).drawRect(0f, 0f, w, h, Paint().apply {
                shader = LinearGradient(-w * 0.2f, 0f, w * 1.2f, h, stops, null, Shader.TileMode.CLAMP)
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            })
            return out
        }

        /** The same glitter shader as the page, run once through the GPU. */
        @RequiresApi(33)
        private fun shaderFace(mask: Bitmap, dark: Boolean, style: String): Bitmap? {
            val w = mask.width; val h = mask.height
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 1,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
            val renderer = HardwareRenderer()
            try {
                val shader = RuntimeShader(FINISH_AGSL).apply {
                    setFloatUniform("box", 0f, 0f, w.toFloat(), h.toFloat())
                    setFloatUniform("tilt", 0f, 0f)
                    setFloatUniform("edge", 0.7f * U)
                    setFloatUniform("flakeSize", 2.2f * U)
                    setFloatUniform("dark", if (dark) 1f else 0f)
                    setFloatUniform("glitter", LogoStyle.glitter(style))
                    setFloatUniform("colorful", LogoStyle.colorful(style))
                }
                val node = RenderNode("captureLogo").apply {
                    setPosition(0, 0, w, h)
                    setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
                }
                val rc = node.beginRecording()
                rc.drawBitmap(mask, 0f, 0f, null)
                node.endRecording()
                renderer.setSurface(reader.surface)
                renderer.setContentRoot(node)
                renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                val image = reader.acquireNextImage() ?: return null
                image.use {
                    val buffer = it.hardwareBuffer ?: return null
                    buffer.use { hb ->
                        val hw = Bitmap.wrapHardwareBuffer(hb, ColorSpace.get(ColorSpace.Named.SRGB)) ?: return null
                        return hw.copy(Bitmap.Config.ARGB_8888, false)
                    }
                }
            } finally {
                renderer.destroy()
                reader.close()
            }
        }
    }
}
