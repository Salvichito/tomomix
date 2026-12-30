package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomomixController
import com.fluorescente.tomomix.tomomix.TomomixStore
import com.fluorescente.tomomix.ui.supportsHearts
import com.fluorescente.tomomix.widget.TamaWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
        val everything = (Settings.ownedOrder().mapNotNull { byId.remove(it) } + all.filter { it.id in byId }).distinctBy { it.id }
        // Archived pets (Premium) stay off the pages; ids whose pet is gone are forgotten.
        val archivedIds = Settings.archivedIds()
        val ordered = everything.filter { it.id !in archivedIds }
        _archived.value = archivedIds.mapNotNull { id -> everything.firstOrNull { it.id == id } }
        if (_archived.value.size != archivedIds.size) persistArchived()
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
        ForegroundCatchUp.yieldTo(device) // or it may be catching up behind the Devices drawer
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
        // Importing over an archived pet brings it back to the pages.
        if (_archived.value.any { it.id == device.id }) {
            _archived.value = _archived.value.filter { it.id != device.id }
            persistArchived()
        }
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
        // Catching up behind the Devices drawer: it mustn't save itself back.
        ForegroundCatchUp.forget(device.id)
        // An archived tomomix may have no controller yet (archived before this launch): make one,
        // so its save is really removed (the branch below only covers emulated pets).
        val c = controllers.remove(device.id)
            ?: if (device.family == Family.TOMOMIX && _archived.value.any { it.id == device.id }) TomomixController() else null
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
        if (_archived.value.any { it.id == device.id }) {
            _archived.value = _archived.value.filter { it.id != device.id }
            persistArchived()
        }
        persist()
        if (_selected.value == device.id) _selected.value = _owned.value.firstOrNull()?.id
        syncLive()
    }

    // Devices drawer refresh

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** The page that stepped aside so the pets sharing its core could catch up. */
    private var lent: String? = null
    private var refreshJob: Job? = null

    /**
     * The Devices drawer opened, its refresh button was tapped, or it has been open another
     * minute: catch every pet up and redraw its card. First-gen toys share one core, and so do Tama-Go/Friends, Meets/On and the
     * rest of each family: when the page on screen is one of them and another needs it, it's saved
     * and stopped for a moment, but not every minute (its sound would cut out): those wait for the
     * button or the next opening. Main thread. iOS: GalleryViewModel.refreshDevices.
     */
    fun refreshDevices(reason: DeviceRefresh.Reason, mayStopPage: Boolean) {
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            val away = reason.minAwaySecs
            val current = _selected.value?.let { device(it) }
            val c = current?.let { controllers[it.id] }
            var familyFree = false
            if (current != null && c is TamaController) {
                if (c.isRunning()) {
                    if (mayStopPage && reason != DeviceRefresh.Reason.TIMER && c.canStepAside && ForegroundCatchUp.anyoneDue(current, away)) {
                        lent = current.id
                        c.stopForReplace() // saves its picture too
                        familyFree = true
                    } else c.refreshCard()
                } else familyFree = !c.isStarting
            } else (c as? TomomixController)?.let { if (it.isRunning) it.publishFrameNow() }
            ForegroundCatchUp.start(current, familyFree, away, phoneGames = true) { returnLentPage() }
            // The tomomix has no core to wait for: one step brings it up to now.
            val tomo = _owned.value.firstOrNull { it.family == Family.TOMOMIX } ?: return@launch
            if (tomo.id == _selected.value || !Sync.mayRunInBackground(tomo.id)) return@launch
            val t = controller(tomo) as? TomomixController ?: return@launch
            if (!t.paused && System.currentTimeMillis() - Paths.frame(tomo.id).lastModified() > away * 1000) t.handleWidgetAction(null)
        }
    }

    /**
     * The drawer's "Fill Every Heart" (Premium), once confirmed: see [HeartsFill]. Archived pets
     * are left alone. Main thread. iOS: GalleryViewModel.fillEveryHeart.
     */
    fun fillEveryHeart(mayStopPage: Boolean) {
        if (HeartsFillStatus.running.value) return
        HeartsFillStatus.begin(0, 0, emptyList())
        scope.launch {
            refreshJob?.join()
            val job = launch { startFilling(mayStopPage) }
            refreshJob = job
            job.join()
            ForegroundCatchUp.join()
            HeartsFillStatus.end(tell = isForeground)
        }
    }

    private suspend fun startFilling(mayStopPage: Boolean) {
        ForegroundCatchUp.stopAndWait()
        var filled = 0
        var skipped = 0
        val waiting = mutableListOf<TamaDevice>()
        // The page on screen, if it plays or is about to: it fills its own.
        var playing: TamaController? = null
        for (d in _owned.value) {
            if (d.family == Family.TOMOMIX) {
                val done = Sync.mayRunInBackground(d.id) && (controller(d) as? TomomixController)?.fillHearts() == true
                if (done) filled++ else skipped++
                continue
            }
            if (!supportsHearts(d)) continue
            val c = controllers[d.id] as? TamaController
            if (d.id == _selected.value && c != null && (lent == d.id || c.isRunning() || c.isStarting)) {
                playing = c
                filled++
            } else if (c != null && isUp(d.id) && c.isRunning()) { // connected with the page on screen
                c.fillHearts()
                filled++
            } else if (HeartsFill.canFill(d)) waiting += d else skipped++
        }
        for (d in waiting) HeartsFill.set(d.id, true)
        HeartsFillStatus.begin(filled, skipped, waiting.map { it.id })

        // Pets sharing the page's core need it for a moment.
        var familyFree = false
        if (playing != null) {
            val id = playing.device.id
            val needed = ForegroundCatchUp.anyoneDue(playing.device, 60.0)
            if (lent == null && needed && mayStopPage && playing.isRunning() && playing.canStepAside) {
                lent = id
                playing.stopForReplace() // saves its picture too
            }
            if (lent == id) {
                HeartsFill.set(id, true) // when it plays on
                if (needed) familyFree = true else returnLentPage()
            } else playing.fillHearts()
        }
        ForegroundCatchUp.start(playing?.device, familyFree, phoneGames = true) { returnLentPage() }
    }

    /** The pets sharing its core are done, or the drawer closed: the page that stepped aside plays
     *  on, if it's still the one on screen (starting it stops a catch-up still going). */
    fun returnLentPage() {
        scope.launch {
            refreshJob?.join()
            val id = lent ?: return@launch
            lent = null
            if (live == id && id in started) controllers[id]?.appear()
        }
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
    override fun persistArchived(ids: List<String>) {
        Settings.setArchivedIds(ids)
        for (id in ids) HeartsFill.set(id, false)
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
