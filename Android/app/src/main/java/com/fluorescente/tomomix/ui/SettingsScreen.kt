package com.fluorescente.tomomix.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material.icons.rounded.ArrowDropDown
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
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.automirrored.rounded.VolumeMute
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.RadioButton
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
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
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

/**
 * The gear button's screen, for whichever device is on screen. Same
 * sections, order, wording and per-device rules as the iOS SettingsView:
 * Premium, this device's own settings and save, then the app-wide ones.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onPremium: () -> Unit, onController: () -> Unit = {}) {
    val controllers by com.fluorescente.tomomix.core.GamepadInput.controllers.collectAsState()
    @Suppress("UNUSED_VARIABLE") val tick by Settings.changes.collectAsState()
    val selected by Gallery.selected.collectAsState()
    // Watched, so a rename shows here at once.
    val owned by Gallery.owned.collectAsState()
    val device = selected?.let { id -> owned.firstOrNull { it.id == id } }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val geminiKeySet by com.fluorescente.tomomix.core.LiveTranslation.hasKey.collectAsState()
    var dialog by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val ctxT = LocalContext.current
    var transferMsg by remember { mutableStateOf<String?>(null) }
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument(com.fluorescente.tomomix.data.SaveTransfer.MIME)) { uri ->
        val d = device; val c = d?.let { Gallery.controller(it) }
        if (uri != null && d != null && c is TamaController) c.withSaveFiles {
            runCatching { com.fluorescente.tomomix.data.SaveTransfer.export(ctxT, d, uri) }
                .onFailure { transferMsg = it.message ?: "Couldn't export the save." }
        }
        if (uri != null && c is TomomixController) {
            runCatching { ctxT.contentResolver.openOutputStream(uri)!!.use { it.write(c.exportJson().toByteArray()) } }
                .onFailure { transferMsg = it.message ?: "Couldn't export the save." }
        }
    }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val d = device; val c = d?.let { Gallery.controller(it) }
        if (uri != null && d != null && c is TamaController) c.withSaveFiles {
            runCatching { com.fluorescente.tomomix.data.SaveTransfer.import(ctxT, d, uri) }
                .onSuccess { transferMsg = "Save imported. The save it replaced is in Backups." }.onFailure { transferMsg = it.message }
        }
        if (uri != null && c is TomomixController) {
            runCatching { c.importJson(ctxT.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.toString(Charsets.UTF_8)) }
                .onSuccess { transferMsg = "Save imported. The save it replaced is in Backups."; refresh++ }
                .onFailure { transferMsg = it.message ?: "This isn't a Tomomix save file." }
        }
    }
    val askNotifications = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    val notifAllowed = notificationsAllowed()
    val vibrates = canVibrate()
    fun requestNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = settingsBackground(),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = settingsBackground(), scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 8.dp, bottom = 32.dp)) {
            // Premium
            if (Premium.isPremium) {
                group(null) { row { Row2("Premium unlocked", null, icon = Icons.Rounded.Star, onClick = null) } }
            } else {
                group(null, "Unlocks more than one device, Ambient Background, Live Translation, Fast-Forward, photo/video capture, the points hacks and widgets. Premium helps cover the costs of running and maintaining this app, while supporting its continued development. It's completely optional, but every bit of support helps. Thank you!") {
                    row { Row2("Unlock Premium…", null, icon = Icons.Rounded.Star, onClick = onPremium) }
                    row { Row2("Restore Purchase", null, icon = Icons.Rounded.Restore) { Premium.restore(); onPremium() } }
                }
            }

            if (device != null) {
                val c = Gallery.controller(device)
                val tomomix = c as? TomomixController
                val tc = c as? TamaController
                // This device: how it looks, and (Tomomix) the names.
                group(
                    if (tomomix != null) "Tomomix" else device.title,
                    if (tomomix != null) "Tomomix's sky always fills your whole screen, free. Retro Screen adds big pixels and scan lines, like an old screen. Paper Cut makes the characters look cut out of paper, with soft shadows."
                    else themeHint(device),
                ) {
                    if (tomomix != null) {
                        if (tomomix.brain.phase == com.fluorescente.tomomix.tomomix.TomoBrain.Phase.alive) row {
                            Row2("Your tomomix", tomomix.petName?.ifEmpty { null } ?: "Name") { dialog = "petName" }
                        }
                        row { Toggle("Sound", null, !tomomix.muted) { tomomix.setMuted(!it); refresh++ } }
                        row { Toggle("Retro Screen", null, Settings.tomoRetro) { Settings.tomoRetro = it } }
                        row { Toggle("Paper Cut", null, Settings.tomoPaper) { Settings.tomoPaper = it } }
                        row {
                            Row2("How to Play", null, external = true) {
                                ctxT.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://salvichito.github.io/tomomix/how-to-play/")))
                            }
                        }
                    } else {
                        // Its own name, so two of the same model are easy to tell apart.
                        row { Row2("Name", device.title) { dialog = "tamaName" } }
                        row { ThemePicker(device, onPremium) }
                    }
                    if (tc != null && com.fluorescente.tomomix.core.OwnerName.supports(com.fluorescente.tomomix.core.RomLayout.layoutID(device))) row {
                        Row2("Your Name…", null) { dialog = "ownerName" }
                    }
                    if (device.family == Family.V3) row { Row2("Pet's Name…", null) { dialog = "v3PetName" } }
                    if (device.family == Family.V1) row { Row2("Screen Style…", null, chevron = true) { dialog = "screenStyle" } }
                    if (tc != null && com.fluorescente.tomomix.core.Figures.supports(device)) row {
                        val plugged = com.fluorescente.tomomix.core.Figures.pluggedId(device.id)
                        val name = plugged?.let { id -> com.fluorescente.tomomix.core.Figures.all().firstOrNull { it.id == id }?.name }
                        Row2("Figures", name, chevron = true) { dialog = "figures" }
                    }
                    if (tc != null && tc.supportsDownloads) row { Row2("Downloads", null, chevron = true) { dialog = "downloads" } }
                }

                // Care (Tomomix)
                if (tomomix != null) {
                    group("Care", "Hints show short words on screen: what your tomomix needs, and why it says no. Turn them off for the classic, wordless care. Notifications let your tomomix call you when it needs something. Easy makes it get hungry, unhappy and sick about 1.5 times slower, with more time to answer a call; Hard about 1.3 times faster. With No Deaths, its life never ends: an old tomomix stays old, and leaving it hungry or unhappy too long makes it sick instead.") {
                        row {
                            Toggle("Notifications", null, TomoCareSettings.notifications) {
                                TomoCareSettings.notifications = it; refresh++
                                if (it) requestNotificationPermission() else com.fluorescente.tomomix.tomomix.TomomixNotifications.cancel()
                            }
                        }
                        // On, but blocked by the system: nothing would ever arrive.
                        if (TomoCareSettings.notifications && !notifAllowed) row {
                            Row2("Allow Notifications…", "Notifications are off for Tomomix in Android Settings, so your tomomix can't call you.",
                                external = true) { openNotificationSettings(ctxT) }
                        }
                        row {
                            Choice("Difficulty", TomoCareSettings.Difficulty.entries.map { it.label }, TomoCareSettings.difficulty.ordinal) {
                                TomoCareSettings.difficulty = TomoCareSettings.Difficulty.entries[it]; refresh++
                            }
                        }
                        row { Toggle("No Deaths", null, TomoCareSettings.noDeaths) { TomoCareSettings.noDeaths = it; refresh++ } }
                        row { Toggle("Hints", null, TomoCareSettings.hints) { TomoCareSettings.hints = it; refresh++ } }
                    }
                }

                // Gameplay: the color devices' knobs. Meets/On get Speed only
                // (the game clock; they always stay awake), like iOS.
                val color = device.family == Family.CTAMA
                if (tc != null && (color || device.family == Family.T18)) {
                    group("Gameplay", if (color) "Speed and stay-awake apply to ${device.title} only. Catch-up controls how much time it ages through the next time it's opened or refreshed in the background."
                        else "Speed applies to ${device.title} only.") {
                        // One list of the steps, so 1× is always one tap away (iOS: a menu).
                        row {
                            val ladder = Settings.speedLadder
                            Picker("Speed", ladder.map { "${it}×" }, ladder.indexOf(Settings.speed(device)).coerceAtLeast(0)) {
                                Settings.setSpeed(device, ladder[it]); tc.applySettings()
                            }
                        }
                        if (color) row { Toggle("Stay awake", null, Settings.stayAwake(device)) { Settings.setStayAwake(device, it); tc.applySettings() } }
                        if (color) row {
                            Picker("Catch-up when away", listOf("Off", "Up to 1 hour", "Up to 6 hours", "Up to 24 hours"),
                                Settings.catchUpCapOptions.indexOf(Settings.catchUpCapHours)) {
                                Settings.catchUpCapHours = Settings.catchUpCapOptions[it]
                            }
                        }
                    }
                }

                // Gameplay for the devices without a separate clock chip: Speed runs the
                // whole toy faster, an option for getting through a phase quickly (iOS same).
                if (tc != null && device.family.hasWholeDeviceSpeed) {
                    group("Gameplay", "For getting through a phase quickly, like the baby stage. On ${device.title} the whole device speeds up, animations and buttons too, so set it back to 1× to play. Its clock runs ahead too. Sound is off above 2×. Speed applies to ${device.title} only.") {
                        row {
                            val ladder = Settings.wholeDeviceSpeedLadder
                            Picker("Speed", ladder.map { "${it}×" }, ladder.indexOf(Settings.wholeDeviceSpeed(device)).coerceAtLeast(0)) {
                                Settings.setSpeed(device, ladder[it]); tc.applySettings()
                            }
                        }
                    }
                }

                // Save
                group("Save", "A backup is kept automatically, about once an hour while you play.") {
                    row {
                        Row2("Export Save…", null, icon = Icons.Rounded.Upload) {
                            if (tomomix != null) {
                                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                                exportLauncher.launch("${tomomix.displayName} $stamp.${com.fluorescente.tomomix.tomomix.TomomixExport.EXTENSION}".replace('/', '-'))
                            } else if (tc != null) {
                                exportLauncher.launch(com.fluorescente.tomomix.data.SaveTransfer.fileName(device))
                            }
                        }
                    }
                    row { Row2("Import Save…", null, icon = Icons.Rounded.Download) { importLauncher.launch(arrayOf("*/*")) } }
                    row { Row2("Backups", null, icon = Icons.Rounded.Restore, chevron = true) { dialog = "backups" } }
                    if (tc != null) row { Row2("Restart (soft reset)…", null, icon = Icons.Rounded.RestartAlt) { dialog = "restart" } }
                    row { Row2(if (tomomix != null) "Delete Tomomix…" else "Delete ${device.title}…", null, danger = true, icon = Icons.Rounded.DeleteOutline) { dialog = "remove" } }
                }
            }

            // Sound & Haptics
            group("Sound & Haptics", "The slider sets the emulated devices' volume, from silent up to about the level of your device's other sounds; your device's volume buttons go from there. Respect Silent Mode mutes them when your device is silenced. Other Audio chooses whether music and podcasts keep playing alongside or pause while the app is open. These apply to every device.") {
                row {
                    var v by remember { mutableFloatStateOf(Settings.volume) }
                    Plain(headline = null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Rounded.VolumeMute, "Volume", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Slider(v, { v = it; NativeEngine.nSetVolume(it) }, Modifier.weight(1f).padding(horizontal = 8.dp),
                                onValueChangeFinished = { Settings.volume = v; com.fluorescente.tomomix.core.SoundPolicy.apply() })
                            Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                // Many tablets have no vibration motor: say so rather than offer a switch that does nothing.
                row { Toggle("Haptics", if (vibrates) null else "This device can't vibrate.", Settings.haptics && vibrates, enabled = vibrates) { Settings.haptics = it } }
                row { Toggle("Respect Silent Mode", null, Settings.respectSilentMode) {
                    Settings.respectSilentMode = it; com.fluorescente.tomomix.core.SoundPolicy.apply() } }
                row {
                    Choice("Other Audio", listOf("Mix", "Pause"), if (Settings.pauseOtherAudio) 1 else 0) {
                        Settings.pauseOtherAudio = it == 1; com.fluorescente.tomomix.core.SoundPolicy.foreground(it == 1)
                    }
                }
            }

            // Display. Only the color screens read the last two; the black-and-white
            // screens and Tomomix draw their own look and ignore them.
            val photosHint = "Logo: tilt your phone to see the holo and sparkle. Classic stays still and uses the least battery. " +
                "Photos & Videos: Clean saves just the screen. With Tomomix Frame adds the logo, the name and the buttons, ready to share."
            group("Display", if ((device?.family == Family.CTAMA || device?.family == Family.T18)) "$photosHint Sharp pixels keeps the LCD crisp when scaled up; turning it off smooths the pixel art instead. LCD Screen Effect adds scanlines and a glass reflection to match a real device's screen. These apply to every color device." else photosHint) {
                row {
                    Choice("Appearance", listOf("Auto", "Light", "Dark"), listOf("system", "light", "dark").indexOf(Settings.appearance).coerceAtLeast(0),
                        icons = listOf(Icons.Rounded.BrightnessAuto, Icons.Rounded.LightMode, Icons.Rounded.DarkMode)) {
                        Settings.appearance = listOf("system", "light", "dark")[it]
                    }
                }
                row { LogoPicker(device?.let { Settings.theme(it).effective(Premium.isPremium, it) }) }
                row {
                    var style by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(CaptureStyle.current) }
                    Choice("Photos & Videos", CaptureStyle.labels, CaptureStyle.ids.indexOf(style).coerceAtLeast(0)) {
                        style = CaptureStyle.ids[it]
                        CaptureStyle.current = style
                    }
                }
                if ((device?.family == Family.CTAMA || device?.family == Family.T18)) {
                    row { Toggle("Sharp pixels", null, Settings.sharpPixels) { Settings.sharpPixels = it } }
                    row { Toggle("LCD Screen Effect", null, Settings.lcdEffect) { Settings.lcdEffect = it } }
                }
                row {
                    val iconName = androidx.compose.runtime.remember(dialog) { com.fluorescente.tomomix.core.AppIcons.current(ctxT).label }
                    Row2("App Icon", iconName, chevron = true) { dialog = "appIcon" }
                }
            }

            // Controller: only while one is connected (iOS shows it the same way).
            if (controllers.isNotEmpty()) {
                val name = com.fluorescente.tomomix.core.GamepadInput.device(controllers.first())?.name ?: "Controller"
                group("Controller") {
                    row { Row2(if (controllers.size > 1) "${controllers.size} controllers" else name, "Buttons and remapping",
                        icon = Icons.Rounded.SportsEsports, chevron = true, onClick = onController) }
                }
            }

            // Reminders
            group("Reminders", "A plain nudge to open the app if you haven't in a while — it has no idea whether your devices actually need anything, just that time has passed. Applies app-wide, not just to ${device?.title ?: "this device"}.") {
                row {
                    Toggle("Reminder Notifications", null, Settings.remindersEnabled) {
                        Settings.remindersEnabled = it
                        if (it) requestNotificationPermission()
                    }
                }
                if (Settings.remindersEnabled && !notifAllowed) row {
                    Row2("Allow Notifications…", "Notifications are off for Tomomix in Android Settings, so reminders can't reach you.",
                        external = true) { openNotificationSettings(ctxT) }
                }
                if (Settings.remindersEnabled) row {
                    Picker("Remind me after", Settings.reminderIntervalOptions.map { "${it.toInt()} hours" },
                        Settings.reminderIntervalOptions.indexOf(Settings.reminderIntervalHours)) {
                        Settings.reminderIntervalHours = Settings.reminderIntervalOptions[it]
                    }
                }
            }

            // Live Translation (iOS liveTranslationSection). Android has Gemini
            // only (no on-device model that reads pictures on most phones), so
            // there's no engine choice: just the key.
            if (device != null && com.fluorescente.tomomix.core.LiveTranslation.supports(device)) {
                group("Live Translation (beta)", "Tap Translate Screen in the ⋯ menu to read the screen in English. Gemini reads the screen using a free API key from Google: get one at aistudio.google.com, no credit card needed. It only ever leaves this device to reach Google's own API.") {
                    if (geminiKeySet) {
                        row { Row2("API Key", "Key set", onClick = null) }
                        row { Row2("Change Gemini API Key…", null) { dialog = "geminiKey" } }
                        row { Row2("Remove key", null, danger = true) { com.fluorescente.tomomix.core.LiveTranslation.setKey(null) } }
                    } else {
                        row { Row2("Add Gemini API Key…", null) { dialog = "geminiKey" } }
                    }
                }
            }

            // Android only: the debug build's Premium preview, and the
            // privacy policy and licences Google Play asks an app to show.
            if (BuildConfig.DEBUG) {
                group("Test build") {
                    row { Toggle("Premium features", "Preview Premium features in this test build.", Settings.premiumOverride) { Settings.premiumOverride = it } }
                }
            }
            group("About") {
                row {
                    Row2("Privacy Policy", null, icon = Icons.Rounded.Policy, external = true) {
                        ctxT.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://salvichito.github.io/tomomix/privacy/")))
                    }
                }
                row { Row2("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", icon = Icons.Rounded.Info, onClick = null, subtitle = "Free software under the GNU GPL v3. Emulator cores: tamaemu, TamaLib, T7Emu, T18Emu and V3Emu by their authors; Nunito font under the SIL Open Font License.") }
            }
            item { Spacer(Modifier.navigationBarsPadding()) }
        }
    }

    transferMsg?.let { m ->
        AlertDialog({ transferMsg = null }, confirmButton = { TextButton({ transferMsg = null }) { Text("OK") } }, text = { Text(m) })
    }
    val tc = device?.let { Gallery.controller(it) } as? TamaController
    val tomo = device?.let { Gallery.controller(it) } as? TomomixController
    when (val d = dialog) {
        null -> {}
        "restart" -> if (device != null) Confirm("Restart ${device.title}?", restartMessage(device), "Restart", danger = true) {
            tc?.restartTama(); dialog = null; onBack()
        } ?: run { dialog = null }
        "remove" -> if (device != null) Confirm(
            if (tomo != null) "Delete your tomomix?" else "Delete ${device.title}?",
            if (tomo != null) "Your tomomix and its progress will be gone. You can add a new one later from the ⋯ menu."
            else "This deletes its firmware and save data from this device. It can be re-imported later, but progress will be lost.",
            "Delete", danger = true,
        ) {
            Gallery.remove(device); dialog = null; onBack()
        } ?: run { dialog = null }
        "backups" -> if (device != null) BackupsSheet(device, onRestored = { dialog = null; onBack() }) { dialog = null }
        "screenStyle" -> device?.let { ScreenStyleSheet(it) { dialog = null } }
        "figures" -> tc?.let { FigureSheet(it) { dialog = null } }
        "downloads" -> tc?.let { DownloadsSheet(it) { dialog = null } }
        "ownerName" -> if (device != null) OwnerNamePrompt(device, { dialog = null }) { bytes ->
            tc?.setName(bytes, 0); dialog = null
            transferMsg = "Name set. ${device.title} will use it from now on."
        }
        "v3PetName" -> if (device != null) OwnerNamePrompt(device, { dialog = null }, title = "Pet's Name", initial = "") { bytes ->
            tc?.setName(bytes, 1); dialog = null
            transferMsg = "Pet's name set. Friends will see it when you connect."
        }
        "tamaName" -> if (device != null) TextPrompt("Name", Settings.tamaName(device.id) ?: "", KeyboardType.Text, { dialog = null },
            placeholder = device.defaultTitle, allowBlank = true, maxLength = 32) { v ->
            Gallery.rename(device, v); dialog = null
        }
        "petName" -> TextPrompt("Your tomomix", tomo?.petName ?: "", KeyboardType.Text, { dialog = null }) { v ->
            tomo?.renamePet(v); dialog = null
        }
        "appIcon" -> AppIconSheet(onPremium) { dialog = null }
        "geminiKey" -> GeminiKeyPrompt({ dialog = null }) { v -> com.fluorescente.tomomix.core.LiveTranslation.setKey(v); dialog = null }
        else -> dialog = null
    }
}

