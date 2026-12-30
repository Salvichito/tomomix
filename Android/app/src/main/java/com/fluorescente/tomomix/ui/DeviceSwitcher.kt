package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.collectAsState
import com.fluorescente.tomomix.core.Gallery
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.VideogameAsset
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fluorescente.tomomix.core.DeviceRefresh
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.HeartsFillStatus
import com.fluorescente.tomomix.core.PetCalls
import com.fluorescente.tomomix.core.ScreenFrame
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** From this many devices the page dots get the "All Devices" grid button (same number as iOS). */
const val DEVICE_SWITCHER_THRESHOLD = 5

/** About how wide PageDotsRow is, so a side-by-side page can keep its screen clear of it. */
fun pageDotsWidth(count: Int): Dp = when {
    count < 2 -> 0.dp
    else -> (if (count > 12) 8.dp else 12.dp) * count + (if (count >= DEVICE_SWITCHER_THRESHOLD) 48.dp else 0.dp)
}

/**
 * The page dots, plus (from 5 devices) a grid button right after them that
 * opens [DeviceSwitcherSheet]. Same colors as the dots; 48 dp touch target.
 */
@Composable
fun PageDotsRow(count: Int, current: Int, hollowFrom: Int = count, onOpenSwitcher: () -> Unit) {
    // One dot per page. Pages from hollowFrom on are synced pets that need a ROM here: hollow dots
    // (iOS PageDotsWithSwitcher does the same).
    if (count < 2) { Box(Modifier.size(1.dp)); return }
    val many = count > 12
    val switcher = count >= DEVICE_SWITCHER_THRESHOLD
    // The grid's 48 dp tap target is wider than its 18 dp icon, leaving
    // 15 dp of empty space after it, so the row looked shifted left. Nudge
    // it by half that so the visible dots + icon are centered (iOS does the same).
    Row(Modifier.offset(x = if (switcher) 7.5.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(if (many) 4.dp else 6.dp)) {
            repeat(count) { i ->
                val dot = if (many) (if (i == current) 6.dp else 4.dp) else (if (i == current) 8.dp else 6.dp)
                if (i >= hollowFrom) Box(Modifier.align(Alignment.CenterVertically).size(dot).border(1.5.dp, pageDotColor(i == current), CircleShape))
                else Box(Modifier.align(Alignment.CenterVertically).size(dot).background(pageDotColor(i == current), CircleShape))
            }
        }
        if (switcher) {
            IconButton(onOpenSwitcher, Modifier.size(48.dp).padding(start = 0.dp)) {
                Icon(Icons.Rounded.GridView, tr(R.string.all_devices), Modifier.size(18.dp), tint = pageDotColor(true))
            }
        }
    }
}

