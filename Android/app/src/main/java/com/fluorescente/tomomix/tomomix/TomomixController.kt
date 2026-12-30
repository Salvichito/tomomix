package com.fluorescente.tomomix.tomomix

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import com.fluorescente.tomomix.core.A11y
import android.graphics.Bitmap
import com.fluorescente.tomomix.core.Catalog
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.core.PageState
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.core.capitalizedName
import com.fluorescente.tomomix.data.Backups
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.widget.WidgetLights
import com.fluorescente.tomomix.data.SaveBackup
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomoBeeper.Sound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import java.io.FileOutputStream
import kotlin.random.Random

/** A short animation the pet plays (iOS TomoMoment). Times in epoch ms. */
data class TomoMoment(val kind: Kind, val start: Long = System.currentTimeMillis()) {
    sealed class Kind {
        data class Eat(val snack: Boolean, val bites: Int) : Kind()
        data object Refuse : Kind()
        data object Happy : Kind()
        data object Sad : Kind()
        data class Medicine(val cured: Boolean) : Kind()
        /** The sweep, carrying off these piles (see TomoBrain.piles). */
        data class Clean(val piles: List<Int>) : Kind()
        /** A new poop shooting out and landing on this spot. */
        data class Poop(val spot: Int) : Kind()
        data object Scold : Kind()
        data class Evolve(val from: TomoCharacter, val to: TomoCharacter) : Kind()
        data object BirthIntro : Kind()
        data object Confused : Kind()
        data object Burst : Kind()
        data class Depart(val c: TomoCharacter) : Kind()
        data object Poke : Kind()
        /** Tapped while misbehaving: an angry head shake, then a hop one step
         *  away from the finger (grumpy steps, see TomomixController.grumpyStep). */
        data class Huff(val from: Int, val to: Int) : Kind()
    }

    val duration: Double
        get() = when (kind) {
            is Kind.Eat -> 0.4 + 0.5 * kind.bites
            Kind.Refuse -> 1.0
            Kind.Happy, Kind.Sad, is Kind.Clean, Kind.Burst -> 1.5
            Kind.Scold -> 2.3
            Kind.Confused -> 2.0
            is Kind.Medicine -> TomoFrogTiming.duration
            is Kind.Poop -> 1.4
            Kind.Poke -> 0.9
            is Kind.Huff -> 0.8
            is Kind.Evolve, is Kind.Depart -> 3.0
            Kind.BirthIntro -> TomoRules.birthIntroSeconds
        }

    fun elapsed(at: Long) = maxOf(0.0, (at - start) / 1000.0)
    fun progress(at: Long) = minOf(1.0, elapsed(at) / duration)
    fun isOver(at: Long) = (at - start) / 1000.0 >= duration
    val isBirthIntro get() = kind == Kind.BirthIntro

    fun whiteout(at: Long): Double {
        val p = progress(at)
        return when (kind) {
            Kind.Burst -> maxOf(0.0, 1 - p / 0.6)
            is Kind.Evolve -> evolveWhite(p)
            else -> 0.0
        }
    }

    companion object {
        fun evolveWhite(p: Double) = if (p < 0.2) 0.0 else if (p < 0.5) (p - 0.2) / 0.3 else maxOf(0.0, 1 - (p - 0.5) / 0.3)
    }
}

object TomoFrogTiming {
    const val duration = 4.2
    const val toot = 1.8
}

/**
 * The built-in pet's page: owns its [TomoBrain] and everything on its
 * screen. Port of the iOS TomomixViewModel.
 */
class TomomixController : PageController {
    override val device: TamaDevice = Catalog.tomomix

    enum class Icon { food, light, game, medicine, clean, status, discipline, attention, star, album;
        companion object { val selectable = listOf(food, light, game, medicine, star, clean, status, discipline, album) }

        /** What a hint calls it. */
        val hintName: String
            get() = when (this) {
                food -> tr(R.string.food); light -> tr(R.string.tomo_icon_light); game -> tr(R.string.play); medicine -> tr(R.string.medicine); clean -> tr(R.string.clean_up)
                status -> tr(R.string.how_it_s_doing); discipline -> tr(R.string.scold); attention -> tr(R.string.needs_you); star -> tr(R.string.new_star); album -> tr(R.string.album)
            }
    }

    sealed class Screen {
        data object Main : Screen()
        data class Food(val choice: Int) : Screen()
        data class Lights(val choice: Int) : Screen()
        data object Status : Screen()
        data class Game(val g: GameState) : Screen()
        data class NewStar(val choice: Int) : Screen()
        data class Album(val page: Int) : Screen()
    }

    data class GameState(
        val sequence: List<Boolean>, val round: Int, val step: Step, val lit: Boolean?, val intro: Boolean = false,
        /** A round copied right: it jumps for joy from then (epoch ms), a clear break before the next, longer sequence. */
        val cheerAt: Long? = null,
    ) {
        sealed class Step {
            data class Showing(val index: Int) : Step()
            data class Input(val index: Int) : Step()
            data class Result(val score: Int, val reward: Int) : Step()
        }
    }

    enum class Prompt { playerName, petName }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // Rapid widget presses must write each scene and its indicators in order.
    private val widgetWriter = Dispatchers.IO.limitedParallelism(1)
    private val _state = MutableStateFlow(PageState())
    override val state: StateFlow<PageState> = _state.asStateFlow()

    /** Bumps whenever anything on screen may have changed. */
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()
    private fun changed() { _version.value++ }

    var brain: TomoBrain; private set
    var screen: Screen = Screen.Main; private set
    var cursor: Icon? = null; private set
    var caption: String? = null; private set
    var moment: TomoMoment? = null; private set
    /** Misbehaving: how many steps from the middle it has hopped away from
     *  taps (-4…4). Back to the middle when it behaves again. */
    var grumpyStep = 0; private set
    var muted = false; private set
    var paused = false; private set
    var waitingForStar = false; private set
    /** Its poop lands where it is, so the brain is told whenever this changes. */
    var outdoors = false
        private set(v) { field = v; brain.setOutdoors(v) }
    /** Poop piles flung off by a tap, still flying (the scene draws them). */
    var flings: List<PoopFling> = emptyList(); private set
    data class PoopFling(val spot: Int, val big: Boolean, val start: Long, val outdoors: Boolean)
    var caughtStar: Pair<Double, Double>? = null; private set
    var caughtAt: Long? = null; private set
    var petName: String? = null; private set
    var parting: TomoCharacter? = null; private set
    var skyPanAt: Long? = null; private set
    var albumEntries: List<TomomixAlbum.Entry> = emptyList(); private set
    /** Forms still to collect, shown as silhouettes in the album. */
    var albumMissing: List<TomoCharacter> = emptyList(); private set
    /** The album's first tomomix is the one alive now, a grown-up never had before. */
    var albumShowsAlive = false; private set
    var prompt: Prompt? = null; private set
    var endingHintUntil: Long? = null; private set
    var frozenAt: Long? = null; private set
    var isRunning = false; private set

    private var evolutionShown: Long? = null
    private var timeOffset = 0L
    private var pausedAt: Long? = null
    private var captionUntil: Long? = null
    private var lastSave = System.currentTimeMillis()
    private var lastWidgetFrame = 0L
    /** A widget tap being handled while stopped: input counts, nothing plays (iOS: same). */
    private var handlingWidgetAction = false
    private var loop: Job? = null
    private var gameTask: Job? = null
    private var foodChoiceAfterMoment: Int? = null
    private var momentEndTask: Job? = null
    private val held = mutableSetOf<Int>()
    private var happyAfterMoment = false
    private var lastInput = System.currentTimeMillis()
    val beeper = TomoBeeper()

    /** Set by the screen: renders the scene to a bitmap (widget, backups, screenshots). */
    var snapshot: ((Int) -> Bitmap?)? = null

