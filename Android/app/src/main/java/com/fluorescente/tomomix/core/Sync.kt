package com.fluorescente.tomomix.core

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.core.Sync.Bringing
import com.fluorescente.tomomix.core.Sync.MissingPet
import com.fluorescente.tomomix.core.Sync.PageStatus
import com.fluorescente.tomomix.core.Sync.SetupStep
import com.fluorescente.tomomix.tomomix.TomomixNotifications
import com.fluorescente.tomomix.ui.Premium
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Base64
import java.util.UUID

/**
 * Tomomix Sync on this device (port of the iOS SyncManager): turning it on,
 * pairing, and moving each pet between the player's devices. Premium only.
 *
 * Each synced pet has one holder, the device that plays it. Opening a pet
 * held elsewhere brings it here first (silently when the other device isn't
 * playing it, otherwise by asking); a pet held here is uploaded every time it
 * stops; while it's on screen a heartbeat tells the others it's in use and
 * hands it over when one asks. Only the holder catches a pet up in the
 * background, so a call never shows on two phones.
 */
object Sync : SyncEngine(AndroidSyncHost) {
    sealed class PageStatus {
        /** A quick look at the server before playing this device's own copy. */
        data object Confirming : PageStatus()
        data object Checking : PageStatus()
        data class Busy(val other: String) : PageStatus()
        data class Asking(val other: String) : PageStatus()
        data class NoAnswer(val other: String, val savedAt: Long?) : PageStatus()
        data class Elsewhere(val other: String) : PageStatus()
        data class Offline(val other: String?) : PageStatus()
        data class Failed(val message: String) : PageStatus()
    }

    /** The long steps of turning sync on, joining or restoring, shown as a card with a step and a bar. null: no card. */
    sealed class SetupStep {
        data object Connecting : SetupStep()
        data object SettingUp : SetupStep()
        data class Uploading(val done: Int, val total: Int) : SetupStep()
        data object AlmostDone : SetupStep()
        data object Done : SetupStep()
    }

    /** A pet on its way here: who from, and how much has arrived (when known). */
    /** A pet on its way here: what's happening, with real numbers (never a bare spinner). [askUntil]:
     *  when asking stops waiting for the other device (ms); [done]/[total]: bytes downloaded;
     *  [placing]: downloaded, now being put in place. iOS: same. */
    data class Bringing(val from: String?, val fraction: Float?, val done: Long? = null, val total: Long? = null,
                        val placing: Boolean = false, val askUntil: Long? = null)

    /** A synced pet whose ROM isn't on this device: a faded page in the gallery. ROMs are never synced. */
    data class MissingPet(val device: TamaDevice, val title: String) {
        /** This device already has a ROM of the same model (another copy), so it can be added here without a file. */
        val hasRomHere: Boolean get() = Catalog.owned(device).isNotEmpty()
    }
}

open class SyncEngine(private val host: SyncHost) {

    // Something unexpected in sync work must never take the app down with it: it's shown as an error instead.
    /** Log tag: `adb logcat -s TomoSync` shows what Sync did. */
    private val gallery: GalleryCore get() = host.gallery

