package com.fluorescente.tomomix.tomomix

import com.fluorescente.tomomix.data.Paths
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Tomomix's one save file and its album (iOS TomomixStore / TomomixAlbum). */
object TomomixStore {
    @Serializable
    data class SaveFile(
        val brain: TomoBrain,
        val timeOffset: Long = 0,
        val pausedAt: Long? = null,
        val muted: Boolean = false,
        val waitingForStar: Boolean = false,
        val petName: String? = null,
        val outdoors: Boolean = false,
        val evolutionShown: Long? = null,
        val parting: TomoCharacter? = null,
    )

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val dir get() = File(Paths.root, "tomomix").apply { mkdirs() }
    val saveFile: File get() = File(dir, "tomomix.json")
    val albumFile: File get() = File(dir, "album.json")

    fun exists() = saveFile.exists()

    fun load(): SaveFile? = runCatching { json.decodeFromString(SaveFile.serializer(), saveFile.readText()) }.getOrNull()

    @Synchronized
    fun write(file: SaveFile) {
        val tmp = File(saveFile.path + ".tmp")
        tmp.writeText(json.encodeToString(SaveFile.serializer(), file))
        tmp.renameTo(saveFile)
    }

    /** A brand-new save: a shooting star is waiting to be caught. */
    fun createNew() {
        write(SaveFile(brain = TomoBrain.new(System.currentTimeMillis()), waitingForStar = true, outdoors = true))
    }

    fun remove() { saveFile.delete() }

    fun backupFiles(): List<File> = listOf(saveFile, albumFile)

    /** Background catch-up: true if a call for attention started. */
    fun catchUp(now: Long = System.currentTimeMillis()): Boolean {
        val f = load() ?: return false
        if (f.pausedAt != null || f.waitingForStar) return false
        val events = f.brain.advance(now + f.timeOffset)
        write(f)
        return events.any { it is TomoBrain.Event.CallStarted }
    }
}

object TomomixAlbum {
    @Serializable
    data class Entry(
        val id: Long, val character: TomoCharacter, val name: String, val from: Long, val to: Long,
        val ageYears: Int, val farewell: Farewell,
    ) {
        @Serializable enum class Farewell { newStar, ending }
    }

    fun load(): List<Entry> = runCatching {
        TomomixStore.json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Entry.serializer()), TomomixStore.albumFile.readText())
    }.getOrDefault(emptyList())

    private fun write(entries: List<Entry>) {
        val f = TomomixStore.albumFile
        val tmp = File(f.path + ".tmp")
        tmp.writeText(TomomixStore.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Entry.serializer()), entries))
        tmp.renameTo(f)
    }

    fun add(brain: TomoBrain, name: String?, farewell: Entry.Farewell, at: Long) {
        if (brain.phase == TomoBrain.Phase.star) return
        val entries = load().toMutableList()
        if (entries.any { it.id == brain.birthTime }) return
        entries.add(0, Entry(brain.birthTime, brain.character, name ?: "", brain.birthTime, brain.departedAt ?: at, brain.ageYears, farewell))
        write(entries)
    }

    // Forms still to collect (silhouettes)

    private const val seenKey = "tomomixSeenForms"
    private val prefs get() = com.fluorescente.tomomix.TomomixApp.instance.getSharedPreferences("tomomix", 0)

    /** Remembers a child or teen form once the player has seen it: it counts as collected without having to leave at that stage. */
    fun markSeen(character: TomoCharacter) {
        if (character.stage != TomoCharacter.Stage.child && character.stage != TomoCharacter.Stage.teen) return
        val seen = prefs.getStringSet(seenKey, emptySet()) ?: emptySet()
        if (character.name in seen) return
        prefs.edit().putStringSet(seenKey, seen + character.name).apply()
    }

    /** Forms not collected yet, shown as silhouettes after the album's tomomixis: a grown-up until one of that kind has left (it's in the album), a child or teen until the player has seen it. Not the baby. */
    fun missing(entries: List<Entry>): List<TomoCharacter> {
        val seen = prefs.getStringSet(seenKey, emptySet()) ?: emptySet()
        val kept = entries.map { it.character }.toSet()
        return TomoCharacter.entries.filter { c ->
            when (c.stage) {
                TomoCharacter.Stage.baby -> false
                TomoCharacter.Stage.adult -> c !in kept
                TomoCharacter.Stage.child, TomoCharacter.Stage.teen -> c !in kept && c.name !in seen
            }
        }
    }

    fun merge(incoming: List<Entry>, alive: TomoBrain?) {
        val byId = load().associateBy { it.id }.toMutableMap()
        for (e in incoming) if (e.id !in byId) byId[e.id] = e
        if (alive != null && alive.phase != TomoBrain.Phase.departed) byId.remove(alive.birthTime)
        write(byId.values.sortedByDescending { it.to })
    }
}
