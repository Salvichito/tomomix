package com.fluorescente.tomomix.core

/**
 * What the friend's screen and the six words need to say to the other phone,
 * and when (iOS FriendScreenLogic, message for message). Knows nothing of
 * Android and is told the time, so two of them can be tested against each
 * other.
 *
 * Both phones see each other's toy until a player hides it. While the two
 * toys talk the pictures wait, to leave the way free for them.
 *
 * Each message is one of these bytes and what follows it. The carrier puts
 * its own tag in front ([OnlineLink], [NearbyLink]), one that older versions
 * of the app skip; those never say [HI], so nothing else is sent to them.
 */
class FriendScreenLogic {
    companion object {
        /** This app knows these messages. Then the version. */
        const val HI: Byte = 0
        /** A PNG (or JPEG) of the sender's screen. */
        const val PICTURE: Byte = 1
        /** No picture for now: the sender's toy used the camera. */
        const val CAMERA: Byte = 2
        /** One of the six words, by its place in the list. */
        const val WORD: Byte = 3
        /** Show the screens on both phones. */
        const val SHOW: Byte = 4
        /** Whether the sender is looking (1) or not (0). */
        const val WATCHING: Byte = 5
        /** The sender's toy is transmitting. */
        const val TALKING: Byte = 6

        // 7 and 8 are LinkSwitch's.

        /** 2: the players can move the connection to other toys ([LinkSwitch]).
         *  3: two nearby P's can connect the quick way ([NearbyLink.quickNearby]). */
        const val VERSION: Byte = 3
        const val WORDS = 6

        /** Never more than three pictures a second. */
        const val PICTURE_MS = 333L
        /** Nobody has pressed anything here for [IDLE_AFTER_MS]: far fewer. */
        const val IDLE_PICTURE_MS = 3_000L
        const val IDLE_AFTER_MS = 30_000L
        const val WORD_MS = 4_000L
        /** Older apps never say [HI]; one that does says it at once. */
        const val HI_MS = 4_000L
        /** Both toys transmitted this close together: they are talking. */
        const val TALK_MS = 3_000L
        /** Silence after which they are done. */
        const val TALK_OVER_MS = 10_000L
        const val TALK_TELL_MS = 1_000L
        /** No pictures this soon after a signal, to leave the way free. */
        const val SIGNAL_MS = 1_000L
        private const val NEVER = Long.MIN_VALUE / 4
    }

    private var send: ((ByteArray) -> Unit)? = null
    private var startedAt = NEVER

    /** The friend's screen is open on this phone. */
    var shown = true
        private set
    /** The friend's app knows all this. */
    var friendHere = false
        private set
    /** The friend's app can move the connection to another toy, and knows when this one does. */
    var friendSwitches = false
        private set
    var friendIsQuickNearby = false
        private set
    /** The friend's last picture. */
    var picture: ByteArray? = null
        private set
    /** The friend's toy used the camera, so there is no picture. */
    var friendCamera = false
        private set
    /** The word the friend just sent. */
    var word: Int? = null
        private set
    private var wordUntil = NEVER

    private var friendWatching = false
    private var lastSent: ByteArray? = null
    private var lastTry = NEVER
    private var cameraUsed = false
    private var cameraOn = false
    private var toldCamera = false
    /** The toy on this side, and those of this connection whose camera was used. */
    private var toy = ""
    private val cameraToys = mutableSetOf<String>()

    private var signals = 0L
    private var mine = NEVER
    private var theirs = NEVER
    private var told = NEVER
    private var talking = false

    /** Connected. What came in before this counts. */
    fun start(now: Long, shown: Boolean = true, send: (ByteArray) -> Unit) {
        this.send = send
        startedAt = now
        this.shown = shown
        say(HI, VERSION)
        say(WATCHING, if (shown) 1 else 0)
    }

    /** The friend has an older app: no picture will come. */
    fun friendIsOld(now: Long) = send != null && !friendHere && now - startedAt > HI_MS

