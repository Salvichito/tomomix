package com.fluorescente.tomomix.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Help
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.FriendScreen
import com.fluorescente.tomomix.core.Friends
import com.fluorescente.tomomix.core.Gallery
import com.fluorescente.tomomix.core.TamaController
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.core.tr
import com.fluorescente.tomomix.data.Settings

/** What the badge, and the panel below it, take from the page, gaps included. */
internal val LINK_BADGE_ROOM = 44.dp
internal val FRIEND_PANEL_ROOM = 118.dp
internal val FRIEND_PANEL_WIDTH = 300.dp

private val linkGreen = Color(0xD934A853)

/**
 * Under a connected Tama's screen: who it is connected to, or that the
 * connection dropped and is being picked up again (iOS LinkBadge). The
 * eye, at the end, shows or hides the friend's toy below; the rest
 * opens the connection card ([LinkSheet]).
 */
@Composable
internal fun LinkBadge(peer: String, lost: Boolean, shown: Boolean, waiting: Boolean, onCard: () -> Unit) {
    Row(Modifier.widthIn(max = FRIEND_PANEL_WIDTH).clip(CircleShape).background(if (lost || waiting) Color(0xD9D9730D) else linkGreen),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f, fill = false).clickable(onClickLabel = tr(R.string.shows_the_connection), role = Role.Button, onClick = onCard)
            .padding(start = 12.dp, end = if (lost) 12.dp else 9.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Rounded.Sensors, null, Modifier.size(16.dp), tint = Color.White)
            Text(tr(if (lost) R.string.reconnecting_to_x else if (waiting) R.string.connecting_to_x else R.string.connected_to_x, peer),
                style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!lost) {
            Box(Modifier.size(1.dp, 14.dp).background(Color.White.copy(alpha = 0.5f)))
            Box(Modifier.clickable(role = Role.Button) { FriendScreen.toggle() }
                .padding(start = 10.dp, end = 13.dp, top = 8.dp, bottom = 8.dp)) {
                val label = tr(if (shown) R.string.hide_friend_screen else R.string.show_friend_screen)
                Icon(if (shown) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, label, Modifier.size(16.dp), tint = Color.White)
            }
        }
    }
}

/** The friend's toy, small, with what they just said on its corner, and the words to say back (iOS FriendScreenPanel). */
@Composable
internal fun FriendScreenPanel(state: FriendScreen.State, modifier: Modifier = Modifier, onCard: () -> Unit) {
    Surface(modifier.width(FRIEND_PANEL_WIDTH), shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(92.dp)) {
                val name = state.local?.title ?: tr(if (state.camera) R.string.hidden_because_of_the_camera else R.string.friend_screen)
                Box(Modifier.size(92.dp).clip(RoundedCornerShape(12.dp))
                    .then(state.local?.let { toy -> Modifier.clickable(onClickLabel = tr(R.string.tap_its_screen_to_play_it), role = Role.Button) { Gallery.select(toy.id) } } ?: Modifier)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    .semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
                    val tint = MaterialTheme.colorScheme.onSurfaceVariant
                    when {
                        state.picture != null -> Image(remember(state.picture) { state.picture.asImageBitmap() }, null, Modifier.size(92.dp),
                            contentScale = ContentScale.Fit, filterQuality = FilterQuality.None)
                        state.camera -> Icon(Icons.Rounded.CameraAlt, null, tint = tint)
                        state.old -> Icon(Icons.Rounded.VisibilityOff, null, tint = tint.copy(alpha = 0.5f))
                        else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
                // Kept while it fades out.
                var last by remember { mutableIntStateOf(0) }
                LaunchedEffect(state.word) { state.word?.let { last = it } }
                Box(Modifier.align(Alignment.TopEnd).wrapContentWidth(Alignment.End, unbounded = true).offset(10.dp, (-6).dp)) {
                    androidx.compose.animation.AnimatedVisibility(state.word != null, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                        Text(tr(FriendScreen.words[state.word ?: last]), color = Color(0xFF1A1A1A), maxLines = 1, softWrap = false,
                            style = MaterialTheme.typography.labelLarge, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                .shadow(2.dp, SpeechBubble).background(Color.White, SpeechBubble)
                                .border(0.5.dp, Color.Black.copy(alpha = 0.2f), SpeechBubble)
                                .padding(start = 10.dp, end = 10.dp, top = 5.dp, bottom = 5.dp + bubbleTail))
                    }
                }
            }
            // The note takes its room from the gaps, so that the pet doesn't move.
            val cantConnect = !state.fits && !state.old
            val gap = if (cantConnect) 3.dp else 6.dp
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(state.title, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (cantConnect) {
                            val ink = noMatchColor()
                            BasicText(tr(R.string.devices_don_t_match), Modifier.height(12.dp), maxLines = 1, color = { ink },
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, lineHeight = 1.em),
                                autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 11.sp, stepSize = 0.5.sp))
                        }
                    }
                    Icon(Icons.AutoMirrored.Rounded.Help, tr(R.string.what_to_do_now),
                        Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onCard).size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.local != null) {
                    if (hasSmallButtons(state.local)) key(state.local.id) { SmallButtons(state.local, enabled = !state.waiting) }
                    else Text(tr(R.string.tap_its_screen_to_play_it), style = MaterialTheme.typography.bodySmall)
                }
                else if (state.old) Text(tr(R.string.friend_needs_latest), style = MaterialTheme.typography.bodySmall)
                else Words()
            }
        }
    }
}