    companion object {
        fun sideName(right: Boolean) = if (right) tr(R.string.a11y_right) else tr(R.string.a11y_left)
        const val skyPanSeconds = 2.8
        const val POOP_TIP = "tomomix.tip.poop"
        const val MEAL_TIP = "tomomix.tip.meal"
        const val SNACK_TIP = "tomomix.tip.snack"
        const val CONTROLS_TIP = "tomomix.tip.controls"
        const val OUTDOORS_TIP = "tomomix.tip.outdoors"
        const val OTHER_POOP_TIP = "tomomix.tip.otherPoop"
        /** How long the jump for joy between Follow Me rounds lasts. */
        const val CHEER_SECONDS = 1.0
        const val ICON_TIP = "tomomix.tip.icons"
        const val SCOLD_TIP = "tomomix.tip.scold"
        const val WELCOME_TIP = "tomomix.tip.welcome"
        const val welcomePages = 3
        /** Seconds without input before the needed icon starts blinking. */
        const val stuckAfter = 20.0
        const val idleClose = 10.0
        const val maxNameLength = 10
        const val widgetFrameInterval = 120_000L
        const val missedEvolutionReplay = 2 * 60 * 60 * 1000L

        var playerName: String?
            get() = com.fluorescente.tomomix.TomomixApp.instance.getSharedPreferences("tomomix", 0).getString("tomomix.playerName", null)
            set(v) { com.fluorescente.tomomix.TomomixApp.instance.getSharedPreferences("tomomix", 0).edit().putString("tomomix.playerName", v).apply() }

        private fun clean(name: String?) = capitalizedName(name ?: "").take(maxNameLength)
    }

    init {
        val save = TomomixStore.load()
        if (save != null) {
            brain = save.brain
            apply(save)
        } else {
            brain = TomoBrain.new(System.currentTimeMillis())
            waitingForStar = true
            outdoors = true
        }
    }

    private fun apply(save: TomomixStore.SaveFile) {
        brain = save.brain
        timeOffset = save.timeOffset
        pausedAt = save.pausedAt
        muted = save.muted
        paused = save.pausedAt != null
        frozenAt = if (save.pausedAt != null) System.currentTimeMillis() else null
        waitingForStar = save.waitingForStar
        petName = save.petName
        outdoors = save.outdoors
        evolutionShown = save.evolutionShown
        parting = if (brain.phase == TomoBrain.Phase.star) save.parting else null
        if (brain.phase == TomoBrain.Phase.departed) archive(TomomixAlbum.Entry.Farewell.ending)
        if (pausedAt == null && timeOffset != 0L) {
            brain.shiftClock(-timeOffset)
            timeOffset = 0
        }
        _state.update { it.copy(paused = paused) }
    }

    val displayName get() = petName?.takeIf { it.isNotEmpty() } ?: "Tomomix"

    val now get() = System.currentTimeMillis()
    val simNow get() = simTime(now)
    fun simTime(at: Long) = pausedAt ?: (at + timeOffset)

    private val isPanning get() = skyPanAt?.let { (now - it) / 1000.0 < skyPanSeconds } ?: false

    // ---- star catching / names ----

    fun catchPassingStar() {
        if (inactive()) return
        if (!waitingForStar || paused || prompt != null || caughtStar != null || isPanning) return
        val t = now / 1000.0
        // TalkBack: no aiming at a moving star; a double-tap catches one.
        if (A11y.on) { catchStar(TomoBirth.shootingStar(t)?.point ?: (0.5 to 0.3)); return }
        for (lag in listOf(0.0, 0.12, 0.24, 0.36)) {
            val passing = TomoBirth.shootingStar(t - lag) ?: continue
            val at = TomoBirth.shootingStar(t)?.point ?: passing.point
            catchStar(at)
            return
        }
    }

    fun catchStar(point: Pair<Double, Double>) {
        if (inactive()) return
        if (!waitingForStar || caughtStar != null || paused || isPanning) return
        caughtStar = point
        caughtAt = now
        beep(Sound.fanfare)
        // Tomomix never asks the player's own name: the star flies straight down.
        launchStar()
        changed()
    }

    fun answerPlayerName(name: String?) {
        if (prompt != Prompt.playerName) return
        playerName = clean(name)
        prompt = null
        launchStar()
        changed()
    }

    fun answerPetName(name: String?) {
        if (prompt != Prompt.petName) return
        petName = clean(name)
        prompt = null
        // A first tomomix, with Hints on: a short welcome on how to care for it.
        if (hints && !tips.getBoolean(WELCOME_TIP, false)) welcomePage = 0
        save(); changed()
    }

    fun renamePet(name: String) { petName = clean(name); save(); changed() }
    fun renamePlayer(name: String) { playerName = clean(name) }
    fun setMuted(v: Boolean) { muted = v; save(); changed() }

    private fun launchStar() {
        waitingForStar = false
        outdoors = true
        val fall = TomoRules.birthIntroSeconds - TomoBirth.fallStart
        brain = TomoBrain.new(simNow + (fall * 1000).toLong())
        starTapAt = null
        moment = TomoMoment(TomoMoment.Kind.BirthIntro, now - (TomoBirth.fallStart * 1000).toLong())
        caption = null
        skyPanAt = null
        if (parting != null) beepAfter(Sound.happy, fall + TomoBirth.partingJoyStart)
        save()
    }

    /** The last tap on the pulsing star: it glows brighter for a moment. */
    var starTapAt: Long? = null; private set

    /**
     * A tap on the fallen star while it pulses: it glows brighter and its
     * countdown loses a second. False when it can't be hurried (still
     * falling, or in its last moments), so the tap does what it usually does.
     */
    fun tapStar(): Boolean {
        if (inactive()) return false
        lastInput = now
        if (brain.phase != TomoBrain.Phase.star || waitingForStar || paused || prompt != null ||
            activeMoment(now) != null || !brain.hurryStar(simNow)) return false
        starTapAt = now
        beep(Sound.click)
        save(); changed()
        return true
    }

    /** The whole seconds left on the pulsing star's countdown (15, 14, … 1), or null when none shows: before it lands and once it bursts. */
    fun starCountdown(at: Long): Int? {
        if (brain.phase != TomoBrain.Phase.star || waitingForStar || activeMoment(at)?.isBirthIntro == true) return null
        return TomoBirth.countdown((brain.birthTime - simTime(at)) / 1000.0)
    }

    /** When the tune, hop and words of a heart from taps are done. */
    private var heartCelebrationUntil = 0L

    /**
     * A tap on the pet itself: a happy hop with hearts, whenever it's awake
     * and not sick. Every TomoRules.petsPerHeart taps fill a heart of
     * happiness, then taps don't count for TomoRules.petHeartCooldownMs.
     * During the cooldown taps leave the heart's tune, hop and words alone
     * until they're done, then only say "No more hearts for now" (no hop,
     * no hearts). Tapping again while it's still hopping counts too.
     * Returns false when the tap should do the usual thing.
     */
    fun tapPet(awayRight: Boolean = true): Boolean {
        if (inactive()) return false
        if (paused || brain.phase != TomoBrain.Phase.alive || !brain.canCare || prompt != null || screen != Screen.Main ||
            brain.asleep || brain.sick) return false
        activeMoment(now)?.let { if (it.kind != TomoMoment.Kind.Poke && it.kind !is TomoMoment.Kind.Huff) return false }
        lastInput = now
        if (brain.misbehaving) {
            // Naughty: it won't come. An angry head shake, then a hop one step
            // away from the finger (back the other way at the edge).
            var to = grumpyStep + if (awayRight) 1 else -1
            if (abs(to) > 4) to = grumpyStep + if (awayRight) -1 else 1
            play(TomoMoment.Kind.Huff(grumpyStep, to))
            grumpyStep = to
            beep(Sound.click)
            return true
        }
        grumpyStep = 0
        if (brain.petCoolingDown) {
            // Let the heart's celebration finish untouched, then just say so.
            if (now < heartCelebrationUntil) return true
            beep(Sound.click)
            say(tr(R.string.no_more_hearts_for_now), 2.0)
            return true
        }
        val heart = brain.pet()
        play(TomoMoment.Kind.Poke)
        if (heart) {
            heartCelebrationUntil = now + 3_000
            beep(Sound.happy)
            val level = brain.happiness
            hint(tr(R.string.x_is_happy, who) + "♥".repeat(level) + "♡".repeat(TomoRules.maxLevel - level), 3.0)
            save()
        } else beep(Sound.click)
        return true
    }

