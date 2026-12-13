package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.view.InputDevice
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.core.ControllerAction
import com.fluorescente.tomomix.core.ControllerMapping
import com.fluorescente.tomomix.core.FaceLayout
import com.fluorescente.tomomix.core.GamepadInput
import kotlinx.coroutines.launch

/**
 * Settings → Controller (iOS ControllerSettingsView): every action with
 * the buttons that do it, tap one to remap (press any button), and reset.
 * One profile per controller model; with several connected, a picker on
 * top chooses which one is shown. Pressing a button lights up what it does,
 * so the screen doubles as a button test.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ControllerScreen(onBack: () -> Unit) {
    val ids by GamepadInput.controllers.collectAsState()
    val last by GamepadInput.lastDevice.collectAsState()
    @Suppress("UNUSED_VARIABLE") val version by ControllerMapping.version.collectAsState()
    val held by GamepadInput.held.collectAsState()
    var chosen by remember { mutableStateOf<Int?>(null) }
    // The controller in use: the one picked, else the one last pressed, else the first.
    val deviceId = chosen?.takeIf { it in ids } ?: last?.takeIf { it in ids } ?: ids.firstOrNull()
    val device = GamepadInput.device(deviceId)
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var listening by remember { mutableStateOf<Pair<ControllerAction, Int>?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var layoutCheck by remember { mutableStateOf(false) }

    // Nothing connected any more: back to Settings, where the row is gone too.
    LaunchedEffect(ids.isEmpty()) { if (ids.isEmpty()) onBack() }
    // Following the pad that's pressed is handy; the picker overrides it.
    LaunchedEffect(last) { if (last != null && last in ids && chosen != null && chosen != last) chosen = last }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(tr(R.string.controller)) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back)) } },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            )
        },
    ) { pad ->
        if (device == null) return@Scaffold
        val profile = ControllerMapping.profile(device)
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
            if (ids.size > 1) item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    ids.forEachIndexed { i, id ->
                        SegmentedButton(selected = id == deviceId, onClick = { chosen = id },
                            shape = SegmentedButtonDefaults.itemShape(i, ids.size)) {
                            Text(GamepadInput.device(id)?.name ?: tr(R.string.controller), maxLines = 1)
                        }
                    }
                }
            }
            group(null, tr(R.string.each_controller_keeps_its_own_buttons_pr)) {
                row {
                    SettingRow(device.name, if (ControllerMapping.isBuiltIn(device)) tr(R.string.built_in_controls) else tr(R.string.connected_controller),
                        leading = { Icon(Icons.Rounded.SportsEsports, null, tint = MaterialTheme.colorScheme.primary) })
                }
                row {
                    SettingRow(tr(R.string.face_buttons),
                        if (profile.layout == FaceLayout.STANDARD) tr(R.string.sent_by_position) else tr(R.string.sent_by_printed_letter),
                        leading = { FaceDiamond(highlight = null) },
                        trailing = { TextButton({ layoutCheck = true }) { Text(tr(R.string.check)) } },
                        onClick = { layoutCheck = true })
                }
            }
            group(tr(R.string.buttons), tr(R.string.tap_a_button_then_press_the_one_you_want)) {
                ControllerAction.entries.forEach { action ->
                    row {
                        val keys = profile.bindings[action].orEmpty()
                        val active = keys.any { Pair(device.id, it) in held }
                        SettingRow(action.title, action.detail, highlight = active,
                            trailing = {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (slot in 0..1) {
                                        val k = keys.getOrNull(slot)
                                        if (k == null && slot > keys.size) continue
                                        InputChip(
                                            selected = listening == action to slot,
                                            onClick = { listening = action to slot },
                                            label = { Text(k?.let { ControllerMapping.label(it, device) } ?: tr(R.string.add)) },
                                            leadingIcon = if (k == null) { { Icon(Icons.Rounded.Add, null, Modifier.size(InputChipDefaults.IconSize)) } } else null,
                                        )
                                    }
                                }
                            })
                    }
                }
            }
            group(null) {
                row {
                    SettingRow(tr(R.string.reset_to_defaults), null, danger = true,
                        leading = { Icon(Icons.Rounded.RestartAlt, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { confirmReset = true })
                }
            }
            item { Spacer(Modifier.navigationBarsPadding()) }
        }

        if (confirmReset) AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(tr(R.string.reset_x, device.name)) },
            text = { Text(tr(R.string.every_action_goes_back_to_its_default_bu)) },
            confirmButton = { TextButton({ ControllerMapping.reset(device); confirmReset = false }) {
                Text(tr(R.string.reset), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ confirmReset = false }) { Text(tr(R.string.cancel)) } },
        )
    }
    // Over the whole screen, in the app's own window: a Dialog is a window
    // of its own, and controller buttons pressed there never reached the
    // capture (B even fell back to Back and closed it).
    if (device != null) {
        listening?.let { (action, slot) ->
            ListenDialog(action, slot, hasBinding = ControllerMapping.profile(device).bindings[action].orEmpty().size > slot,
                onClear = { ControllerMapping.clear(device, action, slot); listening = null },
                onDismiss = { listening = null },
            ) { pressed, key ->
                val moved = ControllerMapping.bind(pressed, action, slot, key)
                listening = null
                if (pressed.id != device.id) chosen = pressed.id
                if (moved != null) scope.launch {
                    snackbar.showSnackbar(tr(R.string.x_moved_from_x_to_x, ControllerMapping.label(key, pressed), moved.title, action.title))
                }
            }
        }
        if (layoutCheck) LayoutCheckDialog(device, firstTime = false) { layoutCheck = false }
    }
    }
}

/** Seconds a remap waits for a button before giving up on its own. */
private const val LISTEN_SECONDS = 10

