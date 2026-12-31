package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.graphics.Bitmap
import com.fluorescente.tomomix.data.Backups
import com.fluorescente.tomomix.data.CatchUpLimit
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.SaveBackup
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.ui.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar

data class PageState(
    val loading: Boolean = false,
    /** How far the catch-up has come (0-99), under "Catching up…", once a
     *  pass hasn't finished it; for the Smart also while play replays the
     *  rest in fast motion (loading stays true). iOS: catchUpPercent. */
    val catchUpPercent: Int? = null,
    val paused: Boolean = false,
    val fastForward: Boolean = false,
    val error: String? = null,
    /** Who this Tama is connected to; null when it isn't. */
    val linkPeer: String? = null,
    val message: String? = null,
)

/** What the gallery needs from any page, emulated or Tomomix. */
interface PageController {
    val device: TamaDevice
    val state: StateFlow<PageState>
    fun appear()
    fun disappear()
    fun togglePause()
    /** Connected, a toy can't be paused by hand: a stray tap on its screen stopped it in the
     *  middle of a visit. A paused one can still resume. iOS: LinkableToy.canTogglePause. */
    val canTogglePause: Boolean get() = state.value.let { it.paused || it.linkPeer == null }
    /** The player's own pause and resume. */
    fun togglePauseByHand() { if (canTogglePause) togglePause() }
    fun backupNow()
    fun restore(backup: SaveBackup)
    fun currentFrameBitmap(): Bitmap?
    /** Sync puts another device's copy in place: stop for good, saving this copy first. */
    suspend fun stopForSync() {}
    /** Saves the running pet without leaving it, for a first upload. */
    suspend fun flushForSync() {}
    /** The player renamed this Tama. */
    fun renamed(device: TamaDevice) {}
    /** Its [PetStats] in one number, [PetStats.UNREADABLE] while it isn't running. */
    fun petStats(): Int = PetStats.UNREADABLE
}

