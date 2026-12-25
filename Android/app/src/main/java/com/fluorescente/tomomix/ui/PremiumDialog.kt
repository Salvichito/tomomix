package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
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
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Apps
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

    ModalBottomSheet(onDismiss, sheetState = rememberFullSheetState()) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.Star, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp))
            Text(tr(R.string.tomomix_premium), style = MaterialTheme.typography.headlineSmall)
            Text(
                tr(R.string.premium_helps_cover_the_costs_of_running),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
            )
            Text(tr(R.string.unlocks), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Feature(Icons.AutoMirrored.Rounded.ViewList, tr(R.string.more_than_one_device), tr(R.string.premium_sub_devices))
            Feature(Icons.Rounded.Archive, tr(R.string.archive), tr(R.string.premium_sub_archive))
            Feature(Icons.Rounded.Sync, tr(R.string.sync), tr(R.string.premium_sub_sync))
            Feature(Icons.Rounded.Public, tr(R.string.invite_a_friend_online), tr(R.string.premium_sub_online))
            Feature(Icons.Rounded.Gradient, tr(R.string.ambient_background_colors), tr(R.string.premium_sub_ambient))
            Feature(Icons.Rounded.Apps, tr(R.string.app_icons), tr(R.string.premium_sub_app_icons))
            Feature(Icons.Rounded.VisibilityOff, tr(R.string.hide_the_logo), tr(R.string.premium_sub_no_logo))
            Feature(Icons.Rounded.Translate, tr(R.string.live_translation), tr(R.string.premium_sub_translation))
            Feature(Icons.Rounded.FastForward, tr(R.string.fast_forward), tr(R.string.premium_sub_ff))
            Feature(Icons.Rounded.CameraAlt, tr(R.string.photos_videos), tr(R.string.premium_sub_media))
            Feature(Icons.Rounded.Numbers, tr(R.string.points_hacks), tr(R.string.premium_sub_points))
            Feature(Icons.Rounded.Widgets, tr(R.string.widgets), tr(R.string.premium_sub_widgets))

            Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (Premium.isOwned) {
                    Text(tr(R.string.premium_is_unlocked), style = MaterialTheme.typography.titleSmall)
                    Button(onDismiss, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(tr(R.string.done)) }
                } else {
                    val status = when {
                        Premium.working -> tr(R.string.checking_with_google_play)
                        Premium.pending -> tr(R.string.payment_is_pending_premium_unlocks_once)
                        else -> Premium.message
                    }
                    status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center) }
                    if (!Premium.pending) {
                        if (price != null) {
                            Button({ Premium.buy(activity) }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !Premium.working) {
                                Text(tr(R.string.pay_x_once, price))
                            }
                        } else if (!Premium.working) {
                            OutlinedButton({ Premium.loadProduct() }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(tr(R.string.try_again_2)) }
                        }
                    }
                    Text(tr(R.string.no_subscription), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton({ Premium.restore() }, enabled = !Premium.working) { Text(tr(R.string.restore_purchase)) }
                }
            }
        }
    }
}

@Composable
private fun Feature(icon: ImageVector, label: String, subtitle: String) {
    ListItem(
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp),
        supportingContent = { Text(subtitle) },
    ) { Text(label) }
}
