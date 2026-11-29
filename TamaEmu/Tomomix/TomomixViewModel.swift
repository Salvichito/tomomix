import AVFoundation
import Foundation
import Observation
import os
import TamaCore
import UIKit
import UserNotifications

/// Drives one tomomix on screen: moves the brain forward with the clock,
/// turns A/B/C presses and taps into care actions, runs the Follow Me game,
/// and saves.
@MainActor
@Observable
final class TomomixViewModel {
    /// The 7 care icons (§2), the attention icon, then the new star (a
    /// grown-up only) and the album. `selectable` is A's order.
    enum Icon: Int, CaseIterable {
        case food, light, game, medicine, clean, status, discipline, attention, star, album
        static let selectable: [Icon] = [.food, .light, .game, .medicine, .star, .clean, .status, .discipline, .album]
    }

    enum Screen: Equatable {
        case main
        case food(choice: Int)      // 0 meal, 1 snack
        case lights(choice: Int)    // 0 on, 1 off
        case status
        case game(GameState)
        /// "Catch a new star?" out on the grass: 0 Yes, 1 No.
        case newStar(choice: Int)
        /// The album, open at this page.
        case album(page: Int)
    }

    struct GameState: Equatable {
        enum Step: Equatable {
            case showing(index: Int)    // tomomix shows sequence[index]
            case input(index: Int)      // waiting for the player's sequence[index]
            case result(score: Int, reward: Int)
        }
        /// true = right, false = left. Grows by one each round (§6).
        var sequence: [Bool]
        var round: Int
        var step: Step
        /// Direction currently lit on screen (shown or just pressed).
        var lit: Bool?
        /// The opening: a little tune while it hops for joy, before round 1.
        var intro = false
    }

    private(set) var brain: TomoBrain
    private(set) var screen: Screen = .main
    /// Highlighted care icon; nil = none (§2).
    private(set) var cursor: Icon?
    /// A short line under the tomomix, for things with no animation.
    private(set) var caption: String?
    /// The animation playing now, if any (Animations.md §4).
    private(set) var moment: TomoMoment?
    private(set) var muted: Bool
    private(set) var paused: Bool
    /// The starry night before a star is caught: nothing happens until
    /// the player taps a shooting star (§3).
    private(set) var waitingForStar: Bool
    /// Outside on the grass instead of in the room. B (with no icon
    /// highlighted) goes in and out; it always sleeps inside.
    private(set) var outdoors: Bool
    /// Where the caught star hangs (fractions of the screen) while the
    /// player types their name; it falls from there.
    private(set) var caughtStar: CGPoint?
    /// When it was caught: it glides from there up to `starHover`.
    private(set) var caughtAt: Date?
    /// The tomomix's name; "" when the player skipped naming it, nil when
    /// they haven't been asked yet.
    private(set) var petName: String?
    /// The grown-up that just got a new star: it watches the star land,
    /// hops for joy and goes off (drawn by the birth scene). Saved, so it
    /// still says goodbye if the app is closed and opened mid-way.
    private(set) var parting: TomoCharacter?
    /// When the view tilted up from the grass to the sky for a new star.
    private(set) var skyPanAt: Date?
    static let skyPanSeconds: TimeInterval = 1.4
    /// The album's tomomixis, read when it opens.
    private(set) var albumEntries: [TomomixAlbum.Entry] = []
    /// The last growing-up (its `brain.evolvedAt`) already shown or let
    /// go, so a missed one is replayed at most once.
    @ObservationIgnored private var evolutionShown: Date?
    /// A name question on screen, if any.
    enum Prompt { case playerName, petName }
    private(set) var prompt: Prompt?

    /// Simulated time = real time + offset (debug skips push it ahead).
    private var timeOffset: TimeInterval
    private var pausedAt: Date?
    private var captionUntil: Date?
    private var lastSave = Date()
    @ObservationIgnored fileprivate var lastWidgetFrame = Date.distantPast
    private var loop: Task<Void, Never>?
    private var gameTask: Task<Void, Never>?
    /// After eating (or refusing), the food menu comes back with the same
    /// choice selected once the animation ends or is skipped. Leaving the
    /// menu clears it, so opening Food again starts on Meal.
    private var foodChoiceAfterMoment: Int?
    /// Ends the eating moment on time so the menu returns without a gap.
    private var momentEndTask: Task<Void, Never>?
    private var held: Set<InputController.Button> = []
    private let beeper = TomoBeeper()
    /// For screenshots and video: the on-screen game screen (set by the view).
    @ObservationIgnored weak var captureView: UIView?

    init() {
        if let save = TomomixStore.load() {
            brain = save.brain
            timeOffset = 0
            muted = save.muted
            paused = false
            waitingForStar = false
            outdoors = false
            apply(save)
        } else {
            brain = TomoBrain(now: Date())
            timeOffset = 0
            pausedAt = nil
            muted = false
            paused = false
            waitingForStar = true
            petName = nil
            outdoors = true
        }
    }

    /// Takes on a save file's state (at launch, and after a restore or
    /// import).
    private func apply(_ save: TomomixStore.SaveFile) {
        brain = save.brain
        timeOffset = save.timeOffset
        pausedAt = save.pausedAt
        muted = save.muted
        paused = save.pausedAt != nil
        frozenAt = save.pausedAt != nil ? Date() : nil
        waitingForStar = save.waitingForStar ?? false
        petName = save.petName
        outdoors = save.outdoors ?? false
        evolutionShown = save.evolutionShown
        parting = brain.phase == .star ? save.parting : nil
        // Ended while the app was closed: it's remembered in the album.
        if brain.phase == .departed { archive(farewell: .ending) }
        // Older pauses and the old speed/skip tools left its clock off
        // the phone's time. Put it back in step without living or undoing
        // anything (a gap from the app being closed is still caught up).
        if pausedAt == nil, timeOffset != 0 {
            brain.shiftClock(by: -timeOffset)
            timeOffset = 0
        }
    }

    // MARK: - Names and the first star (§3)

    /// The player's own name, shared by every tomomix they raise; "" when
    /// they skipped the question, nil when it was never asked.
    nonisolated static var playerName: String? {
        get { UserDefaults.standard.string(forKey: "tomomix.playerName") }
        set { UserDefaults.standard.set(newValue, forKey: "tomomix.playerName") }
    }

    static let maxNameLength = 10

