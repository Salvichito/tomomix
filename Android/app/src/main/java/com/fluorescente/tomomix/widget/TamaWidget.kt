package com.fluorescente.tomomix.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.fluorescente.tomomix.MainActivity
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.core.Catalog
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Home-screen widget: the first Tama's screen as it last looked. Updated
 * when a Tama is saved (and once a minute while one is on screen), never
 * by anything running in the background on its own.
 */
class TamaWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val deviceId = Settings.ownedOrder().firstOrNull()
        val device = deviceId?.let { Catalog.find(it) }
        val frame: Bitmap? = deviceId?.let { Paths.frame(it) }?.takeIf { it.exists() }?.let {
            BitmapFactory.decodeFile(it.path)?.let { b -> com.fluorescente.tomomix.ui.Media.upscale(b, 384) }
        }
        provideContent { GlanceTheme { Content(device?.title, frame) } }
    }

    @Composable
    private fun Content(title: String?, frame: Bitmap?) {
        Column(
            GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(24.dp).padding(10.dp)
                .clickable(actionStartActivity(android.content.Intent(TomomixApp.instance, MainActivity::class.java))),
            horizontalAlignment = Alignment.CenterHorizontally, verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(GlanceModifier.size(120.dp).cornerRadius(14.dp), contentAlignment = Alignment.Center) {
                if (frame != null) Image(ImageProvider(frame), title ?: "Tama", GlanceModifier.fillMaxSize())
                else Image(ImageProvider(R.drawable.ic_launcher_foreground), "Tomomix", GlanceModifier.fillMaxSize())
            }
            Text(title ?: "Tomomix", style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = GlanceTheme.colors.onSurface),
                modifier = GlanceModifier.padding(top = 6.dp), maxLines = 1)
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        fun refresh() {
            scope.launch {
                val ctx = TomomixApp.instance
                if (GlanceAppWidgetManager(ctx).getGlanceIds(TamaWidget::class.java).isNotEmpty()) TamaWidget().updateAll(ctx)
            }
        }
    }
}

class TamaWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TamaWidget()
}