/** Paste a Gemini key (iOS "Gemini API Key" alert). Never shows the saved key. */
@Composable
private fun GeminiKeyPrompt(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var v by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onSave(v.trim()) }, enabled = v.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text("Gemini API Key") },
        text = {
            Column {
                Text("Get a free key at aistudio.google.com — no credit card needed.")
                OutlinedTextField(v, { v = it }, singleLine = true, placeholder = { Text("Paste your Gemini API key") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false,
                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None),
                    modifier = Modifier.padding(top = 12.dp))
            }
        },
    )
}

/** What Restart does to the game, in the confirmation (iOS restartMessage). */
private fun restartMessage(d: TamaDevice) = when (d.family) {
    Family.V1 -> "Like taking the battery out and back in: this model keeps everything in memory, so the game starts over from the beginning. What's there now is kept in Backups, so you can undo this."
    Family.T7 -> "Like pressing the toy's reset button. What's there now is kept in Backups, so you can undo this."
    Family.J2ME -> "Closes the game and opens it again, like restarting it on the phone. Its own save is kept."
    Family.V3 -> "Like taking the battery out and back in: the game's own save is kept, and it starts again from it. What's there now is kept in Backups, so you can undo this."
    Family.T18 -> "Like taking the battery out and back in: the game's own save is kept, and it starts at CONTINUE / RESET ALL. What's there now is kept in Backups, so you can undo this."
    else -> "Same save data, but the CPU and clock reset — like taking the battery out and back in."
}

