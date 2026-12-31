package com.fluorescente.tomomix.core

/**
 * One emulator core, driven from C (host.c). Everything time-critical --
 * stepping, input timing, sound, pacing -- runs on a native thread; this
 * class only starts and stops it and hears about new frames.
 *
 * Lifecycle: [boot] (load files) → optional [catchUp] → [start] … [stop] →
 * [save] → [releaseCore]. Not thread-safe by itself: [Engine] serializes it.
 */
class NativeEngine(val family: Family, val deviceId: String, root: String) {
    private val handle: Long = run {
        // The cores write their saves straight to disk: the folder must exist.
        java.io.File(root, "saves").mkdirs()
        nCreate(family.code, deviceId, root)
    }
    @Volatile var listener: ((Int) -> Unit)? = null

    /** Before [boot]: which copy of its core it runs on, 0 (as always) or 1 for the second of two toys
     *  connected on this phone ([LocalLink]). */
    fun useCopy(copy: Int) = nUseCopy(handle, copy)
    /** Of two toys connected on this phone, the one that isn't on screen makes no sound. */
    fun setQuiet(on: Boolean) = ifThere(Unit) { nSetQuiet(handle, on) }
    fun boot(): Boolean = nBoot(handle)
    fun catchUp(seconds: Double, budgetSeconds: Double): Double = nCatchUp(handle, seconds, budgetSeconds)
    fun takeCatchUpCall(): Boolean = nTakeCatchUpCall(handle)
    /** It went on calling for what it already called for before the catch-up: the player knows. */
    fun takeCatchUpAgain(): Boolean = nTakeCatchUpAgain(handle)
    /** It grew up (baby to child...) during catch-up. */
    fun takeCatchUpGrew(): Boolean = nTakeCatchUpGrew(handle)
    fun start(): Boolean = nStart(handle)
    fun stop() = nStop(handle)
    fun save(): Boolean = nSave(handle)
    fun releaseCore() = nReleaseCore(handle)
    /** Ends a catch-up running on another thread soon (ForegroundCatchUp). */
    fun abortCatchUp() = nAbortCatchUp(handle)
    fun destroy() = synchronized(this) { gone = true; nDestroy(handle) }
    private var gone = false
    /** For the sensors, the camera and whoever only asks: they come from other threads, and may be a moment late. */
    private inline fun <T> ifThere(otherwise: T, call: () -> T): T = synchronized(this) { if (gone) otherwise else call() }
    /** Booted; never save it afterwards: seconds until its next call after [from] (-1: none), seconds looked,
     *  and seconds until it next grows up (-1: not seen; once a call is found it's only looked for up to
     *  [enough] seconds after [from]), or null if [abortCatchUp] stopped it. A phone game counts from now, the others from their save. */
    fun nextCall(from: Double, max: Double, enough: Double, budgetSeconds: Double): DoubleArray? = nNextCall(handle, from, max, enough, budgetSeconds)

