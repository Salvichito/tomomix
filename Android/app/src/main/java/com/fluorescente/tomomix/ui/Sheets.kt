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
    ModalBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(24.dp).navigationBarsPadding()) {
            Text("Record a Video", style = MaterialTheme.typography.headlineSmall)
            Text("Video recording isn't ready on Android yet.", modifier = Modifier.padding(top = 8.dp))
        }
    }
}
