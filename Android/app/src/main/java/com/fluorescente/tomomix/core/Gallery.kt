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
    private var live: String? = null

    fun load() {
        val imported = Catalog.all().flatMap { Catalog.owned(it) }
        val all = buildList {
            addAll(imported)
            if (TomomixStore.exists()) add(Catalog.tomomix)
        }
        val byId = all.associateBy { it.id }.toMutableMap()
        val ordered = Settings.ownedOrder().mapNotNull { byId.remove(it) } + all.filter { it.id in byId }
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

    /** Starts the selected page's engine and stops any other. */
    private fun syncLive() {
        val want = if (foreground) _selected.value else null
        if (want == live) return
        live?.let { id -> controllers[id]?.disappear() }
        live = want
        want?.let { id -> device(id)?.let { controller(it).appear() } }
    }

    /** Before replacing an owned Tama's firmware: stop its engine for good (see TamaController.stopForReplace). */
    suspend fun stopForReplace(device: TamaDevice) {
        val c = controllers.remove(device.id)
        if (live == device.id) live = null
        (c as? TamaController)?.stopForReplace()
    }

    fun deviceImported(device: TamaDevice) {
        controllers.remove(device.id)?.disappear()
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