/**
 * Settings → Backups (iOS BackupListView): back up by hand, or go back to
 * one of the automatic backups.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupsSheet(device: TamaDevice, onRestored: () -> Unit, onDismiss: () -> Unit) {
    var refresh by remember { mutableStateOf(0) }
    var pending by remember { mutableStateOf<SaveBackup?>(null) }
    val backups = remember(refresh) { Backups.list(device.id) }
    val name = if (device.family == Family.TOMOMIX) "your tomomix" else device.title
    androidx.compose.material3.ModalBottomSheet(onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            item { Text("Backups", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
            item { Row2("Back Up Now", null, icon = Icons.Rounded.Backup) { Gallery.controller(device).backupNow(); refresh++ } }
            item { Hint("Tomomix keeps a backup of $name automatically, about once an hour while you play, and before anything that replaces its save. The 3 most recent are kept, plus one per day for the last week.") }
            if (backups.isEmpty()) item { Hint("No backups yet") }
            else item { Section("Restore") }
            items(backups, key = { it.folder.path }) { b -> BackupRow(b) { pending = b } }
        }
    }
    pending?.let { b ->
        val ago = android.text.format.DateUtils.getRelativeTimeSpanString(b.createdAt).toString().lowercase()
        AlertDialog(
            onDismissRequest = { pending = null },
            confirmButton = { TextButton({ Gallery.controller(device).restore(b); pending = null; onRestored() }) { Text("Restore") } },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } },
            title = { Text("Restore this backup?") },
            text = { Text("${device.title} goes back to exactly how it was $ago, including its clock. How it is right now is backed up first, so you can undo this.") },
        )
    }
}

/** Set Points (⋯, Premium): the models whose points total is mapped (iOS supportsPoints). */
internal fun supportsPoints(d: TamaDevice) = when (d.family) {
    Family.CTAMA -> d.modelID in listOf("plus-color", "id", "4u-plain", "id-melody", "idl", "ps", "4u", "plus-color-hexa")
    Family.T7, Family.T18, Family.V3 -> true
    else -> false
}

