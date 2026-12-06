package com.fluorescente.tomomix.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material.icons.rounded.KeyboardArrowDown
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
        if (r.values.all { it } && tc != null) link.start(ctx, tc) else denied = true
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (tc != null && phase !is com.fluorescente.tomomix.core.NearbyLink.Phase.Connected) ask.launch(link.permissions())
    }
    ModalBottomSheet({ link.sheetClosed(); onDismiss() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            Text("Connect", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 12.dp))
            when {
                tc == null || !link.supports(tc.device) -> Text("This device can't connect to another phone yet.")
                denied -> Text("Connect Nearby needs permission to find phones around you. You can allow it in the system settings.")
                else -> when (val p = phase) {
                    is com.fluorescente.tomomix.core.NearbyLink.Phase.Connected -> {
                        Text("Connected to ${p.name}", style = MaterialTheme.typography.titleMedium)
                        Text(c.device.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Your devices can now see each other, as if you were holding them head to head. Keep both on screen while they connect.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp))
                        Text("What to do now", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                        linkSteps(c.device.modelID, p.peerDeviceId).forEachIndexed { i, step ->
                            Row(Modifier.padding(vertical = 4.dp)) {
                                Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(end = 12.dp))
                                Text(step, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        androidx.compose.material3.OutlinedButton({ link.stop(); onDismiss() }, Modifier.padding(top = 12.dp)) {
                            Text("Disconnect", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    is com.fluorescente.tomomix.core.NearbyLink.Phase.Connecting -> Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Connecting to ${p.name}…", modifier = Modifier.padding(start = 12.dp))
                    }
                    is com.fluorescente.tomomix.core.NearbyLink.Phase.Failed -> Text(p.message, color = MaterialTheme.colorScheme.error)
                    else -> {
                        Text("Nearby", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 4.dp))
                        if (peers.isEmpty()) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("Looking for devices nearby…", modifier = Modifier.padding(start = 12.dp))
                        }
                        peers.forEach { peer ->
                            androidx.compose.material3.ListItem(
                                headlineContent = { Text(peer.name) },
                                supportingContent = {
                                    val title = com.fluorescente.tomomix.core.Catalog.findModel(peer.deviceId)?.title ?: peer.deviceId
                                    Text(if (peer.compatible) title else "$title · can't connect with this device")
                                },
                                modifier = Modifier.clickable(enabled = peer.compatible) { link.connect(peer) },
                            )
                        }
                        Text("Ask your friend to open Connect on their device too, then tap their name here.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
    }
}

/**
 * What to press on this Tama, given what is on the other end (iOS
 * NearbyLinkView.steps): each model's connection menu is laid out differently.
 */
private fun linkSteps(deviceId: String, peerDeviceId: String?): List<String> {
    val open = "Close this sheet. On both devices, press A until the heart icon lights up, then press B."
    val start = "When both screens show two hearts, one of you presses B."
    val meetsOn = com.fluorescente.tomomix.core.Catalog.find(deviceId)?.family == com.fluorescente.tomomix.core.Family.T18
    return when {
        deviceId == "tamago" -> listOf(
            "Close this sheet. On both Tama-Gos, press A until the connection icon (heart with waves) is lit, then press B.",
            "Choose TAMA-GO with B, then GAME or VISIT (press A to move to VISIT) with B. Both of you pick the same one.",
            "When both screens show STAND BY, one of you presses B. For a visit, that device is the one who goes.",
        )
        deviceId == "connection-v3" -> listOf(
            "Close this sheet. On both devices, press A until the connection icon (the fifth one, top right) is lit, then press B.",
            "Choose V3 TO V3, the first option, with B. Then GAME, VISIT or PRESENT (A moves down) with B. Both of you pick the same one.",
            "When both screens show STANDBY, one of you presses B.",
        )
        meetsOn -> listOf(
            "Close this sheet. On both devices, press A until CONNECTION (the heart with waves) is lit, then press B.",
            "Choose TAMAGOTCHI with B, then PLAYDATE, GIFT or MARRY (A moves down) with B. Both of you pick the same one.",
            "When both screens show WAITING, one of you presses B. Connecting can take a few minutes: both devices slow down until it's done.",
        )
        deviceId == "id" || deviceId == "id-melody" -> listOf(open, "Choose たまごっちiD, the first option, with B.", start)
        deviceId == "idl" -> if (peerDeviceId == "id" || peerDeviceId == "id-melody")
            listOf(open, "Press A once to move to たまごっちiD, then press B.", start)
        else listOf(open, "Choose たまごっちiDL, the first option, with B.", "Choose あそぶ (Play), the first option, with B.", start)
        deviceId == "ps" -> if (peerDeviceId == "idl")
            listOf(open, "Press A once to move to たまごっちiDL, then press B.", "Choose あそぶ (Play), the first option, with B.", start)
        else listOf(
            open,
            "Choose たまごっちP's, then あそぶ (Play): the first option both times.",
            "One of you chooses あそびにいく (Go visit). The other chooses ともだちをよぶ (Invite), then ふたりであそぶ (Two players), then a game.",
            "Whoever invited presses B when their screen asks for it.",
        )
        else -> listOf(open, "Both choose the first option in the list with B.", start)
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
            Text(when (state) { "recording" -> "Recording"; "saving" -> "Saving…"; "saved" -> "Saved to Movies"; else -> "Couldn't save the video" },
                style = MaterialTheme.typography.headlineSmall)
            Text(String.format(java.util.Locale.US, "%d:%02d", seconds / 60, seconds % 60), style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.padding(vertical = 12.dp))
            androidx.compose.material3.Button(onClick = { finish() }, enabled = state != "saving") {
                Text(if (state == "recording") "Stop" else "Done")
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
            Text("Rearrange Devices", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            owned.forEachIndexed { i, d ->
                androidx.compose.material3.ListItem(
                    headlineContent = { Text(d.title) },
                    trailingContent = {
                        Row {
                            androidx.compose.material3.IconButton({ com.fluorescente.tomomix.core.Gallery.move(i, i - 1) }, enabled = i > 0) {
                                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.KeyboardArrowUp, "Move up")
                            }
                            androidx.compose.material3.IconButton({ com.fluorescente.tomomix.core.Gallery.move(i, i + 1) }, enabled = i < owned.size - 1) {
                                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.KeyboardArrowDown, "Move down")
                            }
                        }
                    },
                    colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                )
            }
        }
    }
}
