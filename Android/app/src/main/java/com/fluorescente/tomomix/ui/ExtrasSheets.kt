package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.core.Downloads
import com.fluorescente.tomomix.core.Figures
import com.fluorescente.tomomix.core.SmartCard
import com.fluorescente.tomomix.core.SmartCards
import com.fluorescente.tomomix.core.TamaController
import com.fluorescente.tomomix.core.TamaFigure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val clear @Composable get() = ListItemDefaults.colors(containerColor = Color.Transparent)

/** Gotchi Figures (Tama-Go): plug one in, import more, delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FigureSheet(c: TamaController, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var figures by remember { mutableStateOf(Figures.all()) }
    var plugged by remember { mutableStateOf(Figures.pluggedId(c.device.id)) }
    var message by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<TamaFigure?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { Figures.import(ctx, uri) } }
                .onSuccess { f ->
                    figures = Figures.all()
                    // Re-importing the plugged one: the Tama gets the new copy.
                    if (f.id == plugged) { c.plugFigure(null); c.plugFigure(f) }
                }
                .onFailure { message = it.message }
        }
    }
    fun plug(f: TamaFigure?) { c.plugFigure(f); plugged = f?.id }

    ModalBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 16.dp).navigationBarsPadding()) {
            Text(tr(R.string.figure), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            Text(tr(R.string.plug_a_gotchi_figure_into_x_use_your_own, c.device.title),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp))
            TomoListItem(headlineContent = { Text(tr(R.string.none)) },
                trailingContent = { if (plugged == null) Icon(Icons.Rounded.Check, tr(R.string.plugged_in)) },
                modifier = Modifier.clickable { plug(null) }, colors = clear)
            figures.forEach { f ->
                TomoListItem(
                    headlineContent = { Text(f.name) },
                    leadingContent = { Box(Modifier.heightIn(min = 24.dp), contentAlignment = Alignment.Center) {
                        if (plugged == f.id) Icon(Icons.Rounded.Check, tr(R.string.plugged_in), tint = MaterialTheme.colorScheme.primary) } },
                    trailingContent = { IconButton({ deleting = f }) { Icon(Icons.Rounded.Delete, tr(R.string.delete_x_2, f.name)) } },
                    modifier = Modifier.clickable { plug(f) }, colors = clear,
                )
            }
            FilledTonalButton({ picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                Icon(Icons.Rounded.Add, null); Text(tr(R.string.import_a_figure))
            }
        }
    }
    message?.let { m -> AlertDialog({ message = null }, confirmButton = { TextButton({ message = null }) { Text(tr(R.string.ok)) } }, title = { Text(tr(R.string.can_t_import)) }, text = { Text(m) }) }
    deleting?.let { f ->
        AlertDialog({ deleting = null },
            confirmButton = { TextButton({
                if (plugged == f.id) plug(null)
                Figures.delete(f); figures = Figures.all(); deleting = null
            }) { Text(tr(R.string.delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text(tr(R.string.cancel)) } },
            title = { Text(tr(R.string.delete_x, f.name)) }, text = { Text(tr(R.string.its_file_is_removed_from_tomomix_you_can)) })
    }
}

/** TamaSma Cards (Smart): put one in the slot, import more, delete. The download is in the Smart's own menu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartCardSheet(c: TamaController, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cards by remember { mutableStateOf(SmartCards.all()) }
    var inserted by remember { mutableStateOf(SmartCards.insertedId(c.device.id)) }
    var message by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<SmartCard?>(null) }
    fun insert(card: SmartCard?) { c.insertCard(card); inserted = card?.id }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            val failed = mutableListOf<String>()
            for (uri in uris) {
                val card = withContext(Dispatchers.IO) { SmartCards.import(ctx, uri) }
                if (card == null) failed += withContext(Dispatchers.IO) { SmartCards.displayName(ctx, uri) }
                // Imported again while in the slot: the Smart gets the new copy.
                else if (card.id == inserted) insert(card)
            }
            cards = SmartCards.all()
            if (failed.isNotEmpty()) message = tr(R.string.these_files_aren_t_tamasma_cards, failed.joinToString(", "))
        }
    }

    ModalBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 16.dp).navigationBarsPadding()) {
            Text(tr(R.string.tamasma_card), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            listOf(R.string.import_your_own_dumps_of_tamasma_cards, R.string.then_on_the_smart_s_screen_hold, R.string.what_you_download_stays_after).forEach {
                Text(tr(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            }
            (listOf<SmartCard?>(null) + cards).forEach { card ->
                TomoListItem(
                    headlineContent = { Text(card?.id ?: tr(R.string.no_card)) },
                    leadingContent = { Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        if (inserted == card?.id) Icon(Icons.Rounded.Check, tr(R.string.plugged_in), tint = MaterialTheme.colorScheme.primary) } },
                    trailingContent = if (card == null) null else {
                        { IconButton({ deleting = card }) { Icon(Icons.Rounded.Delete, tr(R.string.delete_x_2, card.id)) } }
                    },
                    modifier = Modifier.clickable { insert(card) }, colors = clear,
                )
            }
            FilledTonalButton({ picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                Icon(Icons.Rounded.Add, null); Text(tr(R.string.import_cards), Modifier.padding(start = 8.dp))
            }
        }
    }
    message?.let { m -> AlertDialog({ message = null }, confirmButton = { TextButton({ message = null }) { Text(tr(R.string.ok)) } }, title = { Text(tr(R.string.can_t_import)) }, text = { Text(m) }) }
    deleting?.let { card ->
        AlertDialog({ deleting = null },
            confirmButton = { TextButton({
                if (inserted == card.id) insert(null)
                SmartCards.delete(card); cards = SmartCards.all(); deleting = null
            }) { Text(tr(R.string.delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text(tr(R.string.cancel)) } },
            title = { Text(tr(R.string.delete_x, card.id)) }, text = { Text(tr(R.string.its_file_is_removed_from_tomomix_you_can)) })
    }
}

/** Downloads (colour Tamas): what's in each slot, add from files, clear slots. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DownloadsSheet(c: TamaController, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var categories by remember { mutableStateOf<List<Downloads.Category>?>(null) }
    var busy by remember { mutableStateOf(true) }
    var results by remember { mutableStateOf<List<Downloads.Result>?>(null) }
    var removing by remember { mutableStateOf<Downloads.Slot?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val title = c.device.title
    LaunchedEffect(reload) { busy = true; c.downloads { categories = it; busy = false } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            // The installer opens files by path: copy them in first, keeping their names.
            val folder = File(ctx.cacheDir, "DownloadImport").apply { deleteRecursively(); mkdirs() }
            val unreadable = mutableListOf<Downloads.Result>()
            val local = withContext(Dispatchers.IO) {
                uris.mapIndexedNotNull { i, uri ->
                    val name = fileName(ctx, uri)
                    runCatching {
                        val f = File(File(folder, "$i").apply { mkdirs() }, name)
                        ctx.contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
                        f
                    }.getOrElse { unreadable += Downloads.Result(name, "", null, tr(R.string.the_file_couldn_t_be_read)); null }
                }
            }
            if (local.isEmpty()) { results = unreadable; busy = false; return@launch }
            c.installDownloads(local) { r -> results = r + unreadable; folder.deleteRecursively(); reload++ }
        }
    }

    ModalBottomSheet(onDismiss, sheetState = rememberFullSheetState()) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(tr(R.string.downloads), style = MaterialTheme.typography.titleLarge)
                    if (busy) CircularWavyProgressIndicator()
                }
            }
            item {
                FilledTonalButton({ picker.launch(arrayOf("image/jpeg", "application/octet-stream", "*/*")) }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)) { Icon(Icons.Rounded.Add, null); Text(tr(R.string.add_downloads)) }
                Text(if (c.device.family == com.fluorescente.tomomix.core.Family.T18)
                        tr(R.string.choose_mymeets_item_files_txt_or_a_zip_o, title)
                    else tr(R.string.choose_download_files_jpg_or_bin_made_fo, title),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            }
            categories?.forEach { cat ->
                item(key = "h${cat.kind}") {
                    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(cat.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Text(tr(R.string.x_of_x, cat.used, cat.slots.size), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(cat.slots.filter { it.occupied }, key = { "s${it.kind}-${it.index}" }) { s ->
                    TomoListItem(
                        headlineContent = { Text(s.displayName) },
                        supportingContent = if (s.english != null && s.name.isNotEmpty() && s.name != s.displayName) ({ Text(s.name) }) else null,
                        trailingContent = { IconButton({ removing = s }, enabled = !busy) { Icon(Icons.Rounded.Delete, tr(R.string.remove_x_2, s.displayName)) } },
                        colors = clear,
                    )
                }
                item(key = "f${cat.kind}") {
                    val free = cat.slots.size - cat.used
                    Text(when (free) { 0 -> tr(R.string.full_remove_one_to_add_another); 1 -> tr(R.string.n_1_free_slot); else -> tr(R.string.x_free_slots, free) },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
                }
            }
        }
    }

    removing?.let { s ->
        AlertDialog({ removing = null },
            confirmButton = { TextButton({
                removing = null; busy = true
                c.removeDownload(s.kind, s.index) { reload++ }
            }) { Text(tr(R.string.remove), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ removing = null }) { Text(tr(R.string.cancel)) } },
            title = { Text(tr(R.string.remove_x, s.displayName)) },
            text = { Text(tr(R.string.it_s_erased_from_x_and_its_slot_becomes, title)) })
    }
    results?.let { r ->
        val ok = r.filter { it.failure == null }
        val bad = r.filter { it.failure != null }
        val head = when {
            bad.isEmpty() -> if (ok.size == 1) tr(R.string.download_added) else tr(R.string.x_downloads_added, ok.size)
            ok.isEmpty() -> tr(R.string.nothing_added)
            else -> tr(R.string.x_of_x_added, ok.size, r.size)
        }
        AlertDialog({ results = null }, confirmButton = { TextButton({ results = null }) { Text(tr(R.string.done)) } }, title = { Text(head) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(ok) { x -> Text("✓ ${x.itemName.ifEmpty { x.fileName }}" + (x.category?.let { " — $it" } ?: ""), Modifier.padding(vertical = 3.dp)) }
                    items(bad) { x -> Column(Modifier.padding(vertical = 3.dp)) {
                        Text(x.itemName.ifEmpty { x.fileName })
                        Text(x.failure.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } }
                }
            })
    }
}

private fun fileName(ctx: android.content.Context, uri: Uri): String =
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur ->
        if (cur.moveToFirst()) cur.getString(0) else null
    }?.replace('/', '-') ?: "download.bin"

