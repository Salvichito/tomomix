package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoLibrary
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.BuildConfig
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.Gallery
import com.fluorescente.tomomix.core.NativeEngine
import com.fluorescente.tomomix.core.TamaController
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.core.capitalizedName
import com.fluorescente.tomomix.data.AppTheme
import com.fluorescente.tomomix.data.ButtonColor
import com.fluorescente.tomomix.data.ButtonGloss
import com.fluorescente.tomomix.data.Backups
import com.fluorescente.tomomix.data.SaveBackup
import com.fluorescente.tomomix.data.GlobalClock
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomoCareSettings
import com.fluorescente.tomomix.tomomix.TomomixController
import java.text.DateFormat
import java.util.Date

/**
 * The gear button's screen, for whichever device is on screen. Same
 * sections, order, wording and per-device rules as the iOS SettingsView:
 * this device's card, its own settings and save, then "All Devices & App"
 * (Premium and the settings stored once for the whole app).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onPremium: () -> Unit, onController: () -> Unit = {}, onSync: () -> Unit = {}, onGrowthChart: () -> Unit = {}) {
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
    /** Global Clock changed while Settings is open: offer to set every device's clock. */
    var clockChanged by remember { mutableStateOf(false) }
    // Read here so any Global Clock change redraws the list.
    @Suppress("UNUSED_VARIABLE") val clockTick = GlobalClock.offsetHours
    val ctxT = LocalContext.current
    var transferMsg by remember { mutableStateOf<String?>(null) }
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument(com.fluorescente.tomomix.data.SaveTransfer.MIME)) { uri ->
        val d = device; val c = d?.let { Gallery.controller(it) }
        if (uri != null && d != null && c is TamaController) c.withSaveFiles {
            runCatching { com.fluorescente.tomomix.data.SaveTransfer.export(ctxT, d, uri) }
                .onFailure { transferMsg = it.message ?: tr(R.string.couldn_t_export_the_save) }
        }
        if (uri != null && c is TomomixController) {
            runCatching { ctxT.contentResolver.openOutputStream(uri)!!.use { it.write(c.exportJson().toByteArray()) } }
                .onFailure { transferMsg = it.message ?: tr(R.string.couldn_t_export_the_save) }
        }
    }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val d = device; val c = d?.let { Gallery.controller(it) }
        if (uri != null && d != null && c is TamaController) c.withSaveFiles {
            runCatching { com.fluorescente.tomomix.data.SaveTransfer.import(ctxT, d, uri) }
                .onSuccess { transferMsg = tr(R.string.save_imported_the_save_it_replaced_is_in) }.onFailure { transferMsg = it.message }
        }
        if (uri != null && c is TomomixController) {
            runCatching { c.importJson(ctxT.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.toString(Charsets.UTF_8)) }
                .onSuccess { transferMsg = tr(R.string.save_imported_the_save_it_replaced_is_in); refresh++ }
                .onFailure { transferMsg = it.message ?: tr(R.string.this_isn_t_a_tomomix_save_file) }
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
                title = { Text(tr(R.string.settings)) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back)) } },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = settingsBackground(), scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 8.dp, bottom = 32.dp)) {
            if (device != null) {
                val c = Gallery.controller(device)
                val tomomix = c as? TomomixController
                val tc = c as? TamaController
                // Part 1, this device only (iOS same): a card naming it, then
                // only the settings stored for this one device, with plain
                // headers, since the card already says which device.
                item {
                    Row(Modifier.padding(horizontal = 32.dp, vertical = 8.dp).semantics(mergeDescendants = true) { heading() },
                        verticalAlignment = Alignment.CenterVertically) {
                        DeviceThumbnail(device, 56.dp)
                        Column(Modifier.padding(start = 16.dp)) {
                            Text(if (tomomix != null) "Tomomix" else device.title, style = MaterialTheme.typography.titleLarge,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(tr(R.string.this_device_only_hint), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                // How it looks, and (Tomomix) the names.
                group(
                    null,
                    if (tomomix != null) tr(R.string.tomomix_s_sky_always_fills_your_whole_sc)
                    else themeHint(device),
                ) {
                    if (tomomix != null) {
                        if (tomomix.brain.phase == com.fluorescente.tomomix.tomomix.TomoBrain.Phase.alive) row {
                            Row2(tr(R.string.your_tomomix), tomomix.petName?.ifEmpty { null } ?: tr(R.string.name)) { dialog = "petName" }
                        }
                        row { Toggle(tr(R.string.sound), null, !tomomix.muted) { tomomix.setMuted(!it); refresh++ } }
                        row { Toggle(tr(R.string.retro_screen), null, Settings.tomoRetro) { Settings.tomoRetro = it } }
                        row { Toggle(tr(R.string.paper_cut), null, Settings.tomoPaper) { Settings.tomoPaper = it } }
                        row { Row2(tr(R.string.growth_chart), null, chevron = true, onClick = onGrowthChart) }
                        row {
                            Row2(tr(R.string.how_to_play), null, external = true) {
                                ctxT.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://salvichito.github.io/tomomix/how-to-play/")))
                            }
                        }
                    } else {
                        // Its own name, so two of the same model are easy to tell apart.
                        row { Row2(tr(R.string.name), device.title) { dialog = "tamaName" } }
                        row { ThemePicker(device, onPremium) }
                    }
                    // Each device's own A/B/C colors, like its theme (Tomomix too).
                    row { ButtonColorPicker(device, Settings.theme(device).effective(Premium.isPremium, device), onPremium) }
                    if (tc != null && com.fluorescente.tomomix.core.OwnerName.supports(com.fluorescente.tomomix.core.RomLayout.layoutID(device))) row {
                        Row2(tr(R.string.your_name_2), null) { dialog = "ownerName" }
                    }
                    if (device.family == Family.V3) row { Row2(tr(R.string.pet_s_name_2), null) { dialog = "v3PetName" } }
                    // Not the Uratama: it has no Password menu.
                    if (tc != null && device.modelID == "connection-v3") row { Row2(tr(R.string.pw_title), null, chevron = true) { dialog = "passwords" } }
                    if (device.family == Family.V1) row { Row2(tr(R.string.screen_style_2), null, chevron = true) { dialog = "screenStyle" } }
                    if (tc != null && com.fluorescente.tomomix.core.Figures.supports(device)) row {
                        val plugged = com.fluorescente.tomomix.core.Figures.pluggedId(device.id)
                        val name = plugged?.let { id -> com.fluorescente.tomomix.core.Figures.all().firstOrNull { it.id == id }?.name }
                        Row2(tr(R.string.figures), name, chevron = true) { dialog = "figures" }
                    }
                    if (tc != null && tc.supportsDownloads) row { Row2(tr(R.string.downloads), null, chevron = true) { dialog = "downloads" } }
                    // Only the Smart's game fades, so it lives with the device (iOS: same).
                    if (device.family == Family.SMART) row { Toggle(tr(R.string.skip_fades), null, Settings.smartSkipFades) { Settings.smartSkipFades = it } }
                }

                // Care (Tomomix)
                if (tomomix != null) {
                    group(tr(R.string.care), tr(R.string.hints_show_short_words_on_screen_what_yo)) {
                        row {
                            Toggle(tr(R.string.notifications), null, TomoCareSettings.notifications) {
                                TomoCareSettings.notifications = it; refresh++
                                if (it) requestNotificationPermission() else com.fluorescente.tomomix.tomomix.TomomixNotifications.cancel()
                            }
                        }
                        // On, but blocked by the system: nothing would ever arrive.
                        if (TomoCareSettings.notifications && !notifAllowed) row {
                            Row2(tr(R.string.allow_notifications), tr(R.string.notifications_are_off_for_tomomix_in_and_2),
                                external = true) { openNotificationSettings(ctxT) }
                        }
                        row {
                            Choice(tr(R.string.difficulty), TomoCareSettings.Difficulty.entries.map { it.label }, TomoCareSettings.difficulty.ordinal) {
                                TomoCareSettings.difficulty = TomoCareSettings.Difficulty.entries[it]; refresh++
                            }
                        }
                        row { Toggle(tr(R.string.no_deaths), null, TomoCareSettings.noDeaths) { TomoCareSettings.noDeaths = it; refresh++ } }
                        row { Toggle(tr(R.string.hints), null, TomoCareSettings.hints) { TomoCareSettings.hints = it; refresh++ } }
                    }
                }

                // Gameplay: the color devices' knobs. Meets/On get Speed only
                // (the game clock; they always stay awake), like iOS.
                val color = device.family == Family.CTAMA && !device.isStation
                if (tc != null && (color || device.family == Family.T18)) {
                    group(tr(R.string.gameplay)) {
                        // One list of the steps, so 1× is always one tap away (iOS: a menu).
                        row {
                            val ladder = Settings.speedLadder
                            Picker(tr(R.string.speed), ladder.map { "${it}×" }, ladder.indexOf(Settings.speed(device)).coerceAtLeast(0)) {
                                Settings.setSpeed(device, ladder[it]); tc.applySettings()
                            }
                        }
                        if (color) row { Toggle(tr(R.string.stay_awake), null, Settings.stayAwake(device)) { Settings.setStayAwake(device, it); tc.applySettings() } }
                    }
                }

                // Gameplay for the devices without a separate clock chip: Speed runs the
                // whole toy faster, an option for getting through a phase quickly (iOS same).
                if (tc != null && device.family.hasWholeDeviceSpeed) {
                    group(tr(R.string.gameplay), tr(R.string.for_getting_through_a_phase_quickly_like, device.title)) {
                        row {
                            val ladder = Settings.wholeDeviceSpeedLadder
                            Picker(tr(R.string.speed), ladder.map { "${it}×" }, ladder.indexOf(Settings.wholeDeviceSpeed(device)).coerceAtLeast(0)) {
                                Settings.setSpeed(device, ladder[it]); tc.applySettings()
                            }
                        }
                    }
                }

                // Gameplay for Pix and m!x (only the toy's clock runs faster) and the Smart
                // (its clock up to 10×, the whole toy at 30× and 60×). iOS same.
                if (tc != null && (device.family == Family.MIX || device.family == Family.SMART || device.family == Family.PIX)) {
                    val info = if (device.family == Family.SMART) R.string.speed_info_smart else R.string.speed_info_clock_only
                    group(tr(R.string.gameplay), tr(info, device.title)) {
                        row {
                            val ladder = if (device.family.speedStopsAt60) Settings.wholeDeviceSpeedLadder else Settings.speedLadder
                            val now = if (device.family.speedStopsAt60) Settings.wholeDeviceSpeed(device) else Settings.speed(device)
                            Picker(tr(R.string.speed), ladder.map { "${it}×" }, ladder.indexOf(now).coerceAtLeast(0)) {
                                Settings.setSpeed(device, ladder[it]); tc.applySettings()
                            }
                        }
                    }
                }

                // Clock, this device: Same as All Devices (the app-wide Clock below)
                // or its own offset (0 = the phone's real time). iOS deviceClockSection.
                if (tomomix != null || tc?.supportsGlobalClock == true) {
                    val own = GlobalClock.hasOwnOffset(device)
                    group(tr(R.string.clock), if (own) tr(R.string.x_keeps_its_own_time, device.title) else tr(R.string.x_follows_the_clock_setting_for_all, device.title)) {
                        row {
                            Choice(tr(R.string.time), listOf(tr(R.string.same_as_all_devices), tr(R.string.own_offset)), if (own) 1 else 0) {
                                GlobalClock.setOwnOffset(device, it == 1)
                                GlobalClock.requestSync(device); tc?.syncClockToNow()
                            }
                        }
                        if (own) row {
                            OffsetStepper(tr(R.string.offset), GlobalClock.ownOffsetHours(device)) {
                                GlobalClock.setOwnOffsetHours(device, it)
                                GlobalClock.requestSync(device); tc?.syncClockToNow()
                            }
                        }
                    }
                }

                // Save
                group(tr(R.string.save), note = tr(R.string.a_backup_is_kept_automatically_about_onc)) {
                    row {
                        Row2(tr(R.string.export_save), null, icon = Icons.Rounded.Upload) {
                            if (tomomix != null) {
                                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                                exportLauncher.launch("${tomomix.displayName} $stamp.${com.fluorescente.tomomix.tomomix.TomomixExport.EXTENSION}".replace('/', '-'))
                            } else if (tc != null) {
                                exportLauncher.launch(com.fluorescente.tomomix.data.SaveTransfer.fileName(device))
                            }
                        }
                    }
                    row { Row2(tr(R.string.import_save), null, icon = Icons.Rounded.Download) { importLauncher.launch(arrayOf("*/*")) } }
                    row { Row2(tr(R.string.backups), null, icon = Icons.Rounded.Restore, chevron = true) { dialog = "backups" } }
                    if (tc != null) row { Row2(tr(R.string.restart_soft_reset), null, icon = Icons.Rounded.RestartAlt) { dialog = "restart" } }
                    row { Row2(if (tomomix != null) tr(R.string.delete_tomomix) else tr(R.string.delete_x_3, device.title), null, danger = true, icon = Icons.Rounded.DeleteOutline) { dialog = "remove" } }
                }
            }

            // Part 2, "All Devices & App": settings stored once for the whole
            // app. Its title opens it, over Premium (iOS same).
            item {
                Column(Modifier.padding(start = 32.dp, end = 32.dp, top = if (device != null) 28.dp else 8.dp, bottom = 4.dp)) {
                    Text(tr(R.string.all_devices_app), style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() })
                    Text(tr(R.string.all_devices_app_hint), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // Premium
            if (Premium.isPremium) {
                group(null) { row { Row2(tr(R.string.premium_unlocked), null, icon = Icons.Rounded.Star, onClick = null) } }
            } else {
                group(null, note = tr(R.string.unlocks_more_than_one_device_ambient_bac)) {
                    row { Row2(tr(R.string.unlock_premium), null, icon = Icons.Rounded.Star, onClick = onPremium) }
                    row { Row2(tr(R.string.restore_purchase), null, icon = Icons.Rounded.Restore) { Premium.restore(); onPremium() } }
                }
            }
            // Sync (Premium only: a free device opens Premium at once, iOS same).
            group(null, note = tr(R.string.keep_your_pets_on_all_your_devices)) {
                row {
                    val syncOn by com.fluorescente.tomomix.core.Sync.secret.collectAsState()
                    Row2(
                        tr(R.string.sync),
                        when { !Premium.isPremium -> "Premium"; syncOn != null -> tr(R.string.on); else -> tr(R.string.off) },
                        icon = Icons.Rounded.Sync, chevron = true,
                    ) { if (Premium.isPremium) onSync() else onPremium() }
                }
            }

            // Sound & Haptics
            group(tr(R.string.sound_haptics), tr(R.string.the_slider_sets_the_emulated_devices_vol)) {
                row {
                    var v by remember { mutableFloatStateOf(Settings.volume) }
                    Plain(headline = null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Rounded.VolumeMute, tr(R.string.volume), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            @Suppress("DEPRECATION") Slider(v, { v = it; NativeEngine.nSetVolume(it) }, Modifier.weight(1f).padding(horizontal = 8.dp),
                                onValueChangeFinished = { Settings.volume = v; com.fluorescente.tomomix.core.SoundPolicy.apply() })
                            Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                // Many tablets have no vibration motor: say so rather than offer a switch that does nothing.
                row { Toggle(tr(R.string.haptics), if (vibrates) null else tr(R.string.this_device_can_t_vibrate), Settings.haptics && vibrates, enabled = vibrates) { Settings.haptics = it } }
                row { Toggle(tr(R.string.respect_silent_mode), null, Settings.respectSilentMode) {
                    Settings.respectSilentMode = it; com.fluorescente.tomomix.core.SoundPolicy.apply() } }
                row {
                    Choice(tr(R.string.other_audio), listOf(tr(R.string.mix), tr(R.string.pause)), if (Settings.pauseOtherAudio) 1 else 0) {
                        Settings.pauseOtherAudio = it == 1; com.fluorescente.tomomix.core.SoundPolicy.foreground(it == 1)
                    }
                }
            }

            // Display. Only the color screens read Sharp pixels and LCD Screen Effect; the black-and-white
            // screens and Tomomix draw their own look and ignore them.
            val photosHint = tr(R.string.logo_tilt_your_phone_to_see_the_holo_and) + tr(R.string.no_logo_hint) + " " +
                tr(R.string.photos_videos_clean_saves_just_the_scree) + " " + tr(R.string.copy_frame_hint) + " " + tr(R.string.bc_display_hint)
            val lcd = device?.family?.usesLcdView == true
            // Every device's screen has a glare; Tomomix's only in Retro Screen.
            val hasGlare = device != null && (device.family != Family.TOMOMIX || Settings.tomoRetro)
            group(tr(R.string.display), (if (lcd) tr(R.string.x_sharp_pixels_keeps_the_lcd_crisp_when, photosHint) else photosHint) +
                " " + tr(R.string.pet_stats_hint) + (if (hasGlare) " " + tr(R.string.screen_glare_hint) else "")) {
                row {
                    Choice(tr(R.string.appearance), listOf(tr(R.string.auto), tr(R.string.light), tr(R.string.dark)), listOf("system", "light", "dark").indexOf(Settings.appearance).coerceAtLeast(0),
                        icons = listOf(Icons.Rounded.BrightnessAuto, Icons.Rounded.LightMode, Icons.Rounded.DarkMode)) {
                        Settings.appearance = listOf("system", "light", "dark")[it]
                    }
                }
                row { LogoPicker(device?.let { Settings.theme(it).effective(Premium.isPremium, it) }, device?.id, onPremium) }
                row { Toggle(tr(R.string.camera_video_buttons), null, Settings.showCaptureButtons) { Settings.showCaptureButtons = it } }
                if (device != null && com.fluorescente.tomomix.core.LiveTranslation.supports(device)) {
                    row { Toggle(tr(R.string.translate_button), null, Settings.showTranslateButton) { Settings.showTranslateButton = it } }
                }
                row { Toggle(tr(R.string.pet_stats), null, Settings.showPetStats) { Settings.showPetStats = it } }
                if (com.fluorescente.tomomix.core.Friends.isSetUp) {
                    row { Toggle(tr(R.string.friends_show_avatar), null, Settings.showFriendsAvatar) { Settings.showFriendsAvatar = it } }
                }
                row {
                    var style by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(CaptureStyle.current) }
                    Choice(tr(R.string.photos_videos), CaptureStyle.labels, CaptureStyle.ids.indexOf(style).coerceAtLeast(0)) {
                        style = CaptureStyle.ids[it]
                        CaptureStyle.current = style
                    }
                }
                row {
                    ToggleChoice(tr(R.string.copy_pictures_to_clipboard), Settings.copyPicturesToClipboard, { Settings.copyPicturesToClipboard = it },
                        CaptureStyle.labels, if (Settings.copyWithFrame) 1 else 0) { Settings.copyWithFrame = it == 1 }
                }
                if (lcd) {
                    row { Toggle(tr(R.string.sharp_pixels), null, Settings.sharpPixels) { Settings.sharpPixels = it } }
                    row { Toggle(tr(R.string.lcd_screen_effect), null, Settings.lcdEffect) {
                        Settings.lcdEffect = it
                        com.fluorescente.tomomix.widget.TamaWidget.refresh()
                    } }
                }
                if (hasGlare) row { Toggle(tr(R.string.screen_glare), null, Settings.screenGlare) {
                    Settings.screenGlare = it
                    com.fluorescente.tomomix.widget.TamaWidget.refresh()
                } }
                row {
                    val iconName = androidx.compose.runtime.remember(dialog) { com.fluorescente.tomomix.core.AppIcons.current(ctxT).label }
                    Row2(tr(R.string.app_icon), iconName, chevron = true) { dialog = "appIcon" }
                }
            }

            // Clock, every device (iOS clockSection): Real Time (the phone's) or
            // Shifted, a number of hours ahead or behind. Devices keeping their
            // own offset are listed, so none is hidden.
            group(tr(R.string.clock), tr(R.string.global_clock_hint_v2)) {
                row {
                    Choice(tr(R.string.time), listOf(tr(R.string.real_time), tr(R.string.shifted)), if (GlobalClock.isShifted) 1 else 0) {
                        GlobalClock.isShifted = it == 1; clockChanged = true
                    }
                }
                if (GlobalClock.isShifted) row {
                    OffsetStepper(tr(R.string.offset), GlobalClock.offsetHours) { GlobalClock.offsetHours = it; clockChanged = true }
                }
                owned.filter { GlobalClock.hasOwnOffset(it) }.forEach { other ->
                    row { Row2(other.title, tr(R.string.own_offset_x, GlobalClock.describe(GlobalClock.ownOffsetHours(other))), onClick = null) }
                }
                // Also any time Shifted is on: devices added since, or a shift
                // set in an earlier visit, can take it from here.
                if (clockChanged || GlobalClock.isShifted) row {
                    Row2(tr(R.string.set_all_device_clocks_now), null) { dialog = "setClocks" }
                }
            }

            // Controller: only while one is connected (iOS shows it the same way).
            if (controllers.isNotEmpty()) {
                val name = com.fluorescente.tomomix.core.GamepadInput.device(controllers.first())?.name ?: tr(R.string.controller)
                group(tr(R.string.controller)) {
                    row { Row2(if (controllers.size > 1) tr(R.string.x_controllers, controllers.size) else name, tr(R.string.buttons_and_remapping),
                        icon = Icons.Rounded.SportsEsports, chevron = true, onClick = onController) }
                }
            }

            // Reminders
            group(tr(R.string.reminders), tr(R.string.a_plain_nudge_to_open_the_app_if_you_hav, device?.title ?: tr(R.string.this_device))) {
                row {
                    Toggle(tr(R.string.reminder_notifications), null, Settings.remindersEnabled) {
                        Settings.remindersEnabled = it
                        if (it) requestNotificationPermission()
                    }
                }
                if (Settings.remindersEnabled && !notifAllowed) row {
                    Row2(tr(R.string.allow_notifications), tr(R.string.notifications_are_off_for_tomomix_in_and),
                        external = true) { openNotificationSettings(ctxT) }
                }
                if (Settings.remindersEnabled) row {
                    Picker(tr(R.string.remind_me_after), Settings.reminderIntervalOptions.map { tr(R.string.x_hours, it.toInt()) },
                        Settings.reminderIntervalOptions.indexOf(Settings.reminderIntervalHours)) {
                        Settings.reminderIntervalHours = Settings.reminderIntervalOptions[it]
                    }
                }
            }

            // Live Translation (iOS liveTranslationSection). Android has Gemini
            // only (no on-device model that reads pictures on most phones), so
            // there's no engine choice: just the key.
            if (device != null && com.fluorescente.tomomix.core.LiveTranslation.supports(device)) {
                group(tr(R.string.live_translation_beta), tr(R.string.tap_translate_screen_in_the_menu_to_read)) {
                    if (geminiKeySet) {
                        row { Row2(tr(R.string.api_key), tr(R.string.key_set), onClick = null) }
                        row { Row2(tr(R.string.change_gemini_api_key), null) { dialog = "geminiKey" } }
                        row { Row2(tr(R.string.remove_key), null, danger = true) { com.fluorescente.tomomix.core.LiveTranslation.setKey(null) } }
                    } else {
                        row { Row2(tr(R.string.add_gemini_api_key), null) { dialog = "geminiKey" } }
                    }
                }
            }

            // Android only: the debug build's Premium preview, and the
            // privacy policy and licences Google Play asks an app to show.
            if (BuildConfig.DEBUG) {
                group(tr(R.string.test_build)) {
                    row { Toggle(tr(R.string.premium_features), tr(R.string.preview_premium_features_in_this_test_bu), Settings.premiumOverride) { Settings.premiumOverride = it } }
                }
            }
            group(tr(R.string.about)) {
                row {
                    Row2(tr(R.string.privacy_policy), null, icon = Icons.Rounded.Policy, external = true) {
                        ctxT.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://salvichito.github.io/tomomix/privacy/")))
                    }
                }
                row { Row2(tr(R.string.version_x_x, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), icon = Icons.Rounded.Info, onClick = null, subtitle = tr(R.string.free_software_under_the_gnu_gpl_v3_emula)) }
            }
            item { Spacer(Modifier.navigationBarsPadding()) }
        }
    }

    transferMsg?.let { m ->
        AlertDialog({ transferMsg = null }, confirmButton = { TextButton({ transferMsg = null }) { Text(tr(R.string.ok)) } }, text = { Text(m) })
    }
    val tc = device?.let { Gallery.controller(it) } as? TamaController
    val tomo = device?.let { Gallery.controller(it) } as? TomomixController
    when (val d = dialog) {
        null -> {}
        "restart" -> if (device != null) Confirm(tr(R.string.restart_x, device.title), restartMessage(device), tr(R.string.restart), danger = true) {
            tc?.restartTama(); dialog = null; onBack()
        } ?: run { dialog = null }
        "remove" -> if (device != null) Confirm(
            if (tomo != null) tr(R.string.delete_your_tomomix) else tr(R.string.delete_x, device.title),
            if (tomo != null) tr(R.string.your_tomomix_and_its_progress_will_be_go)
            else tr(R.string.this_deletes_its_firmware_and_save_data),
            tr(R.string.delete), danger = true,
        ) {
            Gallery.remove(device); dialog = null; onBack()
        } ?: run { dialog = null }
        "backups" -> if (device != null) BackupsSheet(device, onRestored = { dialog = null; onBack() }) { dialog = null }
        "screenStyle" -> device?.let { ScreenStyleSheet(it) { dialog = null } }
        "figures" -> tc?.let { FigureSheet(it) { dialog = null } }
        "downloads" -> tc?.let { DownloadsSheet(it) { dialog = null } }
        "passwords" -> tc?.let { PasswordsSheet(it, { dialog = null }) { dialog = null; onBack() } }
        "ownerName" -> if (device != null) OwnerNamePrompt(device, { dialog = null }) { bytes ->
            tc?.setName(bytes, 0); dialog = null
            transferMsg = tr(R.string.name_set_x_will_use_it_from_now_on, device.title)
        }
        "v3PetName" -> if (device != null) OwnerNamePrompt(device, { dialog = null }, title = tr(R.string.pet_s_name), initial = "") { bytes ->
            tc?.setName(bytes, 1); dialog = null
            transferMsg = if (device.modelID == "uratama") tr(R.string.name_set_x_will_use_it_from_now_on, device.title)
            else tr(R.string.pet_s_name_set_friends_will_see_it_when)
        }
        "tamaName" -> if (device != null) TextPrompt(tr(R.string.name), Settings.tamaName(device.id) ?: "", KeyboardType.Text, { dialog = null },
            placeholder = device.defaultTitle, allowBlank = true, maxLength = 32) { v ->
            Gallery.rename(device, capitalizedName(v)); dialog = null
        }
        "petName" -> TextPrompt(tr(R.string.your_tomomix), tomo?.petName ?: "", KeyboardType.Text, { dialog = null }) { v ->
            tomo?.renamePet(v); dialog = null
        }
        "appIcon" -> AppIconSheet(onPremium) { dialog = null }
        "setClocks" -> Confirm(tr(R.string.set_every_device_s_clock_to_the_new_time), tr(R.string.each_clock_jumps_straight_to_the_new_time), tr(R.string.set_clocks)) {
            GlobalClock.requestSyncForAll()
            // The device on screen takes it now (a paused one when it next starts; Tomomix needs nothing).
            if (tc?.supportsGlobalClock == true) tc.syncClockToNow()
            clockChanged = false; dialog = null
        } ?: run { dialog = null }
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
        confirmButton = { TextButton({ onSave(v.trim()) }, enabled = v.isNotBlank()) { Text(tr(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(tr(R.string.cancel)) } },
        title = { Text(tr(R.string.gemini_api_key)) },
        text = {
            Column {
                Text(tr(R.string.get_a_free_key_at_aistudio_google_com_no))
                OutlinedTextField(v, { v = it }, singleLine = true, placeholder = { Text(tr(R.string.paste_your_gemini_api_key)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false,
                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None),
                    modifier = Modifier.padding(top = 12.dp))
            }
        },
    )
}

/** What Restart does to the game, in the confirmation (iOS restartMessage). */
private fun restartMessage(d: TamaDevice) = when (d.family) {
    Family.V1 -> tr(R.string.like_taking_the_battery_out_and_back_in_3)
    Family.T7 -> tr(R.string.like_pressing_the_toy_s_reset_button_wha)
    Family.J2ME -> tr(R.string.closes_the_game_and_opens_it_again_like)
    Family.V3, Family.MIX, Family.SMART, Family.PIX -> tr(R.string.like_taking_the_battery_out_and_back_in_2)
    Family.T18 -> tr(R.string.like_taking_the_battery_out_and_back_in)
    else -> tr(R.string.same_save_data_but_the_cpu_and_clock_res)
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
    val name = if (device.family == Family.TOMOMIX) tr(R.string.your_tomomix_2) else device.title
    androidx.compose.material3.ModalBottomSheet(onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            item { Text(tr(R.string.backups), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
            item { Row2(tr(R.string.back_up_now), null, icon = Icons.Rounded.Backup) { Gallery.controller(device).backupNow(); refresh++ } }
            item { Hint(tr(R.string.tomomix_keeps_a_backup_of_x_automaticall, name)) }
            if (backups.isEmpty()) item { Hint(tr(R.string.no_backups_yet)) }
            else item { Section(tr(R.string.restore)) }
            items(backups, key = { it.folder.path }) { b -> BackupRow(b) { pending = b } }
        }
    }
    pending?.let { b ->
        val ago = android.text.format.DateUtils.getRelativeTimeSpanString(b.createdAt).toString().lowercase()
        AlertDialog(
            onDismissRequest = { pending = null },
            confirmButton = { TextButton({ Gallery.controller(device).restore(b); pending = null; onRestored() }) { Text(tr(R.string.restore)) } },
            dismissButton = { TextButton({ pending = null }) { Text(tr(R.string.cancel)) } },
            title = { Text(tr(R.string.restore_this_backup)) },
            text = { Text(tr(R.string.x_goes_back_to_exactly_how_it_was_x_incl, device.title, ago)) },
        )
    }
}

/** Set Points (⋯, Premium): the models whose points total is mapped (iOS supportsPoints). */
internal fun supportsPoints(d: TamaDevice) = when (d.family) {
    Family.CTAMA -> d.modelID in listOf("plus-color", "id", "4u-plain", "id-melody", "idl", "ps", "4u", "plus-color-hexa")
    Family.T7, Family.T18, Family.V3, Family.MIX, Family.SMART, Family.PIX -> true
    else -> false
}

/** Fill Hearts (⋯, Premium): the models whose hunger and happiness are mapped. */
internal fun supportsHearts(d: TamaDevice) = when (d.family) {
    Family.V1, Family.V3 -> true
    Family.J2ME -> d.modelID == "tamagotchi-monster"
    else -> supportsPoints(d)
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
/**
 * One card of rows. [hint] is the longer explanation, kept behind an ⓘ by
 * the title (a small dialog) so the list stays short (iOS InfoHeader's
 * popover); [note] is a short line that stays visible under the card.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.group(title: String?, hint: String? = null, note: String? = null, build: RowGroup.() -> Unit) {
    val g = RowGroup().apply(build)
    if (g.rows.isEmpty()) return
    item {
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (title != null || hint != null) Section(title ?: "", hint)
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                g.rows.forEachIndexed { i, r ->
                    androidx.compose.runtime.CompositionLocalProvider(LocalRowShapes provides ListItemDefaults.segmentedShapes(i, g.rows.size)) { r() }
                }
            }
            if (note != null) Hint(note) else Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun Section(title: String, info: String? = null) {
    var showing by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = if (info != null) 0.dp else 16.dp,
            top = if (info != null) 8.dp else 20.dp, bottom = if (info != null) 0.dp else 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f).semantics { heading() })
        if (info != null) IconButton({ showing = true }) {
            Icon(Icons.Outlined.Info, tr(R.string.more_info), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (showing && info != null) AlertDialog(
        onDismissRequest = { showing = false },
        confirmButton = { TextButton({ showing = false }) { Text(tr(R.string.ok)) } },
        title = if (title.isNotEmpty()) ({ Text(title) }) else null,
        text = { Text(info) },
    )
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
            external -> { { Icon(Icons.AutoMirrored.Rounded.OpenInNew, tr(R.string.opens_in_browser), tint = tint) } }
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
        val sheet = rememberFullSheetState()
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

/**
 * A whole number of hours ahead of (+) or behind (−) the phone, with the
 * time it gives, kept moving each minute (iOS offsetStepper).
 */
@Composable
private fun OffsetStepper(title: String, hours: Int, onChange: (Int) -> Unit) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) { kotlinx.coroutines.delay(60_000 - System.currentTimeMillis() % 60_000); now = System.currentTimeMillis() }
    }
    Item(
        supporting = { Text("${GlobalClock.describe(hours)} · ${GlobalClock.preview(hours, now)}") },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ onChange(hours - 1) }, enabled = hours > GlobalClock.hourRange.first) {
                    Icon(Icons.Rounded.Remove, tr(R.string.an_hour_earlier))
                }
                IconButton({ onChange(hours + 1) }, enabled = hours < GlobalClock.hourRange.last) {
                    Icon(Icons.Rounded.Add, tr(R.string.an_hour_later))
                }
            }
        },
    ) { Text(title) }
}

/** A choice from 2–3 short options: a Material 3 segmented button row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choice(
    title: String, options: List<String>, selected: Int,
    icons: List<androidx.compose.ui.graphics.vector.ImageVector>? = null, onSelect: (Int) -> Unit,
) {
    Item(supporting = { Segments(options, selected, icons, onSelect) }) { Text(title) }
}

/** The segmented buttons of a [Choice]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Segments(
    options: List<String>, selected: Int,
    icons: List<androidx.compose.ui.graphics.vector.ImageVector>? = null, onSelect: (Int) -> Unit,
) {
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
}

/**
 * A switch with its own choice under it in the same row, shown only while the
 * switch is on. The switch sits in the title's line (not `trailing`), so the
 * choice gets the row's full width, like a [Choice].
 */
@Composable
private fun ToggleChoice(
    title: String, value: Boolean, onChange: (Boolean) -> Unit,
    options: List<String>, selected: Int, onSelect: (Int) -> Unit,
) {
    Item(
        onClick = { onChange(!value) },
        supporting = if (value) ({ Segments(options, selected, onSelect = onSelect) }) else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).padding(end = 16.dp))
            Switch(value, onCheckedChange = null)
        }
    }
}

/**
 * The theme group's footer: iOS ThemePickerView's wording, after the line
 * Android already had. Says why Ambient is greyed out on a black-and-white
 * Tama, and what's free.
 */
private fun themeHint(device: TamaDevice): String {
    var text = tr(R.string.theme_is_the_backdrop_behind_x_each_devi, device.title) +
        if (AppTheme.supportsAmbient(device)) tr(R.string.ambient_glows_with_x_s_own_screen_colors, device.title)
        else tr(R.string.ambient_glows_with_a_device_s_own_screen)
    text += tr(R.string.your_photo_uses_any_picture_from_photos)
    if (!Premium.isPremium) text += tr(R.string.tomomix_purple_is_always_free_ambient_yo)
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
 * backdrop. The finishes are free for everyone; No Logo is Premium.
 */
@Composable
private fun LogoPicker(theme: AppTheme?, deviceId: String?, onPremium: () -> Unit) {
    val current = LogoStyle.current
    val dark = isAppDark()
    val brush = backdropBrush(theme, dark)
    Item(supporting = {
        LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(LogoStyle.ids) { id ->
                val selected = id == current
                val locked = id == LogoStyle.HIDDEN && !Premium.isPremium
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                        .selectable(selected, role = androidx.compose.ui.semantics.Role.RadioButton) {
                            if (locked) onPremium() else { LogoStyle.current = id }
                        }
                        .semantics { contentDescription = LogoStyle.label(id); if (locked) stateDescription = "Premium" }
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
                        ) { if (theme == AppTheme.PHOTO) PhotoBackdrop(deviceId, dark) }
                        if (id != LogoStyle.HIDDEN) ShellLogo(rowWidth = 120.dp, styleOverride = id)
                        if (locked) Icon(Icons.Rounded.Lock, null, tint = Color.White,
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp))
                    }
                    Text(LogoStyle.label(id), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }) { Text(tr(R.string.logo)) }
}

/** A picker tile's backdrop: this Tama's theme (Logo and Button Colors pickers). */
@Composable
private fun backdropBrush(theme: AppTheme?, dark: Boolean): Brush {
    val stops = theme?.let { if (dark) it.dark else it.light }
    return when {
        theme == null -> Brush.verticalGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.surfaceContainerHighest))
        stops != null -> Brush.verticalGradient(listOf(Color(0xFF000000 or stops.first), Color(0xFF000000 or stops.second)))
        else -> Brush.sweepGradient(listOf(Color(0xFFFF9AC8), Color(0xFF9AD0FF), Color(0xFFB4F0B0), Color(0xFFFFE08A), Color(0xFFFF9AC8)))
    }
}

