package com.fluorescente.tomomix.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.core.MyMeetsParts
import com.fluorescente.tomomix.core.MyMeetsParts.Part
import com.fluorescente.tomomix.core.TamaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Pink = Color(0xFFE91E63)

/**
 * Marry a Meets/On Tama to a partner put together from the player's MyMeets parts (port of the iOS MarriageView):
 * body, face, head and back, colours, how the genes work. The steps run in the core; the page shows what to press.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarriageSheet(c: TamaController, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(MyMeetsParts.isInstalled(ctx)) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var part by remember { mutableStateOf(Part.BODY) }
    val ids = remember { mutableStateListOf(16, 16, 16, 16) }
    val pals = remember { mutableStateListOf(0, 0, 0, 0) }
    var genes by remember { mutableStateOf(0) }
    var babySex by remember { mutableStateOf(0) }
    var english by remember { mutableStateOf(c.device.modelID.startsWith("on-")) }
    var adult by remember { mutableStateOf<Boolean?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }

    fun load() {
        loaded = MyMeetsParts.load(ctx)
        if (loaded && Part.entries.any { !MyMeetsParts.usable(ids[it.ordinal], it) })
            Part.entries.forEach { p -> MyMeetsParts.choices(p).firstOrNull()?.let { ids[p.ordinal] = it } }
    }
    fun import(uri: Uri, tree: Boolean) = scope.launch {
        busy = true
        runCatching { withContext(Dispatchers.IO) { MyMeetsParts.importParts(ctx, uri, tree) } }
            .onSuccess { installed = true; load() }
            .onFailure { error = it.message }
        busy = false
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) import(uri, true) }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) import(uri, false) }
    LaunchedEffect(Unit) {
        adult = c.tamaStage()?.let { it >= 4 }
        if (installed) load()
    }

    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Marriage", style = MaterialTheme.typography.titleLarge, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            if (!installed || !loaded) {
                Icon(Icons.Rounded.Favorite, null, tint = Pink, modifier = Modifier.size(56.dp).padding(top = 8.dp))
                Text("Marry your ${c.device.title} to a partner you design", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp))
                Text("This uses the character parts from MyMeets. Choose your MyMeets folder (or its .zip). Only the character files are copied into the app.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
                Button({ folderPicker.launch(null) }, enabled = !busy) { Icon(Icons.Rounded.FolderOpen, null); Text("  Choose MyMeets Folder…") }
                TextButton({ zipPicker.launch(arrayOf("application/zip", "*/*")) }, enabled = !busy) { Text("Choose a .zip instead") }
            } else {
                val preview = MyMeetsParts.partnerImage(ids.toList(), pals.toList())
                Box(Modifier.size(200.dp).background(Pink.copy(alpha = 0.08f), RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                    preview?.let { Image(it.asImageBitmap(), "Partner preview", Modifier.size(176.dp), filterQuality = FilterQuality.None) }
                }
                OutlinedButton({
                    Part.entries.forEach { p ->
                        MyMeetsParts.choices(p).randomOrNull()?.let { ids[p.ordinal] = it }
                        pals[p.ordinal] = if (MyMeetsParts.colorable(ids[p.ordinal], p)) (0 until MyMeetsParts.paletteCount).random() else 0
                    }
                }, Modifier.padding(top = 12.dp)) { Icon(Icons.Rounded.Casino, null); Text("  Surprise Me") }

                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    Part.entries.forEachIndexed { i, p ->
                        SegmentedButton(part == p, { part = p }, SegmentedButtonDefaults.itemShape(i, Part.entries.size)) { Text(p.title) }
                    }
                }
                val choices = MyMeetsParts.choices(part)
                LazyVerticalGrid(GridCells.Adaptive(60.dp), Modifier.fillMaxWidth().height(270.dp).padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(choices) { id ->
                        val selected = ids[part.ordinal] == id
                        Box(Modifier.size(60.dp)
                            .background(if (selected) Pink.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .border(BorderStroke(2.dp, if (selected) Pink else Color.Transparent), RoundedCornerShape(10.dp))
                            .clickable {
                                ids[part.ordinal] = id
                                if (!MyMeetsParts.colorable(id, part)) pals[part.ordinal] = 0
                            }, contentAlignment = Alignment.Center) {
                            MyMeetsParts.partImage(id, part, if (selected) pals[part.ordinal] else 0)?.let {
                                Image(it.asImageBitmap(), "${part.title} $id", Modifier.size(56.dp), filterQuality = FilterQuality.None)
                            }
                        }
                    }
                }
                if (MyMeetsParts.colorable(ids[part.ordinal], part)) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        (0 until MyMeetsParts.paletteCount).forEach { i ->
                            val selected = pals[part.ordinal] == i
                            Box(Modifier.size(30.dp).background(Color(MyMeetsParts.swatch(i)), CircleShape)
                                .border(if (selected) 3.dp else 1.dp, if (selected) Pink else Color.Gray.copy(alpha = 0.4f), CircleShape)
                                .clickable { pals[part.ordinal] = i })
                        }
                    }
                }

                Text("Genes", style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth().padding(top = 20.dp))
                listOf("Like a normal marriage", "Baby grows into this partner", "Random").forEachIndexed { i, label ->
                    Row(Modifier.fillMaxWidth().clickable { genes = i }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(genes == i, { genes = i }); Text(label)
                    }
                }
                Text("Baby", style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    listOf("Boy", "Girl").forEachIndexed { i, l -> SegmentedButton(babySex == i, { babySex = i }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(l) } }
                }
                Text("Partner speaks", style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    listOf("English", "Japanese").forEachIndexed { i, l -> SegmentedButton(english == (i == 0), { english = i == 0 }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(l) } }
                }
                val note = when {
                    !c.canMarry -> "${c.device.title} is paused. Resume it to marry."
                    adult == false -> "Your ${c.device.title} needs to be grown up to marry."
                    else -> "Tap Marry, then follow the steps on your ${c.device.title}'s page."
                }
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                Button({
                    if (c.beginMarriage(ids.toList(), pals.toList(), babySex, english, genes)) onDismiss()
                }, Modifier.fillMaxWidth().padding(top = 12.dp), enabled = c.canMarry && adult == true) {
                    Icon(Icons.Rounded.Favorite, null); Text("  Marry")
                }
                FilledTonalButton({ if (c.beginMarriage(ids.toList(), pals.toList(), babySex, english, genes, from = 2)) onDismiss() },
                    Modifier.fillMaxWidth().padding(top = 8.dp), enabled = c.canMarry) { Text("Bring It Home") }
                Text("If your ${c.device.title} is still out from an earlier try, bring it home here: then choose GO BACK? → YES on it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton({ folderPicker.launch(null) }) { Text("Another MyMeets Folder…") }
                    TextButton({ confirmRemove = true }) { Text("Remove Parts", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    error?.let { AlertDialog({ error = null }, confirmButton = { TextButton({ error = null }) { Text("OK") } }, title = { Text("Couldn't Add the Parts") }, text = { Text(it) }) }
    if (confirmRemove) AlertDialog({ confirmRemove = false },
        confirmButton = { TextButton({ MyMeetsParts.remove(ctx); installed = false; loaded = false; confirmRemove = false }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirmRemove = false }) { Text("Cancel") } },
        title = { Text("Remove the MyMeets parts?") },
        text = { Text("They're deleted from this app. You can add them again from your MyMeets folder.") })
}

/** What to do on the Tama while a marriage is going on (port of the iOS MarriageBanner). */
@Composable
fun MarriageBanner(c: TamaController, m: TamaController.Marriage) {
    val (title, detail) = when (m.state) {
        1 -> "On your ${c.device.title}: CONNECTION → APP → VISIT" to "Your ${c.device.title} needs to be grown up. Keep this page open."
        2 -> "Your ${c.device.title} is visiting…" to null
        3, 4 -> "Press a button on your ${c.device.title}, then GO BACK? → YES" to (if (m.bringHomeOnly) "It comes home as soon as it connects." else "It comes home married.")
        5 -> "Getting married…" to null
        6 -> "Coming home…" to null
        7 -> (if (m.bringHomeOnly) "Your ${c.device.title} is home" else "Married!") to (if (m.bringHomeOnly) null else "Your ${c.device.title} is on its way home with good news.")
        else -> "The connection was lost" to "Your ${c.device.title} may still be out. On it, choose GO BACK? → YES again, then try again."
    }
    Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, modifier = Modifier.padding(horizontal = 24.dp).width(360.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
            if (m.state == 5) LinearProgressIndicator({ m.progress / 100f }, Modifier.fillMaxWidth().padding(top = 8.dp), color = Pink)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End) {
                when (m.state) {
                    8 -> {
                        TextButton({ c.retryMarriage(m.bringHomeOnly) }) { Text("Try Again") }
                        if (!m.bringHomeOnly) TextButton({ c.retryMarriage(true) }) { Text("Just Bring It Home") }
                        Spacer(Modifier.weight(1f))
                        TextButton({ c.cancelMarriage() }) { Text("Close") }
                    }
                    7 -> TextButton({ c.dismissMarriage() }) { Text("OK") }
                    1, 3, 4 -> TextButton({ c.cancelMarriage() }) { Text("Cancel") }
                }
            }
        }
    }
}
