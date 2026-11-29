package com.fluorescente.tomomix.data

import android.content.Context
import android.net.Uri
import com.fluorescente.tomomix.core.TamaDevice
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A Tama's save as one file the player can keep or move to another phone:
 * a zip of its save files plus which Tama it belongs to. The firmware is
 * never included.
 */
object SaveTransfer {
    const val MIME = "application/zip"

    fun fileName(d: TamaDevice) = "${d.title} save.tomosave"

    fun export(ctx: Context, d: TamaDevice, uri: Uri) {
        ctx.contentResolver.openOutputStream(uri)!!.use { os ->
            ZipOutputStream(os).use { z ->
                z.putNextEntry(ZipEntry("device.txt")); z.write(d.id.toByteArray()); z.closeEntry()
                for (f in Backups.saveFiles(d.id).filter { it.exists() }) {
                    z.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
                }
            }
        }
    }

    /** Replaces the save (after backing it up). Call with the engine stopped. */
    fun import(ctx: Context, d: TamaDevice, uri: Uri) {
        val entries = HashMap<String, ByteArray>()
        ctx.contentResolver.openInputStream(uri)!!.use { ins ->
            ZipInputStream(ins).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (!e.isDirectory && e.size < 16L * 1024 * 1024) entries[File(e.name).name] = z.readBytes()
                }
            }
        }
        val id = entries["device.txt"]?.toString(Charsets.UTF_8)
            ?: throw IllegalArgumentException("This isn't a Tomomix save file.")
        require(id == d.id) { "This save belongs to another Tama ($id)." }
        val allowed = Backups.saveFiles(d.id).associateBy { it.name }
        Backups.make(d.id, SaveBackup.Reason.BEFORE_IMPORT)
        for (f in allowed.values) f.delete()
        for ((name, bytes) in entries) allowed[name]?.let { target ->
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".tmp"); tmp.writeBytes(bytes); tmp.renameTo(target)
        }
        Settings.markSyncedNow(d.id)
    }
}
