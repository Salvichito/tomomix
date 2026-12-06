package com.fluorescente.tomomix.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fluorescente.tomomix.core.LiveTranslation
import com.fluorescente.tomomix.core.TamaDevice
import kotlinx.coroutines.delay

/**
 * The Live Translation callout (iOS TranslationBubble): a speech bubble that
 * floats just above the screen, over the page rather than in its layout, so
 * nothing moves. Tap it to dismiss; it goes by itself after 5 seconds. A
 * failure reason shows dimmer with a warning mark, so it never reads as what
 * the screen says. Android adds a small spinner bubble while Gemini reads
 * (iOS shows that spinner in its toolbar button; here the ⋯ menu has closed).
 */
@Composable
fun TranslationBubble(device: TamaDevice, modifier: Modifier = Modifier) {
    val bubble by LiveTranslation.bubble.collectAsState()
    val busy by LiveTranslation.busy.collectAsState()
    val shown = bubble?.takeIf { it.deviceId == device.id }
    val working = busy == device.id
    shown?.let { b -> LaunchedEffect(b.id) { delay(5_000); LiveTranslation.dismiss(b.id) } }

    if (shown == null && !working) return
    // A popup, so it floats over the page (above the logo, outside the
    // scrolling page's bounds) and still takes the tap that dismisses it.
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 6.dp.roundToPx() }
    val position = remember(gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
                IntOffset(anchorBounds.center.x - popupContentSize.width / 2, anchorBounds.top - popupContentSize.height + gap)
        }
    }
    Box(modifier) { Popup(popupPositionProvider = position, properties = PopupProperties(focusable = false, clippingEnabled = false)) {
    AnimatedContent(
        targetState = if (working) "busy" else shown,
        transitionSpec = {
            (scaleIn(initialScale = 0.85f, transformOrigin = TransformOrigin(0.5f, 1f)) + fadeIn()) togetherWith
                (scaleOut(targetScale = 0.85f, transformOrigin = TransformOrigin(0.5f, 1f)) + fadeOut())
        },
        contentAlignment = Alignment.BottomCenter,
        label = "translation",
    ) { state ->
        when (state) {
            null -> {}
            "busy" -> Bubble(onClick = null) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp)
            }
            is LiveTranslation.Bubble -> Bubble(onClick = { LiveTranslation.dismiss(state.id) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.isError) Icon(Icons.Rounded.WarningAmber, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        state.text, textAlign = TextAlign.Center, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                        color = if (state.isError) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
    } }
}

@Composable
private fun Bubble(onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        // Room around it for the shadow (a popup is its own small window).
        modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp).widthIn(max = 260.dp).then(
            if (onClick != null) Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick) else Modifier),
    ) {
        Surface(shape = RoundedCornerShape(16.dp), color = color, shadowElevation = 6.dp) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) { content() }
        }
        Canvas(Modifier.size(16.dp, 8.dp)) {
            drawPath(Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width / 2, size.height); close() }, color)
        }
    }
}