/**
 * "Devices": every owned device as a card in gallery order; a tap jumps
 * straight to it. Cards show each device's last saved frame (the same PNG
 * the widget uses), read again only when one is replaced, so nothing is
 * drawn per frame. Opening it, or the refresh button, catches every pet up
 * first ([Gallery.refreshDevices]): a spinner while one is still at it, a
 * bell on the ones calling. iOS: DeviceSwitcherView.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceSwitcherSheet(
    devices: List<TamaDevice>,
    selectedId: String?,
    onPick: (TamaDevice) -> Unit,
    onRearrange: () -> Unit,
    onDismiss: () -> Unit,
    missing: List<com.fluorescente.tomomix.core.Sync.MissingPet> = emptyList(),
    onPickMissing: (com.fluorescente.tomomix.core.Sync.MissingPet) -> Unit = {},
    archivedCount: Int = 0,
    onShowArchived: () -> Unit = {},
    onRefresh: (DeviceRefresh.Reason) -> Unit = {},
    onFillHearts: () -> Unit = {},
    onPremium: () -> Unit = {},
    /** "⏸ All" / "▶ All", last: ▶ when every pet is paused. iOS: same. */
    allPaused: Boolean = false,
    onPauseAll: () -> Unit = {},
    onResumeAll: () -> Unit = {},
    /** The + square after the last card. */
    onAdd: () -> Unit = {},
    /** Holding a card offers Delete; called once that's confirmed. */
    onDelete: (TamaDevice) -> Unit = {},
) {
    var deleting by remember { mutableStateOf<TamaDevice?>(null) }
    // What Pause All / Resume All just did, until the drawer reopens; also redraws the cards' pause marks.
    var pausedNow by remember { mutableStateOf<Boolean?>(null) }
    var frames by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    val pictures by DeviceRefresh.pictures.collectAsState()
    val working by DeviceRefresh.working.collectAsState()
    val calling by PetCalls.ids.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        // Once the drawer is up, so its animation stays smooth.
        delay(450)
        onRefresh(DeviceRefresh.Reason.OPENED)
        // Left open: again every minute, unless still at it or the app isn't in front.
        while (true) {
            delay(60_000)
            if (DeviceRefresh.working.value.isEmpty() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                onRefresh(DeviceRefresh.Reason.TIMER)
            }
        }
    }
    DisposableEffect(Unit) { onDispose { Gallery.returnLentPage() } }
    LaunchedEffect(devices, pictures) {
        frames = withContext(Dispatchers.IO) {
            devices.mapNotNull { d ->
                val f = Paths.frame(d.id)
                if (!f.exists()) null else BitmapFactory.decodeFile(f.path)?.let { d.id to it.asImageBitmap() }
            }.toMap()
        }
    }
    deleting?.let { d -> DeleteDeviceDialog(d, { deleting = null }) { onDelete(d) } }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(R.string.devices), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton({ onRefresh(DeviceRefresh.Reason.BUTTON) }, enabled = working.isEmpty()) {
                    Icon(Icons.Rounded.Refresh, tr(R.string.refresh))
                }
                TextButton(onRearrange) { Text(tr(R.string.rearrange)) }
            }
            LazyVerticalGrid(
                GridCells.Adaptive(104.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                items(devices, key = { it.id + "/" + pausedNow }) { d ->
                    SwitcherCard(d, frames[d.id], d.id == selectedId, d.id in calling, d.id in working, onDelete = { deleting = d }) { onPick(d) }
                }
                items(missing, key = { "sync-missing:" + it.device.id }) { m ->
                    MissingSwitcherCard(m) { onPickMissing(m) }
                }
                item(key = "add-device") { AddSwitcherCard(onAdd) }
                // Archived pets aren't cards: one button opens their list (iOS: same). Next to it,
                // "Fill Every Heart"; below it where they don't fit on one line.
                item(key = "bottom-buttons", span = { GridItemSpan(maxLineSpan) }) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                        if (archivedCount > 0) OutlinedButton(onShowArchived) {
                            Icon(Icons.Rounded.Inventory2, null, Modifier.size(18.dp))
                            Text(tr(R.string.archived_count, archivedCount), Modifier.padding(start = 8.dp))
                        }
                        FillHeartsButton(onFillHearts, onPremium)
                        val paused = pausedNow ?: allPaused
                        val pauseLabel = tr(if (paused) R.string.resume_all else R.string.pause_all)
                        OutlinedButton(
                            { if (paused) onResumeAll() else onPauseAll(); pausedNow = !paused },
                            Modifier.semantics { contentDescription = pauseLabel },
                        ) {
                            Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, Modifier.size(18.dp))
                            Text(tr(R.string.all_short), Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        }
    }
}

/** The last square: add another device, as in ⋯. iOS: addCard. */
@Composable
private fun AddSwitcherCard(onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(shape).clickable(role = Role.Button, onClick = onClick),
    ) {
        Surface(
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Add, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        Text(
            tr(R.string.add_a_device), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
        )
    }
}

