package com.fluorescente.tomomix.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "mary" is saved as "Mary", for anything a player names. The toys that are written small, "iD" and "m!x", stay as they
 * are. Not while typing: that breaks keyboards that compose letters, like the Japanese one. iOS: TamaNames.capitalized.
 */
fun capitalizedName(name: String): String = name.trim().let { n ->
    if (n.startsWith("iD") || n.startsWith("m!x")) n else n.replaceFirstChar { it.titlecaseChar() }
}

/** What [GalleryCore] needs from the device it runs on (the app's files and settings, or a test's fakes). */
interface GalleryHost {
    /** A new page controller for this pet, reading its saved files. */
    fun makeController(device: TamaDevice): PageController
    /** Remembers the owned pets' order (and refreshes the widget). */
    fun persist(owned: List<TamaDevice>)
    /** Remembers which pets are archived (Premium), oldest first. */
    fun persistArchived(ids: List<String>) {}
    fun soundForeground(on: Boolean)
    /** The pet's files and settings move to another id (renumbering a copy). */
    suspend fun moveFiles(from: String, to: String)
    /** Makes a brand-new Tomomix save (the falling star). */
    fun createNewTomomix()
    fun setTamaName(id: String, name: String?)
    fun copyOf(model: TamaDevice, number: Int): TamaDevice
    val sync: SyncEngine
    fun log(message: String)
}

/**
 * The set of owned Tamas and one controller each, and which page's engine runs (port of the iOS
 * GalleryViewModel). Only the page on screen has its engine running, while the app is in the
 * foreground (and the toy it is connected with, if that is one of these: [playTogether]). The app's instance is [Gallery]; tests run two of these as two devices.
 */
open class GalleryCore(private val host: GalleryHost) {
    protected val _owned = MutableStateFlow<List<TamaDevice>>(emptyList())
    val owned: StateFlow<List<TamaDevice>> = _owned.asStateFlow()

    /** Put away by the player (Premium): paused, and off the pages, dots, widget picker and
     *  switcher grid until restored. Oldest archived first. iOS: GalleryViewModel.archivedDevices. */
    protected val _archived = MutableStateFlow<List<TamaDevice>>(emptyList())
    val archived: StateFlow<List<TamaDevice>> = _archived.asStateFlow()

    /** Every pet on this device, on the pages or archived. */
    val allDevices get() = _owned.value + _archived.value

    /**
     * Bumped whenever a page's controller is swapped for a new one (its firmware
     * was replaced), so the screen lets go of the old one. Without it the page
     * kept showing the stopped controller's last picture.
     */
    protected val _controllersVersion = MutableStateFlow(0)
    val controllersVersion: StateFlow<Int> = _controllersVersion.asStateFlow()

    protected val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected.asStateFlow()

    protected val controllers = mutableMapOf<String, PageController>()
    private var foreground = false
    val isForeground get() = foreground
    protected var live: String? = null

    protected fun persist() = host.persist(_owned.value)
    protected fun persistArchived() = host.persistArchived(_archived.value.map { it.id })

    fun controller(device: TamaDevice): PageController = controllers.getOrPut(device.id) { host.makeController(device) }

    fun device(id: String) = _owned.value.firstOrNull { it.id == id }

    /** Like [device], but archived pets count too. */
    fun anyDevice(id: String) = allDevices.firstOrNull { it.id == id }

