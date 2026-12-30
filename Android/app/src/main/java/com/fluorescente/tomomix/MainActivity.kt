package com.fluorescente.tomomix

import com.fluorescente.tomomix.core.tr
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.fluorescente.tomomix.core.Gallery
import com.fluorescente.tomomix.core.GamepadInput
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.ui.ImportDialogs
import com.fluorescente.tomomix.ui.ImportStep
import com.fluorescente.tomomix.ui.Importer
import com.fluorescente.tomomix.ui.GalleryScreen
import com.fluorescente.tomomix.ui.LinkSheet
import com.fluorescente.tomomix.ui.Premium
import com.fluorescente.tomomix.ui.PremiumDialog
import com.fluorescente.tomomix.ui.RecordSheet
import com.fluorescente.tomomix.ui.SettingsScreen
import com.fluorescente.tomomix.ui.ControllerScreen
import com.fluorescente.tomomix.ui.LayoutCheckDialog
import androidx.compose.runtime.collectAsState
import com.fluorescente.tomomix.ui.TomomixTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_DEVICE = "device"
        private const val STATE_SHOW_PREMIUM = "showPremium"
    }

    private var showPremium by mutableStateOf(false)

    private fun openPremium() {
        showPremium = true
    }

    // Game controllers play the Tama on screen (see GamepadInput). Taken
    // here, before Compose, so the D-pad doesn't move focus around instead.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        GamepadInput.onKey(event, ::openPremium) || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        GamepadInput.onMotion(event, ::openPremium) || super.dispatchGenericMotionEvent(event)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        showPremium = savedInstanceState?.getBoolean(STATE_SHOW_PREMIUM) == true
        Premium.loadSavedPurchase()
        Gallery.load()
        GamepadInput.init(this)
        // Not after a rotation: the tap was already handled.
        if (savedInstanceState == null) { openTappedDevice(intent); openInviteLink(intent) }
        // Only the page on screen runs, and only while the app is in front.
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                leftByUser = false
                com.fluorescente.tomomix.core.NextCallAlerts.appOpened(this@MainActivity)
                Gallery.setForeground(true)
                // Everyone else catches up meanwhile (iOS ForegroundCatchUp).
                com.fluorescente.tomomix.core.ForegroundCatchUp.start(Gallery.current()?.device)
                com.fluorescente.tomomix.core.OnlineLink.appForegrounded()
                com.fluorescente.tomomix.core.Friends.appOpened()
                com.fluorescente.tomomix.core.NearbyLink.appForegrounded()
                com.fluorescente.tomomix.core.ReminderWorker.cancel(this@MainActivity)
                com.fluorescente.tomomix.widget.WidgetTicker.stop(this@MainActivity)
            }
            override fun onResume(owner: LifecycleOwner) {
                Premium.refreshOwnership()
                com.fluorescente.tomomix.core.Sync.refreshSoon()
                com.fluorescente.tomomix.core.Sync.startBeats()
            }

            override fun onStop(owner: LifecycleOwner) {
                GamepadInput.releaseAll()
                com.fluorescente.tomomix.core.OnlineLink.appBackgrounded()
                com.fluorescente.tomomix.core.LocalLink.appLeft()
                com.fluorescente.tomomix.core.Friends.appLeft()
                com.fluorescente.tomomix.core.Sync.stopBeats()
                Gallery.setForeground(false)
                com.fluorescente.tomomix.core.ForegroundCatchUp.stopAll()
                com.fluorescente.tomomix.core.ReminderWorker.scheduleIfEnabled(this@MainActivity)
                com.fluorescente.tomomix.core.NextCallAlerts.appLeft(this@MainActivity)
                // The widget's neglect timer starts now (iOS recordAppClosed).
                com.fluorescente.tomomix.data.Settings.appClosedAt = System.currentTimeMillis()
                com.fluorescente.tomomix.widget.TamaWidget.refresh()
                com.fluorescente.tomomix.widget.WidgetTicker.schedule(this@MainActivity)
                // A new app icon waits for this: switching the icon the app was
                // opened from closes the app, so only once they've gone Home.
                if (leftByUser && !isChangingConfigurations) com.fluorescente.tomomix.core.AppIcons.applyPending(this@MainActivity)
            }
        })

        setContent {
            TomomixTheme {
                var screen by remember { mutableStateOf("gallery") }
                var importStep by remember { mutableStateOf<ImportStep?>(null) }
                var linkFor by remember { mutableStateOf<PageController?>(null) }
                var recordFor by remember { mutableStateOf<PageController?>(null) }
                val scope = rememberCoroutineScope()
                val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) scope.launch { importStep = Importer.read(this@MainActivity, uri) }
                }
                fun askNotifications() {
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                val openPicker = { picker.launch(arrayOf("*/*")) }

                // Controllers play only on the gallery; elsewhere they move around the app.
                GamepadInput.playing = screen == "gallery" && importStep == null && linkFor == null && recordFor == null && !showPremium
                BackHandler(screen == "controller" || screen == "sync" || screen == "growth") { screen = "settings" }
                BackHandler(screen == "settings" || screen == "friends") { screen = "gallery" }
                AnimatedContent(
                    screen,
                    transitionSpec = {
                        if (targetState == "settings" && initialState == "gallery" || targetState == "controller" || targetState == "sync" || targetState == "growth" || targetState == "friends") (slideInHorizontally(tween(320)) { it } + fadeIn()) togetherWith fadeOut(tween(200))
                        else fadeIn(tween(200)) togetherWith (slideOutHorizontally(tween(320)) { it } + fadeOut())
                    },
                    label = "nav",
                ) { s ->
                    when (s) {
                        "settings" -> SettingsScreen(
                            onBack = { screen = "gallery" },
                            onPremium = ::openPremium,
                            onController = { screen = "controller" },
                            onSync = { screen = "sync" },
                            onGrowthChart = { screen = "growth" },
                        )
                        "controller" -> ControllerScreen(onBack = { screen = "settings" })
                        "sync" -> com.fluorescente.tomomix.ui.SyncScreen(onBack = { screen = "settings" })
                        "friends" -> com.fluorescente.tomomix.ui.FriendsScreen(Gallery.current()?.device, onBack = { screen = "gallery" })
                        "growth" -> com.fluorescente.tomomix.ui.GrowthChartScreen(onBack = { screen = "settings" })
                        else -> GalleryScreen(
                            onSettings = { screen = "settings" },
                            onImport = openPicker,
                            onAddTomomix = { Gallery.addTomomix(); askNotifications() },
                            onLink = { linkFor = Gallery.current() },
                            onFriends = { screen = "friends" },
                            onRecord = { recordFor = it },
                            onPremium = ::openPremium,
                        )
                    }
                }
                val blockedImport = importStep as? ImportStep.Blocked
                val importNeedsPremium = blockedImport != null && !Premium.isPremium
                if (showPremium || importNeedsPremium) {
                    PremiumDialog(this@MainActivity) {
                        showPremium = false
                        if (importNeedsPremium) importStep = null
                    }
                } else {
                    ImportDialogs(
                        importStep,
                        onPick = { d, rom -> importStep = Importer.confirmOrBlock(rom, d) },
                        onAddAnother = { d, rom -> importStep = Importer.addAnother(rom, d) },
                        onInstall = { d, rom ->
                            importStep = null
                            scope.launch { Gallery.stopForReplace(d); Importer.install(rom, d); Gallery.deviceImported(d); askNotifications() }
                        },
                        onDismiss = { importStep = null },
                    )
                }
                // First press on built-in handheld controls: one-press face layout check.
                val checkId by GamepadInput.layoutCheck.collectAsState()
                GamepadInput.device(checkId)?.let { d ->
                    LayoutCheckDialog(d, firstTime = true) { GamepadInput.dismissLayoutCheck() }
                }
                // A tapped invite link: open Connect on a Tama that can answer
                // it (the one on screen if it can), which joins.
                val invite by com.fluorescente.tomomix.core.OnlineLink.pending.collectAsState()
                LaunchedEffect(invite) {
                    val inv = invite ?: return@LaunchedEffect
                    val link = com.fluorescente.tomomix.core.NearbyLink
                    fun fits(d: com.fluorescente.tomomix.core.TamaDevice) =
                        link.supports(d) && (inv.modelId == null || link.canLink(d.modelID, inv.modelId))
                    val current = Gallery.current() as? com.fluorescente.tomomix.core.TamaController
                    val other = Gallery.owned.value.firstOrNull { fits(it) }
                    screen = "gallery"
                    when {
                        current != null && fits(current.device) -> linkFor = current
                        other != null -> { Gallery.select(other.id); linkFor = Gallery.current() }
                        else -> {
                            com.fluorescente.tomomix.core.OnlineLink.dropPending(
                                tr(R.string.you_got_an_invite_to_connect_but_none_of))
                            if (current != null && link.supports(current.device)) linkFor = current
                        }
                    }
                }
                FriendsEffects(onOpen = { linkFor = null; recordFor = null; screen = "friends" }) { controller ->
                    recordFor = null
                    screen = "gallery"
                    linkFor = controller
                }
                linkFor?.let { LinkSheet(it) { linkFor = null } }
                recordFor?.let { RecordSheet(it) { recordFor = null } }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SHOW_PREMIUM, showPremium)
    }

    /** Home or Recents, not a picker or the paywall this app opened itself. */
    private var leftByUser = false
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        leftByUser = true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openTappedDevice(intent)
        openInviteLink(intent)
    }

    /** A friend's internet-play invite link (OnlineLink); taken once. */
    private fun openInviteLink(intent: Intent?) {
        val uri = intent?.data ?: return
        intent.data = null
        if (com.fluorescente.tomomix.core.OnlineLink.handleDevRelay(uri) || com.fluorescente.tomomix.core.Friends.handleDevLink(uri)) return
        com.fluorescente.tomomix.core.Friends.numberIn(uri)?.let { com.fluorescente.tomomix.core.Friends.pendingNumber = it; return }
        com.fluorescente.tomomix.core.OnlineLink.invite(uri)?.let { com.fluorescente.tomomix.core.OnlineLink.receivedInvite(it) }
    }

    /**
     * A tapped widget or notification names one Tama (by its own id, not
     * its model): show that page. Taken once, so turning the phone or the
     * app coming back later doesn't jump back to it.
     */
    private fun openTappedDevice(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_DEVICE) ?: return
        intent.removeExtra(EXTRA_DEVICE)
        if (Gallery.owned.value.any { it.id == id }) Gallery.select(id)
    }
}