/** "Fill Every Heart" (Premium): asks first, spins while at it, then says who was left out. iOS: same. */
@Composable
private fun FillHeartsButton(onFill: () -> Unit, onPremium: () -> Unit) {
    val filling by HeartsFillStatus.running.collectAsState()
    val result by HeartsFillStatus.result.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { HeartsFillStatus.dismiss() } }
    val premium = Premium.isPremium
    val label = tr(if (premium) R.string.fill_every_heart else R.string.fill_every_heart_premium)
    OutlinedButton(
        { if (premium) confirm = true else onPremium() },
        Modifier.semantics { if (!filling) contentDescription = label },
        enabled = !filling,
    ) {
        if (filling) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else Icon(if (premium) Icons.Rounded.Favorite else Icons.Rounded.Star, null, Modifier.size(18.dp))
        Text(tr(if (filling) R.string.filling_hearts else R.string.all_short), Modifier.padding(start = 8.dp))
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(tr(R.string.dont_be_lazy)) },
        text = { Text(tr(R.string.fill_every_heart_msg)) },
        confirmButton = { TextButton({ confirm = false; onFill() }) { Text(tr(R.string.fill_them_anyway)) } },
        dismissButton = { TextButton({ confirm = false }) { Text(tr(R.string.fill_hearts_myself)) } },
    )
    result?.let { r ->
        val lines = listOfNotNull(
            if (r.skipped > 0) tr(R.string.hearts_skipped_count, r.skipped) else null,
            if (r.waiting > 0) tr(R.string.hearts_waiting_count, r.waiting) else null,
        )
        AlertDialog(
            onDismissRequest = { HeartsFillStatus.dismiss() },
            title = { Text(tr(R.string.hearts_filled_count, r.filled)) },
            text = { Text(lines.joinToString("\n\n")) },
            confirmButton = { TextButton({ HeartsFillStatus.dismiss() }) { Text(tr(R.string.ok)) } },
        )
    }
}

/** A synced pet that isn't playable here yet: faded, dashed, "Needs ROM" when this device has no ROM for it. */
@Composable
private fun MissingSwitcherCard(m: com.fluorescente.tomomix.core.Sync.MissingPet, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val faded = MaterialTheme.colorScheme.onSurfaceVariant
    val romHere = m.hasRomHere
    val label = m.title + ", " + (if (romHere) tr(R.string.sync_not_on_this_device) else tr(R.string.sync_needs_rom))
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(shape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).alpha(0.8f)
                .background(faded.copy(alpha = 0.08f), shape)
                .drawBehind {
                    drawRoundRect(faded, cornerRadius = CornerRadius(16.dp.toPx()),
                        style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
                },
        ) {
            Icon(if (romHere) Icons.Rounded.AddCircleOutline else Icons.Rounded.Memory, null, Modifier.align(Alignment.Center), tint = faded)
            if (!romHere) Surface(Modifier.align(Alignment.TopEnd).padding(6.dp), shape = RoundedCornerShape(50), color = Color(0xFFFF9500)) {
                Text(tr(R.string.sync_needs_rom), Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
        Text(
            m.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
            color = faded, textAlign = TextAlign.Center, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** Families whose saved frame is only the dot matrix, with no background. */
private val DOT_FAMILIES = setOf(Family.V1, Family.T7, Family.V3)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SwitcherCard(device: TamaDevice, frame: ImageBitmap?, current: Boolean, calls: Boolean, working: Boolean, onDelete: () -> Unit, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val paused = Settings.isPaused(device.id)
    val calling = calls && !paused
    // What TalkBack adds after the name.
    val status = when {
        calling -> tr(R.string.a11y_attention_on)
        working -> tr(R.string.catching_up)
        else -> null
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(shape)
            .combinedClickable(role = Role.Button, onLongClickLabel = tr(R.string.delete), onLongClick = { menu = true }, onClick = onClick)
            .semantics {
                contentDescription = device.title; selected = current
                if (status != null) stateDescription = status
            },
    ) {
        Surface(
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = if (current) BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
            else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (frame != null && device.family in DOT_FAMILIES) {
                    // Dot screens save just the dots (transparent around
                    // them), so draw them on their own LCD, as on the play
                    // screen: readable in dark mode too. iOS saves the whole
                    // screen picture already.
                    val screen = remember(frame) { ScreenFrame(frame.asAndroidBitmap(), IntArray(0), 0, true, 0, 0) }
                    BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp).clip(RoundedCornerShape(8.dp)).clearAndSetSemantics {}) {
                        TamaScreen(device, screen, minOf(maxWidth, maxHeight), sharp = true, thumbnail = true)
                    }
                } else if (frame != null) {
                    Image(frame, null, Modifier.fillMaxSize().padding(8.dp).clip(RoundedCornerShape(8.dp)),
                        filterQuality = FilterQuality.None)
                } else {
                    Icon(if (device.family == Family.TOMOMIX) Icons.Rounded.AutoAwesome else Icons.Rounded.VideogameAsset, null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (paused) {
                    Icon(Icons.Rounded.Pause, tr(R.string.paused), tint = Color.White,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp)
                            .background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(3.dp))
                }
                if (calling) {
                    Icon(Icons.Rounded.Notifications, null, tint = Color.White,
                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp)
                            .background(Color(0xFFE53935), CircleShape).padding(4.dp))
                }
                if (working) {
                    CircularProgressIndicator(strokeWidth = 2.dp,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).size(22.dp)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), CircleShape).padding(4.dp))
                }
            }
        }
        Text(
            device.title, style = MaterialTheme.typography.labelLarge,
            fontWeight = if (current) FontWeight.ExtraBold else FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
        )
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(
                text = { Text(tr(R.string.delete), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { menu = false; onDelete() },
            )
        }
    }
}

