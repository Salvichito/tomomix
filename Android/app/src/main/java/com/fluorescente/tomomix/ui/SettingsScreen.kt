package com.fluorescente.tomomix.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.BuildConfig
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.Gallery
import com.fluorescente.tomomix.core.NativeEngine
import com.fluorescente.tomomix.core.TamaController
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.data.AppTheme
import com.fluorescente.tomomix.data.Backups
import com.fluorescente.tomomix.data.SaveBackup
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomoCareSettings
import com.fluorescente.tomomix.tomomix.TomomixController
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onImport: () -> Unit) {
    @Suppress("UNUSED_VARIABLE") val tick by Settings.changes.collectAsState()
    val selected by Gallery.selected.collectAsState()
    val device = selected?.let { Gallery.device(it) }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    var dialog by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val ctxT = LocalContext.current
    var transferMsg by remember { mutableStateOf<String?>(null) }
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument(com.fluorescente.tomomix.data.SaveTransfer.MIME)) { uri ->
        val d = device; val c = d?.let { Gallery.controller(it) }
        if (uri != null && d != null && c is TamaController) c.withSaveFiles {
            com.fluorescente.tomomix.data.SaveTransfer.export(ctxT, d, uri); transferMsg = "Save exported."
        }
        if (uri != null && c is TomomixController) {
            runCatching { ctxT.contentResolver.openOutputStream(uri)!!.use { it.write(c.exportJson().toByteArray()) } }
                .onSuccess { transferMsg = "Save exported." }.onFailure { transferMsg = it.message ?: "Couldn't export the save." }
        }
    }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val d = device; val c = d?.let { Gallery.controller(it) }
        if (uri != null && d != null && c is TamaController) c.withSaveFiles {
            runCatching { com.fluorescente.tomomix.data.SaveTransfer.import(ctxT, d, uri) }
                .onSuccess { transferMsg = "Save imported." }.onFailure { transferMsg = it.message }
        }
        if (uri != null && c is TomomixController) {
            runCatching { c.importJson(ctxT.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.toString(Charsets.UTF_8)) }
                .onSuccess { transferMsg = "Save imported."; refresh++ }.onFailure { transferMsg = it.message ?: "This isn't a Tomomix save file." }
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Settings") },
                subtitle = device?.let { { Text(it.title, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                scrollBehavior = scroll,
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
            if (device != null) {
                item { Section("This Tama") }
                item { ThemePicker(device) }
                val c = Gallery.controller(device)
                if (device.family == Family.TOMOMIX) {
                    val t = c as TomomixController
                    item {
                        Row2("Pet's name", t.petName?.ifEmpty { null } ?: "Not named yet") { dialog = "petName" }
                    }
                    item {
                        Row2("Your name", TomomixController.playerName?.ifEmpty { null } ?: "Not set") { dialog = "playerName" }
                    }
                    item {
                        Choice("Difficulty", TomoCareSettings.Difficulty.entries.map { it.label }, TomoCareSettings.difficulty.ordinal) {
                            TomoCareSettings.difficulty = TomoCareSettings.Difficulty.entries[it]; refresh++
                        }
                    }
                    item { Toggle("Gentle mode", "Your tomomix never leaves for good.", TomoCareSettings.noDeaths) { TomoCareSettings.noDeaths = it; refresh++ } }
                    item { Toggle("Sounds", null, !t.muted) { t.setMuted(!it) } }
                    item { Toggle("Retro Screen", "Big pixels and scan lines, like an old screen.", Settings.tomoRetro) { Settings.tomoRetro = it } }
                    item { Toggle("Paper Cut", "The characters look cut out of paper, with soft shadows.", Settings.tomoPaper) { Settings.tomoPaper = it } }
                    item { Toggle("Calls while you're away", null, TomoCareSettings.notifications) { TomoCareSettings.notifications = it; refresh++ } }
                } else {
                    val tc = c as TamaController
                    if (device.family == Family.CTAMA) item {
                        Choice("Game speed", Settings.speedLadder.take(5).map { "${it}×" }, Settings.speedLadder.indexOf(Settings.speed(device)).coerceIn(0, 4)) {
                            Settings.setSpeed(device, Settings.speedLadder[it]); tc.applySettings()
                        }
                    }
                    if (device.family == Family.CTAMA || device.family == Family.T18) item {
                        Toggle("Stay awake", "Keep the screen from dimming to sleep while you watch.", Settings.stayAwake(device)) {
                            Settings.setStayAwake(device, it); tc.applySettings()
                        }
                    }
                    if (com.fluorescente.tomomix.core.OwnerName.supports(device.id)) item {
                        Row2("Your name", "Write your name into this Tama, as its owner") { dialog = "ownerName" }
                    }
                    if (device.family == Family.V1) item {
                        Row2("Screen Style", "Your own background and icons") { dialog = "screenStyle" }
                    }
                    if (com.fluorescente.tomomix.core.Figures.supports(device)) item {
                        Row2("Figures", com.fluorescente.tomomix.core.Figures.pluggedId(device.id)?.let { "Plugged in: $it" } ?: "Plug in or import a Gotchi Figure") { dialog = "figures" }
                    }
                    if (supportsPoints(device)) item { Row2("Set Gotchi Points", "Change the points total") { dialog = "points" } }
                    item { Row2("Restart this Tama", "Like taking the battery out. Its save is kept.") { dialog = "restart" } }
                }
                item { Section("Save") }
                item { Row2("Back up now", "Keep a copy of this Tama's progress") { c.backupNow(); refresh++ } }
                if (c is TamaController && c.supportsDownloads) item {
                    Row2("Downloads", "Add or remove downloaded items") { dialog = "downloads" }
                }
                if (c is TomomixController) {
                    item { Row2("Export save", "Your tomomix, your name and the album, as one file") {
                        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                        exportLauncher.launch("${c.displayName} $stamp.${com.fluorescente.tomomix.tomomix.TomomixExport.EXTENSION}".replace('/', '-'))
                    } }
                    item { Row2("Import save", "Replace your tomomix with one from a file") { importLauncher.launch(arrayOf("*/*")) } }
                }
                if (c is TamaController) {
                    item { Row2("Export save", "Save this Tama's progress as a file") { exportLauncher.launch(com.fluorescente.tomomix.data.SaveTransfer.fileName(device)) } }
                    item { Row2("Import save", "Replace its progress with a save file") { importLauncher.launch(arrayOf("*/*")) } }
                }
                val backups = Backups.list(device.id).also { @Suppress("UNUSED_EXPRESSION") refresh }
                if (backups.isEmpty()) item { Hint("No backups yet. One is taken automatically at most every hour you play.") }
                items(backups, key = { it.folder.path }) { b -> BackupRow(b) { dialog = "restore:${b.folder.path}" } }
                item { Row2("Remove this Tama", "Deletes its save and backups", danger = true) { dialog = "remove" } }
            }

            item { Section("Sound & feel") }
            item {
                var v by remember { mutableFloatStateOf(Settings.volume) }
                ListItem(headlineContent = { Text("Volume") }, supportingContent = {
                    Slider(v, { v = it; NativeEngine.nSetVolume(it) }, onValueChangeFinished = { Settings.volume = v; com.fluorescente.tomomix.core.SoundPolicy.apply() })
                }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            }
            item { Toggle("Haptics", "A light tap when you press a button.", Settings.haptics) { Settings.haptics = it } }
            item { Toggle("Quiet in silent mode", "No sound while your phone is on silent or vibrate.", Settings.respectSilentMode) {
                Settings.respectSilentMode = it; com.fluorescente.tomomix.core.SoundPolicy.apply() } }
            item { Toggle("Pause other audio", "Music from other apps pauses while a Tama is on screen.", Settings.pauseOtherAudio) {
                Settings.pauseOtherAudio = it; com.fluorescente.tomomix.core.SoundPolicy.foreground(it) } }
            item { Section("Time") }
            item {
                Choice("Catch up while closed", listOf("Off", "1 h", "6 h", "24 h"), Settings.catchUpCapOptions.indexOf(Settings.catchUpCapHours)) {
                    Settings.catchUpCapHours = Settings.catchUpCapOptions[it]
                }
            }
            item { Hint("When you come back, your Tamas live through the time you were away, up to this limit.") }
            item {
                val askPermission = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
                Toggle("Check-in reminders", "A nudge when you haven't opened the app for a while.", Settings.remindersEnabled) {
                    Settings.remindersEnabled = it
                    if (it && android.os.Build.VERSION.SDK_INT >= 33) askPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            if (Settings.remindersEnabled) item {
                Choice("Remind me after", Settings.reminderIntervalOptions.map { "${it.toInt()} h" },
                    Settings.reminderIntervalOptions.indexOf(Settings.reminderIntervalHours)) {
                    Settings.reminderIntervalHours = Settings.reminderIntervalOptions[it]
                }
            }
            item { Toggle("Calls for attention", "A notification when a Tama needs you while the app is closed.", Settings.callNotifications) { Settings.callNotifications = it } }
            item { Section("Look") }
            item {
                Choice("Appearance", listOf("Auto", "Light", "Dark"), listOf("system", "light", "dark").indexOf(Settings.appearance)) {
                    Settings.appearance = listOf("system", "light", "dark")[it]
                }
            }
            item { Toggle("Sharp pixels", "Draw colour screens with crisp, square pixels.", Settings.sharpPixels) { Settings.sharpPixels = it } }
            item { Toggle("LCD Screen Effect", "Scanlines and a glass reflection on colour screens, like a real device.", Settings.lcdEffect) { Settings.lcdEffect = it } }
            item { Section("Tamas") }
            item { Row2("Add a Tama", "Import a firmware file") { onImport() } }
            if (Gallery.owned.value.size > 1) item { Row2("Rearrange Tamas", "Change the order of the pages") { dialog = "reorder" } }
            if (!Gallery.hasTomomix) item { Row2("Add Tomomix", "The built-in pet") { Gallery.addTomomix() } }
            if (BuildConfig.DEBUG) {
                item { Section("Test build") }
                item { Toggle("Premium features", "Stand-in until Google Play purchases exist.", Settings.premiumOverride) { Settings.premiumOverride = it } }
            }
            item { Section("About") }
            item { Row2("Tomomix ${BuildConfig.VERSION_NAME}", "Free software under the GNU GPL v3. Emulator cores: tamaemu, TamaLib, T7Emu, T18Emu and V3Emu by their authors; Nunito font under the SIL Open Font License.") {} }
            item { Spacer(Modifier.navigationBarsPadding()) }
        }
    }

    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    transferMsg?.let { m ->
        AlertDialog({ transferMsg = null }, confirmButton = { TextButton({ transferMsg = null }) { Text("OK") } }, text = { Text(m) })
    }
    when (val d = dialog) {
        null -> {}
        "restart" -> Confirm("Restart this Tama?", "It starts again from the game's own save, like taking the battery out and back in. A backup is made first.", "Restart") {
            (device?.let { Gallery.controller(it) } as? TamaController)?.restartTama(); dialog = null
        } ?: run { dialog = null }
        "remove" -> Confirm("Remove ${device?.title}?", "This deletes its save and all its backups. It can't be undone.", "Remove", danger = true) {
            device?.let { Gallery.remove(it) }; dialog = null; onBack()
        } ?: run { dialog = null }
        "reorder" -> ReorderSheet { dialog = null }
        "screenStyle" -> device?.let { ScreenStyleSheet(it) { dialog = null } }
        "figures" -> (device?.let { Gallery.controller(it) } as? TamaController)?.let { FigureSheet(it) { dialog = null } }
        "downloads" -> (device?.let { Gallery.controller(it) } as? TamaController)?.let { DownloadsSheet(it) { dialog = null } }
        "points" -> TextPrompt("Gotchi Points", "", KeyboardType.Number, { dialog = null }) { v ->
            v.toIntOrNull()?.let { p -> (device?.let { Gallery.controller(it) } as? TamaController)?.setPoints(p) }
            dialog = null
        }
        "ownerName" -> if (device != null) OwnerNamePrompt(device, { dialog = null }) { bytes ->
            (Gallery.controller(device) as? TamaController)?.setName(bytes, 0); dialog = null
        }
        "petName" -> TextPrompt("Pet's name", (device?.let { Gallery.controller(it) } as? TomomixController)?.petName ?: "", KeyboardType.Text, { dialog = null }) { v ->
            (device?.let { Gallery.controller(it) } as? TomomixController)?.renamePet(v); dialog = null
        }
        "playerName" -> TextPrompt("Your name", TomomixController.playerName ?: "", KeyboardType.Text, { dialog = null }) { v ->
            TomomixController.playerName = v.trim().take(10); dialog = null; refresh++
        }
        else -> if (d.startsWith("restore:")) {
            val path = d.removePrefix("restore:")
            val b = device?.let { dev -> Backups.list(dev.id).firstOrNull { it.folder.path == path } }
            Confirm("Restore this backup?", "Your Tama goes back to how it was then. The current save is backed up first, so this can be undone.", "Restore") {
                if (b != null && device != null) Gallery.controller(device).restore(b)
                dialog = null; refresh++
            }
        }
    }
    @Suppress("unused") val keep = ctx to scope
}

private fun supportsPoints(d: TamaDevice) = when (d.family) {
    Family.CTAMA -> d.id in listOf("plus-color", "id", "4u-plain", "id-melody", "idl", "ps", "4u", "plus-color-hexa")
    Family.T7, Family.T18, Family.V3 -> true
    else -> false
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp))
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
}

@Composable
private fun Row2(title: String, subtitle: String?, danger: Boolean = false, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) },
        supportingContent = subtitle?.let { { Text(it) } },
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun Toggle(title: String, subtitle: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { Switch(value, onChange) },
        modifier = Modifier.clickable { onChange(!value) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choice(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(8.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, label ->
                SegmentedButton(i == selected, { onSelect(i) }, SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label, maxLines = 1) }
            }
        }
    }
}

