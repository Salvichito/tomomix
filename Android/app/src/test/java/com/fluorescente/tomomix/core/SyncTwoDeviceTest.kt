package com.fluorescente.tomomix.core

import android.content.SharedPreferences
import android.graphics.Bitmap
import com.fluorescente.tomomix.data.SaveBackup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Two devices running the REAL Android Sync code (SyncEngine + GalleryCore + SyncClient) against
 * a local copy of the Sync server (started here with `npx wrangler dev`). Only the pets' files,
 * their page controllers and the app's settings are fakes. Each test replays one problem seen on
 * real phones; [checkInvariants] runs after every step.
 *
 *   cd Android && ./gradlew :app:testDebugUnitTest --tests '*SyncTwoDeviceTest*'
 */
class SyncTwoDeviceTest {
    companion object {
        private const val PORT = 8788
        const val SERVER = "http://127.0.0.1:$PORT/sync/v1"
        const val OFFLINE = "http://127.0.0.1:1/sync/v1"
        private var server: Process? = null
        private lateinit var persist: File

        /** Both devices' "main thread" (the app's Dispatchers.Main): one thread, as on a phone. */
        val main: CoroutineDispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "main").apply { isDaemon = true } }.asCoroutineDispatcher()

        @BeforeClass @JvmStatic fun startServer() {
            SyncException.text = { id, _ -> "text#$id" }
            persist = Files.createTempDirectory("sync-test").toFile()
            val relay = listOf(File("../Server/relay"), File("../../Server/relay")).first { it.isDirectory }
            server = ProcessBuilder("/bin/zsh", "-lc", "exec npx wrangler dev --port $PORT --persist-to '${persist.absolutePath}'")
                .directory(relay).redirectErrorStream(true)
                .redirectOutput(File(persist, "wrangler.log")).start()
            val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline) {
                try {
                    (URL("http://127.0.0.1:$PORT/").openConnection() as HttpURLConnection).apply { connectTimeout = 500 }.responseCode
                    return
                } catch (_: Exception) { Thread.sleep(500) }
            }
            fail("local sync server didn't start: " + File(persist, "wrangler.log").readText())
        }

        @AfterClass @JvmStatic fun stopServer() {
            // wrangler runs the server in child processes: stop them all by the port this test chose.
            ProcessBuilder("pkill", "-f", "wrangler dev --port $PORT").start().waitFor()
            server?.destroy()
            persist.deleteRecursively()
        }
    }

    // ---- Fakes: one phone's files, settings and pages ----

    class FakePrefs : SharedPreferences {
        val values = ConcurrentHashMap<String, Any>()
        override fun getAll(): MutableMap<String, *> = HashMap(values)
        override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = (values[key] as Set<String>?)?.toMutableSet() ?: defValues
        override fun getInt(key: String, defValue: Int) = values[key] as Int? ?: defValue
        override fun getLong(key: String, defValue: Long) = values[key] as Long? ?: defValue
        override fun getFloat(key: String, defValue: Float) = values[key] as Float? ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
        override fun contains(key: String) = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val changes = mutableMapOf<String, Any?>()
            override fun putString(k: String, v: String?) = apply { changes[k] = v }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply { changes[k] = v?.toSet() }
            override fun putInt(k: String, v: Int) = apply { changes[k] = v }
            override fun putLong(k: String, v: Long) = apply { changes[k] = v }
            override fun putFloat(k: String, v: Float) = apply { changes[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { changes[k] = v }
            override fun remove(k: String) = apply { changes[k] = null }
            override fun clear() = apply { values.keys.forEach { changes[it] = null } }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { changes.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v } }
        }
    }

    /** A pet's save, as text: "<who>@<progress>". Playing adds progress; a new Tomomix is "newborn@0". */
    private val models get() = listOf(tomomix, p1).associateBy { it.id }

    inner class Phone(val name: String) {
        val files = ConcurrentHashMap<String, String>()
        /** What this phone's Sync logged (TomoSync), to wait for a step. */
        val logged: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        val backups = mutableListOf<Pair<String, String>>()
        val controllers = mutableListOf<FakeController>()
        val prefs = mutableMapOf<String, FakePrefs>()
        var serverUrl = SERVER

        inner class FakeController(override val device: TamaDevice) : PageController {
            /** Read from the files when the page is made, like the real controllers. */
            var memory: String = files[device.id] ?: "newborn@0"
            var running = false
            override val state: StateFlow<PageState> = MutableStateFlow(PageState())
            override fun appear() { running = true }
            override fun disappear() { if (!running) return; running = false; save(); sync.petStopped(device) }
            override fun togglePause() {}
            override fun backupNow() {}
            override fun restore(backup: SaveBackup) {}
            override fun currentFrameBitmap(): Bitmap? = null
            override suspend fun stopForSync() { running = false; save() }
            override suspend fun flushForSync() = save()
            fun save() { files[device.id] = memory }
            /** A button press: plays if running; otherwise, as the real pages do, asks to start. */
            fun press() {
                if (!running) { gallery.ensureLive(); return }
                val (who, n) = memory.split("@")
                memory = "$who@${n.toInt() + 1}"
                save()   // the real pages save as they go (every 30 s, and on every event)
            }
        }

        val codec = object : SyncPetFiles {
            override fun bundle(d: TamaDevice): SyncBundle? {
                val save = files[d.id] ?: return null
                return SyncBundle(id = d.id, model = d.modelID, family = d.family.syncName, savedAt = System.currentTimeMillis(),
                    save = Base64.getEncoder().encodeToString(save.toByteArray()))
            }
            override fun apply(b: SyncBundle, d: TamaDevice) {
                // Downloading and writing a pet takes a moment on a phone (the real one runs on
                // Dispatchers.IO too): the page may be redrawn, or the other device act, meanwhile.
                Thread.sleep(1000)
                files[d.id]?.let { backups += d.id to it }
                files[d.id] = String(Base64.getDecoder().decode(b.save))
            }
            override fun meta(d: TamaDevice) = SyncPetMeta(d.modelID, d.family.syncName, d.title)
            override fun firmwareHash(d: TamaDevice): String? = null
        }

        private fun copyOf(model: TamaDevice, number: Int): TamaDevice {
            val n = number.coerceAtLeast(1)
            val id = if (n > 1) model.modelID + Catalog.COPY_SEPARATOR + n else model.modelID
            return model.copy(id = id, copyNumber = n, modelID = model.modelID, modelTitle = model.modelTitle).withTitle(null)
        }

        val gallery: GalleryCore
        val sync: SyncEngine

        val syncHost = object : SyncHost {
            override val gallery get() = this@Phone.gallery
            override val codec get() = this@Phone.codec
            override fun prefs(name: String): SharedPreferences = prefs.getOrPut(name) { FakePrefs() }
            override val isPremium = true
            override fun isPremiumForWidget() = true
            override val model = name
            override val server get() = serverUrl
            override val main = SyncTwoDeviceTest.main
            override fun tr(id: Int, vararg args: Any?) = "text#$id ${args.joinToString()}"
            override fun find(id: String): TamaDevice? {
                val at = id.lastIndexOf(Catalog.COPY_SEPARATOR)
                val n = if (at > 0) id.substring(at + 1).toIntOrNull() else null
                val model = models[if (n != null) id.substring(0, at) else id] ?: return null
                return if (model.family == Family.TOMOMIX) Catalog.tomomix else copyOf(model, n ?: 1)
            }
            override fun copyOf(model: TamaDevice, number: Int) = this@Phone.copyOf(model, number)
            override fun ownedOrder() = this@Phone.gallery.owned.value.map { it.id }
            override fun cancelTomomixNotifications() {}
            override fun log(message: String) { logged += message; println("${System.currentTimeMillis() % 100_000} [$name] $message") }
            override fun logError(message: String, e: Throwable?) = println("[$name] ERROR $message ${e ?: ""}")
        }

        val galleryHost = object : GalleryHost {
            override fun makeController(device: TamaDevice): PageController = FakeController(device).also { controllers += it }
            override fun persist(owned: List<TamaDevice>) {}
            override fun soundForeground(on: Boolean) {}
            override suspend fun moveFiles(from: String, to: String) { files.remove(from)?.let { files[to] = it } }
            override fun createNewTomomix() { files[Catalog.tomomix.id] = "newborn@0" }
            override fun setTamaName(id: String, name: String?) {}
            override fun copyOf(model: TamaDevice, number: Int) = this@Phone.copyOf(model, number)
            override val sync get() = this@Phone.sync
            override fun log(message: String) = println("[$name] $message")
        }

        /** Something that can't be done from the outside of GalleryCore: give it its pets. */
        inner class TestGallery : GalleryCore(galleryHost) {
            fun own(vararg pets: TamaDevice) { _owned.value = pets.toList(); _selected.value = pets.firstOrNull()?.id }
            /** "Add Here" on a synced pet's faded page (the app copies the ROM, then this). */
            fun addHere(d: TamaDevice) { _owned.value = _owned.value + d; _selected.value = d.id; syncLive() }
        }

        private val ui = CoroutineScope(SupervisorJob() + main)
        private var redraws: Job? = null

        init {
            gallery = TestGallery()
            sync = SyncEngine(syncHost)
        }

        /** The app opens: pets owned, screen on, and the page redrawn now and then as Compose does
         *  (each redraw asks the gallery for the page's controller). */
        suspend fun open(vararg pets: Pair<TamaDevice, String?>) = onMain {
            pets.forEach { (d, save) -> if (save != null) files[d.id] = save }
            (gallery as TestGallery).own(*pets.map { it.first }.toTypedArray())
            gallery.setForeground(true)
            redraws = ui.launch {
                while (true) {
                    delay(5)
                    gallery.selected.value?.let { id -> gallery.device(id)?.let { gallery.controller(it) } }
                }
            }
        }

        fun close() { redraws?.cancel(); ui.coroutineContext[Job]?.cancel(); sync.stopBeats() }

        suspend fun background() = onMain { gallery.setForeground(false) }
        suspend fun foreground() = onMain { gallery.setForeground(true); sync.refresh() }
        suspend fun show(d: TamaDevice) = onMain { gallery.select(d.id) }
        suspend fun addHere(d: TamaDevice) = onMain { (gallery as TestGallery).addHere(d) }

        /** The controller the page on screen shows (the newest one for the pet). */
        fun page(id: String) = controllers.lastOrNull { it.device.id == id }
        fun running(id: String) = controllers.any { it.device.id == id && it.running }
        fun progressOf(id: String): String? = files[id]
        suspend fun press(id: String) = onMain { page(id)?.press() }
        suspend fun status(id: String) = onMain { sync.pageStatus.value[id] }
    }

    suspend fun <T> onMain(block: suspend () -> T): T = withContext(main) { block() }

    private val phones = mutableListOf<Phone>()
    private val tomomix = Catalog.tomomix
    // The first-gen model, as Catalog has it (Catalog's full list loads the native emulator library).
    private val p1 = TamaDevice("p1", "Tamagotchi (Original)", 12288, Family.V1)

    @get:org.junit.Rule val testName = org.junit.rules.TestName()
    @Before fun setUp() { phones.clear(); offlineCopies.clear(); println("==== ${testName.methodName}") }
    @After fun tearDown() {
        watcher?.cancel(); watcher = null
        phones.forEach { it.close() }
        violation?.let { fail(it) }
    }

    /** Between the steps too: every 20 ms, no synced pet may run on two devices at once. */
    @Volatile private var violation: String? = null
    /** Pets a device plays as its own copy while offline ("Play This Copy"): on purpose on two. */
    private val offlineCopies = java.util.concurrent.CopyOnWriteArraySet<String>()
    private var watcher: Job? = null
    private fun watchContinuously() {
        violation = null
        watcher = CoroutineScope(main).launch {
            val bareSince = mutableMapOf<String, Long>()
            while (true) {
                delay(20)
                // A pet on screen that neither runs nor says why (a frozen game) for over 2 s.
                for (p in phones) {
                    val id = p.gallery.selected.value
                    val bare = id != null && p.gallery.isForeground && p.sync.isSynced(id) && !p.running(id) && p.sync.pageStatus.value[id] == null
                    if (!bare) { bareSince.remove(p.name); continue }
                    val since = bareSince.getOrPut(p.name) { System.currentTimeMillis() }
                    if (System.currentTimeMillis() - since > 2000 && violation == null) violation = "${p.name} showed $id stopped with nothing on it"
                }
                val ids = phones.flatMap { p -> p.controllers.map { it.device.id } }.toSet() - offlineCopies
                for (id in ids) {
                    val on = phones.filter { it.running(id) && it.sync.isSynced(id) }.map { it.name }
                    if (on.size > 1 && violation == null) violation = "$id ran on ${on.joinToString()} at once"
                }
            }
        }
    }

    private fun phone(name: String) = Phone(name).also { phones += it }

    private suspend fun eventually(what: String, seconds: Int = 20, check: suspend () -> Boolean) {
        val until = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < until) {
            if (onMain { check() }) return
            delay(100)
        }
        fail("never happened within $seconds s: $what")
    }

    /** After every step: each pet runs on one device at most; a pet on screen that isn't running
     *  says why (a status), never a stopped game with nothing on it. */
    private suspend fun checkInvariants(step: String) = onMain {
        val ids = phones.flatMap { p -> p.controllers.map { it.device.id } }.toSet()
        for (id in ids) {
            // Two devices out of sync each have their own pet under the same id: only synced copies count.
            val on = phones.filter { it.running(id) && it.sync.isSynced(id) }.map { it.name }
            assertTrue("$step: $id runs on ${on.joinToString()} at once", on.size <= 1)
        }
        for (p in phones) {
            val id = p.gallery.selected.value ?: continue
            if (!p.gallery.isForeground || !p.sync.isSynced(id)) continue
            val status = p.sync.pageStatus.value[id]
            assertTrue("${p.name}, $step: $id on screen is neither running nor saying why", p.running(id) || status != null)
        }
    }

    /** A turns sync on; B joins with a pairing code, exactly as the app does. */
    private suspend fun pair(a: Phone, b: Phone, keepThisTomomixOnB: Boolean? = null) {
        onMain { a.sync.turnOn() }
        eventually("A's sync is on") { a.sync.setupStep.value == Sync.SetupStep.Done }
        a.sync.closeSetupProgress()
        val code = onMain { a.sync.pairingCode() }
        val waiting = CoroutineScope(main).launch { a.sync.waitForPairing(code) { false } }
        var joined: Boolean? = null
        onMain { b.sync.join(code) { joined = it } }
        if (keepThisTomomixOnB != null) {
            eventually("B asks which Tomomix to keep") { b.sync.askingTomomix.value }
            onMain { b.sync.answerTomomix(keepThisTomomixOnB) }
        }
        eventually("B joined", 40) { joined != null }
        assertEquals("B joined", true, joined)
        waiting.join()
        onMain { a.sync.refresh(); b.sync.refresh() }
        watchContinuously()
    }

    // ---- One test per problem seen on the phones ----

    /** Asked to bring Tomomix over, the device playing it handed it over, then took it straight
     *  back (stopping it re-created its page, which started it again). Fixed in 91b76c4. */
    @Test fun askedHandOffArrivesAndStays() = runBlocking {
        val a = phone("A"); val b = phone("B")
        a.open(tomomix to "Tomo@100"); b.open(p1 to "P1@1")
        pair(a, b)
        eventually("A plays Tomomix") { a.running(tomomix.id) }
        checkInvariants("A plays")
        b.show(tomomix)   // B adds nothing yet: shows it's open on A
        eventually("B says it's open on A") { b.status(tomomix.id) is Sync.PageStatus.Busy }
        checkInvariants("B sees it busy")
        // Meanwhile someone keeps pressing A's buttons (a stopped page then asks to start again).
        val tapping = CoroutineScope(main).launch { while (true) { a.page(tomomix.id)?.press(); delay(100) } }
        onMain { b.sync.bringHereAsync(b.gallery.device(tomomix.id) ?: tomomix, SyncClient.TakeMode.ASK) }
        eventually("Tomomix arrives on B", 30) { b.running(tomomix.id) }
        val handedOver = onMain { b.page(tomomix.id)!!.memory }
        checkInvariants("handed over")
        delay(3000); tapping.cancel()
        delay(12_000)   // a beat later, A must not have taken it back
        checkInvariants("a beat later")
        assertTrue("B still plays it", onMain { b.running(tomomix.id) })
        assertEquals("A played on after handing it over", handedOver, onMain { a.progressOf(tomomix.id) })
    }

    /** The device that just took a pet hadn't beaten yet, so the other device's automatic take
     *  grabbed it back and this one froze on a stopped page. Fixed in 7f4e816. */
    @Test fun freshTakeIsNotGrabbedBack() = runBlocking {
        val a = phone("A"); val b = phone("B")
        a.open(p1 to "P1@5", tomomix to "Tomo@50"); b.open(p1 to null)
        pair(a, b)
        val bOwn = TamaDevice(p1.modelID + Catalog.COPY_SEPARATOR + "2", "", 0, Family.V1)
        eventually("B got Tomomix when joining") { b.running(tomomix.id) }
        a.background(); b.background()   // both put everything away: nobody holds Tomomix
        delay(2000)
        b.show(bOwn)
        b.foreground()                   // B is open on its own P1 (its 10-second beats running)
        delay(1500)
        // B opens Tomomix and takes it; before B's next beat, A opens it too.
        val before = b.logged.size
        b.show(tomomix)
        eventually("B took Tomomix") { b.logged.drop(before).any { it.startsWith("take tomomix AUTO: taken=true") || it.startsWith("confirm tomomix: taken=true") } }
        onMain { a.gallery.setForeground(true); a.gallery.select(tomomix.id) }
        eventually("one of them plays it") { a.running(tomomix.id) || b.running(tomomix.id) }
        val winner = b
        delay(12_000)
        checkInvariants("a beat later")
        assertTrue("${winner.name} still plays it (not frozen)", onMain { winner.running(tomomix.id) })
    }

    /** B joined without a Tomomix and got an empty one; bringing the grown one over, B redrew its
     *  page from the old (empty) files mid-copy and later sent that newborn back to A. Fixed in eed2f55. */
    @Test fun newbornNeverReplacesGrownTomomix() = runBlocking {
        val a = phone("A"); val b = phone("B")
        a.open(tomomix to "Tomo@500"); b.open(p1 to "P1@1")
        pair(a, b)
        eventually("B got a Tomomix page") { b.gallery.hasTomomix }
        b.show(tomomix)
        eventually("B shows it's open on A") { b.status(tomomix.id) != null }
        checkInvariants("B waiting")
        a.background()   // A puts it away: uploads and lets go
        // B is still showing it: it comes over by itself (no Try Again, no relaunch).
        eventually("grown Tomomix runs on B", 15) { b.running(tomomix.id) && b.page(tomomix.id)?.memory?.startsWith("Tomo@") == true }
        b.press(tomomix.id)
        checkInvariants("B plays the grown one")
        a.foreground(); a.show(tomomix)
        eventually("A says it's open on B") { a.status(tomomix.id) is Sync.PageStatus.Busy }
        onMain { a.sync.bringHereAsync(tomomix, SyncClient.TakeMode.ASK) }   // "Bring It Here"
        eventually("Tomomix comes back to A", 30) { a.running(tomomix.id) }
        checkInvariants("back on A")
        assertEquals("A has the grown one, played on B", "Tomo@501", onMain { a.page(tomomix.id)!!.memory })
    }

    /** One device deleted Sync; the other kept failing ("crazy"). Fixed in a7f67d8. */
    @Test fun deletedOnOtherDeviceTurnsSyncOffCleanly() = runBlocking {
        val a = phone("A"); val b = phone("B")
        a.open(tomomix to "Tomo@10"); b.open(p1 to "P1@3")
        pair(a, b)
        b.show(tomomix)
        eventually("B waits for Tomomix") { b.status(tomomix.id) != null || b.running(tomomix.id) }
        onMain { a.sync.deleteEverything() }
        eventually("A is off") { a.sync.secret.value == null }
        onMain { b.sync.refresh() }   // the next beat or opening the app
        eventually("B turned sync off and said why") { b.sync.secret.value == null && b.sync.goneNotice.value != null }
        eventually("B plays its pet") { b.running(b.gallery.selected.value!!) }
        assertTrue("no page waits on Sync", onMain { b.sync.pageStatus.value.isEmpty() })
        checkInvariants("after the delete")
    }

    /** Played offline with "Play This Copy" while another device played on: the newer progress
     *  wins, the offline copy goes to Backups and is never uploaded over it. */
    @Test fun offlinePlayNeverOverwritesNewerProgress() = runBlocking {
        val a = phone("A"); val b = phone("B")
        a.open(p1 to "P1@7"); b.open(tomomix to null)
        pair(a, b)
        a.background(); delay(1500)   // A puts P1 away (uploads it, lets go)
        b.addHere(p1)
        eventually("B brought P1 over") { b.running(p1.id) }
        b.press(p1.id)            // P1@8, on B
        b.background()            // uploads and lets go
        delay(1500)
        a.foreground(); a.show(p1)
        eventually("A brought P1 back") { a.running(p1.id) }
        b.serverUrl = OFFLINE
        b.foreground(); b.show(p1)
        eventually("B can't reach Sync") { b.status(p1.id) is Sync.PageStatus.Offline }
        offlineCopies += p1.id
        onMain { b.sync.playAnyway(b.gallery.device(p1.id)!!) }
        eventually("B plays its copy") { b.running(p1.id) }
        b.press(p1.id)                                       // B's offline copy: P1@9
        repeat(3) { a.press(p1.id) }                         // A meanwhile: P1@11
        a.background()                                       // A uploads P1@11
        delay(500)
        b.serverUrl = SERVER
        b.background()                                       // B tries to upload its offline copy
        delay(1500)
        b.foreground(); b.show(p1)
        eventually("B gets A's newer copy", 30) { b.running(p1.id) && b.page(p1.id)?.memory == "P1@11" }
        offlineCopies -= p1.id
        assertTrue("B's offline copy is in Backups", onMain { b.backups.any { it.second == "P1@9" } })
        checkInvariants("after coming back online")
    }

    /** Joining with a pet the group already has: both are kept (B's becomes "P1 2"). Fixed in a9324d1. */
    @Test fun joinKeepsBothWhenPetsClash() = runBlocking {
        val a = phone("A"); val b = phone("B")
        a.open(p1 to "A-P1@20"); b.open(p1 to "B-P1@3")
        pair(a, b)
        val second = p1.modelID + Catalog.COPY_SEPARATOR + "2"
        eventually("B kept its P1 as copy 2") { b.gallery.device(second) != null && b.progressOf(second) == "B-P1@3" }
        eventually("Sync has both P1s") { a.sync.state.value?.pets?.map { it.id }?.containsAll(listOf(p1.id, second)) == true }
        a.background(); delay(1500)   // A puts its P1 away
        b.addHere(p1)
        eventually("B brings A's P1 over") { b.running(p1.id) && b.page(p1.id)?.memory == "A-P1@20" }
        checkInvariants("after joining")
    }

    // ---- Both apps open at the same time ----

    /** Both apps open on Tomomix: one plays it, the other says where it is. When the one playing
     *  it moves to another pet, or goes to the background, the other gets it by itself within a
     *  beat; nobody ever shows a stopped game with nothing on it (checked throughout). */
    @Test fun bothOpenTomomixFollowsWhoeverShowsIt() = runBlocking {
        val a = phone("A"); val b = phone("B")
        a.open(tomomix to "Tomo@10", p1 to "P1@1"); b.open(p1 to null)
        pair(a, b)
        eventually("A plays Tomomix") { a.running(tomomix.id) }
        b.show(tomomix)
        eventually("B says it's open on A") { b.status(tomomix.id) is Sync.PageStatus.Busy }
        a.show(p1)                                     // A switches to another pet
        eventually("Tomomix comes to B by itself", 15) { b.running(tomomix.id) }
        b.press(tomomix.id)
        a.show(tomomix)                                // A comes back to it: B has it now
        eventually("A says it's open on B") { a.status(tomomix.id) is Sync.PageStatus.Busy }
        b.background()                                 // B goes to the background
        eventually("Tomomix comes back to A by itself", 15) { a.running(tomomix.id) }
        assertEquals("A has B's progress", "Tomo@11", onMain { a.page(tomomix.id)!!.memory })
        b.foreground()                                 // B back, still on Tomomix: A has it
        eventually("B says it's open on A") { b.status(tomomix.id) is Sync.PageStatus.Busy }
        a.show(p1); b.addHere(p1)                      // both on P1 now (B adds it)
        eventually("one of them plays P1") { a.running(p1.id) || b.running(p1.id) }
        delay(3000)
        checkInvariants("both on P1")
    }

    /** Both open, asking back and forth: each ask hands it over, and it stays where it was asked to. */
    @Test fun bothOpenAskingBackAndForth() = runBlocking {
        val a = phone("A"); val b = phone("B")
        a.open(tomomix to "Tomo@1"); b.open(p1 to "P1@1")
        pair(a, b)
        b.show(tomomix)
        repeat(2) { round ->
            for ((asker, holder) in listOf(b to a, a to b)) {
                eventually("${holder.name} plays it ($round)", 30) { holder.running(tomomix.id) }
                eventually("${asker.name} says it's on ${holder.name}") { asker.status(tomomix.id).let { it is Sync.PageStatus.Busy || it is Sync.PageStatus.Elsewhere } }
                onMain { asker.sync.bringHereAsync(tomomix, SyncClient.TakeMode.ASK) }
                eventually("${asker.name} gets it ($round)", 30) { asker.running(tomomix.id) }
                asker.press(tomomix.id)
            }
        }
        assertEquals("every round's progress came along", "Tomo@5", onMain { a.page(tomomix.id)!!.memory })
    }
}