    /// The player tapped a shooting star at `point` (fractions of the screen).
    /// A tap anywhere or any button, while waiting: catches the shooting
    /// star flying by (or one that only just left).
    func catchPassingStar() {
        guard waitingForStar, !paused, prompt == nil, caughtStar == nil, !isPanning else { return }
        let t = Date().timeIntervalSinceReferenceDate
        for lag in [0, 0.12, 0.24, 0.36] {
            guard let passing = TomoBirthScene.shootingStar(at: t - lag) else { continue }
            catchStar(at: TomoBirthScene.shootingStar(at: t)?.point ?? passing.point)
            return
        }
    }

    /// The ending's "tap again to shoot a new star" shows until then.
    private(set) var endingHintUntil: Date?

    /// After the cleaning swoosh, hop for joy (only when there was poop).
    private var happyAfterMoment = false

    /// When the player last pressed or tapped something; menus and the
    /// highlighted icon close by themselves after `idleClose` without input.
    private var lastInput = Date()
    static let idleClose: TimeInterval = 3

    /// Still tilting up to the sky: no star to catch yet.
    private var isPanning: Bool {
        skyPanAt.map { Date().timeIntervalSince($0) < Self.skyPanSeconds } ?? false
    }

    func catchStar(at point: CGPoint) {
        guard waitingForStar, caughtStar == nil, !paused, !isPanning else { return }
        caughtStar = point
        caughtAt = Date()
        beep(.fanfare)
        if Self.playerName == nil {
            prompt = .playerName      // the star waits while they type
        } else {
            launchStar()
        }
    }

    func answerPlayerName(_ name: String?) {
        guard prompt == .playerName else { return }
        Self.playerName = Self.clean(name)
        prompt = nil
        launchStar()
    }

    func answerPetName(_ name: String?) {
        guard prompt == .petName else { return }
        petName = Self.clean(name)
        prompt = nil
        save()
    }

    /// Settings can rename either of them later.
    func rename(pet name: String) {
        petName = Self.clean(name)
        save()
    }

    func rename(player name: String) {
        Self.playerName = Self.clean(name)
    }

    func setMuted(_ value: Bool) {
        muted = value
        save()
    }

