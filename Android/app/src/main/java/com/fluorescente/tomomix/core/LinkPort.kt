package com.fluorescente.tomomix.core

/**
 * One connection's end of the link (link_port.c, iOS LinkPort). Made when a
 * connection starts and closed when it ends. It outlives the engine: leaving
 * the app, swiping to another page and Pause all stop the engine, and the
 * other phone goes on counting frames meanwhile. [window]: [NearbyLink.window].
 */
class LinkPort(window: Int, private val out: (ByteArray) -> Unit) {
    private var handle = nNew(window)
    @Volatile private var open = true

    /** A message from the other phone. */
    @Synchronized fun receive(bytes: ByteArray) {
        if (open) nReceive(handle, bytes)?.let(out)
    }

    /** Counts up whenever this Tama transmits something ([FriendScreenLogic]). */
    val transmitted: Long
        @Synchronized get() = if (open) nTransmitted(handle) else 0

    /** From the engine's thread. Silent once closed, so nothing of an old
     *  connection reaches the one that replaced it. */
    fun send(bytes: ByteArray) { if (open) out(bytes) }

    @Synchronized fun attach(e: NativeEngine) { if (open) e.linkAttach(handle) else e.linkAttach(0) }

    /** An engine still holding the port keeps it alive until it lets go. */
    @Synchronized fun close() {
        if (!open) return
        open = false
        nRelease(handle)
        handle = 0
    }

    private companion object {
        init { System.loadLibrary("tomomix") }
        @JvmStatic external fun nNew(window: Int): Long
        @JvmStatic external fun nRelease(port: Long)
        @JvmStatic external fun nTransmitted(port: Long): Long
        @JvmStatic external fun nReceive(port: Long, bytes: ByteArray): ByteArray?
    }
}
