package com.fluorescente.tomomix.ui

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fluorescente.tomomix.core.Catalog
import com.fluorescente.tomomix.core.Family
import com.fluorescente.tomomix.core.Gallery
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.data.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where an import stands: picked a file, then (maybe) asked which toy it is. */
sealed class ImportStep {
    data class Choose(val rom: ByteArray, val candidates: List<TamaDevice>) : ImportStep()
    /**
     * Ready to install as [device]. With [owned] empty it goes straight in; otherwise
     * the player already has Tamas of this model and chooses: add another, or replace
     * one of [owned].
     */
    data class Confirm(val rom: ByteArray, val device: TamaDevice, val owned: List<TamaDevice> = emptyList()) : ImportStep()
    data class Failed(val message: String) : ImportStep()
    /** Needs Premium first; then continues as a new Tama ([adding]: another of an owned model). */
    data class Blocked(val rom: ByteArray, val device: TamaDevice, val adding: Boolean = false) : ImportStep()
}

object Importer {
    suspend fun read(ctx: Context, uri: Uri): ImportStep = withContext(Dispatchers.IO) {
        val bytes = runCatching { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrNull()
            ?.let(Catalog::padShortDump)
            ?: return@withContext ImportStep.Failed("Could not read the selected file.")
        val d = if (bytes.size > 9 * 1024 * 1024) Catalog.Detection(emptyList(), false) else Catalog.detect(bytes)
        when {
            d.candidates.isEmpty() -> {
                val sizes = Catalog.all().map { it.romSize }.filter { it > 0 }.distinct().sorted()
                    .joinToString(", ") { "${it / (1024 * 1024)} MB" }
                ImportStep.Failed("This file is ${bytes.size} bytes, which doesn't match any supported device (expected one of: $sizes). Make sure this is the right ROM dump.")
            }
            d.certain -> confirmOrBlock(bytes, d.candidates.first())
            else -> ImportStep.Choose(bytes, d.candidates)
        }
    }

    fun confirmOrBlock(rom: ByteArray, device: TamaDevice): ImportStep {
        val model = Catalog.findModel(device.modelID) ?: device
        val owned = Catalog.owned(model)
        // Already has this model: ask whether to add another or replace one.
        if (owned.isNotEmpty()) return ImportStep.Confirm(rom, model, owned)
        if (Gallery.emulatedCount >= 1 && !Premium.isPremium) return ImportStep.Blocked(rom, model)
        return ImportStep.Confirm(rom, Catalog.copyOf(model, 1))
    }

    /** "Add Another": a new Tama of a model the player already has, next to the others. */
    fun addAnother(rom: ByteArray, model: TamaDevice): ImportStep {
        if (Gallery.emulatedCount >= 1 && !Premium.isPremium) return ImportStep.Blocked(rom, model, adding = true)
        return ImportStep.Confirm(rom, Catalog.nextCopy(model))
    }

    suspend fun install(rom: ByteArray, device: TamaDevice) = withContext(Dispatchers.IO) {
        if (Paths.rom(device.id).exists()) {
            // A different dump for an owned Tama: its old save doesn't belong to it.
            com.fluorescente.tomomix.data.Backups.make(device.id, com.fluorescente.tomomix.data.SaveBackup.Reason.BEFORE_IMPORT)
            Paths.saveFiles(device.id).forEach { it.delete() }
            Paths.frame(device.id).delete()
            // A new toy starts running, even if the old one was paused.
            com.fluorescente.tomomix.data.Settings.setPaused(device.id, false)
        }
        val tmp = java.io.File(Paths.rom(device.id).path + ".tmp")
        tmp.writeBytes(rom)
        tmp.renameTo(Paths.rom(device.id))
        com.fluorescente.tomomix.data.Settings.markSyncedNow(device.id)
    }
}

@Composable
fun ImportDialogs(
    step: ImportStep?,
    onPick: (TamaDevice, ByteArray) -> Unit,
    onAddAnother: (TamaDevice, ByteArray) -> Unit,
    onInstall: (TamaDevice, ByteArray) -> Unit,
    onDismiss: () -> Unit,
) {
    when (step) {
        null -> {}
        is ImportStep.Failed -> AlertDialog(onDismiss, confirmButton = { TextButton(onDismiss) { Text("OK") } },
            text = { Text(step.message) })
        is ImportStep.Blocked -> {
            // The activity shows Premium until the pending import can continue.
            LaunchedEffect(step) { if (step.adding) onAddAnother(step.device, step.rom) else onPick(step.device, step.rom) }
        }
        // Several devices share this ROM size (iOS: the "Device" picker).
        is ImportStep.Choose -> AlertDialog(onDismiss, confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
            title = { Text("Which device is it?") },
            text = {
                Column {
                    Text(if (step.candidates.first().family == Family.CTAMA)
                        "This looks like a ${step.candidates.first().title}, but this version isn't one the app knows for sure. Please check it's right."
                    else "This file's size matches more than one device. Which one is it?")
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(step.candidates) { d ->
                            ListItem(headlineContent = { Text(d.title) }, supportingContent = { Text(familyLabel(d.family)) },
                                modifier = Modifier.clickable { onPick(d, step.rom) },
                                colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
                        }
                    }
                }
            })
        // A new device goes straight in, like iOS; owning one already asks:
        // add another of it, or replace one (iOS: the same three-way choice).
        is ImportStep.Confirm -> if (step.owned.isEmpty()) LaunchedEffect(step) { onInstall(step.device, step.rom) }
        else AlertDialog(onDismiss,
            confirmButton = {
                Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                    TextButton({ onAddAnother(step.device, step.rom) }) { Text("Add Another") }
                    step.owned.forEach { d ->
                        TextButton({ onInstall(d, step.rom) }) {
                            Text(if (step.owned.size == 1) "Replace It" else "Replace ${d.title}",
                                color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onDismiss) { Text("Cancel") }
                }
            },
            title = { Text("You already have a ${step.device.modelTitle}") },
            // Android keeps a backup of the save it replaces (iOS doesn't).
            text = { Text("Add another one to raise side by side, or replace the one you have. Replacing erases its current save data; a backup of it is kept in Backups.") })
    }
}

fun familyLabel(f: Family) = when (f) {
    Family.CTAMA -> "Colour"
    Family.V1 -> "First generation"
    Family.T7 -> "Tama-Go / Friends"
    Family.T18 -> "Meets / On"
    Family.V3 -> "Connection"
    Family.J2ME -> "Phone game"
    Family.TOMOMIX -> "Built in"
}
