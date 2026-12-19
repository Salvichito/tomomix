package com.fluorescente.tomomix.ui

import android.content.ClipData
import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.Catalog
import com.fluorescente.tomomix.core.Gallery
import com.fluorescente.tomomix.core.Sync
import com.fluorescente.tomomix.core.SyncClient
import com.fluorescente.tomomix.core.SyncDeviceInfo
import com.fluorescente.tomomix.core.SyncPetInfo
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.core.tr
import kotlinx.coroutines.launch

/** Settings > Sync (iOS SyncView): turn sync on, add a device, see where each pet is, leave or delete. Premium only. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(onBack: () -> Unit) {
    val secret by Sync.secret.collectAsState()
    val state by Sync.state.collectAsState()
    val working by Sync.working.collectAsState()
    val error by Sync.lastError.collectAsState()
    val setupStep by Sync.setupStep.collectAsState()
    var dialog by remember { mutableStateOf<String?>(null) }
    var lost by remember { mutableStateOf<SyncDeviceInfo?>(null) }
    LaunchedEffect(secret) { Sync.refresh() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text(tr(R.string.sync)) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (secret == null) {
                    item { OffContent(working, onSetUp = { dialog = "setup" }) }
                } else {
                    item { Heading(tr(R.string.sync_this_device)) }
                    item {
                        var name by remember { mutableStateOf(Sync.deviceName) }
                        OutlinedTextField(name, { name = it; Sync.deviceName = it }, Modifier.fillMaxWidth(),
                            label = { Text(tr(R.string.sync_name)) }, singleLine = true)
                    }
                    item {
                        Button({ dialog = "add" }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.Add, null); Text(tr(R.string.sync_add_a_device), Modifier.padding(start = 8.dp))
                        }
                    }
                    if (state != null && Sync.isAlone()) item {
                        OutlinedButton({ dialog = "join" }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(tr(R.string.sync_join_another))
                        }
                    }
                    state?.let { st ->
                        item { Heading(tr(R.string.sync_devices)) }
                        items(st.devices, key = { "d" + it.id }) { d -> DeviceRow(d, st.now) { lost = d } }
                        item { Note(tr(R.string.sync_lost_device_hint)) }
                        item { Heading(tr(R.string.sync_pets)) }
                        items(st.pets, key = { "p" + it.id }) { p -> PetRow(p, st.now) }
                        if (Sync.missingHere().isNotEmpty()) item { Note(tr(R.string.sync_firmware_hint)) }
                    }
                    item { Heading("") }
                    item { TextButton({ dialog = "recovery" }) { Text(tr(R.string.sync_show_recovery_code)) } }
                    item { TextButton({ dialog = "leave" }) { Text(tr(R.string.sync_leave)) } }
                    item {
                        TextButton({ dialog = "delete" }) { Text(tr(R.string.sync_delete_data), color = MaterialTheme.colorScheme.error) }
                    }
                    item { Note(tr(R.string.sync_recovery_hint)) }
                }
                error?.let { e -> item { Text(e, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp)) } }
            }
            val leaving by Sync.leaveProgress.collectAsState()
            val leavingNow = leaving
            if (leavingNow != null) {
                Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(20.dp), tonalElevation = 6.dp) {
                    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(tr(R.string.sync_saving_pets), style = MaterialTheme.typography.titleMedium)
                        LinearProgressIndicator(progress = { leavingNow.first.toFloat() / maxOf(leavingNow.second, 1) }, modifier = Modifier.width(200.dp))
                    }
                }
            } else if (working && setupStep == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }

    when (dialog) {
        "add" -> AddDeviceSheet { dialog = null }
        "join" -> JoinSheet { dialog = null }
        "setup" -> AlertDialog(
            onDismissRequest = { dialog = null },
            text = { Text(tr(R.string.sync_already_on_question), style = MaterialTheme.typography.titleMedium) },
            confirmButton = { TextButton({ dialog = "join" }) { Text(tr(R.string.sync_yes_join_it)) } },
            dismissButton = { TextButton({ dialog = null; Sync.turnOn() }) { Text(tr(R.string.sync_no_this_is_my_first)) } },
        )
        "recovery" -> RecoveryCodeSheet { dialog = null }
        "leave" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(tr(R.string.sync_leave_title)) },
            text = { Text(tr(R.string.sync_leave_message)) },
            confirmButton = { TextButton({ dialog = null; Sync.leave() }) { Text(tr(R.string.sync_leave_button)) } },
            dismissButton = { TextButton({ dialog = null }) { Text(tr(R.string.cancel)) } },
        )
        "delete" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(tr(R.string.sync_delete_title)) },
            text = { Text(tr(R.string.sync_delete_message)) },
            confirmButton = {
                TextButton({ dialog = null; Sync.deleteEverything() }) { Text(tr(R.string.sync_delete_button), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ dialog = null }) { Text(tr(R.string.cancel)) } },
        )
    }
    if (setupStep != null && dialog != "join") {
        AlertDialog(
            onDismissRequest = { if (setupStep == Sync.SetupStep.Done) Sync.closeSetupProgress() },
            text = { SetupProgressContent() },
            confirmButton = {
                if (setupStep == Sync.SetupStep.Done) TextButton({ Sync.closeSetupProgress() }) { Text(tr(R.string.done)) }
            },
        )
    }
    val leaveFailed by Sync.leaveFailed.collectAsState()
    if (leaveFailed) AlertDialog(
        onDismissRequest = { Sync.leaveFailed.value = false },
        title = { Text(tr(R.string.sync_leave_save_failed_title)) },
        text = { Text(tr(R.string.sync_leave_save_failed_message)) },
        confirmButton = {
            TextButton({ Sync.leaveFailed.value = false; Sync.leave(anyway = true) }) {
                Text(tr(R.string.sync_leave_anyway), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            Row {
                TextButton({ Sync.leaveFailed.value = false }) { Text(tr(R.string.cancel)) }
                TextButton({ Sync.leaveFailed.value = false; Sync.leave() }) { Text(tr(R.string.try_again)) }
            }
        },
    )
    lost?.let { d ->
        AlertDialog(
            onDismissRequest = { lost = null },
            title = { Text(tr(R.string.sync_remove_x, d.name)) },
            text = { Text(tr(R.string.sync_lost_message)) },
            confirmButton = { TextButton({ lost = null; Sync.markLost(d) }) { Text(tr(R.string.sync_this_device_is_lost), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ lost = null }) { Text(tr(R.string.cancel)) } },
        )
    }
}

@Composable
private fun OffContent(working: Boolean, onSetUp: () -> Unit) {
    var recovery by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onSetUp, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !working) {
            Icon(Icons.Rounded.Sync, null); Text(tr(R.string.sync_set_up), Modifier.padding(start = 8.dp))
        }
        Note(tr(R.string.sync_off_explainer))
        Heading(tr(R.string.sync_lost_all_heading))
        OutlinedTextField(recovery, { recovery = it }, Modifier.fillMaxWidth(), label = { Text(tr(R.string.sync_recovery_code)) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false))
        OutlinedButton({ Sync.recover(recovery) }, Modifier.fillMaxWidth(), enabled = recovery.isNotBlank() && !working) { Text(tr(R.string.sync_restore)) }
        Note(tr(R.string.sync_restore_hint))
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp))
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp))
}

private fun ago(ms: Double, now: Double): String =
    if (now - ms < 60_000) tr(R.string.sync_just_now)
    else DateUtils.getRelativeTimeSpanString(ms.toLong(), now.toLong(), DateUtils.MINUTE_IN_MILLIS).toString()

@Composable
private fun DeviceRow(d: SyncDeviceInfo, now: Double, onLost: () -> Unit) {
    val isThis = d.id == Sync.deviceId
    var menu by remember { mutableStateOf(false) }
    TomoListItem(
        leadingContent = { Icon(if (d.platform == "android") Icons.Rounded.PhoneAndroid else Icons.Rounded.PhoneIphone, null) },
        headlineContent = { Text(if (isThis) Sync.deviceName else d.name) },
        supportingContent = { Text(if (isThis) tr(R.string.sync_this_device) else ago(d.seen, now)) },
        trailingContent = if (isThis) null else ({
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, tr(R.string.more_options)) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(tr(R.string.sync_this_device_is_lost)) }, { menu = false; onLost() })
                }
            }
        }),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(16.dp)),
    )
}

/** "Remove <pet> from Sync?": deletes its synced save from the server, for every device. iOS: same dialog. */
@Composable
fun RemoveFromSyncDialog(id: String, title: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.sync_remove_pet_title, title)) },
        text = { Text(tr(R.string.sync_remove_pet_message)) },
        confirmButton = {
            TextButton({ onDismiss(); Sync.removeFromSync(id) }) { Text(tr(R.string.sync_remove_from_sync), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr(R.string.cancel)) } },
    )
}

