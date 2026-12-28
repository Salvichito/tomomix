package com.fluorescente.tomomix.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.Catalog
import com.fluorescente.tomomix.core.FriendPerson
import com.fluorescente.tomomix.core.Friends
import com.fluorescente.tomomix.core.FriendsException
import com.fluorescente.tomomix.core.FriendsState
import com.fluorescente.tomomix.core.NearbyLink
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.core.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The pages inside Friends. */
internal sealed interface FriendsPage {
    data object Home : FriendsPage
    data object Create : FriendsPage
    data object LinkHere : FriendsPage
    data object Restore : FriendsPage
    data object Add : FriendsPage
    data object Profile : FriendsPage
    data object Edit : FriendsPage
    data object Pair : FriendsPage
    data object Recovery : FriendsPage
    data object Blocked : FriendsPage
    data object Rules : FriendsPage
    data class Friend(val person: FriendPerson) : FriendsPage

    val title: String get() = tr(when (this) {
        Home -> R.string.friends_title
        Create -> R.string.friends_create
        LinkHere -> R.string.friends_link_existing
        Restore -> R.string.friends_restore
        Add -> R.string.friends_add
        Profile -> R.string.friends_my_profile
        Edit -> R.string.friends_edit
        Pair -> R.string.friends_link_another
        Recovery -> R.string.friends_recovery
        Blocked -> R.string.friends_blocked
        Rules -> R.string.friends_rules_link
        is Friend -> return person.name
    })
}

