package com.fluorescente.tomomix.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.Gallery
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.core.TamaController
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.data.AppTheme
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomomixController
import com.fluorescente.tomomix.tomomix.TomomixScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(onSettings: () -> Unit, onImport: () -> Unit, onAddTomomix: () -> Unit, onLink: () -> Unit, onRecord: (PageController) -> Unit) {
    val owned by Gallery.owned.collectAsState()
    val selected by Gallery.selected.collectAsState()
    @Suppress("UNUSED_VARIABLE") val tick by Settings.changes.collectAsState()
    if (owned.isEmpty()) {
        WelcomeScreen(onAddTomomix = onAddTomomix, onImport = onImport)
        return
    }
    val start = owned.indexOfFirst { it.id == selected }.coerceAtLeast(0)
    val pager = rememberPagerState(start) { owned.size }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var reorder by remember { mutableStateOf(false) }
    if (reorder) ReorderSheet { reorder = false }
    var figureFor by remember { mutableStateOf<TamaController?>(null) }
    figureFor?.let { FigureSheet(it) { figureFor = null } }
    var marriageFor by remember { mutableStateOf<TamaController?>(null) }
    marriageFor?.let { MarriageSheet(it) { marriageFor = null } }

    // Pager <-> selected Tama.
    LaunchedEffect(pager, owned) {
        // Only real swipes: when the list itself changes (a Tama added or
        // moved), the page the pager is still sitting on must not win over
        // the Tama the app just selected.
        snapshotFlow { pager.settledPage }.drop(1).collect { i -> owned.getOrNull(i)?.let { Gallery.select(it.id) } }
    }
    LaunchedEffect(selected, owned) {
        val i = owned.indexOfFirst { it.id == selected }
        if (i >= 0 && i != pager.currentPage) pager.animateScrollToPage(i)
    }

    val current = owned.getOrNull(pager.currentPage) ?: owned.first()
    val controller = Gallery.controller(current)
    val state by controller.state.collectAsState()
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            (controller as? TamaController)?.consumeMessage(); (controller as? TomomixController)?.consumeMessage()
        }
    }

    // Backdrop follows the page on screen.
    val theme = Settings.theme(current).effective(Premium.isPremium, current)
    val frameFlow = (controller as? TamaController)?.frame
    var ambientSource by remember { mutableStateOf<Bitmap?>(null) }
    // Sampled a few times a second at most: the blur hides the rest, and
    // copying every frame would cost far more than it shows.
    LaunchedEffect(current.id, theme) {
        ambientSource = null
        if (theme != AppTheme.AMBIENT || frameFlow == null) return@LaunchedEffect
        var lastSeq = -1
        while (true) {
            frameFlow.value?.let { f -> if (f.seq != lastSeq) { lastSeq = f.seq; ambientSource = Bitmap.createBitmap(f.bitmap) } }
            delay(300)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Crossfade(theme to current.id, animationSpec = tween(450), label = "backdrop") { (t, _) ->
            ThemeBackdrop(t, if (t == AppTheme.AMBIENT) ambientSource else null)
        }
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalIconButton(onClick = onSettings, colors = glassIconColors()) {
                        Icon(Icons.Rounded.Settings, "Settings")
                    }
                    PageDots(owned.size, pager.currentPage)
                    OverflowMenu(current, controller, state.paused, onImport, onAddTomomix, onLink,
                        onPicture = {
                            scope.launch {
                                val ok = Media.savePicture(ctx, current, controller)
                                snackbar.showSnackbar(if (ok) "Picture saved to Photos" else "Couldn't save the picture")
                            }
                        },
                        onRecord = { onRecord(controller) }, onReorder = { reorder = true }, onFigure = { figureFor = controller as? TamaController },
                        onMarriage = { marriageFor = controller as? TamaController })
                }
            },
        ) { pad ->
            HorizontalPager(pager, Modifier.fillMaxSize().padding(pad), beyondViewportPageCount = 0, key = { owned[it].id }) { i ->
                val d = owned[i]
                Page(d, Gallery.controller(d), isCurrent = i == pager.currentPage)
            }
        }
    }
}

@Composable
private fun glassIconColors() = IconButtonDefaults.filledTonalIconButtonColors(
    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
    contentColor = MaterialTheme.colorScheme.onSurface,
)

@Composable
private fun PageDots(count: Int, current: Int) {
    if (count < 2) { Spacer(Modifier.size(1.dp)); return }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(count) { i ->
            Box(Modifier.size(if (i == current) 8.dp else 6.dp).background(pageDotColor(i == current), CircleShape))
        }
    }
}