    private static func clean(_ name: String?) -> String {
        String((name ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(maxNameLength))
    }

    /// The name to show, or a stand-in.
    var displayName: String {
        if let petName, !petName.isEmpty { return petName }
        return "Tomomix"
    }

    /// The caught star falls: the birth intro, from the falling part on.
    private func launchStar() {
        waitingForStar = false
        outdoors = true                 // it's born where its star lands
        let fall = TomoRules.birthIntroSeconds - TomoBirthScene.fallStart
        brain = TomoBrain(now: simNow.addingTimeInterval(fall))
        moment = TomoMoment(.birthIntro, at: Date().addingTimeInterval(-TomoBirthScene.fallStart))
        caption = nil
        skyPanAt = nil
        // The grown-up watching it land hops for joy.
        if parting != nil { beep(.happy, after: fall + TomoBirthScene.partingJoy.lowerBound) }
        save()
    }

    /// A tap on the tomomix itself: a little surprised hop, only when it's
    /// fine (not asleep, sick, calling, misbehaving or about to need
    /// something). Returns false when the tap should do the usual thing.
    func tapPet() -> Bool {
        guard !paused, brain.phase == .alive, prompt == nil, screen == .main,
              activeMoment(at: Date()) == nil, caption == nil, isContent else { return false }
        play(.poke)
        beep(.click)
        return true
    }

    /// Nothing wrong and nothing about to be: no thought bubble either.
    var isContent: Bool {
        !brain.asleep && !brain.sick && !brain.needsCare
            && brain.hunger > 1 && brain.happiness > 1
    }

    /// The moment still playing at `date`, if any.
    func activeMoment(at date: Date) -> TomoMoment? {
        guard let moment else { return nil }
        // After eating, the food menu comes back: hold the last frame
        // until it does, so the normal pose never flashes in between.
        if moment.isOver(at: date), foodChoiceAfterMoment == nil { return nil }
        return moment
    }

    private func play(_ kind: TomoMoment.Kind) {
        moment = TomoMoment(kind)
        caption = nil
        captionUntil = nil
    }

    var simNow: Date { simTime(at: Date()) }

    func simTime(at date: Date) -> Date { pausedAt ?? date.addingTimeInterval(timeOffset) }

    // MARK: - Running

    /// True while this page is on screen and its clock runs.
    private(set) var isRunning = false

    func start() {
        guard loop == nil else { return }
        isRunning = true
        // On screen, it beeps for itself: no notifications needed.
        TomomixNotifications.cancel()
        NotificationScheduler.requestAuthorizationIfNeeded()
        beeper.start()
        tick()
        loop = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(250))
                self?.tick()
            }
        }
    }

    func stop() {
        loop?.cancel()
        loop = nil
        isRunning = false
        gameTask?.cancel()
        gameTask = nil
        if case .game = screen { screen = .main }
        beeper.stop()
        publishWidgetFrame()
        save()
        // Rides on this save, at most hourly (see SavePaths.makeBackup):
        // nothing runs in the background for it.
        SavePaths(device: DeviceCatalog.tomomix).makeBackup(reason: .automatic)
        // Off screen (another page, or the app closed): tell the phone
        // when it will call next, so iOS can notify without the app
        // having to run in the background.
        TomomixNotifications.schedule(for: saveFile)
    }

    private func tick() {
        let now = Date()
        let before = brain.clock
        // The sky waits for the player: no clock until a star is caught.
        let events = waitingForStar ? [] : brain.advance(to: simNow)
        let lived = brain.clock.timeIntervalSince(before)
        // Only animate what happened just now, not a long catch-up after
        // the app was closed.
        handle(events, live: lived <= 180)
        if !paused, let m = moment, m.isOver(at: now) { endMoment() }
        replayMissedEvolution()
        beeper.idleTick()
        if let until = captionUntil, now >= until { caption = nil; captionUntil = nil }
        if case .game = screen, !brain.canPlay { endGameEarly() }
        if !brain.canCare, screen != .main { screen = .main; cursor = nil }
        // Left alone: an open menu (food, light, status) closes and the
        // highlighted icon goes back to none. Games and animations wait.
        if moment == nil, prompt == nil, now.timeIntervalSince(lastInput) >= Self.idleClose {
            switch screen {
            case .food, .lights, .status: screen = .main; cursor = nil
            case .newStar, .album: break             // closed by the player
            case .main where cursor != nil: cursor = nil
            default: break
            }
        }
        // Sleeping (or lights out) always happens in the room.
        if outdoors, brain.phase == .alive, brain.asleep || !brain.lightsOn { outdoors = false }
        // Born while the app was closed: ask its name once it's on screen.
        if brain.phase == .alive, petName == nil, prompt == nil, moment == nil { prompt = .petName }
        if !events.isEmpty || now.timeIntervalSince(lastSave) > 30 { save() }
        if now.timeIntervalSince(lastWidgetFrame) > Self.widgetFrameInterval { publishWidgetFrame() }
    }

    /// Grew up while the app was closed: opened within this long, the
    /// player still gets to watch it happen instead of finding it changed.
    static let missedEvolutionReplay: TimeInterval = 2 * 60 * 60

    /// Works from the save rather than from catch-up events, because a
    /// background refresh may have played those minutes already. Each
    /// change is handled once (`evolutionShown`): replayed when the page
    /// opens within the window, awake and alive (an evolution that cuts to
    /// it asleep looks wrong), otherwise just left as it is.
    private func replayMissedEvolution() {
        guard let at = brain.evolvedAt, at != evolutionShown, let from = brain.evolvedFrom,
              moment == nil, !paused, !waitingForStar else { return }
        evolutionShown = at
        guard brain.phase == .alive, !brain.asleep,
              brain.clock.timeIntervalSince(at) <= Self.missedEvolutionReplay else { return }
        foodChoiceAfterMoment = nil
        play(.evolve(from: from, to: brain.character))
        beep(.fanfare)
    }

    private func handle(_ events: [TomoBrain.Event], live: Bool) {
        for event in events {
            switch event {
            case .born:
                parting = nil
                outdoors = false                // stars always hatch into the room
                if live { play(.burst) }
                beep(.birth)
            case .evolved(let from, let to):
                foodChoiceAfterMoment = nil
                if live {
                    play(.evolve(from: from, to: to))
                    beep(.fanfare)
                    evolutionShown = brain.evolvedAt
                }
            case .pooped:
                if live, moment == nil { play(.poop) }
            case .callStarted:
                // Just born: let the birth tune play out before the first call.
                guard live else { break }
                let justBorn = events.contains { if case .born = $0 { true } else { false } }
                if justBorn { beep(.call, after: 1.6) } else { beep(.call) }
            case .becameOld:
                say("Getting old")
            case .departed:
                archive(farewell: .ending)
                foodChoiceAfterMoment = nil
                gameTask?.cancel()
                screen = .main
                cursor = nil
                if live { play(.depart(brain.character)) }
                beep(.farewell)
            default:
                break
            }
        }
    }

    // MARK: - Buttons (§2)

    func press(_ button: InputController.Button) {
        held.insert(button)
        lastInput = Date()
        // Waiting for a star: any button catches the one flying by.
        if waitingForStar {
            catchPassingStar()
            return
        }
        guard !paused, prompt == nil, !waitingForStar else { return }
        if held.contains(.a) && held.contains(.c) {
            comboAC()
            return
        }
        beep(.click)
        if foodChoiceAfterMoment != nil, activeMoment(at: Date()) != nil {
            // Eating: C leaves the food menu, A or B skip back to it.
            if button == .c { foodChoiceAfterMoment = nil }
            endMoment()
            return
        }
        switch button {
        case .a: pressA()
        case .b: pressB()
        case .c: pressC()
        default: break
        }
    }

    func release(_ button: InputController.Button) {
        held.remove(button)
    }

    private func comboAC() {
        if brain.phase == .departed {
            newStar()
        } else if case .main = screen {
            muted.toggle()                                 // §2: sound on/off
            say(muted ? "Sound off" : "Sound on")
            save()
        }
    }

    private func pressA() {
        switch screen {
        case .main:
            guard brain.canCare, !isStarOrDeparted else { return }
            let list = Icon.selectable
            if let current = cursor, let i = list.firstIndex(of: current) {
                cursor = list[(i + 1) % list.count]
            } else {
                cursor = list[0]
            }
        case .food(let c): screen = .food(choice: 1 - c)
        case .lights(let c): screen = .lights(choice: 1 - c)
        case .status: screen = .main
        case .game: gameInput(right: false)
        case .newStar(let c): screen = .newStar(choice: 1 - c)
        case .album(let page): turnAlbum(to: page + 1)
        }
    }

    private func pressB() {
        switch screen {
        case .main:
            if let cursor { open(cursor) } else { toggleOutdoors() }
        case .food(let c): giveFood(snack: c == 1)
        case .lights(let c): brain.setLights(on: c == 0); screen = .main; save()
        case .status: screen = .main
        case .game: gameInput(right: true)
        case .newStar(let c): answerNewStar(yes: c == 0)
        case .album(let page): turnAlbum(to: page + 1)
        }
    }

    private func pressC() {
        switch screen {
        case .main: cursor = nil
        case .game: quitGame()
        default: screen = .main
        }
    }

    // MARK: - Taps (§2 hidden shortcuts)

    /// Tapping an icon opens it. Tapping the icon whose screen is already
    /// open closes it again; tapping a different one jumps straight there.
    func tapIcon(_ icon: Icon) {
        lastInput = Date()
        guard !paused, prompt == nil, icon != .attention, brain.canCare else { return }
        foodChoiceAfterMoment = nil
        if let open = openIcon {
            beep(.click)
            if open == icon {
                if case .game = screen { quitGame() } else { screen = .main }
                return
            }
            if case .game = screen { return }   // finish or quit the game first
            screen = .main
        } else {
            beep(.click)
        }
        cursor = icon
        open(icon)
    }

    /// Which icon the current screen belongs to; nil on the main screen.
    private var openIcon: Icon? {
        switch screen {
        case .main: return nil
        case .food: return .food
        case .lights: return .light
        case .status: return .status
        case .game: return .game
        case .newStar: return .star
        case .album: return .album
        }
    }

    func tapFood(snack: Bool) {
        lastInput = Date()
        guard !paused, case .food = screen else { return }
        beep(.click)
        screen = .food(choice: snack ? 1 : 0)
        giveFood(snack: snack)
    }

    func tapLights(on: Bool) {
        lastInput = Date()
        guard !paused, case .lights = screen else { return }
        beep(.click)
        brain.setLights(on: on)
        screen = .main
        save()
    }

    /// Follow Me: tap the left or right half of the screen (§6).
    func tapGameSide(right: Bool) {
        guard !paused, case .game = screen else { return }
        beep(.click)
        gameInput(right: right)
    }

    /// Tap on the screen itself (not an icon or menu item): skips what's
    /// playing or closes what can be closed, so players can move on
    /// quickly (§2). Never skips a real wait (the star's 30 seconds) or
    /// the game's sequence.
    func tapScreen() {
        lastInput = Date()
        if paused {
            togglePause()          // tap to resume, like the other Tamas
            return
        }
        if prompt != nil || waitingForStar { return }
        if activeMoment(at: Date()) != nil {
            endMoment()
            return
        }
        if caption != nil {
            caption = nil
            captionUntil = nil
            return
        }
        // The ending: a tap shows "tap again to shoot a new star" for 2
        // seconds; a second tap while it shows starts a new star.
        if brain.phase == .departed {
            if let until = endingHintUntil, Date() < until {
                endingHintUntil = nil
                newStar()
            } else {
                endingHintUntil = Date().addingTimeInterval(2)
            }
            return
        }
        switch screen {
        case .status, .food, .lights, .newStar, .album:
            screen = .main
        case .game(let g):
            if case .result = g.step { screen = .main }
        case .main:
            // Off the tomomix, on the main screen: out to the grass, or back in.
            cursor = nil
            toggleOutdoors()
        }
    }

    // MARK: - Care actions

    private var isStarOrDeparted: Bool { brain.phase != .alive }

    private func open(_ icon: Icon) {
        guard brain.canCare else { return }
        if brain.asleep, icon != .light, icon != .status, icon != .album { say("Shh… sleeping"); return }   // §2
        switch icon {
        case .star:
            guard canCatchNewStar else {
                say(brain.character.stage == .adult ? "Not right now" : "When it's grown up")
                return
            }
            // Out to the grass, under the sky, to ask.
            outdoors = true
            screen = .newStar(choice: 0)
            return
        case .album:
            albumEntries = TomomixAlbum.load()
            screen = .album(page: 0)
            return
        case .food: screen = .food(choice: 0)
        case .light: screen = .lights(choice: 0)      // always starts on "On", like food
        case .status: screen = .status
        case .game:
            if brain.canPlay { startGame() } else { play(.refuse) }
        case .medicine:
            switch brain.giveMedicine() {
            case .notSick: play(.refuse)          // "no", like refusing food
            case .needsMore:
                play(.medicine(cured: false))
                beep(.toot, after: TomoFrog.toot)
            case .cured:
                play(.medicine(cured: true))
                beep(.toot, after: TomoFrog.toot)          // the frog's toot…
                beep(.magic, after: TomoFrog.toot + 0.5)   // …the cure works…
                beep(.happy, after: TomoFrog.toot + 0.7)   // …and it hops for joy
            }
        case .clean:
            // The sweep plays even with nothing to clean: it's fun to
            // watch (§10).
            let poop = brain.poop
            _ = brain.clean()
            play(.clean(poop: poop))
            // Cleaned up: once the swoosh has gone, it hops for joy.
            if poop > 0 { happyAfterMoment = true }
        case .discipline:
            // Scolded for nothing: sad and confused, no words.
            if brain.scold() == .scolded { play(.scold); beep(.scary) } else { play(.confused) }
        case .attention:
            break
        }
        save()
    }

    private func giveFood(snack: Bool) {
        let result = snack ? brain.feedSnack() : brain.feedMeal()
        if result == .ate {
            play(.eat(snack: snack, bites: brain.character.params.bites))
        } else {
            play(.refuse)
        }
        // The scene shows the eating; the menu comes back afterwards,
        // right when the animation ends (not at the next clock tick).
        screen = .main
        foodChoiceAfterMoment = snack ? 1 : 0
        if let m = moment {
            momentEndTask?.cancel()
            momentEndTask = Task { [weak self] in
                try? await Task.sleep(for: .seconds(m.duration))
                guard !Task.isCancelled, let self, self.moment?.start == m.start, !self.paused else { return }
                self.endMoment()
            }
        }
        save()
    }

    /// B with no icon highlighted: out to the grass, or back inside.
    private func toggleOutdoors() {
        guard brain.phase == .alive, moment == nil || activeMoment(at: Date()) == nil else { return }
        if brain.asleep { say("Shh… sleeping"); return }
        if !brain.lightsOn { say("Lights are off"); return }
        outdoors.toggle()
        save()
    }

    /// The animation finished or was skipped.
    private func endMoment() {
        moment = nil
        lastInput = Date()            // a menu coming back gets its full time
        if happyAfterMoment {
            happyAfterMoment = false
            if brain.canCare, !brain.asleep {
                play(.happy)
                beep(.happy)
                return
            }
        }
        if let choice = foodChoiceAfterMoment {
            foodChoiceAfterMoment = nil
            if brain.canCare, !brain.asleep, screen == .main { screen = .food(choice: choice) }
        }
    }

    // MARK: - A new star for a grown-up, and the album

    /// A grown-up that's well, awake, with the light on, can be given a
    /// new star: it goes off happily and a new tomomix is born.
    var canCatchNewStar: Bool {
        return brain.canCare && brain.character.stage == .adult && !brain.asleep && !brain.sick
            && brain.lightsOn && !brain.misbehaving
    }


    func tapNewStarAnswer(yes: Bool) {
        lastInput = Date()
        guard !paused, case .newStar = screen else { return }
        beep(.click)
        answerNewStar(yes: yes)
    }

    private func answerNewStar(yes: Bool) {
        screen = .main
        cursor = nil
        guard yes, canCatchNewStar else { return }
        // Into the album first, so nothing is lost whatever happens next.
        archive(farewell: .newStar)
        let leaving = brain.character
        newStar()
        parting = leaving
        skyPanAt = Date()
        save()
    }

    func turnAlbum(to page: Int) {
        lastInput = Date()
        let pages = TomoAlbumView.pages(albumEntries.count)
        screen = .album(page: (page % pages + pages) % pages)
    }

    /// Puts this tomomix in the album (once; later calls do nothing).
    private func archive(farewell: TomomixAlbum.Entry.Farewell) {
        TomomixAlbum.add(brain, name: petName, farewell: farewell, at: simNow)
    }

    func newStar() {
        // Ended, or a grown-up let go from the ⋯ menu: kept in the album.
        if brain.phase == .departed {
            archive(farewell: .ending)
        } else if brain.phase == .alive, brain.character.stage == .adult {
            archive(farewell: .newStar)
        }
        parting = nil
        skyPanAt = nil
        save()
        SavePaths(device: DeviceCatalog.tomomix).makeBackup(reason: .beforeNewStar)
        gameTask?.cancel()
        foodChoiceAfterMoment = nil
        // Back to the starry night: the next star is the player's to catch.
        brain = TomoBrain(now: simNow)
        waitingForStar = true
        caughtStar = nil
        caughtAt = nil
        petName = nil
        outdoors = true
        prompt = nil
        moment = nil
        caption = nil
        screen = .main
        cursor = nil
        save()
    }

    // MARK: - Follow Me (§6)

    private func startGame() {
        var rng = SystemRandomNumberGenerator()
        screen = .game(GameState(sequence: [Bool.random(using: &rng)], round: 1, step: .showing(index: 0), lit: nil, intro: true))
        beep(.gameStart)
        gameTask?.cancel()
        gameTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(1.4))
            guard !Task.isCancelled, let self, case .game(var g) = self.screen else { return }
            g.intro = false
            self.screen = .game(g)
            self.runShowing()
        }
    }

    /// Plays the sequence for this round, then waits for input.
    private func runShowing() {
        gameTask?.cancel()
        gameTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(700))
            guard let self, case .game(var g) = self.screen else { return }
            for i in g.sequence.indices {
                if Task.isCancelled { return }
                g.step = .showing(index: i)
                g.lit = g.sequence[i]
                self.screen = .game(g)
                self.beep(g.sequence[i] ? .right : .left)
                try? await Task.sleep(for: .milliseconds(550))
                g.lit = nil
                self.screen = .game(g)
                try? await Task.sleep(for: .milliseconds(200))
            }
            if Task.isCancelled { return }
            g.step = .input(index: 0)
            self.screen = .game(g)
            self.armIdleTimeout()
        }
    }

    /// §6: no press for 5 seconds counts as a wrong direction.
    private func armIdleTimeout() {
        gameTask?.cancel()
        gameTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(TomoRules.gameIdleSeconds))
            if Task.isCancelled { return }
            self?.gameOver()
        }
    }

    private func gameInput(right: Bool) {
        guard case .game(var g) = screen else { return }
        switch g.step {
        case .input(let index):
            g.lit = right
            beep(right ? .right : .left)
            if g.sequence[index] != right {
                screen = .game(g)
                gameOver()
                return
            }
            if index + 1 < g.sequence.count {
                g.step = .input(index: index + 1)
                screen = .game(g)
                armIdleTimeout()
            } else if g.round == TomoRules.gameRounds {
                screen = .game(g)
                finishGame(score: TomoRules.gameRounds)
            } else {
                // Round complete: add one direction and show it again.
                g.round += 1
                g.sequence.append(Bool.random())
                g.step = .showing(index: 0)
                screen = .game(g)
                runShowing()
            }
        case .result:
            screen = .main
        case .showing:
            break
        }
    }

    /// A wrong direction (or timeout) ends the game: score = rounds completed.
    private func gameOver() {
        guard case .game(let g) = screen else { return }
        finishGame(score: g.round - 1)
    }

    private func finishGame(score: Int) {
        gameTask?.cancel()
        guard case .game(var g) = screen else { return }
        let reward = brain.finishGame(score: score)
        g.step = .result(score: score, reward: reward)
        g.lit = nil
        screen = .game(g)
        // Perfect: the happy chime. Lost (no happiness won): the sad one.
        // Anything in between: a plain "okay" tune.
        beep(score == TomoRules.gameRounds ? .happy : reward > 0 ? .okay : .sad)
        save()
        // The result closes by itself after a moment (§6); a tap or a
        // button closes it sooner.
        gameTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(TomoRules.gameResultSeconds))
            guard !Task.isCancelled, let self, case .game(let g) = self.screen, case .result = g.step else { return }
            self.screen = .main
        }
    }

    /// C during the game: no reward, no weight (§6).
    private func quitGame() {
        gameTask?.cancel()
        screen = .main
    }

    private func endGameEarly() {
        gameTask?.cancel()
        screen = .main
    }

    // MARK: - Settings

    /// Settings → Notifications changed. Off: drop any pending calls now.
    /// On: they're scheduled as usual the next time the page goes off screen.
    func refreshNotifications() {
        if !TomoCareSettings.notifications { TomomixNotifications.cancel() }
    }

    /// Pause freezes everything (§16): the clock, the tomomix mid-pose,
    /// any animation. Care is blocked until it resumes.
    func togglePause() {
        if paused {
            // Back to the phone's real time (the sky, bedtime), but the paused
            // stretch never happened for the tomomix: it simply skips it.
            pausedAt = nil
            brain.skipPause(to: simNow)
            // Pick the animation up exactly where it stopped.
            if let m = moment, let frozen = frozenAt {
                moment = TomoMoment(m.kind, at: m.start.addingTimeInterval(Date().timeIntervalSince(frozen)))
            }
            frozenAt = nil
        } else {
            pausedAt = simNow
            frozenAt = Date()
            gameTask?.cancel()
            if case .game = screen { screen = .main }
        }
        paused.toggle()
        save()
    }

    /// Real time the screen froze at while paused; the scene draws this
    /// instant instead of the clock, so nothing moves.
    private(set) var frozenAt: Date?

    // MARK: - Feedback

    private func say(_ text: String) {
        caption = text
        captionUntil = Date().addingTimeInterval(2)
    }

    private func beep(_ sound: TomoBeeper.Sound) {
        guard !muted else { return }
        beeper.play(sound)
    }

    /// A sound a moment later (e.g. the happy chime once a cure has sunk in).
    private func beep(_ sound: TomoBeeper.Sound, after seconds: Double) {
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(seconds))
            self?.beep(sound)
        }
    }

    // MARK: - Saving

    func save() {
        lastSave = Date()
        TomomixStore.write(saveFile)
    }

    private var saveFile: TomomixStore.SaveFile {
        TomomixStore.SaveFile(brain: brain, timeOffset: timeOffset, pausedAt: pausedAt, muted: muted,
                              waitingForStar: waitingForStar, petName: petName, outdoors: outdoors,
                              evolutionShown: evolutionShown, parting: parting)
    }
}