/**
 * Settings > Display > Button Colors (iOS ButtonColorPickerView): All / A /
 * B / C picks which buttons the swatches color (each segment shows its
 * button's color), then a row of swatches like the theme picker, each a
 * disc over this Tama's own backdrop. Free; each device keeps its own.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ButtonColorPicker(device: TamaDevice, theme: AppTheme, onPremium: () -> Unit) {
    val deviceId = device.id
    // Colors are Premium, like themes: a free user sees glass, picks stay stored.
    val premium = Premium.isPremium
    // -1 is all three buttons.
    var target by remember { mutableStateOf(-1) }
    val dark = isAppDark()
    val brush = backdropBrush(theme, dark)
    // Each button's pick: a preset's id, or "#" for a Custom color.
    val picks = (0..2).map { if (!premium) ButtonColor.GLASS.id else Settings.buttonColor(deviceId, it)?.id ?: "#" }
    val targets = if (target >= 0) listOf(target) else listOf(0, 1, 2)
    // The highlighted swatch: the chosen button's, or the one all share.
    val selected = targets.map { picks[it] }.distinct().singleOrNull()
    val gloss = Settings.buttonGloss(deviceId)
    var customOpen by remember { mutableStateOf(false) }
    if (customOpen) CustomButtonColorDialog(
        gloss = gloss,
        initial = targets.firstNotNullOfOrNull { Settings.buttonCustom(deviceId, it) } ?: 0xFFFF8CBF.toInt(),
        onDismiss = { customOpen = false },
    ) { argb -> targets.forEach { Settings.setButtonCustom(deviceId, it, argb) }; customOpen = false }
    Item(supporting = {
        Column {
            // Button Style only changes colored buttons, so it's there only once one is colored.
            if (picks.any { it != ButtonColor.GLASS.id }) {
                Text(tr(R.string.button_style), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp)) {
                    ButtonGloss.entries.forEachIndexed { i, g ->
                        SegmentedButton(
                            selected = g == gloss, onClick = { Settings.setButtonGloss(deviceId, g) },
                            shape = SegmentedButtonDefaults.itemShape(i, ButtonGloss.entries.size),
                        ) { Text(g.label, maxLines = 1) }
                    }
                }
            }
            val options = listOf(tr(R.string.bc_all), "A", "B", "C")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                options.forEachIndexed { i, label ->
                    SegmentedButton(
                        selected = target == i - 1, onClick = { target = i - 1 },
                        shape = SegmentedButtonDefaults.itemShape(i, options.size),
                        icon = {
                            if (i == 0) SegmentedButtonDefaults.Icon(target == -1)
                            else Box(Modifier.size(14.dp).buttonDisc(Settings.buttonArgb(deviceId, i - 1)?.takeIf { premium }?.let { Color(it) }, dark, gloss = gloss))
                        },
                    ) { Text(label, maxLines = 1) }
                }
            }
            LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(ButtonColor.entries) { choice ->
                    val isSelected = choice.id == selected
                    val locked = choice != ButtonColor.GLASS && !premium
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp))
                            .selectable(isSelected, role = androidx.compose.ui.semantics.Role.RadioButton) {
                                if (locked) onPremium() else targets.forEach { Settings.setButtonColor(deviceId, it, choice) }
                            }
                            .semantics { contentDescription = choice.label; if (locked) stateDescription = "Premium" }
                            .padding(2.dp),
                    ) {
                        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.matchParentSize()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(brush)
                                    .border(if (isSelected) 3.dp else 1.dp,
                                        if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                        RoundedCornerShape(16.dp)),
                            ) { if (theme == AppTheme.PHOTO) PhotoBackdrop(deviceId, dark) }
                            Box(Modifier.size(36.dp).buttonDisc(choice.argb?.let { Color(it) }, dark, gloss = gloss))
                            if (locked) Icon(Icons.Rounded.Lock, null, tint = Color.White,
                                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp))
                        }
                        Text(choice.label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                // The 12th swatch: any exact color (iOS: the system color picker).
                item {
                    val isSelected = selected == "#"
                    val custom = if (premium) targets.firstNotNullOfOrNull { Settings.buttonCustom(deviceId, it) } else null
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp))
                            .selectable(isSelected, role = androidx.compose.ui.semantics.Role.RadioButton) { if (premium) customOpen = true else onPremium() }
                            .semantics { contentDescription = tr(R.string.bc_custom); if (!premium) stateDescription = "Premium" }
                            .padding(2.dp),
                    ) {
                        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.matchParentSize()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(brush)
                                    .border(if (isSelected) 3.dp else 1.dp,
                                        if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                        RoundedCornerShape(16.dp)),
                            ) { if (theme == AppTheme.PHOTO) PhotoBackdrop(deviceId, dark) }
                            // A rainbow ring says "any color", around the current Custom color.
                            Box(Modifier.size(46.dp).border(4.dp, Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green,
                                Color.Cyan, Color.Blue, Color.Magenta, Color.Red)), CircleShape))
                            Box(Modifier.size(32.dp).buttonDisc(custom?.let { Color(it) }, dark, gloss = gloss))
                            if (!premium) Icon(Icons.Rounded.Lock, null, tint = Color.White,
                                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp))
                        }
                        Text(tr(R.string.bc_custom), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            Text(tr(R.string.bc_picker_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }) { Text(tr(R.string.button_colors)) }
}

/**
 * Button Colors' Custom swatch (iOS uses the system color picker; Android
 * has none): hue, saturation and brightness sliders over a live preview disc.
 */