@Composable
private fun OverflowMenu(
    device: TamaDevice, c: PageController, paused: Boolean, onImport: () -> Unit, onAddTomomix: () -> Unit,
    onLink: () -> Unit, onPicture: () -> Unit, onRecord: () -> Unit, onReorder: () -> Unit, onFigure: () -> Unit,
    onMarriage: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalIconButton(onClick = { open = true }, colors = glassIconColors()) { Icon(Icons.Rounded.MoreHoriz, "More") }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
            DropdownMenuItem(
                text = { Text(if (paused) "Resume" else "Pause") },
                leadingIcon = { Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null) },
                onClick = { open = false; c.togglePause() },
            )
            if (c is TamaController && !paused) DropdownMenuItem(
                text = { Text("Sync Clock to Now") }, leadingIcon = { Icon(Icons.Rounded.Schedule, null) },
                onClick = { open = false; c.syncClockToNow() },
            )
            if (Premium.isPremium) {
                DropdownMenuItem(text = { Text("Take a Picture") }, leadingIcon = { Icon(Icons.Rounded.CameraAlt, null) },
                    onClick = { open = false; onPicture() })
                DropdownMenuItem(text = { Text("Record a Video") }, leadingIcon = { Icon(Icons.Rounded.Videocam, null) },
                    onClick = { open = false; onRecord() })
            }
            if (c is TamaController && com.fluorescente.tomomix.core.Figures.supports(device)) DropdownMenuItem(
                text = { Text("Figure") }, leadingIcon = { Icon(Icons.Rounded.Extension, null) },
                onClick = { open = false; onFigure() },
            )
            if (c is TamaController && device.family == Family.J2ME && !paused) DropdownMenuItem(
                text = { Text("Game Menu") }, leadingIcon = { Icon(Icons.Rounded.MoreHoriz, null) },
                onClick = { open = false; c.tapKey(3) },
            )
            if (c is TamaController && device.family == Family.T18) DropdownMenuItem(
                text = { Text("Marriage…") }, leadingIcon = { Icon(Icons.Rounded.FavoriteBorder, null) },
                onClick = { open = false; onMarriage() },
            )
            if (c is TamaController && com.fluorescente.tomomix.core.NearbyLink.supports(device)) DropdownMenuItem(
                text = { Text("Connect Nearby") }, leadingIcon = { Icon(Icons.Rounded.Wifi, null) },
                onClick = { open = false; onLink() },
            )
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Add a Tama…") }, leadingIcon = { Icon(Icons.Rounded.Add, null) },
                onClick = { open = false; onImport() })
            if (Gallery.owned.value.size > 1) DropdownMenuItem(text = { Text("Rearrange Tamas") }, leadingIcon = { Icon(Icons.Rounded.SwapVert, null) },
                onClick = { open = false; onReorder() })
            if (!Gallery.hasTomomix) DropdownMenuItem(text = { Text("Add Tomomix") }, leadingIcon = { Icon(Icons.Rounded.SwapHoriz, null) },
                onClick = { open = false; onAddTomomix() })
        }
    }
    @Suppress("unused") val keep = Icons.Rounded.Cast
}

/** One Tama's page: logo, screen in its rim, name, buttons. Side by side in landscape. */
@Composable
private fun Page(device: TamaDevice, c: PageController, isCurrent: Boolean) {
    val state by c.state.collectAsState()
    // Angel, Morino, Umino: tapping around the screen, or shaking the
    // phone, taps the shell's sensor. The sensor runs only while live.
    val sensor = c is TamaController && com.fluorescente.tomomix.core.ShakeDetector.hasTapSensor(device.id)
    val live = sensor && isCurrent && !state.paused && !state.loading
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val tapShell = {
        if (live) {
            (c as TamaController).tapKey(3)
            if (Settings.haptics) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        }
    }
    if (live) {
        val ctx = LocalContext.current
        val shake = remember(c) { com.fluorescente.tomomix.core.ShakeDetector(ctx) { tapShell() } }
        androidx.lifecycle.compose.LifecycleStartEffect(shake) {
            shake.start()
            onStopOrDispose { shake.stop() }
        }
    }
    // One root for the page: a pager page shows a single layout, so the
    // shell's tap layer and the Tama must share a parent (a second sibling
    // was never drawn, which left sensor models blank).
    Box(Modifier.fillMaxSize()) {
    if (sensor) Box(Modifier.fillMaxSize().pointerInput(live) {
        detectTapGestures { tapShell() }
    })
    BoxWithConstraints(Modifier.fillMaxSize().navigationBarsPadding(), contentAlignment = Alignment.Center) {
        val landscape = maxWidth > maxHeight
        val rim = ScreenSize.bezel * 2
        val side = if (landscape) min(ScreenSize.side, maxHeight - rim - 24.dp)
        else min(min(ScreenSize.side, maxWidth - 32.dp - rim), maxHeight - rim - 230.dp).coerceAtLeast(160.dp)
        val screen: @Composable () -> Unit = {
            when (c) {
                is TomomixController -> GlassRim(side, glow = { Color.White.copy(alpha = 0.75f) }) { TomomixScreen(c, side) }
                is TamaController -> EmulatedScreen(device, c, state, side)
            }
        }
        val controls: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DeviceName(device.title)
                Spacer(Modifier.height(16.dp))
                when (c) {
                    is TomomixController -> ButtonPad(enabled = true, onPress = { c.press(it) }, onRelease = { c.release(it) })
                    is TamaController -> ButtonPad(enabled = !state.loading && !state.paused, onPress = { c.press(it) }, onRelease = { c.release(it) },
                        buttons = if (device.family == Family.V1) IconProfiles.padButtons(device.id) else listOf(0, 1, 2))
                }
                if (c is TamaController) {
                    val marriage by c.marriage.collectAsState()
                    marriage?.let { Spacer(Modifier.height(10.dp)); MarriageBanner(c, it) }
                }
                state.linkPeer?.let {
                    Spacer(Modifier.height(10.dp))
                    Text("Connected to $it", style = MaterialTheme.typography.labelLarge, color = Color.White,
                        modifier = Modifier.background(Color(0xD934A853), CircleShape).padding(horizontal = 12.dp, vertical = 6.dp))
                }
                state.error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 24.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
        if (landscape) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                screen()
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ShellLogo(Modifier.padding(bottom = 24.dp))
                    controls()
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                ShellLogo(Modifier.padding(bottom = 18.dp))
                screen()
                Spacer(Modifier.height(16.dp))
                controls()
            }
        }
    }
    }
}

