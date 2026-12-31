package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.MonetizationOn
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SdCard
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.GraphicEq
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
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.LiveTranslation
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
fun GalleryScreen(
    onSettings: () -> Unit,
    onImport: () -> Unit,
    onAddTomomix: () -> Unit,
    onLink: () -> Unit,
    onFriends: () -> Unit,
    onRecord: (PageController) -> Unit,
    onPremium: () -> Unit,
) {
    val owned by Gallery.owned.collectAsState()
    val archived by Gallery.archived.collectAsState()
    val selected by Gallery.selected.collectAsState()
    // Archived pets (Premium): their list, also reachable from the welcome screen when every pet is archived.
    var showArchived by remember { mutableStateOf(false) }
    if (showArchived) ArchivedSheet { showArchived = false }
    @Suppress("UNUSED_VARIABLE") val tick by Settings.changes.collectAsState()
    // A replaced firmware swaps the page's controller: read again when it does.
    val controllersVersion by Gallery.controllersVersion.collectAsState()
    // Sync was turned off on another device (or this one removed there). iOS: same alert.
    val syncGone by com.fluorescente.tomomix.core.Sync.goneNotice.collectAsState()
    syncGone?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { com.fluorescente.tomomix.core.Sync.goneNotice.value = null },
            text = { Text(text) },
            confirmButton = { androidx.compose.material3.TextButton({ com.fluorescente.tomomix.core.Sync.goneNotice.value = null }) { Text(tr(R.string.ok)) } },
        )
    }
    if (owned.isEmpty()) {
        WelcomeScreen(onAddTomomix = onAddTomomix, onImport = onImport,
            archivedCount = archived.size, onShowArchived = { showArchived = true })
        return
    }
    // Synced pets whose ROM isn't on this device: faded pages after the others.
    // One page list, held in snapshot state, that the pager's page count, page keys and pages all
    // read: a plain list captured by those lambdas let the count (updated first) run ahead of the
    // keys (still holding the old, empty list) when Sync's state arrived just after launch, which
    // crashed every launch with an index out of bounds.
    val syncState = com.fluorescente.tomomix.core.Sync.state.collectAsState()
    val ownedState = rememberUpdatedState(owned)
    val missingState = remember {
        derivedStateOf {
            syncState.value
            val ownedIds = ownedState.value.map { it.id }.toSet()
            // Each id once and never one already owned: two pages under one key would crash the pager.
            com.fluorescente.tomomix.core.Sync.missingPets().filter { it.device.id !in ownedIds }.distinctBy { it.device.id }
        }
    }
    val missing = missingState.value
    val start = owned.indexOfFirst { it.id == selected }.coerceAtLeast(0)
    val pager = rememberPagerState(start) { ownedState.value.size + missingState.value.size }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var reorder by remember { mutableStateOf(false) }
    if (reorder) ReorderSheet { reorder = false }
    var figureFor by remember { mutableStateOf<TamaController?>(null) }
    figureFor?.let { FigureSheet(it) { figureFor = null } }
    var cardFor by remember { mutableStateOf<TamaController?>(null) }
    cardFor?.let { SmartCardSheet(it) { cardFor = null } }
    var marriageFor by remember { mutableStateOf<TamaController?>(null) }
    marriageFor?.let { MarriageSheet(it) { marriageFor = null } }
    var mixingMeetsFor by remember { mutableStateOf<TamaController?>(null) }
    // The Mixing Meets panel's height while it is open (0 when closed):
    // the page fits itself into the space above it (Page's browserTop).
    var mixingPanelHeight by remember { mutableStateOf(0.dp) }

    // Pager <-> selected Tama.
    LaunchedEffect(pager, owned) {
        // Only real swipes: when the list itself changes (a Tama added or
        // moved), the page the pager is still sitting on must not win over
        // the Tama the app just selected.
        snapshotFlow { pager.settledPage }.drop(1).collect { i -> owned.getOrNull(i)?.let { Gallery.select(it.id) } }
    }
    // Keyed on ids, not the list: a fresh copy of the same list (sync refreshing) must not pull the
    // pager off a faded "Needs ROM" page back to the selected Tama. Those pages leave `selected`
    // as it was, so only a real change of selection moves the pager there.
    val ownedIds = owned.map { it.id }
    var scrolledFor by remember { mutableStateOf(selected) }
    LaunchedEffect(selected, ownedIds) {
        val onMissingPage = pager.currentPage >= ownedIds.size
        if (onMissingPage && selected == scrolledFor) return@LaunchedEffect
        scrolledFor = selected
        val i = ownedIds.indexOf(selected)
        if (i >= 0 && i != pager.currentPage) pager.animateScrollToPage(i)
    }

    val current = owned.getOrNull(pager.currentPage) ?: owned.first()
    val controller = Gallery.controller(current)
    val state by controller.state.collectAsState()
    val syncBanner by com.fluorescente.tomomix.core.Sync.banner.collectAsState()
    LaunchedEffect(syncBanner) {
        syncBanner?.let { snackbar.showSnackbar(it); com.fluorescente.tomomix.core.Sync.banner.value = null }
    }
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

    var switcher by remember { mutableStateOf(false) }
    if (switcher) DeviceSwitcherSheet(owned, current.id,
        onPick = { d -> switcher = false; Gallery.select(d.id) },
        onRearrange = { switcher = false; reorder = true },
        onDismiss = { switcher = false },
        // Mixing Meets talks to the running Meets/On: its page keeps going.
        onRefresh = { reason -> Gallery.refreshDevices(reason, mayStopPage = mixingMeetsFor == null) },
        onFillHearts = { Gallery.fillEveryHeart(mayStopPage = mixingMeetsFor == null) },
        onPremium = { switcher = false; onPremium() },
        allPaused = Gallery.everyDevicePaused(),
        onPauseAll = { Gallery.pauseAll() },
        onResumeAll = { Gallery.resumeAll() },
        // As in ⋯: the built-in tomomix doesn't use up the free device.
        onAdd = { switcher = false; if (Gallery.emulatedCount > 0 && !Premium.isPremium) onPremium() else onImport() },
        onDelete = { d -> Gallery.remove(d) },
        archivedCount = archived.size,
        onShowArchived = { switcher = false; showArchived = true },
        missing = missing,
        onPickMissing = { m ->
            switcher = false
            val i = owned.size + missing.indexOf(m)
            scope.launch { pager.animateScrollToPage(i) }
        })

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Wider than tall (landscape, square-ish screens like the AYN Thor,
        // foldables open, tablets in landscape): screen and buttons side by
        // side, and the top bar floats over the page so the screen sits at
        // the true vertical center. The page dots (+ All Devices) sit in the
        // top bar between Settings and ⋯ in both layouts.
        // Judged on the whole window (this box isn't inset), with slack so
        // a fold or rotation passing through square can't flip it back and
        // forth: side by side once clearly wider than tall (over 1.05:1),
        // stacked again once clearly taller (under 0.95:1), and in between
        // it keeps what it had. It starts from the window's own shape
        // (square counts as wide: more room for the screen than stacking).
        // Kept in memory only. An upright foldable inner screen (about
        // 0.83:1) is stacked.
        val ratio = if (maxHeight > 0.dp) maxWidth / maxHeight else 0f
        var sideBySideState by remember { mutableStateOf<Boolean?>(null) }
        val sideBySide = when {
            sideBySideState == null -> ratio >= 1f
            sideBySideState == false && ratio > 1.05f -> true
            sideBySideState == true && ratio < 0.95f -> false
            else -> sideBySideState!!
        }
        if (sideBySideState != sideBySide) SideEffect { sideBySideState = sideBySide }
        // Half open (tabletop or book): each page splits at the fold.
        val fold = rememberHalfOpenFold()
        Crossfade(theme to current.id, animationSpec = tween(450), label = "backdrop") { (t, id) ->
            // Tomomix: its own sky, edge to edge, free (iOS TomoAmbientSky).
            val tomomix = owned.firstOrNull { it.id == id }?.let { Gallery.controller(it) } as? TomomixController
            if (tomomix != null) TomoSkyBackdrop(tomomix)
            else ThemeBackdrop(t, if (t == AppTheme.AMBIENT) ambientSource else null, deviceId = id)
        }
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbar) },
            // Each page applies the safe-drawing insets itself (system bars
            // and display cutout, either navigation mode).
            contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
            topBar = {
                Row(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing.only(
                            androidx.compose.foundation.layout.WindowInsetsSides.Top + androidx.compose.foundation.layout.WindowInsetsSides.Horizontal))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                ) {
                    val friends = com.fluorescente.tomomix.core.Friends
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilledTonalIconButton(onClick = onSettings, colors = glassIconColors()) {
                            Icon(Icons.Rounded.Settings, tr(R.string.settings))
                        }
                        if (friends.isSetUp && Settings.showFriendsAvatar) FriendsBarButton(onFriends)
                    }
                    // A friend's invitation needs the room for a moment.
                    if (friends.capsule == null || !friends.isSetUp) PageDotsRow(owned.size + missing.size, pager.currentPage, hollowFrom = owned.size) { switcher = true }
                    else if (!Settings.showFriendsAvatar) Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) { FriendsBarButton(onFriends) }
                    // A "Needs ROM" page has no device to act on yet.
                    if (pager.currentPage >= owned.size) Box(Modifier.size(48.dp))
                    else OverflowMenu(current, controller, state.paused, state.linkPeer, onImport, onAddTomomix, onLink, onFriends,
                        onReorder = { reorder = true }, onFigure = { figureFor = controller as? TamaController },
                        onCard = { cardFor = controller as? TamaController },
                        onMarriage = { marriageFor = controller as? TamaController },
                        onMixingMeets = {
                            // The site's page is a connection too.
                            com.fluorescente.tomomix.core.LocalLink.stop()
                            mixingMeetsFor = controller as? TamaController
                        }, onPremium = onPremium,
                        archivedCount = archived.size, onShowArchived = { showArchived = true })
                }
            },
        ) { pad ->
            HorizontalPager(pager, Modifier.fillMaxSize().padding(top = if (sideBySide) 0.dp else pad.calculateTopPadding())
                    .swipeUpToOpen(enabled = owned.size + missing.size >= 2, smart = current.family == Family.SMART || current.family == Family.PIX || current.isDesigner) { switcher = true },
                beyondViewportPageCount = 0,
                key = { i ->
                    val o = ownedState.value
                    o.getOrNull(i)?.id ?: missingState.value.getOrNull(i - o.size)?.let { m -> "sync-missing:" + m.device.id } ?: "page-$i"
                }) { i ->
                if (i >= owned.size) {
                    val m = missingState.value.getOrNull(i - owned.size) ?: return@HorizontalPager
                    SyncMissingPetPage(m, onAddHere = { scope.launch { Gallery.addSyncedPetHere(m.device) } }) { Importer.target = m.device; onImport() }
                    return@HorizontalPager
                }
                val d = owned.getOrNull(i) ?: return@HorizontalPager
                // One root for the page: a pager page draws a single layout, so the Sync cover
                // must share a parent with the pet (as a second sibling it was never drawn, and a
                // pet on another device showed as a frozen game instead of "open on ...").
                val windowHeight = maxHeight
                Box(Modifier.fillMaxSize()) {
                key(controllersVersion) { Page(d, Gallery.controller(d), isCurrent = i == pager.currentPage, onPremium = onPremium, onLink = onLink,
                    sideBySide = sideBySide, dotsWidth = pageDotsWidth(owned.size + missing.size), fold = fold,
                    browserTop = if (mixingMeetsFor != null && mixingPanelHeight > 0.dp) windowHeight - mixingPanelHeight else null,
                    onPicture = { pc ->
                        scope.launch {
                            val picture = Media.savePicture(ctx, d, pc)
                            // Android 13 and up shows its own preview of what was copied; older versions show nothing.
                            snackbar.showSnackbar(when {
                                picture == null -> tr(R.string.couldn_t_save_the_picture)
                                picture.copied && android.os.Build.VERSION.SDK_INT < 33 -> tr(R.string.picture_saved_and_copied)
                                else -> tr(R.string.picture_saved_to_photos)
                            })
                        }
                    },
                    onRecord = onRecord) }
                // Sync: this pet is on another device, or being brought here.
                SyncPageOverlay(d)
                }
            }
        }
        mixingMeetsFor?.let {
            val density = androidx.compose.ui.platform.LocalDensity.current
            MixingMeetsPanel(it, maxHeight, Modifier.align(Alignment.BottomCenter)
                .onSizeChanged { size -> mixingPanelHeight = with(density) { size.height.toDp() } }) {
                mixingMeetsFor = null; mixingPanelHeight = 0.dp
            }
        }
    }
}

