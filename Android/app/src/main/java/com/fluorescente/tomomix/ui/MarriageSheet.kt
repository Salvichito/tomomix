package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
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
            Text(tr(R.string.marriage_2), style = MaterialTheme.typography.titleLarge, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            if (!installed || !loaded) {
                Icon(Icons.Rounded.Favorite, null, tint = Pink, modifier = Modifier.size(56.dp).padding(top = 8.dp))
                Text(tr(R.string.marry_your_x_to_a_partner_you_design, c.device.title), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp))
                Text(tr(R.string.this_uses_the_character_parts_from_mymee),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
                Button({ folderPicker.launch(null) }, enabled = !busy) { Icon(Icons.Rounded.FolderOpen, null); Text(tr(R.string.choose_mymeets_folder)) }
                TextButton({ zipPicker.launch(arrayOf("application/zip", "*/*")) }, enabled = !busy) { Text(tr(R.string.choose_a_zip_instead)) }
            } else {
                val preview = MyMeetsParts.partnerImage(ids.toList(), pals.toList())
                Box(Modifier.size(200.dp).background(Pink.copy(alpha = 0.08f), RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                    preview?.let { Image(it.asImageBitmap(), tr(R.string.partner_preview), Modifier.size(176.dp), filterQuality = FilterQuality.None) }
                }
                OutlinedButton({
                    Part.entries.forEach { p ->
                        MyMeetsParts.choices(p).randomOrNull()?.let { ids[p.ordinal] = it }
                        pals[p.ordinal] = if (MyMeetsParts.colorable(ids[p.ordinal], p)) (0 until MyMeetsParts.paletteCount).random() else 0
                    }
                }, Modifier.padding(top = 12.dp)) { Icon(Icons.Rounded.Casino, null); Text(tr(R.string.surprise_me)) }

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

                Text(tr(R.string.genes), style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth().padding(top = 20.dp))
                listOf(tr(R.string.like_a_normal_marriage), tr(R.string.baby_grows_into_this_partner), tr(R.string.random)).forEachIndexed { i, label ->
                    Row(Modifier.fillMaxWidth().clickable { genes = i }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(genes == i, { genes = i }); Text(label)
                    }
                }
                Text(tr(R.string.baby), style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    listOf(tr(R.string.boy), tr(R.string.girl)).forEachIndexed { i, l -> SegmentedButton(babySex == i, { babySex = i }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(l) } }
                }
                Text(tr(R.string.partner_speaks), style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    listOf(tr(R.string.english), tr(R.string.japanese)).forEachIndexed { i, l -> SegmentedButton(english == (i == 0), { english = i == 0 }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(l) } }
                }
                val note = when {
                    !c.canMarry -> tr(R.string.x_is_paused_resume_it_to_marry, c.device.title)
                    adult == false -> tr(R.string.your_x_needs_to_be_grown_up_to_marry, c.device.title)
                    else -> tr(R.string.tap_marry_then_follow_the_steps_on_your, c.device.title)
                }
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                Button({
                    if (c.beginMarriage(ids.toList(), pals.toList(), babySex, english, genes)) onDismiss()
                }, Modifier.fillMaxWidth().padding(top = 12.dp), enabled = c.canMarry && adult == true) {
                    Icon(Icons.Rounded.Favorite, null); Text(tr(R.string.marry))
                }
                FilledTonalButton({ if (c.beginMarriage(ids.toList(), pals.toList(), babySex, english, genes, from = 2)) onDismiss() },
                    Modifier.fillMaxWidth().padding(top = 8.dp), enabled = c.canMarry) { Text(tr(R.string.bring_it_home)) }
                Text(tr(R.string.if_your_x_is_still_out_from_an_earlier_t, c.device.title),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton({ folderPicker.launch(null) }) { Text(tr(R.string.another_mymeets_folder)) }
                    TextButton({ confirmRemove = true }) { Text(tr(R.string.remove_parts), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    error?.let { AlertDialog({ error = null }, confirmButton = { TextButton({ error = null }) { Text(tr(R.string.ok)) } }, title = { Text(tr(R.string.couldn_t_add_the_parts)) }, text = { Text(it) }) }
    if (confirmRemove) AlertDialog({ confirmRemove = false },
        confirmButton = { TextButton({ MyMeetsParts.remove(ctx); installed = false; loaded = false; confirmRemove = false }) { Text(tr(R.string.remove), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirmRemove = false }) { Text(tr(R.string.cancel)) } },
        title = { Text(tr(R.string.remove_the_mymeets_parts)) },
        text = { Text(tr(R.string.they_re_deleted_from_this_app_you_can_ad)) })
}

/** What to do on the Tama while a marriage is going on (port of the iOS MarriageBanner). */
@Composable
fun MarriageBanner(c: TamaController, m: TamaController.Marriage) {
    val (title, detail) = when (m.state) {
        1 -> tr(R.string.on_your_x_connection_app_visit, c.device.title) to tr(R.string.your_x_needs_to_be_grown_up_keep_this_pa, c.device.title)
        2 -> tr(R.string.your_x_is_visiting, c.device.title) to null
        3, 4 -> tr(R.string.press_a_button_on_your_x_then_go_back_ye, c.device.title) to (if (m.bringHomeOnly) tr(R.string.it_comes_home_as_soon_as_it_connects) else tr(R.string.it_comes_home_married))
        5 -> tr(R.string.getting_married) to null
        6 -> tr(R.string.coming_home) to null
        7 -> (if (m.bringHomeOnly) tr(R.string.your_x_is_home, c.device.title) else tr(R.string.married)) to (if (m.bringHomeOnly) null else tr(R.string.your_x_is_on_its_way_home_with_good_news, c.device.title))
        else -> tr(R.string.the_connection_was_lost) to tr(R.string.your_x_may_still_be_out_on_it_choose_go, c.device.title)
    }
    Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, modifier = Modifier.padding(horizontal = 24.dp).width(360.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
            if (m.state == 5) LinearProgressIndicator({ m.progress / 100f }, Modifier.fillMaxWidth().padding(top = 8.dp), color = Pink)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End) {
                when (m.state) {
                    8 -> {
                        TextButton({ c.retryMarriage(m.bringHomeOnly) }) { Text(tr(R.string.try_again)) }
                        if (!m.bringHomeOnly) TextButton({ c.retryMarriage(true) }) { Text(tr(R.string.just_bring_it_home)) }
                        Spacer(Modifier.weight(1f))
                        TextButton({ c.cancelMarriage() }) { Text(tr(R.string.close)) }
                    }
                    7 -> TextButton({ c.dismissMarriage() }) { Text(tr(R.string.ok)) }
                    1, 3, 4 -> TextButton({ c.cancelMarriage() }) { Text(tr(R.string.cancel)) }
                }
            }
        }
    }
}
