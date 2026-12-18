package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomomixController
import com.fluorescente.tomomix.tomomix.TomomixStore
import com.fluorescente.tomomix.widget.TamaWidget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The set of owned Tamas and one controller each (port of the iOS
 * GalleryViewModel). Exactly one page's engine runs at a time: the one on
 * screen, while the app is in the foreground.
 */
object Gallery {
    private val _owned = MutableStateFlow<List<TamaDevice>>(emptyList())
    val owned: StateFlow<List<TamaDevice>> = _owned.asStateFlow()

    /**
     * Bumped whenever a page's controller is swapped for a new one (its firmware
     * was replaced), so the screen lets go of the old one. Without it the page
     * kept showing the stopped controller's last picture.
     */
    private val _controllersVersion = MutableStateFlow(0)
    val controllersVersion: StateFlow<Int> = _controllersVersion.asStateFlow()

    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected.asStateFlow()

    private val controllers = mutableMapOf<String, PageController>()
    private var foreground = false
    val isForeground get() = foreground
    private var live: String? = null

    fun load() {
        val imported = Catalog.all().flatMap { Catalog.owned(it) }
        val all = buildList {
            addAll(imported)
            if (TomomixStore.exists()) add(Catalog.tomomix)
        }
        val byId = all.associateBy { it.id }.toMutableMap()
        // Each id once: the pager can't show two pages under one key.
        val ordered = (Settings.ownedOrder().mapNotNull { byId.remove(it) } + all.filter { it.id in byId }).distinctBy { it.id }
        _owned.value = ordered
        if (_selected.value == null || ordered.none { it.id == _selected.value }) _selected.value = ordered.firstOrNull()?.id
        persist()
    }

    private fun persist() {
        Settings.setOwnedOrder(_owned.value.map { it.id })
        TamaWidget.refresh()
    }

    fun controller(device: TamaDevice): PageController = controllers.getOrPut(device.id) {
        if (device.family == Family.TOMOMIX) TomomixController() else TamaController(device)
    }

    fun device(id: String) = _owned.value.firstOrNull { it.id == id }

    /** Tamas that count toward the free tier's limit (Tomomix doesn't). */
    val emulatedCount get() = _owned.value.count { it.family != Family.TOMOMIX }
    val hasTomomix get() = _owned.value.any { it.family == Family.TOMOMIX }

    fun select(id: String?) {
        if (_selected.value == id) return
        _selected.value = id
        syncLive()
    }

    /**
     * Counts started screens rather than keeping one flag: when a second app
     * screen opens (after an app update, from the widget) the old one can stop
     * after the new one started, and a flag would then leave every Tama off.
     */
    private var startedScreens = 0

    fun setForeground(on: Boolean) {
        startedScreens = if (on) startedScreens + 1 else maxOf(0, startedScreens - 1)
        foreground = startedScreens > 0
        SoundPolicy.foreground(foreground)
        syncLive()
    }

    /** Pages whose engine was started (a synced pet held elsewhere isn't). */
    private val started = mutableSetOf<String>()

    /** Starts the selected page's engine and stops any other. */
    private fun syncLive() {
        val want = if (foreground) _selected.value else null
        if (want == live) return
        live?.let { id -> if (started.remove(id)) controllers[id]?.disappear() }
        live = want
        want?.let { id -> device(id)?.let { start(it) } }
    }

    /** A synced pet another device holds is brought here first (Sync); the page shows where it is meanwhile. */
    private fun start(d: TamaDevice) {
        if (!Sync.mayStart(d)) { android.util.Log.i("TomoSync", "not starting ${d.id}: sync says wait"); return }
        android.util.Log.i("TomoSync", "starting ${d.id}")
        started += d.id
        controller(d).appear()
    }

    /** Starts the page on screen if it isn't running yet (Sync still decides whether it may). A
     *  no-op when it's already running, so it's safe to call whenever a page might be waiting. */
    fun ensureLive() {
        val id = live ?: return
        if (id in started) return
        device(id)?.let { start(it) }
    }

    /** Sync: start the page on screen again (its pet just arrived, or sync turned off). */
    fun restartLive() {
        val id = live ?: return
        if (id in started) { started.remove(id); controllers[id]?.disappear() }
        device(id)?.let { start(it) }
    }

    /**
     * Sync is about to put another device's copy of this pet in place: stop it
     * (saving this copy, which becomes a backup) and drop its controller, so
     * the page starts fresh from the synced files.
     */
    suspend fun stopForSync(device: TamaDevice, replacing: Boolean = false) {
        android.util.Log.i("TomoSync", "stopping ${device.id} for sync${if (replacing) " (its synced copy goes in next)" else ""}")
        started.remove(device.id)
        // Replacing its files: the stopped controller stays until syncApplied. Dropping it now let
        // a redraw make a new one from the OLD files while the synced copy was still being written,
        // and that one later saved the old pet over it (a newborn Tomomix replaced a grown one).
        val c = if (replacing) controllers[device.id] else controllers.remove(device.id)
        when (c) {
            is TamaController -> c.stopForReplace()
            is TomomixController -> c.disappearQuietly()
            else -> {}
        }
        if (replacing) replacingNow += device.id else _controllersVersion.value++
    }