// MARK: - Widget, backups, export and import

extension TomomixViewModel: SaveBackupHost {
    /// How often the widget's picture is refreshed while the page is on
    /// screen (it's also refreshed whenever the page leaves the screen).
    static let widgetFrameInterval: TimeInterval = 120

    /// Hands the home-screen widget (and the backup list's preview) the
    /// game screen as it looks right now. Does nothing while the page
    /// isn't on screen, since there is nothing to draw from.
    func publishWidgetFrame() {
        lastWidgetFrame = Date()
        guard let frame = recordingFrame(side: 512) else { return }
        WidgetSharedState.publish(image: frame, device: DeviceCatalog.tomomix)
    }

    func backupNow() {
        save()
        SavePaths(device: DeviceCatalog.tomomix).makeBackup(reason: .manual)
    }

    /// Puts a backup back. Like the other pets, it carries on from the
    /// moment of the backup with no time owed: the hours since then are
    /// skipped, not lived (an old backup would otherwise come back to a
    /// pile of neglect).
    func restoreBackup(_ backup: SaveBackup) throws {
        let wasRunning = isRunning
        if wasRunning { stop() } else { save() }
        defer { if wasRunning { start() } }
        // The album is history: a restore adds the backup's entries to
        // today's album instead of rolling it back.
        let album = TomomixAlbum.load()
        try SavePaths(device: DeviceCatalog.tomomix).restore(backup)
        let restored = TomomixAlbum.load()
        try? FileManager.default.removeItem(at: TomomixAlbum.url)
        TomomixAlbum.merge(album, alive: nil)
        TomomixAlbum.merge(restored, alive: TomomixStore.load()?.brain)
        reloadFromDisk()
    }