@Composable
internal fun glassIconColors() = IconButtonDefaults.filledTonalIconButtonColors(
    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
    contentColor = MaterialTheme.colorScheme.onSurface,
)

/**
 * ⋯, the same rule as iOS for every model: what you reach for while playing
 * first, then moving between devices. Everything else is in Settings.
 * Picture, video and translation are not here: they're buttons on the page
 * itself ([CaptureBar]), like iOS's bottom toolbar.
 */
@Composable
private fun OverflowMenu(
    device: TamaDevice, c: PageController, paused: Boolean, linkPeer: String?, onImport: () -> Unit, onAddTomomix: () -> Unit,
    onLink: () -> Unit, onFriends: () -> Unit, onReorder: () -> Unit, onFigure: () -> Unit, onCard: () -> Unit,
    onMarriage: () -> Unit, onMixingMeets: () -> Unit, onPremium: () -> Unit,
    archivedCount: Int = 0, onShowArchived: () -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    var confirmArchive by remember { mutableStateOf(false) }
    var confirmClock by remember { mutableStateOf(false) }
    var askPoints by remember { mutableStateOf(false) }
    var confirmNewStar by remember { mutableStateOf(false) }
    val tc = c as? TamaController
    val tomomix = c as? TomomixController
    val premium = Premium.isPremium
    Box {
        val news = com.fluorescente.tomomix.core.Friends.hasNews
        FilledTonalIconButton(onClick = { open = true }, colors = glassIconColors()) { Icon(Icons.Rounded.MoreHoriz, tr(R.string.more)) }
        if (news && !Settings.showFriendsAvatar) FriendsDot(Modifier.align(Alignment.TopEnd))
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
            DropdownMenuItem(
                text = { Text(if (paused) tr(R.string.resume) else tr(R.string.pause)) },
                leadingIcon = { Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null) },
                onClick = { open = false; c.togglePauseByHand() },
                enabled = paused || linkPeer == null,
            )
            if (tomomix != null) DropdownMenuItem(
                text = { Text(tr(R.string.send_a_new_shooting_star_2)) }, leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null) },
                onClick = {
                    open = false
                    // Ask first only while it's alive: after the ending a new star is the expected next step.
                    if (tomomix.brain.phase == com.fluorescente.tomomix.tomomix.TomoBrain.Phase.departed) tomomix.newStar() else confirmNewStar = true
                },
            )
            // Worded for the device's time: its shifted time while a Clock
            // shift applies to it. A paused Tama resumes, and its clock is
            // set as it starts.
            if (tc != null && canSyncClock(device)) DropdownMenuItem(
                text = {
                    Text(if (com.fluorescente.tomomix.data.GlobalClock.offsetMs(device) != 0L) tr(R.string.sync_clock_to_shifted_time)
                    else tr(R.string.sync_clock_to_now))
                },
                leadingIcon = { Icon(Icons.Rounded.Schedule, null) },
                onClick = { open = false; confirmClock = true },
            )
            if (tc != null && (com.fluorescente.tomomix.core.NearbyLink.supports(device) || device.isStation)) DropdownMenuItem(
                text = { Text(if (linkPeer == null) tr(R.string.connect) else tr(R.string.connection)) }, leadingIcon = { Icon(Icons.Rounded.Wifi, null) },
                onClick = { open = false; onLink() },
            )
            if (tc != null && device.modelID in listOf("4u", "4u-plain", "tamagotchi-friends")) DropdownMenuItem(
                text = { Text(tr(R.string.random_tap)) }, leadingIcon = { Icon(Icons.Rounded.Nfc, null) },
                enabled = !paused && linkPeer == null,
                onClick = { open = false; tc.randomTap() },
            )
            if (tc != null && com.fluorescente.tomomix.core.Figures.supports(device)) DropdownMenuItem(
                text = { Text(tr(R.string.figure)) }, leadingIcon = { Icon(Icons.Rounded.Extension, null) },
                onClick = { open = false; onFigure() },
            )
            if (tc != null && com.fluorescente.tomomix.core.SmartCards.supports(device)) DropdownMenuItem(
                text = { Text(tr(R.string.tamasma_card)) }, leadingIcon = { Icon(Icons.Rounded.SdCard, null) },
                onClick = { open = false; onCard() },
            )
            if (tc != null && device.family == Family.T18 && !device.isSome) DropdownMenuItem(
                text = { Text(tr(R.string.marriage)) }, leadingIcon = { Icon(Icons.Rounded.FavoriteBorder, null) },
                onClick = { open = false; onMarriage() },
            )
            if (tc != null && device.family == Family.T18 && !device.isSome) DropdownMenuItem(
                text = { Text(tr(R.string.mixing_meets_beta)) }, leadingIcon = { Icon(Icons.Rounded.Language, null) },
                onClick = { open = false; onMixingMeets() },
            )
            // The Pix asks for all three to end a playdate.
            if (tc != null && device.family == Family.PIX) DropdownMenuItem(
                text = { Text(tr(R.string.press_all_3_buttons)) }, leadingIcon = { Icon(Icons.Rounded.TouchApp, null) },
                enabled = !paused,
                onClick = { open = false; tc.pixGesture(7) },
            )
            if (tc != null && supportsHearts(device)) DropdownMenuItem(
                text = { Text(if (premium) tr(R.string.fill_hearts) else tr(R.string.fill_hearts_premium)) },
                leadingIcon = { Icon(if (premium) Icons.Rounded.Favorite else Icons.Rounded.Star, null) },
                onClick = { open = false; if (Premium.isPremium) tc.fillHearts() else onPremium() },
            )
            if (tc != null && supportsPoints(device)) DropdownMenuItem(
                text = { Text(if (premium) tr(R.string.get_gotchi_points_2) else tr(R.string.get_gotchi_points_premium)) },
                leadingIcon = { Icon(if (premium) Icons.Rounded.MonetizationOn else Icons.Rounded.Star, null) },
                onClick = { open = false; if (Premium.isPremium) askPoints = true else onPremium() },
            )
            if (tc != null && device.family == Family.J2ME) DropdownMenuItem(
                text = { Text(tr(R.string.game_menu)) }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.List, null) },
                enabled = !paused,
                onClick = { open = false; tc.tapKey(3) },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(com.fluorescente.tomomix.core.Friends.title) }, leadingIcon = { Icon(Icons.Rounded.Group, null) },
                trailingIcon = if (news) { { FriendsDot() } } else null,
                onClick = { open = false; onFriends() },
            )
            HorizontalDivider()
            DropdownMenuItem(text = { Text(tr(R.string.add_a_device)) }, leadingIcon = { Icon(Icons.Rounded.Add, null) },
                onClick = {
                    open = false
                    // The built-in tomomix doesn't use up the free device.
                    if (Gallery.emulatedCount > 0 && !Premium.isPremium) onPremium() else onImport()
                })
            if (!Gallery.hasTomomix) DropdownMenuItem(text = { Text(tr(R.string.add_tomomix)) }, leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null) },
                onClick = { open = false; onAddTomomix() })
            DropdownMenuItem(text = { Text(tr(R.string.rearrange_devices)) }, leadingIcon = { Icon(Icons.Rounded.SwapVert, null) },
                onClick = { open = false; onReorder() })
            // Archive (Premium): pause this device and put it away. iOS: same two items.
            DropdownMenuItem(
                text = { Text(if (premium) tr(R.string.archive_ellipsis) else tr(R.string.archive_ellipsis_premium)) },
                leadingIcon = { Icon(if (premium) Icons.Rounded.Archive else Icons.Rounded.Star, null) },
                onClick = { open = false; if (Premium.isPremium) confirmArchive = true else onPremium() },
            )
            if (archivedCount > 0) DropdownMenuItem(
                text = { Text(tr(R.string.archived_count, archivedCount)) }, leadingIcon = { Icon(Icons.Rounded.Inventory2, null) },
                onClick = { open = false; onShowArchived() },
            )
        }
    }
    if (confirmArchive) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmArchive = false },
        title = { Text(tr(R.string.archive_x_q, device.title)) },
        text = { Text(tr(R.string.archive_confirm_msg)) },
        confirmButton = { androidx.compose.material3.TextButton({ confirmArchive = false; Gallery.archive(device) }) { Text(tr(R.string.archive)) } },
        dismissButton = { androidx.compose.material3.TextButton({ confirmArchive = false }) { Text(tr(R.string.cancel)) } },
    )
    if (confirmClock) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmClock = false },
        title = {
            Text(if (com.fluorescente.tomomix.data.GlobalClock.offsetMs(device) != 0L) tr(R.string.set_the_clock_to_the_shifted_time)
            else tr(R.string.set_the_clock_to_the_current_time))
        },
        text = {
            val shift = com.fluorescente.tomomix.data.GlobalClock.offsetMs(device)
            val jump = if (shift != 0L) tr(R.string.this_jumps_straight_to_this_device_s_time,
                com.fluorescente.tomomix.data.GlobalClock.describe((shift / 3_600_000).toInt()))
            else tr(R.string.this_jumps_straight_to_the_current_time)
            Text(if (paused) jump + "\n\n" + tr(R.string.this_also_resumes_the_paused_device) else jump)
        },
        confirmButton = {
            androidx.compose.material3.TextButton({
                confirmClock = false
                // Paused: it resumes and takes its time as its core starts.
                if (paused) { com.fluorescente.tomomix.data.GlobalClock.requestSync(device); c.togglePause() }
                else tc?.syncClockToNow()
            }) { Text(tr(R.string.set_clock), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { androidx.compose.material3.TextButton({ confirmClock = false }) { Text(tr(R.string.cancel)) } },
    )
    if (confirmNewStar) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmNewStar = false },
        title = { Text(tr(R.string.send_a_new_shooting_star)) },
        text = { Text(tr(R.string.your_current_tomomix_will_be_gone_and_a)) },
        confirmButton = { androidx.compose.material3.TextButton({ confirmNewStar = false; tomomix?.newStar() }) { Text(tr(R.string.send_a_new_star), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { androidx.compose.material3.TextButton({ confirmNewStar = false }) { Text(tr(R.string.cancel)) } },
    )
    if (askPoints) {
        // The Connection V3 keeps four digits.
        val digits = if (device.modelID == "connection-v3") 4 else 5
        var text by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askPoints = false },
            title = { Text(tr(R.string.get_gotchi_points)) },
            text = {
                Column {
                    Text(if (digits == 4) tr(R.string.up_to_4_digits_max_9999_this_replaces_th)
                    else tr(R.string.up_to_5_digits_max_99999_this_replaces_t))
                    androidx.compose.material3.OutlinedTextField(
                        text, { v -> text = v.filter(Char::isDigit).take(digits) }, singleLine = true,
                        placeholder = { Text("e.g. 5000") },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton({ text.toIntOrNull()?.let { tc?.setPoints(it) }; askPoints = false }, enabled = text.isNotEmpty()) { Text(tr(R.string.set)) }
            },
            dismissButton = { androidx.compose.material3.TextButton({ askPoints = false }) { Text(tr(R.string.cancel)) } },
        )
    }
}

/** Every model whose clock can be set (iOS: not the phone games). */
private fun canSyncClock(d: TamaDevice) = when (d.family) {
    Family.CTAMA -> d.keepsClock
    Family.V1, Family.T7, Family.T18, Family.V3, Family.MIX, Family.SMART, Family.PIX -> true
    else -> false
}

/**
 * One Tama's page: logo, screen in its rim, name, buttons. Side by side in
 * landscape. Half open ([fold], a foldable partly folded), it splits at
 * the fold: the screen in one half, the logo, name and buttons in the
 * other. Fold across (tabletop): screen on the upper half, buttons on the
 * lower one. Fold down the middle (book): screen left, buttons right.
 * Same as iOS (PlayPageStack).
 */
@Composable
private fun Page(
    device: TamaDevice, c: PageController, isCurrent: Boolean, onPremium: () -> Unit,
    sideBySide: Boolean = false, dotsWidth: Dp = 0.dp, fold: android.graphics.Rect? = null,
    browserTop: Dp? = null,
    onPicture: (PageController) -> Unit = {}, onRecord: (PageController) -> Unit = {},
    onLink: () -> Unit = {},
) {
    val state by c.state.collectAsState()
    val friend by com.fluorescente.tomomix.core.FriendScreen.state.collectAsState()
    // Catching up can take a while: keep the phone's screen on meanwhile
    // (iOS: GalleryViewModel.selectedPageIsCatchingUp).
    val view = androidx.compose.ui.platform.LocalView.current
    val catchingUp = isCurrent && state.loading && !state.paused
    androidx.compose.runtime.DisposableEffect(view, catchingUp) {
        if (catchingUp) view.keepScreenOn = true
        onDispose { if (catchingUp) view.keepScreenOn = false }
    }
    // Smart: the phone's motion feeds the toy's motion sensor while it's
    // live and on screen (iOS: SmartPageView).
    if (c is TamaController && device.family == Family.SMART && isCurrent && !state.paused && !state.loading) {
        val smartCtx = LocalContext.current
        androidx.lifecycle.compose.LifecycleStartEffect(c) {
            com.fluorescente.tomomix.core.SmartSensors.start(smartCtx, c)
            onStopOrDispose { com.fluorescente.tomomix.core.SmartSensors.stop(c) }
        }
    }
    // Angel, Morino, Umino: tapping around the screen, or shaking the
    // phone, taps the shell's sensor. The sensor runs only while live.
    val sensor = c is TamaController && com.fluorescente.tomomix.core.ShakeDetector.hasTapSensor(device.modelID)
    val live = sensor && isCurrent && !state.paused && !state.loading
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val tapShell = { if (live) c.tapSensor() }
    // Each sensor tap (page tap, phone shake or controller) wobbles the
    // screen and buzzes, like iOS's ShellWobble: 6, -5, 3, -2, 0 pt, 50 ms each.
    val wobble = remember { androidx.compose.animation.core.Animatable(0f) }
    if (sensor) LaunchedEffect(c) {
        c.sensorTaps.drop(1).collect {
            if (Settings.haptics) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            for (x in listOf(6f, -5f, 3f, -2f, 0f)) wobble.animateTo(x, androidx.compose.animation.core.tween(50, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
    }
    val shakeMod = if (sensor) Modifier.graphicsLayer { translationX = wobble.value * density } else Modifier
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
    // Mixing Meets open: where this page sits in the window, so it can fit
    // into the space above the panel (iOS PlayPageStack's browser layout).
    var pageBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    Box(Modifier.fillMaxSize()
        .then(if (browserTop != null) Modifier.onGloballyPositioned { pageBounds = it.boundsInWindow() } else Modifier)) {
    // The page's empty space: hold it to fast-forward, tap it to tap the
    // shell. Listens here and on the content below, which covers this. Not
    // while Mixing Meets, a connection too, is open.
    val claim = remember { TouchClaim() }
    val emptySpace = if (c is TamaController && browserTop == null) Modifier.emptySpaceTouches(c, claim, onTap = { tapShell() }, onPremium = onPremium) else Modifier
    if (c is TamaController) Box(Modifier.fillMaxSize().then(emptySpace))
    // Safe drawing = status and navigation bars (gesture or 3-button, on
    // whichever side they are) plus the display cutout. Side by side, the
    // top bar floats over the page, so the page takes the top inset too.
    // Side by side the insets are applied evenly (the larger of top/bottom,
    // and of left/right, on both sides), so the screen sits at the true
    // center of the window even with the 3-button bar on one side.
    val safeInsets = androidx.compose.foundation.layout.WindowInsets.safeDrawing
    val density = androidx.compose.ui.platform.LocalDensity.current
    val layoutDir = androidx.compose.ui.platform.LocalLayoutDirection.current
    // How much of the page the Mixing Meets panel covers, and (side by
    // side, where the top bar floats over the page) the band to keep clear
    // above. The panel itself sits over the navigation bar.
    val browser = browserTop != null && pageBounds != null
    val browserCover = if (browser) with(density) { (pageBounds!!.bottom.toDp() - browserTop).coerceAtLeast(0.dp) } else 0.dp
    val safeMod = if (browser) {
        val top = if (sideBySide) with(density) { safeInsets.getTop(density).toDp() } + 60.dp else 0.dp
        Modifier.windowInsetsPadding(safeInsets.only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal))
            .padding(top = top, bottom = browserCover + 8.dp)
    } else if (sideBySide) {
        val v = with(density) { maxOf(safeInsets.getTop(density), safeInsets.getBottom(density)).toDp() }
        Modifier.windowInsetsPadding(safeInsets.only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal)).padding(vertical = v)
    } else {
        Modifier.windowInsetsPadding(safeInsets.only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal + androidx.compose.foundation.layout.WindowInsetsSides.Bottom))
    }
    // Where this page sits in the window, to place a half-open fold in it.
    var boxPos by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize().then(safeMod)
        .then(if (fold != null) Modifier.onGloballyPositioned { boxPos = it.positionInWindow() } else Modifier),
        contentAlignment = Alignment.Center) {
        val rim = ScreenSize.bezel * 2
        val margin = 16.dp
        // The floating Settings / ⋯ buttons' band, side by side.
        val topBarBand = 60.dp
        // Stacked: the picture / video / translate bar's band at the bottom,
        // none when Settings > Display hides all of them.
        val hasCaptureBar = Settings.showCaptureButtons ||
            (c is TamaController && LiveTranslation.supports(device) && Settings.showTranslateButton)
        val captureBand = if (hasCaptureBar) 64.dp else 0.dp
        // Half open: the screen in the half before the fold, the logo,
        // name and buttons in the half after it (clear of the floating top
        // bar, side by side).
        val half = if (browser) null else foldHalves(fold, boxPos, density, maxWidth, maxHeight, if (sideBySide) topBarBand else 0.dp)
        // Mixing Meets open: side by side when the space above the panel is
        // wider than tall (foldable open, landscape), otherwise a compact
        // layout: a smaller screen with only the three buttons under it, no
        // logo, name or picture/video bar.
        val browserWide = browser && maxWidth > maxHeight * 1.05f
        val compactBrowser = browser && !browserWide
        val landscape = if (browser) browserWide else sideBySide || half != null
        // The screen takes the largest size that leaves room for everything
        // else, from the space actually available (any ratio or window size):
        //  - portrait: logo, screen, name and buttons stacked (256 dp of non-screen parts; the logo is as wide as the buttons);
        //  - side by side: screen | logo, name, buttons. If the row
        //    reaches the corners, the screen also stays clear of the floating
        //    top-bar buttons, and if it reaches under the page dots centered
        //    in the top bar, it either stops short of them sideways or stays
        //    clear of them vertically, whichever leaves it bigger.
        //    Near-square screens (AYN Thor) switch to the
        //    smaller gap and buttons when that gives the screen more room.
        val shutterHeight = if (device.family == Family.PIX) 52.dp else 0.dp
        // Smart's Shake and Noise row under the buttons (stacked layouts).
        val sensorRow = if (device.family == Family.SMART) 48.dp else 0.dp
        // Connected: the badge, and the friend's screen while it's open.
        // On every page while the connection can move to another toy.
        val linkPeer = friend.peer?.takeIf { state.linkPeer != null || friend.everywhere }
        val friendPanel = linkPeer != null && !friend.lost && friend.shown && !compactBrowser
        // Settings > Display > Pet Stats: a small line under the name.
        val petStats = rememberPetStats(c)
        val statsRoom = if (petStats != null) 18.dp else 0.dp
        val linkRoom = statsRoom + if (linkPeer == null) 0.dp else if (friendPanel) LINK_BADGE_ROOM + FRIEND_PANEL_ROOM else LINK_BADGE_ROOM
        // Stacked with the friend's screen open, the logo makes way if this
        // screen would be any smaller for it (iOS PlayPageStack).
        val fullSide = min(ScreenSize.side, maxWidth - margin * 2 - rim)
        val logoFits = !friendPanel || maxHeight - shutterHeight - rim - 256.dp - sensorRow - captureBand - linkRoom >= fullSide
        fun columnWidth(b: ButtonPadSize) = if (friendPanel) max(b.width(), FRIEND_PANEL_WIDTH) else b.width()
        fun fit(small: Boolean, mini: Boolean = false): Dp {
            val b = if (mini) ButtonPadSize.mini else if (small) ButtonPadSize.compact else ButtonPadSize.regular
            return if (landscape) {
                val gap = if (small) 20.dp else 40.dp
                var s = min(ScreenSize.side, min(maxWidth - margin * 2 - rim - gap - columnWidth(b), maxHeight - shutterHeight - rim - margin * 2))
                // Above the Mixing Meets panel the page already starts below the top bar.
                if (browser) return s
                if ((maxWidth - (s + rim + gap + columnWidth(b))) / 2 < topBarBand) s = min(s, maxHeight - shutterHeight - rim - topBarBand * 2)
                if (dotsWidth > 0.dp) {
                    // The screen's right edge is (maxWidth + s + rim - gap - b) / 2.
                    val beside = gap + columnWidth(b) - rim - dotsWidth - 16.dp
                    val below = maxHeight - shutterHeight - rim - topBarBand * 2
                    if ((maxWidth + s + rim - gap - columnWidth(b)) / 2 > (maxWidth - dotsWidth) / 2 - 8.dp) s = min(s, max(beside, below))
                }
                s
            } else if (compactBrowser) {
                // Screen, a 12 dp gap and the buttons row; nothing else.
                min(ScreenSize.side, min(maxWidth - margin * 2 - rim, maxHeight - shutterHeight - rim - 12.dp - b.button - sensorRow))
            } else {
                val s = min(fullSide, maxHeight - shutterHeight - rim - 256.dp - sensorRow - captureBand - linkRoom + (if (small) 10.dp else 0.dp))
                if (logoFits) s else min(fullSide, s + logoRoom(b))
            }
        }
        val regularSide = if (half != null) min(ScreenSize.side, min(half.firstWidth - margin * 2 - rim, half.firstHeight - shutterHeight - margin * 2 - rim))
            else fit(false)
        // Half open: smaller buttons when their half is short or narrow.
        val compact = if (half != null) half.secondHeight < 260.dp || half.secondWidth < ButtonPadSize.regular.width() + margin * 2
            else regularSide < 220.dp && fit(true) >= regularSide
        // Very small windows (split screen): smaller buttons still.
        val mini = half == null && landscape && compact && fit(true) < 150.dp && fit(true, mini = true) >= fit(true)
        val gap = if (compact) 20.dp else 40.dp
        val buttonSize = if (mini) ButtonPadSize.mini else if (compact) ButtonPadSize.compact else ButtonPadSize.regular
        // Below this the page scrolls rather than squeezing the screen further.
        val side = (if (half != null) regularSide else if (mini) fit(true, mini = true) else if (compact) fit(true) else regularSide)
            .coerceAtLeast(if (browser) 80.dp else 120.dp)
        // Side by side in a short window the logo gives its room to the
        // name and buttons (and stays clear of the floating top bar).
        // No Logo (Settings > Display > Logo): the rest centers without it.
        val showLogo = if (LogoStyle.current == LogoStyle.HIDDEN) false
            else if (half != null) half.secondHeight >= 356.dp + linkRoom else if (compactBrowser) false
            else if (landscape) maxHeight >= 364.dp + linkRoom
            else logoFits
        // Stacked: one gap between logo, screen, name and buttons, growing a
        // little on taller screens (16 dp up to ~640 dp, +6 per 100, at most
        // 28), with the group centered in the page (iOS PlayPageStack).
        val stackGap = (16.dp + (maxHeight - 640.dp) * 0.06f).coerceIn(16.dp, 28.dp)
        val screen: @Composable () -> Unit = {
            when (c) {
                is TomomixController -> GlassRim(side, glow = { Color(0xFFFFF5DB) }, glowStrength = 0.6f) { TomomixScreen(c, side, isCurrent) }
                is TamaController -> Column(shakeMod, horizontalAlignment = Alignment.CenterHorizontally) {
                    if (device.family == Family.PIX) {
                        PixShutter(c, isCurrent && !state.loading && !state.paused)
                    }
                    Box(Modifier.claimsTouches(claim)) {
                        EmulatedScreen(device, c, state, side, onPremium)
                        if (LiveTranslation.supports(device)) TranslationBubble(device, Modifier.align(Alignment.TopCenter))
                    }
                }
            }
        }
        val controls: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                modifier = if (compact) Modifier.widthIn(max = columnWidth(buttonSize)) else Modifier) {
                if (!compactBrowser) {
                    DeviceName(device.title)
                    petStats?.let { PetStatsLine(it, digimon = device.modelID.startsWith("digimon")) }
                    Spacer(Modifier.height(if (!landscape) stackGap else if (compact) 10.dp else 16.dp))
                }
                linkPeer?.let {
                    LinkBadge(it, friend.lost, friend.shown, friend.waiting, onLink)
                    androidx.compose.animation.AnimatedVisibility(friendPanel) {
                        FriendScreenPanel(friend, Modifier.padding(top = 8.dp).claimsTouches(claim), onLink)
                    }
                    Spacer(Modifier.height(if (landscape) 10.dp else 14.dp))
                }
                // Each device's own Button Colors.
                androidx.compose.runtime.CompositionLocalProvider(LocalButtonColorDevice provides device.id) {
                when (c) {
                    is TomomixController -> ButtonPad(enabled = true, onPress = { c.press(it) }, onRelease = { c.release(it) }, size = buttonSize)
                    is TamaController -> if (device.family == Family.PIX) {
                        // Its strip goes to the page's edges, or just short of
                        // the screen when that is on the left.
                        val beside = if (half != null) !half.across else landscape
                        val far = this@BoxWithConstraints.maxWidth / 2
                        PixPads(c, buttonSize, isCurrent && !state.loading && !state.paused,
                            left = if (beside) 16.dp else far, right = far, onTouch = { claim.id = it })
                    } else if (device.family == Family.SMART || device.isDesigner) {
                        // Their screen takes the touches. The middle button is the Smart's Home, or the
                        // Pocket Designer's heart, its only one (our A).
                        val home = if (device.isDesigner) 0 else 1
                        ButtonPad(enabled = !state.loading || state.paused,
                            onPress = { button -> when (button) {
                                0 -> c.togglePauseByHand()
                                1 -> c.press(home)
                                2 -> if (Premium.isPremium) c.beginFastForward() else onPremium()
                            } },
                            onRelease = { button -> when (button) {
                                1 -> c.release(home)
                                2 -> c.endFastForward()
                            } },
                            labels = listOf(tr(if (state.paused) R.string.resume else R.string.pause),
                                tr(R.string.smart_home), tr(R.string.fast_forward)),
                            icons = listOf(if (state.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                if (device.isDesigner) Icons.Rounded.Favorite else Icons.Rounded.Home, Icons.Rounded.FastForward),
                            disabledButtons = if (state.paused) setOf(1, 2) else if (state.linkPeer != null) setOf(0) else emptySet(), size = buttonSize)
                        if (device.family == Family.SMART) SmartSensorButtons(enabled = isCurrent && !state.loading && !state.paused)
                    } else ButtonPad(enabled = !state.loading && !state.paused, onPress = { c.press(it) }, onRelease = { c.release(it) },
                        buttons = if (device.family == Family.V1) IconProfiles.padButtons(device.modelID) else listOf(0, 1, 2), size = buttonSize)
                }
                }
                if (c is TamaController) {
                    val marriage by c.marriage.collectAsState()
                    marriage?.let { Spacer(Modifier.height(10.dp)); MarriageBanner(c, it) }
                }
                state.error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 24.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
        // Side by side and half open: logo, device name, buttons, centered
        // (the dots are in the top bar).
        val column: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (showLogo) ShellLogo(buttonSize.width(), Modifier.padding(bottom = if (compact) 8.dp else 16.dp).then(shakeMod))
                controls()
                if (!browser && hasCaptureBar) {
                    Spacer(Modifier.height(if (compact) 10.dp else 16.dp))
                    CaptureBar(device, c, onPicture, onRecord, onPremium)
                }
            }
        }
        if (half != null) {
            // Each part centered in its half, the fold left empty.
            if (half.across) Column(Modifier.fillMaxSize().then(emptySpace)) {
                Box(Modifier.fillMaxWidth().height(half.firstEnd.coerceAtLeast(0.dp)).padding(top = half.band),
                    contentAlignment = Alignment.Center) { screen() }
                Spacer(Modifier.height(half.gap))
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { column() }
            } else Row(Modifier.fillMaxSize().padding(top = half.band).then(emptySpace)) {
                Box(Modifier.fillMaxHeight().width(half.firstEnd.coerceAtLeast(0.dp)), contentAlignment = Alignment.Center) { screen() }
                Spacer(Modifier.width(half.gap))
                Box(Modifier.fillMaxHeight().weight(1f), contentAlignment = Alignment.Center) { column() }
            }
        } else
        // Centered in the safe area; if a very short window (split screen,
        // huge font size) still can't fit it all, the page scrolls instead
        // of clipping the buttons.
        Column(
            Modifier.fillMaxWidth().padding(bottom = if (landscape || browser) 0.dp else captureBand)
                .verticalScroll(androidx.compose.foundation.rememberScrollState()).heightIn(min = maxHeight - if (landscape || browser) 0.dp else captureBand)
                // The scroll container covers the page, so the empty space
                // listens here (touches on the screen and buttons are
                // theirs and don't count).
                .then(emptySpace),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            if (landscape) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
                    screen()
                    // Right column, top to bottom: logo, device name,
                    // buttons, centered on the screen.
                    column()
                }
            } else if (compactBrowser) {
                screen()
                Spacer(Modifier.height(12.dp))
                controls()
            } else {
                if (showLogo) ShellLogo(buttonSize.width(), Modifier.padding(bottom = stackGap).then(shakeMod))
                screen()
                Spacer(Modifier.height(stackGap))
                controls()
            }
        }
        // Stacked: picture, video and translate along the bottom, like
        // iOS's bottom toolbar (side by side they're under the buttons).
        if (half == null && !landscape && !browser && hasCaptureBar) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
            CaptureBar(device, c, onPicture, onRecord, onPremium)
        }
    }
    }
}