    fun receive(message: ByteArray, now: Long) {
        if (message.isEmpty()) return
        val value = message.getOrNull(1)?.toInt() ?: 0
        when (message[0]) {
            HI -> { friendHere = true; friendSwitches = value >= 2; friendIsQuickNearby = value >= 3 }
            PICTURE -> { picture = message.copyOfRange(1, message.size); friendCamera = false }
            CAMERA -> { picture = null; friendCamera = true }
            WORD -> if (value in 0 until WORDS) {
                word = value
                wordUntil = now + WORD_MS
                open(true)
            }
            SHOW -> { friendWatching = true; forgetSent(); open(true) }
            WATCHING -> { friendWatching = value == 1; forgetSent() }
            TALKING -> theirs = now
        }
    }

    /** Ten times a second. [signals] counts what this toy has transmitted ([LinkPort.transmitted]). */
    fun tick(now: Long, signals: Long, camera: Boolean) {
        if (word != null && now >= wordUntil) word = null
        cameraOn = camera
        if (camera) cameraUsed = true
        if (signals != this.signals) {
            this.signals = signals
            mine = now
            if (now - told >= TALK_TELL_MS) { told = now; tell(TALKING) }
        }
        val last = maxOf(mine, theirs)
        if (!talking && now - mine < TALK_MS && now - theirs < TALK_MS) {
            talking = true
        } else if (talking && now - last > TALK_OVER_MS) talking = false
        if (cameraUsed && !toldCamera && friendHere && friendWatching) { toldCamera = true; tell(CAMERA) }
    }

    /** This player is on [toy] now, with a port of its own: its signals count from 0. */
    fun moveTo(toy: String) {
        if (cameraUsed) cameraToys += this.toy else cameraToys -= this.toy
        this.toy = toy
        cameraUsed = toy in cameraToys
        cameraOn = false
        forgetSent()
        lastTry = NEVER
        newPort()
    }

    /** The friend is on another toy now: its picture is on the way. */
    fun friendMoved() {
        picture = null
        friendCamera = false
        newPort()
    }

    private fun newPort() {
        signals = 0
        mine = NEVER
        theirs = NEVER
        talking = false
    }

    /** Whether to draw this toy's screen for the friend now. [lastUse]: the last time someone pressed anything here. */
    fun wantsPicture(now: Long, lastUse: Long): Boolean {
        if (send == null || !friendHere || !friendWatching || cameraUsed) return false
        if (talking && now - maxOf(mine, theirs) < SIGNAL_MS) return false
        return now - lastTry >= if (now - lastUse > IDLE_AFTER_MS) IDLE_PICTURE_MS else PICTURE_MS
    }

    /** The friend has none of this toy's pictures yet, or lost sight of them. */
    val pictureForgotten get() = lastSent == null

    /** The picture [wantsPicture] asked for; the same one twice isn't sent. */
    fun sendPicture(png: ByteArray, now: Long) {
        if (cameraUsed) return
        lastTry = now
        if (lastSent?.contentEquals(png) == true) return
        lastSent = png
        tell(PICTURE, *png)
    }

    /** The eye on the badge: opens it on both phones, closes it only here. */
    fun toggle() {
        if (shown) { open(false); return }
        // Its own player asks for the screens again: the camera is forgotten.
        if (!cameraOn) { cameraUsed = false; toldCamera = false }
        shown = true
        tell(SHOW)
    }

    fun sendWord(index: Int) = tell(WORD, index.toByte())

    private fun open(on: Boolean) {
        if (shown == on) return
        shown = on
        tell(WATCHING, if (on) 1 else 0)
    }

    private fun forgetSent() { lastSent = null; toldCamera = false }

    /** Only to an app that knows these messages. */
    private fun tell(kind: Byte, vararg rest: Byte) { if (friendHere) say(kind, *rest) }
    private fun say(kind: Byte, vararg rest: Byte) { send?.invoke(byteArrayOf(kind) + rest) }
}