@Composable
private fun ThemePicker(device: TamaDevice) {
    val current = Settings.theme(device)
    val dark = isAppDark()
    Column(Modifier.padding(vertical = 8.dp)) {
        Text("Theme", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(Modifier.height(10.dp))
        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(AppTheme.entries) { t ->
                val allowed = (!t.isPremium || Premium.isPremium) && (t != AppTheme.AMBIENT || AppTheme.supportsAmbient(device))
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable(enabled = allowed) { Settings.setTheme(device, t) }) {
                    val stops = if (dark) t.dark else t.light
                    val brush = if (stops != null) Brush.verticalGradient(listOf(Color(0xFF000000 or stops.first), Color(0xFF000000 or stops.second)))
                    else Brush.sweepGradient(listOf(Color(0xFFFF9AC8), Color(0xFF9AD0FF), Color(0xFFB4F0B0), Color(0xFFFFE08A), Color(0xFFFF9AC8)))
                    Box(
                        Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(brush)
                            .border(if (t == current) 3.dp else 1.dp, if (t == current) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
                            .then(if (allowed) Modifier else Modifier.background(Color.Gray.copy(alpha = 0.55f))),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (t == current) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(22.dp).background(MaterialTheme.colorScheme.primary, CircleShape).padding(3.dp))
                    }
                    Text(t.label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun BackupRow(b: SaveBackup, onClick: () -> Unit) {
    val img = remember(b.folder.path) { b.frame?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() } }
    ListItem(
        leadingContent = {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.08f))) {
                if (img != null) Image(img, null, Modifier.fillMaxSize(), filterQuality = FilterQuality.None)
            }
        },
        headlineContent = { Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(b.createdAt))) },
        supportingContent = { Text(b.reason.label) },
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun Confirm(title: String, text: String, action: String, danger: Boolean = false, onConfirm: () -> Unit): Unit? {
    var shown by remember { mutableStateOf(true) }
    if (!shown) return null
    AlertDialog(
        onDismissRequest = { shown = false },
        confirmButton = { TextButton(onConfirm) { Text(action, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) } },
        dismissButton = { TextButton({ shown = false }) { Text("Cancel") } },
        title = { Text(title) }, text = { Text(text) },
    )
    return Unit
}

@Composable
private fun TextPrompt(title: String, initial: String, type: KeyboardType, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onDone(v) }, enabled = v.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text(title) },
        text = { OutlinedTextField(v, { v = it }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = type)) },
    )
}

@Composable
private fun OwnerNamePrompt(device: TamaDevice, onDismiss: () -> Unit, onDone: (ByteArray) -> Unit) {
    var v by remember { mutableStateOf(Settings.ownerName) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                com.fluorescente.tomomix.core.OwnerName.encode(v, device.id)
                    .onSuccess { Settings.ownerName = v.trim(); onDone(it) }
                    .onFailure { error = it.message }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text("Your name") },
        text = {
            Column {
                Text(com.fluorescente.tomomix.core.OwnerName.hint(device.id), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(v, { v = it; error = null }, singleLine = true, isError = error != null,
                    supportingText = error?.let { { Text(it) } })
            }
        },
    )
}