/**
 * Rows of one settings section, drawn as a Material 3 Expressive segmented
 * list: one rounded group per section, small gaps between rows (the
 * Android 16 Settings look). Rows read their shape from [LocalRowShapes];
 * outside a group (the sheets) they fall back to plain list rows.
 */
private class RowGroup {
    val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

private val LocalRowShapes = androidx.compose.runtime.compositionLocalOf<ListItemShapes?> { null }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun androidx.compose.foundation.lazy.LazyListScope.group(title: String?, hint: String? = null, build: RowGroup.() -> Unit) {
    val g = RowGroup().apply(build)
    if (g.rows.isEmpty()) return
    item {
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (title != null) Section(title)
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                g.rows.forEachIndexed { i, r ->
                    androidx.compose.runtime.CompositionLocalProvider(LocalRowShapes provides ListItemDefaults.segmentedShapes(i, g.rows.size)) { r() }
                }
            }
            if (hint != null) Hint(hint) else Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp).semantics { heading() })
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

/** Settings' backdrop, and the rows on it: a step lighter, so each group reads as a card. */
@Composable
private fun settingsBackground() = MaterialTheme.colorScheme.surfaceContainer

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun groupColors() = ListItemDefaults.segmentedColors(
    containerColor = if (isAppDark()) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerLowest,
)