/**
 * Picture and video (one pill, Premium on every model except Tomomix) and,
 * on the models that have it, one-tap Live Translation (Premium) in its own
 * circle: iOS's bottom toolbar, kept out of ⋯ so players find them.
 */
@Composable
private fun CaptureBar(
    device: TamaDevice, c: PageController, onPicture: (PageController) -> Unit, onRecord: (PageController) -> Unit,
    onPremium: () -> Unit,
) {
    val free = c is TomomixController
    val tc = c as? TamaController
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Each part can be hidden in Settings > Display.
        if (Settings.showCaptureButtons) androidx.compose.material3.Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
            contentColor = MaterialTheme.colorScheme.onSurface) {
            Row(Modifier.padding(horizontal = 4.dp)) {
                androidx.compose.material3.IconButton({ if (free || Premium.isPremium) onPicture(c) else onPremium() }) {
                    Icon(Icons.Rounded.CameraAlt, tr(R.string.take_a_picture))
                }
                androidx.compose.material3.IconButton({ if (free || Premium.isPremium) onRecord(c) else onPremium() }) {
                    Icon(Icons.Rounded.Videocam, tr(R.string.record_a_video))
                }
            }
        }
        if (tc != null && LiveTranslation.supports(device) && Settings.showTranslateButton) {
            val busy by LiveTranslation.busy.collectAsState()
            FilledTonalIconButton(
                onClick = { if (Premium.isPremium) LiveTranslation.translateNow(device, tc) else onPremium() },
                enabled = busy == null, colors = glassIconColors(),
            ) {
                if (busy != null) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Icon(Icons.Rounded.Translate, tr(R.string.translate_screen))
            }
        }
    }
}