    /**
     * A tap on a poop pile ([spot], see TomoSceneRenderer.poopSpots) in the
     * room on screen: it flies off, one pile at a time. Returns false when
     * the tap should do the usual thing (asleep, or nothing there).
     */
    fun tapPoop(spot: Int): Boolean {
        if (inactive()) return false
        if (paused || brain.phase != TomoBrain.Phase.alive || prompt != null || screen != Screen.Main) return false
        val k = activeMoment(now)?.kind
        if (k is TomoMoment.Kind.Clean || k is TomoMoment.Kind.Poop) return false   // the sweep or a new one landing
        val n = brain.cleanPile(spot, outdoors)
        if (n <= 0) return false
        val t = now
        lastInput = t
        flings = flings.filter { (t - it.start) / 1000.0 <= TomoSceneRenderer.FLING_DURATION } +
            PoopFling(spot, n > 1, t, outdoors)
        beep(Sound.click)
        if (hints) tips.edit().putBoolean(POOP_TIP, true).apply()
        // The last one: it hops for joy, as after the sweep.
        if (brain.poop(outdoors) == 0 && activeMoment(t) == null && !brain.asleep) {
            play(TomoMoment.Kind.Happy)
            beep(Sound.happy)
            hint(tr(R.string.all_clean))
        }
        save()
        changed()
        return true
    }

    val isContent get() = !brain.asleep && !brain.sick && !brain.needsCare && brain.hunger > 1 && brain.happiness > 1

    fun activeMoment(at: Long): TomoMoment? {
        val m = moment ?: return null
        if (m.isOver(at) && foodChoiceAfterMoment == null) return null
        return m
    }

    private fun play(kind: TomoMoment.Kind) {
        moment = TomoMoment(kind)
        caption = null
        captionUntil = null
        momentWords(kind)?.let { A11y.announce(it) }
        changed()
    }

    // ---- lifecycle ----

    /**
     * A widget tap (iOS TomomixViewModel.handleWidgetAction): one step on the
     * main thread, no waiting. A stopped tomomix only needs its clock moved
     * on, the press, then a save and a fresh picture: no loop, sounds or
     * timers start. A live page keeps its own session and just gets the press.
     */
    fun handleWidgetAction(button: Int?) {
        handlingWidgetAction = true
        try {
            if (!isRunning) {
                lastInput = now // Don't time out the menu between widget taps.
                tick()
            }
            if (button != null) { press(button); release(button) }
            if (isRunning) {
                publishFrame()
            } else {
                gameTask?.cancel(); gameTask = null
                if (screen is Screen.Game) screen = Screen.Main
                publishFrame()
                save()
                Backups.make(device.id, SaveBackup.Reason.AUTOMATIC)
                TomomixNotifications.schedule(saveFile())
                changed()
                com.fluorescente.tomomix.core.Sync.petStopped(device)
            }
        } finally {
            handlingWidgetAction = false
        }
    }

    override fun petStats(): Int {
        val b = brain
        if (waitingForStar || b.phase != TomoBrain.Phase.alive) return com.fluorescente.tomomix.core.PetStats.NO_PET
        return com.fluorescente.tomomix.core.PetStats.pack(b.hunger * 100 / TomoRules.maxLevel, b.happiness * 100 / TomoRules.maxLevel, b.careMistakes)
    }

    /** Devices drawer → "Fill Every Heart": caught up first, then drawn, saved and its calls
     *  rescheduled, on screen or not. */
    fun fillHearts(): Boolean {
        if (!isRunning) tick()
        if (waitingForStar || !brain.fillHearts()) return false
        publishFrame()
        save()
        changed()
        if (!isRunning) {
            TomomixNotifications.schedule(saveFile())
            com.fluorescente.tomomix.core.Sync.petStopped(device)
        }
        return true
    }

    /** Input while stopped: start the page on screen if this device may play it (Sync decides;
     *  when the pet is on another device its page says so instead). True: still stopped, so
     *  the input is ignored and nothing changes on this device. */
    private fun inactive(): Boolean {
        if (isRunning || handlingWidgetAction) return false
        android.util.Log.i("TomoSync", "tomomix input while stopped: trying to start it")
        com.fluorescente.tomomix.core.Gallery.ensureLive()
        return !isRunning
    }

    override fun appear() {
        if (loop != null) return
        isRunning = true
        TomomixNotifications.cancel()
        tick()
        loop = scope.launch {
            while (isActive) {
                delay(250)
                tick()
            }
        }
        changed()
    }

    override fun disappear() {
        loop?.cancel(); loop = null
        isRunning = false
        gameTask?.cancel(); gameTask = null
        if (screen is Screen.Game) screen = Screen.Main
        beeper.stop()
        publishFrame()
        save()
        Backups.make(device.id, SaveBackup.Reason.AUTOMATIC)
        TomomixNotifications.schedule(saveFile())
        changed()
        // Saved: the player's other devices get this copy.
        com.fluorescente.tomomix.core.Sync.petStopped(device)
    }

    /** Sync is replacing this tomomix with another device's copy: stop and save, no upload, no calls scheduled. */
    override suspend fun stopForSync() = disappearQuietly()
    override suspend fun flushForSync() = save()

    fun disappearQuietly() {
        loop?.cancel(); loop = null
        isRunning = false
        gameTask?.cancel(); gameTask = null
        beeper.stop()
        save()
    }

    private fun tick() {
        val t = now
        val before = brain.clock
        val events = if (waitingForStar) emptyList() else brain.advance(simNow)
        val lived = (brain.clock - before) / 1000.0
        handle(events, live = lived <= 180)
        moment?.let { if (!paused && it.isOver(t)) endMoment() }
        replayMissedEvolution()
        captionUntil?.let { if (t >= it) { caption = null; captionUntil = null } }
        if (screen is Screen.Game && !brain.canPlay) endGameEarly()
        if (!brain.canCare && screen != Screen.Main) { screen = Screen.Main; cursor = null }
        // (Not with TalkBack: panels stay until the player closes them.)
        if (moment == null && prompt == null && !A11y.on && (t - lastInput) / 1000.0 >= idleClose) {
            when (screen) {
                is Screen.Food, is Screen.Lights, Screen.Status -> { screen = Screen.Main; cursor = null }
                Screen.Main -> if (cursor != null) cursor = null
                else -> {}
            }
        }
        if (outdoors && brain.phase == TomoBrain.Phase.alive && (brain.asleep || !brain.lightsOn)) outdoors = false
        if (brain.phase == TomoBrain.Phase.alive && petName == null && prompt == null && moment == null) prompt = Prompt.petName
        if (events.isNotEmpty() || t - lastSave > 30_000) save()
        // handleWidgetAction publishes once, after applying the input.
        if (!handlingWidgetAction && t - lastWidgetFrame > widgetFrameInterval) publishFrame()
        changed()
    }

    private fun replayMissedEvolution() {
        val at = brain.evolvedAt ?: return
        val from = brain.evolvedFrom ?: return
        if (at == evolutionShown || moment != null || paused || waitingForStar) return
        evolutionShown = at
        if (brain.phase != TomoBrain.Phase.alive || brain.asleep || brain.clock - at > missedEvolutionReplay) return
        foodChoiceAfterMoment = null
        play(TomoMoment.Kind.Evolve(from, brain.character))
        beep(Sound.fanfare)
    }