/** One row: a segmented item inside a group, a plain list row outside one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Item(
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    supporting: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val shapes = LocalRowShapes.current
    when {
        shapes != null && onClick != null -> SegmentedListItem(onClick = onClick, shapes = shapes, colors = groupColors(),
            leadingContent = leading, trailingContent = trailing, supportingContent = supporting, content = content)
        shapes != null -> SegmentedListItem(shapes = shapes, colors = groupColors(),
            leadingContent = leading, trailingContent = trailing, supportingContent = supporting, content = content)
        onClick != null -> ListItem(onClick = onClick, leadingContent = leading, trailingContent = trailing,
            supportingContent = supporting, colors = ListItemDefaults.colors(containerColor = Color.Transparent), content = content)
        else -> ListItem(leadingContent = leading, trailingContent = trailing,
            supportingContent = supporting, colors = ListItemDefaults.colors(containerColor = Color.Transparent), content = content)
    }
}

/** A row with custom trailing controls, or a whole custom body (the volume slider). */
@Composable
private fun Plain(
    headline: String?, icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null, body: (@Composable () -> Unit)? = null,
) {
    Item(
        leading = icon?.let { { Icon(it, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) } },
        trailing = trailing,
    ) {
        if (headline != null) Text(headline)
        body?.invoke()
    }
}

