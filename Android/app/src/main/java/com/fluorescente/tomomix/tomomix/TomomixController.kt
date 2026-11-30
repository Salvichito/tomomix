package com.fluorescente.tomomix.tomomix

import android.graphics.Bitmap
import com.fluorescente.tomomix.core.Catalog
import com.fluorescente.tomomix.core.PageController
import com.fluorescente.tomomix.core.PageState
import com.fluorescente.tomomix.core.TamaDevice
import com.fluorescente.tomomix.data.Backups
import com.fluorescente.tomomix.data.Paths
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
        data class Clean(val poop: Int) : Kind()
        data object Poop : Kind()
        data object Scold : Kind()
        data class Evolve(val from: TomoCharacter, val to: TomoCharacter) : Kind()
        data object BirthIntro : Kind()
        data object Confused : Kind()
        data object Burst : Kind()
        data class Depart(val c: TomoCharacter) : Kind()
        data object Poke : Kind()
    }

    val duration: Double
        get() = when (kind) {
            is Kind.Eat -> 0.4 + 0.5 * kind.bites
            Kind.Refuse -> 1.0
            Kind.Happy, Kind.Sad, is Kind.Clean, Kind.Burst -> 1.5
            Kind.Scold -> 2.3
            Kind.Confused -> 2.0
            is Kind.Medicine -> TomoFrogTiming.duration
            Kind.Poop -> 1.4
            Kind.Poke -> 0.6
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
    ) {
        sealed class Step {
            data class Showing(val index: Int) : Step()
            data class Input(val index: Int) : Step()
            data class Result(val score: Int, val reward: Int) : Step()
        }
    }

    enum class Prompt { playerName, petName }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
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
    var muted = false; private set
    var paused = false; private set
    var waitingForStar = false; private set
    var outdoors = false; private set
    var caughtStar: Pair<Double, Double>? = null; private set
    var caughtAt: Long? = null; private set
    var petName: String? = null; private set
    var parting: TomoCharacter? = null; private set
    var skyPanAt: Long? = null; private set
    var albumEntries: List<TomomixAlbum.Entry> = emptyList(); private set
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
        const val skyPanSeconds = 1.4
        const val idleClose = 3.0
        const val maxNameLength = 10
        const val widgetFrameInterval = 120_000L
        const val missedEvolutionReplay = 2 * 60 * 60 * 1000L

        var playerName: String?
            get() = com.fluorescente.tomomix.TomomixApp.instance.getSharedPreferences("tomomix", 0).getString("tomomix.playerName", null)
            set(v) { com.fluorescente.tomomix.TomomixApp.instance.getSharedPreferences("tomomix", 0).edit().putString("tomomix.playerName", v).apply() }

        private fun clean(name: String?) = (name ?: "").trim().take(maxNameLength)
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
        if (!waitingForStar || paused || prompt != null || caughtStar != null || isPanning) return
        val t = now / 1000.0
        for (lag in listOf(0.0, 0.12, 0.24, 0.36)) {
            val passing = TomoBirth.shootingStar(t - lag) ?: continue
            val at = TomoBirth.shootingStar(t)?.point ?: passing.point
            catchStar(at)
            return
        }
    }

    fun catchStar(point: Pair<Double, Double>) {
        if (!waitingForStar || caughtStar != null || paused || isPanning) return
        caughtStar = point
        caughtAt = now
        beep(Sound.fanfare)
        if (playerName == null) prompt = Prompt.playerName else launchStar()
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
        moment = TomoMoment(TomoMoment.Kind.BirthIntro, now - (TomoBirth.fallStart * 1000).toLong())
        caption = null
        skyPanAt = null
        if (parting != null) beepAfter(Sound.happy, fall + TomoBirth.partingJoyStart)
        save()
    }

    fun tapPet(): Boolean {
        if (paused || brain.phase != TomoBrain.Phase.alive || prompt != null || screen != Screen.Main ||
            activeMoment(now) != null || caption != null || !isContent) return false
        play(TomoMoment.Kind.Poke)
        beep(Sound.click)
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
        changed()
    }

    // ---- lifecycle ----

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
        if (moment == null && prompt == null && (t - lastInput) / 1000.0 >= idleClose) {
            when (screen) {
                is Screen.Food, is Screen.Lights, Screen.Status -> { screen = Screen.Main; cursor = null }
                Screen.Main -> if (cursor != null) cursor = null
                else -> {}
            }
        }
        if (outdoors && brain.phase == TomoBrain.Phase.alive && (brain.asleep || !brain.lightsOn)) outdoors = false
        if (brain.phase == TomoBrain.Phase.alive && petName == null && prompt == null && moment == null) prompt = Prompt.petName
        if (events.isNotEmpty() || t - lastSave > 30_000) save()
        if (t - lastWidgetFrame > widgetFrameInterval) publishFrame()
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
                if (live) {
                    play(TomoMoment.Kind.Evolve(e.from, e.to))
                    beep(Sound.fanfare)
                    evolutionShown = brain.evolvedAt
                }
            }
            TomoBrain.Event.Pooped -> if (live && moment == null) play(TomoMoment.Kind.Poop)
            is TomoBrain.Event.CallStarted -> if (live) {
                if (events.any { it == TomoBrain.Event.Born }) beepAfter(Sound.call, 1.6) else beep(Sound.call)
            }
            TomoBrain.Event.BecameOld -> say("Getting old")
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
        held += button
        lastInput = now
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

    private fun comboAC() {
        if (brain.phase == TomoBrain.Phase.departed) newStar()
        else if (screen == Screen.Main) {
            muted = !muted
            say(if (muted) "Sound off" else "Sound on")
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
            is Screen.Lights -> { brain.setLights(s.choice == 0); screen = Screen.Main; save() }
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
        lastInput = now
        if (paused || prompt != null || icon == Icon.attention || !brain.canCare) return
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
        lastInput = now
        if (paused || screen !is Screen.Food) return
        beep(Sound.click)
        screen = Screen.Food(if (snack) 1 else 0)
        giveFood(snack)
    }

    fun tapLights(on: Boolean) {
        lastInput = now
        if (paused || screen !is Screen.Lights) return
        beep(Sound.click)
        brain.setLights(on)
        screen = Screen.Main
        save(); changed()
    }

    fun tapGameSide(right: Boolean) {
        if (paused || screen !is Screen.Game) return
        beep(Sound.click)
        gameInput(right)
    }

    fun tapScreen() {
        lastInput = now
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
        if (brain.asleep && icon != Icon.light && icon != Icon.status && icon != Icon.album) { say("Shh… sleeping"); return }
        when (icon) {
            Icon.star -> {
                if (!canCatchNewStar) {
                    say(if (brain.character.stage == TomoCharacter.Stage.adult) "Not right now" else "When it's grown up")
                    return
                }
                outdoors = true
                screen = Screen.NewStar(0)
                return
            }
            Icon.album -> { albumEntries = TomomixAlbum.load(); screen = Screen.Album(0); return }
            Icon.food -> screen = Screen.Food(0)
            Icon.light -> screen = Screen.Lights(0)
            Icon.status -> screen = Screen.Status
            Icon.game -> if (brain.canPlay) startGame() else play(TomoMoment.Kind.Refuse)
            Icon.medicine -> when (brain.giveMedicine()) {
                TomoBrain.MedicineResult.notSick -> play(TomoMoment.Kind.Refuse)
                TomoBrain.MedicineResult.needsMore -> {
                    play(TomoMoment.Kind.Medicine(false)); beepAfter(Sound.toot, TomoFrogTiming.toot)
                }
                TomoBrain.MedicineResult.cured -> {
                    play(TomoMoment.Kind.Medicine(true))
                    beepAfter(Sound.toot, TomoFrogTiming.toot)
                    beepAfter(Sound.magic, TomoFrogTiming.toot + 0.5)
                    beepAfter(Sound.happy, TomoFrogTiming.toot + 0.7)
                }
            }
            Icon.clean -> {
                val poop = brain.poop
                brain.clean()
                play(TomoMoment.Kind.Clean(poop))
                if (poop > 0) happyAfterMoment = true
            }
            Icon.discipline -> if (brain.scold() == TomoBrain.DisciplineResult.scolded) {
                play(TomoMoment.Kind.Scold); beep(Sound.scary)
            } else play(TomoMoment.Kind.Confused)
            Icon.attention -> {}
        }
        save()
    }

    private fun giveFood(snack: Boolean) {
        val result = if (snack) brain.feedSnack() else brain.feedMeal()
        if (result == TomoBrain.FoodResult.ate) play(TomoMoment.Kind.Eat(snack, brain.character.params.bites))
        else play(TomoMoment.Kind.Refuse)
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
        if (brain.asleep) { say("Shh… sleeping"); return }
        if (!brain.lightsOn) { say("Lights are off"); return }
        outdoors = !outdoors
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

    fun turnAlbum(page: Int) {
        lastInput = now
        val pages = albumPages(albumEntries.size)
        screen = Screen.Album(((page % pages) + pages) % pages)
        changed()
    }

    private fun archive(farewell: TomomixAlbum.Entry.Farewell) {
        TomomixAlbum.add(brain, petName, farewell, simNow)
    }

    fun newStar() {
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
                delay(550)
                g = g.copy(lit = null)
                screen = Screen.Game(g); changed()
                delay(200)
            }
            screen = Screen.Game(g.copy(step = GameState.Step.Input(0))); changed()
            armIdleTimeout()
        }
    }

    private fun armIdleTimeout() {
        gameTask?.cancel()
        gameTask = scope.launch {
            delay((TomoRules.gameIdleSeconds * 1000).toLong())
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
                        screen = Screen.Game(g.copy(round = g.round + 1, sequence = g.sequence + Random.nextBoolean(), step = GameState.Step.Showing(0)))
                        runShowing()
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
        val reward = brain.finishGame(score)
        screen = Screen.Game(g.copy(step = GameState.Step.Result(score, reward), lit = null))
        beep(if (score == TomoRules.gameRounds) Sound.happy else if (reward > 0) Sound.okay else Sound.sad)
        save(); changed()
        gameTask = scope.launch {
            delay((TomoRules.gameResultSeconds * 1000).toLong())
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

    private fun say(text: String) {
        caption = text
        captionUntil = now + 2000
        changed()
    }

    private fun beep(s: Sound) { if (!muted) beeper.play(s) }
    private fun beepAfter(s: Sound, seconds: Double) { scope.launch { delay((seconds * 1000).toLong()); beep(s) } }

    fun save() {
        lastSave = now
        TomomixStore.write(saveFile())
    }

    private fun saveFile() = TomomixStore.SaveFile(brain, timeOffset, pausedAt, muted, waitingForStar, petName, outdoors, evolutionShown, parting)

    // ---- page controller ----

    override fun currentFrameBitmap(): Bitmap? = snapshot?.invoke(512)

    private fun publishFrame() {
        lastWidgetFrame = now
        val bmp = snapshot?.invoke(512) ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val out = Paths.frame(device.id)
                val tmp = File(out.path + ".tmp")
                FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                tmp.renameTo(out)
                com.fluorescente.tomomix.widget.TamaWidget.refresh()
            }
        }
    }

    override fun backupNow() {
        save()
        Backups.make(device.id, SaveBackup.Reason.MANUAL)
        _state.update { it.copy(message = "Backup saved.") }
    }

    override fun restore(backup: SaveBackup) {
        val wasRunning = isRunning
        if (wasRunning) disappear() else save()
        val album = TomomixAlbum.load()
        Backups.restore(device.id, backup)
        val restored = TomomixAlbum.load()
        TomomixStore.albumFile.delete()
        TomomixAlbum.merge(album, null)
        TomomixAlbum.merge(restored, TomomixStore.load()?.brain)
        reloadFromDisk()
        if (wasRunning) appear()
    }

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
        require(export != null && export.format == TomomixExport.FORMAT) { "This isn't a Tomomix save file." }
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