    /// A copy of the save as one `.tomomix` file, for the "save to Files"
    /// sheet. Never the live file: that sheet moves what it's given.
    func prepareExportURL() -> URL? {
        save()
        let export = TomomixExport(save: saveFile, playerName: Self.playerName, album: TomomixAlbum.load())
        guard let data = try? JSONEncoder().encode(export) else { return nil }
        let fm = FileManager.default
        let folder = fm.temporaryDirectory.appendingPathComponent("TomomixExport", isDirectory: true)
        try? fm.removeItem(at: folder)
        let stamp = Date().formatted(.iso8601.year().month().day().dateSeparator(.dash))
        let pet = (petName?.isEmpty == false ? petName! : "Tomomix")
        let name = "\(pet) \(stamp)".replacingOccurrences(of: "/", with: "-")
        let url = folder.appendingPathComponent(name).appendingPathExtension(TomomixExport.fileExtension)
        do {
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            try data.write(to: url, options: .atomic)
            return url
        } catch {
            return nil
        }
    }

    /// Replaces the tomomix with an exported one. The current one is
    /// backed up first, so an import can be undone from Backups. Like a
    /// restore, the time since the export is skipped, not lived.
    func importSave(from url: URL) throws {
        let accessing = url.startAccessingSecurityScopedResource()
        defer { if accessing { url.stopAccessingSecurityScopedResource() } }
        // Read and check the whole file before touching anything.
        guard let export = try? JSONDecoder().decode(TomomixExport.self, from: Data(contentsOf: url)),
              export.format == TomomixExport.formatName else {
            throw TomomixExport.Failure("This isn't a Tomomix save file.")
        }
        let wasRunning = isRunning
        if wasRunning { stop() } else { save() }
        defer { if wasRunning { start() } }
        SavePaths(device: DeviceCatalog.tomomix).makeBackup(reason: .beforeImport)
        TomomixStore.write(export.save)
        if let player = export.playerName, Self.playerName == nil { Self.playerName = player }
        TomomixAlbum.merge(export.album ?? [], alive: export.save.brain)
        reloadFromDisk()
    }