@Composable
private fun CustomButtonColorDialog(gloss: ButtonGloss, initial: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val start = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(initial, it) } }
    var hue by remember { mutableStateOf(start[0]) }
    var sat by remember { mutableStateOf(start[1]) }
    var value by remember { mutableStateOf(start[2]) }
    val argb = android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value))
    val dark = isAppDark()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.bc_custom)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(64.dp).buttonDisc(Color(argb), dark, gloss = gloss))
                Spacer(Modifier.height(16.dp))
                @Composable fun SliderRow(label: String, v: Float, range: ClosedFloatingPointRange<Float>, track: List<Color>, set: (Float) -> Unit) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(label, style = MaterialTheme.typography.labelMedium)
                        Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Brush.horizontalGradient(track)))
                        @Suppress("DEPRECATION") Slider(v, set, valueRange = range)
                    }
                }
                SliderRow(tr(R.string.bc_hue), hue, 0f..360f, (0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }) { hue = it }
                SliderRow(tr(R.string.bc_saturation), sat, 0f..1f, listOf(Color.hsv(hue, 0f, value), Color.hsv(hue, 1f, value))) { sat = it }
                SliderRow(tr(R.string.bc_brightness), value, 0f..1f, listOf(Color.Black, Color.hsv(hue, sat, 1f))) { value = it }
            }
        },
        confirmButton = { TextButton({ onPick(argb) }) { Text(tr(R.string.done)) } },
        dismissButton = { TextButton(onDismiss) { Text(tr(R.string.cancel)) } },
    )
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
    // Your Photo: tapping it with no picture yet (or while it's showing)
    // offers the photo picker, Files, or removing it (iOS confirmation dialog).
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val photos = com.fluorescente.tomomix.core.ThemePhotos
    @Suppress("UNUSED_VARIABLE") val photoVersion by photos.version.collectAsState()
    var photoMenu by remember { mutableStateOf(false) }
    var photoError by remember { mutableStateOf<String?>(null) }
    fun usePhoto(uri: android.net.Uri?) {
        if (uri == null) return
        scope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { photos.set(ctx, device.id, uri) } }
                .onSuccess { Settings.setTheme(device, AppTheme.PHOTO) }
                .onFailure { photoError = it.message ?: tr(R.string.that_image_couldn_t_be_opened) }
        }
    }
    val photoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { usePhoto(it) }
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { usePhoto(it) }
    photoError?.let { m -> AlertDialog({ photoError = null }, confirmButton = { TextButton({ photoError = null }) { Text(tr(R.string.ok)) } }, text = { Text(m) }) }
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
                            when {
                                locked -> onPremium()
                                t == AppTheme.PHOTO && !(photos.exists(device.id) && !selected) -> photoMenu = true
                                else -> Settings.setTheme(device, t)
                            }
                        }
                        .semantics {
                            when {
                                unavailable -> stateDescription = tr(R.string.color_devices_only)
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
                        ) { if (t == AppTheme.PHOTO) PhotoBackdrop(device.id, dark) }
                        if (t == AppTheme.PHOTO) androidx.compose.material3.DropdownMenu(photoMenu, { photoMenu = false }) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(tr(R.string.photos)) },
                                leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, null) },
                                onClick = {
                                    photoMenu = false
                                    photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(
                                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                                },
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(tr(R.string.files)) },
                                leadingIcon = { Icon(Icons.Rounded.Folder, null) },
                                onClick = { photoMenu = false; filePicker.launch(arrayOf("image/*")) },
                            )
                            if (photos.exists(device.id)) androidx.compose.material3.DropdownMenuItem(
                                text = { Text(tr(R.string.remove_photo), color = MaterialTheme.colorScheme.error) },
                                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    photoMenu = false
                                    photos.remove(device.id)
                                    if (Settings.theme(device) == AppTheme.PHOTO) Settings.setTheme(device, AppTheme.defaultFor(device))
                                },
                            )
                        }
                        when {
                            unavailable -> Text(
                                tr(R.string.color_devices_only), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.padding(4.dp),
                            )
                            locked -> Icon(
                                Icons.Rounded.Lock, null, tint = Color.White,
                                modifier = Modifier.size(22.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp),
                            )
                            t == AppTheme.PHOTO && !photos.exists(device.id) -> Icon(
                                Icons.Rounded.AddPhotoAlternate, null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(26.dp),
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
    }) { Text(tr(R.string.theme)) }
}

