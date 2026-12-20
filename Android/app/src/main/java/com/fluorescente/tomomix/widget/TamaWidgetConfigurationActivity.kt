package com.fluorescente.tomomix.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.lifecycleScope
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.ui.TomomixTheme
import com.fluorescente.tomomix.ui.TomoListItem
import java.io.IOException
import kotlinx.coroutines.launch

class TamaWidgetConfigurationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(RESULT_CANCELED, result)

        val provider = ComponentName(this, TamaWidgetReceiver::class.java)
        if (AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider != provider) {
            finish()
            return
        }
        val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(intent) ?: run {
            finish()
            return
        }

        enableEdgeToEdge()
        lifecycleScope.launch {
            val savedPet = try {
                getAppWidgetState(this@TamaWidgetConfigurationActivity, PreferencesGlanceStateDefinition, glanceId)[widgetPetId]
            } catch (_: IOException) {
                null
            }
            val savedButtons = try {
                getAppWidgetState(this@TamaWidgetConfigurationActivity, PreferencesGlanceStateDefinition, glanceId)[widgetButtons] ?: false
            } catch (_: IOException) {
                false
            }
            val savedRefresh = try {
                getAppWidgetState(this@TamaWidgetConfigurationActivity, PreferencesGlanceStateDefinition, glanceId)[widgetRefresh] ?: true
            } catch (_: IOException) {
                true
            }
            val pets = widgetPets()
            val initialPet = pets.firstOrNull { it.id == savedPet } ?: pets.firstOrNull()
            showPicker(pets, initialPet?.id, savedButtons, savedRefresh, glanceId, result)
        }
    }

    // Kept out of the coroutine above so the release build's Compose
    // stack-trace mapping can read it (it warns on setContent inside a
    // suspend lambda).
    private fun showPicker(
        pets: List<TamaDevice>,
        initialPetId: String?,
        savedButtons: Boolean,
        savedRefresh: Boolean,
        glanceId: androidx.glance.GlanceId,
        result: Intent,
    ) {
        setContent {
            TomomixTheme {
                PetPicker(pets, initialPetId, savedButtons, savedRefresh, onCancel = ::finish) { petId, buttons, refresh ->
                    val context = applicationContext
                    updateAppWidgetState(context, glanceId) { prefs ->
                        if (petId != null) prefs[widgetPetId] = petId else prefs.remove(widgetPetId)
                        prefs[widgetButtons] = buttons
                        prefs[widgetRefresh] = refresh
                    }
                    TamaWidget().update(context, glanceId)
                    setResult(RESULT_OK, result)
                    finish()
                }
            }
        }
    }
}

@Composable
private fun PetPicker(
    pets: List<TamaDevice>,
    initialPetId: String?,
    initialButtons: Boolean,
    initialRefresh: Boolean,
    onCancel: () -> Unit,
    onSave: suspend (String?, Boolean, Boolean) -> Unit,
) {
    var selectedId by rememberSaveable { mutableStateOf(initialPetId) }
    var buttons by rememberSaveable { mutableStateOf(initialButtons) }
    var refresh by rememberSaveable { mutableStateOf(initialRefresh) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().padding(20.dp)) {
            Text(stringResource(R.string.widget_choose_pet), style = MaterialTheme.typography.headlineSmall)
            LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 12.dp).selectableGroup()) {
                if (pets.isEmpty()) {
                    item { Text(stringResource(R.string.widget_no_pets)) }
                }
                items(pets, key = { it.id }) { pet ->
                    val selected = selectedId == pet.id
                    TomoListItem(
                        headlineContent = { Text(pet.title) },
                        leadingContent = { RadioButton(selected = selected, onClick = null) },
                        modifier = Modifier.selectable(
                            selected = selected,
                            enabled = !saving,
                            role = Role.RadioButton,
                            onClick = { selectedId = pet.id },
                        ),
                    )
                }
            }
            // Buttons over the screen: a tap presses it on the device.
            TomoListItem(
                headlineContent = { Text(stringResource(R.string.widget_buttons)) },
                trailingContent = { androidx.compose.material3.Switch(checked = buttons, onCheckedChange = null) },
                modifier = Modifier.selectable(selected = buttons, enabled = !saving, role = Role.Switch, onClick = { buttons = !buttons }),
            )
            TomoListItem(
                headlineContent = { Text(stringResource(R.string.widget_refresh_button)) },
                trailingContent = { androidx.compose.material3.Switch(checked = refresh, onCheckedChange = null) },
                modifier = Modifier.selectable(selected = refresh, enabled = !saving, role = Role.Switch, onClick = { refresh = !refresh }),
            )
            // What a widget can and can't do (iOS: the Edit Widget description).
            Text(stringResource(R.string.widget_disclaimer), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (saveFailed) {
                Text(stringResource(R.string.widget_save_error), color = MaterialTheme.colorScheme.error)
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(onClick = onCancel, enabled = !saving) { Text(stringResource(android.R.string.cancel)) }
                Button(
                    enabled = !saving,
                    onClick = {
                        saving = true
                        saveFailed = false
                        scope.launch {
                            try {
                                onSave(selectedId, buttons, refresh)
                            } catch (_: IOException) {
                                saveFailed = true
                            } finally {
                                saving = false
                            }
                        }
                    },
                ) { Text(stringResource(R.string.widget_save)) }
            }
        }
    }
}