    /// Takes on whatever is in the save file now, after a restore or an
    /// import, and lines its clock up with now without living the gap.
    private func reloadFromDisk() {
        guard let file = TomomixStore.load() else { return }
        apply(file)
        if pausedAt == nil, !waitingForStar { brain.skipPause(to: simNow) }
        screen = .main
        cursor = nil
        moment = nil
        prompt = nil
        caption = nil
        caughtStar = nil
        caughtAt = nil
        foodChoiceAfterMoment = nil
        save()
    }
}

/// A tomomix as one file the player can keep or move to another phone.
struct TomomixExport: Codable {
    static let fileExtension = "tomomix"
    static let formatName = "tomomix-save"

    var format = TomomixExport.formatName
    var version = 1
    var save: TomomixStore.SaveFile
    /// The player's own name, so a move to a new phone keeps it too.
    var playerName: String?
    /// The album, merged into the one on the phone it's imported on
    /// (missing in files exported before the album existed).
    var album: [TomomixAlbum.Entry]?

    struct Failure: LocalizedError {
        let message: String
        init(_ message: String) { self.message = message }
        var errorDescription: String? { message }
    }
}

// MARK: - Gallery lifecycle

extension TomomixViewModel {
    /// The gallery shows this page: run the clock and the scene.
    func resumeIfNeeded() { start() }
    /// The page left the screen or the app went to the background.
    func stopEngine() { stop() }
}

/// The tomomix's save file, readable without a view model, so the
/// gallery can tell whether one exists and the background refresh can
/// move it forward while the app is closed.
enum TomomixStore {
    struct SaveFile: Codable {
        var brain: TomoBrain
        var timeOffset: TimeInterval
        var pausedAt: Date?
        var muted: Bool
        /// Optional so saves from before these existed still load.
        var waitingForStar: Bool?
        var petName: String?
        var outdoors: Bool?
        var evolutionShown: Date?
        var parting: TomoCharacter?
    }

    static var saveURL: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Tomomix", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("tomomix.json")
    }

    static var exists: Bool { FileManager.default.fileExists(atPath: saveURL.path) }

    static func load() -> SaveFile? {
        guard let data = try? Data(contentsOf: saveURL) else { return nil }
        return try? JSONDecoder().decode(SaveFile.self, from: data)
    }

    static func write(_ file: SaveFile) {
        if let data = try? JSONEncoder().encode(file) {
            try? data.write(to: saveURL, options: .atomic)
        }
    }

    static func remove() {
        try? FileManager.default.removeItem(at: saveURL)
    }

    /// Set when the player deletes their tomomix, so it isn't recreated
    /// on the next launch just because no ROM is imported.
    static var removedByPlayer: Bool {
        get { UserDefaults.standard.bool(forKey: "tomomix.removedByPlayer") }
        set { UserDefaults.standard.set(newValue, forKey: "tomomix.removedByPlayer") }
    }

    /// Background refresh: plays the minutes since the last save and
    /// saves. Returns true when the tomomix started calling meanwhile.
    static func catchUp(now: Date = Date()) -> Bool {
        guard var file = load(), file.pausedAt == nil, file.waitingForStar != true else { return false }
        let events = file.brain.advance(to: now.addingTimeInterval(file.timeOffset))
        write(file)
        return events.contains { if case .callStarted = $0 { return true } else { return false } }
    }
}

