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
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val groups = ConcurrentHashMap<String, Group>()

    private fun key(d: TamaDevice) = if (d.family == Family.CTAMA) "ctama." + d.id else d.family.name

    /** The app came to the front: catch up everyone but [except] (the page on screen). */
    fun start(except: TamaDevice?) {
        val now = System.currentTimeMillis()
        val due = Settings.ownedOrder().mapNotNull { Catalog.find(it) }.filter { d ->
            d.family != Family.TOMOMIX && d.family != Family.J2ME && !Settings.isPaused(d.id) &&
                Paths.rom(d.id).exists() && Sync.mayRunInBackground(d.id) &&
                (now - (Settings.caughtUpTo(d.id) ?: now)) / 1000.0 > MIN_OWED_SECS
        }
        for ((k, list) in due.groupBy { key(it) }) {
            if (except != null && k == key(except)) continue
            if (groups[k]?.job?.isActive == true) continue
            val g = Group()
            g.job = scope.launch(start = CoroutineStart.LAZY) {
                for (d in list) { if (g.stopped) break; catchUp(d, g) }
                groups.remove(k, g)
            }
            groups[k] = g
            g.job.start()
        }
    }

    /** A page of [d]'s family is starting: stop that family and wait for its save. */
    suspend fun yieldTo(d: TamaDevice) {
        val g = groups[key(d)] ?: return
        g.stopped = true
        synchronized(g) { g.engine?.abortCatchUp() }
        g.job.join()
    }

    /** The app left the front. */
    fun stopAll() {
        for (g in groups.values) { g.stopped = true; synchronized(g) { g.engine?.abortCatchUp() } }
    }

    private fun catchUp(d: TamaDevice, g: Group) {
        val e = NativeEngine(d.family, d.id, Paths.root.absolutePath)
        try {
            e.setOptions(Settings.speed(d), d.family == Family.T18 || Settings.stayAwake(d))
            Figures.pluggedData(d)?.let { e.setFigure(it) }
            synchronized(g) { g.engine = e }
            if (g.stopped || !e.boot()) return
            val now = System.currentTimeMillis()
            val caughtUpTo = CatchUpLimit.start(Settings.caughtUpTo(d.id) ?: now, d, now)
            val owed = (now - caughtUpTo) / 1000.0
            if (owed > 1 && !g.stopped) {
                val adv = e.catchUp(owed, BUDGET_SECS)
                if (adv > 0 && e.save()) Settings.setCaughtUpTo(d.id, caughtUpTo + (adv * 1000).toLong())
                e.takeCatchUpCall() // the player is in the app: no notification
            }
            e.releaseCore()
        } finally {
            synchronized(g) { g.engine = null } // never aborted after this
            e.destroy()
        }
    }
}