/** Screen Style (first-gen Tamas): the player's own background and icon sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenStyleSheet(device: com.fluorescente.tomomix.core.TamaDevice, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val art = com.fluorescente.tomomix.core.CustomArt
    @Suppress("UNUSED_VARIABLE") val v by art.version.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    fun apply(uri: Uri?, set: (Uri) -> Unit) {
        if (uri == null) return
        scope.launch { runCatching { withContext(Dispatchers.IO) { set(uri) } }.onFailure { error = it.message ?: tr(R.string.that_image_couldn_t_be_opened) } }
    }
    val bgPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { apply(it) { u -> art.setBackground(ctx, device.modelID, u) } }
    val sheetPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { apply(it) { u -> art.setIconSheet(ctx, device.modelID, u) } }
    val bgFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { apply(it) { u -> art.setBackground(ctx, device.modelID, u) } }
    val sheetFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { apply(it) { u -> art.setIconSheet(ctx, device.modelID, u) } }
    val images = androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    // Each "Choose…" row asks where the picture comes from: the photo picker or Files (iOS menu).
    var bgMenu by remember { mutableStateOf(false) }
    var sheetMenu by remember { mutableStateOf(false) }
    val labels = IconProfiles.v1(device.modelID).map { it.displayLabel }
    val per = (labels.size + 1) / 2
    val order = tr(R.string.x_then_x, labels.take(per).joinToString(", "), labels.drop(per).joinToString(", "))

    ModalBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 16.dp).navigationBarsPadding()) {
            Text(tr(R.string.screen_style), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            Text(tr(R.string.background), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 24.dp, top = 12.dp))
            Box {
                TomoListItem(headlineContent = { Text(tr(R.string.choose_background)) }, supportingContent = { Text(tr(R.string.any_image_from_photos_or_files_it_s_crop)) },
                    modifier = Modifier.clickable { bgMenu = true }, colors = clear)
                SourceMenu(bgMenu, { bgMenu = false }, { bgPicker.launch(images) }, { bgFile.launch(arrayOf("image/*")) })
            }
            if (art.background(device.modelID) != null) TomoListItem(headlineContent = { Text(tr(R.string.reset_background), color = MaterialTheme.colorScheme.error) },
                modifier = Modifier.clickable { art.resetBackground(device.modelID) }, colors = clear)
            Text(tr(R.string.icons), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 24.dp, top = 12.dp))
            Box {
                TomoListItem(headlineContent = { Text(tr(R.string.choose_icon_sheet)) },
                    supportingContent = { Text(tr(R.string.a_single_image_with_8_equal_slots_4_acro, order)) },
                    modifier = Modifier.clickable { sheetMenu = true }, colors = clear)
                SourceMenu(sheetMenu, { sheetMenu = false }, { sheetPicker.launch(images) }, { sheetFile.launch(arrayOf("image/*")) })
            }
            if (art.icons(device.modelID) != null) TomoListItem(headlineContent = { Text(tr(R.string.reset_icons), color = MaterialTheme.colorScheme.error) },
                modifier = Modifier.clickable { art.resetIcons(device.modelID) }, colors = clear)
        }
    }
    error?.let { m -> AlertDialog({ error = null }, confirmButton = { TextButton({ error = null }) { Text(tr(R.string.ok)) } }, text = { Text(m) }) }
}

/** Photos or Files, for a "Choose…" row in Screen Style. */
@Composable
private fun SourceMenu(expanded: Boolean, onDismiss: () -> Unit, onPhotos: () -> Unit, onFiles: () -> Unit) {
    androidx.compose.material3.DropdownMenu(expanded, onDismiss) {
        androidx.compose.material3.DropdownMenuItem(
            text = { Text(tr(R.string.photos)) },
            leadingIcon = { Icon(androidx.compose.material.icons.Icons.Rounded.PhotoLibrary, null) },
            onClick = { onDismiss(); onPhotos() },
        )
        androidx.compose.material3.DropdownMenuItem(
            text = { Text(tr(R.string.files)) },
            leadingIcon = { Icon(androidx.compose.material.icons.Icons.Rounded.Folder, null) },
            onClick = { onDismiss(); onFiles() },
        )
    }
}
