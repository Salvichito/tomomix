package com.fluorescente.tomomix.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.FoundProfile
import com.fluorescente.tomomix.core.FriendAvatar
import com.fluorescente.tomomix.core.FriendDevice
import com.fluorescente.tomomix.core.FriendPerson
import com.fluorescente.tomomix.core.Friends
import com.fluorescente.tomomix.core.FriendsException
import com.fluorescente.tomomix.core.FriendsMe
import com.fluorescente.tomomix.core.tr
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import java.text.BreakIterator

// Friends: setting up a profile, and everything about one's own (iOS FriendsProfileView.swift).

/** Characters as people count them: an emoji family is one. */
private fun characters(text: String): List<Int> {
    val it = BreakIterator.getCharacterInstance().apply { setText(text) }
    return generateSequence { it.next().takeIf { end -> end != BreakIterator.DONE } }.toList()
}

/** A nickname field with its counter. Never filled in for the player. */
@Composable
private fun NicknameField(nickname: String, onChange: (String) -> Unit) {
    OutlinedTextField(nickname, { new -> characters(new).let { onChange(if (it.size > 16) new.take(it[15]) else new) } }, Modifier.fillMaxWidth(),
        label = { Text(tr(R.string.friends_nickname)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        supportingText = { Text("${characters(nickname).size}/16", Modifier.fillMaxWidth(), textAlign = TextAlign.End) })
}

@Composable
private fun AvatarEditor(avatar: FriendAvatar, onChange: (FriendAvatar) -> Unit) {
    @Composable
    fun row(title: Int, names: Collection<String>, chosen: String, with: (String) -> FriendAvatar) {
        val label = tr(title)
        Hint(label, Modifier.padding(top = 10.dp, bottom = 4.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            names.forEachIndexed { i, name ->
                Box(Modifier.clip(CircleShape).border(2.5.dp, if (name == chosen) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape)
                    .selectable(name == chosen, role = Role.RadioButton) { onChange(with(name)) }
                    .semantics { contentDescription = "$label ${i + 1}" }.padding(5.dp)) { FriendAvatarView(with(name), size = 44.dp) }
            }
        }
    }
    FriendAvatarView(avatar, Modifier.padding(bottom = 4.dp), size = 110.dp)
    Column(Modifier.fillMaxWidth()) {
        row(R.string.friends_color, FriendAvatarParts.colors.keys, avatar.color) { avatar.copy(color = it) }
        row(R.string.friends_eyes, FriendAvatarParts.eyes.keys, avatar.eyes) { avatar.copy(eyes = it) }
        row(R.string.friends_nose, FriendAvatarParts.noses.keys, avatar.nose) { avatar.copy(nose = it) }
        row(R.string.friends_mouth, FriendAvatarParts.mouths.keys, avatar.mouth) { avatar.copy(mouth = it) }
    }
}

@Composable
internal fun SetUpFriends(open: (FriendsPage) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Friends.notice?.let { FriendsCard { Text(it) } }
        FriendsCard {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FriendAvatarView(FriendAvatar("blue", "big", "oval", "grin"), size = 56.dp)
                    FriendAvatarView(FriendAvatar(), size = 72.dp)
                    FriendAvatarView(FriendAvatar("yellow", "side", "beak", "tongue"), size = 56.dp)
                }
                Text(tr(R.string.friends_intro_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                Text(tr(R.string.friends_intro), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Button({ open(FriendsPage.Create) }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(tr(R.string.friends_create)) }
        OutlinedButton({ open(FriendsPage.LinkHere) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(tr(R.string.friends_link_existing)) }
        OutlinedButton({ open(FriendsPage.Restore) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(tr(R.string.friends_restore_with)) }
        Hint(tr(R.string.friends_link_hint), Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
internal fun CreateProfile() {
    // Kept when the phone turns, or the face would change.
    var avatar by rememberSaveable(stateSaver = listSaver<FriendAvatar, String>({ listOf(it.color, it.eyes, it.nose, it.mouth) }, { FriendAvatar(it[0], it[1], it[2], it[3]) })) {
        mutableStateOf(FriendAvatarParts.random())
    }
    var nickname by rememberSaveable { mutableStateOf("") }
    var agreed by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FriendsCard { Column(horizontalAlignment = Alignment.CenterHorizontally) { AvatarEditor(avatar) { avatar = it } } }
        FriendsCard {
            NicknameField(nickname) { nickname = it }
            Hint(tr(R.string.friends_name_hint))
        }
        FriendsCard {
            CommunityRules()
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp).toggleable(agreed, role = Role.Checkbox) { agreed = it },
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(agreed, null)
                Text(tr(R.string.friends_agree), Modifier.padding(start = 12.dp))
            }
        }
        FriendsButton(tr(R.string.friends_create_button), Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = agreed && nickname.isNotBlank()) {
            Friends.create(nickname, avatar)
        }
    }
}

@Composable
internal fun CommunityRules() {
    Text(tr(R.string.friends_rules_title), style = MaterialTheme.typography.titleMedium)
    Text(tr(R.string.friends_rules), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Found(found: FoundProfile) {
    FriendsHeading(tr(R.string.friends_use_here))
    Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        FriendAvatarView(found.avatar, size = 52.dp)
        Column(Modifier.padding(start = 14.dp)) {
            Text(found.nickname.orEmpty(), style = MaterialTheme.typography.titleMedium)
            Hint(tr(R.string.friends_count, found.friends))
        }
    }
}

@Composable
private fun CodeField(code: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(code, onChange, Modifier.fillMaxWidth(), label = { Text(label) },
        textStyle = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false))
}

@Composable
internal fun LinkHere() {
    var code by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<FoundProfile?>(null) }
    FriendsCard {
        CodeField(code, "ABCDEF") { new -> code = new.uppercase().filter { it in 'A'..'Z' }.take(6); found = null }
        Hint(tr(R.string.friends_link_how), Modifier.padding(vertical = 8.dp))
        val it = found
        if (it == null) FriendsButton(tr(R.string.friends_continue), Modifier.fillMaxWidth(), enabled = code.length == 6) { found = Friends.previewPair(code) }
        else {
            Found(it)
            FriendsButton(tr(R.string.friends_link_this), Modifier.fillMaxWidth()) { Friends.linkHere(code) }
        }
    }
}

@Composable
internal fun RestoreProfile() {
    var code by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<FoundProfile?>(null) }
    var full by remember { mutableStateOf<List<FriendDevice>>(emptyList()) }
    FriendsCard {
        CodeField(code, tr(R.string.friends_recovery)) { code = it.uppercase(); found = null; full = emptyList() }
        Hint(tr(R.string.friends_recovery_hint), Modifier.padding(vertical = 8.dp))
        val it = found
        if (it == null) FriendsButton(tr(R.string.friends_continue), Modifier.fillMaxWidth(), enabled = code.any(Char::isLetter)) { found = Friends.previewRecovery(code) }
        else if (full.isEmpty()) {
            Found(it)
            FriendsButton(tr(R.string.friends_restore), Modifier.fillMaxWidth()) {
                try { Friends.restore(code) } catch (e: FriendsException) { full = e.devices?.takeIf { e.word == "devices_full" } ?: throw e }
            }
        } else {
            FriendsHeading(tr(R.string.friends_replace_which))
            full.forEach { device ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(device.name, Modifier.weight(1f))
                    FriendsButton(tr(R.string.friends_replace), quiet = true) { Friends.restore(code, device.id) }
                }
            }
            Hint(tr(R.string.friends_replace_hint), Modifier.padding(top = 8.dp))
        }
    }
}

/** After a nickname was reset. */
@Composable
internal fun ChooseNewNickname() {
    var nickname by rememberSaveable { mutableStateOf("") }
    FriendsCard {
        Text(tr(R.string.friends_e_nickname), style = MaterialTheme.typography.titleMedium)
        Hint(tr(R.string.friends_rename_hint), Modifier.padding(vertical = 8.dp))
        NicknameField(nickname) { nickname = it }
        FriendsButton(tr(R.string.friends_save), Modifier.fillMaxWidth(), enabled = nickname.isNotBlank()) { Friends.change(nickname = nickname) }
        DeleteProfileButton()
    }
}

@Composable
internal fun DeleteProfileButton() {
    var asking by remember { mutableStateOf(false) }
    val call = rememberFriendsCall()
    FriendsLink(tr(R.string.friends_delete_ask), danger = true) { asking = true }
    if (asking) FriendsQuestion(tr(R.string.friends_delete_title), tr(R.string.friends_delete_text), tr(R.string.friends_delete), { asking = false }, danger = true) {
        call.run { Friends.deleteProfile() }
    }
}

private fun copy(ctx: Context, text: String) =
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Tomomix", text))

/** The number to give out: as text, a link and a QR code. */
@Composable
private fun MyNumber(me: FriendsMe) {
    val ctx = LocalContext.current
    val link = Friends.linkTo(me.number)
    var copied by remember(me.number) { mutableStateOf(false) }
    val code = remember(link) { qr(link) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SelectionContainer { Text(me.shownNumber, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        Image(code, tr(R.string.friends_qr), Modifier.clip(MaterialTheme.shapes.large).background(Color.White).padding(12.dp).size(170.dp), filterQuality = FilterQuality.None)
        OutlinedButton({ copy(ctx, me.shownNumber); copied = true }, Modifier.fillMaxWidth()) { Text(tr(if (copied) R.string.friends_copied else R.string.friends_copy_number)) }
        Button({
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, tr(R.string.friends_share_text, me.shownNumber) + "\n" + link)
            ctx.startActivity(Intent.createChooser(send, null))
        }, Modifier.fillMaxWidth()) { Text(tr(R.string.friends_share_link)) }
    }
}

private fun qr(text: String): androidx.compose.ui.graphics.ImageBitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(com.google.zxing.EncodeHintType.MARGIN to 0))
    val pixels = IntArray(m.width * m.height) { if (m[it % m.width, it / m.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
internal fun AddFriend() {
    var field by remember { mutableStateOf(TextFieldValue()) }
    var result by remember { mutableStateOf<String?>(null) }
    fun shown(typed: String): TextFieldValue {
        val d = typed.filter { it in '0'..'9' }.take(8)
        val text = if (d.length > 4) d.take(4) + "-" + d.drop(4) else d
        return TextFieldValue(text, TextRange(text.length))
    }
    /** The number came with a link: only that friend matters then. */
    var scanned by remember { mutableStateOf(false) }
    LaunchedEffect(Friends.pendingNumber) {
        Friends.pendingNumber?.let { field = shown(it); result = null; scanned = true; Friends.pendingNumber = null }
    }
    suspend fun send() {
        val now = Friends.add(field.text)
        if (!scanned) field = TextFieldValue()
        result = tr(if (now) R.string.friends_now_friends else R.string.friends_request_sent)
    }
    if (scanned) FriendsCard {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (result == null) Icons.Rounded.PersonAdd else Icons.Rounded.CheckCircle, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text(result ?: tr(R.string.friends_add_this), style = MaterialTheme.typography.titleLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text(field.text, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            if (result == null) FriendsButton(tr(R.string.friends_send_request), Modifier.fillMaxWidth()) { send() }
        }
    } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FriendsCard {
            OutlinedTextField(field, { new -> field = if (new.text == field.text) new else shown(new.text); result = null }, Modifier.fillMaxWidth(),
                label = { Text(tr(R.string.friends_their_number)) }, placeholder = { Text("1234-5678") }, singleLine = true,
                textStyle = MaterialTheme.typography.titleLarge, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            Hint(result ?: tr(R.string.friends_where_number), Modifier.padding(vertical = 8.dp),
                color = if (result != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            FriendsButton(tr(R.string.friends_send_request), Modifier.fillMaxWidth(), enabled = Friends.digits(field.text) != null) { send() }
        }
        FriendsHeading(tr(R.string.friends_share_yours))
        Friends.state?.me?.let { FriendsCard { MyNumber(it) } }
    }
}

/** A switch the server keeps: it goes back if that failed. */
@Composable
private fun ServerSwitch(text: String, on: Boolean, setting: String) {
    var pending by remember { mutableStateOf<Boolean?>(null) }
    val call = rememberFriendsCall()
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(pending ?: on, enabled = pending == null, role = Role.Switch) { new ->
        pending = new
        call.run { try { Friends.turn(setting, new) } finally { pending = null } }
    }, verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f))
        Switch(pending ?: on, null, enabled = pending == null)
    }
}

@Composable
internal fun MyProfile(open: (FriendsPage) -> Unit) {
    val state = Friends.state ?: return
    val call = rememberFriendsCall()
    var asking by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<FriendDevice?>(null) }
    var renaming by remember { mutableStateOf<FriendDevice?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FriendsCard(Modifier.clickable { open(FriendsPage.Edit) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FriendAvatarView(state.me.avatar, size = 68.dp)
                Column(Modifier.padding(start = 14.dp)) {
                    Text(state.me.nickname, style = MaterialTheme.typography.titleLarge)
                    Hint(tr(R.string.friends_edit_hint))
                }
            }
        }
        FriendsHeading(tr(R.string.friends_my_number))
        FriendsCard {
            MyNumber(state.me)
            FriendsLink(tr(R.string.friends_new_number_ask)) { asking = "number" }
        }
        FriendsCard {
            ServerSwitch(tr(R.string.friends_appear_offline), state.me.appearOffline, "appearOffline")
            Hint(tr(R.string.friends_appear_hint))
            ServerSwitch(tr(R.string.friends_allow_requests), state.me.requestsOpen, "requestsOpen")
            FriendsLink(tr(R.string.friends_blocked)) { open(FriendsPage.Blocked) }
        }
        FriendsHeading(tr(R.string.friends_linked_devices))
        FriendsCard {
            state.devices.forEach { device ->
                var menu by remember(device.id) { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (device.platform == "ios") Icons.Rounded.PhoneIphone else Icons.Rounded.PhoneAndroid, null)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(device.name)
                        if (device.thisDevice) Hint(tr(R.string.friends_this_device))
                    }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, tr(R.string.more)) }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text(tr(R.string.friends_rename)) }, { menu = false; renaming = device })
                            DropdownMenuItem({ Text(tr(if (device.thisDevice) R.string.friends_unlink_this_ask else R.string.friends_unlink_ask)) },
                                { menu = false; removing = device })
                        }
                    }
                }
            }
            if (state.devices.size < 5) FriendsLink(tr(R.string.friends_link_another)) { open(FriendsPage.Pair) }
            Hint(tr(R.string.friends_devices_hint))
        }
        FriendsCard {
            FriendsLink(tr(R.string.friends_rules_link)) { open(FriendsPage.Rules) }
            FriendsLink(tr(R.string.friends_recovery)) { open(FriendsPage.Recovery) }
            Hint(tr(R.string.friends_save_code_hint))
        }
        FriendsCard {
            FriendsLink(tr(R.string.friends_turn_off_ask)) { asking = "off" }
            DeleteProfileButton()
        }
    }
    when (asking) {
        "number" -> FriendsQuestion(tr(R.string.friends_new_number_title), tr(R.string.friends_new_number_text), tr(R.string.friends_new_number), { asking = null }) {
            call.run { Friends.newNumber() }
        }
        "off" -> FriendsQuestion(tr(R.string.friends_turn_off_title), tr(R.string.friends_turn_off_text), tr(R.string.friends_turn_off), { asking = null }) {
            call.run { Friends.turn("disabled", true) }
        }
    }
    removing?.let { device ->
        FriendsQuestion(tr(R.string.friends_unlink_title, device.name), tr(if (device.thisDevice) R.string.friends_unlink_this_text else R.string.friends_unlink_text),
            tr(R.string.friends_unlink), { removing = null }, danger = true) { call.run { Friends.remove(device) } }
    }
    renaming?.let { device ->
        var name by remember(device.id) { mutableStateOf(device.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(tr(R.string.friends_rename_device)) },
            text = { OutlinedTextField(name, { name = it.take(40) }, label = { Text(tr(R.string.friends_name)) }, singleLine = true) },
            confirmButton = { TextButton({ renaming = null; call.run { Friends.rename(device, name) } }, enabled = name.isNotBlank()) { Text(tr(R.string.friends_save)) } },
            dismissButton = { TextButton({ renaming = null }) { Text(tr(R.string.cancel)) } },
        )
    }
}

