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
    val linkPeer: String? = null,
    /** [linkPeer] dropped out: waiting for it to return. */
    val linkLost: Boolean = false,
    val message: String? = null,
)

/** What the gallery needs from any page, emulated or Tomomix. */
interface PageController {
    val device: TamaDevice
    val state: StateFlow<PageState>
    fun appear()
    fun disappear()
    fun togglePause()
    fun backupNow()
    fun restore(backup: SaveBackup)
    fun currentFrameBitmap(): Bitmap?
    /** Sync puts another device's copy in place: stop for good, saving this copy first. */
    suspend fun stopForSync() {}
    /** Saves the running pet without leaving it, for a first upload. */
    suspend fun flushForSync() {}
    /** The player renamed this Tama. */
    fun renamed(device: TamaDevice) {}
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

    private var engine: NativeEngine? = null
    private var liveStartCaughtUpTo = 0L
    /** How far ahead of real time (ms) an earlier fast-forward had left the toy when this run started:
     *  still to be taken off its next time away. At most an hour, in case the phone's clock was set back. */
    private var liveStartLead = 0L
    /** Meets/On: the saved moment this run went on from without a gap, 0 if it didn't ([NextCallAlerts]). */
    private var liveStartSavedAt = 0L
    private var startJob: Job? = null
    @Volatile private var cancelStart = false
    private var lastWidgetFrame = 0L
    private val decoder = FrameDecoder(device.family, uratama = device.modelID == "uratama")
    private val raw = ByteArray(FrameDecoder.frameBytes(device.family) + 16)