/** ⋯ > Friends (iOS FriendsView): the list, or setting it up the first time. Optional, free, without accounts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FriendsScreen(current: TamaDevice?, onBack: () -> Unit) {
    var pages by remember { mutableStateOf(listOf<FriendsPage>(FriendsPage.Home)) }
    val page = pages.last()
    val open: (FriendsPage) -> Unit = { pages = pages + it }
    val back: () -> Unit = { if (pages.size > 1) pages = pages.dropLast(1) else onBack() }
    BackHandler(pages.size > 1) { back() }
    val draft = remember(page) { if (page == FriendsPage.Edit) Friends.state?.me?.let(::ProfileDraft) else null }
    val saving = rememberFriendsCall()

    // Set up, removed, switched off: whatever was open doesn't fit anymore.
    val stage = listOf(Friends.key != null, Friends.isOn)
    var was by remember { mutableStateOf(stage) }
    LaunchedEffect(stage) { if (stage != was) { was = stage; pages = listOf(FriendsPage.Home) } }
    // A tapped friend link, also one from before there was a profile.
    LaunchedEffect(Friends.pendingNumber, Friends.isOn) {
        if (Friends.pendingNumber != null && Friends.isOn) pages = listOf(FriendsPage.Home, FriendsPage.Add)
    }
    // While the list is open it follows who comes and goes.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { Friends.refresh(); delay(30_000) } }
    }
    DisposableEffect(Unit) {
        // Said on the play screen already.
        Friends.outcome = null
        onDispose { Friends.outcome = null; Friends.notice = null; Friends.pendingNumber = null; Friends.justCreated = false }
    }
    // How an invitation of ours ended.
    Friends.outcome?.let { text ->
        AlertDialog({ Friends.outcome = null }, { TextButton({ Friends.outcome = null }) { Text(tr(R.string.ok)) } }, text = { Text(text) })
    }

    // A friend link goes first: this waits until that page is closed.
    if (Friends.justCreated && page != FriendsPage.Add && Friends.pendingNumber == null) {
        FriendsQuestion(tr(R.string.friends_save_code), tr(R.string.friends_save_code_text), tr(R.string.friends_show_recovery),
            { Friends.justCreated = false }, no = tr(R.string.friends_not_now)) { open(FriendsPage.Recovery) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text(page.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                // Editing: discard on the left, save on the right.
                navigationIcon = {
                    IconButton(back) {
                        if (draft != null) Icon(Icons.Rounded.Close, tr(R.string.cancel))
                        else Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back))
                    }
                },
                actions = {
                    if (draft != null) FilledIconButton({ saving.run { draft.save(); back() } }, enabled = !saving.working && draft.nickname.isNotBlank()) {
                        Icon(Icons.Rounded.Check, tr(R.string.friends_save))
                    }
                    if (page == FriendsPage.Home && Friends.isOn) {
                        IconButton({ open(FriendsPage.Add) }) { Icon(Icons.Rounded.PersonAdd, tr(R.string.friends_add)) }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        bottomBar = { RequestBanner(page) },
    ) { pad ->
        // A list of its own per page, so each one starts at the top.
        androidx.compose.runtime.key(page) {
            LazyColumn(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (page) {
                    FriendsPage.Home -> home(current, open)
                    FriendsPage.Create -> item { CreateProfile() }
                    FriendsPage.LinkHere -> item { LinkHere() }
                    FriendsPage.Restore -> item { RestoreProfile() }
                    FriendsPage.Add -> item { AddFriend() }
                    FriendsPage.Profile -> item { MyProfile(open) }
                    FriendsPage.Edit -> item { draft?.let { EditProfile(it) } }
                    FriendsPage.Pair -> item { PairDevice() }
                    FriendsPage.Recovery -> item { RecoveryCode() }
                    FriendsPage.Blocked -> item { BlockedPlayers() }
                    FriendsPage.Rules -> item { FriendsCard { CommunityRules() } }
                    is FriendsPage.Friend -> item { FriendDetail(page.person, current, back) }
                }
            }
        }
    }
}

private fun LazyListScope.home(current: TamaDevice?, open: (FriendsPage) -> Unit) {
    val state = Friends.state
    when {
        Friends.key == null -> item { SetUpFriends(open) }
        state == null -> item { Loading() }
        state.me.status == "suspended" -> item { FriendsCard { Text(tr(R.string.friends_suspended)); DeleteProfileButton() } }
        state.me.status == "rename" -> item { ChooseNewNickname() }
        state.me.disabled -> item {
            FriendsCard {
                Text(tr(R.string.friends_off_text))
                FriendsButton(tr(R.string.friends_turn_on), Modifier.fillMaxWidth().padding(top = 12.dp)) { Friends.turn("disabled", false) }
                DeleteProfileButton()
            }
        }
        else -> list(state, current, open)
    }
}

@Composable
private fun Loading() {
    Column(Modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (Friends.offline) {
            Icon(Icons.Rounded.WifiOff, null)
            Text(tr(R.string.friends_offline_title), style = MaterialTheme.typography.titleMedium)
            Text(tr(R.string.friends_offline_first), textAlign = TextAlign.Center)
        } else CircularProgressIndicator()
    }
}

private fun LazyListScope.list(state: FriendsState, current: TamaDevice?, open: (FriendsPage) -> Unit) {
    item {
        FriendsCard(Modifier.clickable { open(FriendsPage.Profile) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FriendAvatarView(state.me.avatar, size = 52.dp)
                Column(Modifier.padding(start = 14.dp)) {
                    Text(state.me.nickname, style = MaterialTheme.typography.titleMedium)
                    Text(state.me.shownNumber, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.me.appearOffline) Hint(tr(R.string.friends_appearing))
                }
            }
        }
    }
    if (Friends.offline) item {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.WifiOff, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Hint(tr(R.string.friends_offline_text), Modifier.padding(start = 8.dp))
        }
    }
    if (Friends.received.isNotEmpty()) {
        item { FriendsHeading(tr(R.string.friends_invitations)) }
        items(Friends.received, key = { "i" + it.id }) { ReceivedInvite(it, current) }
    }
    if (state.incoming.isNotEmpty()) {
        item { FriendsHeading(tr(R.string.friends_requests)) }
        items(state.incoming, key = { "r" + it.id }) { IncomingRequest(it) }
    }
    item { FriendsHeading(tr(R.string.friends_my_friends)) }
    if (state.friends.isEmpty()) item {
        FriendsCard {
            Text(tr(R.string.friends_empty), Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button({ open(FriendsPage.Add) }, Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp)) { Text(tr(R.string.friends_add)) }
        }
    }
    items(state.friends, key = { "f" + it.id }) { p ->
        FriendsCard(Modifier.clickable { open(FriendsPage.Friend(p)) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FriendAvatarView(p.avatar)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    FriendStatus(p, short = true)
                }
                InviteButton(p, current)
            }
        }
    }
    if (state.outgoing.isNotEmpty()) {
        item { FriendsHeading(tr(R.string.friends_sent)) }
        items(state.outgoing, key = { "o" + it.id }) { p ->
            FriendsCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FriendAvatarView(p.avatar, size = 40.dp)
                    Text(p.name, Modifier.weight(1f).padding(horizontal = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    FriendsButton(tr(R.string.cancel), quiet = true) { Friends.dropRequest(p) }
                }
            }
        }
    }
}

// ---- Pieces ----

@Composable
internal fun FriendsCard(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).then(modifier), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
internal fun FriendsHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp).semantics { heading() })
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = color)
}

/** A call to the server from a tap: whether it's under way, and what went wrong. */
internal class FriendsCall(private val scope: kotlinx.coroutines.CoroutineScope) {
    var working by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null)
    fun run(action: suspend () -> Unit) {
        if (working) return
        working = true
        scope.launch {
            try { action() } catch (e: FriendsException) { problem = e.text } finally { working = false }
        }
    }
}