/**
 * One emulated Tama: owns its [NativeEngine] while its page is on screen.
 * Port of the iOS PlayViewModel family (one class here: the per-family
 * differences live in C). All engine calls run on [worker], one at a time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TamaController(device: TamaDevice) : PageController {
    /** Swapped for a renamed copy of itself when the player renames this Tama. */
    override var device: TamaDevice = device
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val worker = Dispatchers.IO.limitedParallelism(1)

    private val _state = MutableStateFlow(PageState(paused = Settings.isPaused(device.id)))
    override val state: StateFlow<PageState> = _state.asStateFlow()

    private val _frame = MutableStateFlow<ScreenFrame?>(null)
    val frame: StateFlow<ScreenFrame?> = _frame.asStateFlow()

    @Volatile private var engine: NativeEngine? = null
    private var liveStartCaughtUpTo = 0L
    /** How far ahead of real time (ms) an earlier fast-forward had left the toy when this run started:
     *  still to be taken off its next time away. At most an hour, in case the phone's clock was set back. */
    private var liveStartLead = 0L
    /** Meets/On: the saved moment this run went on from without a gap, 0 if it didn't ([NextCallAlerts]). */
    private var liveStartSavedAt = 0L
    @Volatile private var startJob: Job? = null
    @Volatile private var cancelStart = false
    /** Its files are going ([removeData]): it never starts again. */
    @Volatile private var removed = false
    private var lastWidgetFrame = 0L
    private val decoder = FrameDecoder(device)
    private val raw = ByteArray(FrameDecoder.frameBytes(device) + 16)

    private val root get() = Paths.root.absolutePath

    /** Which copy of its core it runs on ([NativeEngine.useCopy]), from its next start on. */
    @Volatile var coreCopy = 0
    /** See [NativeEngine.setQuiet]. */
    @Volatile var quiet = false
        set(on) { field = on; engine?.setQuiet(on) }

    private fun newEngine() = NativeEngine(device.family, device.id, root).also { it.useCopy(coreCopy) }

    /** The page came on screen. */
    override fun appear() {
        wantLive = true
        // Opened: a call it made while away has been answered (not for a widget tap's silent start).
        if (PetCalls.isHeard(device) && Gallery.isForeground) PetCalls.set(device.id, false)
        if (engine != null) return
        val job = startJob
        if (job?.isActive == true) {
            // A start that is still going will finish by itself. One that was
            // called off (the page left mid catch-up) is about to quit: wait
            // for it, then start afresh, or the Tama would stay blank.
            if (!cancelStart) return
            scope.launch {
                job.join()
                if (wantLive && engine == null && startJob === job && !_state.value.paused) start()
            }
            return
        }
        if (_state.value.paused) showSavedScreen() else start()
    }

    /** True while this page should be running (on screen, app in front). */
    @Volatile private var wantLive = false

    /** The page left the screen (or the app went to the background). */
    override fun disappear() {
        wantLive = false
        cancelStart = true
        _state.update { it.copy(loading = false, catchUpPercent = null, fastForward = false) }
        scope.launch(worker) {
            stopAndSave()
            // Saved: the player's other devices get this copy.
            Sync.petStopped(device)
        }
    }

    override fun togglePause() {
        val paused = !_state.value.paused
        Settings.setPaused(device.id, paused)
        _state.update { it.copy(paused = paused, fastForward = false) }
        val job = startJob
        when {
            // Still catching up: start() finishes that (the time before the pause counts), then stays paused.
            paused -> scope.launch(worker) { stopAndSave() }
            // Unpaused before it was done: it goes on by itself, unless it was just stopping.
            job?.isActive == true -> scope.launch {
                job.join()
                withContext(worker) { } // after the pause's own stop
                if (wantLive && engine == null && startJob === job && !_state.value.paused) start()
            }
            else -> start(skippingPause = true)
        }
    }

    /** "Resume All" in the Devices drawer, for a page that isn't live: unpaused the way togglePause
     *  unpauses (the paused stretch is skipped), without starting its engine, which its page
     *  starts when it's opened. iOS: resumeOffScreen in each PlayViewModel. */
    fun resumeOffScreen() {
        if (!_state.value.paused || engine != null || startJob?.isActive == true) return
        Settings.skipPause(device.id)
        Settings.setPaused(device.id, false)
        _state.update { it.copy(paused = false) }
    }

    fun pixGesture(code: Int) {
        if (device.family == Family.PIX && !_state.value.paused && !_state.value.loading) engine?.pixGesture(code)
    }

    /** See [NativeEngine.pixTouch]. */
    fun pixTouch(x: Float): Int {
        // A lifted finger always gets through, so a pad is never left pressed.
        val e = engine
        if (device.family != Family.PIX || e == null) return -1
        if (x >= 0 && (_state.value.paused || _state.value.loading)) return -1
        FriendScreen.used()
        return e.pixTouch(x)
    }

    fun pixTouchAll() {
        if (device.family == Family.PIX && !_state.value.paused && !_state.value.loading) engine?.pixTouchAll()
    }

    /** See [NativeEngine.pixShutter]. */
    fun pixShutter(down: Boolean) {
        // Letting go always gets through, so the shutter is never left pressed.
        if (device.family == Family.PIX && (!down || (!_state.value.paused && !_state.value.loading))) engine?.pixShutter(down)
    }

    /** The Pix's own camera is on. */
    fun pixCameraActive() = device.family == Family.PIX && engine?.pixCameraActive() == true
    /** What the Pix's camera sees (NV21); null: nothing. Any thread. */
    fun pixCamera(frame: ByteArray?, width: Int, height: Int, rotation: Int, mirror: Boolean) {
        if (device.family == Family.PIX) engine?.pixCamera(frame, width, height, rotation, mirror)
    }

    // The Smart's motion sensor and microphone ([SmartSensors]).
    fun smartMotion(x: Float, y: Float, z: Float) { if (device.family == Family.SMART) engine?.smartMotion(x, y, z) }
    fun smartShake(on: Boolean) { if (device.family == Family.SMART) engine?.smartShake(on) }
    fun smartMicLevel(level: Float) { if (device.family == Family.SMART) engine?.smartMicLevel(level) }

    /** The screen quarter under the finger (1..4; on the Pocket Designer 1..12, 4 by 3), or 0 when it lifts. */
    fun smartTouch(quarter: Int) {
        FriendScreen.used()
        // A lifted finger always gets through, so a pad is never left pressed.
        if ((device.family == Family.SMART || device.isDesigner) && (quarter == 0 || (!_state.value.paused && !_state.value.loading)))
            engine?.smartTouch(quarter)
    }

    fun press(button: Int) { FriendScreen.used(); engine?.button(button, true) }
    fun release(button: Int) { engine?.button(button, false) }

    /** A quick press of one input (the input timing holds it long enough). */
    fun tapKey(button: Int) { engine?.let { it.button(button, true); it.button(button, false) } }

    private val _sensorTaps = MutableStateFlow(0)
    /** Counts taps on the shell's tap sensor (Angel, Morino, Umino), so the page can wobble the screen and buzz for each, like iOS's sensorTaps. */
    val sensorTaps: kotlinx.coroutines.flow.StateFlow<Int> = _sensorTaps

    /** One tap on the shell's tap sensor: from a tap around the screen, a shake of the phone or a controller. */
    fun tapSensor() {
        if (engine == null) return
        tapKey(3)
        _sensorTaps.value += 1
    }

    fun beginFastForward() {
        val e = engine ?: return
        if (_state.value.paused || _state.value.loading) return
        e.setFastForward(true)
        _state.update { it.copy(fastForward = true) }
    }

    fun endFastForward() {
        engine?.setFastForward(false)
        _state.update { it.copy(fastForward = false) }
    }

    fun openMenuIcon(light: Int, count: Int) { engine?.openIcon(light, count) }

    /** Settings that a running core picks up at once. */
    fun applySettings() { engine?.setOptions(speed(), stayAwake()) }

    /** The color models' and Meets/On's clock speed, or the whole-device speed of the rest. */
    private fun speed() = if (device.family.speedStopsAt60) Settings.wholeDeviceSpeed(device) else Settings.speed(device)

    /** Speed is the color models' and Meets/On's setting, stay-awake the color models'; Meets/On always stays awake, like iOS. */
    private fun stayAwake() = if (device.family == Family.T18) true else Settings.stayAwake(device)

    private fun start(discardingGap: Boolean = false, skippingPause: Boolean = false, syncClock: Boolean = false, beforeBoot: (() -> Unit)? = null) {
        if (removed) return
        cancelStart = false
        _state.update { it.copy(loading = true, error = null) }
        val before = startJob
        startJob = scope.launch(worker) {
            before?.join() // one start at a time: a start lets go of the worker while it catches up
            stopAndSave()
            // A catch-up of this family started when the app opened: stop it, keep what it did.
            ForegroundCatchUp.yieldTo(device)
            beforeBoot?.invoke()
            if (discardingGap) Settings.markSyncedNow(device.id) else if (skippingPause) Settings.skipPause(device.id)
            val e = newEngine()
            e.setOptions(speed(), stayAwake())
            if (device.family == Family.SMART) NativeEngine.nSmartSkipFades(Settings.smartSkipFades)
            // Global Clock: the shift the core uses when it sets a clock itself
            // (Meets/On cold boot, V3 setup).
            e.setClockShift(com.fluorescente.tomomix.data.GlobalClock.offsetMs(device) / 1000)
            if (device.family == Family.J2ME) e.setGameLanguage(phoneGameLanguage())
            Figures.pluggedData(device)?.let { e.setFigure(it) }
            SmartCards.insertedData(device)?.let { e.setFigure(it) }
            if (!e.boot()) {
                e.destroy()
                withContext(Dispatchers.Main) {
                    _state.update { it.copy(loading = false, error = tr(R.string.couldn_t_start_this_device_its_firmware)) }
                }
                return@launch
            }
            // Catch up on the time the Tama spent with the app closed.
            val now = System.currentTimeMillis()
            // The Pocket Designer's clock moves on by all of it, in one step.
            var caughtUpTo = Settings.caughtUpTo(device.id)?.takeIf { device.isDesigner }
                ?: CatchUpLimit.start(Settings.caughtUpTo(device.id) ?: now, device, now)
            val catchUpFrom = caughtUpTo
            // Always the whole gap, every model (the Off/1/6/24 h limit
            // setting was removed on both apps, Dec 2026).
            var progressed = false
            val gapSecs = (System.currentTimeMillis() - caughtUpTo) / 1000.0
            while (!cancelStart) {
                val owed = (System.currentTimeMillis() - caughtUpTo) / 1000.0
                if (owed < 0.5) break
                // Short passes, so the percent under "Catching up…" moves
                // (shorter on the Pix, which needs only seconds for days away).
                val advanced = e.catchUp(owed, if (device.family == Family.PIX) 1.0 else 2.0)
                if (advanced <= 0) break
                caughtUpTo += (advanced * 1000).toLong()
                progressed = true
                val percent = CatchUpLimit.percent(catchUpFrom, caughtUpTo)
                withContext(Dispatchers.Main) { if (!cancelStart) _state.update { it.copy(catchUpPercent = percent) } }
            }
            if (progressed && e.save()) {
                Settings.setCaughtUpTo(device.id, caughtUpTo)
                NextCallAlerts.advanced(device.id, catchUpFrom, caughtUpTo)
            }
            if (e.takeCatchUpCall()) Notifier.calling(device)
            if (cancelStart) {
                e.releaseCore(); e.destroy()
                return@launch
            }
            // Paused while it caught up: it goes no further.
            if (_state.value.paused) {
                val n = e.renderNow(raw)
                if (n > 0) _frame.value = decoder.decode(raw, 0)
                e.releaseCore(); e.destroy()
                publishFrame()
                withContext(Dispatchers.Main) { _state.update { it.copy(loading = false, catchUpPercent = null) } }
                return@launch
            }
            // Opened before "Fill Every Heart" got to it: this page does it.
            if (HeartsFill.owes(device.id)) {
                HeartsFill.set(device.id, false)
                pendingPokes += { it.fillHearts() }
                HeartsFillStatus.report(device.id, HeartsFill.Outcome.FILLED)
            }
            while (true) { val p = pendingPokes.poll() ?: break; p(e) }
            // Sync Clock to Now, or a Global Clock sync this Tama still owes
            // (the phone games can't set theirs: nothing owed).
            val clockTime = if (supportsGlobalClock) com.fluorescente.tomomix.data.GlobalClock.clockTime(device, syncClock) else null
            if (clockTime != null) {
                // Its own hours (the phone's time moved by the shift).
                val c = Calendar.getInstance().apply { timeInMillis = clockTime }
                e.setClock(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
                    c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND))
                caughtUpTo = System.currentTimeMillis()
            }
            val stillBehind = System.currentTimeMillis() - caughtUpTo > 1000
            liveStartCaughtUpTo = if (stillBehind && !progressed) System.currentTimeMillis() else caughtUpTo
            liveStartLead = (liveStartCaughtUpTo - System.currentTimeMillis()).coerceIn(0L, 3_600_000L)
            liveStartSavedAt = if (device.family == Family.T18 && Settings.caughtUpTo(device.id) == liveStartCaughtUpTo) liveStartCaughtUpTo else 0L
            e.listener = { events -> onNative(e, events) }
            // A first picture straight away (the live loop only sends changes).
            val n = e.renderNow(raw)
            if (n > 0) _frame.value = decoder.decode(raw, 0)
            attachLink(e)
            if (!e.start()) {
                e.releaseCore(); e.destroy()
                withContext(Dispatchers.Main) { _state.update { it.copy(loading = false, error = tr(R.string.couldn_t_start_this_device_s_emulator)) } }
                return@launch
            }
            engine = e
            e.setQuiet(quiet)
            // The player is looking at it now: a call still lit later is news (CatchUpWorker).
            if (device.family == Family.J2ME) {
                PhoneGameAlerts.set(device.id, false)
                if (Gallery.isForeground) PetCalls.set(device.id, false)
            }
            if (device.family == Family.SMART && e.smartOwedSeconds() > 0) {
                withContext(Dispatchers.Main) { followLiveCatchUp(e, gapSecs) }
            } else {
                withContext(Dispatchers.Main) { _state.update { it.copy(loading = false, catchUpPercent = null) } }
            }
        }
    }

    /** Smart: keeps "Catching up" up, with a percent, while play replays
     *  what the first pass didn't reach (a minute or two for a night), then lets go
     *  (iOS SmartPlayViewModel.followLiveCatchUp). */
    private fun followLiveCatchUp(e: NativeEngine, gapSecs: Double) {
        val total = maxOf(gapSecs, e.smartOwedSeconds().toDouble())
        scope.launch {
            while (engine === e) {
                val left = e.smartOwedSeconds()
                if (left <= 0) break
                val percent = minOf(99, ((total - left) / total * 100).toInt())
                _state.update { it.copy(loading = true, catchUpPercent = percent) }
                kotlinx.coroutines.delay(500)
            }
            if (engine === e) _state.update { it.copy(loading = false, catchUpPercent = null) }
        }
    }

    private fun onNative(e: NativeEngine, events: Int) {
        if (events and NativeEngine.EV_FRAME != 0) {
            val seq = e.copyFrame(raw)
            _frame.value = decoder.decode(raw, seq)
            val now = System.currentTimeMillis()
            if (now - lastWidgetFrame > 60_000) {
                lastWidgetFrame = now
                scope.launch(Dispatchers.IO) { publishFrame() }
            }
        }
        if (events and NativeEngine.EV_CALL != 0) Notifier.calling(device)
        if (events and NativeEngine.EV_SAVED != 0) markCaughtUp(e.savedSeconds())
        if (events and NativeEngine.EV_TAP_MISSED != 0) postMessage(tr(R.string.random_tap_missed))
        if (events and NativeEngine.EV_TAP_NONE_LEFT != 0) postMessage(tr(R.string.random_tap_none_left))
    }

    /** A save holding this much live play ([NativeEngine.liveSeconds]) is on disk. */
    private fun markCaughtUp(lived: DoubleArray) {
        val (live, ffExtra) = lived
        val now = System.currentTimeMillis()
        Settings.setCaughtUpTo(device.id, minOf(liveStartCaughtUpTo + (live * 1000).toLong(), now + (ffExtra * 1000).toLong() + liveStartLead))
    }

    /**
     * Calls off a start that is catching up and waits until it has saved. It lets go of the worker
     * between its passes, so without this its save could come after its files were replaced or
     * deleted. Worker only, right before [stopAndSave], and never from the start itself.
     */
    private suspend fun endStart() {
        while (true) {
            val job = startJob?.takeIf { it.isActive } ?: return
            cancelStart = true
            job.join()
        }
    }

    /** Stops the live core and writes everything to disk. Worker only. */
    private fun stopAndSave() {
        val e = engine ?: return
        engine = null
        e.stop()
        if (device.family == Family.T18) e.webStop()
        val lived = e.liveSeconds()
        if (e.save()) {
            markCaughtUp(lived)
            if (liveStartSavedAt > 0 && !e.t18Touched())
                Settings.caughtUpTo(device.id)?.let { NextCallAlerts.visited(device.id, liveStartSavedAt, it) }
        }
        if (device.family == Family.T18) PetCalls.set(device.id, e.t18Attention())
        e.releaseCore()
        e.destroy()
        publishFrame()
        Backups.make(device.id, SaveBackup.Reason.AUTOMATIC)
    }

    /** Phone games: the first of the phone's languages the game's menu has
     *  (English, Español, Français, Deutsch, Italiano). */
    private fun phoneGameLanguage(): Int {
        val order = listOf("en", "es", "fr", "de", "it")
        val locales = android.content.res.Resources.getSystem().configuration.locales
        for (i in 0 until locales.size()) order.indexOf(locales[i].language).let { if (it >= 0) return it }
        return 0
    }

    /** A paused Tama shows the picture its save holds. */
    private fun showSavedScreen() {
        if (_frame.value != null) return
        if (device.family == Family.J2ME) {
            // A phone game only draws while running: show its last picture.
            scope.launch(worker) {
                val bmp = android.graphics.BitmapFactory.decodeFile(Paths.frame(device.id).path) ?: return@launch
                if (!PhoneLayout.known(bmp.width, bmp.height)) return@launch
                val crop = PhoneLayout.of(bmp.width, bmp.height).deviceShowing { x, y -> bmp.getPixel(x, y) }
                _frame.value = ScreenFrame(bmp.copy(Bitmap.Config.ARGB_8888, false), IntArray(0), 0, true, 0, 0, crop)
            }
            return
        }
        scope.launch(worker) {
            val e = newEngine()
            if (e.boot()) {
                if (device.family == Family.MIX) e.mixDrawForPeek() // not a black screen
                if (e.renderNow(raw) > 0) _frame.value = decoder.decode(raw, 0)
                e.releaseCore()
            }
            e.destroy()
        }
    }

    override fun currentFrameBitmap(): Bitmap? = _frame.value?.bitmap

    /** Saves the screen for the widget and the backup list. */
    private fun publishFrame() {
        val f = _frame.value ?: return
        SavedFrames.save(device, f)
    }

    /** Runs [body] with the engine stopped and saved, then starts it again. */
    private fun withStopped(discardingGap: Boolean = false, body: () -> Unit) {
        val wasRunning = engine != null || startJob?.isActive == true
        cancelStart = true
        scope.launch(worker) {
            endStart()
            stopAndSave()
            runCatching(body).onFailure { err ->
                withContext(Dispatchers.Main) { _state.update { it.copy(message = err.message ?: tr(R.string.something_went_wrong)) } }
            }
            withContext(Dispatchers.Main) {
                if (!wantLive) {
                    // The page left meanwhile: it starts when it's back.
                    if (discardingGap) Settings.markSyncedNow(device.id)
                } else if (wasRunning || !_state.value.paused) {
                    if (_state.value.paused) { Settings.setPaused(device.id, false); _state.update { it.copy(paused = false) } }
                    start(discardingGap)
                }
            }
        }
    }

    override fun backupNow() = withStopped {
        Backups.make(device.id, SaveBackup.Reason.MANUAL)
        postMessage(tr(R.string.backup_saved))
    }

    override fun restore(backup: SaveBackup) = withStopped { Backups.restore(device.id, backup) }

    /** Battery out and in: drops the CPU snapshot, keeps the game's own save. */
    fun restartTama() = withStopped(discardingGap = true) {
        Backups.make(device.id, SaveBackup.Reason.BEFORE_RESTART)
        listOf(".state", ".lock", ".v1state", ".t7state", ".t18state", ".v3state", ".mixstate", ".smartstate", ".pixstate").forEach {
            File(Paths.saves, device.id + it).delete()
        }
    }

    /** Runs [body] (export or import) with the save flushed to disk. */
    fun withSaveFiles(body: () -> Unit) = withStopped { body() }

    /** Every model whose clock the app can set (not the phone games). */
    val supportsGlobalClock: Boolean get() = when (device.family) {
        Family.CTAMA -> device.keepsClock
        Family.V1, Family.T7, Family.T18, Family.V3, Family.MIX, Family.SMART, Family.PIX -> true
        else -> false
    }

    fun syncClockToNow() {
        if (_state.value.paused) return
        cancelStart = true
        scope.launch(worker) {
            endStart()
            stopAndSave()
            withContext(Dispatchers.Main) {
                if (wantLive) start(discardingGap = true, syncClock = true)
                else com.fluorescente.tomomix.data.GlobalClock.requestSync(device) // the page left: when it's back
            }
        }
    }

    /** Changes made to the core between its boot and its first frame. */
    private val pendingPokes = java.util.concurrent.ConcurrentLinkedQueue<(NativeEngine) -> Unit>()

    /**
     * Applies [poke] to the core: the colour core is only safe to poke while
     * stopped (a raw RAM write), so it restarts around it; the others take
     * it between two frames.
     */
    private fun poke(poke: (NativeEngine) -> Unit) {
        val e = engine
        if (e != null && device.family != Family.CTAMA) { poke(e); return }
        pendingPokes += poke
        if (e != null) withStopped { }
    }

    fun setPoints(value: Int) = poke { it.setPoints(value) }
    fun fillHearts() = poke { it.fillHearts() }
    override fun petStats() = engine?.petStats() ?: PetStats.UNREADABLE
    /** ⋯ "Random Tap": what the toy does when it touches something, with no friend around. */
    fun randomTap() { engine?.randomTap() }
    fun setName(bytes: ByteArray, kind: Int = 0) {
        if (device.family == Family.V3 && kind == 0) waitingOwnerName = bytes
        poke { it.setName(bytes, kind) }
    }

    // --- Passwords (Connection V3) ---

    /** The user name last set, until the running toy has it: a password is made for that name. */
    @Volatile private var waitingOwnerName: ByteArray? = null
    /** Settings → Passwords: the toy goes to its Password menu and types it, unless it's connected. */
    fun typePassword(digits: String) = poke { it.typePassword(digits) }
    /** The game's own save, from the running toy or its file. Null before the first start. */
    fun v3Eeprom(): ByteArray? {
        val live = engine?.v3Eeprom()
        val bytes = live ?: File(Paths.saves, device.id + ".v3eeprom").takeIf { it.exists() }?.readBytes() ?: return null
        val name = waitingOwnerName
        if (name != null && name.size == 5 && bytes.size >= 0x3F5) {
            if (live != null && name.indices.all { live[0x3F0 + it] == name[it] }) waitingOwnerName = null
            else name.copyInto(bytes, 0x3F0)
        }
        return bytes
    }

    // --- Gotchi Figures (Tama-Go) ---

    /** Plugs a figure in (null unplugs). A running Tama sees it right away. */
    fun plugFigure(figure: TamaFigure?) {
        if (figure?.id == Figures.pluggedId(device.id)) return
        Figures.setPluggedId(device.id, figure?.id)
        val bytes = figure?.file?.takeIf { it.exists() }?.readBytes()
        engine?.setFigure(bytes)
        _state.update { it.copy() }
    }

    // --- TamaSma Cards (Smart) ---

    /** Puts a card in the slot (null takes it out). A running Smart sees it right away. */
    fun insertCard(card: SmartCard?) {
        SmartCards.setInsertedId(device.id, card?.id)
        poke { it.setFigure(SmartCards.insertedData(device)) }
    }

    // --- Marriage (Meets/On, MyMeets parts; port of the iOS T18PlayViewModel marriage) ---

    /** Where a marriage stands: [state] is the core's IOS_T18_MM_* value (1 wait visit .. 7 done, 8 failed). */
    data class Marriage(val state: Int, val progress: Int = 0, val bringHomeOnly: Boolean = false)
    private val _marriage = MutableStateFlow<Marriage?>(null)
    val marriage: StateFlow<Marriage?> = _marriage.asStateFlow()
    private var lastMarriage: IntArray? = null   // ids, pals, sex, english, dna
    private var marriagePoll: kotlinx.coroutines.Job? = null

    val canMarry: Boolean get() = engine != null && !_state.value.paused
    /** Mixing Meets (MixingMeets.kt) may talk to this Tama: a Meets/On, running. */
    val webBleReady: Boolean get() = device.family == Family.T18 && engine != null && !_state.value.paused
    /** The game's growth stage (4 = adult), or null if it isn't running. */
    fun tamaStage(): Int? = engine?.mmStatus()?.get(3)

    /** from: 0 visit first, 1 the Tama is already away (marry it), 2 just bring it home. */
    fun beginMarriage(ids: List<Int>, pals: List<Int>, sex: Int, english: Boolean, dna: Int, from: Int = 0): Boolean {
        val e = engine ?: return false
        if (!e.mmBegin(ids.toIntArray(), pals.toIntArray(), sex, english, dna, from, kotlin.random.Random.nextInt())) return false
        lastMarriage = (ids + pals + listOf(sex, if (english) 1 else 0, dna)).toIntArray()
        _marriage.value = Marriage(state = if (from == 0) 1 else 4, bringHomeOnly = from == 2)
        marriagePoll?.cancel()
        marriagePoll = scope.launch {
            while (_marriage.value != null) {
                kotlinx.coroutines.delay(250)
                val st = engine?.mmStatus() ?: break
                val cur = _marriage.value ?: break
                if (st[0] in 1..8 && (st[0] != cur.state || st[1] / 5 != cur.progress / 5)) _marriage.value = cur.copy(state = st[0], progress = st[1])
                if (st[0] == 7 || st[0] == 8) break
            }
        }
        return true
    }

    fun retryMarriage(bringHomeOnly: Boolean) {
        val m = lastMarriage ?: run { _marriage.value = null; return }
        beginMarriage(m.slice(0..3), m.slice(4..7), m[8], m[9] == 1, m[10], if (bringHomeOnly) 2 else 1)
    }

    fun cancelMarriage() { engine?.mmCancel(); marriagePoll?.cancel(); _marriage.value = null }
    fun dismissMarriage() { marriagePoll?.cancel(); _marriage.value = null }

    // --- Downloads (colour Tamas) ---

    val supportsDownloads: Boolean get() =
        device.family == Family.T18 || (device.family == Family.CTAMA && Downloads.supported(device.modelID))

    /**
     * Runs [body] on this Tama's saved core, booted off-screen with the live
     * one stopped and saved first; saves it again if [body] says it changed
     * something, then lets the Tama carry on. [done] gets the result on the
     * main thread.
     */
    private fun <T> withCore(body: (NativeEngine) -> Pair<T, Boolean>, fallback: T, done: (T) -> Unit) = withStopped {
        val e = newEngine()
        var result = fallback
        try {
            if (e.boot()) {
                val (r, changed) = body(e)
                result = r
                if (changed) e.save()
                e.releaseCore()
            }
        } finally { e.destroy() }
        scope.launch(Dispatchers.Main) { done(result) }
    }

    fun downloads(done: (List<Downloads.Category>) -> Unit) =
        withCore({ Downloads.parseList(it.dlcList()) to false }, emptyList(), done)

    fun installDownloads(files: List<File>, done: (List<Downloads.Result>) -> Unit) = withCore({ e ->
        Backups.make(device.id, SaveBackup.Reason.BEFORE_DOWNLOADS)
        // Meets/On item packs come as .zip: each file in it is tried on its own.
        val picked = if (device.family == Family.T18) files.flatMap { Downloads.unzipIfZip(it) } else files
        val results = picked.map { Downloads.parseResult(it.name, e.dlcInstall(it.path)) }
        results to results.any { it.failure == null }
    }, emptyList(), done)

    fun removeDownload(kind: Int, slot: Int, done: (Boolean) -> Unit) = withCore({ e ->
        Backups.make(device.id, SaveBackup.Reason.BEFORE_DOWNLOADS)
        val ok = e.dlcFree(kind, slot)
        ok to ok
    }, false, done)

    /** A line for the page's snackbar. */
    fun postMessage(text: String) = scope.launch(Dispatchers.Main) {
        _state.update { it.copy(message = text) }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    /**
     * Its firmware is about to be replaced: stop the engine and save it one last
     * time, and only then return, so nothing writes the old game back over the
     * new files afterwards.
     */
    override suspend fun stopForSync() {
        stopForReplace()
        ForegroundCatchUp.yieldTo(device) // or it may be catching up behind the Devices drawer
    }
    override suspend fun flushForSync() { stopForReplace(); appear() }
    override fun renamed(device: TamaDevice) { this.device = device }

    suspend fun stopForReplace() {
        wantLive = false
        cancelStart = true
        withContext(worker) { endStart(); stopAndSave() }
    }

    /** Deletes this Tama's files entirely. */
    fun removeData() {
        removed = true
        wantLive = false
        cancelStart = true
        scope.launch(worker) {
            endStart() // or its save would bring this pet back when the ROM is added again
            engine?.let { it.stop(); it.releaseCore(); it.destroy() }
            engine = null
            Paths.rom(device.id).delete()
            Paths.saveFiles(device.id).forEach { it.delete() }
            Paths.frame(device.id).delete()
            Backups.deleteAll(device.id)
            Settings.clearDevice(device.id)
            SmartCards.setInsertedId(device.id, null)
            PetCalls.set(device.id, false)
        }
    }

    // ---- Connect Nearby ----

    /** The connection's port, kept while the engine comes and goes. */
    @Volatile private var linkPort: LinkPort? = null

    /** Plugs this Tama into a connection's port, or unplugs it (null). No port with a name: waiting for the friend
     *  to return, or their toy can't connect with this one. No name: not the connected Tama any more. */
    fun setLink(port: LinkPort?, peerName: String?) {
        linkPort = port
        // On the worker, as everything that touches the engine. A start under
        // way there attaches the newest port itself.
        scope.launch(worker) { engine?.let { attachLink(it) } }
        _state.update { it.copy(linkPeer = peerName) }
    }

    private fun attachLink(e: NativeEngine) {
        val port = linkPort
        e.linkSender = if (port == null) null else { from, bytes -> port.send(from, bytes) }
        if (port != null) port.attach(e) else e.linkAttach(0)
    }

    fun isRunning() = engine != null

    /** The Devices drawer opened over this running page: its card shows the screen as it is now. */
    fun refreshCard() {
        scope.launch(worker) {
            val e = engine ?: return@launch
            publishFrame()
            if (device.family == Family.T18) PetCalls.set(device.id, e.t18Attention())
        }
    }

    /** Whether this page may stop for a moment so a pet sharing its core can catch up
     *  ([Gallery.refreshDevices]): not a phone game (it would start over from its intro),
     *  a connection or a marriage under way. */
    val canStepAside: Boolean get() = engine != null && device.family != Family.J2ME && device.family != Family.CTAMA &&
        !_state.value.paused && !_state.value.loading && _state.value.linkPeer == null && _marriage.value == null

    /** Starting up or catching up: using its core, though not running yet. */
    val isStarting: Boolean get() = startJob?.isActive == true

    /** The widget's refresh while this page is on screen: save the picture now. */
    fun publishFrameNow() { scope.launch(Dispatchers.IO) { publishFrame() } }

    /**
     * A, B or C on the home-screen widget while the app is closed: starts
     * this Tama unseen (catching up first), presses, lets it play about a
     * second, then saves and stops it; stopping saves the picture the
     * widget shows. Nothing keeps running afterwards. Main thread.
     */
    suspend fun widgetPress(button: Int) {
        if (_state.value.paused) return
        appear()
        // Catching up on time away comes first; give it a few seconds.
        for (i in 0 until 80) {
            if (engine != null || _state.value.error != null) break
            kotlinx.coroutines.delay(100)
        }
        if (engine != null) {
            if (button >= 0) {
                press(button)
                kotlinx.coroutines.delay(150)
                release(button)
                kotlinx.coroutines.delay(900)
            } else {
                kotlinx.coroutines.delay(300) // refresh: just a fresh frame
            }
        }
        wantLive = false
        cancelStart = true
        _state.update { it.copy(loading = false, catchUpPercent = null, fastForward = false) }
        withContext(worker) { stopAndSave() }
        // The press may have changed when it calls next.
        if (!Gallery.isForeground) NextCallAlerts.appLeft(com.fluorescente.tomomix.TomomixApp.instance)
    }
    internal fun engineForLink(): NativeEngine? = engine

    fun audioSampleRate(): Int = engine?.sampleRate() ?: 48000
    fun setRecording(on: Boolean) { engine?.setRecording(on) }
    fun takeAudio(out: ShortArray): Int = engine?.takeAudio(out) ?: 0

    fun dispose() { scope.launch(worker) { stopAndSave() } }

    @Suppress("unused") private val keepActive get() = scope.isActive
}