/** My profile while it's being edited. Saved or dropped from the top bar. */
internal class ProfileDraft(private val me: FriendsMe) {
    var avatar by mutableStateOf(me.avatar)
    var nickname by mutableStateOf(me.nickname)
    suspend fun save() {
        if (avatar != me.avatar || nickname != me.nickname) Friends.change(nickname.takeIf { it != me.nickname }, avatar)
    }
}

@Composable
internal fun EditProfile(draft: ProfileDraft) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FriendsCard { Column(horizontalAlignment = Alignment.CenterHorizontally) { AvatarEditor(draft.avatar) { draft.avatar = it } } }
        FriendsCard { NicknameField(draft.nickname) { draft.nickname = it } }
    }
}

@Composable
internal fun PairDevice() {
    var code by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val before = remember { Friends.state?.devices?.size ?: 0 }
    val done = (Friends.state?.devices?.size ?: 0) > before
    LaunchedEffect(Unit) {
        try { code = Friends.pairCode() } catch (e: FriendsException) { problem = e.text; return@LaunchedEffect }
        // Until the other device is in.
        while ((Friends.state?.devices?.size ?: 0) <= before) { delay(5000); Friends.refresh() }
    }
    DisposableEffect(Unit) { onDispose { Friends.cancelPairCode() } }
    FriendsCard {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val now = code
            when {
                done -> {
                    Icon(Icons.Rounded.CheckCircle, null, Modifier.size(40.dp), tint = Color(0xFF34C759))
                    Text(tr(R.string.friends_linked), style = MaterialTheme.typography.headlineSmall)
                }
                now != null -> {
                    SelectionContainer { Text(now, style = MaterialTheme.typography.displayMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)) }
                    Hint(tr(R.string.friends_pair_once))
                }
                problem != null -> Text(problem.orEmpty())
                else -> CircularProgressIndicator()
            }
        }
        Text(tr(R.string.friends_pair_how), style = MaterialTheme.typography.bodyMedium)
        Text(tr(R.string.friends_pair_warning), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun RecoveryCode() {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val call = rememberFriendsCall()
    // In fours, easier to write down.
    val shown = code?.chunked(4)?.joinToString("-")
    FriendsCard {
        if (shown == null) FriendsButton(tr(R.string.friends_show_recovery), Modifier.fillMaxWidth()) { code = Friends.recoveryCode() }
        else {
            SelectionContainer { Text(shown, style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace)) }
            OutlinedButton({ copy(ctx, shown); copied = true }, Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text(tr(if (copied) R.string.friends_copied else R.string.friends_copy_code))
            }
            FriendsLink(tr(R.string.friends_new_code_ask)) { asking = true }
        }
        Hint(tr(R.string.friends_recovery_text), Modifier.padding(top = 12.dp))
    }
    if (asking) FriendsQuestion(tr(R.string.friends_new_code_title), tr(R.string.friends_new_code_text), tr(R.string.friends_new_code), { asking = false }) {
        call.run { code = Friends.recoveryCode(new = true); copied = false }
    }
}

@Composable
internal fun BlockedPlayers() {
    var blocked by remember { mutableStateOf<List<FriendPerson>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { try { blocked = Friends.blocked() } catch (e: FriendsException) { problem = e.text } }
    FriendsCard {
        val list = blocked
        when {
            list == null -> problem?.let { Text(it) } ?: CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            list.isEmpty() -> Text(tr(R.string.friends_none_blocked), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> list.forEach { p ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    FriendAvatarView(p.avatar, size = 40.dp)
                    Text(p.name, Modifier.weight(1f).padding(horizontal = 14.dp))
                    FriendsButton(tr(R.string.friends_unblock), quiet = true) { Friends.unblock(p); blocked = blocked?.filter { it.id != p.id } }
                }
            }
        }
    }
}