@Composable
private fun EmulatedScreen(device: TamaDevice, c: TamaController, state: com.fluorescente.tomomix.core.PageState, side: androidx.compose.ui.unit.Dp) {
    val theme = Settings.theme(device).effective(Premium.isPremium, device)
    // Read in the draw phase only: a new frame never recomposes the page.
    val glow: (() -> Color?)? = if (theme == AppTheme.AMBIENT) ({ c.frame.value?.glow?.let { Color(it) } }) else null
    GlassRim(side, glow) {
        Box(
            Modifier.size(side).pointerInput(c) {
                // Tap: pause/resume. Hold: fast-forward while held (Premium).
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Final)
                        .let { if (it.isConsumed) return@awaitEachGesture }
                    val held = withTimeoutOrNullCompat(180) { waitForUpOrCancellation() }
                    if (held != null) { c.togglePause(); return@awaitEachGesture }
                    if (!Premium.isPremium || c.state.value.paused) { waitForUpOrCancellation(); return@awaitEachGesture }
                    c.beginFastForward()
                    waitForUpOrCancellation()
                    c.endFastForward()
                }
            },
        ) {
            LiveScreen(device, c, side)
            if (state.fastForward && !state.paused) FastForwardChip(Modifier.align(Alignment.TopEnd))
            AnimatedVisibility(state.paused, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) { PausedBadge() }
            AnimatedVisibility(state.loading && !state.paused, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) { LoadingBadge() }
        }
    }
}

/** The only part of a page that changes with every frame. */
@Composable
private fun LiveScreen(device: TamaDevice, c: TamaController, side: androidx.compose.ui.unit.Dp) {
    val frame by c.frame.collectAsState()
    TamaScreen(device, frame, side, Settings.sharpPixels,
        onIcon = { light, count -> c.openMenuIcon(light, count) },
        onButton = { b, down -> if (down) c.press(b) else c.release(b) })
}

private suspend fun <T> androidx.compose.ui.input.pointer.AwaitPointerEventScope.withTimeoutOrNullCompat(ms: Long, block: suspend androidx.compose.ui.input.pointer.AwaitPointerEventScope.() -> T): T? =
    withTimeoutOrNull(ms) { block() }

@Composable
fun WelcomeScreen(onAddTomomix: () -> Unit, onImport: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        ThemeBackdrop(AppTheme.TOMOMIX, null)
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            ShellLogo()
            Spacer(Modifier.height(12.dp))
            Text("New friends. Classic memories.", style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f))
            Spacer(Modifier.height(40.dp))
            androidx.compose.material3.Button(onClick = onAddTomomix, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("Meet Tomomix", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(12.dp))
            androidx.compose.material3.FilledTonalButton(onClick = onImport, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("Import a Tama's firmware", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(16.dp))
            Text("Tomomix is free and built in. To play a classic Tama, import a firmware file you dumped from a toy you own.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

/** Free: one emulated Tama, no extras. Test builds: a switch in Settings. */
object Premium {
    val isPremium: Boolean get() = com.fluorescente.tomomix.BuildConfig.DEBUG && Settings.premiumOverride
}
