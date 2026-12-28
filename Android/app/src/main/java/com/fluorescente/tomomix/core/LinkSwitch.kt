package com.fluorescente.tomomix.core

/**
 * Lets both players move a connection to another of their toys (iOS
 * LinkSwitch, message for message). Knows nothing of Android, so two of them
 * can be tested against each other.
 *
 * Each phone counts its own toys, from 0, the one it connected with. A
 * [LinkPort] belongs to one pair of toys, so to one pair of counts, and every
 * change starts a new one on both phones. Signals carry no counts of their
 * own: [OPEN] says which pair all signals after it are for, and [LinkGate]
 * keeps those of any other pair away from the port.
 *
 * The messages travel with [FriendScreenLogic]'s, only between apps that say
 * [FriendScreenLogic.VERSION] 2 or later.
 */
class LinkSwitch(
    model: String,
    friendModel: String,
    private val canLink: (String, String) -> Boolean,
    private val say: (ByteArray) -> Unit,
    /** null: the old port ends, at once. A pair: a new one for these toys. Without one, the two can't connect. */
    private val change: (Pair?) -> Unit,
) {
    companion object {
        /** The sender's toy from now on: its count, then its model. */
        const val TOY: Byte = 7
        /** The signals that follow are for this pair: the sender's count, then the receiver's. */
        const val OPEN: Byte = 8

        /** The pair in an [OPEN], as the receiving phone sees it. */
        fun opened(message: ByteArray): Counts? =
            if (message.size == 3 && message[0] == OPEN) Counts(message[2], message[1]) else null
    }

    /** Mine first. They wrap around, which is fine: only the newest matters. */
    data class Counts(val mine: Byte, val theirs: Byte)
    data class Pair(val counts: Counts, val model: String, val friendModel: String)

    var model = model
        private set
    var friendModel = friendModel
        private set
    private var counts = Counts(0, 0)
    val fits get() = canLink(model, friendModel)

    /** This player is on another toy now. */
    fun moveTo(model: String, evenIfSame: Boolean = false) {
        if (model == this.model && !evenIfSame) return
        this.model = model
        counts = counts.copy(mine = (counts.mine + 1).toByte())
        say(byteArrayOf(TOY, counts.mine) + model.toByteArray())
        open()
    }

    /** A [TOY] message. */
    fun receive(message: ByteArray) {
        if (message.size < 3 || message.size > 42 || message[0] != TOY) return
        counts = counts.copy(theirs = message[1])
        friendModel = String(message, 2, message.size - 2)
        open()
    }

    private fun open() {
        // First the old port falls silent: the engine's thread may be
        // transmitting right now, and nothing of it may follow the OPEN.
        change(null)
        if (!fits) return
        say(byteArrayOf(OPEN, counts.mine, counts.theirs))
        change(Pair(counts, model, friendModel))
    }
}

/**
 * Between the network and the port: hands over only the signals meant for the
 * pair of toys the port is for, and keeps those that came before the port was
 * ready. Any thread; messages in the order they arrived.
 */
class LinkGate {
    private var arriving = LinkSwitch.Counts(0, 0)
    private var ready: LinkSwitch.Counts? = null
    private var deliver: ((ByteArray) -> Unit)? = null
    private val early = ArrayDeque<ByteArray>()

    /** An [LinkSwitch.OPEN] arrived. */
    @Synchronized fun opened(counts: LinkSwitch.Counts) {
        arriving = counts
        early.clear()
    }

    /** A signal arrived. */
    @Synchronized fun receive(bytes: ByteArray) {
        val port = deliver
        if (port != null && ready == arriving) port(bytes)
        else if (early.size < 2_000) early.addLast(bytes)
    }

    /** The port for this pair is ready, or there is none (null). */
    @Synchronized fun put(counts: LinkSwitch.Counts?, deliver: ((ByteArray) -> Unit)?) {
        ready = counts
        this.deliver = deliver
        if (deliver == null || counts != arriving) return
        while (early.isNotEmpty()) deliver(early.removeFirst())
    }

    /** A new connection: both start at the first pair. */
    @Synchronized fun reset() {
        arriving = LinkSwitch.Counts(0, 0)
        ready = null
        deliver = null
        early.clear()
    }
}
