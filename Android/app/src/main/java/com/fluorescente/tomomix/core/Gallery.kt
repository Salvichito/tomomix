package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomomixController
import com.fluorescente.tomomix.tomomix.TomomixStore
import com.fluorescente.tomomix.widget.TamaWidget

/**
 * The set of owned Tamas and one controller each (port of the iOS
 * GalleryViewModel). Exactly one page's engine runs at a time: the one on
 * screen, while the app is in the foreground.
 */
object Gallery : GalleryCore(AndroidGalleryHost) {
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


    /** Before replacing an owned Tama's firmware: stop its engine for good (see TamaController.stopForReplace). */
    suspend fun stopForReplace(device: TamaDevice) {
        val c = controllers.remove(device.id)
        started.remove(device.id)
        if (live == device.id) live = null
        (c as? TamaController)?.stopForReplace()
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

/** The app's own files and settings, for the app's [Gallery]. */
object AndroidGalleryHost : GalleryHost {
    override fun makeController(device: TamaDevice): PageController =
        if (device.family == Family.TOMOMIX) TomomixController() else TamaController(device)
    override fun persist(owned: List<TamaDevice>) {
        Settings.setOwnedOrder(owned.map { it.id })
        TamaWidget.refresh()
    }
    override fun soundForeground(on: Boolean) = SoundPolicy.foreground(on)
    override suspend fun moveFiles(from: String, to: String) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Paths.move(from, to) }
        Settings.moveId(from, to)
    }
    override fun createNewTomomix() {
        Settings.tomomixRemovedByPlayer = false
        TomomixStore.createNew()
    }
    override fun setTamaName(id: String, name: String?) = Settings.setTamaName(id, name)
    override fun copyOf(model: TamaDevice, number: Int) = Catalog.copyOf(model, number)
    override val sync: SyncEngine get() = Sync
    override fun log(message: String) { android.util.Log.i("TomoSync", message) }
}