    /** Pets whose files Sync is replacing right now (between stopForSync(replacing) and syncApplied). */
    private val replacingNow = mutableSetOf<String>()

    /** Sync finished putting a synced copy in place (or gave up): the page starts fresh from the files. */
    fun syncApplied(id: String) {
        replacingNow.remove(id)
        // Never started, so dropped without saving: it may hold the old files.
        controllers.remove(id)
        _controllersVersion.value++
    }

    /** Saves the pet on screen without leaving it, for a first upload. */
    suspend fun flushForSync(device: TamaDevice) {
        if (device.id !in started) return
        when (val c = controllers[device.id]) {
            is TamaController -> { c.stopForReplace(); c.appear() }
            is TomomixController -> c.save()
            else -> {}
        }
    }

    /** Before replacing an owned Tama's firmware: stop its engine for good (see TamaController.stopForReplace). */
    suspend fun stopForReplace(device: TamaDevice) {
        val c = controllers.remove(device.id)
        started.remove(device.id)
        if (live == device.id) live = null
        (c as? TamaController)?.stopForReplace()
    }

    /** Sync keeps two of the same pet: [device] becomes copy [number] of its model. Its files,
     *  settings and page move along; nothing is lost. */
    suspend fun renumber(device: TamaDevice, number: Int) {
        val target = Catalog.copyOf(device, number)
        stopForSync(device)
        if (live == device.id) live = null
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Paths.move(device.id, target.id) }
        Settings.moveId(device.id, target.id)
        val moved = Catalog.copyOf(device, number)
        _owned.value = _owned.value.map { if (it.id == device.id) moved else it }
        persist()
        if (_selected.value == device.id) _selected.value = moved.id
        syncLive()
    }

    /** A synced pet of a model this device has a ROM for: copies that ROM over and adds the pet
     *  (its synced save comes over when its page opens), without picking a file. iOS: addSyncedPetHere. */
    suspend fun addSyncedPetHere(device: TamaDevice) {
        val source = Catalog.owned(device).firstOrNull() ?: return
        val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.fluorescente.tomomix.data.Paths.rom(source.id).copyTo(com.fluorescente.tomomix.data.Paths.rom(device.id), overwrite = true) }.isSuccess
        }
        if (ok) deviceImported(device)
    }

    fun deviceImported(device: TamaDevice) {
        controllers.remove(device.id)?.disappear()
        started.remove(device.id)
        if (live == device.id) live = null
        if (_owned.value.none { it.id == device.id }) _owned.value = _owned.value + device
        persist()
        _selected.value = device.id
        _controllersVersion.value++
        syncLive()
    }

    fun addTomomix() {
        if (hasTomomix) return
        Settings.tomomixRemovedByPlayer = false
        TomomixStore.createNew()
        _owned.value = _owned.value + Catalog.tomomix
        persist()
        _selected.value = Catalog.tomomix.id
        syncLive()
    }

    /** The player gave this Tama its own name (null or blank: back to its model's name). */
    fun rename(device: TamaDevice, name: String?) {
        Settings.setTamaName(device.id, name)
        val renamed = device.withTitle(name)
        _owned.value = _owned.value.map { if (it.id == device.id) renamed else it }
        (controllers[device.id] as? TamaController)?.device = renamed
        persist()
    }

    fun move(from: Int, to: Int) {
        val l = _owned.value.toMutableList()
        if (from !in l.indices || to !in l.indices) return
        l.add(to, l.removeAt(from))
        _owned.value = l
        persist()
    }

    fun remove(device: TamaDevice) {
        val c = controllers.remove(device.id)
        started.remove(device.id)
        if (live == device.id) live = null
        when (c) {
            is TamaController -> c.removeData()
            is TomomixController -> c.removeData()
            else -> if (device.family != Family.TOMOMIX) TamaController(device).removeData()
        }
        _controllersVersion.value++
        if (device.family == Family.TOMOMIX) Settings.tomomixRemovedByPlayer = true
        _owned.value = _owned.value.filter { it.id != device.id }
        persist()
        if (_selected.value == device.id) _selected.value = _owned.value.firstOrNull()?.id
        syncLive()
    }

    /** The live page's controller, if it is an emulated Tama. */
    fun current(): PageController? = _selected.value?.let { id -> device(id)?.let { controller(it) } }
}
