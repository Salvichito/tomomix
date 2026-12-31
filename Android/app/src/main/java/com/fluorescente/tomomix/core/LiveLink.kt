package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.tomomix.TomomixController

/**
 * A connection that is up, nearby or over the internet: the port for the two
 * toys it is between right now, and moving it to other toys ([LinkSwitch];
 * iOS LiveLink). [OnlineLink] or [NearbyLink] made it and carries the
 * messages. Main thread.
 */
class LiveLink(
    page: PageController,
    /** null if the friend's phone hasn't said it; its app has checked that the two fit. */
    friendModel: String?,
    private val gate: LinkGate,
    /** What the friend's app can do ([OnlineLink]'s hello). */
    private val friendTakesTurns: Boolean = false,
    private val friendIsQuick: Boolean = false,
    /** The same for [NearbyLink], where the app says it once connected. */
    private val friendIsQuickNearby: () -> Boolean = { false },
    /** Carries what the toy transmits. From the engine's thread. */
    private val signal: (ByteArray) -> Unit,
    say: (ByteArray) -> Unit,
    /** The two toys, as they are now, have this port. null: they can't connect. */
    private val onPort: (LiveLink, LinkPort?) -> Unit,
) {
    /** This player's side. */
    var page = page
        private set
    private var port: LinkPort? = null
    private val toys = LinkSwitch(page.device.modelID, friendModel.orEmpty(), NearbyLink::canLink, say, ::change)
    val friendModel: String? get() = toys.friendModel.ifEmpty { null }
    val fits: Boolean get() = friendModel == null || toys.fits

    /** The first pair needs no OPEN: older apps know nothing else. */
    fun start() = change(if (fits) LinkSwitch.Pair(LinkSwitch.Counts(0, 0), page.device.modelID, toys.friendModel) else null)

    /** Even to another of the same model: it needs a port of its own. */
    fun moveTo(page: PageController) {
        this.page = page
        toys.moveTo(page.device.modelID, evenIfSame = true)
    }

    /** The friend is on another toy now ([LinkSwitch.TOY]). */
    fun receive(message: ByteArray) = toys.receive(message)

    /** The connection is down. */
    fun end() {
        port?.close()
        port = null
        gate.put(null, null)
    }

    private fun change(pair: LinkSwitch.Pair?) {
        end()
        if (pair != null) {
            // Take turns only if both apps can and it's P's with P's (iOS LinkPort.takesTurns).
            val turns = friendTakesTurns && pair.model == "ps" && pair.friendModel == "ps"
            // Not the first pair nearby: one phone may not have heard yet what the other's app can.
            // Every later pair comes after both have.
            val quickNearby = pair.counts != LinkSwitch.Counts(0, 0) && friendIsQuickNearby() && NearbyLink.quickNearby(pair.model, pair.friendModel)
            val quick = quickNearby || (friendIsQuick && NearbyLink.quick(pair.model, pair.friendModel))
            val new = LinkPort(NearbyLink.window(pair.model, pair.friendModel, turns, quick), signal)
            port = new
            gate.put(pair.counts, new::receive)
        }
        onPort(this, port)
    }
}

/** Only emulated toys connect; Tomomix has nothing to plug in. */
internal fun PageController.setLink(port: LinkPort?, peerName: String?) { (this as? TamaController)?.setLink(port, peerName) }

/** A line at the bottom of its page. */
internal fun PageController.tellPlayer(text: String) {
    if (this is TomomixController) postMessage(text) else (this as? TamaController)?.postMessage(text)
}
