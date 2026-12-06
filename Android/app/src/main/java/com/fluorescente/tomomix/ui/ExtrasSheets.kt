package com.fluorescente.tomomix.ui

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
            Text("Figure", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            Text("Plug a Gotchi Figure into ${c.device.title}. Use your own dumps of figures you own.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp))
            ListItem(headlineContent = { Text("None") },
                trailingContent = { if (plugged == null) Icon(Icons.Rounded.Check, "Plugged in") },
                modifier = Modifier.clickable { plug(null) }, colors = clear)
            figures.forEach { f ->
                ListItem(
                    headlineContent = { Text(f.name) },
                    leadingContent = { Box(Modifier.heightIn(min = 24.dp), contentAlignment = Alignment.Center) {
                        if (plugged == f.id) Icon(Icons.Rounded.Check, "Plugged in", tint = MaterialTheme.colorScheme.primary) } },
                    trailingContent = { IconButton({ deleting = f }) { Icon(Icons.Rounded.Delete, "Delete ${f.name}") } },
                    modifier = Modifier.clickable { plug(f) }, colors = clear,
                )
            }
            FilledTonalButton({ picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                Icon(Icons.Rounded.Add, null); Text("  Import a Figure…")
            }
        }
    }
    message?.let { m -> AlertDialog({ message = null }, confirmButton = { TextButton({ message = null }) { Text("OK") } }, title = { Text("Can't import") }, text = { Text(m) }) }
    deleting?.let { f ->
        AlertDialog({ deleting = null },
            confirmButton = { TextButton({
                if (plugged == f.id) plug(null)
                Figures.delete(f); figures = Figures.all(); deleting = null
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
            title = { Text("Delete ${f.name}?") }, text = { Text("Its file is removed from Tomomix. You can import it again later.") })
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
                    }.getOrElse { unreadable += Downloads.Result(name, "", null, "The file couldn't be read."); null }
                }
            }
            if (local.isEmpty()) { results = unreadable; busy = false; return@launch }
            c.installDownloads(local) { r -> results = r + unreadable; folder.deleteRecursively(); reload++ }
        }
    }

    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Downloads", style = MaterialTheme.typography.titleLarge)
                    if (busy) CircularWavyProgressIndicator()
                }
            }
            item {
                FilledTonalButton({ picker.launch(arrayOf("image/jpeg", "application/octet-stream", "*/*")) }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)) { Icon(Icons.Rounded.Add, null); Text("  Add Downloads…") }
                Text(if (c.device.family == com.fluorescente.tomomix.core.Family.T18)
                        "Choose MyMeets item files (.txt, or a .zip of them) for the Meets or On. Each goes into the first free slot of its kind. $title is backed up first."
                    else "Choose download files (.jpg or .bin) made for the $title. For a set that comes in several parts, select all the parts together. $title is backed up first.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            }
            categories?.forEach { cat ->
                item(key = "h${cat.kind}") {
                    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(cat.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Text("${cat.used} of ${cat.slots.size}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(cat.slots.filter { it.occupied }, key = { "s${it.kind}-${it.index}" }) { s ->
                    ListItem(
                        headlineContent = { Text(s.displayName) },
                        supportingContent = if (s.english != null && s.name.isNotEmpty() && s.name != s.displayName) ({ Text(s.name) }) else null,
                        trailingContent = { IconButton({ removing = s }, enabled = !busy) { Icon(Icons.Rounded.Delete, "Remove ${s.displayName}") } },
                        colors = clear,
                    )
                }
                item(key = "f${cat.kind}") {
                    val free = cat.slots.size - cat.used
                    Text(when (free) { 0 -> "Full — remove one to add another"; 1 -> "1 free slot"; else -> "$free free slots" },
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
            }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
            title = { Text("Remove ${s.displayName}?") },
            text = { Text("It's erased from $title and its slot becomes free. $title is backed up first, and you can add it again from its file.") })
    }
    results?.let { r ->
        val ok = r.filter { it.failure == null }
        val bad = r.filter { it.failure != null }
        val head = when {
            bad.isEmpty() -> if (ok.size == 1) "Download Added" else "${ok.size} Downloads Added"
            ok.isEmpty() -> "Nothing Added"
            else -> "${ok.size} of ${r.size} Added"
        }
        AlertDialog({ results = null }, confirmButton = { TextButton({ results = null }) { Text("Done") } }, title = { Text(head) },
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
        scope.launch { runCatching { withContext(Dispatchers.IO) { set(uri) } }.onFailure { error = it.message ?: "That image couldn't be opened." } }
    }
    val bgPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { apply(it) { u -> art.setBackground(ctx, device.modelID, u) } }
    val sheetPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { apply(it) { u -> art.setIconSheet(ctx, device.modelID, u) } }
    val images = androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val labels = IconProfiles.v1(device.modelID).map { it.label }
    val per = (labels.size + 1) / 2
    val order = labels.take(per).joinToString(", ") + ", then " + labels.drop(per).joinToString(", ")

    ModalBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 16.dp).navigationBarsPadding()) {
            Text("Screen Style", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            Text("Background", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 24.dp, top = 12.dp))
            ListItem(headlineContent = { Text("Choose Background") }, supportingContent = { Text("Any image. It's cropped to a square.") },
                modifier = Modifier.clickable { bgPicker.launch(images) }, colors = clear)
            if (art.background(device.modelID) != null) ListItem(headlineContent = { Text("Reset Background", color = MaterialTheme.colorScheme.error) },
                modifier = Modifier.clickable { art.resetBackground(device.modelID) }, colors = clear)
            Text("Icons", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 24.dp, top = 12.dp))
            ListItem(headlineContent = { Text("Choose Icon Sheet") },
                supportingContent = { Text("A single image with 8 equal slots, 4 across and 2 down, in this order: $order. A transparent PNG works best.") },
                modifier = Modifier.clickable { sheetPicker.launch(images) }, colors = clear)
            if (art.icons(device.modelID) != null) ListItem(headlineContent = { Text("Reset Icons", color = MaterialTheme.colorScheme.error) },
                modifier = Modifier.clickable { art.resetIcons(device.modelID) }, colors = clear)
        }
    }
    error?.let { m -> AlertDialog({ error = null }, confirmButton = { TextButton({ error = null }) { Text("OK") } }, text = { Text(m) }) }
}
