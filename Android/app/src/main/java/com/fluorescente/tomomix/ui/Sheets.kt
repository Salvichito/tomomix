package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.core.PageController
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkSheet(c: PageController, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tc = c as? com.fluorescente.tomomix.core.TamaController
    val link = com.fluorescente.tomomix.core.NearbyLink
    val phase by link.phase.collectAsState()
    val peers by link.peers.collectAsState()
    var denied by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (com.fluorescente.tomomix.core.OnlineLink.phase.value != com.fluorescente.tomomix.core.OnlineLink.Phase.Idle) return@rememberLauncherForActivityResult
        if (r.values.all { it } && tc != null) link.start(ctx, tc) else denied = true
    }
    val online = com.fluorescente.tomomix.core.OnlineLink
    val onlinePhase by online.phase.collectAsState()
    val local by com.fluorescente.tomomix.core.LocalLink.pair.collectAsState()
    // Opened for a tapped invite link (or one arrived while open): answer
    // it instead of looking nearby.
    val pendingInvite by online.pending.collectAsState()
    androidx.compose.runtime.LaunchedEffect(pendingInvite, tc) {
        if (tc != null && !tc.device.isStation && pendingInvite != null) {
            link.stop()
            online.acceptPending(tc)
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (tc != null && online.pending.value != null) {
            // answered above
        } else if (tc != null && !tc.device.isStation && phase !is com.fluorescente.tomomix.core.NearbyLink.Phase.Connected &&
            phase !is com.fluorescente.tomomix.core.NearbyLink.Phase.Reconnecting &&
            local == null && online.phase.value == com.fluorescente.tomomix.core.OnlineLink.Phase.Idle) ask.launch(link.permissions())
    }
    // Connected: out of the way, the Tama is what matters now. Opened to look
    // at a connection (the badge, or the "?" beside the friend's screen), it stays.
    val connected = phase is com.fluorescente.tomomix.core.NearbyLink.Phase.Connected || onlinePhase is com.fluorescente.tomomix.core.OnlineLink.Phase.Connected
    val openedConnected = androidx.compose.runtime.remember {
        connected || phase is com.fluorescente.tomomix.core.NearbyLink.Phase.Reconnecting || onlinePhase is com.fluorescente.tomomix.core.OnlineLink.Phase.Reconnecting
    }
    androidx.compose.runtime.LaunchedEffect(connected) {
        if (connected && !openedConnected) { link.sheetClosed(); onDismiss() }
    }
    ModalBottomSheet({ link.sheetClosed(); online.sheetClosed(); onDismiss() }) {
        Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState())
            .padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            Text(tr(R.string.connect_2), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 12.dp))
            val near = phase
            val two = local
            when {
                two != null -> LinkedContent(two.other.title, two.connected) { com.fluorescente.tomomix.core.LocalLink.stop(); onDismiss() }
                // While connected, from any page: the connection may be with another one of these.
                near is com.fluorescente.tomomix.core.NearbyLink.Phase.Connected -> LinkedContent(near.name) { link.stop(); onDismiss() }
                near is com.fluorescente.tomomix.core.NearbyLink.Phase.Reconnecting ->
                    LinkStatusCard(tr(R.string.reconnecting_to_x, near.name), linkedTitle(c), connected = false) { link.stop(); onDismiss() }
                onlinePhase is com.fluorescente.tomomix.core.OnlineLink.Phase.Connected ||
                    onlinePhase is com.fluorescente.tomomix.core.OnlineLink.Phase.Reconnecting -> OnlineContent(c, onDismiss)
                // A station connects with the player's own toys only, never another phone.
                tc != null && tc.device.isStation -> {
                    if (com.fluorescente.tomomix.core.LocalLink.partners(tc.device).isEmpty()) Text(tr(if (tc.device.isDesigner) R.string.designer_needs_toy else R.string.station_needs_toy,
                        com.fluorescente.tomomix.core.Catalog.findModel(if (tc.device.modelID == "station-idl") "idl" else "ps")?.title ?: ""))
                    OnThisPhone(tc, onDismiss)
                }
                tc == null || !link.supports(tc.device) -> Text(tr(R.string.this_device_can_t_connect_to_another_pho))
                onlinePhase != com.fluorescente.tomomix.core.OnlineLink.Phase.Idle -> OnlineContent(tc, onDismiss)
                denied -> {
                    OnThisPhone(tc, onDismiss)
                    Text(tr(R.string.connect_nearby_needs_permission_to_find))
                    FarAway(tc)
                }
                else -> when (val p = phase) {
                    is com.fluorescente.tomomix.core.NearbyLink.Phase.Connecting -> Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(tr(R.string.connecting_to_x, p.name), modifier = Modifier.padding(start = 12.dp))
                    }
                    is com.fluorescente.tomomix.core.NearbyLink.Phase.Failed -> {
                        OnThisPhone(tc, onDismiss)
                        Text(p.message, color = MaterialTheme.colorScheme.error)
                        FarAway(tc)
                    }
                    else -> {
                        OnThisPhone(tc, onDismiss)
                        Text(tr(R.string.nearby), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 4.dp))
                        if (peers.isEmpty()) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(tr(R.string.looking_for_devices_nearby), modifier = Modifier.padding(start = 12.dp))
                        }
                        peers.forEach { peer ->
                            TomoListItem(
                                headlineContent = { Text(peer.name) },
                                supportingContent = {
                                    val title = com.fluorescente.tomomix.core.Catalog.findModel(peer.deviceId)?.title ?: peer.deviceId
                                    Text(if (peer.compatible) title else tr(R.string.x_can_t_connect_with_this_device, title))
                                },
                                modifier = Modifier.clickable(enabled = peer.compatible) { link.connect(peer) },
                            )
                        }
                        Text(tr(R.string.ask_your_friend_to_open_connect_on_their),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp))
                        FarAway(tc)
                    }
                }
            }
        }
    }
}