@Composable
private fun PetRow(p: SyncPetInfo, now: Double) {
    val local = Gallery.device(p.id)
    val title = local?.title ?: Sync.decodeMeta(p.meta)?.title ?: p.id
    var removing by remember { mutableStateOf(false) }
    if (removing) RemoveFromSyncDialog(p.id, title) { removing = false }
    val where = when {
        local == null && p.id == Catalog.tomomix.id -> null
        local == null -> tr(R.string.sync_not_on_this_device)
        p.holder == Sync.deviceId -> tr(R.string.sync_on_this_device)
        p.holder != null -> if (p.playing) tr(R.string.sync_playing_on_x, Sync.nameOf(p.holder)) else tr(R.string.sync_on_x, Sync.nameOf(p.holder))
        else -> tr(R.string.sync_synced)
    }
    TomoListItem(
        headlineContent = { Text(title) },
        supportingContent = {
            Column {
                if (where != null) Text(where)
                else TextButton({ Sync.addMissingTomomix() }, contentPadding = PaddingValues(0.dp)) { Text(tr(R.string.sync_add_it_here)) }
                p.savedAt?.let { Text(tr(R.string.sync_saved_x, ago(it, now))) }
            }
        },
        trailingContent = {
            IconButton({ removing = true }) {
                Icon(Icons.Rounded.RemoveCircleOutline, tr(R.string.sync_remove_from_sync), tint = MaterialTheme.colorScheme.error)
            }
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(16.dp)),
    )
}