@Composable
private fun EmulatedScreen(
    device: TamaDevice,
    c: TamaController,
    state: com.fluorescente.tomomix.core.PageState,
    side: androidx.compose.ui.unit.Dp,
    onPremium: () -> Unit,
) {
    val openPremium by rememberUpdatedState(onPremium)
    val screenSpot = remember { ScreenSpot() }
    val theme = Settings.theme(device).effective(Premium.isPremium, device)
    // Read in the draw phase only: a new frame never recomposes the page.
    val glow: (() -> Color?)? = if (theme == AppTheme.AMBIENT) ({ c.frame.value?.glow?.let { Color(it) } }) else null
    val height = side / device.lcdAspect
    GlassRim(side, glow, height = height) {
        Box(
            Modifier.size(side, height).onGloballyPositioned { screenSpot.coords = it }.pointerInput(c) {
                if (device.family == Family.SMART || device.isDesigner) {
                    // Own touches that begin on the LCD. Like the toy, the screen is
                    // four touch pads, one per quarter: report the quarter under the
                    // finger as it moves, and 0 when it lifts. The Pocket Designer has 4 by 3. Same as iOS.
                    val columns = if (device.isDesigner) 4 else 2
                    val rows = if (device.isDesigner) 3 else 2
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        fun pad(at: Float, length: Int, count: Int) = (at / length.coerceAtLeast(1) * count).toInt().coerceIn(0, count - 1)
                        fun quarter(p: Offset) = 1 + pad(p.x, size.width, columns) + pad(p.y, size.height, rows) * columns
                        var current = quarter(down.position)
                        c.smartTouch(current)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed || change.isConsumed) break
                            change.consume()
                            val next = quarter(change.position)
                            if (next != current) { current = next; c.smartTouch(next) }
                        }
                        c.smartTouch(0)
                    }
                    return@pointerInput
                }
                // Tap: pause/resume. Hold: fast-forward while held (Premium).
                // A swipe that starts on the screen is neither: once the
                // finger moves past the touch slop it's left to the pager,
                // so it turns the page instead of pausing.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                    if (down.isConsumed) return@awaitEachGesture

                    val slop = viewConfiguration.touchSlop
                    // Movement is measured on the phone's screen, not on
                    // the page: while the pager turns, the page slides along
                    // under the finger, so in page terms a quick swipe barely
                    // moves and used to count as a tap, pausing or unpausing
                    // the Tama it left.
                    val downAt = screenSpot.onScreen(down.position)
                    // true = a tap (lifted in place), false = a swipe or a
                    // cancelled touch, null = still held in place.
                    val released: Boolean? = withTimeoutOrNull(180L) {
                        var result: Boolean? = null
                        while (result == null) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            result = when {
                                change == null -> false
                                (screenSpot.onScreen(change.position) - downAt).getDistance() > slop -> false
                                // A tap on the screen pauses; consumed so the
                                // shell's tap sensor around it doesn't fire too.
                                !change.pressed -> (!change.isConsumed).also { if (it) change.consume() }
                                else -> null
                            }
                        }
                        result
                    }
                    if (released == true) c.togglePauseByHand()
                    if (released != null) return@awaitEachGesture

                    val current = c.state.value
                    if (current.paused || current.loading || current.error != null) return@awaitEachGesture
                    if (!Premium.isPremium) {
                        openPremium()
                        waitForUpOrCancellation()?.consume()
                        return@awaitEachGesture
                    }
                    c.beginFastForward()
                    try {
                        waitForUpOrCancellation()?.consume()
                    } finally {
                        c.endFastForward()
                    }
                }
            },
        ) {
            LiveScreen(device, c, side)
            if (state.fastForward && !state.paused) FastForwardChip(Modifier.align(Alignment.TopEnd))
            AnimatedVisibility(state.paused, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) { PausedBadge() }
            AnimatedVisibility(state.loading && !state.paused, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) { LoadingBadge(percent = state.catchUpPercent) }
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
    // The color screens draw their own (LcdEffect).
    if (!device.family.usesLcdView && Settings.screenGlare) GlassGlare(Modifier.size(side))
}