/** The player's own toys this one can connect with, right here ([com.fluorescente.tomomix.core.LocalLink]). */
@Composable
private fun OnThisPhone(tc: com.fluorescente.tomomix.core.TamaController, onDismiss: () -> Unit) {
    val local = com.fluorescente.tomomix.core.LocalLink
    val owned by com.fluorescente.tomomix.core.Gallery.owned.collectAsState()
    val toys = androidx.compose.runtime.remember(owned, tc) { local.partners(tc.device) }
    if (toys.isEmpty()) return
    Text(tr(R.string.on_this_device), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 4.dp))
    toys.forEach { d ->
        val state by com.fluorescente.tomomix.core.Gallery.controller(d).state.collectAsState()
        TomoListItem(
            headlineContent = { Text(d.title) },
            supportingContent = if (state.paused) ({ Text(tr(R.string.paused)) }) else null,
            modifier = Modifier.clickable(enabled = !state.paused) { local.start(tc, d); onDismiss() },
        )
    }
    Spacer(Modifier.size(20.dp))
}

/** "Far away": invite a friend anywhere, or answer their code. Both free. */
@Composable
private fun FarAway(tc: com.fluorescente.tomomix.core.TamaController) {
    val online = com.fluorescente.tomomix.core.OnlineLink
    val notice by online.notice.collectAsState()
    var joining by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    Text(tr(R.string.far_away), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
    TomoListItem(
        headlineContent = { Text(tr(R.string.invite_a_friend)) },
        leadingContent = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Public, null) },
        modifier = Modifier.clickable {
            com.fluorescente.tomomix.core.NearbyLink.stop()
            online.inviteFriend(tc)
        },
    )
    TomoListItem(
        headlineContent = { Text(tr(R.string.join_with_code_2)) },
        leadingContent = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Tag, null) },
        modifier = Modifier.clickable { joining = true },
    )
    Text(tr(R.string.for_a_friend_who_isn_t_close_by_on_andro),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(top = 6.dp)) }
    if (joining) {
        var typed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { joining = false },
            title = { Text(tr(R.string.join_with_code)) },
            text = {
                Column {
                    Text(tr(R.string.type_the_6_letter_code_from_your_friend))
                    androidx.compose.material3.OutlinedTextField(typed, { typed = it.uppercase().take(8) },
                        singleLine = true, placeholder = { Text("ABCDEF") },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                        modifier = Modifier.padding(top = 12.dp))
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(enabled = online.normalizedCode(typed) != null, onClick = {
                    joining = false
                    com.fluorescente.tomomix.core.NearbyLink.stop()
                    online.join(typed, tc)
                }) { Text(tr(R.string.join)) }
            },
            dismissButton = { androidx.compose.material3.TextButton({ joining = false }) { Text(tr(R.string.cancel)) } },
        )
    }
}