    private fun handle(events: List<TomoBrain.Event>, live: Boolean) {
        for (e in events) when (e) {
            TomoBrain.Event.Born -> {
                parting = null
                outdoors = false
                if (live) play(TomoMoment.Kind.Burst)
                beep(Sound.birth)
            }
            is TomoBrain.Event.Evolved -> {
                foodChoiceAfterMoment = null
                if (screen is Screen.Album) loadAlbum()   // grew up with the album open
                if (live) {
                    play(TomoMoment.Kind.Evolve(e.from, e.to))
                    beep(Sound.fanfare)
                    evolutionShown = brain.evolvedAt
                    hint(grewUpText(e.to), 5.0)
                }
            }
            is TomoBrain.Event.Pooped -> if (live && moment == null) play(TomoMoment.Kind.Poop(e.spot))
            is TomoBrain.Event.CallStarted -> if (live) {
                if (events.any { it == TomoBrain.Event.Born }) beepAfter(Sound.call, 1.6) else beep(Sound.call)
            }
            TomoBrain.Event.BecameOld ->
                if (hints) say(tr(R.string.x_is_getting_old_a_new_star_lets_x_leave, who, whom), 5.0) else say(tr(R.string.getting_old))
            TomoBrain.Event.CareMistake -> if (live) hint(tr(R.string.x_waited_too_long_answer_calls_sooner, who), 4.0)
            is TomoBrain.Event.Departed -> {
                archive(TomomixAlbum.Entry.Farewell.ending)
                foodChoiceAfterMoment = null
                gameTask?.cancel()
                screen = Screen.Main
                cursor = null
                if (live) play(TomoMoment.Kind.Depart(brain.character))
                beep(Sound.farewell)
            }
            else -> {}
        }
    }

    // ---- buttons (0 = A, 1 = B, 2 = C) ----

    fun press(button: Int) {
        if (inactive()) return
        com.fluorescente.tomomix.core.FriendScreen.used()
        held += button
        lastInput = now
        if (welcomePage != null) {
            beep(Sound.click)
            if (button == 2) closeWelcome() else nextWelcomePage()
            return
        }
        if (waitingForStar) { catchPassingStar(); return }
        if (paused || prompt != null) return
        if (0 in held && 2 in held) { comboAC(); return }
        beep(Sound.click)
        if (foodChoiceAfterMoment != null && activeMoment(now) != null) {
            if (button == 2) foodChoiceAfterMoment = null
            endMoment()
            return
        }
        when (button) { 0 -> pressA(); 1 -> pressB(); 2 -> pressC() }
        changed()
    }

    fun release(button: Int) { held -= button }

    /** True while something is open that Android's Back button should close first. */
    val backCloses get() = welcomePage != null || prompt != null || screen != Screen.Main || cursor != null

    /**
     * Android's Back button: closes what is open, like C. False when nothing is,
     * so Back leaves the screen. The name question swallows it (naming can't be skipped).
     */
    fun back(): Boolean {
        if (inactive()) return false
        lastInput = now
        if (welcomePage != null) { closeWelcome(); return true }
        if (prompt != null) return true
        when (screen) {
            is Screen.Food, is Screen.Lights, Screen.Status, is Screen.NewStar, is Screen.Album -> { screen = Screen.Main; changed(); return true }
            is Screen.Game -> { quitGame(); return true }
            Screen.Main -> {}
        }
        if (cursor != null) { cursor = null; changed(); return true }
        return false
    }

    private fun comboAC() {
        if (brain.phase == TomoBrain.Phase.departed) newStar()
        else if (screen == Screen.Main) {
            muted = !muted
            say(if (muted) tr(R.string.sound_off) else tr(R.string.sound_on))
            save()
        }
    }

    private val isStarOrDeparted get() = brain.phase != TomoBrain.Phase.alive

    private fun pressA() {
        when (val s = screen) {
            Screen.Main -> {
                if (!brain.canCare || isStarOrDeparted) return
                val list = Icon.selectable
                val i = cursor?.let { list.indexOf(it) } ?: -1
                cursor = if (i >= 0) list[(i + 1) % list.size] else list[0]
                cursor?.let { hint(it.hintName, 1.5) }
            }
            is Screen.Food -> screen = Screen.Food(1 - s.choice)
            is Screen.Lights -> screen = Screen.Lights(1 - s.choice)
            Screen.Status -> screen = Screen.Main
            is Screen.Game -> gameInput(false)
            is Screen.NewStar -> screen = Screen.NewStar(1 - s.choice)
            is Screen.Album -> turnAlbum(s.page + 1)
        }
    }

    private fun pressB() {
        when (val s = screen) {
            Screen.Main -> cursor?.let { open(it) } ?: toggleOutdoors()
            is Screen.Food -> giveFood(s.choice == 1)
            is Screen.Lights -> { brain.setLights(s.choice == 0); lightsHint(); screen = Screen.Main; save() }
            Screen.Status -> screen = Screen.Main
            is Screen.Game -> gameInput(true)
            is Screen.NewStar -> answerNewStar(s.choice == 0)
            is Screen.Album -> turnAlbum(s.page + 1)
        }
    }

    private fun pressC() {
        when (screen) {
            Screen.Main -> cursor = null
            is Screen.Game -> quitGame()
            else -> screen = Screen.Main
        }
    }

    fun tapIcon(icon: Icon) {
        if (inactive()) return
        lastInput = now
        if (paused || prompt != null || welcomePage != null || icon == Icon.attention || !brain.canCare) return
        foodChoiceAfterMoment = null
        val open = openIcon
        beep(Sound.click)
        if (open != null) {
            if (open == icon) {
                if (screen is Screen.Game) quitGame() else screen = Screen.Main
                changed(); return
            }
            if (screen is Screen.Game) return
            screen = Screen.Main
        }
        cursor = icon
        val learned = tips.getStringSet(ICON_TIP, emptySet()) ?: emptySet()
        if (hints && icon.hintName !in learned) {
            tips.edit().putStringSet(ICON_TIP, learned + icon.hintName).apply()
            say(icon.hintName, 1.5)
        }
        open(icon)
        changed()
    }

    private val openIcon: Icon?
        get() = when (screen) {
            Screen.Main -> null
            is Screen.Food -> Icon.food
            is Screen.Lights -> Icon.light
            Screen.Status -> Icon.status
            is Screen.Game -> Icon.game
            is Screen.NewStar -> Icon.star
            is Screen.Album -> Icon.album
        }

    fun tapFood(snack: Boolean) {
        if (inactive()) return
        lastInput = now
        if (paused || screen !is Screen.Food) return
        beep(Sound.click)
        screen = Screen.Food(if (snack) 1 else 0)
        giveFood(snack)
    }

    fun tapLights(on: Boolean) {
        if (inactive()) return
        lastInput = now
        if (paused || screen !is Screen.Lights) return
        beep(Sound.click)
        brain.setLights(on)
        lightsHint()
        screen = Screen.Main
        save(); changed()
    }

    fun tapGameSide(right: Boolean) {
        if (inactive()) return
        if (paused || screen !is Screen.Game) return
        beep(Sound.click)
        gameInput(right)
    }

    fun tapScreen() {
        if (inactive()) return
        lastInput = now
        if (welcomePage != null) { nextWelcomePage(); return }
        if (paused) { togglePause(); return }
        if (prompt != null || waitingForStar) return
        if (activeMoment(now) != null) { endMoment(); return }
        if (caption != null) { caption = null; captionUntil = null; changed(); return }
        if (brain.phase == TomoBrain.Phase.departed) {
            val until = endingHintUntil
            if (until != null && now < until) { endingHintUntil = null; newStar() } else endingHintUntil = now + 2000
            changed(); return
        }
        when (val s = screen) {
            Screen.Status, is Screen.Food, is Screen.Lights, is Screen.NewStar, is Screen.Album -> screen = Screen.Main
            is Screen.Game -> if (s.g.step is GameState.Step.Result) screen = Screen.Main
            Screen.Main -> { cursor = null; toggleOutdoors() }
        }
        changed()
    }