@Composable
private fun Row2(
    title: String, subtitle: String?, danger: Boolean = false,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    chevron: Boolean = false, external: Boolean = false,
    onClick: (() -> Unit)?,
) {
    val tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Item(
        onClick = onClick,
        supporting = subtitle?.let { { Text(it) } },
        leading = icon?.let { { Icon(it, null, tint = if (it == Icons.Rounded.Star) MaterialTheme.colorScheme.primary else tint) } },
        trailing = when {
            external -> { { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Opens in browser", tint = tint) } }
            chevron -> { { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = tint) } }
            else -> null
        },
    ) { Text(title, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) }
}

/** A switch row; the whole row toggles it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Toggle(title: String, subtitle: String?, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    // A plain clickable row (not the "checked" list item, which also tints the
    // whole row when on): the switch alone shows the state, as in Android Settings.
    // Disabled: greyed out, not tappable, and the subtitle says why.
    val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Item(
        onClick = if (enabled) ({ onChange(!value) }) else null,
        supporting = subtitle?.let { { Text(it) } },
        trailing = { Switch(value, onCheckedChange = null, enabled = enabled) },
    ) { Text(title, color = if (enabled) Color.Unspecified else dim) }
}

/** Whether this phone or tablet can vibrate at all (many tablets can't). */
@Composable
private fun canVibrate(): Boolean {
    val ctx = LocalContext.current
    return remember {
        val v = if (android.os.Build.VERSION.SDK_INT >= 31)
            ctx.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") ctx.getSystemService(android.os.Vibrator::class.java)
        v?.hasVibrator() == true
    }
}

/**
 * Whether the system lets this app post notifications, checked again each
 * time the screen comes back (the user may have just changed it).
 */
@Composable
private fun notificationsAllowed(): Boolean {
    val ctx = LocalContext.current
    var allowed by remember { mutableStateOf(androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        allowed = androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        onPauseOrDispose { }
    }
    return allowed
}

/** Opens this app's page in the system notification settings. */
private fun openNotificationSettings(ctx: android.content.Context) {
    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName))
}