/// Tomomix's notifications. Its rules have no randomness the player can't
/// replay (the random generator is saved with it), so with no one caring
/// for it, the app can work out exactly when it will call next. When its
/// page leaves the screen, those calls are handed to iOS as timed
/// notifications, which iOS delivers on its own: no background running,
/// no battery cost. They're cancelled as soon as the page is back.
enum TomomixNotifications {
    private static let prefix = "tomomix-call-"
    /// How far ahead to look, and at most how many to hand over (iOS
    /// keeps 64 pending per app, shared with the other Tamas' reminders).
    private static let lookAheadMinutes = 48 * 60
    private static let maxScheduled = 20
    /// iOS's notification calls wait on a system service that can be
    /// slow to answer (a freshly started phone or Simulator froze the
    /// screen on it), so they all run here, in order, off the main thread.
    private static let queue = DispatchQueue(label: "tomomix.notifications", qos: .utility)

    static func schedule(for file: TomomixStore.SaveFile, now: Date = Date()) {
        queue.async { scheduleNow(for: file, now: now) }
    }

    static func cancel() {
        queue.async { cancelNow() }
    }

    private static func scheduleNow(for file: TomomixStore.SaveFile, now: Date) {
        cancelNow()
        guard TomoCareSettings.notifications, file.pausedAt == nil, file.waitingForStar != true else { return }
        let pet = file.petName.flatMap { $0.isEmpty ? nil : $0 }
        let player = TomomixViewModel.playerName.flatMap { $0.isEmpty ? nil : $0 }
        var brain = file.brain
        let simNow = now.addingTimeInterval(file.timeOffset)
        brain.advance(to: simNow)

        var calls: [(Date, TomoBrain.CallKind)] = []
        var minute = 1
        while minute <= lookAheadMinutes, calls.count < maxScheduled, brain.phase != .departed {
            for event in brain.advance(to: simNow.addingTimeInterval(Double(minute) * 60)) {
                if case .callStarted(let kind) = event {
                    // Back from the tomomix's clock to the phone's.
                    calls.append((brain.clock.addingTimeInterval(-file.timeOffset), kind))
                }
            }
            minute += 1
        }
        let growUp = nextGrowUp(from: file.brain, simNow: simNow, timeOffset: file.timeOffset)

        let center = UNUserNotificationCenter.current()
        // Each kind takes its messages in turn, from a random start, so
        // the same one never shows twice in a row.
        var turn = [TomoBrain.CallKind: Int]()
        let start = Int.random(in: 0..<6)
        for (index, call) in calls.enumerated() {
            let wait = call.0.timeIntervalSince(now)
            guard wait >= 1 else { continue }
            let content = UNMutableNotificationContent()
            content.title = pet ?? "Tomomix"
            let n = turn[call.1, default: start]
            turn[call.1] = n + 1
            content.body = message(for: call.1, turn: n, pet: pet, player: player)
            content.sound = .default
            content.userInfo = [NotificationScheduler.deviceIDKey: DeviceCatalog.tomomix.id]
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: wait, repeats: false)
            center.add(UNNotificationRequest(identifier: "\(prefix)\(index)", content: content, trigger: trigger))
        }

        if let growUp, case let wait = growUp.0.timeIntervalSince(now), wait >= 1 {
            let content = UNMutableNotificationContent()
            content.title = pet ?? "Tomomix"
            content.body = growUpMessage(to: growUp.1, pet: pet, player: player)
            content.sound = .default
            content.userInfo = [NotificationScheduler.deviceIDKey: DeviceCatalog.tomomix.id]
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: wait, repeats: false)
            center.add(UNNotificationRequest(identifier: growID, content: content, trigger: trigger))
        }
    }

    private static let growID = "tomomix-grow"

    /// When it next grows up, on the phone's clock, within the look-ahead.
    /// Growing up runs on awake time alone (§11), so the moment is known
    /// ahead, but the call look-ahead above gives no care and a neglected
    /// tomomix can depart before it gets there. So this plays its own copy
    /// that's looked after every minute. Only the next change is reported:
    /// who it becomes, and so how long the stage after lasts, depends on
    /// the real care to come, which is also why the message never names
    /// the new character.
    static func nextGrowUp(from start: TomoBrain, simNow: Date, timeOffset: TimeInterval) -> (Date, TomoCharacter.Stage)? {
        var brain = start
        brain.advance(to: simNow)
        for minute in 1...lookAheadMinutes {
            guard brain.phase != .departed else { return nil }
            for event in brain.advance(to: simNow.addingTimeInterval(Double(minute) * 60)) {
                if case .evolved(_, let to) = event {
                    return (brain.clock.addingTimeInterval(-timeOffset), to.stage)
                }
            }
            if brain.misbehaving { _ = brain.scold() }
            while brain.hunger < TomoRules.maxLevel, brain.feedMeal() == .ate {}
            while brain.happiness < TomoRules.maxLevel, brain.feedSnack() == .ate {}
            if brain.poop > 0 { _ = brain.clean() }
            if brain.sick { _ = brain.giveMedicine() }
            if brain.asleep && brain.lightsOn { brain.setLights(on: false) }
        }
        return nil
    }

    private static func cancelNow() {
        UNUserNotificationCenter.current().removePendingNotificationRequests(
            withIdentifiers: (0..<maxScheduled).map { "\(prefix)\($0)" } + [growID]
        )
    }

    /// It grew up. Says which stage it reached, never which character.
    static func growUpMessage(to stage: TomoCharacter.Stage, pet: String?, player: String?) -> String {
        let it = pet ?? "Your tomomix"
        let you = player.map { ", \($0)" } ?? ""
        switch stage {
        case .baby: return "\(it) is here\(you)!"
        case .child: return "\(it) isn't a baby anymore! Come see who they became\(you)."
        case .teen: return "\(it) just became a teen! Come see who they became\(you)."
        case .adult: return "\(it) is all grown up! Come meet the adult\(you)."
        }
    }

    /// Varied wording, so it doesn't read like an alarm clock (§16), with
    /// the tomomix's and the player's names when they gave them.
    static func message(for kind: TomoBrain.CallKind, turn: Int, pet: String?, player: String?) -> String {
        let it = pet ?? "Your tomomix"
        let you = player.map { ", \($0)" } ?? ""
        let options: [String]
        switch kind {
        case .hunger:
            options = ["\(it) is hungry\(you)!", "A little tummy is rumbling.", "\(it) is calling: food, please!"]
        case .happiness:
            options = ["\(it) wants some company\(you).", "\(it) is feeling a bit lonely.", "\(it) misses you\(you)."]
        case .bedtime:
            options = ["\(it) fell asleep with the light on.", "Bedtime\(you)! \(it) needs the light off."]
        case .misbehavior:
            options = ["\(it) is calling for you\(you).", "\(it) wants your attention."]
        case .critical:
            options = ["\(it) is very sick and needs you now\(you)."]
        }
        return options[turn % options.count]
    }
}