/**
 * The first screen when there are no pets at all (iOS WelcomeView): start
 * the built-in Tomomix, or bring a toy's own ROM. A starry night, matching
 * the night Tomomix itself starts in, always dark.
 */
@Composable
fun WelcomeScreen(onAddTomomix: () -> Unit, onImport: () -> Unit, archivedCount: Int = 0, onShowArchived: () -> Unit = {}) {
    Box(Modifier.fillMaxSize()) {
        TomoSkyBackdrop(null, tint = false)
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            // The same shared logo as above every Tama (TomomixLogo.kt).
            ShellLogo(forceDark = true)
            Spacer(Modifier.height(10.dp))
            Text(tr(R.string.make_a_choice), style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.75f))
            Spacer(Modifier.height(36.dp))
            WelcomeChoice(tr(R.string.adopt_a_tomomix), tr(R.string.an_original_little_pet_inspired_by_the_c), Color(0xFFFFC740), Icons.Rounded.Star, onAddTomomix)
            Spacer(Modifier.height(18.dp))
            WelcomeChoice(tr(R.string.import_firmware), tr(R.string.play_a_toy_you_own_from_its_own_rom_file), Color(0xFF8CBFFF), Icons.Rounded.Memory, onImport)
            Spacer(Modifier.height(18.dp))
            Text(tr(R.string.choose_one_to_get_started_you_can_add_mo),
                style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            // Every pet archived: a way back to them.
            if (archivedCount > 0) {
                Spacer(Modifier.height(18.dp))
                androidx.compose.material3.OutlinedButton(onShowArchived,
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = Color.White)) {
                    Icon(Icons.Rounded.Inventory2, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr(R.string.archived_count, archivedCount))
                }
            }
        }
    }
}