    private fun open(icon: Icon) {
        if (!brain.canCare) return
        if (hints) tips.edit().putBoolean(CONTROLS_TIP, true).apply()
        if (brain.asleep && icon != Icon.light && icon != Icon.status && icon != Icon.album) { say(sleepingText); return }
        when (icon) {
            Icon.star -> {
                if (!canCatchNewStar) {
                    val why = if (hints) whyNot else null
                    say(when {
                        brain.character.stage != TomoCharacter.Stage.adult -> tr(R.string.when_it_s_grown_up)
                        why != null -> why
                        hints && !brain.lightsOn -> tr(R.string.turn_the_light_on_first)
                        else -> tr(R.string.not_right_now)
                    })
                    return
                }
                outdoors = true
                screen = Screen.NewStar(0)
                return
            }
            Icon.album -> {
                loadAlbum()
                screen = Screen.Album(0); return
            }
            Icon.food -> screen = Screen.Food(0)
            Icon.light -> screen = Screen.Lights(0)
            Icon.status -> screen = Screen.Status
            Icon.game -> if (brain.canPlay) startGame() else { play(TomoMoment.Kind.Refuse); hint(whyNot) }
            Icon.medicine -> when (brain.giveMedicine()) {
                TomoBrain.MedicineResult.notSick -> { play(TomoMoment.Kind.Refuse); hint(tr(R.string.x_isn_t_sick, who)) }
                TomoBrain.MedicineResult.needsMore -> {
                    play(TomoMoment.Kind.Medicine(false)); beepAfter(Sound.toot, TomoFrogTiming.toot)
                    val left = brain.dosesLeft
                    hint(if (left == 1) tr(R.string.one_more_dose) else tr(R.string.x_more_doses, left), 4.0)
                }
                TomoBrain.MedicineResult.cured -> {
                    hint(tr(R.string.x_is_all_better, who), 4.0)
                    play(TomoMoment.Kind.Medicine(true))
                    beepAfter(Sound.toot, TomoFrogTiming.toot)
                    beepAfter(Sound.magic, TomoFrogTiming.toot + 0.5)
                    beepAfter(Sound.happy, TomoFrogTiming.toot + 0.7)
                }
            }
            Icon.clean -> {
                // Only the room on screen (or the grass): the other one keeps its poop.
                val piles = brain.piles(outdoors)
                val poop = piles.sum()
                brain.clean(outdoors)
                if (poop > 0 && hints) tips.edit().putBoolean(POOP_TIP, true).apply()
                play(TomoMoment.Kind.Clean(piles))
                if (poop > 0) { happyAfterMoment = true; hint(tr(R.string.all_clean)) }
                else if (brain.poop(!outdoors) > 0) hint(otherPoopText)
            }
            Icon.discipline -> if (brain.scold() == TomoBrain.DisciplineResult.scolded) {
                grumpyStep = 0
                play(TomoMoment.Kind.Scold); beep(Sound.scary)
                val first = !tips.getBoolean(SCOLD_TIP, false)
                if (hints) tips.edit().putBoolean(SCOLD_TIP, true).apply()
                hint(if (first) tr(R.string.good_lesson_scolding_fills_the_disciplin) else tr(R.string.x_learned_a_lesson, who), 4.0)
            } else { play(TomoMoment.Kind.Confused); hint(tr(R.string.x_didn_t_do_anything_wrong, who)) }
            Icon.attention -> {}
        }
        save()
    }

    private fun giveFood(snack: Boolean) {
        val tooManySnacks = snack && brain.happiness >= TomoRules.maxLevel
        val result = if (snack) brain.feedSnack() else brain.feedMeal()
        if (result == TomoBrain.FoodResult.ate) {
            play(TomoMoment.Kind.Eat(snack, brain.character.params.bites))
            if (hints) {
                // What it did, in hearts: so a player sees there's more to fill.
                val level = if (snack) brain.happiness else brain.hunger
                val hearts = "♥".repeat(level) + "♡".repeat(TomoRules.maxLevel - level)
                val key = if (snack) SNACK_TIP else MEAL_TIP
                val first = !tips.getBoolean(key, false)
                tips.edit().putBoolean(key, true).apply()
                say(when {
                    tooManySnacks -> tr(R.string.too_many_snacks_can_make_x_sick, whom)
                    first -> if (snack) tr(R.string.snacks_make_x_happy_x, whom, hearts) else tr(R.string.meals_fill_x_tummy_x, whose, hearts)
                    !snack && level < TomoRules.maxLevel -> tr(R.string.x_is_still_hungry_x, who, hearts)
                    else -> if (snack) tr(R.string.x_is_happy_x, who, hearts) else tr(R.string.x_is_full_x, who, hearts)
                }, 4.0)
            }
        } else {
            play(TomoMoment.Kind.Refuse)
            hint(if (!snack && !brain.sick && !brain.misbehaving) tr(R.string.x_is_full, who) else whyNot)
        }
        screen = Screen.Main
        foodChoiceAfterMoment = if (snack) 1 else 0
        moment?.let { m ->
            momentEndTask?.cancel()
            momentEndTask = scope.launch {
                delay((m.duration * 1000).toLong())
                if (moment?.start == m.start && !paused) endMoment()
            }
        }
        save()
    }

    private fun toggleOutdoors() {
        if (brain.phase != TomoBrain.Phase.alive || !(moment == null || activeMoment(now) == null)) return
        if (brain.asleep) { say(sleepingText); return }
        if (!brain.lightsOn) { say(tr(R.string.lights_are_off)); return }
        val smelled = brain.poop(!outdoors) > 0
        outdoors = !outdoors
        if (hints) tips.edit().putBoolean(OUTDOORS_TIP, true).apply()
        // Went to find the poop it smelled: that tip has done its job.
        if (smelled && hints) tips.edit().putBoolean(OTHER_POOP_TIP, true).apply()
        save()
    }

    private fun endMoment() {
        moment = null
        lastInput = now
        if (happyAfterMoment) {
            happyAfterMoment = false
            if (brain.canCare && !brain.asleep) { play(TomoMoment.Kind.Happy); beep(Sound.happy); return }
        }
        foodChoiceAfterMoment?.let { choice ->
            foodChoiceAfterMoment = null
            if (brain.canCare && !brain.asleep && screen == Screen.Main) screen = Screen.Food(choice)
        }
        changed()
    }

    val canCatchNewStar
        get() = brain.canCare && brain.character.stage == TomoCharacter.Stage.adult && !brain.asleep &&
            !brain.sick && brain.lightsOn && !brain.misbehaving

    fun tapNewStarAnswer(yes: Boolean) {
        if (inactive()) return
        lastInput = now
        if (paused || screen !is Screen.NewStar) return
        beep(Sound.click)
        answerNewStar(yes)
    }

    private fun answerNewStar(yes: Boolean) {
        screen = Screen.Main
        cursor = null
        if (!yes || !canCatchNewStar) return
        archive(TomomixAlbum.Entry.Farewell.newStar)
        val leaving = brain.character
        newStar()
        parting = leaving
        skyPanAt = now
        save(); changed()
    }

    /** The player took a tomomix out of the album (long-press, after asking). */
    fun removeFromAlbum(entry: TomomixAlbum.Entry) {
        TomomixAlbum.remove(entry)
        loadAlbum()
        changed()
    }

    /** Reads what the album shows: who left, a new kind of grown-up that's alive now (first),
     *  and the silhouettes still to collect. */
    private fun loadAlbum() {
        TomomixAlbum.markSeen(brain.character)
        val left = TomomixAlbum.load()
        val alive = TomomixAlbum.newGrownUp(brain, petName, left, simNow)
        albumEntries = listOfNotNull(alive) + left
        albumShowsAlive = alive != null
        albumMissing = TomomixAlbum.missing(albumEntries)
    }

    fun turnAlbum(page: Int) {
        if (inactive()) return
        lastInput = now
        val pages = albumPages(albumEntries.size + albumMissing.size)
        screen = Screen.Album(((page % pages) + pages) % pages)
        changed()
    }

    private fun archive(farewell: TomomixAlbum.Entry.Farewell) {
        TomomixAlbum.add(brain, petName, farewell, simNow)
    }