@Composable
internal fun rememberFriendsCall(): FriendsCall {
    val scope = rememberCoroutineScope()
    val call = remember { FriendsCall(scope) }
    call.problem?.let { text ->
        AlertDialog(onDismissRequest = { call.problem = null }, text = { Text(text) },
            confirmButton = { TextButton({ call.problem = null }) { Text(tr(R.string.ok)) } })
    }
    return call
}

/** A button for a call to the server: it waits, and says what went wrong. */
@Composable
internal fun FriendsButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, quiet: Boolean = false, action: suspend () -> Unit) {
    val call = rememberFriendsCall()
    val content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        if (call.working) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(text)
    }
    if (quiet) OutlinedButton({ call.run(action) }, modifier, enabled && !call.working, content = content)
    else Button({ call.run(action) }, modifier, enabled && !call.working, content = content)
}

/** A question with a yes; the yes may call the server. */
@Composable
internal fun FriendsQuestion(title: String, text: String?, yes: String, onDismiss: () -> Unit, danger: Boolean = false, no: String = tr(R.string.cancel), onYes: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        confirmButton = {
            TextButton({ onDismiss(); onYes() }) { Text(yes, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) }
        },
        dismissButton = { TextButton(onDismiss) { Text(no) } },
    )
}

/** Without "Tamagotchi", except where the rest reads like something else next to a friend's name ("Friends", "On"). */
private fun shortToy(toy: String): String {
    val rest = toy.removePrefix("Tamagotchi ")
    return when {
        rest == toy -> toy
        rest == "(Original)" -> "Original"
        rest == "Friends" || rest.startsWith("On (") -> "Tama $rest"
        else -> rest
    }
}