@Composable
private fun WelcomeChoice(title: String, detail: String, tint: Color, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)
    Row(
        Modifier.widthIn(max = 460.dp).fillMaxWidth().clip(shape).background(tint.copy(alpha = 0.2f))
            .clickable(onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(64.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp)).background(tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(34.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = Color.White)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f))
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = tint)
    }
}

/** Where the Tama's screen sits in the window, for telling a tap from a swipe. */
private class ScreenSpot {
    var coords: LayoutCoordinates? = null
    fun onScreen(p: Offset): Offset = coords?.takeIf { it.isAttached }?.localToRoot(p) ?: p
}

/** The last touch that began on the toy's screen or pads, so the empty space around them leaves it alone. */
private class TouchClaim { var id: PointerId? = null }

/** Children hear a touch before their parents, so the claim is in place when [emptySpaceTouches] looks. */
private fun Modifier.claimsTouches(claim: TouchClaim): Modifier = pointerInput(claim) {
    awaitEachGesture { claim.id = awaitFirstDown(requireUnconsumed = false).id }
}

/** What the logo and the gap under it take, stacked. */
private fun logoRoom(b: ButtonPadSize) = LogoArt.height(b.width().value).dp + 16.dp

/** How long a finger rests on the empty space before it fast-forwards. Same as iOS. */
private const val EMPTY_SPACE_HOLD_MS = 500L

