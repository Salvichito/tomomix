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

    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected.asStateFlow()

    private val controllers = mutableMapOf<String, PageController>()
    private var foreground = false
    private var live: String? = null

    fun load() {
        val imported = Catalog.all().filter { Paths.rom(it.id).exists() }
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

    fun setForeground(on: Boolean) {
        foreground = on
        SoundPolicy.foreground(on)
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

    fun deviceImported(device: TamaDevice) {
        controllers.remove(device.id)?.disappear()
        if (live == device.id) live = null
        if (_owned.value.none { it.id == device.id }) _owned.value = _owned.value + device
        persist()
        _selected.value = device.id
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
        if (device.family == Family.TOMOMIX) Settings.tomomixRemovedByPlayer = true
        _owned.value = _owned.value.filter { it.id != device.id }
        persist()
        if (_selected.value == device.id) _selected.value = _owned.value.firstOrNull()?.id
        syncLive()
    }

    /** The live page's controller, if it is an emulated Tama. */
    fun current(): PageController? = _selected.value?.let { id -> device(id)?.let { controller(it) } }
}