/** "Playing Tamagotchi P's", with its dot. [short]: only "P's" for who is online, as the Connect button takes most of the row. */
@Composable
internal fun FriendStatus(p: FriendPerson, short: Boolean = false) {
    val toy = p.model?.let { Catalog.findModel(it)?.modelTitle }
    // An old list can't say who is online now.
    val state = if (Friends.offline) "offline" else p.state
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(when (state) {
            "online" -> Color(0xFF34C759); "busy" -> Color(0xFFFF9500); else -> Color.Gray.copy(alpha = 0.5f)
        }, CircleShape))
        val playing = toy?.let { tr(R.string.friends_playing, it) }
        Text(when (state) {
            "online" -> if (toy != null && short) shortToy(toy) else playing ?: tr(R.string.friends_online)
            "busy" -> if (toy != null) tr(R.string.friends_busy_x, toy) else tr(R.string.friends_busy)
            else -> if (toy != null) tr(R.string.friends_last_played, toy) else tr(R.string.friends_offline)
        }, Modifier.padding(start = 6.dp).then(if (short && state == "online" && playing != null) Modifier.semantics { contentDescription = playing } else Modifier),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Connect, the countdown while the invitation is open, or the wait after one. */
@Composable
internal fun InviteButton(p: FriendPerson, current: TamaDevice?) {
    @Suppress("UNUSED_VARIABLE") val tick = Friends.tick
    var choosing by remember { mutableStateOf(false) }
    val sent = Friends.sent
    val wait = Friends.cooldown(p)
    val fits = Friends.fitting(p)
    val scope = rememberCoroutineScope()
    when {
        sent != null && sent.invite.friend?.id == p.id -> {
            val label = tr(R.string.friends_cancel_invitation)
            OutlinedButton(Friends::cancelInvite, Modifier.semantics { contentDescription = label }) { Text(tr(R.string.friends_cancel_s, sent.secondsLeft)) }
        }
        wait > 0 -> FilledTonalButton({}, enabled = false) { Text(tr(R.string.friends_connect_s, wait)) }
        p.state == "online" && !Friends.offline ->
            FilledTonalButton({
                if (fits.isEmpty()) Friends.sayCant(p) else choosing = true
                // What they have may have changed.
                scope.launch { Friends.refresh() }
            }, enabled = !Friends.busy && sent == null && Friends.fitting(null).isNotEmpty()) { Text(tr(R.string.friends_connect)) }
    }
    if (choosing) {
        LaunchedEffect(fits.isEmpty()) { if (fits.isEmpty()) { choosing = false; Friends.sayCant(p) } }
        // The Tama on screen, or one for what the friend is playing.
        val suggested = fits.firstOrNull { it.id == current?.id }
            ?: p.model?.let { model -> fits.firstOrNull { NearbyLink.canLink(it.modelID, model) } }
        ChooseTama(tr(R.string.friends_invite_x, p.name), tr(R.string.friends_send_invitation), fits, suggested, { choosing = false }) {
            Friends.invite(p, it)
        }
    }
}

/** Which of my Tamas connects. Only this player sees the list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChooseTama(title: String, action: String, devices: List<TamaDevice>, current: TamaDevice?, onDismiss: () -> Unit,
                       onPick: suspend (TamaDevice) -> Unit) {
    // The list opens at this one; tapping another does not move it. It stays picked, whatever the friend plays meanwhile.
    val opened = remember { (devices.firstOrNull { it.id == current?.id } ?: devices.firstOrNull())?.id }
    var picked by remember { mutableStateOf(opened) }
    val pick = devices.firstOrNull { it.id == picked } ?: devices.firstOrNull { it.id == current?.id } ?: devices.firstOrNull()
    // Fully open: half open would hide the button under a long list.
    ModalBottomSheet(onDismiss, sheetState = rememberFullSheetState()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            FriendsHeading(tr(R.string.friends_play_with))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                devices.forEach { d ->
                    val here = remember { BringIntoViewRequester() }
                    // Once it is laid out.
                    if (d.id == opened) LaunchedEffect(Unit) { withFrameNanos {}; here.bringIntoView() }
                    Row(Modifier.fillMaxWidth().bringIntoViewRequester(here).heightIn(min = 48.dp).selectable(d.id == pick?.id, role = Role.RadioButton) { picked = d.id },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(d.id == pick?.id, null)
                        Text(d.title, Modifier.padding(start = 12.dp))
                    }
                }
            }
            FriendsButton(action, Modifier.fillMaxWidth().padding(top = 12.dp), enabled = pick != null && !Friends.busy) {
                pick?.let { onPick(it) }
                onDismiss()
            }
        }
    }
}

/** An invitation, answered right on it: ✓ connects at once, with the Tama on screen or the one picked in the line below. */
@Composable
private fun ReceivedInvite(open: Friends.OpenInvite, current: TamaDevice?) {
    @Suppress("UNUSED_VARIABLE") val tick = Friends.tick
    val call = rememberFriendsCall()
    val devices = Friends.fitting(open.invite.model)
    var picked by remember(open.id) { mutableStateOf<String?>(null) }
    val pick = devices.firstOrNull { it.id == picked } ?: devices.firstOrNull { it.id == current?.id } ?: devices.firstOrNull()
    val connecting = Friends.isAnswering || call.working
    FriendsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            open.invite.friend?.let { FriendAvatarView(it.avatar) }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(tr(R.string.friends_x_wants, open.name))
                val toy = open.invite.model?.let { Catalog.findModel(it)?.modelTitle }?.let { tr(R.string.friends_playing, it) }
                Hint(if (connecting) tr(R.string.friends_connecting) else listOfNotNull(toy, tr(R.string.x_seconds_short, open.secondsLeft)).joinToString(" · "))
            }
            if (!connecting) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalIconButton({ Friends.decline(open) }) { Icon(Icons.Rounded.Close, tr(R.string.friends_decline)) }
                FilledIconButton({ pick?.let { call.run { Friends.accept(open, it) } } }, enabled = pick != null) {
                    Icon(Icons.Rounded.Check, tr(R.string.friends_accept))
                }
            }
        }
        if (connecting) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
        else if (devices.size > 1) {
            var choosing by remember { mutableStateOf(false) }
            androidx.compose.material3.HorizontalDivider(Modifier.padding(top = 12.dp))
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(R.string.friends_play_with), Modifier.weight(1f))
                Box {
                    TextButton({ choosing = true }) {
                        Text(pick?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.padding(start = 4.dp).size(18.dp))
                    }
                    DropdownMenu(choosing, { choosing = false }) {
                        devices.forEach { d ->
                            DropdownMenuItem({ Text(d.title) }, { picked = d.id; choosing = false },
                                trailingIcon = { if (d.id == pick?.id) Icon(Icons.Rounded.Check, null) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IncomingRequest(p: FriendPerson) {
    FriendsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FriendAvatarView(p.avatar)
            Text(p.name, Modifier.weight(1f).padding(horizontal = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            FriendsButton(tr(R.string.friends_accept)) { Friends.accept(p) }
            RequestMenu(p)
        }
    }
}

/** The other answers to a request. */
@Composable
private fun RequestMenu(p: FriendPerson) {
    var menu by remember { mutableStateOf(false) }
    val asking = remember { mutableStateOf<Asking?>(null) }
    val call = rememberFriendsCall()
    Box {
        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, tr(R.string.more)) }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(tr(R.string.friends_decline)) }, { menu = false; call.run { Friends.dropRequest(p) } })
            DropdownMenuItem({ Text(tr(R.string.friends_block_ask)) }, { menu = false; asking.value = Asking.BLOCK })
            DropdownMenuItem({ Text(tr(R.string.friends_report_ask)) }, { menu = false; asking.value = Asking.REPORT })
        }
    }
    BlockAndReport(p, asking)
}