/**
 * The empty part of a play page, around the screen and the buttons, which
 * keep their own touches. Held in place for half a second it fast-forwards
 * until the finger lifts (Premium, like holding the screen), except while
 * connected to another Tama. A quick tap is [onTap], the shell's tap sensor;
 * a hold never is. Swipes are left to the pager. iOS: EmptySpaceHold.
 */
@Composable
private fun Modifier.emptySpaceTouches(c: TamaController, claim: TouchClaim, onTap: () -> Unit, onPremium: () -> Unit): Modifier {
    val tap by rememberUpdatedState(onTap)
    val openPremium by rememberUpdatedState(onPremium)
    return pointerInput(c, claim) {
        awaitEachGesture {
            // The buttons consume theirs.
            val down = awaitFirstDown()
            if (claim.id == down.id) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            // true = a tap, false = a swipe or someone else's touch, null = still held in place.
            val released: Boolean? = withTimeoutOrNull(EMPTY_SPACE_HOLD_MS) {
                var result: Boolean? = null
                while (result == null) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    result = when {
                        change == null || change.isConsumed -> false
                        (change.position - down.position).getDistance() > slop -> false
                        !change.pressed -> { change.consume(); true }
                        else -> null
                    }
                }
                result
            }
            if (released == true) tap()
            if (released != null) return@awaitEachGesture

            val now = c.state.value
            if (now.paused || now.loading || now.error != null || now.linkPeer != null) return@awaitEachGesture
            if (!Premium.isPremium) { openPremium(); return@awaitEachGesture }
            c.beginFastForward()
            try {
                // Consumed, so a finger that drifts neither turns the page nor stops it.
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    if (!change.pressed) break
                }
            } finally {
                c.endFastForward()
            }
        }
    }
}

