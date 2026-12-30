package com.fluorescente.tomomix.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.width
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.fluorescente.tomomix.MainActivity
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.core.Catalog
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.ui.Premium
import androidx.compose.ui.graphics.Color
import androidx.glance.text.FontWeight
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal val widgetPetId = stringPreferencesKey("petId")
/** This widget's "Buttons" choice (its settings screen). */
internal val widgetButtons = androidx.datastore.preferences.core.booleanPreferencesKey("buttons")
/** This widget's "Refresh Button" choice (its settings screen). On unless turned off. */
internal val widgetRefresh = androidx.datastore.preferences.core.booleanPreferencesKey("refresh")

internal fun widgetPets() = Settings.ownedOrder().mapNotNull(Catalog::find)

/**
 * Home-screen widget: the chosen Tama's screen as it last looked. Updated
 * when a Tama is saved (and once a minute while one is on screen), never
 * by anything running in the background on its own.
 */
class TamaWidget : GlanceAppWidget() {
    private data class WidgetFrame(val image: Bitmap, val lights: WidgetLights?)

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val chosenId = currentState<Preferences>()[widgetPetId]
            val revision by frameRevision.collectAsState()
            val available = widgetPets()
            val device = available.firstOrNull { it.id == chosenId } ?: available.firstOrNull()
            // Reset the bitmap when the selected pet changes within an active Glance session.
            key(device?.id) {
                val frame by produceState<WidgetFrame?>(null, revision) {
                    value = device?.let { withContext(Dispatchers.IO) { loadFrame(it.id, it.family) } }
                }
                // Premium, like iOS, except Tomomix, which is always free.
                val unlocked by produceState(true, revision, device?.id) {
                    value = device?.family == Family.TOMOMIX || withContext(Dispatchers.IO) { Premium.isPremiumForWidget() }
                }
                // Read again on every refresh, so the timer moves on.
                val now = androidx.compose.runtime.remember(revision) { System.currentTimeMillis() }
                val closedAt = androidx.compose.runtime.remember(revision) { Settings.appClosedAt }
                val buttons = currentState<Preferences>()[widgetButtons] ?: false
                val refresh = currentState<Preferences>()[widgetRefresh] ?: true
                GlanceTheme { Content(context, device, frame, unlocked, closedAt?.let { now - it }, buttons, refresh) }
            }
        }
    }

    @Composable
    private fun Content(context: Context, device: TamaDevice?, frame: WidgetFrame?, unlocked: Boolean, closedFor: Long?, buttons: Boolean, refresh: Boolean) {
        val deviceId = device?.id
        // Opens the app on this widget's own Tama (its per-Tama id, so a
        // second iD L opens that one). The data URI makes each pet's tap
        // a distinct PendingIntent, so two widgets never share one target.
        val openPet = Intent(context, MainActivity::class.java).apply {
            deviceId?.let {
                putExtra(MainActivity.EXTRA_DEVICE, it)
                data = android.net.Uri.Builder().scheme("tomomix").authority("tama").appendQueryParameter("id", it).build()
            }
        }
        Box(
            GlanceModifier.fillMaxSize()
                .background(GlanceTheme.colors.widgetBackground)
                .cornerRadius(24.dp)
                .clickable(actionStartActivity(openPet)),
            contentAlignment = Alignment.Center,
        ) {
            if (!unlocked) {
                Column(GlanceModifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(ImageProvider(R.drawable.ic_widget_lock), null, GlanceModifier.size(28.dp))
                    Text("Premium", style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = GlanceTheme.colors.onSurfaceVariant))
                }
            } else if (frame != null) {
                Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
                    Image(
                        ImageProvider(frame.image), device?.title, GlanceModifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                    // Keep both fades above the cropped LCD and below every tap target.
                    val showRefresh = refresh && deviceId != null
                    if (showRefresh) {
                        Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                            Image(ImageProvider(R.drawable.widget_refresh_fade), null,
                                GlanceModifier.size(116.dp, 56.dp), contentScale = ContentScale.FillBounds)
                        }
                    }
                    if (closedFor != null) {
                        Image(ImageProvider(R.drawable.widget_time_fade), null,
                            GlanceModifier.size(142.dp, 56.dp), contentScale = ContentScale.FillBounds)
                    }
                    if (device != null && frame.lights != null) WidgetIndicators(device, frame.lights, buttons)
                    if (buttons && deviceId != null) {
                        Box(GlanceModifier.fillMaxSize().padding(bottom = 8.dp), contentAlignment = Alignment.BottomCenter) {
                            ButtonRow(deviceId)
                        }
                    }
                    // Its own switch on the settings screen. Top left, away from the
                    // time-away badge and drawn exactly like it. Redraws this Tama
                    // only and leaves that timer alone.
                    if (showRefresh) {
                        Box(GlanceModifier.fillMaxSize().padding(top = 6.dp, start = 6.dp), contentAlignment = Alignment.TopStart) {
                            Badge("↻", GlanceModifier.clickable(actionRunCallback<WidgetPressAction>(actionParametersOf(
                                WidgetPressAction.device to deviceId, WidgetPressAction.button to WidgetPressAction.REFRESH))))
                        }
                    }
                    // How long since the app was last open (iOS: the neglect timer), top right.
                    if (closedFor != null) {
                        Box(GlanceModifier.padding(top = 6.dp, end = 6.dp)) {
                            Badge(neglectText(closedFor))
                        }
                    }
                }
            } else {
                Column(
                    GlanceModifier.padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(ImageProvider(R.drawable.ic_launcher_foreground), null, GlanceModifier.size(48.dp))
                    Text(
                        context.getString(R.string.widget_open_app),
                        style = TextStyle(fontSize = 12.sp, color = GlanceTheme.colors.onSurface),
                    )
                }
            }
        }
    }

    /**
     * Three unlabeled buttons over the bottom of the picture: small smoky
     * see-through pebbles (iOS WidgetButtonRow). Each runs [WidgetPressAction]; the rest
     * of the widget still opens the app.
     */
    @Composable
    private fun ButtonRow(deviceId: String) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            (0..2).forEach { index ->
                if (index > 0) Spacer(GlanceModifier.width(14.dp))
                Box(
                    GlanceModifier.size(26.dp)
                        .cornerRadius(13.dp)
                        .background(Color(0x52000000))
                        .clickable(actionRunCallback<WidgetPressAction>(actionParametersOf(
                            WidgetPressAction.device to deviceId, WidgetPressAction.button to index))),
                    contentAlignment = Alignment.Center,
                ) {}
            }
        }
    }

    /** The look shared by the two corner badges (time away, refresh), so they match. */
    @Composable
    private fun Badge(text: String, modifier: GlanceModifier = GlanceModifier) {
        // Glance Text has no shadow. The padded TextView sizes the clickable wrapper.
        val badge = RemoteViews(LocalContext.current.packageName, R.layout.widget_badge).apply {
            setTextViewText(R.id.widget_badge_text, text)
        }
        AndroidRemoteViews(remoteViews = badge, modifier = modifier)
    }

    private fun loadFrame(deviceId: String, family: Family): WidgetFrame? {
        val file = Paths.frame(deviceId)
        val modified = file.lastModified()
        var bitmap = BitmapFactory.decodeFile(file.path) ?: return null
        // Dot-screen Tamas save only their dark dots on a see-through
        // picture; on a dark launcher that was dark on dark. Lay them on
        // the same light screen color the app draws behind them.
        val paper = when (family) {
            Family.V1 -> 0xFFDBE3CC.toInt()
            Family.T7, Family.V3 -> if (deviceId.substringBefore('~') == "uratama") 0xFFDBE6ED.toInt() else 0xFFCCCCC7.toInt()
            else -> null
        }
        if (paper != null) {
            val solid = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(solid).apply { drawColor(paper); drawBitmap(bitmap, 0f, 0f, null) }
            bitmap = solid
        }
        // Keep LCD pixel edges crisp and preserve the aspect ratio before the launcher crops it.
        val scale = 384f / maxOf(bitmap.width, bitmap.height)
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val lights = if (!family.hasColorScreen || family == Family.TOMOMIX) WidgetLights.load(deviceId, modified) else null
        var picture = Bitmap.createScaledBitmap(bitmap, width, height, false)
        // The app's own scanlines and glass, on every color device (iOS: same).
        if (family.usesLcdView && (Settings.lcdEffect || Settings.screenGlare)) {
            if (!picture.isMutable) picture = picture.copy(Bitmap.Config.ARGB_8888, true)
            com.fluorescente.tomomix.ui.bakeLcdEffect(picture, rows = if (deviceId.startsWith("station-")) bitmap.height else 128, lines = Settings.lcdEffect, glare = Settings.screenGlare)
        }
        // A station's picture is wide: all of it, over a dark copy that fills the square (iOS: same).
        if (deviceId.startsWith("station-")) {
            val square = Bitmap.createBitmap(width, width, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(square).apply {
                val smooth = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                val side = bitmap.height
                val middle = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, 0, side, side)
                drawBitmap(Bitmap.createScaledBitmap(middle, 12, 12, true), null, android.graphics.Rect(0, 0, width, width), smooth)
                drawColor(0x73000000)
                drawBitmap(picture, 0f, (width - height) / 2f, null)
            }
            picture = square
        }
        return WidgetFrame(picture, lights)
    }

    companion object {
        /**
         * Minute steps, never seconds: "1m" straight away, then "Xh Ym" past
         * an hour (iOS WidgetSharedState.formatNeglectDuration).
         */
        fun neglectText(elapsedMs: Long): String {
            val totalMinutes = (maxOf(0L, elapsedMs) / 60_000).toInt() + 1
            return if (totalMinutes < 60) "${totalMinutes}m" else "${totalMinutes / 60}h ${totalMinutes % 60}m"
        }

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val frameRevision = MutableStateFlow(0L)

        fun refresh() {
            // Glance updates do not restart an already running composition.
            frameRevision.update { it + 1 }
            scope.launch {
                TamaWidget().updateAll(TomomixApp.instance)
            }
        }
    }
}