/** Friends' ties to the play screen (iOS FriendsOnGallery): what is being played, a tapped friend link, and an accepted
 *  invitation turning into a connection. */
@androidx.compose.runtime.Composable
private fun FriendsEffects(onOpen: () -> Unit, onConnect: (PageController) -> Unit) {
    val friends = com.fluorescente.tomomix.core.Friends
    val online = com.fluorescente.tomomix.core.OnlineLink
    val nearby = com.fluorescente.tomomix.core.NearbyLink
    val selected by Gallery.selected.collectAsState()
    LaunchedEffect(selected) { friends.pageShown(Gallery.current()?.device?.modelID) }
    // A connection moves to the Tama the player settles on, not to those swiped past; at once if its own was deleted.
    val controllers by Gallery.controllersVersion.collectAsState()
    LaunchedEffect(selected, controllers) {
        val connected = com.fluorescente.tomomix.core.FriendScreen.state.value.device
        if (connected == null || Gallery.owned.value.any { it.id == connected.id }) kotlinx.coroutines.delay(1500)
        Gallery.current()?.let { online.pageShown(it); nearby.pageShown(it) }
    }
    val phase by online.phase.collectAsState()
    val near by nearby.phase.collectAsState()
    val busy = phase is com.fluorescente.tomomix.core.OnlineLink.Phase.Connected || phase is com.fluorescente.tomomix.core.OnlineLink.Phase.Reconnecting ||
        near is com.fluorescente.tomomix.core.NearbyLink.Phase.Connected
    LaunchedEffect(busy) { friends.connected(busy) }
    LaunchedEffect(phase) {
        val code = (phase as? com.fluorescente.tomomix.core.OnlineLink.Phase.WaitingForFriend)?.code
        val invite = online.friendInvite
        if (code != null && invite != null) friends.opened(code, invite)
    }
    LaunchedEffect(friends.pendingNumber) { if (friends.pendingNumber != null) onOpen() }
    LaunchedEffect(friends.link) {
        val step = friends.link ?: return@LaunchedEffect
        friends.link = null
        if (Gallery.owned.value.none { it.id == step.deviceId }) return@LaunchedEffect
        Gallery.select(step.deviceId)
        val controller = Gallery.current() as? com.fluorescente.tomomix.core.TamaController ?: return@LaunchedEffect
        nearby.stop()
        if (step.code == null) online.inviteFriend(controller, step.friend, step.invite) else online.join(step.code, controller, step.friend)
        onConnect(controller)
    }
}