/**
 * A choice from a longer list (4+ options): the row shows the current value
 * under its title; a tap opens a bottom sheet of radio rows (Material's
 * settings pattern; iOS shows the same options in a menu).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Picker(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Item(
        onClick = { open = true },
        supporting = { Text(options.getOrElse(selected) { "" }, color = MaterialTheme.colorScheme.primary) },
        trailing = { Icon(Icons.Rounded.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    ) { Text(title) }
    if (open) {
        val sheet = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val scope = rememberCoroutineScope()
        androidx.compose.material3.ModalBottomSheet({ open = false }, sheetState = sheet) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp).selectableGroup()) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                options.forEachIndexed { i, label ->
                    ListItem(
                        leadingContent = { RadioButton(i == selected, onClick = null) },
                        modifier = Modifier.selectable(i == selected, role = androidx.compose.ui.semantics.Role.RadioButton) {
                            onSelect(i)
                            scope.launch { sheet.hide() }.invokeOnCompletion { open = false }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    ) { Text(label) }
                }
            }
        }
    }
}

/** A choice from 2–3 short options: a Material 3 segmented button row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choice(
    title: String, options: List<String>, selected: Int,
    icons: List<androidx.compose.ui.graphics.vector.ImageVector>? = null, onSelect: (Int) -> Unit,
) {
    Item(supporting = {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            options.forEachIndexed { i, label ->
                SegmentedButton(
                    selected = i == selected, onClick = { onSelect(i) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                    icon = {
                        val ic = icons?.getOrNull(i)
                        // With icons, each keeps its own (the fill shows which is on);
                        // without, the usual checkmark on the selected one.
                        if (ic == null) SegmentedButtonDefaults.Icon(i == selected)
                        else Icon(ic, null, Modifier.size(SegmentedButtonDefaults.IconSize))
                    },
                ) { Text(label, maxLines = 1) }
            }
        }
    }) { Text(title) }
}

/**
 * The theme group's footer: iOS ThemePickerView's wording, after the line
 * Android already had. Says why Ambient is greyed out on a black-and-white
 * Tama, and what's free.
 */
private fun themeHint(device: TamaDevice): String {
    var text = "Theme is the backdrop behind ${device.title}. Each device keeps its own. " +
        if (AppTheme.supportsAmbient(device)) "Ambient glows with ${device.title}'s own screen colors."
        else "Ambient glows with a device's own screen colors, so it only works on color devices."
    if (!Premium.isPremium) text += " Tomomix Purple is always free. Ambient and the other colors come with Premium."
    return text
}

/** A color with its saturation taken out (iOS .saturation(0)). */
private fun greyOf(c: Color): Color {
    val l = 0.299f * c.red + 0.587f * c.green + 0.114f * c.blue
    return Color(l, l, l, c.alpha)
}

/**
 * Settings > Display > Logo (iOS LogoStylePickerView): a row of tiles like
 * the theme picker, each the live logo in that style over this Tama's own
 * backdrop. Free for everyone.
 */
