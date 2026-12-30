package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.data.CatchUpLimit
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * When the app comes to the front, every other pet catches up at the same
 * time, each family on its own core of the phone, so most are done before
 * they're swiped to (Salvador, Dec 2026). A family's core is one set of C
 * globals, so its pets take turns; the color models each have their own.
 * A page that starts asks its family to stop first ([yieldTo]); what was
 * replayed is saved, and the page catches up the rest. Leaving the app stops
 * them all. iOS: ForegroundCatchUp.
 */
object ForegroundCatchUp {
    /** Under this much time away, a pet isn't worth booting here. */
    private const val MIN_OWED_SECS = 60.0
    /** Per pet; a page that wants it stops it long before. */
    private const val BUDGET_SECS = 300.0

    private class Group {
        lateinit var job: Job
        @Volatile var engine: NativeEngine? = null
        @Volatile var stopped = false
        /** The pet [engine] is. */
        @Volatile var current: String? = null
        /** Pets the player deleted meanwhile. */
        val deleted: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val groups = ConcurrentHashMap<String, Group>()

    private fun key(d: TamaDevice) = if (d.family == Family.CTAMA) "ctama." + d.id else d.family.name

    /** Its picture for the Devices drawer can be older than its save (the background worker saves
     *  no pictures): the older of the two decides. Tamagotchi Monster works its time away out
     *  itself, so it's only looked at ([phoneGames]) for the drawer. */
    private fun isDue(d: TamaDevice, minAwaySecs: Double, phoneGames: Boolean): Boolean {
        // "Fill Every Heart" waits for nobody's clock, a paused one's neither.
        if (HeartsFill.owes(d.id)) return d.family != Family.TOMOMIX && Paths.rom(d.id).exists() && Sync.mayRunInBackground(d.id)
        if (d.family == Family.TOMOMIX || d.isStation || Settings.isPaused(d.id) || !Paths.rom(d.id).exists() || !Sync.mayRunInBackground(d.id)) return false
        if (d.family == Family.J2ME) return phoneGames && d.modelID == "tamagotchi-monster" &&
            java.io.File(Paths.saves, d.id + ".j2me").exists()
        val now = System.currentTimeMillis()
        val caughtUpTo = Settings.caughtUpTo(d.id) ?: return false
        return (now - minOf(caughtUpTo, Paths.frame(d.id).lastModified())) / 1000.0 > minAwaySecs
    }

    private fun due(minAwaySecs: Double, phoneGames: Boolean) =
        Settings.ownedOrder().mapNotNull { Catalog.find(it) }.filter { isDue(it, minAwaySecs, phoneGames) }

    /** Another pet is waiting for the core [current] is playing on. */
    fun anyoneDue(current: TamaDevice, minAwaySecs: Double) =
        due(minAwaySecs, false).any { it.id != current.id && key(it) == key(current) }