    private val scope = CoroutineScope(SupervisorJob() + host.main + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        host.logError("sync work failed", e)
        lastError.value = e.message ?: e.javaClass.simpleName
    })

    /** Shown once when sync was turned off on another device (or this one removed there). */
    val goneNotice = MutableStateFlow<String?>(null)

    /** The server says this device's group is gone: sync turns off here just like leaving (every
     *  pet stays and plays here), and says why. iOS: SyncManager.groupGone. */
    private fun groupGone(group: String, removed: Boolean) {
        if (_secret.value?.groupId != group) return
        host.log("group gone (${if (removed) "this device removed" else "deleted"}): turning sync off")
        forget()
        goneNotice.value = host.tr(if (removed) R.string.sync_err_removed else R.string.sync_err_deleted)
    }

    private val prefs by lazy { host.prefs("sync") }
    /** The secret lives with the other secrets, out of cloud backups. */
    private val secrets by lazy { host.prefs("secrets") }

    private val _secret = MutableStateFlow(loadSecret())
    val secret: StateFlow<SyncSecret?> = _secret.asStateFlow()
    private val _state = MutableStateFlow<SyncState?>(null)
    val state: StateFlow<SyncState?> = _state.asStateFlow()
    private val _pageStatus = MutableStateFlow<Map<String, PageStatus>>(emptyMap())
    val pageStatus: StateFlow<Map<String, PageStatus>> = _pageStatus.asStateFlow()
    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working.asStateFlow()
    val lastError = MutableStateFlow<String?>(null)

    private val _setupStep = MutableStateFlow<SetupStep?>(null)
    val setupStep: StateFlow<SetupStep?> = _setupStep.asStateFlow()
    fun closeSetupProgress() { _setupStep.value = null }

    private val _bringing = MutableStateFlow<Map<String, Bringing>>(emptyMap())
    val bringing: StateFlow<Map<String, Bringing>> = _bringing.asStateFlow()
    /** A one-time message for the gallery ("Brought Tomo over from …"). */
    val banner = MutableStateFlow<String?>(null)

    private var beatJob: Job? = null

    private fun loadSecret(): SyncSecret? = secrets.getString("sync.secret", null)
        ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        ?.takeIf { it.size == SyncSecret.LENGTH }?.let { SyncSecret(it) }

    private fun storeSecret(s: SyncSecret?) {
        secrets.edit().apply { if (s == null) remove("sync.secret") else putString("sync.secret", Base64.getEncoder().encodeToString(s.bytes)) }.apply()
        prefs.edit().putBoolean("on", s != null).apply()
        _secret.value = s
    }

    /** This device's own random id in the group. */
    val deviceId: String get() = prefs.getString("deviceId", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("deviceId", it).apply() }

    var deviceName: String
        get() = prefs.getString("name", null) ?: (host.model ?: "Android").take(40)
        set(v) { prefs.edit().putString("name", v.trim().take(40).ifEmpty { null }).apply() }

    private fun map(key: String): MutableMap<String, String> =
        prefs.getStringSet(key, emptySet())!!.mapNotNull { e -> e.split('\u0001', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap().toMutableMap()
    private fun putMap(key: String, m: Map<String, String>) =
        prefs.edit().putStringSet(key, m.map { (k, v) -> "$k\u0001$v" }.toSet()).apply()
    private fun set(key: String): MutableSet<String> = prefs.getStringSet(key, emptySet())!!.toMutableSet()
    private fun putSet(key: String, s: Set<String>) = prefs.edit().putStringSet(key, s).apply()

    /** The version of each pet this device last uploaded or downloaded. */
    private var versions: Map<String, Int>
        get() = map("versions").mapValues { it.value.toIntOrNull() ?: 0 }
        set(v) = putMap("versions", v.mapValues { it.value.toString() })
    /** Who held each synced pet when this device last looked ("" = no one). */
    private var holders: Map<String, String>
        get() = map("holders")
        set(v) = putMap("holders", v)
    /** Pets taken out of sync elsewhere: they stay here, unsynced. */
    private var excluded: Set<String>
        get() = set("excluded")
        set(v) = putSet("excluded", v)
    /** Pets played here while sync couldn't be reached: taken over at the next upload. */
    private var forced: Set<String>
        get() = set("forced")
        set(v) = putSet("forced", v)

    /** Pets played here with "Play This Copy" whose play never made it to sync. If newer progress
     *  from another device wins, the player is told. */
    private var playedOffline: Set<String>
        get() = set("playedOffline")
        set(v) = putSet("playedOffline", v)
    /** Joining asks "Which Tomomix do you want to keep?" when both this device and the group have one. */
    private val _askingTomomix = MutableStateFlow(false)
    val askingTomomix: StateFlow<Boolean> = _askingTomomix.asStateFlow()
    private var tomomixAnswer: kotlinx.coroutines.CompletableDeferred<Boolean>? = null
    /** The answer: true keeps this device's Tomomix, false the synced one. */
    fun answerTomomix(keepThisDevices: Boolean) {
        _askingTomomix.value = false
        tomomixAnswer?.complete(keepThisDevices)
        tomomixAnswer = null
    }
    /** The last join kept some of this device's pets as extra copies. */
    private val _keptCopies = MutableStateFlow(false)
    val keptCopies: StateFlow<Boolean> = _keptCopies.asStateFlow()

    /** When each pet was last confirmed with the server as this device's (no asking on every swipe). */
    private val confirmedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun setHolder(id: String, holder: String?) { holders = holders.toMutableMap().apply { if (holder == null) remove(id) else put(id, holder) } }
    private fun setVersion(id: String, v: Int) { versions = versions + (id to v) }
    private fun setStatus(id: String, s: PageStatus?) {
        val had = _pageStatus.value[id] != null
        _pageStatus.update { if (s == null) it - id else it + (id to s) }
        // A page that was waiting on Sync can play now: start it if it's on screen. Whatever path
        // cleared the status, the pet never stays frozen on a page with nothing on it.
        if (s == null && had && gallery.selected.value == id) gallery.ensureLive()
    }

    /** Sync is on and Premium is unlocked. */
    val isActive: Boolean get() = _secret.value != null && host.isPremium

    /** For background work and notifications: may this device run this pet while the app is closed? */
    fun mayRunInBackground(id: String): Boolean {
        if (!prefs.getBoolean("on", false) || !host.isPremiumForWidget()) return true
        val holder = holders[id]
        return holder.isNullOrEmpty() || holder == deviceId
    }

    private val client: SyncClient? get() = _secret.value?.let {
        SyncClient(it, deviceId, host.server) { group, removed -> scope.launch { groupGone(group, removed) } }
    }

    fun nameOf(id: String?): String = when {
        id == null -> host.tr(R.string.sync_another_device)
        id == deviceId -> deviceName
        else -> _state.value?.devices?.firstOrNull { it.id == id }?.name ?: host.tr(R.string.sync_another_device)
    }

    // ---- Turning it on and off ----

    fun turnOn() = scope.launch { start(SyncSecret.random(), joining = false) }

    private val _joining = MutableStateFlow(false)
    /** Waiting for the other device to hand over the group (Join). */
    val joining: StateFlow<Boolean> = _joining.asStateFlow()
    private var joinJob: Job? = null

    /** Joins the group of the device showing [code]; [onDone] gets true once this device is in it.
     *  If this device was syncing on its own (a group with only itself in it), that group is
     *  deleted after the switch. [cancelJoin] leaves everything as it was. */
    fun join(code: String, onDone: (Boolean) -> Unit = {}) {
        if (_joining.value) return
        _joining.value = true; lastError.value = null
        joinJob = scope.launch {
            var ok = false
            try {
                val newSecret = SyncClient.joinWithCode(code, host.server)
                val previous = client
                // Past this point Cancel no longer applies: finish switching over.
                withContext(NonCancellable) {
                    start(newSecret, joining = true)
                    ok = lastError.value == null && _secret.value?.groupId == newSecret.groupId
                    if (ok && previous != null && previous.secret?.groupId != newSecret.groupId) {
                        runCatching { previous.deleteEverything() }
                    }
                }
            } catch (e: SyncException) {
                lastError.value = e.message
            } finally {
                _joining.value = false
                joinJob = null
                onDone(ok)
            }
        }
    }

    /** Stops waiting for the other device. Nothing on this device changes. */
    fun cancelJoin() { joinJob?.cancel() }

    /** This device is in a group with no other device: it may join another group without leaving first. */
    fun isAlone(): Boolean = _state.value?.devices?.all { it.id == deviceId } ?: false

    fun recover(code: String) = scope.launch {
        val s = SyncSecret.fromRecoveryCode(code)
        if (s == null) lastError.value = host.tr(R.string.sync_not_a_recovery_code) else start(s, joining = true, restoring = true)
    }

    private suspend fun start(s: SyncSecret, joining: Boolean, restoring: Boolean = false) {
        _working.value = true; lastError.value = null
        _setupStep.value = if (joining && !restoring) SetupStep.Connecting else SetupStep.SettingUp
        // Every pet here joins, archived ones too: they come back to the pages first (still
        // paused), so join's copy numbering sees them.
        gallery.restoreAllArchived()
        try {
            val st = SyncClient(s, deviceId, host.server).createOrJoinGroup(deviceName)
            storeSecret(s)
            versions = emptyMap(); excluded = emptySet(); forced = emptySet(); playedOffline = emptySet()
            _keptCopies.value = false
            if (joining) {
                // Every pet here joins too. One the group already has an id for becomes another
                // copy here, so both are kept -- before anything can be brought over it. Pets this
                // device synced in this same group before leaving are the same pets, not clashes.
                val samePets = if (prefs.getString("leftGroup", null) == s.groupId)
                    prefs.getStringSet("leftPets", emptySet()).orEmpty() else emptySet()
                _keptCopies.value = keepBoth(st, samePets)
            }
            prefs.edit().remove("leftGroup").remove("leftPets").apply()
            apply(st)
            var keepOwnTomomix = false
            if (joining) {
                if (gallery.hasTomomix && st.pets.any { it.id == Catalog.tomomix.id }) {
                    val answer = kotlinx.coroutines.CompletableDeferred<Boolean>()
                    tomomixAnswer = answer
                    _askingTomomix.value = true
                    keepOwnTomomix = answer.await()
                }
                addMissingTomomix()
            }
            uploadLocalOnlyPets()
            if (keepOwnTomomix) gallery.device(Catalog.tomomix.id)?.let { keepThisDevicesCopy(it) }
            _setupStep.value = SetupStep.AlmostDone
            refresh()
            startBeats()
            // The pet on screen may be one the group has a newer copy of.
            if (joining) gallery.restartLive()
            _setupStep.value = if (lastError.value == null) SetupStep.Done else null
        } catch (e: SyncException) {
            _setupStep.value = null
            lastError.value = e.message
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            host.logError("start failed", e)
            _setupStep.value = null
            lastError.value = e.message ?: host.tr(R.string.sync_err_server)
        } finally { _working.value = false; _askingTomomix.value = false; tomomixAnswer = null }
    }

    /** Joining: each pet here with the same id as one in the group (same model and copy number)
     *  moves to the next free copy number, so it's uploaded as a pet of its own instead of being
     *  replaced. Tomomix isn't moved (there's only one). True if any moved. */
    private suspend fun keepBoth(st: SyncState, samePets: Set<String>): Boolean {
        val onServer = st.pets.map { it.id }.toSet()
        val taken = (onServer + gallery.owned.value.map { it.id }).toMutableSet()
        var moved = false
        for (d in gallery.owned.value.toList()) {
            if (d.family == Family.TOMOMIX || d.id !in onServer || d.id in samePets) continue
            host.log("join: ${d.id} is in the group too, keeping both")
            var n = 2
            while (host.copyOf(d, n).id in taken) n++
            taken += host.copyOf(d, n).id
            gallery.renumber(d, n)
            moved = true
        }
        return moved
    }

    /** "This Device's" Tomomix: it replaces the synced one (the other devices keep theirs in Backups when it reaches them). */
    private suspend fun keepThisDevicesCopy(d: TamaDevice) {
        val c = client ?: return
        gallery.flushForSync(d)
        try {
            c.take(d.id, SyncClient.TakeMode.FORCE)
            setHolder(d.id, deviceId)
            _state.value?.pets?.firstOrNull { it.id == d.id }?.let { setVersion(d.id, it.version) }
            upload(d)
        } catch (e: SyncException) {
            lastError.value = e.message
        }
    }

    /** Takes a pet out of Sync for every device: its synced save is deleted from the server.
     *  Devices that have it keep their own copy, unsynced; faded "Needs ROM" pages for it go. */
    fun removeFromSync(id: String) = scope.launch {
        val c = client ?: return@launch
        try {
            c.forget(id)
            host.log("removed $id from sync")
            refresh()
        } catch (e: SyncException) { lastError.value = e.message }
    }

    /** Leaving: (saved, total) of this device's pets saved to Sync so far. null: not saving. */
    val leaveProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    /** Leaving couldn't save the latest progress: asks Leave Anyway / Try Again. */
    val leaveFailed = MutableStateFlow(false)

    /** This device leaves; the others keep syncing. Its pets stay here. First it saves every pet it
     *  holds to Sync, so the other devices get the latest progress; if that fails, it asks
     *  ([leaveFailed]) unless [anyway]. iOS: SyncManager.leave(anyway:). */
    fun leave(anyway: Boolean = false) = scope.launch {
        _working.value = true
        try {
            if (!anyway) {
                val held = gallery.allDevices.filter { isSynced(it.id) && holders[it.id] == deviceId }
                held.firstOrNull { it.id == gallery.selected.value }?.let { gallery.flushForSync(it) }
                leaveProgress.value = 0 to held.size
                var failed = 0
                held.forEachIndexed { i, d ->
                    if (!upload(d)) failed++
                    leaveProgress.value = (i + 1) to held.size
                }
                host.log("leave: saved ${held.size - failed} of ${held.size} pets")
                if (failed > 0) { leaveFailed.value = true; return@launch }
            }
            leaveNow()
        } finally { leaveProgress.value = null; _working.value = false }
    }

    private suspend fun leaveNow() {
        runCatching { client?.leave() }
        // Rejoining this group later: these are the same pets, not clashes.
        _secret.value?.let { prefs.edit().putString("leftGroup", it.groupId).putStringSet("leftPets", versions.keys.toSet()).apply() }
        forget()
    }

    fun deleteEverything() = scope.launch {
        _working.value = true; lastError.value = null
        try { client?.deleteEverything(); forget() } catch (e: SyncException) { lastError.value = e.message }
        finally { _working.value = false }
    }

    private fun forget() {
        beatJob?.cancel()
        storeSecret(null)
        _state.value = null
        versions = emptyMap(); holders = emptyMap(); excluded = emptySet(); forced = emptySet(); playedOffline = emptySet()
        confirmedAt.clear()
        val waiting = _pageStatus.value.keys
        _pageStatus.value = emptyMap()
        if (gallery.selected.value in waiting) gallery.restartLive()
    }

    fun markLost(device: SyncDeviceInfo) = scope.launch {
        try { client?.markLost(device.id); refresh() } catch (e: SyncException) { lastError.value = e.message }
    }

    suspend fun pairingCode(): String = (client ?: throw SyncException(SyncException.Kind.REMOVED)).newPairingCode()

    suspend fun waitForPairing(code: String, shouldStop: () -> Boolean) {
        val c = client ?: throw SyncException(SyncException.Kind.REMOVED)
        val deadline = System.currentTimeMillis() + 10 * 60_000
        var triedSeal = false
        while (System.currentTimeMillis() < deadline) {
            if (shouldStop()) throw kotlinx.coroutines.CancellationException()
            val key = try { c.joinerKey(code) } catch (e: SyncException) {
                // Gone right after a seal whose answer got lost: the new device collected it.
                if (e.status == 404) { if (triedSeal) { refresh(); return }; throw SyncException(SyncException.Kind.EXPIRED) }
                // The app was in the background or the network blinked: keep waiting until the code runs out.
                if (e.kind == SyncException.Kind.OFFLINE) { delay(2000); continue }
                throw e
            }
            if (key != null) {
                triedSeal = true
                try { c.seal(code, key) } catch (e: SyncException) {
                    if (e.kind == SyncException.Kind.OFFLINE) { delay(2000); continue }
                    throw e
                }
                delay(4000)
                refresh()
                return
            }
            delay(2000)
        }
        throw SyncException(SyncException.Kind.EXPIRED)
    }

    // ---- Keeping up with the group ----

    suspend fun refresh() {
        val c = client ?: return
        if (!isActive) return
        try {
            val st = c.state()
            apply(st); lastError.value = null
            // The group still has an old name for this device (renamed here, or a model code from
            // before the friendlier default): tell it. iOS: same.
            val me = st.devices.firstOrNull { it.id == deviceId }
            if (me != null && me.name != deviceName) runCatching { apply(c.hello(deviceName)) }
        } catch (e: SyncException) {
            when {
                e.kind == SyncException.Kind.REMOVED || e.kind == SyncException.Kind.DELETED -> Unit  // groupGone turned sync off
                e.status == 401 -> runCatching { apply(c.hello(deviceName)) }
                else -> lastError.value = e.message
            }
        }
    }

    fun refreshSoon() { scope.launch { refresh() } }

    private fun apply(st: SyncState) {
        _state.value = st
        val h = holders.toMutableMap(); val v = versions.toMutableMap(); val ex = excluded.toMutableSet()
        val onServer = st.pets.map { it.id }.toSet()
        for (p in st.pets) h[p.id] = p.holder ?: ""
        for (id in h.keys.toList()) if (id !in onServer) {
            h.remove(id)
            if (v.remove(id) != null) ex += id
        }
        holders = h; versions = v; excluded = ex
    }

    fun decodeMeta(text: String?): SyncPetMeta? {
        val s = _secret.value ?: return null
        return runCatching {
            SyncClient.json.decodeFromString(SyncPetMeta.serializer(),
                SyncCrypto.open(Base64.getDecoder().decode(text!!), s.key).toString(Charsets.UTF_8))
        }.getOrNull()
    }

    /** Pets in the group that this device doesn't have. */
    fun missingHere(): List<SyncPetInfo> = _state.value?.pets?.filter { gallery.anyDevice(it.id) == null } ?: emptyList()


    fun missingPets(): List<MissingPet> {
        if (!isActive) return emptyList()
        val ex = excluded
        return missingHere().mapNotNull { info ->
            if (info.id == Catalog.tomomix.id || info.id in ex) return@mapNotNull null
            val d = host.find(info.id)?.takeIf { it.family != Family.TOMOMIX } ?: return@mapNotNull null
            MissingPet(d, decodeMeta(info.meta)?.title ?: d.title)
        }
    }

    /** The synced pet of this model a freshly imported ROM should become, if one isn't here yet. */
    fun syncedCopy(model: TamaDevice): TamaDevice? = missingPets().firstOrNull { it.device.modelID == model.modelID }?.device

    fun addMissingTomomix() {
        if (gallery.hasTomomix || _state.value?.pets?.any { it.id == Catalog.tomomix.id } != true) return
        gallery.addTomomix()
    }

    fun isSynced(id: String) = isActive && id !in excluded

    fun holderName(id: String): String? = holders[id]?.takeIf { it.isNotEmpty() }?.let { nameOf(it) }

    // ---- Pages ----

    /** Before a page starts its pet. True: start now. False: it's being brought here (or is elsewhere). */
    fun mayStart(d: TamaDevice): Boolean {
        val id = d.id
        if (!isSynced(id)) return true
        if (_pageStatus.value[id] != null) return false
        if (id in forced) return true
        val holder = holders[id]
        val server = _state.value?.pets?.firstOrNull { it.id == id }
        val newer = (server?.version ?: 0) > (versions[id] ?: 0)
        if (holder == null) return true
        if (holder == deviceId && !newer) {
            // Here, as far as this device knows. Another device may have taken it while this one
            // was offline, so ask the server first (unless it just said yes).
            if (System.currentTimeMillis() - (confirmedAt[id] ?: 0L) < 30_000) return true
            scope.launch { confirm(d) }
            return false
        }
        if (holder == "" && !newer) {
            // No one had it, as far as this device knows: take it first (another device may have
            // opened it since), then play. Never plays without the server's yes. iOS: same.
            scope.launch { confirm(d) }
            return false
        }
        scope.launch { bringHere(d, SyncClient.TakeMode.AUTO) }
        return false
    }

    /** A quick check (up to 4 s) that this device's copy is still the one to play: plays it if so,
     *  brings the newer one over if not, and says so when sync can't be reached. */
    private suspend fun confirm(d: TamaDevice) {
        val c = client ?: return
        val id = d.id
        setStatus(id, PageStatus.Confirming)
        try {
            val pending = scope.async { c.take(id, SyncClient.TakeMode.AUTO) }
            val r = withTimeoutOrNull(4_000) { pending.await() }
            if (r == null) { pending.cancel(); setStatus(id, PageStatus.Offline(null)); return }
            host.log("confirm $id: taken=${r.taken} holder=${r.holder}")
            if (r.taken && (r.version ?: 0) <= (versions[id] ?: 0)) {
                setHolder(id, deviceId)
                confirmedAt[id] = System.currentTimeMillis()
                claim(id)
                setStatus(id, null)
                restartIfOnScreen(id)
            } else {
                // Straight on to bringing it (which shows its own status): clearing the status
                // here would start the old copy for a moment.
                bringHere(d, SyncClient.TakeMode.AUTO)
            }
        } catch (e: SyncException) {
            when {
                e.kind == SyncException.Kind.OFFLINE -> setStatus(id, PageStatus.Offline(null))
                e.status == 404 -> { setHolder(id, null); setStatus(id, null); restartIfOnScreen(id) }
                else -> setStatus(id, PageStatus.Failed(e.message))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            setStatus(id, null); throw e
        } catch (e: Exception) {
            setStatus(id, PageStatus.Failed(e.message ?: host.tr(R.string.sync_err_server)))
        }
    }

    fun bringHereAsync(d: TamaDevice, mode: SyncClient.TakeMode) { scope.launch { bringHere(d, mode) } }

    suspend fun bringHere(d: TamaDevice, mode: SyncClient.TakeMode) {
        val c = client ?: return
        val s = _secret.value ?: return
        val id = d.id
        // One at a time per pet: two at once each put a copy in place, and the second dropped the
        // first one's running page without stopping it (found by SyncTwoDeviceTest).
        if (!bringingNow.add(id)) { host.log("already bringing $id"); return }
        val previous = holders[id]
        setStatus(id, if (mode == SyncClient.TakeMode.ASK) PageStatus.Asking(nameOf(previous)) else PageStatus.Checking)
        val fromName = previous?.takeIf { it.isNotEmpty() && it != deviceId }?.let { nameOf(it) }
        // Asking waits for the holder's next beat, 30 s at most (see below).
        val askUntil = if (mode == SyncClient.TakeMode.ASK) System.currentTimeMillis() + 31_000 else null
        _bringing.update { it + (id to Bringing(fromName, null, askUntil = askUntil)) }
        try {
            var r = c.take(id, mode)
            host.log("take $id $mode: taken=${r.taken} holder=${r.holder}")
            if (!r.taken && mode == SyncClient.TakeMode.ASK) {
                // The holder hands it over at its next heartbeat (every 10 s while it's open there). One
                // that stops beating (closed, in the background) isn't playing it, and the server lets it
                // go after 25 s: wait 30 s at most.
                repeat(12) {
                    if (!r.taken) { delay(2500); r = c.take(id, SyncClient.TakeMode.AUTO) }
                }
                if (!r.taken) {
                    host.log("$id: no answer from ${r.holder}")
                    val savedAt = _state.value?.pets?.firstOrNull { it.id == id }?.savedAt?.toLong()
                    setStatus(id, PageStatus.NoAnswer(nameOf(r.holder ?: previous), savedAt))
                    return
                }
            }
            if (!r.taken) {
                setHolder(id, r.holder ?: previous ?: "")
                setStatus(id, PageStatus.Busy(nameOf(r.holder ?: previous)))
                return
            }
            setHolder(id, deviceId)
            forced = forced - id
            confirmedAt[id] = System.currentTimeMillis()
            claim(id)
            val version = r.version
            if (version != null && version > (versions[id] ?: 0)) {
                setStatus(id, PageStatus.Checking)
                val expected = _state.value?.pets?.firstOrNull { it.id == id }?.size
                _bringing.update { m -> m[id]?.let { m + (id to it.copy(askUntil = null)) } ?: m }
                val (data, got) = c.download(id, expected) { done, total ->
                    _bringing.update { m -> m[id]?.let { m + (id to it.copy(fraction = (done.toFloat() / total).coerceAtMost(1f), done = done, total = total)) } ?: m }
                }
                _bringing.update { m -> m[id]?.let { m + (id to it.copy(placing = true)) } ?: m }
                val bundle = SyncClient.json.decodeFromString(SyncBundle.serializer(), SyncCrypto.open(data, s.key).toString(Charsets.UTF_8))
                gallery.stopForSync(d, replacing = true)
                try {
                    withContext(Dispatchers.IO) { host.codec.apply(bundle, d) }
                } finally {
                    gallery.syncApplied(id)
                }
                host.log("$id: synced copy v$got in place")
                setVersion(id, got)
                gallery.device(id)?.let { if (it.family != Family.TOMOMIX) gallery.rename(it, bundle.name) }
                val title = gallery.device(id)?.title ?: d.title
                if (id in playedOffline) {
                    // What was played here offline lost to newer progress.
                    playedOffline = playedOffline - id
                    val from = previous?.takeIf { it.isNotEmpty() && it != deviceId }?.let { nameOf(it) } ?: host.tr(R.string.sync_another_device)
                    banner.value = host.tr(R.string.sync_replaced_offline_x_from_x, title, from)
                } else if (!previous.isNullOrEmpty() && previous != deviceId) banner.value = host.tr(R.string.sync_brought_x_from_x, title, nameOf(previous))
                if (d.family == Family.CTAMA && bundle.firmware != null) {
                    val ours = withContext(Dispatchers.IO) { host.codec.firmwareHash(d) }
                    if (ours != null && ours != bundle.firmware) banner.value = host.tr(R.string.sync_other_firmware_x, title)
                }
            }
            setStatus(id, null)
            restartIfOnScreen(id)
            refresh()
        } catch (e: SyncException) {
            when {
                e.kind == SyncException.Kind.OFFLINE -> setStatus(id, PageStatus.Offline(previous?.takeIf { it.isNotEmpty() }?.let { nameOf(it) }))
                e.status == 404 -> { setHolder(id, null); setStatus(id, null); restartIfOnScreen(id) }
                else -> setStatus(id, PageStatus.Failed(e.message))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            setStatus(id, null); throw e
        } catch (e: Exception) {
            setStatus(id, PageStatus.Failed(e.message ?: host.tr(R.string.sync_err_server)))
        } finally {
            _bringing.update { it - id }
            bringingNow.remove(id)
        }
    }

    fun leaveThere(d: TamaDevice) = setStatus(d.id, PageStatus.Elsewhere(holderName(d.id) ?: nameOf(null)))

    fun playAnyway(d: TamaDevice) {
        forced = forced + d.id
        playedOffline = playedOffline + d.id
        setHolder(d.id, deviceId)
        setStatus(d.id, null)
        restartIfOnScreen(d.id)
    }

    // Not by clearing the status first: a page whose status clears starts its pet, which brought it
    // a second time alongside this (two copies running, found by SyncTwoDeviceTest). iOS: same.
    fun retry(d: TamaDevice) { bringHereAsync(d, SyncClient.TakeMode.AUTO) }

    /** Pets being brought here right now (bringHere runs once per pet at a time). */
    private val bringingNow = mutableSetOf<String>()

    /** Every caller's page is waiting (not started), so this starts it; never restarts a running one. */
    private fun restartIfOnScreen(id: String) { if (gallery.selected.value == id) gallery.ensureLive() }

    /** A pet stopped and saved (any thread). Uploads it if this device holds it. */
    fun petStopped(d: TamaDevice) {
        val id = d.id
        if (!isSynced(id) || _pageStatus.value[id] != null) return
        val holder = holders[id]
        val serverVersion = _state.value?.pets?.firstOrNull { it.id == id }?.version
        val current = serverVersion == null || serverVersion == versions[id]
        if (!(id in forced || holder == deviceId || holder == null || (holder == "" && current))) return
        scope.launch {
            // Stopped here (app in the background, or another pet on screen): let go of it too, so
            // another device showing it gets it within a beat instead of waiting until this one
            // stops counting as playing (25 s) or the app is reopened. Not if it's on screen here
            // again by now (a restart of its page). iOS: same.
            if (upload(d) && !(gallery.isForeground && gallery.selected.value == id)) {
                runCatching { client?.release(id) }
                // Nobody has it now (no heartbeats for it from here); opening it again takes it back.
                if (holders[id] == deviceId) setHolder(id, "")
                host.log("$id: uploaded and released (${if (gallery.isForeground) "another pet on screen" else "app in the background"})")
            }
        }
    }

    suspend fun upload(d: TamaDevice): Boolean {
        val c = client ?: return false
        val s = _secret.value ?: return false
        val id = d.id
        // A pet the group already has, that this device never got the synced copy of (e.g. a
        // Tomomix added because Sync has one): its local copy never goes up over the group's.
        val onServer = _state.value?.pets?.any { it.id == id } == true
        if (onServer && versions[id] == null && id !in forced) {
            host.log("not uploading $id: this device never had its synced copy")
            return false
        }
        return try {
            val bundle = withContext(Dispatchers.IO) { host.codec.bundle(d) } ?: return false
            if (id in forced) {
                // Played here while sync couldn't be reached. Newer progress from another device
                // always wins: then this copy isn't sent, and the next open brings the newer one
                // (backing this one up) and says so.
                apply(c.state())
                val server = _state.value?.pets?.firstOrNull { it.id == id }
                forced = forced - id
                if ((server?.version ?: 0) > (versions[id] ?: 0)) { setHolder(id, server?.holder ?: ""); return false }
                runCatching { c.take(id, SyncClient.TakeMode.FORCE) }
            }
            val sealed = SyncCrypto.seal(SyncClient.json.encodeToString(SyncBundle.serializer(), bundle).toByteArray(), s.key)
            val meta = Base64.getEncoder().encodeToString(
                SyncCrypto.seal(SyncClient.json.encodeToString(SyncPetMeta.serializer(), host.codec.meta(d)).toByteArray(), s.key))
            val v = c.upload(id, sealed, bundle.savedAt, meta, versions[id])
            if (v != null) { setVersion(id, v); setHolder(id, deviceId); playedOffline = playedOffline - id; true } else { refresh(); false }
        } catch (e: SyncException) {
            lastError.value = e.message; false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            host.logError("upload failed", e)
            lastError.value = e.message ?: host.tr(R.string.sync_err_server); false
        }
    }

    /** After turning sync on or joining: the pets only this device has (the ones the group already
     *  has aren't sent again), three at a time. */
    private suspend fun uploadLocalOnlyPets() {
        val onServer = _state.value?.pets?.map { it.id }?.toSet() ?: emptySet()
        val pets = gallery.owned.value.filter { it.id !in onServer }
        if (pets.isEmpty()) return
        pets.firstOrNull { it.id == gallery.selected.value }?.let { gallery.flushForSync(it) }
        var done = 0
        _setupStep.value = SetupStep.Uploading(0, pets.size)
        val gate = kotlinx.coroutines.sync.Semaphore(3)
        kotlinx.coroutines.coroutineScope {
            pets.forEach { d ->
                launch {
                    gate.acquire()
                    try { upload(d) } finally {
                        gate.release()
                        done++
                        _setupStep.value = SetupStep.Uploading(done, pets.size)
                    }
                }
            }
        }
    }

    /** Background catch-up (CatchUpWorker) moved the pets held here forward: upload them. */
    suspend fun uploadAfterBackgroundPass() {
        if (_secret.value == null || !host.isPremiumForWidget()) return
        val ids = host.ownedOrder()
        for (id in ids) {
            if (id in excluded || holders[id] != deviceId) continue
            val d = host.find(id) ?: continue
            upload(d)
        }
    }

    // ---- Heartbeat ----

    fun startBeats() {
        beatJob?.cancel()
        // Runs even if Premium isn't known yet (it's checked a moment after the app opens): each
        // beat checks for itself. Every 10 s, so a device asking for the pet on screen here gets
        // it quickly. delay() ends the loop when the job is cancelled.
        if (_secret.value == null) return
        beatJob = scope.launch {
            while (true) { if (this@SyncEngine.isActive) beatOnce(); delay(10_000) }
        }
    }

    fun stopBeats() { beatJob?.cancel(); beatJob = null }

    /** Right after taking a pet: tell the server at once that it's in use here. Until the first
     *  beat, the server counted it as idle, so another device's automatic take (opening the same
     *  pet there) took it straight back, and this device then stopped it with nothing to show. */
    private fun claim(id: String) {
        val c = client ?: return
        scope.launch { runCatching { c.beat(id) } }
    }

    private suspend fun beatOnce() {
        val c = client ?: return
        val id = gallery.selected.value ?: return
        val d = gallery.device(id) ?: return
        // On screen and open on another device: once that device lets it go (closed, in the
        // background), bring it over by itself, without the player relaunching the app. iOS: same.
        if (isSynced(id) && _pageStatus.value[id] is PageStatus.Busy && gallery.isForeground) {
            refresh()
            val pet = _state.value?.pets?.firstOrNull { it.id == id }
            if (pet != null && (pet.holder == null || !pet.playing)) {
                host.log("$id: no longer open on the other device, bringing it here")
                bringHere(d, SyncClient.TakeMode.AUTO)
            }
            return
        }
        if (!isSynced(id) || _pageStatus.value[id] != null || holders[id] != deviceId) return
        try {
            val asker = c.beat(id) ?: return
            host.log("$id asked for by $asker: handing over")
            // Another device asked for it: save, upload, step back. The page says so first:
            // stopping the pet re-creates its page, and a page with no status starts the pet again,
            // which took it back from the server before the asker could (the hand-off that never
            // arrived).
            setStatus(id, PageStatus.Elsewhere(nameOf(asker)))
            setHolder(id, asker)
            gallery.stopForSync(d)
            val uploaded = upload(d)
            setHolder(id, asker)
            try {
                c.release(id)
                host.log("$id handed over: uploaded=$uploaded, released")
            } catch (e: SyncException) {
                host.logError("$id release failed: ${e.message}")
            }
            if (d.family == Family.TOMOMIX) host.cancelTomomixNotifications()
            banner.value = host.tr(R.string.sync_x_moved_to_x, d.title, nameOf(asker))
        } catch (e: SyncException) {
            if (e.status == 409) {
                // Another device took it (its automatic take while this one hadn't beaten yet).
                host.log("$id taken by another device: stopping it here")
                refresh()
                gallery.stopForSync(d)
                if (d.family == Family.TOMOMIX) host.cancelTomomixNotifications()
                setStatus(id, PageStatus.Elsewhere(holderName(id) ?: nameOf(null)))
            }
        }
    }
}

/** What [SyncEngine] needs from the device it runs on: the app's storage, Premium, pets and
 *  strings, or a test's fakes (two of them make two devices). */
interface SyncHost {
    val gallery: GalleryCore
    val codec: SyncPetFiles
    fun prefs(name: String): SharedPreferences
    val isPremium: Boolean
    fun isPremiumForWidget(): Boolean
    /** What the other devices call this one until it's renamed (the phone's own name if known). */
    val model: String?
    val server: String
    val main: CoroutineDispatcher
    fun tr(id: Int, vararg args: Any?): String
    fun find(id: String): TamaDevice?
    fun copyOf(model: TamaDevice, number: Int): TamaDevice
    fun ownedOrder(): List<String>
    fun cancelTomomixNotifications()
    fun log(message: String)
    fun logError(message: String, e: Throwable? = null)
}

/** A pet's saved files, as Sync sends and receives them. The app's is [SyncPetCodec]. */
interface SyncPetFiles {
    fun bundle(d: TamaDevice): SyncBundle?
    fun apply(b: SyncBundle, d: TamaDevice)
    fun meta(d: TamaDevice): SyncPetMeta
    fun firmwareHash(d: TamaDevice): String?
}

/** The app's own storage, Premium and strings, for the app's [Sync]. */
object AndroidSyncHost : SyncHost {
    private const val TAG = "TomoSync"
    override val gallery: GalleryCore get() = Gallery
    override val codec: SyncPetFiles get() = SyncPetCodec
    override fun prefs(name: String): SharedPreferences = TomomixApp.instance.getSharedPreferences(name, Context.MODE_PRIVATE)
    override val isPremium: Boolean get() = Premium.isPremium
    override fun isPremiumForWidget() = Premium.isPremiumForWidget()
    // The name the person gave the phone (Settings > About phone), else "your Android phone/tablet":
    // never a model code like SM-S921U1. iOS: "your iPhone".
    override val model: String? get() {
        val app = TomomixApp.instance
        val own = runCatching { android.provider.Settings.Global.getString(app.contentResolver, android.provider.Settings.Global.DEVICE_NAME) }.getOrNull()
        if (!own.isNullOrBlank()) return own
        val tablet = app.resources.configuration.smallestScreenWidthDp >= 600
        return com.fluorescente.tomomix.core.tr(if (tablet) R.string.sync_your_android_tablet else R.string.sync_your_android_phone)
    }
    override val server: String get() = SyncClient.DEFAULT_SERVER
    override val main: CoroutineDispatcher get() = Dispatchers.Main.immediate
    override fun tr(id: Int, vararg args: Any?) = com.fluorescente.tomomix.core.tr(id, *args)
    override fun find(id: String) = Catalog.find(id)
    override fun copyOf(model: TamaDevice, number: Int) = Catalog.copyOf(model, number)
    override fun ownedOrder(): List<String> = com.fluorescente.tomomix.data.Settings.ownedOrder()
    override fun cancelTomomixNotifications() = TomomixNotifications.cancel()
    override fun log(message: String) { Log.i(TAG, message) }
    override fun logError(message: String, e: Throwable?) { Log.e(TAG, message, e) }
}
