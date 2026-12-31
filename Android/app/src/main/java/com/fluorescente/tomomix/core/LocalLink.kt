package com.fluorescente.tomomix.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Two of the player's own toys connected with each other on this phone (iOS
 * LocalLink). Both run at once ([GalleryCore.playTogether]); the page on
 * screen is the one played and heard, and the other shows small under it
 * ([FriendScreen]), a tap away. Leaving both pages ends it; leaving the app
 * only until the player returns. Main thread.
 */
object LocalLink {
    /** [here]: the one on screen. [connected]: both are up, and see each other. */
    data class Pair(val here: TamaDevice, val other: TamaDevice, val connected: Boolean)
    private val _pair = MutableStateFlow<Pair?>(null)
    val pair: StateFlow<Pair?> = _pair.asStateFlow()

    private class End(val toy: TamaController) { var port: LinkPort? = null }
    private var here: End? = null
    private var other: End? = null
    private var watch: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** Carries what the toys transmit, in order: two engines handing it straight to each other's port could
     *  each wait for the other's. */
    private val wire by lazy { Executors.newSingleThreadExecutor { Thread(it, "LocalLink").apply { isDaemon = true } } }

    /** Whether two toys on one phone can connect. The in-store stations and the Pocket Designer only do
     *  that here: each with the toy it was made for (the Pocket Designer with another one too). iOS: LocalLink.canPair. */
    fun canPair(a: String, b: String): Boolean {
        val pair = setOf(a, b)
        return pair == setOf("station-idl", "idl") || pair == setOf("station-ps", "ps") ||
            pair == setOf("station-designer", "ps") || pair == setOf("station-designer") || NearbyLink.canLink(a, b)
    }

    /** The player's other toys that [d] can connect with, paused ones too. Not one that another device plays (Sync). */
    fun partners(d: TamaDevice): List<TamaDevice> = Gallery.owned.value.filter {
        it.id != d.id && canPair(d.modelID, it.modelID) && Sync.mayRunInBackground(it.id)
    }

    fun start(from: TamaController, to: TamaDevice) {
        val partner = Gallery.controller(to) as? TamaController ?: return
        if (partner === from || partner.state.value.paused || Gallery.selected.value != from.device.id) return
        stop()
        NearbyLink.stop()
        OnlineLink.stop()
        if (from.state.value.paused) from.togglePause()
        // Its core's other copy, if the two share one.
        partner.coreCopy = if (partner.device.family == from.device.family) 1 - from.coreCopy else 0
        val a = End(from)
        val b = End(partner)
        here = a
        other = b
        show(connected = false)
        Gallery.playTogether(from.device.id, partner.device.id)
        watch = scope.launch { while (here != null) { look(); delay(100) } }
    }

    fun stop() {
        val a = here ?: return
        val b = other ?: return
        watch?.cancel()
        here = null
        other = null
        _pair.value = null
        unplug(a, b)
        for (end in listOf(a, b)) { end.toy.setLink(null, null); end.toy.quiet = false }
        FriendScreen.stop(lost = false)
        Gallery.playAlone()
    }

    /** The app left the front: both stop and save. They connect afresh once both run again. */
    fun appLeft() {
        val a = here ?: return
        val b = other ?: return
        unplug(a, b)
        show(connected = false)
    }

    private fun look() {
        var a = here ?: return
        var b = other ?: return
        if (!Gallery.isForeground) return
        // The player went on to a third page, or one of them was removed, archived or taken over by Sync.
        // Or its firmware was replaced: its page has another controller now.
        if (listOf(a, b).any { end -> !Gallery.isUp(end.toy.device.id) || Gallery.device(end.toy.device.id)?.let { Gallery.controller(it) } !== end.toy }) { stop(); return }
        (a.toy.state.value.error ?: b.toy.state.value.error)?.let { stop(); a.toy.postMessage(it); return }
        // Started while it was still stopping from before: that start came to nothing.
        for (end in listOf(a, b)) if (!end.toy.isRunning() && !end.toy.isStarting) end.toy.appear()
        if (Gallery.selected.value == b.toy.device.id) {
            here = b.also { b = a; a = it }
            other = b
            show(connected = a.port != null)
        }
        // Paused, one of them would only keep the other waiting.
        val paused = a.toy.state.value.paused || b.toy.state.value.paused
        if (a.port != null) {
            if (paused) { unplug(a, b); show(connected = false) }
        } else if (!paused && listOf(a, b).all { it.toy.isRunning() && !it.toy.state.value.loading }) {
            plug(a, b)
            show(connected = true)
        }
    }

    private fun plug(a: End, b: End) {
        lateinit var toA: LinkPort
        lateinit var toB: LinkPort
        toA = LinkPort(window(a, b)) { bytes -> wire.execute { toB.receive(bytes) } }
        toB = LinkPort(window(b, a)) { bytes -> wire.execute { toA.receive(bytes) } }
        a.port = toA
        b.port = toB
    }

    /** The color toys and the stations hurry through their signals, which take most of a minute. */
    private fun window(end: End, other: End): Int {
        val device = end.toy.device
        val window = NearbyLink.window(device.modelID, other.toy.device.modelID, turns = false, quick = false)
        return if (device.family == Family.CTAMA && window > 0) window + LinkPort.RUSH else window
    }

    private fun unplug(a: End, b: End) {
        for (end in listOf(a, b)) { end.port?.close(); end.port = null }
    }

    /** Tells both toys and the page how things stand. */
    private fun show(connected: Boolean) {
        val a = here ?: return
        val b = other ?: return
        a.toy.quiet = false
        b.toy.quiet = true
        a.toy.setLink(a.port, b.toy.device.title)
        b.toy.setLink(b.port, a.toy.device.title)
        _pair.value = Pair(a.toy.device, b.toy.device, connected)
        FriendScreen.local(a.toy, b.toy, connected)
    }
}