    fun smartTouch(quarter: Int) = nSmartTouch(handle, quarter)
    /** Smart motion sensor (g, gravity included), held shake, and microphone loudness 0..1. */
    fun smartMotion(x: Float, y: Float, z: Float) = ifThere(Unit) { nSmartMotion(handle, x, y, z) }
    fun smartShake(on: Boolean) = ifThere(Unit) { nSmartShake(handle, on) }
    fun smartMicLevel(level: Float) = ifThere(Unit) { nSmartMicLevel(handle, level) }
    /** Smart: seconds of time away still replayed in live play. */
    fun smartOwedSeconds(): Long = ifThere(0L) { nSmartOwedSeconds(handle) }
    /** Meets/On: its attention icon is lit (booted core only). */
    fun t18Attention(): Boolean = nT18Attention(handle)
    /** Meets/On: something but time changed what it does next, since boot (a press, a set clock...). */
    fun t18Touched(): Boolean = nT18Touched(handle)
    /** Meets/On, its thread stopped: the page of Mixing Meets has lost it. */
    fun webStop() = nWebStop(handle)
    /** m!x: wakes a booted core whose screen is off, for a still picture. Never save it afterwards. */
    fun mixDrawForPeek(): Boolean = nMixDrawForPeek(handle)
    fun pixGesture(code: Int) = nPixGesture(handle, code)
    /** A finger along the Pix pads, 0..1, or negative once it lifts; the pad it is on (0..2) or -1. */
    fun pixTouch(x: Float): Int = nPixTouch(handle, x)
    /** Three fingers: all three pads, until pixTouch(-1f). */
    fun pixTouchAll() = nPixTouchAll(handle)
    /** The Pix shutter button, down or up. Held, it opens the toy's camera. */
    fun pixShutter(down: Boolean) = nPixShutter(handle, down)
    fun pixCameraActive(): Boolean = ifThere(false) { nPixCameraActive(handle) }
    fun pixCamera(frame: ByteArray?, width: Int, height: Int, rotation: Int, mirror: Boolean) =
        ifThere(Unit) { nPixCamera(handle, frame, width, height, rotation, mirror) }
    fun button(index: Int, down: Boolean) = nButton(handle, index, down)
    fun setFastForward(on: Boolean) = nSetFastForward(handle, on)
    fun copyFrame(out: ByteArray): Int = nCopyFrame(handle, out)
    fun renderNow(out: ByteArray): Int = nRenderNow(handle, out)
    fun setClock(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int) = nSetClock(handle, y, mo, d, h, mi, s)
    fun setPoints(v: Int) = nSetPoints(handle, v)
    fun fillHearts() = nFillHearts(handle)
    /** Running: hunger, happiness and care mistakes in one number ([PetStats]). */
    fun petStats(): Int = ifThere(PetStats.UNREADABLE) { nPetStats(handle) }
    /** 4U, 4U+ and Friends, on the running core: [EV_TAP_MISSED] or [EV_TAP_NONE_LEFT] later if nothing plays. */
    fun randomTap() = nRandomTap(handle)
    /** Fills a booted core that isn't started, at once ([HeartsFill]); [save] it after. Seconds it
     *  ran for that, -1 if nothing was filled (don't save), -2 if it's still behind on time away. */
    fun fillHeartsClosed(): Double = nFillHeartsClosed(handle)
    /** Global Clock's shift, for the clocks the core sets on its own. */
    fun setClockShift(seconds: Long) = nSetClockShift(handle, seconds)
    fun setName(bytes: ByteArray, kind: Int) = nSetName(handle, bytes, kind)
    fun getPoints(): Int = nGetPoints(handle)
    /** Connection V3, booted or running: a copy of the game's own save, null otherwise. */
    fun v3Eeprom(): ByteArray? = ifThere(null) { nV3Eeprom(handle) }
    /** Connection V3, on the running core: goes to its Password menu and types ten digits. */
    fun typePassword(digits: String) = nTypePassword(handle, digits)
    fun openIcon(light: Int, count: Int) = nOpenIcon(handle, light, count)
    fun setOptions(rtcMult: Int, stayAwake: Boolean) = nSetOptions(handle, rtcMult, stayAwake)
    /** Phone games: the language a first start picks in the game's menu (0-4 = en es fr de it). */
    fun setGameLanguage(lang: Int) = nSetGameLanguage(handle, lang)
    /** Gotchi Figure (Tama-Go) or TamaSma Card (Smart): plug a dump in, or unplug with null. */
    fun setFigure(bytes: ByteArray?) = nSetFigure(handle, bytes)
    /** Downloads (colour Tamas; booted, not running). Raw records, see dlc_jni.c. */
    fun dlcList(): String? = nDlcList(handle)
    fun dlcInstall(path: String): String? = nDlcInstall(handle, path)
    fun dlcFree(kind: Int, slot: Int): Boolean = nDlcFree(handle, kind, slot)
    /** Emulated seconds this live session advanced, and the fast-forward part of that. */
    fun liveSeconds(): DoubleArray = nLiveSecs(handle)
    /** The same two, as they stood at the save [EV_SAVED] told about. */
    fun savedSeconds(): DoubleArray = nSavedSecs(handle)
    fun sampleRate(): Int = nSampleRate(handle)
    fun setRecording(on: Boolean) = nSetRecording(handle, on)
    fun takeAudio(out: ShortArray): Int = nTakeAudio(handle, out)
    /** Plugs this Tama into a connection ([LinkPort.attach]); 0 unplugs it. */
    fun linkAttach(port: Long) = nLinkAttach(handle, port)

