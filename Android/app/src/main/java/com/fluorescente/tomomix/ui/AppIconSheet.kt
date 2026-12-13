package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.fluorescente.tomomix.core.AppIcons

/**
 * Settings → App Icon (iOS AppIconPickerView). Classic is free; the other
 * colors are Premium, and tapping one without Premium opens the paywall.
 * Previews are drawn from the same adaptive icons the home screen uses, in
 * this phone's own icon shape.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppIconSheet(onPremium: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(AppIcons.current(ctx)) }
    var confirm by remember { mutableStateOf<AppIcons.Choice?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val px = with(LocalDensity.current) { 72.dp.roundToPx() }
    val res = androidx.compose.ui.platform.LocalResources.current
    val previews = remember(px, res) {
        AppIcons.all.associate { c ->
            c.id to androidx.core.content.res.ResourcesCompat.getDrawable(res, c.mipmap, null)!!.toBitmap(px, px).asImageBitmap()
        }
    }

    ModalBottomSheet(onDismiss) {
        LazyVerticalGrid(
            GridCells.Adaptive(88.dp),
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(tr(R.string.app_icon), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp))
            }
            items(AppIcons.all, key = { it.id }) { c ->
                val selected = c == current
                val locked = c.isPremium && !Premium.isPremium
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clip(RoundedCornerShape(16.dp))
                        .selectable(selected, role = Role.RadioButton) {
                            when {
                                locked -> onPremium()
                                !selected -> confirm = c
                            }
                        }
                        .semantics { if (locked) stateDescription = "Premium" }
                        .padding(4.dp),
                ) {
                    Box(
                        Modifier.border(3.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(30.dp))
                            .padding(5.dp),
                    ) {
                        Image(previews.getValue(c.id), null, Modifier.size(72.dp))
                        when {
                            locked -> Icon(
                                Icons.Rounded.Lock, null, tint = Color.White,
                                modifier = Modifier.align(Alignment.TopEnd).size(22.dp)
                                    .background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp),
                            )
                            selected -> Icon(
                                Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.align(Alignment.TopEnd).size(22.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape).padding(3.dp),
                            )
                        }
                    }
                    Text(
                        c.label, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            if (!Premium.isPremium) item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    tr(R.string.the_classic_icon_is_always_free_the_othe),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(8.dp),
                )
            }
        }
    }

    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(tr(R.string.change_app_icon)) },
            text = { Text(tr(R.string.the_new_icon_shows_up_once_you_leave_tom)) },
            confirmButton = {
                TextButton({
                    confirm = null
                    var w: android.content.Context? = ctx
                    while (w is android.content.ContextWrapper && w !is android.app.Activity) w = w.baseContext
                    val activity = w as? android.app.Activity
                    runCatching { if (activity != null) AppIcons.choose(activity, c) else AppIcons.set(ctx, c) }
                        .onSuccess { current = c }
                        .onFailure { error = it.message ?: tr(R.string.please_try_again) }
                }) { Text(tr(R.string.change)) }
            },
            dismissButton = { TextButton({ confirm = null }) { Text(tr(R.string.cancel)) } },
        )
    }
    error?.let { msg ->
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text(tr(R.string.couldn_t_change_the_icon)) },
            text = { Text(msg) },
            confirmButton = { TextButton({ error = null }) { Text("OK") } },
        )
    }
}