    /**
     * The app came to the front, or the Devices drawer wants fresh pictures: catch up everyone
     * but [except] (the page on screen, which does its own). [familyFree]: that page isn't using
     * its core, so the pets sharing it get their turn too; [onFamilyDone] is called once they've
     * had it (not if a starting page stopped them).
     */
    fun start(except: TamaDevice?, familyFree: Boolean = false, minAwaySecs: Double = MIN_OWED_SECS,
              phoneGames: Boolean = false, onFamilyDone: () -> Unit = {}) {
        val due = due(minAwaySecs, phoneGames).filter { it.id != except?.id && !Gallery.isUp(it.id) }
        // Two toys connected on this phone ([LocalLink]): the one that isn't on screen plays too.
        val inUse = Gallery.owned.value.filter { it.id != except?.id && Gallery.isUp(it.id) }.map { key(it) }
        for ((k, list) in due.groupBy { key(it) }) {
            val sharesCurrent = except != null && k == key(except)
            if (k in inUse || (sharesCurrent && !familyFree)) continue
            if (groups[k]?.job?.isActive == true) continue
            val g = Group()
            val ids = list.map { it.id }
            g.job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    for (d in list) {
                        if (g.stopped) break
                        if (d.id in g.deleted) continue
                        if (d.family == Family.J2ME) lookAt(d) else catchUp(d, g)
                        if (d.id in g.deleted) clearAway(d.id)
                        DeviceRefresh.ended(listOf(d.id))
                    }
                } finally {
                    DeviceRefresh.ended(ids)
                    groups.remove(k, g)
                }
                if (sharesCurrent && !g.stopped) scope.launch(Dispatchers.Main) { onFamilyDone() }
            }
            groups[k] = g
            DeviceRefresh.began(ids)
            g.job.start()
        }
    }

    /**
     * Something else needs [d]'s core for a while with the app closed
     * (NextCallAlerts): waits for the family's catch-up, then runs [block] like
     * one, so a page that starts stops it too ([yieldTo]). [block] hands over
     * each engine it runs, and null before destroying it. False if it couldn't.
     */
    suspend fun borrow(d: TamaDevice, block: (run: (NativeEngine?) -> Boolean) -> Unit): Boolean {
        val k = key(d)
        groups[k]?.job?.join()
        val g = Group()
        g.current = d.id
        g.job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block { e -> synchronized(g) { g.engine = e; !g.stopped && d.id !in g.deleted } }
                if (d.id in g.deleted) clearAway(d.id)
            } finally {
                groups.remove(k, g)
            }
        }
        if (groups.putIfAbsent(k, g) != null) { g.job.cancel(); return false }
        g.job.start()
        g.job.join()
        return true
    }

    /** A page of [d]'s family is starting: stop that family and wait for its save. */
    suspend fun yieldTo(d: TamaDevice) {
        val g = groups[key(d)] ?: return
        g.stopped = true
        synchronized(g) { g.engine?.abortCatchUp() }
        g.job.join()
    }

    /** Stops the catch-up under way, keeping what it did, so a new [start] covers everyone. */
    suspend fun stopAndWait() {
        stopAll()
        join()
    }

    /**
     * The player is deleting this pet: skips it, or stops it if it's being caught up right now, which
     * then clears away what it saved. Call it before its files go. iOS: ForegroundCatchUp.forget.
     */
    fun forget(id: String) {
        for (g in groups.values) {
            g.deleted += id
            synchronized(g) { if (g.current == id) g.engine?.abortCatchUp() }
        }
        DeviceRefresh.ended(listOf(id))
    }

    /** What a pet saved after it was deleted. Not if its ROM is there: its files are only now being
     *  deleted (TamaController.removeData), or it was imported again. */
    private fun clearAway(id: String) {
        if (Paths.rom(id).exists()) return
        Paths.saveFiles(id).forEach { it.delete() }
        Paths.frame(id).delete()
        Settings.clearDevice(id)
        PetCalls.set(id, false)
    }

    /** Waits until every pet had its turn. */
    suspend fun join() {
        for (g in groups.values.toList()) g.job.join()
    }

    /** The app left the front. */
    fun stopAll() {
        for (g in groups.values) { g.stopped = true; synchronized(g) { g.engine?.abortCatchUp() } }
    }

    private fun savePicture(d: TamaDevice, e: NativeEngine) {
        val raw = ByteArray(FrameDecoder.frameBytes(d) + 16)
        // Asleep, the m!x's screen is off: wake it for the picture (its save is already on disk).
        if (d.family == Family.MIX) e.mixDrawForPeek()
        if (e.renderNow(raw) <= 0) return
        val frame = FrameDecoder(d).decode(raw, 0)
        // A color toy asleep with its screen off: its last lit picture says more than a black card.
        if (d.family.hasColorScreen && SavedFrames.isScreenOff(frame.bitmap)) return
        SavedFrames.save(d, frame)
    }

    /** Tamagotchi Monster: booted at "now" to read its attention icon and draw it; nothing is saved
     *  (CatchUpWorker.checkPhoneGame, without the notification), unless its hearts are to be filled. */
    private fun lookAt(d: TamaDevice) {
        val e = NativeEngine(d.family, d.id, Paths.root.absolutePath)
        try {
            if (!e.boot()) return
            val filled = if (HeartsFill.owes(d.id)) e.fillHeartsClosed() >= 0 else null
            e.catchUp(1.0, 5.0)
            val calling = e.takeCatchUpCall()
            PetCalls.set(d.id, calling)
            if (!calling) PhoneGameAlerts.set(d.id, false)
            savePicture(d, e)
            // After the picture: saving closes the game.
            if (filled != null) HeartsFill.finishPhoneGame(d, filled && e.save())
            e.releaseCore()
        } finally {
            e.destroy()
        }
    }

    private fun catchUp(d: TamaDevice, g: Group) {
        val e = NativeEngine(d.family, d.id, Paths.root.absolutePath)
        try {
            e.setOptions(Settings.speed(d), d.family == Family.T18 || Settings.stayAwake(d))
            Figures.pluggedData(d)?.let { e.setFigure(it) }
            SmartCards.insertedData(d)?.let { e.setFigure(it) }
            synchronized(g) { g.engine = e; g.current = d.id }
            if (g.stopped || d.id in g.deleted || !e.boot()) return
            val now = System.currentTimeMillis()
            val caughtUpTo = CatchUpLimit.start(Settings.caughtUpTo(d.id) ?: now, d, now)
            // A paused one is only here for its hearts: its clock stands still.
            val owed = if (Settings.isPaused(d.id)) 0.0 else (now - caughtUpTo) / 1000.0
            if (owed > 1 && !g.stopped && d.id !in g.deleted) {
                val adv = e.catchUp(owed, BUDGET_SECS)
                if (adv > 0 && e.save()) {
                    val reached = caughtUpTo + (adv * 1000).toLong()
                    Settings.setCaughtUpTo(d.id, reached)
                    NextCallAlerts.advanced(d.id, caughtUpTo, reached)
                }
                // The player is in the app: no notification, just the mark in the Devices drawer.
                if ((e.takeCatchUpCall() || e.takeCatchUpAgain()) && PetCalls.isHeard(d)) PetCalls.set(d.id, true)
            }
            if (HeartsFill.owes(d.id) && !g.stopped && d.id !in g.deleted) HeartsFill.fill(d, e)
            // After the save: drawing can wake a sleeping toy.
            if (d.family == Family.T18) PetCalls.set(d.id, e.t18Attention())
            savePicture(d, e)
            e.releaseCore()
        } finally {
            synchronized(g) { g.engine = null; g.current = null } // never aborted after this
            e.destroy()
        }
    }
}