/**
 * A, B or C tapped on the widget (its settings screen → Buttons). With the app
 * open on that Tama it is just a press. With the app closed, an emulated Tama
 * is started silently, pressed, given about a second, then saved and stopped;
 * the tomomix just moves its clock on, takes the press and saves, in one step.
 * Either refreshes the widget. Nothing runs between taps.
 */
class WidgetPressAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[device] ?: return
        val b = parameters[button] ?: return
        if (b !in 0..2 && b != REFRESH) return
        withContext(Dispatchers.Main) {
            val gallery = com.fluorescente.tomomix.core.Gallery
            if (gallery.owned.value.isEmpty()) gallery.load()
            val pet = gallery.device(id) ?: return@withContext
            val c = gallery.controller(pet)
            val running = when (c) {
                is com.fluorescente.tomomix.core.TamaController -> c.isRunning()
                is com.fluorescente.tomomix.tomomix.TomomixController -> c.isRunning
                else -> false
            }
            if (running) {
                // On screen right now: just press it.
                when (c) {
                    is com.fluorescente.tomomix.core.TamaController -> {
                        if (b != REFRESH) { c.press(b); kotlinx.coroutines.delay(150); c.release(b) }
                        if (b == REFRESH || !pet.family.hasColorScreen) c.publishFrameNow()
                    }
                    is com.fluorescente.tomomix.tomomix.TomomixController -> if (b == REFRESH) c.publishFrameNow() else c.handleWidgetAction(b)
                }
                return@withContext
            }
            // Another Tama is running in the open app: leave it alone.
            if (gallery.owned.value.any { other -> other.id != id && gallery.controller(other).let {
                    (it as? com.fluorescente.tomomix.core.TamaController)?.isRunning() == true ||
                    (it as? com.fluorescente.tomomix.tomomix.TomomixController)?.isRunning == true } }) return@withContext
            // Silent: the phone may be in a pocket.
            com.fluorescente.tomomix.core.NativeEngine.nSetVolume(0f)
            try {
                when (c) {
                    is com.fluorescente.tomomix.core.TamaController -> c.widgetPress(b)
                    // One quick step, no waiting (iOS: same).
                    is com.fluorescente.tomomix.tomomix.TomomixController -> c.handleWidgetAction(b.takeIf { it != REFRESH })
                }
            } finally {
                com.fluorescente.tomomix.core.SoundPolicy.apply()
            }
        }
    }

    companion object {
        val device = ActionParameters.Key<String>("device")
        val button = ActionParameters.Key<Int>("button")
        /** The refresh button: woken and redrawn, nothing pressed. The time-away timer is left alone. */
        const val REFRESH = -1
    }
}

class TamaWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TamaWidget()
}

/**
 * Moves the widget's neglect timer on each minute while the app is closed
 * (iOS precomputes one timeline entry per minute; a Glance widget has to be
 * told). Stops when the app comes back, or when no widget is placed.
 */
class WidgetTicker(ctx: Context, params: androidx.work.WorkerParameters) : androidx.work.CoroutineWorker(ctx, params) {
    override suspend fun doWork(): androidx.work.ListenableWorker.Result {
        val placed = GlanceAppWidgetManager(applicationContext).getGlanceIds(TamaWidget::class.java).isNotEmpty()
        if (!placed) return androidx.work.ListenableWorker.Result.success()
        TamaWidget.refresh()
        schedule(applicationContext)
        return androidx.work.ListenableWorker.Result.success()
    }

    companion object {
        private const val NAME = "widget-ticker"

        /** The next step of the timer: the next full minute since the app closed. */
        fun schedule(ctx: Context) {
            val closed = Settings.appClosedAt ?: return
            val elapsed = System.currentTimeMillis() - closed
            val wait = 60_000L - (elapsed % 60_000L) + 500
            val req = androidx.work.OneTimeWorkRequestBuilder<WidgetTicker>()
                .setInitialDelay(wait, java.util.concurrent.TimeUnit.MILLISECONDS).build()
            androidx.work.WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, androidx.work.ExistingWorkPolicy.REPLACE, req)
        }

        fun stop(ctx: Context) { androidx.work.WorkManager.getInstance(ctx).cancelUniqueWork(NAME) }
    }
}