/** Waits for one button press, then hands it over. Every button counts, B included. */
@Composable
private fun ListenDialog(
    action: ControllerAction, slot: Int, hasBinding: Boolean,
    onClear: () -> Unit, onDismiss: () -> Unit, onPress: (InputDevice, Int) -> Unit,
) {
    var left by remember(action, slot) { mutableIntStateOf(LISTEN_SECONDS) }
    DisposableEffect(action, slot) {
        GamepadInput.capture = { d, k -> onPress(d, k) }
        onDispose { GamepadInput.capture = null }
    }
    LaunchedEffect(action, slot) {
        while (left > 0) { delay(1000); left-- }
        onDismiss()
    }
    CaptureCard(
        icon = { Icon(Icons.Rounded.TouchApp, null, tint = MaterialTheme.colorScheme.secondary) },
        title = action.title,
        text = if (slot == 0) tr(R.string.press_the_button_you_want_to_use) else tr(R.string.press_a_second_button_for_this_if_you_d),
        note = tr(R.string.stops_waiting_in_x_s, left),
        onBack = onDismiss,
        buttons = {
            if (hasBinding) TextButton(onClear) { Text(tr(R.string.remove)) }
            TextButton(onDismiss) { Text(tr(R.string.cancel)) }
        },
    )
}

/**
 * The one-press face layout check: shown on its own the first time
 * built-in handheld controls are used (MainActivity), and from the
 * Controller screen's Check button. Drawn in the app's window, not as a
 * Dialog, so every controller button reaches it.
 */