    // Meets/On marriage (marry_jni.c): queued for the engine thread; status = state, progress, error, growth stage
    fun mmBegin(ids: IntArray, pals: IntArray, sex: Int, english: Boolean, dna: Int, from: Int, seed: Int): Boolean =
        nMmBegin(handle, ids, pals, sex, english, dna, from, seed)
    fun mmCancel() = nMmCancel(handle)
    fun mmStatus(): IntArray = nMmStatus(handle)
    /** Messages this Tama wants sent to the other phone, and the port they are from (called from the native thread). */
    @Volatile var linkSender: ((Long, ByteArray) -> Unit)? = null

    /** Called from the native thread. */
    @Suppress("unused")
    private fun onNative(events: Int) { listener?.invoke(events) }

    @Suppress("unused")
    private fun onLinkSend(port: Long, bytes: ByteArray) { linkSender?.invoke(port, bytes) }

    private external fun nCreate(family: Int, id: String, root: String): Long
    private external fun nUseCopy(h: Long, copy: Int)
    private external fun nSetQuiet(h: Long, on: Boolean)
    private external fun nBoot(h: Long): Boolean
    private external fun nCatchUp(h: Long, secs: Double, budget: Double): Double
    private external fun nAbortCatchUp(h: Long)
    private external fun nNextCall(h: Long, from: Double, max: Double, enough: Double, budget: Double): DoubleArray?
    private external fun nTakeCatchUpCall(h: Long): Boolean
    private external fun nTakeCatchUpAgain(h: Long): Boolean
    private external fun nTakeCatchUpGrew(h: Long): Boolean
    private external fun nStart(h: Long): Boolean
    private external fun nStop(h: Long)
    private external fun nSave(h: Long): Boolean
    private external fun nSetGameLanguage(h: Long, lang: Int)
    private external fun nReleaseCore(h: Long)
    private external fun nDestroy(h: Long)
    private external fun nSmartTouch(h: Long, quarter: Int)
    private external fun nSmartMotion(h: Long, x: Float, y: Float, z: Float)
    private external fun nSmartShake(h: Long, on: Boolean)
    private external fun nSmartMicLevel(h: Long, level: Float)
    private external fun nSmartOwedSeconds(h: Long): Long
    private external fun nT18Attention(h: Long): Boolean
    private external fun nT18Touched(h: Long): Boolean
    private external fun nWebStop(h: Long)
    private external fun nMixDrawForPeek(h: Long): Boolean
    private external fun nPixGesture(h: Long, code: Int)
    private external fun nPixTouch(h: Long, x: Float): Int
    private external fun nPixTouchAll(h: Long)
    private external fun nPixShutter(h: Long, down: Boolean)
    private external fun nPixCameraActive(h: Long): Boolean
    private external fun nPixCamera(h: Long, frame: ByteArray?, width: Int, height: Int, rotation: Int, mirror: Boolean)
    private external fun nButton(h: Long, b: Int, down: Boolean)
    private external fun nSetFastForward(h: Long, on: Boolean)
    private external fun nCopyFrame(h: Long, out: ByteArray): Int
    private external fun nRenderNow(h: Long, out: ByteArray): Int
    private external fun nSetClock(h: Long, y: Int, mo: Int, d: Int, hh: Int, mi: Int, s: Int): Boolean
    private external fun nSetPoints(h: Long, v: Int): Boolean
    private external fun nFillHearts(h: Long): Boolean
    private external fun nPetStats(h: Long): Int
    private external fun nRandomTap(h: Long)
    private external fun nFillHeartsClosed(h: Long): Double
    private external fun nSetClockShift(h: Long, secs: Long)
    private external fun nSetName(h: Long, bytes: ByteArray, kind: Int): Boolean
    private external fun nGetPoints(h: Long): Int
    private external fun nV3Eeprom(h: Long): ByteArray?
    private external fun nTypePassword(h: Long, digits: String)
    private external fun nOpenIcon(h: Long, light: Int, count: Int)
    private external fun nSetOptions(h: Long, rtcMult: Int, stayAwake: Boolean)
    private external fun nSetFigure(h: Long, bytes: ByteArray?)
    private external fun nDlcList(h: Long): String?
    private external fun nDlcInstall(h: Long, path: String): String?
    private external fun nDlcFree(h: Long, kind: Int, slot: Int): Boolean
    private external fun nLiveSecs(h: Long): DoubleArray
    private external fun nSavedSecs(h: Long): DoubleArray
    private external fun nSampleRate(h: Long): Int
    private external fun nSetRecording(h: Long, on: Boolean)
    private external fun nTakeAudio(h: Long, out: ShortArray): Int
    private external fun nLinkAttach(h: Long, port: Long)
    private external fun nMmBegin(h: Long, ids: IntArray, pals: IntArray, sex: Int, english: Boolean, dna: Int, from: Int, seed: Int): Boolean
    private external fun nMmCancel(h: Long)
    private external fun nMmStatus(h: Long): IntArray

