package com.fluorescente.tomomix.data

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import java.io.File
import java.util.Calendar
import java.util.Properties

/** One snapshot of a device's save files (port of the iOS SaveBackup). */
data class SaveBackup(val folder: File, val createdAt: Long, val reason: Reason) {
    enum class Reason(val label: String) {
        AUTOMATIC(tr(R.string.automatic)), MANUAL(tr(R.string.saved_by_you)), BEFORE_IMPORT(tr(R.string.before_importing_a_save)),
        BEFORE_RESTART(tr(R.string.before_a_restart)), BEFORE_RESTORE(tr(R.string.before_restoring_a_backup)),
        BEFORE_NEW_STAR(tr(R.string.before_a_new_shooting_star)), BEFORE_DOWNLOADS(tr(R.string.before_changing_downloads)),
        BEFORE_SYNC(tr(R.string.before_a_synced_copy)),
    }
    val frame: File? get() = File(folder, FRAME).takeIf { it.exists() }

    companion object {
        const val META = "backup.properties"
        const val FRAME = "frame.png"
    }
}

/**
 * Automatic and manual backups of a device's save. Same rules as the iOS
 * app: an automatic one at most hourly, only when something changed;
 * keep the 3 newest plus the newest of each of the last 7 days.
 */
object Backups {
    private const val AUTOMATIC_INTERVAL_MS = 3_600_000L

    /** The files that make up a device's progress (never the firmware). */
    fun saveFiles(id: String): List<File> =
        if (id == "tomomix") com.fluorescente.tomomix.tomomix.TomomixStore.backupFiles()
        else Paths.saveFiles(id).filter { !it.name.endsWith(".lock") }

    fun list(id: String): List<SaveBackup> {
        val dir = Paths.backups(id)
        return (dir.listFiles() ?: emptyArray()).mapNotNull { folder ->
            if (folder.name.startsWith(".")) return@mapNotNull null
            val meta = File(folder, SaveBackup.META)
            if (!meta.exists()) return@mapNotNull null
            val p = Properties().apply { meta.inputStream().use { load(it) } }
            val at = p.getProperty("createdAt")?.toLongOrNull() ?: return@mapNotNull null
            val reason = runCatching { SaveBackup.Reason.valueOf(p.getProperty("reason")) }.getOrDefault(SaveBackup.Reason.AUTOMATIC)
            SaveBackup(folder, at, reason)
        }.sortedByDescending { it.createdAt }
    }

    /** Call only with the device's engine stopped, right after a save. */
    @Synchronized
    fun make(id: String, reason: SaveBackup.Reason): Boolean {
        val present = saveFiles(id).filter { it.exists() }
        if (present.isEmpty()) return false
        val now = System.currentTimeMillis()
        list(id).firstOrNull()?.let { newest ->
            val age = now - newest.createdAt
            if (reason == SaveBackup.Reason.AUTOMATIC && age in 0 until AUTOMATIC_INTERVAL_MS) return false
            val lastChange = present.maxOf { it.lastModified() }
            if (age >= 0 && lastChange <= newest.createdAt) return false
        }
        val dir = Paths.backups(id).apply { mkdirs() }
        val name = (now / 1000).toString()
        val final = File(dir, name)
        if (final.exists()) return false
        val temp = File(dir, ".$name.tmp")
        return try {
            temp.deleteRecursively()
            temp.mkdirs()
            for (f in present) f.copyTo(File(temp, f.name), overwrite = true)
            Paths.frame(id).takeIf { it.exists() }?.copyTo(File(temp, SaveBackup.FRAME), overwrite = true)
            Properties().apply {
                setProperty("createdAt", now.toString())
                setProperty("reason", reason.name)
            }.also { p -> File(temp, SaveBackup.META).outputStream().use { p.store(it, null) } }
            temp.renameTo(final).also { if (it) prune(id) }
        } catch (e: Exception) {
            temp.deleteRecursively()
            false
        }
    }

    private fun prune(id: String) {
        val all = list(id)
        val keep = all.take(3).map { it.folder }.toMutableSet()
        val cutoff = System.currentTimeMillis() - 7L * 86_400_000
        val days = mutableSetOf<Int>()
        val cal = Calendar.getInstance()
        for (b in all) {
            if (b.createdAt < cutoff) continue
            cal.timeInMillis = b.createdAt
            if (days.add(cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR))) keep += b.folder
        }
        all.filter { it.folder !in keep }.forEach { it.folder.deleteRecursively() }
    }

    /** Puts a backup back. The current save is backed up first. */
    fun restore(id: String, backup: SaveBackup) {
        val files = saveFiles(id)
        require(files.any { File(backup.folder, it.name).exists() }) { tr(R.string.this_backup_is_empty) }
        make(id, SaveBackup.Reason.BEFORE_RESTORE)
        val staged = files.mapNotNull { live ->
            val saved = File(backup.folder, live.name)
            if (!saved.exists()) null else File(live.path + ".restoring").also { saved.copyTo(it, overwrite = true) } to live
        }
        for (live in files) live.delete()
        for ((tmp, live) in staged) tmp.renameTo(live)
        File(Paths.saves, "$id.lock").delete()
        backup.frame?.copyTo(Paths.frame(id), overwrite = true)
        Settings.markSyncedNow(id)
    }

    fun deleteAll(id: String) { Paths.backups(id).deleteRecursively() }
}