@Composable
private fun BackupRow(b: SaveBackup, onClick: () -> Unit) {
    val img = remember(b.folder.path) { b.frame?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() } }
    TomoListItem(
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
        dismissButton = { TextButton({ shown = false }) { Text(tr(R.string.cancel)) } },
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
        confirmButton = { TextButton({ onDone(v) }, enabled = allowBlank || v.isNotBlank()) { Text(tr(R.string.set)) } },
        dismissButton = { TextButton(onDismiss) { Text(tr(R.string.cancel)) } },
        title = { Text(title) },
        text = {
            OutlinedTextField(v, { v = it.take(maxLength) }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, keyboardType = type),
                placeholder = placeholder?.let { p -> { Text(p) } })
        },
    )
}

@Composable
private fun OwnerNamePrompt(
    device: TamaDevice, onDismiss: () -> Unit, title: String = tr(R.string.your_name), initial: String? = null,
    onDone: (ByteArray) -> Unit,
) {
    val ownerName = initial == null
    var v by remember { mutableStateOf(initial ?: Settings.ownerName) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                com.fluorescente.tomomix.core.OwnerName.encode(v, com.fluorescente.tomomix.core.RomLayout.nameID(device), pet = !ownerName)
                    .onSuccess { if (ownerName) Settings.ownerName = v.trim(); onDone(it) }
                    .onFailure { error = it.message }
            }) { Text(tr(R.string.set)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr(R.string.cancel)) } },
        title = { Text(title) },
        text = {
            Column {
                Text(com.fluorescente.tomomix.core.OwnerName.hint(com.fluorescente.tomomix.core.RomLayout.nameID(device), pet = !ownerName), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(v, { v = it; error = null }, singleLine = true, isError = error != null,
                    supportingText = error?.let { { Text(it) } })
            }
        },
    )
}