/** Shows a code for the new device to type, and waits for it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddDeviceSheet(onDismiss: () -> Unit) {
    var code by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    var closed by remember { mutableStateOf(false) }
    // The screen staying on keeps Tomomix in front, so it can hand over the group the moment the other device joins.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(attempt) {
        try {
            val c = Sync.pairingCode()
            code = c
            Sync.waitForPairing(c) { closed }
            done = true
        } catch (e: com.fluorescente.tomomix.core.SyncException) {
            code = null; error = e.message
        }
    }
    ModalBottomSheet({ closed = true; onDismiss() }, sheetState = rememberFullSheetState()) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(tr(R.string.sync_add_a_device), style = MaterialTheme.typography.headlineSmall)
            when {
                done -> {
                    Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                    Text(tr(R.string.sync_device_added), style = MaterialTheme.typography.titleMedium)
                    Text(tr(R.string.sync_device_added_hint), textAlign = TextAlign.Center)
                    Button({ closed = true; onDismiss() }, Modifier.fillMaxWidth()) { Text(tr(R.string.done)) }
                }
                code != null -> {
                    Text(tr(R.string.sync_type_this_code), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(code!!, fontSize = 44.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, letterSpacing = 6.sp)
                    CircularProgressIndicator()
                    Text(tr(R.string.sync_keep_open_here), textAlign = TextAlign.Center)
                    Text(tr(R.string.sync_code_lasts), style = MaterialTheme.typography.bodySmall)
                }
                error != null -> {
                    Text(error!!, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    Button({ error = null; attempt++ }) { Text(tr(R.string.try_again_2)) }
                }
                else -> CircularProgressIndicator()
            }
        }
    }
}

/** Types the code another device shows, then waits for it to hand over the group. Cancel leaves this device as it was. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JoinSheet(onDismiss: () -> Unit) {
    val joining by Sync.joining.collectAsState()
    val error by Sync.lastError.collectAsState()
    var code by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { Sync.lastError.value = null }
    val close = {
        if (Sync.setupStep.value == null || Sync.setupStep.value == Sync.SetupStep.Done) {
            Sync.cancelJoin(); Sync.closeSetupProgress(); onDismiss()
        }
    }
    ModalBottomSheet(close, sheetState = rememberFullSheetState()) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(tr(R.string.sync_join_heading), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            val setupStep by Sync.setupStep.collectAsState()
            if (setupStep != null) {
                SetupProgressContent()
                if (setupStep == Sync.SetupStep.Done) {
                    Button({ Sync.closeSetupProgress(); onDismiss() }, Modifier.fillMaxWidth()) { Text(tr(R.string.done)) }
                }
            } else if (joining) {
                CircularProgressIndicator()
                Text(tr(R.string.sync_waiting_for_other), textAlign = TextAlign.Center)
                OutlinedButton({ Sync.cancelJoin() }, Modifier.fillMaxWidth()) { Text(tr(R.string.cancel)) }
            } else {
                OutlinedTextField(code, { code = it.uppercase().filter { c -> c.isLetter() }.take(6) }, Modifier.fillMaxWidth(),
                    label = { Text(tr(R.string.sync_six_letter_code)) }, singleLine = true,
                    textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false))
                Button({ Sync.join(code) }, Modifier.fillMaxWidth(), enabled = code.length == 6) {
                    Text(tr(R.string.sync_join))
                }
                Note(tr(R.string.sync_join_hint))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
                TextButton(close) { Text(tr(R.string.cancel)) }
            }
        }
    }
}

/** Turning sync on, joining or restoring: the step it's on, a bar, then "You're synced". */
@Composable
private fun SetupProgressContent() {
    val step by Sync.setupStep.collectAsState()
    val keptCopies by Sync.keptCopies.collectAsState()
    val askingTomomix by Sync.askingTomomix.collectAsState()
    // Both this device and Sync have a Tomomix: only one can stay.
    if (askingTomomix) AlertDialog(onDismissRequest = {},
        title = { Text(tr(R.string.sync_which_tomomix)) },
        text = { Text(tr(R.string.sync_which_tomomix_other_backups)) },
        confirmButton = { TextButton({ Sync.answerTomomix(false) }) { Text(tr(R.string.sync_the_synced_one)) } },
        dismissButton = { TextButton({ Sync.answerTomomix(true) }) { Text(tr(R.string.sync_this_devices)) } })
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        when (val st = step) {
            Sync.SetupStep.Done -> {
                Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                Text(tr(R.string.sync_progress_synced), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Text(tr(R.string.sync_progress_synced_hint), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (keptCopies) {
                    Text(tr(R.string.sync_kept_copies), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (Sync.missingPets().isNotEmpty()) {
                    Text(tr(R.string.sync_progress_synced_missing), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            is Sync.SetupStep.Uploading -> {
                Text(tr(R.string.sync_progress_uploading_x_of_x, minOf(st.done + 1, st.total), st.total), textAlign = TextAlign.Center)
                LinearProgressIndicator(progress = { st.done.toFloat() / maxOf(st.total, 1) }, modifier = Modifier.fillMaxWidth())
            }
            Sync.SetupStep.Connecting -> {
                Text(tr(R.string.sync_progress_connecting), textAlign = TextAlign.Center)
                LinearProgressIndicator(progress = { 0.1f }, modifier = Modifier.fillMaxWidth())
            }
            Sync.SetupStep.AlmostDone -> {
                Text(tr(R.string.sync_progress_almost_done), textAlign = TextAlign.Center)
                LinearProgressIndicator(progress = { 0.95f }, modifier = Modifier.fillMaxWidth())
            }
            Sync.SetupStep.SettingUp, null -> {
                Text(tr(R.string.sync_progress_setting_up), textAlign = TextAlign.Center)
                LinearProgressIndicator(progress = { 0.1f }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** The recovery code, to write down or keep in a password manager. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecoveryCodeSheet(onDismiss: () -> Unit) {
    val code = Sync.secret.value?.recoveryCode ?: ""
    val ctx = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismiss, sheetState = rememberFullSheetState()) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(tr(R.string.sync_recovery_code), style = MaterialTheme.typography.headlineSmall)
            Text(tr(R.string.sync_recovery_explainer), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(code, style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                textAlign = TextAlign.Center)
            OutlinedButton({
                scope.launch { clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(ClipData.newPlainText("Tomomix", code))) }
            }, Modifier.fillMaxWidth()) { Text(tr(R.string.sync_copy)) }
            Button({
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, code), null))
            }, Modifier.fillMaxWidth()) { Text(tr(R.string.sync_save_or_share)) }
        }
    }
}

/**
 * A synced pet whose ROM isn't on this device (iOS SyncMissingPetPage): a
 * faded screen with its name, a "Needs ROM" badge and a way to add the ROM.
 */
@Composable
fun SyncMissingPetPage(missing: Sync.MissingPet, onAddHere: () -> Unit = {}, onAddRom: () -> Unit) {
    val faded = MaterialTheme.colorScheme.onSurfaceVariant
    val romHere = missing.hasRomHere
    var removing by remember { mutableStateOf(false) }
    if (removing) RemoveFromSyncDialog(missing.device.id, missing.title) { removing = false }
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically)) {
        Box(Modifier.size(240.dp).alpha(0.85f)
            .background(faded.copy(alpha = 0.08f), RoundedCornerShape(28.dp))
            .drawBehind {
                drawRoundRect(faded, cornerRadius = CornerRadius(28.dp.toPx()),
                    style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))))
            }) {
            Column(Modifier.align(Alignment.Center).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(if (romHere) Icons.Rounded.AddCircleOutline else Icons.Rounded.Memory, null, Modifier.size(44.dp), tint = faded)
                Text(missing.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    color = faded, textAlign = TextAlign.Center)
                Text(missing.device.modelTitle, style = MaterialTheme.typography.bodyMedium, color = faded, textAlign = TextAlign.Center)
            }
            if (!romHere) Surface(Modifier.align(Alignment.TopEnd).padding(12.dp), shape = RoundedCornerShape(50), color = Color(0xFFFF9500)) {
                Text(tr(R.string.sync_needs_rom), Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
        Text(if (romHere) tr(R.string.sync_missing_pet_rom_here_body, missing.title)
             else tr(R.string.sync_missing_pet_body, missing.title, missing.device.modelTitle),
            Modifier.widthIn(max = 340.dp), textAlign = TextAlign.Center, color = faded)
        if (romHere) Button(onAddHere) {
            Icon(Icons.Rounded.Add, null)
            Text(tr(R.string.sync_add_here), Modifier.padding(start = 8.dp))
        } else Button(onAddRom) {
            Icon(Icons.Rounded.Add, null)
            Text(tr(R.string.sync_add_rom), Modifier.padding(start = 8.dp))
        }
        TextButton({ removing = true }) { Text(tr(R.string.sync_remove_from_sync_ellipsis), color = MaterialTheme.colorScheme.error) }
    }
}

/** Covers a pet's page while the pet is on another device or on its way (iOS SyncPageOverlay). */
@Composable
fun SyncPageOverlay(device: TamaDevice) {
    val statuses by Sync.pageStatus.collectAsState()
    val bringing by Sync.bringing.collectAsState()
    val status = statuses[device.id] ?: return
    val title = device.title
    if (status == Sync.PageStatus.Confirming) {
        // A quick look at sync before playing: small, not a cover.
        Box(Modifier.fillMaxSize().padding(bottom = 60.dp), contentAlignment = Alignment.BottomCenter) {
            Surface(shape = RoundedCornerShape(50), tonalElevation = 6.dp) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(tr(R.string.sync_checking), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        return
    }
    if (status is Sync.PageStatus.Elsewhere) {
        // Not a question any more: a calm page saying where the pet is (no second popup). iOS: same.
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).clickable(enabled = true, onClick = {}).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
            Icon(Icons.Rounded.SyncAlt, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(tr(R.string.sync_x_is_on_x_now, title, status.other), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            OutlinedButton({ Sync.bringHereAsync(device, SyncClient.TakeMode.ASK) }) { Text(tr(R.string.sync_bring_it_here)) }
        }
        return
    }
    // Covers the stopped game, so it never looks frozen.
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)).clickable(enabled = true, onClick = {}),
        contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(28.dp), tonalElevation = 6.dp, modifier = Modifier.padding(24.dp).widthIn(max = 360.dp)) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (status) {
                    Sync.PageStatus.Confirming -> CircularProgressIndicator()
                    Sync.PageStatus.Checking -> {
                        // The real step, with numbers: downloading (so much of so much), then putting it in place.
                        val b = bringing[device.id]
                        val fraction = b?.fraction
                        val ctx = LocalContext.current
                        if (fraction != null && b.placing != true) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.widthIn(max = 220.dp).fillMaxWidth())
                        else CircularProgressIndicator()
                        Text(b?.from?.let { tr(R.string.sync_bringing_x_from_x, title, it) } ?: tr(R.string.sync_bringing_x_here, title),
                            textAlign = TextAlign.Center)
                        val done = b?.done; val total = b?.total
                        val step = when {
                            b?.placing == true -> tr(R.string.sync_putting_x_in_place, title)
                            done != null && total != null -> tr(R.string.sync_downloaded_x_of_x,
                                android.text.format.Formatter.formatShortFileSize(ctx, done), android.text.format.Formatter.formatShortFileSize(ctx, total))
                            else -> null
                        }
                        if (step != null) Text(step, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    is Sync.PageStatus.Busy -> {
                        Icon(Icons.Rounded.SyncAlt, null)
                        Text(tr(R.string.sync_x_is_open_on_x, title, status.other), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        Button({ Sync.bringHereAsync(device, SyncClient.TakeMode.ASK) }, Modifier.fillMaxWidth()) { Text(tr(R.string.sync_bring_it_here)) }
                        TextButton({ Sync.leaveThere(device) }) { Text(tr(R.string.sync_leave_it_there)) }
                    }
                    is Sync.PageStatus.Asking -> {
                        CircularProgressIndicator()
                        Text(tr(R.string.sync_asking_x_to_hand_x_over, status.other, title), textAlign = TextAlign.Center)
                        // How long it can still take: the other device answers at its next beat, and
                        // one that isn't using it any more lets it go within this time.
                        val until = bringing[device.id]?.askUntil
                        if (until != null) {
                            var now by remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
                            LaunchedEffect(until) { while (now < until) { kotlinx.coroutines.delay(500); now = System.currentTimeMillis() } }
                            val left = ((until - now) / 1000).toInt().coerceAtLeast(0)
                            Text(tr(R.string.sync_up_to_x_s, left), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    is Sync.PageStatus.NoAnswer -> {
                        Text(tr(R.string.sync_x_didnt_answer, status.other), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        status.savedAt?.let {
                            Text(tr(R.string.sync_last_copy_from_x, DateUtils.getRelativeTimeSpanString(it).toString(), status.other),
                                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                        }
                        Button({ Sync.bringHereAsync(device, SyncClient.TakeMode.FORCE) }, Modifier.fillMaxWidth()) { Text(tr(R.string.sync_play_it_here_anyway)) }
                        TextButton({ Sync.bringHereAsync(device, SyncClient.TakeMode.ASK) }) { Text(tr(R.string.try_again_2)) }
                    }
                    is Sync.PageStatus.Elsewhere -> {
                        Icon(Icons.Rounded.SyncAlt, null)
                        Text(tr(R.string.sync_x_is_on_x_now, title, status.other), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        Button({ Sync.bringHereAsync(device, SyncClient.TakeMode.ASK) }, Modifier.fillMaxWidth()) { Text(tr(R.string.sync_bring_it_here)) }
                    }
                    is Sync.PageStatus.Offline -> {
                        Icon(Icons.Rounded.CloudOff, null)
                        Text(tr(R.string.sync_cant_reach_may_be_newer, title),
                            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        Button({ Sync.playAnyway(device) }, Modifier.fillMaxWidth()) { Text(tr(R.string.sync_play_this_copy)) }
                        TextButton({ Sync.retry(device) }) { Text(tr(R.string.try_again_2)) }
                    }
                    is Sync.PageStatus.Failed -> {
                        Text(status.message, textAlign = TextAlign.Center)
                        Button({ Sync.retry(device) }, Modifier.fillMaxWidth()) { Text(tr(R.string.try_again_2)) }
                    }
                }
            }
        }
    }
}