    fun newStar() {
        if (inactive()) return
        if (brain.phase == TomoBrain.Phase.departed) archive(TomomixAlbum.Entry.Farewell.ending)
        else if (brain.phase == TomoBrain.Phase.alive && brain.character.stage == TomoCharacter.Stage.adult) archive(TomomixAlbum.Entry.Farewell.newStar)
        parting = null
        skyPanAt = null
        save()
        Backups.make(device.id, SaveBackup.Reason.BEFORE_NEW_STAR)
        gameTask?.cancel()
        foodChoiceAfterMoment = null
        brain = TomoBrain.new(simNow)
        waitingForStar = true
        caughtStar = null
        caughtAt = null
        petName = null
        outdoors = true
        prompt = null
        moment = null
        caption = null
        screen = Screen.Main
        cursor = null
        save(); changed()
    }

    // ---- the left/right game ----

    private fun startGame() {
        screen = Screen.Game(GameState(listOf(Random.nextBoolean()), 1, GameState.Step.Showing(0), null, intro = true))
        beep(Sound.gameStart)
        gameTask?.cancel()
        gameTask = scope.launch {
            delay(1400)
            val g = (screen as? Screen.Game)?.g ?: return@launch
            screen = Screen.Game(g.copy(intro = false)); changed()
            runShowing()
        }
    }

    private fun runShowing() {
        gameTask?.cancel()
        gameTask = scope.launch {
            delay(700)
            var g = (screen as? Screen.Game)?.g ?: return@launch
            for (i in g.sequence.indices) {
                g = g.copy(step = GameState.Step.Showing(i), lit = g.sequence[i])
                screen = Screen.Game(g); changed()
                beep(if (g.sequence[i]) Sound.right else Sound.left)
                // TalkBack: each direction spoken, with time to hear it.
                if (A11y.on) A11y.announce(sideName(g.sequence[i]))
                delay(if (A11y.on) 1100 else 550)
                g = g.copy(lit = null)
                screen = Screen.Game(g); changed()
                delay(200)
            }
            screen = Screen.Game(g.copy(step = GameState.Step.Input(0))); changed()
            A11y.announce(tr(R.string.a11y_game_your_turn))
            armIdleTimeout()
        }
    }

    /** Between rounds: the last press stays lit a moment, then it jumps for joy with the happy chime, then the next sequence plays. */
    private fun cheerThenShow() {
        gameTask?.cancel()
        gameTask = scope.launch {
            delay(250)
            val g = (screen as? Screen.Game)?.g ?: return@launch
            screen = Screen.Game(g.copy(lit = null, cheerAt = System.currentTimeMillis())); changed()
            beep(Sound.happy)
            delay((CHEER_SECONDS * 1000).toLong())
            val g2 = (screen as? Screen.Game)?.g ?: return@launch
            screen = Screen.Game(g2.copy(cheerAt = null)); changed()
            runShowing()
        }
    }

    private fun armIdleTimeout() {
        gameTask?.cancel()
        gameTask = scope.launch {
            delay((TomoRules.gameIdleSeconds * 1000 * (if (A11y.on) 3 else 1)).toLong())
            gameOver()
        }
    }

    private fun gameInput(right: Boolean) {
        var g = (screen as? Screen.Game)?.g ?: return
        when (val step = g.step) {
            is GameState.Step.Input -> {
                g = g.copy(lit = right)
                beep(if (right) Sound.right else Sound.left)
                if (g.sequence[step.index] != right) { screen = Screen.Game(g); gameOver(); return }
                when {
                    step.index + 1 < g.sequence.size -> {
                        screen = Screen.Game(g.copy(step = GameState.Step.Input(step.index + 1)))
                        armIdleTimeout()
                    }
                    g.round == TomoRules.gameRounds -> { screen = Screen.Game(g); finishGame(TomoRules.gameRounds) }
                    else -> {
                        // Round complete: add one direction, jump for joy (a clear break, so the
                        // next sequence doesn't run into the last press), then show it again.
                        screen = Screen.Game(g.copy(round = g.round + 1, sequence = g.sequence + Random.nextBoolean(), step = GameState.Step.Showing(0)))
                        cheerThenShow()
                    }
                }
            }
            is GameState.Step.Result -> screen = Screen.Main
            is GameState.Step.Showing -> {}
        }
        changed()
    }

    private fun gameOver() {
        val g = (screen as? Screen.Game)?.g ?: return
        finishGame(g.round - 1)
    }

    private fun finishGame(score: Int) {
        gameTask?.cancel()
        val g = (screen as? Screen.Game)?.g ?: return
        val weightBefore = brain.weight
        val reward = brain.finishGame(score)
        lastGameWeightLoss = weightBefore - brain.weight
        screen = Screen.Game(g.copy(step = GameState.Step.Result(score, reward), lit = null))
        beep(if (score == TomoRules.gameRounds) Sound.happy else if (reward > 0) Sound.okay else Sound.sad)
        A11y.announce(tr(R.string.a11y_game_result, score, TomoRules.gameRounds))
        save(); changed()
        gameTask = scope.launch {
            delay((TomoRules.gameResultSeconds * 1000 * (if (A11y.on) 2 else 1)).toLong())
            val cur = (screen as? Screen.Game)?.g
            if (cur?.step is GameState.Step.Result) { screen = Screen.Main; changed() }
        }
    }

    private fun quitGame() { gameTask?.cancel(); screen = Screen.Main; changed() }
    private fun endGameEarly() { gameTask?.cancel(); screen = Screen.Main }

    override fun togglePause() {
        if (paused) {
            pausedAt = null
            brain.skipPause(simNow)
            val m = moment; val frozen = frozenAt
            if (m != null && frozen != null) moment = TomoMoment(m.kind, m.start + (now - frozen))
            frozenAt = null
        } else {
            pausedAt = simNow
            frozenAt = now
            gameTask?.cancel()
            if (screen is Screen.Game) screen = Screen.Main
        }
        paused = !paused
        _state.update { it.copy(paused = paused) }
        save(); changed()
    }

    private fun say(text: String, seconds: Double = 2.0) {
        caption = text
        captionUntil = now + (seconds * 1000).toLong()
        A11y.announce(text)
        changed()
    }

    // TalkBack (the iOS VoiceOver support)

    /** What an animation means, for players who can't see it. */
    private fun momentWords(kind: TomoMoment.Kind): String? = when (kind) {
        is TomoMoment.Kind.Eat -> if (kind.snack) tr(R.string.a11y_moment_snack, who, brain.happiness, TomoRules.maxLevel)
            else tr(R.string.a11y_moment_meal, who, brain.hunger, TomoRules.maxLevel)
        TomoMoment.Kind.Refuse -> tr(R.string.a11y_moment_refuse, who)
        TomoMoment.Kind.Happy -> tr(R.string.a11y_moment_happy, who)
        TomoMoment.Kind.Sad -> tr(R.string.a11y_moment_sad, who)
        is TomoMoment.Kind.Medicine -> if (kind.cured) tr(R.string.a11y_moment_cured, who) else tr(R.string.a11y_moment_medicine)
        is TomoMoment.Kind.Clean -> tr(R.string.a11y_moment_clean)
        is TomoMoment.Kind.Poop -> tr(R.string.a11y_moment_poop, who)
        TomoMoment.Kind.Scold -> tr(R.string.a11y_moment_scold, who)
        TomoMoment.Kind.Confused -> tr(R.string.a11y_moment_confused, who)
        TomoMoment.Kind.Poke -> tr(R.string.a11y_moment_poke, who)
        is TomoMoment.Kind.Huff -> tr(R.string.a11y_moment_huff, who)
        is TomoMoment.Kind.Evolve, TomoMoment.Kind.BirthIntro, TomoMoment.Kind.Burst, is TomoMoment.Kind.Depart -> null   // their own words come with them
    }

