package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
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
        val name = runCatching {
            val column = android.provider.OpenableColumns.DISPLAY_NAME
            ctx.contentResolver.query(uri, arrayOf(column), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        if (name.endsWith(".zip", ignoreCase = true))
            return@withContext ImportStep.Failed(tr(R.string.extract_firmware))
        val bytes = runCatching { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrNull()
            ?.let(Catalog::wholeDump)?.let(Catalog::padShortDump)
            ?: return@withContext ImportStep.Failed(tr(R.string.could_not_read_the_selected_file))
        val d = if (bytes.size > 16 * 1024 * 1024) Catalog.Detection(emptyList(), false) else Catalog.detect(bytes)
        when {
            Catalog.isParadise(bytes) -> ImportStep.Failed(tr(R.string.paradise_unsupported))
            d.pixIssue == Catalog.PixIssue.GENERAL_PLUS -> ImportStep.Failed(tr(R.string.pix_generalplus))
            d.pixIssue == Catalog.PixIssue.UNSUPPORTED -> ImportStep.Failed(tr(R.string.pix_unsupported))
            bytes.size == 0x1000000 && d.candidates.isEmpty() -> ImportStep.Failed(tr(R.string.smart_bad_rom))
            d.candidates.isEmpty() -> {
                val sizes = Catalog.all().map { it.romSize }.filter { it > 0 }.distinct().sorted()
                    .joinToString(", ") { tr(R.string.x_mb, it / (1024 * 1024)) }
                ImportStep.Failed(tr(R.string.this_file_is_x_bytes_which_doesn_t_match, bytes.size, sizes))
            }
            d.certain -> confirmOrBlock(bytes, d.candidates.first())
            else -> ImportStep.Choose(bytes, d.candidates)
        }
    }

    /** Set by a synced pet's "Add ROM" page: the ROM becomes that pet (same id, so its synced save follows). */
    var target: TamaDevice? = null

    fun confirmOrBlock(rom: ByteArray, device: TamaDevice): ImportStep {
        val model = Catalog.findModel(device.modelID) ?: device
        val owned = Catalog.owned(model)
        val target = target.also { target = null }
        if (target != null && target.modelID == model.modelID && Gallery.device(target.id) == null) return ImportStep.Confirm(rom, target)
        if (owned.isEmpty()) com.fluorescente.tomomix.core.Sync.syncedCopy(model)?.let { return ImportStep.Confirm(rom, it) }
        // Already has this model: ask whether to add another or replace one.
        if (owned.isNotEmpty()) return ImportStep.Confirm(rom, model, owned)
        if (Gallery.emulatedCount >= 1 && !Premium.isPremium) return ImportStep.Blocked(rom, model)
        return ImportStep.Confirm(rom, Catalog.copyOf(model, 1))
    }

    /** "Add Another": a new Tama of a model the player already has, next to the others. */
    fun addAnother(rom: ByteArray, model: TamaDevice): ImportStep {
        com.fluorescente.tomomix.core.Sync.syncedCopy(model)?.let { return ImportStep.Confirm(rom, it) }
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
        is ImportStep.Failed -> AlertDialog(onDismiss, confirmButton = { TextButton(onDismiss) { Text(tr(R.string.ok)) } },
            text = { Text(step.message) })
        is ImportStep.Blocked -> {
            // The activity shows Premium until the pending import can continue.
            LaunchedEffect(step) { if (step.adding) onAddAnother(step.device, step.rom) else onPick(step.device, step.rom) }
        }
        // Several devices share this ROM size (iOS: the "Device" picker).
        is ImportStep.Choose -> AlertDialog(onDismiss, confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text(tr(R.string.cancel)) } },
            title = { Text(tr(R.string.which_device_is_it)) },
            text = {
                Column {
                    Text(if (step.candidates.first().family == Family.CTAMA)
                        tr(R.string.this_looks_like_a_x_but_this_version_isn, step.candidates.first().title)
                    else tr(R.string.this_file_s_size_matches_more_than_one_d))
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(step.candidates) { d ->
                            TomoListItem(headlineContent = { Text(d.title) }, supportingContent = { Text(familyLabel(d.family)) },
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
                    TextButton({ onAddAnother(step.device, step.rom) }) { Text(tr(R.string.add_another)) }
                    step.owned.forEach { d ->
                        TextButton({ onInstall(d, step.rom) }) {
                            Text(if (step.owned.size == 1) tr(R.string.replace_it) else tr(R.string.replace_x, d.title),
                                color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onDismiss) { Text(tr(R.string.cancel)) }
                }
            },
            title = { Text(tr(R.string.you_already_have_a_x, step.device.modelTitle)) },
            // Android keeps a backup of the save it replaces (iOS doesn't).
            text = { Text(tr(R.string.add_another_one_to_raise_side_by_side_or)) })
    }
}

fun familyLabel(f: Family) = when (f) {
    Family.CTAMA -> tr(R.string.colour)
    Family.V1 -> tr(R.string.first_generation)
    Family.T7 -> tr(R.string.tama_go_friends)
    Family.T18 -> tr(R.string.meets_on)
    Family.V3 -> tr(R.string.connection_2)
    Family.SMART -> "Smart"
    Family.PIX -> "Pix"
    Family.MIX -> "m!x" // the toy's own name, not translated
    Family.J2ME -> tr(R.string.phone_game)
    Family.TOMOMIX -> tr(R.string.built_in)
}