/** On the pages with one's own QR code (iOS RequestBanner): the request of the friend who just scanned it, answered right there. */
@Composable
private fun RequestBanner(page: FriendsPage) {
    // Being accepted: kept once it's gone from the list.
    var accepted by remember { mutableStateOf<FriendPerson?>(null) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(done) { if (done) { delay(3_000); accepted = null; done = false } }
    // Stays until answered: a newer request, listed first, must not slip under a finger that's about to accept this one.
    var shown by remember { mutableStateOf<String?>(null) }
    val incoming = Friends.state?.incoming.orEmpty()
    val next = accepted ?: incoming.firstOrNull { it.id == shown } ?: incoming.firstOrNull()
    LaunchedEffect(next?.id) { shown = next?.id }
    val person = next?.takeIf { page == FriendsPage.Add || page == FriendsPage.Profile }
    // Kept while it closes.
    var last by remember { mutableStateOf(person) }
    LaunchedEffect(person) { if (person != null) last = person }
    AnimatedVisibility(person != null, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
        val p = person ?: last ?: return@AnimatedVisibility
        Surface(Modifier.navigationBarsPadding().imePadding().padding(16.dp, 8.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp) {
            androidx.compose.runtime.key(p.id) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FriendAvatarView(p.avatar)
                        Text(if (done) tr(R.string.friends_now_friends) else tr(R.string.friends_x_asked, p.name),
                            Modifier.weight(1f).padding(horizontal = 14.dp).semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!done) RequestMenu(p)
                    }
                    if (!done) FriendsButton(tr(R.string.friends_accept), Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        accepted = p
                        try { Friends.accept(p); done = true } finally { if (!done) accepted = null }
                    }
                }
            }
        }
    }
}

internal enum class Asking { BLOCK, REPORT, THANKS }

/** Block and report, the same for a friend and for a request. */
@Composable
private fun BlockAndReport(p: FriendPerson, asking: androidx.compose.runtime.MutableState<Asking?>) {
    val call = rememberFriendsCall()
    val close = { asking.value = null }
    val block = { change: Boolean -> close(); call.run { Friends.block(p, change) } }
    when (asking.value) {
        Asking.BLOCK -> AlertDialog(
            onDismissRequest = close,
            title = { Text(tr(R.string.friends_block_title, p.name)) },
            text = { Text(tr(R.string.friends_block_text)) },
            // Three long answers: one below the other.
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton({ block(false) }) { Text(tr(R.string.friends_block), color = MaterialTheme.colorScheme.error) }
                    TextButton({ block(true) }) { Text(tr(R.string.friends_block_change), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.End) }
                    TextButton(close) { Text(tr(R.string.cancel)) }
                }
            },
        )
        Asking.REPORT -> {
            var reason by remember { mutableStateOf<String?>(null) }
            AlertDialog(
                onDismissRequest = close,
                title = { Text(tr(R.string.friends_report_title, p.name)) },
                text = {
                    Column {
                        Text(tr(R.string.friends_report_what), Modifier.padding(bottom = 8.dp))
                        listOf("nickname" to R.string.friends_r_nickname, "harassment" to R.string.friends_r_harassment, "other" to R.string.friends_r_other).forEach { (id, text) ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(reason == id, role = Role.RadioButton) { reason = id },
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(reason == id, null)
                                Text(tr(text), Modifier.padding(start = 12.dp))
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton({ reason?.let { r -> close(); call.run { Friends.report(p, r); asking.value = Asking.THANKS } } }, enabled = reason != null) {
                        Text(tr(R.string.friends_report_ask).trimEnd('…', ' '))
                    }
                },
                dismissButton = { TextButton(close) { Text(tr(R.string.cancel)) } },
            )
        }
        Asking.THANKS -> AlertDialog(
            onDismissRequest = close,
            text = { Text(tr(R.string.friends_report_thanks)) },
            confirmButton = { TextButton(close) { Text(tr(R.string.done)) } },
            dismissButton = { TextButton({ block(false) }) { Text(tr(R.string.friends_block), color = MaterialTheme.colorScheme.error) } },
        )
        null -> {}
    }
}