/// Placeholder beeps for the prototype, through the app's own square-wave
/// synth (AudioOutput), at the app's volume setting.
final class TomoBeeper: @unchecked Sendable {
    enum Sound { case click, call, left, right, fanfare, happy, sad, scary, magic, toot, farewell, gameStart, okay, birth }

    /// (frequency, start, end) in uptime nanoseconds.
    private let notes = OSAllocatedUnfairLock<[(Float, UInt64, UInt64)]>(initialState: [])
    private lazy var output = AudioOutput(
        toneProvider: { [weak self] in self?.current() ?? (false, 0) },
        volumeProvider: { Float(AppSettings.playbackVolume) }
    )

    func start() { output.start() }
    func stop() { output.stop() }

    // Screen recording: the same non-destructive mixer tap the ROM Tamas use.
    var outputFormat: AVAudioFormat { output.outputFormat }
    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        output.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }
    func removeRecordingTap() { output.removeRecordingTap() }
    /// Lets the audio engine go idle once nothing has played for a while.
    func idleTick() { output.tick(buttonsDown: false) }

    func play(_ sound: Sound) {
        let pattern: [(Float, Double)]   // (Hz, seconds); 0 Hz = rest
        switch sound {
        case .click: pattern = [(2093, 0.04)]
        case .call: pattern = [(1397, 0.12), (0, 0.06), (1175, 0.12), (0, 0.06), (1397, 0.12)]
        case .left: pattern = [(784, 0.3)]
        case .right: pattern = [(1175, 0.3)]
        case .fanfare: pattern = [(1047, 0.1), (1319, 0.1), (1568, 0.1), (2093, 0.2)]
        // Bright little "ding-ding-diiing" going up.
        case .happy: pattern = [(1568, 0.08), (0, 0.03), (1976, 0.08), (0, 0.03), (2349, 0.08), (0, 0.03), (3136, 0.2)]
        // Born! A bright, bouncy little celebration (about 1.3 s).
        case .birth: pattern = [(1047, 0.08), (1319, 0.08), (1568, 0.08), (2093, 0.16), (0, 0.05),
                                (1568, 0.08), (2093, 0.08), (2637, 0.08), (3136, 0.3), (0, 0.05), (2637, 0.08), (3136, 0.22)]
        // Two plain, pleasant notes: "not bad".
        case .okay: pattern = [(1319, 0.1), (0, 0.04), (1568, 0.2)]
        // Sliding down, "wah-wah-wahhh".
        case .sad: pattern = [(784, 0.16), (0, 0.04), (698, 0.16), (0, 0.04), (622, 0.16), (0, 0.04), (523, 0.4)]
        // A bouncy little "let's play!" tune.
        case .gameStart: pattern = [(1047, 0.09), (1319, 0.09), (1568, 0.09), (1319, 0.09), (2093, 0.12), (0, 0.05),
                                    (1568, 0.09), (2093, 0.25)]
        // The sad chime, slower and lower: for its ending.
        case .farewell: pattern = [(587, 0.24), (0, 0.06), (523, 0.24), (0, 0.06), (466, 0.24), (0, 0.06), (392, 0.6)]
        // Low and wobbly, "dun-dun-dunnn".
        case .scary: pattern = [(247, 0.16), (0, 0.05), (233, 0.16), (0, 0.05),
                                (220, 0.07), (208, 0.07), (220, 0.07), (208, 0.07), (196, 0.3)]
        // A silly low "pfrrrt" that wobbles down.
        case .toot: pattern = [(131, 0.05), (117, 0.05), (139, 0.05), (110, 0.05), (123, 0.05),
                               (98, 0.05), (110, 0.05), (87, 0.12)]
        // A quick sparkling run up, ending on a high shimmer.
        case .magic: pattern = [(1047, 0.045), (1319, 0.045), (1568, 0.045), (2093, 0.045), (2637, 0.045),
                                (3136, 0.045), (2637, 0.045), (3136, 0.045), (4186, 0.08), (3136, 0.06), (4186, 0.16)]
        }
        var t = DispatchTime.now().uptimeNanoseconds
        var scheduled: [(Float, UInt64, UInt64)] = []
        for (hz, secs) in pattern {
            let end = t + UInt64(secs * 1_000_000_000)
            if hz > 0 { scheduled.append((hz, t, end)) }
            t = end
        }
        notes.withLock { [scheduled] in $0 = scheduled }
        output.tick(buttonsDown: true)   // wake the audio engine right away
    }

    private func current() -> (on: Bool, freq: Float) {
        let now = DispatchTime.now().uptimeNanoseconds
        return notes.withLock { list in
            if let note = list.first(where: { now >= $0.1 && now < $0.2 }) { return (true, note.0) }
            return (false, 0)
        }
    }
}

// MARK: - Screenshots and video (free on Tomomix)

extension TomomixViewModel: ScreenRecordable {
    var audioFormat: AVAudioFormat? { beeper.outputFormat }

    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        beeper.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }

    func removeRecordingTap() {
        beeper.removeRecordingTap()
    }

    /// The game screen exactly as it looks right now (room, tomomix, icons,
    /// menus, retro pixels), as a square `side` pixels wide.
    func recordingFrame(side: CGFloat) -> CGImage? {
        guard let view = captureView, view.window != nil, view.bounds.width > 0 else { return nil }
        let format = UIGraphicsImageRendererFormat()
        format.scale = side / view.bounds.width
        format.opaque = true
        // Just the screen's own view: a full square, no rounded corners.
        let image = UIGraphicsImageRenderer(size: view.bounds.size, format: format).image { _ in
            view.drawHierarchy(in: view.bounds, afterScreenUpdates: false)
        }
        return image.cgImage
    }
}
