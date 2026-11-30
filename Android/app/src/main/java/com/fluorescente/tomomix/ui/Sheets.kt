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
            Text("Connect Nearby", style = MaterialTheme.typography.headlineSmall)
            Text("Both phones open Connect Nearby on their Tama. Then pick your friend below.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
            when {
                tc == null || !link.supports(tc.device) -> Text("This Tama can't connect to another phone yet.")
                denied -> Text("Connect Nearby needs permission to find phones around you. You can allow it in the system settings.")
                else -> when (val p = phase) {
                    is com.fluorescente.tomomix.core.NearbyLink.Phase.Connected -> {
                        Text("Connected to ${p.name}. Use your Tama's own connect menu now.", style = MaterialTheme.typography.titleMedium)
                        androidx.compose.material3.OutlinedButton({ link.stop(); onDismiss() }, Modifier.padding(top = 12.dp)) { Text("Disconnect") }
                    }
                    is com.fluorescente.tomomix.core.NearbyLink.Phase.Connecting -> Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Connecting to ${p.name}…", modifier = Modifier.padding(start = 12.dp))
                    }
                    is com.fluorescente.tomomix.core.NearbyLink.Phase.Failed -> Text(p.message, color = MaterialTheme.colorScheme.error)
                    else -> {
                        if (peers.isEmpty()) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("Looking for friends nearby…", modifier = Modifier.padding(start = 12.dp))
                        }
                        peers.forEach { peer ->
                            androidx.compose.material3.ListItem(
                                headlineContent = { Text(peer.name) },
                                supportingContent = { Text(com.fluorescente.tomomix.core.Catalog.find(peer.deviceId)?.title ?: peer.deviceId) },
                                trailingContent = { if (!peer.compatible) Text("Can't connect", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                                modifier = Modifier.clickable(enabled = peer.compatible) { link.connect(peer) },
                            )
                        }
                    }
                }
            }
        }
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
        recorder.start(scope)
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
            Text("Rearrange Tamas", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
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
