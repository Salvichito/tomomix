package com.fluorescente.tomomix.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Premium, as a bottom sheet: what it unlocks as a list with icons, and one
 * full-width button to buy (Material's pattern for a purchase prompt; same
 * words and list as iOS).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PremiumDialog(activity: ComponentActivity, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { Premium.loadProduct() }
    val price = Premium.price

    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.Star, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp))
            Text("Tomomix Premium", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Premium helps cover the costs of running and maintaining this app, while supporting its continued development. It's completely optional, but every bit of support helps. Thank you!",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
            )
            Text("Unlocks", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Feature(Icons.AutoMirrored.Rounded.ViewList, "More than one device")
            Feature(Icons.Rounded.Gradient, "Ambient Background")
            Feature(Icons.Rounded.Translate, "Live Translation")
            Feature(Icons.Rounded.FastForward, "Fast-Forward")
            Feature(Icons.Rounded.CameraAlt, "Photos & Videos")
            Feature(Icons.Rounded.Numbers, "Points Hacks")
            Feature(Icons.Rounded.Widgets, "Widgets")

            Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (Premium.isOwned) {
                    Text("Premium is unlocked.", style = MaterialTheme.typography.titleSmall)
                    Button(onDismiss, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Done") }
                } else {
                    val status = when {
                        Premium.working -> "Checking with Google Play…"
                        Premium.pending -> "Payment is pending. Premium unlocks once Google Play confirms it."
                        else -> Premium.message
                    }
                    status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center) }
                    if (!Premium.pending) {
                        if (price != null) {
                            Button({ Premium.buy(activity) }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !Premium.working) {
                                Text("Unlock for $price")
                            }
                        } else if (!Premium.working) {
                            OutlinedButton({ Premium.loadProduct() }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Try again") }
                        }
                    }
                    Text("One-time payment. No subscription, no ads.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton({ Premium.restore() }, enabled = !Premium.working) { Text("Restore Purchase") }
                }
            }
        }
    }
}

@Composable
private fun Feature(icon: ImageVector, label: String) {
    ListItem(
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp),
    ) { Text(label) }
}