    /** The pet, in words: who it is, what it's doing and what it needs. */
    val accessibilityDescription: String get() {
        if (waitingForStar) return tr(R.string.a11y_desc_waiting_star)
        when (brain.phase) {
            TomoBrain.Phase.star -> return tr(R.string.a11y_desc_star)
            TomoBrain.Phase.departed -> return tr(R.string.a11y_desc_departed, who)
            TomoBrain.Phase.alive -> {}
        }
        val parts = mutableListOf<String>()
        val stage = when (brain.character.stage) {
            TomoCharacter.Stage.baby -> tr(R.string.a11y_stage_baby)
            TomoCharacter.Stage.child -> tr(R.string.a11y_stage_child)
            TomoCharacter.Stage.teen -> tr(R.string.a11y_stage_teen)
            TomoCharacter.Stage.adult -> tr(R.string.a11y_stage_adult)
        }
        val age = if (brain.ageYears == 1) tr(R.string.n_1_year_old) else tr(R.string.x_years_old, brain.ageYears)
        parts += tr(R.string.a11y_desc_who, who, stage, age, "${brain.weight} kg")
        parts += if (outdoors) tr(R.string.a11y_desc_outdoors) else tr(R.string.a11y_desc_indoors)
        if (brain.asleep) parts += tr(R.string.a11y_desc_asleep)
        if (!brain.lightsOn) parts += tr(R.string.a11y_desc_lights_off)
        if (brain.wantsLightOff) parts += tr(R.string.a11y_desc_sleepy)
        if (brain.sick) parts += tr(R.string.a11y_desc_sick)
        if (brain.misbehaving) parts += tr(R.string.a11y_desc_naughty)
        if (grumpyStep != 0) parts += tr(R.string.a11y_desc_grumpy)
        parts += tr(R.string.a11y_desc_levels, brain.hunger, TomoRules.maxLevel, brain.happiness, TomoRules.maxLevel)
        val here = brain.poop(outdoors); val there = brain.poop(!outdoors)
        if (here > 0) parts += tr(R.string.a11y_desc_poop, here)
        if (there > 0) parts += "$otherPoopText."
        if (brain.attention) parts += tr(R.string.a11y_desc_attention)
        caption?.let { parts += it }
        return parts.joinToString(" ")
    }

    /** The words TalkBack adds to an icon: calling, not available yet, or needed now. */
    fun iconValue(icon: Icon): String {
        if (icon == Icon.attention) return if (brain.attention) tr(R.string.a11y_attention_on) else ""
        if (icon == Icon.star && !canCatchNewStar) return tr(R.string.a11y_unavailable)
        if (icon == suggestedIcon) return tr(R.string.a11y_suggested)
        return ""
    }

    // Hints (Tomomix Settings → Hints)

    private val tips get() = com.fluorescente.tomomix.TomomixApp.instance.getSharedPreferences("tomomix", 0)

    /** Poop in the room it isn't in. */
    private val otherPoopText get() = if (outdoors) tr(R.string.smell_that_there_s_poop_at_home) else tr(R.string.smell_that_there_s_poop_outside)
    private val hints get() = TomoCareSettings.hints

    /** Its name in a hint, or "It" / "it" / "its" when it has none. */
    private val named get() = petName?.ifEmpty { null }
    private val who get() = named ?: tr(R.string.it)

    /**
     * A panel covers the middle of the screen (a menu, status, the album, a
     * question or the welcome): captions and hints wait until it closes,
     * since both at once can't be read.
     */
    val panelUp get() = prompt != null || welcomePage != null || (screen != Screen.Main && screen !is Screen.Game)

    /** Under "Catch a new star?": what saying yes does. */
    val newStarText get() = tr(R.string.x_will_go_off_happily_and_a_new_baby_arr, who)
    private val whom get() = named ?: tr(R.string.pet_it)
    private val whose get() = named?.let { tr(R.string.pet_possessive, it) } ?: tr(R.string.pet_its)

    /** The welcome after naming a first tomomix (3 pages); null when not shown. */
    var welcomePage: Int? = null; private set

    fun nextWelcomePage() {
        lastInput = now
        val page = welcomePage ?: return
        if (page + 1 < welcomePages) welcomePage = page + 1 else closeWelcome()
        changed()
    }

    private fun closeWelcome() {
        welcomePage = null
        tips.edit().putBoolean(WELCOME_TIP, true).apply()
        changed()
    }

    /** The name the welcome uses. */
    val welcomeName get() = named ?: tr(R.string.your_tomomix_2)

    /** Stuck on a call (no input for a while, Hints on): the icon that fixes it. */
    val suggestedIcon: Icon?
        get() {
            if (!hints || brain.phase != TomoBrain.Phase.alive || !brain.canCare || paused || prompt != null ||
                welcomePage != null || screen != Screen.Main || now - lastInput < stuckAfter * 1000 ||
                activeMoment(now) != null) return null
            if (brain.wantsLightOff) return Icon.light
            if (brain.asleep) return null
            if (brain.sick) return Icon.medicine
            if (brain.misbehaving) return Icon.discipline
            if (brain.hunger == 0) return Icon.food
            if (brain.happiness == 0) return Icon.game
            return null
        }

    /** A growing-up moment, in words. */
    private fun grewUpText(to: TomoCharacter) = when (to.stage) {
        TomoCharacter.Stage.baby -> tr(R.string.x_is_born, who)
        TomoCharacter.Stage.child -> tr(R.string.x_grew_into_a_child, who)
        TomoCharacter.Stage.teen -> tr(R.string.x_grew_into_a_teen, who)
        TomoCharacter.Stage.adult -> tr(R.string.x_is_all_grown_up, who)
    }

    /** The light just changed: a goodnight when it's asleep in the dark. */
    private fun lightsHint() {
        if (brain.asleep && !brain.lightsOn) hint(tr(R.string.good_night_x, named ?: tr(R.string.little_one)))
    }

    /** Weight the last Follow Me game took off (shown with its result). */
    private var lastGameWeightLoss = 0

    /** Tapping while it sleeps: when it'll be up again. */
    private val sleepingText: String
        get() {
            if (!hints) return tr(R.string.shh_sleeping)
            if (brain.napLeft != null) return tr(R.string.x_is_napping_back_soon, who)
            val wake = brain.character.params.wake ?: return tr(R.string.x_is_sleeping, who)
            // Its wake hour by its own (possibly shifted) clock, shown as the phone's time.
            val cal = com.fluorescente.tomomix.data.GlobalClock.tomomixCalendar().apply {
                set(java.util.Calendar.HOUR_OF_DAY, wake); set(java.util.Calendar.MINUTE, 0)
            }
            val time = android.text.format.DateFormat.getTimeFormat(com.fluorescente.tomomix.TomomixApp.instance).format(cal.time)
            return tr(R.string.x_is_sleeping_until_x, who, time)
        }

    /** Follow Me, in words: watch, copy, and what the result was worth. */
    private fun gameHint(g: GameState): String {
        if (g.intro) return tr(R.string.follow_me_copy_the_arrows)
        if (g.cheerAt != null) return tr(R.string.well_done_now_round_x, g.round)
        return when (val st = g.step) {
            is GameState.Step.Showing -> tr(R.string.watch_round_x_of_x, g.round, TomoRules.gameRounds)
            is GameState.Step.Input -> tr(R.string.your_turn_tap_left_or_right_a_b)
            is GameState.Step.Result -> {
                val of = tr(R.string.x_of_x, st.score, TomoRules.gameRounds)
                val hearts = "♥".repeat(st.reward)
                val lighter = if (lastGameWeightLoss > 0) tr(R.string.x_kg_lighter, lastGameWeightLoss) else ""
                when {
                    st.score == TomoRules.gameRounds -> tr(R.string.perfect_x_x_x, of, hearts, lighter)
                    st.reward > 0 -> "$of  +$hearts$lighter"
                    else -> tr(R.string.x_no_hearts_this_time, of)
                }
            }
        }
    }

    /** A caption only when Hints are on. */
    private fun hint(text: String?, seconds: Double = 3.0) {
        if (hints && text != null) say(text, seconds)
    }