    companion object {
        /** The Connection V3 password for an item, for the user name in that save (ios_v3_password). */
        @JvmStatic external fun v3Password(eeprom: ByteArray, item: Int): String?
        init { System.loadLibrary("tomomix") }
        const val EV_FRAME = 1
        const val EV_CALL = 2
        const val EV_CLOCK = 4
        const val EV_SAVED = 8
        const val EV_TAP_MISSED = 16
        const val EV_TAP_NONE_LEFT = 32
        @JvmStatic external fun nSetVolume(v: Float)
        @JvmStatic external fun nSmartSkipFades(on: Boolean)
        /** TamaSma Card dump: 1 = good, 0 = not one, -1 = damaged. */
        @JvmStatic external fun nSmartCardCheck(card: ByteArray): Int
        @JvmStatic external fun nSmartValidateSave(rom: ByteArray, game: ByteArray, state: ByteArray?): Boolean
        @JvmStatic external fun nPixValidateSave(rom: ByteArray, game: ByteArray, state: ByteArray?): Boolean
        @JvmStatic external fun nCtamaDevices(): Array<String>
        @JvmStatic external fun nCtamaRomSize(id: String): Int
        @JvmStatic external fun nDlcSupported(id: String): Boolean
        @JvmStatic external fun nMmLoad(dir: String): Int
        @JvmStatic external fun nMmIds(): IntArray
        @JvmStatic external fun nMmUsable(id: Int, part: Char): Boolean
        @JvmStatic external fun nMmColorable(id: Int, part: Char): Boolean
        @JvmStatic external fun nMmPaletteCount(): Int
        @JvmStatic external fun nMmSwatch(i: Int): Int
        @JvmStatic external fun nMmPart(id: Int, part: Char, pal: Int): IntArray?
        @JvmStatic external fun nMmPartner(ids: IntArray, pals: IntArray): IntArray?
        // Mixing Meets in the app's browser (web_ble.c): the running Meets/On as the site's Bluetooth toy.
        @JvmStatic external fun nWebReady(id: Int)
        @JvmStatic external fun nWebWrite(id: Int, data: ByteArray): Boolean
        @JvmStatic external fun nWebDisconnect()
        @JvmStatic external fun nWebPoll(): ByteArray?
    }
}