/**
 * Swipe up anywhere on the play page opens All Devices (from 2 devices, not
 * only once the grid button shows; iOS: SwipeUpGesture). It only watches,
 * on the Initial pass, and never consumes, so buttons, screen taps and the
 * pager's sideways swipe all work as before. Judged when the finger lifts:
 * clearly upward (at least 64 dp, more up than twice sideways). The
 * system's own swipe from the bottom edge (gesture navigation) never
 * reaches the app.
 */
private fun Modifier.swipeUpToOpen(enabled: Boolean, smart: Boolean, onSwipe: () -> Unit): Modifier =
    if (!enabled) this else pointerInput(smart) {
        val need = 64.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // A Smart LCD claims its down event on the Main pass.
            if (smart) {
                val claimed = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id }
                if (claimed?.isConsumed == true) return@awaitEachGesture
            }
            var last = down.position
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (!change.pressed) break
                last = change.position
            }
            // A finger that drifted up while holding to fast-forward isn't a swipe.
            if (Gallery.current()?.state?.value?.fastForward == true) return@awaitEachGesture
            val up = down.position.y - last.y
            if (up > need && up > 2 * kotlin.math.abs(last.x - down.position.x)) onSwipe()
        }
    }

/** Shake and Noise, held: Shake for when shaking the phone isn't handy;
 *  Noise is what the toy's microphone hears (it only listens for noise).
 *  iOS: SmartSensorButtons. */
@Composable
private fun SmartSensorButtons(enabled: Boolean) {
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HoldChip(tr(R.string.shake), Icons.Rounded.Vibration, enabled) {
            com.fluorescente.tomomix.core.SmartSensors.holdShake(it)
        }
        HoldChip(tr(R.string.noise), Icons.Rounded.GraphicEq, enabled) {
            com.fluorescente.tomomix.core.SmartSensors.holdNoise(it)
        }
    }
}

@Composable
private fun HoldChip(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean, hold: (Boolean) -> Unit) {
    val onHold by rememberUpdatedState(hold)
    var held by remember { mutableStateOf(false) }
    // Let go when the page stops being live or leaves, so nothing stays held.
    androidx.compose.runtime.DisposableEffect(enabled) {
        onDispose { if (held) { held = false; onHold(false) } }
    }
    val tint = pageDotColor(current = false).copy(alpha = if (enabled) 1f else 0.4f)
    Row(
        Modifier.clip(CircleShape)
            .background(pageDotColor(current = false).copy(alpha = if (held) 0.28f else 0.14f))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    held = true
                    onHold(true)
                    waitForUpOrCancellation()?.consume()
                    held = false
                    onHold(false)
                }
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = tint)
    }
}