    /** Tamas that count toward the free tier's limit (Tomomix doesn't). Archived ones count. */
    val emulatedCount get() = allDevices.count { it.family != Family.TOMOMIX }
    val hasTomomix get() = allDevices.any { it.family == Family.TOMOMIX }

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
        host.soundForeground(foreground)
        syncLive()
    }

    /** Pages whose engine was started (a synced pet held elsewhere isn't). */
    protected val started = mutableSetOf<String>()

    /** Two toys connected with each other on this phone ([LocalLink]): both run while either's page is up. */
    private var together = emptySet<String>()

    /** This pet's engine was started by its page, or because it plays [together] with that one. */
    fun isUp(id: String) = id in started

    fun playTogether(a: String, b: String) { together = setOf(a, b); syncLive() }
    fun playAlone() { together = emptySet(); syncLive() }

    /** Starts the selected page's engine and stops any other, but the one it plays [together] with. */
    protected fun syncLive() {
        val want = if (foreground) _selected.value else null
        if (want != null && want !in together) together = emptySet()
        val up = if (want == null) emptySet() else together + want
        for (id in started.filter { it !in up }) { started.remove(id); controllers[id]?.disappear() }
        val was = live
        live = want
        for (id in up) if (id !in started && (id != want || was != want)) device(id)?.let { start(it) }
    }

    /** A synced pet another device holds is brought here first (Sync); the page shows where it is meanwhile. */
    private fun start(d: TamaDevice) {
        if (!host.sync.mayStart(d)) { host.log("not starting ${d.id}: sync says wait"); return }
        host.log("starting ${d.id}")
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
        host.log("stopping ${device.id} for sync${if (replacing) " (its synced copy goes in next)" else ""}")
        started.remove(device.id)
        // Replacing its files: the stopped controller stays until syncApplied. Dropping it now let
        // a redraw make a new one from the OLD files while the synced copy was still being written,
        // and that one later saved the old pet over it (a newborn Tomomix replaced a grown one).
        val c = if (replacing) controllers[device.id] else controllers.remove(device.id)
        c?.stopForSync()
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
        controllers[device.id]?.flushForSync()
    }

    /** Sync keeps two of the same pet: [device] becomes copy [number] of its model. Its files,
     *  settings and page move along; nothing is lost. */
    suspend fun renumber(device: TamaDevice, number: Int) {
        val target = host.copyOf(device, number)
        stopForSync(device)
        if (live == device.id) live = null
        host.moveFiles(device.id, target.id)
        val moved = host.copyOf(device, number)
        _owned.value = _owned.value.map { if (it.id == device.id) moved else it }
        if (_archived.value.any { it.id == device.id }) {
            _archived.value = _archived.value.map { if (it.id == device.id) moved else it }
            persistArchived()
        }
        persist()
        if (_selected.value == device.id) _selected.value = moved.id
        syncLive()
    }

    fun addTomomix() {
        // An archived tomomix comes back instead of a second one.
        _archived.value.firstOrNull { it.family == Family.TOMOMIX }?.let { restore(it); return }
        if (hasTomomix) return
        host.createNewTomomix()
        _owned.value = _owned.value + Catalog.tomomix
        persist()
        _selected.value = Catalog.tomomix.id
        syncLive()
    }

    /** The player gave this Tama its own name (null or blank: back to its model's name). */
    fun rename(device: TamaDevice, name: String?) {
        host.setTamaName(device.id, name)
        val renamed = device.withTitle(name)
        _owned.value = _owned.value.map { if (it.id == device.id) renamed else it }
        _archived.value = _archived.value.map { if (it.id == device.id) renamed else it }
        controllers[device.id]?.renamed(renamed)
        persist()
    }

    // Pause All / Resume All

    /** Every pet on the pages that can be is paused: the drawer offers Resume All. iOS: GalleryViewModel.everyDevicePaused. */
    fun everyDevicePaused(): Boolean = _owned.value.any { controller(it).state.value.paused } &&
        _owned.value.all { d -> controller(d).let { it.state.value.paused || !it.canTogglePause } }

    /** Devices drawer → Pause All: each one paused as its ⋯ Pause would. Archived ones already are; a connected one goes on. */
    fun pauseAll() {
        for (d in _owned.value) controller(d).let { if (!it.state.value.paused) it.togglePauseByHand() }
    }

    /** Devices drawer → Resume All. The live page resumes as its ⋯ Resume would; the others only
     *  have their time start again, and start running when they're opened. iOS: GalleryViewModel.resumeAll. */
    fun resumeAll() {
        for (d in _owned.value) {
            val c = controller(d)
            if (!c.state.value.paused) continue
            if (live == d.id || c !is TamaController) c.togglePause() else c.resumeOffScreen()
        }
    }

    // Archive (Premium)

    /** Puts a pet away: pauses it (its clock stops, like Pause in ⋯, which also saves it) and
     *  moves it off the pages into Archived. Nothing on disk is deleted. iOS: GalleryViewModel.archive. */
    fun archive(device: TamaDevice) {
        val index = _owned.value.indexOfFirst { it.id == device.id }
        if (index < 0) return
        val c = controller(device)
        if (!c.state.value.paused) c.togglePause()
        if (live == device.id) {
            if (started.remove(device.id)) c.disappear()
            live = null
        }
        _owned.value = _owned.value.filter { it.id != device.id }
        _archived.value = _archived.value + device
        persistArchived()
        persist()
        if (_selected.value == device.id) {
            // The page next to it takes its place (the one before, at the end).
            val rest = _owned.value
            _selected.value = if (rest.isEmpty()) null else rest[minOf(index, rest.size - 1)].id
        }
        syncLive()
    }

    /** Brings an archived pet back, at the end of the pages and still paused: Resume in ⋯ (or a
     *  tap on its screen) starts its time again. */
    fun restore(device: TamaDevice) {
        if (_archived.value.none { it.id == device.id }) return
        _archived.value = _archived.value.filter { it.id != device.id }
        _owned.value = _owned.value + device
        persistArchived()
        persist()
        _selected.value = device.id
        syncLive()
    }

    /** Sync setup: every pet here joins the group, so archived ones come back first (still paused). */
    fun restoreAllArchived() {
        if (_archived.value.isEmpty()) return
        _owned.value = _owned.value + _archived.value
        _archived.value = emptyList()
        persistArchived()
        persist()
    }
}