@Composable
fun LayoutCheckDialog(device: InputDevice, firstTime: Boolean, onDone: () -> Unit) {
    var wrong by remember { mutableStateOf(false) }
    DisposableEffect(device.id) {
        GamepadInput.capture = { d, k ->
            if (ControllerMapping.confirmLayout(d, k)) onDone() else wrong = true
        }
        onDispose { GamepadInput.capture = null }
    }
    val skip = { if (firstTime) ControllerMapping.skipLayoutCheck(device); onDone() }
    CaptureCard(
        icon = { FaceDiamond(highlight = 2, size = 48) },
        title = if (firstTime) tr(R.string.set_up_your_controls) else tr(R.string.check_face_buttons),
        text = tr(R.string.press_the_bottom_one_of_the_four_face_bu),
        note = if (wrong) tr(R.string.that_wasn_t_one_of_the_four_face_buttons) else null,
        noteIsError = wrong,
        onBack = skip,
        buttons = { TextButton(skip) { Text(if (firstTime) tr(R.string.skip) else tr(R.string.cancel)) } },
    )
}

/**
 * A dialog-looking card drawn over the screen in the same window, so
 * Activity.dispatchKeyEvent (and with it the capture) sees every button.
 * Only the on-screen buttons, the system Back gesture or the timeout close it.
 */
@Composable
private fun CaptureCard(
    icon: @Composable () -> Unit, title: String, text: String,
    note: String?, noteIsError: Boolean = false,
    onBack: () -> Unit, buttons: @Composable () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
            .pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.padding(24.dp).widthIn(max = 400.dp),
        ) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                icon()
                Spacer(Modifier.height(16.dp))
                Text(title, style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(16.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (note != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(note, style = MaterialTheme.typography.bodySmall,
                        color = if (noteIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { buttons() }
            }
        }
    }
}

/** The four face buttons as dots in a diamond; [highlight]: 0 top, 1 right, 2 bottom, 3 left. */
@Composable
private fun FaceDiamond(highlight: Int?, size: Int = 24) {
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(size.dp)) {
        val r = this.size.minDimension * 0.16f
        val c = center
        val d = this.size.minDimension / 2 - r - 1f
        listOf(Offset(0f, -d), Offset(d, 0f), Offset(0f, d), Offset(-d, 0f)).forEachIndexed { i, o ->
            if (i == highlight) drawCircle(on, r, c + o)
            else drawCircle(off, r, c + o, style = Stroke(1.5.dp.toPx()))
        }
    }
}

/* ---- Rows: same Material 3 Expressive segmented groups as SettingsScreen ---- */

private class ControllerRowGroup {
    val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

private val LocalControllerShapes = androidx.compose.runtime.compositionLocalOf<ListItemShapes?> { null }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun androidx.compose.foundation.lazy.LazyListScope.group(title: String?, hint: String? = null, build: ControllerRowGroup.() -> Unit) {
    val g = ControllerRowGroup().apply(build)
    if (g.rows.isEmpty()) return
    item {
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp).semantics { heading() })
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                g.rows.forEachIndexed { i, r ->
                    androidx.compose.runtime.CompositionLocalProvider(LocalControllerShapes provides ListItemDefaults.segmentedShapes(i, g.rows.size)) { r() }
                }
            }
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            else Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingRow(
    title: String, subtitle: String?, danger: Boolean = false,
    highlight: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val shapes = LocalControllerShapes.current ?: ListItemDefaults.segmentedShapes(0, 1)
    // Lights up while one of the row's buttons is held: the live button test.
    val container by animateColorAsState(when {
        highlight -> MaterialTheme.colorScheme.primaryContainer
        isAppDark() -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> MaterialTheme.colorScheme.surfaceContainerLowest
    }, label = "held")
    val colors = ListItemDefaults.segmentedColors(containerColor = container)
    val supporting: (@Composable () -> Unit)? = subtitle?.let { { Text(it) } }
    val content: @Composable () -> Unit = { Text(title, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) }
    if (onClick != null) SegmentedListItem(onClick = onClick, shapes = shapes, colors = colors,
        leadingContent = leading, trailingContent = trailing, supportingContent = supporting, content = content)
    else SegmentedListItem(shapes = shapes, colors = colors,
        leadingContent = leading, trailingContent = trailing, supportingContent = supporting, content = content)
}