/**
 * One device's latest screen in a small rounded tile (Settings' top card;
 * iOS SettingsView.deviceHeaderSection). Same drawing as the switcher's
 * cards, without the pause badge.
 */
@Composable
fun DeviceThumbnail(device: TamaDevice, size: Dp) {
    var frame by remember(device.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(device.id) {
        frame = withContext(Dispatchers.IO) {
            val f = Paths.frame(device.id)
            if (!f.exists()) null else BitmapFactory.decodeFile(f.path)?.asImageBitmap()
        }
    }
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.size(size).clearAndSetSemantics {}) {
        Box(contentAlignment = Alignment.Center) {
            val f = frame
            if (f != null && device.family in DOT_FAMILIES) {
                val screen = remember(f) { ScreenFrame(f.asAndroidBitmap(), IntArray(0), 0, true, 0, 0) }
                BoxWithConstraints(Modifier.fillMaxSize().padding(5.dp).clip(RoundedCornerShape(6.dp))) {
                    TamaScreen(device, screen, minOf(maxWidth, maxHeight), sharp = true, thumbnail = true)
                }
            } else if (f != null) {
                Image(f, null, Modifier.fillMaxSize().padding(5.dp).clip(RoundedCornerShape(6.dp)),
                    filterQuality = FilterQuality.None)
            } else {
                Icon(if (device.family == Family.TOMOMIX) Icons.Rounded.AutoAwesome else Icons.Rounded.VideogameAsset, null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The pets the player archived (Premium): paused and off the pages. Restore brings one back to the
 * end of the pages, still paused; Delete is the same as Settings' delete. Opened from ⋯, the
 * Devices grid, or the welcome screen when every pet is archived. iOS: ArchivedDevicesView.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedSheet(onDismiss: () -> Unit) {
    val archived by Gallery.archived.collectAsState()
    var deleting by remember { mutableStateOf<TamaDevice?>(null) }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Text(tr(R.string.archived), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp))
            if (archived.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Inventory2, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(tr(R.string.no_archived_devices), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
                }
            } else {
                LazyColumn {
                    listItems(archived, key = { it.id }) { d ->
                        TomoListItem(
                            headlineContent = { Text(d.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { Box(Modifier.alpha(0.75f)) { DeviceThumbnail(d, 52.dp) } },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    FilledTonalButton({ Gallery.restore(d); onDismiss() }) { Text(tr(R.string.restore)) }
                                    IconButton({ deleting = d }) { Icon(Icons.Rounded.DeleteOutline, tr(R.string.delete)) }
                                }
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                    }
                    item(key = "footer") {
                        Text(tr(R.string.archived_footer), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                    }
                }
            }
        }
    }
    deleting?.let { d -> DeleteDeviceDialog(d, { deleting = null }) { Gallery.remove(d) } }
}

/** Asks before deleting a device from the Devices grid or the Archived list. */
@Composable
private fun DeleteDeviceDialog(d: TamaDevice, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val tomomix = d.family == Family.TOMOMIX
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (tomomix) tr(R.string.delete_your_tomomix) else tr(R.string.delete_x, d.title)) },
        text = { Text(if (tomomix) tr(R.string.your_tomomix_and_its_progress_will_be_go) else tr(R.string.this_deletes_its_firmware_and_save_data)) },
        confirmButton = {
            TextButton({ onDismiss(); onDelete() }) { Text(tr(R.string.delete), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr(R.string.cancel)) } },
    )
}