    /** Why it says no to food, games or a new star, when that's the reason. */
    private val whyNot: String?
        get() = when {
            brain.sick -> tr(R.string.x_is_sick_give_medicine_first, who)
            brain.misbehaving -> tr(R.string.x_is_being_naughty_scold_first, who)
            else -> null
        }

    /** What it needs right now, in words, while it waits on the main screen (Hints on). */
    val needHint: String?
        get() {
            if (!hints || brain.phase != TomoBrain.Phase.alive || !brain.canCare || paused || prompt != null) return null
            (screen as? Screen.Game)?.let { return gameHint(it.g) }
            if (screen != Screen.Main || activeMoment(now) != null) return null
            if (brain.wantsLightOff) return tr(R.string.x_is_sleepy_turn_off_the_light, who)
            if (brain.asleep) return null
            if (brain.sick) {
                val left = brain.dosesLeft
                return if (left < brain.character.params.doses) (if (left == 1) tr(R.string.one_more_dose) else tr(R.string.x_more_doses, left))
                else tr(R.string.x_is_sick_give_medicine, who)
            }
            if (brain.misbehaving) return tr(R.string.x_is_being_naughty_scold_x, who, whom)
            if (brain.hunger == 0 && brain.happiness == 0) return tr(R.string.x_is_hungry_and_bored, who)
            if (brain.hunger == 0) return tr(R.string.x_is_hungry_give_a_meal, who)
            if (brain.happiness == 0) return tr(R.string.x_is_bored_play_or_give_a_snack, who)
            if (brain.poop(outdoors) > 0 && !tips.getBoolean(POOP_TIP, false)) return tr(R.string.poop_can_make_x_sick_clean_it_up, whom)
            // Poop in the other room: its smell lines drift in (TomoSceneRenderer).
            if (brain.poop(!outdoors) > 0 && !tips.getBoolean(OTHER_POOP_TIP, false)) return otherPoopText
            // How to play, until the player has done it once.
            if (!tips.getBoolean(CONTROLS_TIP, false)) return tr(R.string.tap_an_icon_or_a_to_pick_and_b_to_choose)
            if (!tips.getBoolean(OUTDOORS_TIP, false)) return if (outdoors) tr(R.string.tap_the_grass_to_go_back_inside) else tr(R.string.tap_the_room_to_go_outside)
            return null
        }

    private fun beep(s: Sound) { if (isRunning && !handlingWidgetAction && !muted) beeper.play(s) }
    private fun beepAfter(s: Sound, seconds: Double) {
        if (handlingWidgetAction) return
        scope.launch { delay((seconds * 1000).toLong()); beep(s) }
    }

    fun save() {
        lastSave = now
        TomomixAlbum.markSeen(brain.character)   // child/teen forms count once seen
        TomomixStore.write(saveFile())
    }

    private fun saveFile() = TomomixStore.SaveFile(brain, timeOffset, pausedAt, muted, waitingForStar, petName, outdoors, evolutionShown, parting)

    // ---- page controller ----

    override fun currentFrameBitmap(): Bitmap? = snapshot?.invoke(512)
    /** For a friend ([com.fluorescente.tomomix.core.FriendScreen]). */
    fun smallFrame(side: Int): Bitmap? = snapshot?.invoke(side)

    /** The widget's refresh while this page is on screen: save the picture now. */
    fun publishFrameNow() = publishFrame()

    private fun publishFrame() {
        lastWidgetFrame = now
        com.fluorescente.tomomix.core.PetCalls.set(device.id, !waitingForStar && brain.attention)
        // A widget action can start the process before the Compose screen has ever opened.
        val bmp = snapshot?.invoke(512) ?: if (handlingWidgetAction) {
            Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).also {
                TomoSceneRenderer().draw(android.graphics.Canvas(it), 512f, this, now, Settings.tomoPaper)
            }
        } else return
        // A tomomix always has a full scene, even at night: never replace a
        // good widget picture with a missing or half-drawn one (iOS: same).
        if (!isFullScene(bmp)) return
        val lights = WidgetLights.tomo(this)
        scope.launch(widgetWriter) {
            runCatching {
                val out = Paths.frame(device.id)
                val tmp = File(out.path + ".tmp")
                FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (!tmp.renameTo(out)) return@launch
                lights.save(device.id)
                com.fluorescente.tomomix.core.DeviceRefresh.pictureChanged()
                com.fluorescente.tomomix.widget.TamaWidget.refresh()
            }
        }
    }

    /** At least 90% of a 32x32 sample is opaque and more than a few pixels are lit. */
    private fun isFullScene(bmp: Bitmap): Boolean {
        val w = bmp.width; val h = bmp.height
        if (w == 0 || h == 0) return false
        var lit = 0; var opaque = 0
        for (gy in 0 until 32) for (gx in 0 until 32) {
            val c = bmp.getPixel(gx * w / 32, gy * h / 32)
            if ((c ushr 24) >= 240) opaque++
            if (maxOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF) > 24) lit++
        }
        return lit > 4 && opaque >= 32 * 32 * 9 / 10
    }

    override fun backupNow() {
        save()
        Backups.make(device.id, SaveBackup.Reason.MANUAL)
        _state.update { it.copy(message = tr(R.string.backup_saved)) }
    }

    override fun restore(backup: SaveBackup) {
        val wasRunning = isRunning
        if (wasRunning) disappear() else save()
        // The album comes back as it was saved with this backup (iOS: same).
        Backups.restore(device.id, backup)
        TomomixAlbum.replace(TomomixAlbum.load(), TomomixStore.load()?.brain)
        reloadFromDisk()
        if (wasRunning) appear()
    }

    fun postMessage(text: String) = _state.update { it.copy(message = text) }
    fun consumeMessage() = _state.update { it.copy(message = null) }

    /** Export: one JSON file with the pet, the player's name and the album. */
    fun exportJson(): String {
        save()
        val export = TomomixExport(save = saveFile(), playerName = playerName, album = TomomixAlbum.load())
        // In the iOS app's layout, so the file opens on an iPhone too.
        return TomomixTransfer.toIos(TomomixStore.json.encodeToString(TomomixExport.serializer(), export))
    }

    fun importJson(text: String) {
        val export = runCatching { TomomixStore.json.decodeFromString(TomomixExport.serializer(), TomomixTransfer.fromAny(text)) }.getOrNull()
        require(export != null && export.format == TomomixExport.FORMAT) { tr(R.string.this_isn_t_a_tomomix_save_file) }
        val wasRunning = isRunning
        if (wasRunning) disappear() else save()
        Backups.make(device.id, SaveBackup.Reason.BEFORE_IMPORT)
        TomomixStore.write(export.save)
        if (export.playerName != null && playerName == null) playerName = export.playerName
        TomomixAlbum.merge(export.album ?: emptyList(), export.save.brain)
        reloadFromDisk()
        if (wasRunning) appear()
    }

    private fun reloadFromDisk() {
        val file = TomomixStore.load() ?: return
        apply(file)
        if (pausedAt == null && !waitingForStar) brain.skipPause(simNow)
        screen = Screen.Main; cursor = null; moment = null; prompt = null; caption = null
        caughtStar = null; caughtAt = null; foodChoiceAfterMoment = null
        save(); changed()
    }

    fun removeData() {
        loop?.cancel(); loop = null
        TomomixStore.remove()
        TomomixNotifications.cancel()
        com.fluorescente.tomomix.core.PetCalls.set(device.id, false)
        Paths.frame(device.id).delete()
    }
}

@kotlinx.serialization.Serializable
data class TomomixExport(
    val format: String = FORMAT,
    val version: Int = 1,
    val save: TomomixStore.SaveFile,
    val playerName: String? = null,
    val album: List<TomomixAlbum.Entry>? = null,
) {
    companion object { const val FORMAT = "tomomix-save"; const val EXTENSION = "tomomix" }
}

fun albumPages(count: Int) = maxOf(1, (count + 3) / 4)