    private val root get() = Paths.root.absolutePath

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
        if (device.family == Family.PIX && engine != null && !_state.value.paused && !_state.value.loading)
            NativeEngine.nPixGesture(code)
    }

    /** See [NativeEngine.nPixTouch]. */
    fun pixTouch(x: Float): Int {
        // A lifted finger always gets through, so a pad is never left pressed.
        if (device.family != Family.PIX || engine == null) return -1
        if (x >= 0 && (_state.value.paused || _state.value.loading)) return -1
        FriendScreen.used()
        return NativeEngine.nPixTouch(x)
    }

    fun pixTouchAll() {
        if (device.family == Family.PIX && engine != null && !_state.value.paused && !_state.value.loading)
            NativeEngine.nPixTouchAll()
    }

    /** See [NativeEngine.nPixShutter]. */
    fun pixShutter(down: Boolean) {
        // Letting go always gets through, so the shutter is never left pressed.
        if (device.family == Family.PIX && engine != null && (!down || (!_state.value.paused && !_state.value.loading)))
            NativeEngine.nPixShutter(down)
    }

    /** The screen quarter under the finger (1..4), or 0 when it lifts. */
    fun smartTouch(quarter: Int) {
        FriendScreen.used()
        // A lifted finger always gets through, so a pad is never left pressed.
        if (device.family == Family.SMART && (quarter == 0 || (!_state.value.paused && !_state.value.loading)))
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
        cancelStart = false
        _state.update { it.copy(loading = true, error = null) }
        startJob = scope.launch(worker) {
            stopAndSave()
            // A catch-up of this family started when the app opened: stop it, keep what it did.
            ForegroundCatchUp.yieldTo(device)
            beforeBoot?.invoke()
            if (discardingGap) Settings.markSyncedNow(device.id) else if (skippingPause) Settings.skipPause(device.id)
            val e = NativeEngine(device.family, device.id, root)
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
            var caughtUpTo = CatchUpLimit.start(Settings.caughtUpTo(device.id) ?: now, device, now)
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
            // The player is looking at it now: a call still lit later is news (CatchUpWorker).
            if (device.family == Family.J2ME) {
                PhoneGameAlerts.set(device.id, false)
                if (Gallery.isForeground) PetCalls.set(device.id, false)
            }
            if (device.family == Family.SMART && NativeEngine.nSmartOwedSeconds() > 0) {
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
        val total = maxOf(gapSecs, NativeEngine.nSmartOwedSeconds().toDouble())
        scope.launch {
            while (engine === e) {
                val left = NativeEngine.nSmartOwedSeconds()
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

    /** Stops the live core and writes everything to disk. Worker only. */
    private fun stopAndSave() {
        val e = engine ?: return
        engine = null
        e.stop()
        if (device.family == Family.T18) NativeEngine.nWebStop()
        val lived = e.liveSeconds()
        if (e.save()) {
            markCaughtUp(lived)
            if (liveStartSavedAt > 0 && !NativeEngine.nT18Touched())
                Settings.caughtUpTo(device.id)?.let { NextCallAlerts.visited(device.id, liveStartSavedAt, it) }
        }
        if (device.family == Family.T18) PetCalls.set(device.id, NativeEngine.nT18Attention())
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
            val e = NativeEngine(device.family, device.id, root)
            if (e.boot()) {
                if (device.family == Family.MIX) NativeEngine.nMixDrawForPeek() // not a black screen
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
            stopAndSave()
            runCatching(body).onFailure { err ->
                withContext(Dispatchers.Main) { _state.update { it.copy(message = err.message ?: tr(R.string.something_went_wrong)) } }
            }
            withContext(Dispatchers.Main) {
                if (wasRunning || !_state.value.paused) {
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
        Family.CTAMA, Family.V1, Family.T7, Family.T18, Family.V3, Family.MIX, Family.SMART, Family.PIX -> true
        else -> false
    }

    fun syncClockToNow() {
        if (_state.value.paused) return
        cancelStart = true
        scope.launch(worker) {
            stopAndSave()
            withContext(Dispatchers.Main) { start(discardingGap = true, syncClock = true) }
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
    /** ⋯ "Random Tap": what the toy does when it touches something, with no friend around. */
    fun randomTap() { engine?.randomTap() }
    fun setName(bytes: ByteArray, kind: Int = 0) = poke { it.setName(bytes, kind) }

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
        val e = NativeEngine(device.family, device.id, root)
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
    override suspend fun stopForSync() = stopForReplace()
    override suspend fun flushForSync() { stopForReplace(); appear() }
    override fun renamed(device: TamaDevice) { this.device = device }

    suspend fun stopForReplace() {
        wantLive = false
        cancelStart = true
        withContext(worker) { stopAndSave() }
    }

    /** Deletes this Tama's files entirely. */
    fun removeData() {
        cancelStart = true
        scope.launch(worker) {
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

    /** Wires this Tama to another phone ([send] = null unplugs it).
     *  [turns]: both apps agreed to take turns (OnlineLink hello, iOS LinkPort.takesTurns).
     *  [quick]: to connect the quick way (OnlineLink hello, iOS LinkPort.isQuick).
     *  [say]: carries what [FriendScreen] has to tell the other phone. */
    fun setLink(send: ((ByteArray) -> Unit)?, peerName: String?, turns: Boolean = false, quick: Boolean = false,
                say: ((ByteArray) -> Unit)? = null) {
        val port = send?.let { LinkPort(NearbyLink.window(device.modelID, turns, quick), it) }
        swapLink(port, if (send == null) null else peerName, lost = false)
        if (port != null && say != null) FriendScreen.start(this, port, say)
    }

    /** The other phone dropped out and may return: unplugged meanwhile, its name stays. */
    fun linkLost(peerName: String) = swapLink(null, peerName, lost = true)

    private fun swapLink(port: LinkPort?, peerName: String?, lost: Boolean) {
        val old = linkPort
        linkPort = port
        old?.close()
        if (port == null) FriendScreen.stop(this, lost)
        // On the worker, as everything that touches the engine. A start under
        // way there attaches the newest port itself.
        scope.launch(worker) { engine?.let { attachLink(it) } }
        scope.launch(Dispatchers.Main) { _state.update { it.copy(linkPeer = peerName, linkLost = lost) } }
    }

    private fun attachLink(e: NativeEngine) {
        val port = linkPort
        e.linkSender = if (port == null) null else { bytes -> port.send(bytes) }
        if (port != null) port.attach(e) else e.linkAttach(0)
    }

    fun linkReceive(bytes: ByteArray) { linkPort?.receive(bytes) }

    fun isRunning() = engine != null

    /** The Devices drawer opened over this running page: its card shows the screen as it is now. */
    fun refreshCard() {
        scope.launch(worker) {
            if (engine == null) return@launch
            publishFrame()
            if (device.family == Family.T18) PetCalls.set(device.id, NativeEngine.nT18Attention())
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