/** Who this Tama is connected to (or waiting to get back), with Disconnect in the same card. */
@Composable
private fun LinkStatusCard(status: String, deviceTitle: String, connected: Boolean, onDisconnect: () -> Unit) {
    androidx.compose.material3.Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            if (connected) androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.CheckCircle, null,
                Modifier.size(24.dp), tint = androidx.compose.ui.graphics.Color(0xFF34C759))
            else androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            Column(Modifier.padding(start = 16.dp)) {
                Text(status, style = MaterialTheme.typography.titleMedium)
                Text(deviceTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        androidx.compose.material3.TextButton(onDisconnect, Modifier.fillMaxWidth()) {
            Text(tr(R.string.disconnect), color = MaterialTheme.colorScheme.error)
        }
    }
}

/** The connected toy, which the player may have changed since this sheet opened. */
@Composable
private fun linkedTitle(c: PageController): String {
    val state by com.fluorescente.tomomix.core.FriendScreen.state.collectAsState()
    return (state.device ?: c.device).title
}

/** Who this phone is connected to, and what to do with the two toys there are now. */
@Composable
private fun LinkedContent(name: String, connected: Boolean = true, onDisconnect: () -> Unit) {
    val state by com.fluorescente.tomomix.core.FriendScreen.state.collectAsState()
    val device = state.device ?: return
    LinkStatusCard(tr(if (connected) R.string.connected_to_x else R.string.connecting_to_x, name), device.title, connected, onDisconnect)
    if (!state.fits) {
        Text(tr(R.string.devices_don_t_match), color = noMatchColor(), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 16.dp))
        return
    }
    Text(tr(if (state.local?.let { hasSmallButtons(it) } == true) R.string.both_are_on_play_the_small_one else if (state.local != null) R.string.both_are_on_tap_the_small_screen else R.string.your_devices_can_now_see_each_other_as_i),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp))
    Text(tr(R.string.what_to_do_now), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
    linkSteps(device.modelID, state.friendModel).forEachIndexed { i, step ->
        Row(Modifier.padding(vertical = 4.dp)) {
            Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 12.dp))
            Text(step, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** An internet connection in progress or made (OnlineLink). */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.OnlineContent(tc: PageController, onDismiss: () -> Unit) {
    val online = com.fluorescente.tomomix.core.OnlineLink
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val phase by online.phase.collectAsState()
    // From the friends list there is nothing to share: they're on their way.
    val friend = online.friendName
    val p = phase
    when {
        p is com.fluorescente.tomomix.core.OnlineLink.Phase.WaitingForFriend && friend == null -> {
            Text(p.code, style = MaterialTheme.typography.displayMedium.copy(
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, letterSpacing = androidx.compose.ui.unit.TextUnit(6f, androidx.compose.ui.unit.TextUnitType.Sp)),
                modifier = Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally).padding(vertical = 8.dp))
            Row(Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(tr(R.string.waiting_for_your_friend), modifier = Modifier.padding(start = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(tr(R.string.send_your_friend_the_link_when_they_tap),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
            androidx.compose.material3.Button({
                val url = online.inviteUrl(p.code, tc.device.modelID)
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_TEXT, tr(R.string.let_s_connect_our_tamas_in_tomomix_tap_t, p.code, url))
                ctx.startActivity(android.content.Intent.createChooser(send, tr(R.string.send_invite_link_2)))
            }, Modifier.fillMaxWidth()) { Text(tr(R.string.send_invite_link)) }
            androidx.compose.material3.OutlinedButton({
                val clip = ctx.getSystemService(android.content.ClipboardManager::class.java)
                clip?.setPrimaryClip(android.content.ClipData.newPlainText(tr(R.string.tomomix_code), p.code))
            }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text(tr(R.string.copy_code)) }
            androidx.compose.material3.TextButton({ online.stop() }, Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(tr(R.string.cancel_invite), color = MaterialTheme.colorScheme.error)
            }
        }
        p is com.fluorescente.tomomix.core.OnlineLink.Phase.Connected -> {
            LinkedContent(p.name) { online.stop(); onDismiss() }
        }
        p is com.fluorescente.tomomix.core.OnlineLink.Phase.Reconnecting ->
            LinkStatusCard(tr(R.string.reconnecting_to_x, p.name), linkedTitle(tc), connected = false) { online.stop(); onDismiss() }
        else -> Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(if (friend != null) tr(R.string.friends_connecting_x, friend) else if (p == com.fluorescente.tomomix.core.OnlineLink.Phase.Opening) tr(R.string.making_an_invite) else tr(R.string.connecting_over_the_internet),
                modifier = Modifier.padding(start = 12.dp))
            Spacer(Modifier.weight(1f))
            androidx.compose.material3.TextButton({ online.stop() }) { Text(tr(R.string.cancel)) }
        }
    }
}

/**
 * What to press on this Tama, given what is on the other end (iOS
 * NearbyLinkView.steps): each model's connection menu is laid out differently.
 */
private fun linkSteps(deviceId: String, peerDeviceId: String?): List<String> {
    val open = tr(R.string.link_step_on_both_devices_press_a_4)
    val start = tr(R.string.when_both_screens_show_two_hearts_one_of)
    val meetsOn = com.fluorescente.tomomix.core.Catalog.find(deviceId)?.family == com.fluorescente.tomomix.core.Family.T18
    return when {
        deviceId == "station-designer" && peerDeviceId == deviceId -> listOf(
            tr(R.string.designer_step_both),
            tr(R.string.designer_step_sides),
            tr(R.string.designer_step_start),
        )
        "station-designer" in listOf(deviceId, peerDeviceId) -> listOf(
            tr(R.string.designer_step_give),
            tr(R.string.station_step_heart),
            tr(R.string.designer_step_receive),
        )
        deviceId.startsWith("station-") || peerDeviceId?.startsWith("station-") == true -> listOf(
            tr(R.string.station_step_choose),
            tr(R.string.station_step_heart),
            tr(R.string.station_step_pick),
        )
        com.fluorescente.tomomix.core.NearbyLink.meetsWithMix(deviceId, peerDeviceId) -> listOf(
            open,
            tr(R.string.meets_mix_step_menus),
            tr(R.string.meets_mix_step_mix),
            tr(R.string.meets_mix_step_meets),
        )
        deviceId == "tamago" -> listOf(
            tr(R.string.link_step_on_both_tama_gos_press),
            tr(R.string.choose_tama_go_with_b_then_game_or_visit),
            tr(R.string.when_both_screens_show_stand_by_one_of_y),
        )
        deviceId == "tamagotchi-friends" -> listOf(
            tr(R.string.link_step_on_both_friends_press_a),
            tr(R.string.choose_bff_bump_visit_bump_or_exchange),
            tr(R.string.one_of_you_takes_the_right_half_of_the_heart),
            tr(R.string.within_30_seconds_the_other_takes_the_left_half),
        )
        deviceId == "4u" || deviceId == "4u-plain" -> listOf(
            tr(R.string.link_step_only_one_uses_the_menu_4u),
            tr(R.string.choose_greeting_or_tamagotchi_4u),
            tr(R.string.the_other_device_joins_by_itself_4u),
            tr(R.string.to_propose_4u),
        )
        deviceId == "connection-v3" -> listOf(
            tr(R.string.link_step_on_both_devices_press_a_3),
            tr(R.string.choose_v3_to_v3_the_first_option_with_b),
            tr(R.string.when_both_screens_show_standby_one_of_yo),
        )
        deviceId == "uratama" -> listOf(
            tr(R.string.link_step_on_both_devices_press_a_3), tr(R.string.choose_uratama_the_first_option_with_b), start,
        )
        deviceId.startsWith("digimon-") -> listOf(
            tr(R.string.link_step_on_both_devices_press_a_2),
            tr(R.string.when_both_screens_show_the_battle_screen),
            tr(R.string.watch_the_battle_both_screens_show_who_w),
        )
        deviceId.startsWith("some-") -> listOf(open, tr(R.string.choose_tamagotchi_some), start)
        meetsOn -> listOf(
            tr(R.string.link_step_on_both_devices_press_a),
            tr(R.string.choose_tamagotchi_with_b_then_playdate_g),
            tr(R.string.when_both_screens_show_waiting_one_of_yo),
        )
        deviceId == "mix" -> listOf(open, tr(R.string.choose_mix_the_first_option_with_b), tr(R.string.choose_play_the_first_option_with_b), start)
        deviceId == "smart" -> listOf(
            tr(R.string.link_step_smart_connect),
            tr(R.string.one_of_you_taps_listen),
            tr(R.string.keep_both_on_screen_smart),
        )
        deviceId.startsWith("pix") -> listOf(
            tr(R.string.link_step_pix_playdate),
            tr(R.string.one_of_you_chooses_visit_pix),
            tr(R.string.the_other_chooses_invite_pix),
            tr(R.string.bring_the_visitor_home_pix),
            tr(R.string.gifts_work_the_same_way_pix),
        )
        // The menu of the iD side names the older toy it meets.
        (deviceId == "id" || deviceId == "id-melody") && peerDeviceId == "plus-color" ->
            listOf(open, tr(R.string.press_a_once_to_move_to_plus_color), start)
        (deviceId == "id" || deviceId == "id-melody") && peerDeviceId == "plus-color-hexa" ->
            listOf(open, tr(R.string.press_a_twice_to_move_to_hexagontchi), start)
        deviceId == "idl" && peerDeviceId == "plus-color" ->
            listOf(open, tr(R.string.press_a_twice_to_move_to_plus_color), start)
        deviceId == "plus-color" -> listOf(open, tr(R.string.choose_tama_color_the_first_option_with_b), start)
        deviceId == "plus-color-hexa" -> if (peerDeviceId == "plus-color")
            listOf(open, tr(R.string.press_a_once_to_move_to_tama_color), start)
        else listOf(open, tr(R.string.choose_hexagontchi_the_first_option_with_b), start)
        deviceId == "id" || deviceId == "id-melody" -> listOf(open, tr(R.string.choose_id_the_first_option_with_b), start)
        deviceId == "idl" -> if (peerDeviceId == "id" || peerDeviceId == "id-melody")
            listOf(open, tr(R.string.press_a_once_to_move_to_id_then_press_b), start)
        else listOf(open, tr(R.string.choose_idl_the_first_option_with_b), tr(R.string.choose_play_the_first_option_with_b), start)
        deviceId == "ps" -> if (peerDeviceId == "idl")
            listOf(open, tr(R.string.press_a_once_to_move_to_idl_then_press_b), tr(R.string.choose_play_the_first_option_with_b), start)
        else listOf(
            open,
            tr(R.string.choose_p_s_then_play_the_first_option_bo),
            tr(R.string.one_of_you_chooses_go_visit_the_other_ch),
            tr(R.string.whoever_invited_presses_b_when_their_scr),
        )
        else -> listOf(open, tr(R.string.both_choose_the_first_option_in_the_list), start)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordSheet(c: PageController, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val recorder = androidx.compose.runtime.remember { VideoRecorder(c, c.device.title) }
    var state by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("recording") }
    var seconds by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        recorder.start(scope, ctx)
        while (state == "recording") {
            kotlinx.coroutines.delay(250)
            seconds = recorder.seconds
            if (seconds >= 120) break // two minutes at most
        }
        if (state == "recording") { state = "saving"; state = if (recorder.stop(ctx)) "saved" else "failed" }
    }
    fun finish() {
        if (state == "recording") scope.launch { state = "saving"; state = if (recorder.stop(ctx)) "saved" else "failed" }
        else onDismiss()
    }
    ModalBottomSheet({ finish() }) {
        Column(Modifier.fillMaxWidth().padding(24.dp).navigationBarsPadding(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            Text(when (state) { "recording" -> tr(R.string.recording); "saving" -> tr(R.string.saving); "saved" -> tr(R.string.saved_to_movies); else -> tr(R.string.couldn_t_save_the_video) },
                style = MaterialTheme.typography.headlineSmall)
            Text(String.format(java.util.Locale.US, "%d:%02d", seconds / 60, seconds % 60), style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.padding(vertical = 12.dp))
            androidx.compose.material3.Button(onClick = { finish() }, enabled = state != "saving") {
                Text(if (state == "recording") tr(R.string.stop) else tr(R.string.done))
            }
        }
    }
}

/** Lets the player put the Tamas in a new page order (iOS ReorderTamasView). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReorderSheet(onDismiss: () -> Unit) {
    val owned by com.fluorescente.tomomix.core.Gallery.owned.collectAsState()
    ModalBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 16.dp).navigationBarsPadding()) {
            Text(tr(R.string.rearrange_devices), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            owned.forEachIndexed { i, d ->
                TomoListItem(
                    headlineContent = { Text(d.title) },
                    trailingContent = {
                        Row {
                            androidx.compose.material3.IconButton({ com.fluorescente.tomomix.core.Gallery.move(i, i - 1) }, enabled = i > 0) {
                                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.KeyboardArrowUp, tr(R.string.move_up))
                            }
                            androidx.compose.material3.IconButton({ com.fluorescente.tomomix.core.Gallery.move(i, i + 1) }, enabled = i < owned.size - 1) {
                                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.KeyboardArrowDown, tr(R.string.move_down))
                            }
                        }
                    },
                    colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                )
            }
        }
    }
}
