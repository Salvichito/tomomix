package com.fluorescente.tomomix.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
    ModalBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(24.dp).navigationBarsPadding()) {
            Text("Connect Nearby", style = MaterialTheme.typography.headlineSmall)
            Text("Linking two phones isn't ready on Android yet.", modifier = Modifier.padding(top = 8.dp))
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