/** Whether the card has the other toy's A, B and C: not the Smart's, which is played on its screen (iOS FriendScreen.localHasButtons). */
internal fun hasSmallButtons(toy: TamaDevice) = toy.family != Family.SMART && !toy.isDesigner

/**
 * This phone's other toy played from the card, without leaving the one on screen (iOS SmallButtons).
 * Flat on purpose, to tell them from the page's own buttons.
 */
@Composable
private fun SmallButtons(toy: TamaDevice, enabled: Boolean) {
    val c = remember(toy.id) { Gallery.controller(toy) as? TamaController } ?: return
    val haptics = LocalHapticFeedback.current
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf("A", "B", "C").forEachIndexed { button, letter ->
            var pressed by remember { mutableStateOf(false) }
            val tint = Settings.buttonArgb(toy.id, button)?.takeIf { Premium.isPremium }?.let { Color(it) }
            val back = tint ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
            val label = toy.title + ", " + tr(R.string.button_x, letter)
            Box(Modifier.size(46.dp).graphicsLayer { val s = if (pressed) 0.88f else 1f; scaleX = s; scaleY = s; alpha = if (enabled) 1f else 0.45f }
                .background(back, CircleShape)
                .semantics {
                    contentDescription = label
                    role = Role.Button
                    if (!enabled) disabled()
                    onClick { if (enabled) c.tapKey(button); enabled }
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false).consume()
                        pressed = true
                        if (Settings.haptics) haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                        Friends.touched()
                        c.press(button)
                        // Also let go of when the card goes away under the finger.
                        try { waitForUpOrCancellation()?.consume() } finally { pressed = false; c.release(button) }
                    }
                })
        }
    }
}

@Composable
private fun Words() {
    var said by remember { mutableStateOf<Int?>(null) }
    var count by remember { mutableIntStateOf(0) }
    // Lit for a moment: it was sent.
    LaunchedEffect(count) { kotlinx.coroutines.delay(1000); said = null }
    FriendScreen.words.chunked(3).forEachIndexed { row, words ->
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            words.forEachIndexed { column, word ->
                val index = row * 3 + column
                val back by animateColorAsState(if (said == index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), label = "word")
                val ink = if (said == index) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                Box(Modifier.weight(1f).height(29.dp).clip(CircleShape).background(back)
                    .clickable(role = Role.Button) { FriendScreen.send(index); said = index; count++ }
                    .padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                    BasicText(tr(word), maxLines = 1, color = { ink },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 12.sp, stepSize = 0.5.sp))
                }
            }
        }
    }
}

/** "Devices don't match": orange that reads well on light and dark (iOS Color.noMatch). */
@Composable
internal fun noMatchColor() = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFFFF9F0A) else Color(0xFFA84A00)

private val bubbleTail = 7.dp

/** A speech bubble whose tail, at the bottom left, points at the friend's toy (iOS SpeechBubble). */
private object SpeechBubble : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val bottom = size.height - bubbleTail.toPx()
        val body = Path().apply { addRoundRect(RoundRect(Rect(0f, 0f, size.width, bottom), CornerRadius(10.dp.toPx()))) }
        val tail = Path().apply {
            moveTo(11.dp.toPx(), bottom - 3.dp.toPx())
            lineTo(9.dp.toPx(), size.height)
            lineTo(22.dp.toPx(), bottom - 3.dp.toPx())
            close()
        }
        Outline.Generic(Path.combine(PathOperation.Union, body, tail))
    }
}
