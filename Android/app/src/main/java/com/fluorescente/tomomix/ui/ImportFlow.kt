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
    data class Confirm(val rom: ByteArray, val device: TamaDevice, val replacing: Boolean) : ImportStep()
    data class Failed(val message: String) : ImportStep()
    data object Blocked : ImportStep()
}

object Importer {
    suspend fun read(ctx: Context, uri: Uri): ImportStep = withContext(Dispatchers.IO) {
        val bytes = runCatching { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrNull()
            ?: return@withContext ImportStep.Failed("Couldn't read that file.")
        if (bytes.size > 9 * 1024 * 1024) return@withContext ImportStep.Failed("That file is too big to be a Tama's firmware.")
        val d = Catalog.detect(bytes)
        when {
            d.candidates.isEmpty() -> ImportStep.Failed("This doesn't look like a firmware for any Tama this app can play (${bytes.size} bytes).")
            d.certain -> confirmOrBlock(bytes, d.candidates.first())
            else -> ImportStep.Choose(bytes, d.candidates)
        }
    }

    fun confirmOrBlock(rom: ByteArray, device: TamaDevice): ImportStep {
        val replacing = Gallery.owned.value.any { it.id == device.id }
        if (!replacing && Gallery.emulatedCount >= 1 && !Premium.isPremium) return ImportStep.Blocked
        return ImportStep.Confirm(rom, device, replacing)
    }

    suspend fun install(rom: ByteArray, device: TamaDevice) = withContext(Dispatchers.IO) {
        if (Paths.rom(device.id).exists()) {
            // A different dump for an owned Tama: its old save doesn't belong to it.
            com.fluorescente.tomomix.data.Backups.make(device.id, com.fluorescente.tomomix.data.SaveBackup.Reason.BEFORE_IMPORT)
            Paths.saveFiles(device.id).forEach { it.delete() }
        }
        val tmp = java.io.File(Paths.rom(device.id).path + ".tmp")
        tmp.writeBytes(rom)
        tmp.renameTo(Paths.rom(device.id))
        com.fluorescente.tomomix.data.Settings.markSyncedNow(device.id)
    }
}

@Composable
fun ImportDialogs(step: ImportStep?, onPick: (TamaDevice, ByteArray) -> Unit, onInstall: (TamaDevice, ByteArray) -> Unit, onDismiss: () -> Unit) {
    when (step) {
        null -> {}
        is ImportStep.Failed -> AlertDialog(onDismiss, confirmButton = { TextButton(onDismiss) { Text("OK") } },
            title = { Text("Can't import") }, text = { Text(step.message) })
        ImportStep.Blocked -> AlertDialog(onDismiss, confirmButton = { TextButton(onDismiss) { Text("OK") } },
            title = { Text("One Tama at a time") },
            text = { Text("The free version plays one classic Tama alongside Tomomix. Premium unlocks as many as you like.") })
        is ImportStep.Choose -> AlertDialog(onDismiss, confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
            title = { Text("Which Tama is this?") },
            text = {
                Column {
                    Text("This file could be one of these. Pick the toy you dumped it from.")
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(step.candidates) { d ->
                            ListItem(headlineContent = { Text(d.title) },
                                supportingContent = { Text(familyLabel(d.family)) },
                                modifier = Modifier.clickable { onPick(d, step.rom) })
                        }
                    }
                }
            })
        is ImportStep.Confirm -> AlertDialog(onDismiss,
            confirmButton = { TextButton({ onInstall(step.device, step.rom) }) { Text(if (step.replacing) "Replace" else "Add") } },
            dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
            title = { Text(step.device.title) },
            text = {
                Text(if (step.replacing) "You already have this Tama. Replacing its firmware starts it over (a backup of its save is kept)."
                else "Add this Tama to your gallery?")
            })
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