@Composable
private fun FriendDetail(person: FriendPerson, current: TamaDevice?, back: () -> Unit) {
    // Follows the list while it's open.
    val now = Friends.state?.friends?.firstOrNull { it.id == person.id }
    LaunchedEffect(now == null) { if (now == null && Friends.state != null) back() }
    val p = now ?: person
    var removing by remember { mutableStateOf(false) }
    val asking = remember { mutableStateOf<Asking?>(null) }
    val call = rememberFriendsCall()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FriendsCard {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FriendAvatarView(p.avatar, size = 96.dp)
                Text(p.name, style = MaterialTheme.typography.headlineSmall)
                FriendStatus(p)
                InviteButton(p, current)
            }
        }
        FriendsCard {
            FriendsLink(tr(R.string.friends_remove), danger = true) { removing = true }
            FriendsLink(tr(R.string.friends_block_ask), danger = true) { asking.value = Asking.BLOCK }
            FriendsLink(tr(R.string.friends_report_ask), danger = true) { asking.value = Asking.REPORT }
        }
    }
    if (removing) FriendsQuestion(tr(R.string.friends_remove_title, p.name), tr(R.string.friends_not_told), tr(R.string.friends_remove),
        { removing = false }, danger = true) { call.run { Friends.unfriend(p) } }
    BlockAndReport(p, asking)
}

/** A row that opens something. */
@Composable
internal fun FriendsLink(text: String, danger: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp),
        contentAlignment = Alignment.CenterStart) {
        Text(text, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * The avatar on the play screen, beside Settings (iOS: top left), which widens for a moment when a friend invites.
 * With Settings > Display > Show Friends Avatar off, only that message shows.
 */
@Composable
internal fun FriendsBarButton(onClick: () -> Unit) {
    val me = Friends.state?.me ?: return
    val capsule = Friends.capsule
    // The button itself is the face's color.
    val avatar = Friends.received.lastOrNull()?.invite?.friend?.avatar ?: me.avatar
    val ink = if (FriendAvatarParts.isDark(avatar.color)) Color.White else Color(0xFF1D173C)
    val label = capsule ?: (Friends.title + if (Friends.hasNews) ", " + tr(R.string.friends_news) else "")
    Box {
        Surface(onClick, Modifier.semantics { contentDescription = label; if (capsule != null) liveRegion = LiveRegionMode.Polite },
            shape = CircleShape, color = FriendAvatarParts.colors[avatar.color] ?: FriendAvatarParts.colors.values.first(), contentColor = ink) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Rounded like a colored button (iOS: Liquid Glass), but not while it's a wide capsule.
                FriendAvatarView(avatar, if (capsule == null) Modifier.buttonDome(false) else Modifier, size = 40.dp, faceOnly = true)
                AnimatedVisibility(capsule != null) {
                    // Kept while it closes.
                    var text by remember { mutableStateOf(capsule.orEmpty()) }
                    if (capsule != null) text = capsule
                    Text(text, Modifier.padding(start = 4.dp, end = 14.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (capsule == null) FriendsBadge(Modifier.align(Alignment.TopEnd))
    }
}

/** On the avatar: how many friends are online, in green. Red when a request or an invitation waits, with or without
 *  someone online. */
@Composable
private fun FriendsBadge(modifier: Modifier) {
    val count = Friends.onlineCount ?: 0
    if (count > 0) Badge(modifier.offset(x = 4.dp, y = (-4).dp), containerColor = if (Friends.hasNews) Color(0xFFD70015) else Color(0xFF148C3D),
        contentColor = Color.White) { Text("$count") }
    else if (Friends.hasNews) FriendsDot(modifier)
}

@Composable
internal fun FriendsDot(modifier: Modifier = Modifier) { Box(modifier.size(10.dp).background(Color(0xFFFF3B30), CircleShape)) }
