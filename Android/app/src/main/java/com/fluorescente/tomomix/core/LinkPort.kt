package com.fluorescente.tomomix.core

/**
 * One connection's end of the link (link_port.c, iOS LinkPort). Made when a
 * connection starts, or moves on to another toy ([LiveLink]), and closed when
 * that ends. It outlives the engine: leaving
 * the app, swiping to another page and Pause all stop the engine, and the
 * other phone goes on counting frames meanwhile. [window]: [NearbyLink.window].
 */
class LinkPort(window: Int, private val out: (ByteArray) -> Unit) {
    @Volatile private var handle = nNew(window)
    @Volatile private var open = true

    /** A message from the other phone. */
    @Synchronized fun receive(bytes: ByteArray) {
        if (open) nReceive(handle, bytes)?.let(out)
    }

    /** Counts up whenever this Tama transmits something ([FriendScreenLogic]). */
    val transmitted: Long
        @Synchronized get() = if (open) nTransmitted(handle) else 0

    private val sending = Any()

    /** From the engine's thread, with the native port they are from. Silent
     *  once [close] returns, so nothing of an old connection reaches the one
     *  that replaced it. */
    fun send(from: Long, bytes: ByteArray) = synchronized(sending) { if (open && from == handle) out(bytes) }

    @Synchronized fun attach(e: NativeEngine) { if (open) e.linkAttach(handle) else e.linkAttach(0) }

    /** An engine still holding the port keeps it alive until it lets go. */
    @Synchronized fun close() {
        if (!open) return
        synchronized(sending) { open = false }
        nRelease(handle)
        handle = 0
    }

    companion object {
        /** Added to the window for two toys on this phone: they run as fast as they can while they talk (link_port.h LP_RUSH). */
        const val RUSH = 256
        init { System.loadLibrary("tomomix") }
        @JvmStatic external fun nNew(window: Int): Long
        @JvmStatic external fun nRelease(port: Long)
        @JvmStatic external fun nTransmitted(port: Long): Long
        @JvmStatic external fun nReceive(port: Long, bytes: ByteArray): ByteArray?
    }
}