@Composable
private fun LogoPicker(theme: AppTheme?) {
    val current = LogoStyle.current
    val dark = isAppDark()
    val stops = theme?.let { if (dark) it.dark else it.light }
    val brush = when {
        theme == null -> Brush.verticalGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.surfaceContainerHighest))
        stops != null -> Brush.verticalGradient(listOf(Color(0xFF000000 or stops.first), Color(0xFF000000 or stops.second)))
        else -> Brush.sweepGradient(listOf(Color(0xFFFF9AC8), Color(0xFF9AD0FF), Color(0xFFB4F0B0), Color(0xFFFFE08A), Color(0xFFFF9AC8)))
    }
    Item(supporting = {
        LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(LogoStyle.ids) { id ->
                val selected = id == current
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                        .selectable(selected, role = androidx.compose.ui.semantics.Role.RadioButton) { LogoStyle.current = id }
                        .semantics { contentDescription = LogoStyle.label(id) }
                        .padding(2.dp),
                ) {
                    Box(Modifier.size(132.dp, 72.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.matchParentSize()
                                .clip(RoundedCornerShape(16.dp))
                                .background(brush)
                                .border(if (selected) 3.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                    RoundedCornerShape(16.dp)),
                        )
                        ShellLogo(rowWidth = 120.dp, styleOverride = id)
                    }
                    Text(LogoStyle.label(id), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }) { Text("Logo") }
}

/**
 * Each device's theme (iOS ThemePickerView, same rules). On a Tama that
 * can't glow, the Ambient tile stays in its place, greyed out and labelled
 * "Color devices only", and can't be picked. The check follows what's
 * actually showing, not a pick that's locked or can't show.
 */
@Composable
private fun ThemePicker(device: TamaDevice, onPremium: () -> Unit) {
    val current = Settings.theme(device).effective(Premium.isPremium, device)
    val dark = isAppDark()
    Item(supporting = {
        LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(AppTheme.entries) { t ->
                val unavailable = t == AppTheme.AMBIENT && !AppTheme.supportsAmbient(device)
                val locked = !unavailable && t.isPremium && !Premium.isPremium
                val selected = t == current
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                        .selectable(selected, enabled = !unavailable, role = androidx.compose.ui.semantics.Role.RadioButton) {
                            if (locked) onPremium() else Settings.setTheme(device, t)
                        }
                        .semantics {
                            when {
                                unavailable -> stateDescription = "Color devices only"
                                locked -> stateDescription = "Premium"
                            }
                        }
                        .padding(2.dp),
                ) {
                    // Greyed out like iOS (no color, 45% opacity) when it can't be used.
                    val tone: (Color) -> Color = { c -> if (unavailable) greyOf(c) else c }
                    val stops = if (dark) t.dark else t.light
                    val brush = if (stops != null) Brush.verticalGradient(listOf(tone(Color(0xFF000000 or stops.first)), tone(Color(0xFF000000 or stops.second))))
                    else Brush.sweepGradient(listOf(Color(0xFFFF9AC8), Color(0xFF9AD0FF), Color(0xFFB4F0B0), Color(0xFFFFE08A), Color(0xFFFF9AC8)).map(tone))
                    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.matchParentSize()
                                .graphicsLayer { alpha = if (unavailable) 0.45f else 1f }
                                .clip(RoundedCornerShape(16.dp))
                                .background(brush)
                                .border(if (selected) 3.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                    RoundedCornerShape(16.dp)),
                        )
                        when {
                            unavailable -> Text(
                                "Color devices only", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.padding(4.dp),
                            )
                            locked -> Icon(
                                Icons.Rounded.Lock, null, tint = Color.White,
                                modifier = Modifier.size(22.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp),
                            )
                            selected -> Icon(
                                Icons.Rounded.Check, null, tint = Color.White,
                                modifier = Modifier.size(22.dp).background(MaterialTheme.colorScheme.primary, CircleShape).padding(3.dp),
                            )
                        }
                    }
                    Text(t.label, style = MaterialTheme.typography.labelSmall,
                        color = if (unavailable) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f) else Color.Unspecified,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }) { Text("Theme") }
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
private fun TextPrompt(
    title: String, initial: String, type: KeyboardType, onDismiss: () -> Unit,
    placeholder: String? = null, allowBlank: Boolean = false, maxLength: Int = Int.MAX_VALUE,
    onDone: (String) -> Unit,
) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onDone(v) }, enabled = allowBlank || v.isNotBlank()) { Text("Set") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text(title) },
        text = {
            OutlinedTextField(v, { v = it.take(maxLength) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = type),
                placeholder = placeholder?.let { p -> { Text(p) } })
        },
    )
}

@Composable
private fun OwnerNamePrompt(
    device: TamaDevice, onDismiss: () -> Unit, title: String = "Your Name", initial: String? = null,
    onDone: (ByteArray) -> Unit,
) {
    val ownerName = initial == null
    var v by remember { mutableStateOf(initial ?: Settings.ownerName) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                com.fluorescente.tomomix.core.OwnerName.encode(v, com.fluorescente.tomomix.core.RomLayout.layoutID(device))
                    .onSuccess { if (ownerName) Settings.ownerName = v.trim(); onDone(it) }
                    .onFailure { error = it.message }
            }) { Text("Set") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text(title) },
        text = {
            Column {
                Text(com.fluorescente.tomomix.core.OwnerName.hint(com.fluorescente.tomomix.core.RomLayout.layoutID(device)), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(v, { v = it; error = null }, singleLine = true, isError = error != null,
                    supportingText = error?.let { { Text(it) } })
            }
        },
    )
}
