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

        /// What a hint calls it.
        var hintName: String {
            switch self {
            case .food: String(localized: "Food")
            case .light: String(localized: "tomomix.icon.light", defaultValue: "Light")
            case .game: String(localized: "Play")
            case .medicine: String(localized: "Medicine")
            case .clean: String(localized: "Clean up")
            case .status: String(localized: "How it's doing")
            case .discipline: String(localized: "Scold")
            case .attention: String(localized: "Needs you")
            case .star: String(localized: "New star")
            case .album: String(localized: "Album")
            }
        }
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
        /// A round copied right: it jumps for joy from then, a clear break
        /// before the next, longer sequence starts.
        var cheerAt: Date?
    }

    /// How long the jump for joy between rounds lasts.
    static let cheerSeconds: TimeInterval = 1.0

    private(set) var brain: TomoBrain
    private(set) var screen: Screen = .main
    /// Highlighted care icon; nil = none (§2).
    private(set) var cursor: Icon?
    /// A short line under the tomomix, for things with no animation.
    private(set) var caption: String?
    /// The animation playing now, if any (Animations.md §4).
    private(set) var moment: TomoMoment?
    /// Misbehaving: how many steps from the middle it has hopped away
    /// from taps (-4…4). Back to the middle when it behaves again.
    private(set) var grumpyStep = 0
    private(set) var muted: Bool
    private(set) var paused: Bool
    /// The starry night before a star is caught: nothing happens until
    /// the player taps a shooting star (§3).
    private(set) var waitingForStar: Bool
    /// Outside on the grass instead of in the room. B (with no icon
    /// highlighted) goes in and out; it always sleeps inside.
    /// Its poop lands where it is, so the brain is told whenever this changes.
    private(set) var outdoors: Bool {
        didSet { brain.setOutdoors(outdoors) }
    }
    /// Poop piles flung off by a tap, still flying (the scene draws them).
    private(set) var flings: [PoopFling] = []
    struct PoopFling {
        let spot: Int
        let big: Bool
        let start: Date
        let outdoors: Bool
    }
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
    static let skyPanSeconds: TimeInterval = 2.8
    /// The album's tomomixis, read when it opens.
    private(set) var albumEntries: [TomomixAlbum.Entry] = []
    /// Forms still to collect, shown as silhouettes in the album.
    private(set) var albumMissing: [TomoCharacter] = []
    /// The album's first tomomix is the one alive now, a grown-up never had before.
    private(set) var albumShowsAlive = false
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
    @ObservationIgnored private var nextWidgetFrame = Date.distantPast
    @ObservationIgnored private var handlingWidgetAction = false
    private var loop: Task<Void, Never>?
    private var gameTask: Task<Void, Never>?
    /// After eating (or refusing), the food menu comes back with the same
    /// choice selected once the animation ends or is skipped. Leaving the
    /// menu clears it, so opening Food again starts on Meal.
    private var foodChoiceAfterMoment: Int?
    /// Eating from the food menu: it reopens when the eating ends.
    var foodMenuReturning: Bool { foodChoiceAfterMoment != nil }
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
        guard !inactive() else { return }
        guard waitingForStar, !paused, prompt == nil, caughtStar == nil, !isPanning else { return }
        let t = Date().timeIntervalSinceReferenceDate
        // VoiceOver: no aiming at a moving star; a double-tap catches one.
        if Self.voiceOver {
            catchStar(at: TomoBirthScene.shootingStar(at: t)?.point ?? CGPoint(x: 0.5, y: 0.3))
            return
        }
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
    static let idleClose: TimeInterval = 10

    /// Still tilting up to the sky: no star to catch yet.
    private var isPanning: Bool {
        skyPanAt.map { Date().timeIntervalSince($0) < Self.skyPanSeconds } ?? false
    }

    func catchStar(at point: CGPoint) {
        guard !inactive() else { return }
        guard waitingForStar, caughtStar == nil, !paused, !isPanning else { return }
        caughtStar = point
        caughtAt = Date()
        beep(.fanfare)
        // Tomomix never asks the player's own name: the star flies straight down.
        launchStar()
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
        // A first tomomix, with Hints on: a short welcome on how to care for it.
        if hints, !UserDefaults.standard.bool(forKey: Self.welcomeTipKey) { welcomePage = 0 }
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
        String(TamaNames.capitalized(name ?? "").prefix(maxNameLength))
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
        starTapAt = nil
        moment = TomoMoment(.birthIntro, at: Date().addingTimeInterval(-TomoBirthScene.fallStart))
        caption = nil
        skyPanAt = nil
        // The grown-up watching it land hops for joy.
        if parting != nil { beep(.happy, after: fall + TomoBirthScene.partingJoy.lowerBound) }
        save()
    }

    /// The last tap on the pulsing star: it glows brighter for a moment.
    private(set) var starTapAt: Date?

    /// A tap on the fallen star while it pulses: it glows brighter and
    /// its countdown loses a second. False when it can't be hurried (still
    /// falling, or in its last moments), so the tap does what it usually does.
    func tapStar() -> Bool {
        guard !inactive() else { return false }
        lastInput = Date()
        guard brain.phase == .star, !waitingForStar, !paused, prompt == nil,
              activeMoment(at: Date()) == nil,
              brain.hurryStar(at: simNow) else { return false }
        starTapAt = Date()
        beep(.click)
        save()
        return true
    }

    /// The whole seconds left on the pulsing star's countdown (15, 14, …
    /// 1), or nil when none shows: before it lands and once it bursts.
    func starCountdown(at now: Date) -> Int? {
        guard brain.phase == .star, !waitingForStar,
              activeMoment(at: now)?.isBirthIntro != true else { return nil }
        return TomoBirthScene.countdown(left: brain.birthTime.timeIntervalSince(simTime(at: now)))
    }

    /// A panel covers the middle of the screen (a menu, status, the album,
    /// a question or the welcome): captions and hints wait until it closes,
    /// since both at once can't be read.
    var panelUp: Bool {
        if prompt != nil || welcomePage != nil { return true }
        switch screen {
        case .main, .game: return false
        default: return true
        }
    }

    /// When the tune, hop and words of a heart from taps are done.
    private var heartCelebrationUntil: Date?

    /// Under "Catch a new star?": what saying yes does.
    var newStarText: String { String(localized: "\(who) will go off happily, and a new baby arrives") }

    /// A tap on the tomomix itself: a happy hop with hearts, whenever it's
    /// awake and not sick. Every `TomoRules.petsPerHeart` taps fill a heart
    /// of happiness, then taps don't count for `TomoRules.petHeartCooldown`.
    /// During the cooldown taps leave the heart's tune, hop and words alone
    /// until they're done, then only say "No more hearts for now" (no hop,
    /// no hearts). Tapping again while it's still hopping counts too.
    /// Returns false when the tap should do the usual thing.
    func tapPet(awayRight: Bool = true) -> Bool {
        guard !inactive() else { return false }
        guard !paused, brain.phase == .alive, brain.canCare, prompt == nil, screen == .main,
              !brain.asleep, !brain.sick else { return false }
        if let m = activeMoment(at: Date()) {
            switch m.kind {
            case .poke, .huff: break
            default: return false
            }
        }
        lastInput = Date()
        if brain.misbehaving {
            // Naughty: it won't come. An angry head shake, then a hop one
            // step away from the finger (back the other way at the edge).
            var to = grumpyStep + (awayRight ? 1 : -1)
            if abs(to) > 4 { to = grumpyStep + (awayRight ? -1 : 1) }
            play(.huff(from: grumpyStep, to: to))
            grumpyStep = to
            beep(.click)
            return true
        }
        grumpyStep = 0
        if brain.petCoolingDown {
            // Let the heart's celebration finish untouched, then just say so.
            if let until = heartCelebrationUntil, Date() < until { return true }
            beep(.click)
            say(String(localized: "No more hearts for now"), seconds: 2)
            return true
        }
        let heart = brain.pet()
        play(.poke)
        if heart {
            heartCelebrationUntil = Date().addingTimeInterval(3)
            beep(.happy)
            let level = brain.happiness
            hint(String(localized: "\(who) is happy  ") + String(repeating: "♥", count: level)
                 + String(repeating: "♡", count: TomoRules.maxLevel - level), seconds: 3)
            save()
        } else {
            beep(.click)
        }
        return true
    }

    /// A tap on a poop pile (`spot`, see `PoopPile.spots`) in the room on
    /// screen: it flies off, one pile at a time. Returns false when the
    /// tap should do the usual thing (asleep, or nothing there).
    func tapPoop(_ spot: Int) -> Bool {
        guard !inactive() else { return false }
        guard !paused, brain.phase == .alive, prompt == nil, screen == .main else { return false }
        if let m = activeMoment(at: Date()) {
            switch m.kind {
            case .clean, .poop: return false              // the sweep or a new one landing
            default: break
            }
        }
        let n = brain.cleanPile(spot, outdoors: outdoors)
        guard n > 0 else { return false }
        let now = Date()
        lastInput = now
        flings.removeAll { now.timeIntervalSince($0.start) > PoopPile.flingDuration }
        flings.append(PoopFling(spot: spot, big: n > 1, start: now, outdoors: outdoors))
        beep(.click)
        if hints { UserDefaults.standard.set(true, forKey: Self.poopTipKey) }
        // The last one: it hops for joy, as after the sweep.
        if brain.poop(outdoors: outdoors) == 0, activeMoment(at: now) == nil, !brain.asleep {
            play(.happy)
            beep(.happy)
            hint(String(localized: "All clean!"))
        }
        save()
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
        if let words = momentWords(kind) { announce(words) }
    }

    var simNow: Date { simTime(at: Date()) }

    func simTime(at date: Date) -> Date { pausedAt ?? date.addingTimeInterval(timeOffset) }

    // MARK: - Running

    /// True while this page is on screen and its clock runs.
    private(set) var isRunning = false
    var engineIsLive: Bool { isRunning }

    /// Input while stopped: start the page on screen if this device may
    /// play it (Sync decides; when the pet is on another device its page
    /// says so instead). True: still stopped, so the input is ignored.
    private func inactive() -> Bool {
        if isRunning || handlingWidgetAction { return false }
        SyncManager.shared.wakePageOnScreen()
        return !isRunning
    }

    func start() {
        guard loop == nil else { return }
        isRunning = true
        // On screen, it beeps for itself: no notifications needed.
        TomomixNotifications.cancel()
        NotificationScheduler.requestAuthorizationIfNeeded()
        beeper.start()
        // Woken unseen for a widget button (or the watch): time spent
        // stopped between taps isn't "left alone", so an open menu or
        // highlighted icon stays for the next tap instead of closing.
        if WatchRemote.silenced { lastInput = Date() }
        tick(publishIfDue: false)
        loop = Task { [weak self] in
            while !Task.isCancelled {
                do { try await Task.sleep(for: .milliseconds(250)) }
                catch { return }
                self?.tick()
            }
        }
    }

    func stop() {
        loop?.cancel()
        loop = nil
        isRunning = false
        beeper.stop()
        // Capture the visible screen before dismissing a running game.
        publishWidgetFrame()
        finishSession()
    }

    private func finishSession() {
        gameTask?.cancel()
        gameTask = nil
        if case .game = screen { screen = .main }
        save()
        // Rides on this save, at most hourly (see SavePaths.makeBackup):
        // nothing runs in the background for it.
        SavePaths(device: DeviceCatalog.tomomix).makeBackup(reason: .automatic)
        // Off screen (another page, or the app closed): tell the phone
        // when it will call next, so iOS can notify without the app
        // having to run in the background.
        TomomixNotifications.schedule(for: saveFile)
    }

    private func tick(publishIfDue: Bool = true) {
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
        if isRunning { beeper.idleTick() }
        if let until = captionUntil, now >= until { caption = nil; captionUntil = nil }
        if case .game = screen, !brain.canPlay { endGameEarly() }
        if !brain.canCare, screen != .main { screen = .main; cursor = nil }
        // Left alone: an open menu (food, light, status) closes and the
        // highlighted icon goes back to none. Games and animations wait.
        // (Not with VoiceOver: panels stay until the player closes them.)
        if moment == nil, prompt == nil, !Self.voiceOver, now.timeIntervalSince(lastInput) >= Self.idleClose {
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
        if publishIfDue && now >= nextWidgetFrame { publishWidgetFrame() }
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
                if case .album = screen { loadAlbum() }   // grew up with the album open
                if live {
                    play(.evolve(from: from, to: to))
                    beep(.fanfare)
                    evolutionShown = brain.evolvedAt
                    hint(grewUpText(to), seconds: 5)
                }
            case .pooped(let spot):
                if live, moment == nil { play(.poop(spot: spot)) }
            case .callStarted:
                // Just born: let the birth tune play out before the first call.
                guard live else { break }
                let justBorn = events.contains { if case .born = $0 { true } else { false } }
                if justBorn { beep(.call, after: 1.6) } else { beep(.call) }
            case .becameOld:
                say(hints ? String(localized: "\(who) is getting old… a new star ★ lets \(whom) leave happy") : String(localized: "Getting old"), seconds: hints ? 5 : 2)
            case .careMistake:
                if live { hint(String(localized: "\(who) waited too long… answer calls sooner"), seconds: 4) }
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
        guard !inactive() else { return }
        FriendScreen.used()
        held.insert(button)
        lastInput = Date()
        if welcomePage != nil {
            beep(.click)
            if button == .c { closeWelcome() } else { nextWelcomePage() }
            return
        }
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
            say(muted ? String(localized: "Sound off") : String(localized: "Sound on"))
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
            if let cursor { hint(cursor.hintName, seconds: 1.5) }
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
        case .lights(let c): brain.setLights(on: c == 0); lightsHint(); screen = .main; save()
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
        guard !inactive() else { return }
        lastInput = Date()
        guard !paused, prompt == nil, welcomePage == nil, icon != .attention, brain.canCare else { return }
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
        let learned = Set(UserDefaults.standard.stringArray(forKey: Self.iconTipKey) ?? [])
        if hints, !learned.contains(icon.hintName) {
            UserDefaults.standard.set(Array(learned) + [icon.hintName], forKey: Self.iconTipKey)
            say(icon.hintName, seconds: 1.5)
        }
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
        guard !inactive() else { return }
        lastInput = Date()
        guard !paused, case .food = screen else { return }
        beep(.click)
        screen = .food(choice: snack ? 1 : 0)
        giveFood(snack: snack)
    }

    func tapLights(on: Bool) {
        guard !inactive() else { return }
        lastInput = Date()
        guard !paused, case .lights = screen else { return }
        beep(.click)
        brain.setLights(on: on)
        lightsHint()
        screen = .main
        save()
    }

    /// Follow Me: tap the left or right half of the screen (§6).
    func tapGameSide(right: Bool) {
        guard !inactive() else { return }
        guard !paused, case .game = screen else { return }
        beep(.click)
        gameInput(right: right)
    }

    /// Tap on the screen itself (not an icon or menu item): skips what's
    /// playing or closes what can be closed, so players can move on
    /// quickly (§2). Never skips a real wait (the star's countdown, which
    /// a tap on the star only shortens by a second) or the game's sequence.
    func tapScreen() {
        guard !inactive() else { return }
        lastInput = Date()
        if welcomePage != nil { nextWelcomePage(); return }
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
        if hints { UserDefaults.standard.set(true, forKey: Self.controlsTipKey) }
        if brain.asleep, icon != .light, icon != .status, icon != .album { say(sleepingText); return }   // §2
        switch icon {
        case .star:
            guard canCatchNewStar else {
                if brain.character.stage != .adult { say(String(localized: "When it's grown up")) }
                else if let why = hints ? whyNot : nil { say(why) }
                else if hints, !brain.lightsOn { say(String(localized: "Turn the light on first")) }
                else { say(String(localized: "Not right now")) }
                return
            }
            // Out to the grass, under the sky, to ask.
            outdoors = true
            screen = .newStar(choice: 0)
            return
        case .album:
            loadAlbum()
            screen = .album(page: 0)
            return
        case .food: screen = .food(choice: 0)
        case .light: screen = .lights(choice: 0)      // always starts on "On", like food
        case .status: screen = .status
        case .game:
            if brain.canPlay { startGame() } else { play(.refuse); hint(whyNot) }
        case .medicine:
            switch brain.giveMedicine() {
            case .notSick: play(.refuse); hint(String(localized: "\(who) isn't sick"))   // "no", like refusing food
            case .needsMore:
                play(.medicine(cured: false))
                let left = brain.dosesLeft
                hint(left == 1 ? String(localized: "One more dose…") : String(localized: "\(left) more doses…"), seconds: 4)
                beep(.toot, after: TomoFrog.toot)
            case .cured:
                hint(String(localized: "\(who) is all better!"), seconds: 4)
                play(.medicine(cured: true))
                beep(.toot, after: TomoFrog.toot)          // the frog's toot…
                beep(.magic, after: TomoFrog.toot + 0.5)   // …the cure works…
                beep(.happy, after: TomoFrog.toot + 0.7)   // …and it hops for joy
            }
        case .clean:
            // The sweep plays even with nothing to clean: it's fun to
            // watch (§10).
            // Only the room on screen (or the grass): the other one keeps its poop.
            let piles = brain.piles(outdoors: outdoors)
            let poop = piles.reduce(0, +)
            _ = brain.clean(outdoors: outdoors)
            if poop > 0, hints { UserDefaults.standard.set(true, forKey: Self.poopTipKey) }
            play(.clean(piles: piles))
            // Cleaned up: once the swoosh has gone, it hops for joy.
            if poop > 0 { happyAfterMoment = true; hint(String(localized: "All clean!")) }
            else if brain.poop(outdoors: !outdoors) > 0 { hint(otherPoopText) }
        case .discipline:
            // Scolded for nothing: sad and confused (words only with Hints on).
            if brain.scold() == .scolded {
                grumpyStep = 0
                play(.scold); beep(.scary)
                let first = !UserDefaults.standard.bool(forKey: Self.scoldTipKey)
                if hints { UserDefaults.standard.set(true, forKey: Self.scoldTipKey) }
                hint(first ? String(localized: "Good lesson! Scolding fills the discipline meter") : String(localized: "\(who) learned a lesson!"), seconds: 4)
            } else { play(.confused); hint(String(localized: "\(who) didn't do anything wrong")) }
        case .attention:
            break
        }
        save()
    }

    private func giveFood(snack: Bool) {
        let tooManySnacks = snack && brain.happiness >= TomoRules.maxLevel
        let result = snack ? brain.feedSnack() : brain.feedMeal()
        if result == .ate {
            play(.eat(snack: snack, bites: brain.character.params.bites))
            if hints {
                // What it did, in hearts: so a player sees there's more to fill.
                let level = snack ? brain.happiness : brain.hunger
                let hearts = String(repeating: "♥", count: level)
                    + String(repeating: "♡", count: TomoRules.maxLevel - level)
                let key = snack ? Self.snackTipKey : Self.mealTipKey
                let first = !UserDefaults.standard.bool(forKey: key)
                UserDefaults.standard.set(true, forKey: key)
                if tooManySnacks {
                    say(String(localized: "Too many snacks can make \(whom) sick!"), seconds: 4)
                } else if first {
                    say(snack ? String(localized: "Snacks make \(whom) happy  \(hearts)") : String(localized: "Meals fill \(whose) tummy  \(hearts)"), seconds: 4)
                } else if !snack, level < TomoRules.maxLevel {
                    say(String(localized: "\(who) is still hungry  \(hearts)"), seconds: 4)
                } else {
                    say(snack ? String(localized: "\(who) is happy  \(hearts)") : String(localized: "\(who) is full!  \(hearts)"), seconds: 4)
                }
            }
        } else {
            play(.refuse)
            hint(!snack && !brain.sick && !brain.misbehaving ? String(localized: "\(who) is full!") : whyNot)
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
        if brain.asleep { say(sleepingText); return }
        if !brain.lightsOn { say(String(localized: "Lights are off")); return }
        let smelled = brain.poop(outdoors: !outdoors) > 0
        outdoors.toggle()
        if hints { UserDefaults.standard.set(true, forKey: Self.outdoorsTipKey) }
        // Went to find the poop it smelled: that tip has done its job.
        if smelled, hints { UserDefaults.standard.set(true, forKey: Self.otherPoopTipKey) }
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
        guard !inactive() else { return }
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

    /// The player took a tomomix out of the album (long-press, after asking).
    func removeFromAlbum(_ entry: TomomixAlbum.Entry) {
        TomomixAlbum.remove(entry)
        loadAlbum()
    }

    /// Reads what the album shows: who left, a new kind of grown-up
    /// that's alive now (first), and the silhouettes still to collect.
    private func loadAlbum() {
        TomomixAlbum.markSeen(brain.character)
        var entries = TomomixAlbum.load()
        let alive = TomomixAlbum.newGrownUp(brain, name: petName, in: entries, at: simNow)
        if let alive { entries.insert(alive, at: 0) }
        albumEntries = entries
        albumShowsAlive = alive != nil
        albumMissing = TomomixAlbum.missing(entries)
    }

    func turnAlbum(to page: Int) {
        guard !inactive() else { return }
        lastInput = Date()
        let pages = TomoAlbumView.pages(albumEntries.count + albumMissing.count)
        screen = .album(page: (page % pages + pages) % pages)
    }

    /// Puts this tomomix in the album (once; later calls do nothing).
    private func archive(farewell: TomomixAlbum.Entry.Farewell) {
        TomomixAlbum.add(brain, name: petName, farewell: farewell, at: simNow)
    }

    func newStar() {
        guard !inactive() else { return }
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
                // VoiceOver: each direction spoken, with time to hear it.
                if Self.voiceOver { self.announce(Self.sideName(right: g.sequence[i])) }
                try? await Task.sleep(for: .milliseconds(Self.voiceOver ? 1100 : 550))
                g.lit = nil
                self.screen = .game(g)
                try? await Task.sleep(for: .milliseconds(200))
            }
            if Task.isCancelled { return }
            g.step = .input(index: 0)
            self.screen = .game(g)
            self.announce(String(localized: "a11y.game.yourTurn", defaultValue: "Your turn"))
            self.armIdleTimeout()
        }
    }

    /// Between rounds: the last press stays lit a moment, then it jumps for
    /// joy with the happy chime, then the next sequence plays.
    private func cheerThenShow() {
        gameTask?.cancel()
        gameTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled, let self, case .game(var g) = self.screen else { return }
            g.lit = nil
            g.cheerAt = Date()
            self.screen = .game(g)
            self.beep(.happy)
            try? await Task.sleep(for: .seconds(Self.cheerSeconds))
            guard !Task.isCancelled, case .game(var g2) = self.screen else { return }
            g2.cheerAt = nil
            self.screen = .game(g2)
            self.runShowing()
        }
    }

    /// §6: no press for 5 seconds counts as a wrong direction.
    private func armIdleTimeout() {
        gameTask?.cancel()
        gameTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(TomoRules.gameIdleSeconds * (Self.voiceOver ? 3 : 1)))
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
                // Round complete: add one direction, jump for joy (a clear
                // break, so the next sequence doesn't run into the last
                // press), then show it again.
                g.round += 1
                g.sequence.append(Bool.random())
                g.step = .showing(index: 0)
                screen = .game(g)
                cheerThenShow()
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
        let weightBefore = brain.weight
        let reward = brain.finishGame(score: score)
        lastGameWeightLoss = weightBefore - brain.weight
        g.step = .result(score: score, reward: reward)
        g.lit = nil
        screen = .game(g)
        // Perfect: the happy chime. Lost (no happiness won): the sad one.
        // Anything in between: a plain "okay" tune.
        beep(score == TomoRules.gameRounds ? .happy : reward > 0 ? .okay : .sad)
        announce(String(localized: "a11y.game.result", defaultValue: "Game over. \(score) of \(TomoRules.gameRounds) rounds."))
        save()
        // The result closes by itself after a moment (§6); a tap or a
        // button closes it sooner.
        gameTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(TomoRules.gameResultSeconds * (Self.voiceOver ? 2 : 1)))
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

    private func say(_ text: String, seconds: Double = 2) {
        caption = text
        captionUntil = Date().addingTimeInterval(seconds)
        announce(text)
    }

    // MARK: - VoiceOver

    static var voiceOver: Bool { UIAccessibility.isVoiceOverRunning }

    /// Spoken by VoiceOver (when it's on); hearts are left out.
    func announce(_ text: String) {
        guard Self.voiceOver else { return }
        let clean = text.replacingOccurrences(of: "♥", with: "").replacingOccurrences(of: "♡", with: "")
            .trimmingCharacters(in: .whitespaces)
        UIAccessibility.post(notification: .announcement, argument: clean)
    }

    static func sideName(right: Bool) -> String {
        right ? String(localized: "a11y.right", defaultValue: "Right") : String(localized: "a11y.left", defaultValue: "Left")
    }

    /// Closes an open panel (VoiceOver's escape gesture), like C.
    func closePanel() {
        lastInput = Date()
        guard screen != .main else { return }
        beep(.click)
        pressC()
    }

    /// What an animation means, for players who can't see it.
    private func momentWords(_ kind: TomoMoment.Kind) -> String? {
        switch kind {
        case .eat(let snack, _):
            let level = snack ? brain.happiness : brain.hunger
            return snack
                ? String(localized: "a11y.moment.snack", defaultValue: "\(who) eats the snack. Happiness \(level) of \(TomoRules.maxLevel).")
                : String(localized: "a11y.moment.meal", defaultValue: "\(who) eats the meal. Hunger \(level) of \(TomoRules.maxLevel).")
        case .refuse: return String(localized: "a11y.moment.refuse", defaultValue: "\(who) says no.")
        case .happy: return String(localized: "a11y.moment.happy", defaultValue: "\(who) jumps for joy.")
        case .sad: return String(localized: "a11y.moment.sad", defaultValue: "\(who) is sad.")
        case .medicine(let cured):
            return cured ? String(localized: "a11y.moment.cured", defaultValue: "Medicine given. \(who) is better.")
                         : String(localized: "a11y.moment.medicine", defaultValue: "Medicine given.")
        case .clean: return String(localized: "a11y.moment.clean", defaultValue: "All clean.")
        case .poop: return String(localized: "a11y.moment.poop", defaultValue: "\(who) pooped.")
        case .scold: return String(localized: "a11y.moment.scold", defaultValue: "\(who) was scolded.")
        case .confused: return String(localized: "a11y.moment.confused", defaultValue: "\(who) is confused. There was nothing to scold.")
        case .poke: return String(localized: "a11y.moment.poke", defaultValue: "\(who) hops in surprise.")
        case .huff: return String(localized: "a11y.moment.huff", defaultValue: "\(who) huffs and hops away.")
        case .evolve, .birthIntro, .burst, .depart: return nil   // their own words come with them
        }
    }

    /// The pet, in words: who it is, what it's doing and what it needs.
    var accessibilityDescription: String {
        if waitingForStar {
            return String(localized: "a11y.desc.waitingStar", defaultValue: "Night sky. Shooting stars fly by. Double-tap to catch one.")
        }
        switch brain.phase {
        case .star:
            return String(localized: "a11y.desc.star", defaultValue: "A fallen star glows on the ground. Double-tap to help it hatch sooner.")
        case .departed:
            return String(localized: "a11y.desc.departed", defaultValue: "\(who) is a star in the night sky now. Double-tap twice to catch a new star.")
        case .alive: break
        }
        var parts: [String] = []
        let stage: String
        switch brain.character.stage {
        case .baby: stage = String(localized: "a11y.stage.baby", defaultValue: "a baby")
        case .child: stage = String(localized: "a11y.stage.child", defaultValue: "a child")
        case .teen: stage = String(localized: "a11y.stage.teen", defaultValue: "a teen")
        case .adult: stage = String(localized: "a11y.stage.adult", defaultValue: "an adult")
        }
        let age = brain.ageYears == 1 ? String(localized: "1 year old") : String(localized: "\(brain.ageYears) years old")
        let weight = Measurement(value: Double(brain.weight), unit: UnitMass.kilograms)
            .formatted(.measurement(width: .wide, usage: .personWeight, numberFormatStyle: .number.precision(.fractionLength(0))))
        parts.append(String(localized: "a11y.desc.who", defaultValue: "\(who), \(stage). \(age), \(weight)."))
        parts.append(outdoors ? String(localized: "a11y.desc.outdoors", defaultValue: "Outdoors.") : String(localized: "a11y.desc.indoors", defaultValue: "At home."))
        if brain.asleep { parts.append(String(localized: "a11y.desc.asleep", defaultValue: "Asleep.")) }
        if !brain.lightsOn { parts.append(String(localized: "a11y.desc.lightsOff", defaultValue: "The light is off.")) }
        if brain.wantsLightOff { parts.append(String(localized: "a11y.desc.sleepy", defaultValue: "Sleepy: turn the light off.")) }
        if brain.sick { parts.append(String(localized: "a11y.desc.sick", defaultValue: "Sick: needs medicine.")) }
        if brain.misbehaving { parts.append(String(localized: "a11y.desc.naughty", defaultValue: "Being naughty: scold it.")) }
        if grumpyStep != 0 { parts.append(String(localized: "a11y.desc.grumpy", defaultValue: "Grumpy, standing off to one side.")) }
        parts.append(String(localized: "a11y.desc.levels", defaultValue: "Hunger \(brain.hunger) of \(TomoRules.maxLevel), happiness \(brain.happiness) of \(TomoRules.maxLevel)."))
        let here = brain.poop(outdoors: outdoors), there = brain.poop(outdoors: !outdoors)
        if here > 0 { parts.append(String(localized: "a11y.desc.poop", defaultValue: "Poop here: \(here).")) }
        if there > 0 { parts.append(otherPoopText + ".") }
        if brain.attention { parts.append(String(localized: "a11y.desc.attention", defaultValue: "It's calling for you.")) }
        if let caption { parts.append(caption) }
        return parts.joined(separator: " ")
    }

    // MARK: - Hints (Tomomix Settings → Care → Hints)

    private static let poopTipKey = "tomomix.tip.poop"
    private static let mealTipKey = "tomomix.tip.meal"
    private static let snackTipKey = "tomomix.tip.snack"
    private static let controlsTipKey = "tomomix.tip.controls"
    private static let outdoorsTipKey = "tomomix.tip.outdoors"
    private static let otherPoopTipKey = "tomomix.tip.otherPoop"

    /// Poop in the room it isn't in.
    private var otherPoopText: String {
        outdoors ? String(localized: "Smell that? There's poop at home") : String(localized: "Smell that? There's poop outside")
    }
    private static let iconTipKey = "tomomix.tip.icons"
    private static let scoldTipKey = "tomomix.tip.scold"
    private static let welcomeTipKey = "tomomix.tip.welcome"

    /// The welcome after naming a first tomomix (3 pages); nil when not shown.
    private(set) var welcomePage: Int?
    static let welcomePages = 3

    func nextWelcomePage() {
        lastInput = Date()
        guard let page = welcomePage else { return }
        if page + 1 < Self.welcomePages { welcomePage = page + 1 } else { closeWelcome() }
    }

    private func closeWelcome() {
        welcomePage = nil
        UserDefaults.standard.set(true, forKey: Self.welcomeTipKey)
    }

    /// The name the welcome uses.
    var welcomeName: String { named ?? String(localized: "your tomomix") }

    /// Stuck on a call (no input for a while, Hints on): the icon that
    /// fixes it, so the screen can point at it.
    var suggestedIcon: Icon? {
        guard hints, brain.phase == .alive, brain.canCare, !paused, prompt == nil, welcomePage == nil,
              screen == .main, Date().timeIntervalSince(lastInput) >= Self.stuckAfter,
              activeMoment(at: Date()) == nil else { return nil }
        if brain.wantsLightOff { return .light }
        if brain.asleep { return nil }
        if brain.sick { return .medicine }
        if brain.misbehaving { return .discipline }
        if brain.hunger == 0 { return .food }
        if brain.happiness == 0 { return .game }
        return nil
    }

    /// Seconds without input before the needed icon starts blinking.
    static let stuckAfter: TimeInterval = 20

    /// A growing-up moment, in words.
    private func grewUpText(_ to: TomoCharacter) -> String {
        switch to.stage {
        case .baby: return String(localized: "\(who) is born!")
        case .child: return String(localized: "\(who) grew into a child!")
        case .teen: return String(localized: "\(who) grew into a teen!")
        case .adult: return String(localized: "\(who) is all grown up!")
        }
    }

    /// The light just changed: a goodnight when it's asleep in the dark.
    private func lightsHint() {
        if brain.asleep, !brain.lightsOn { hint(String(localized: "Good night, \(named ?? String(localized: "little one"))")) }
    }

    private var hints: Bool { TomoCareSettings.hints }

    /// Its name in a hint, or "It" / "it" / "its" when it has none.
    private var named: String? { petName.flatMap { $0.isEmpty ? nil : $0 } }
    private var who: String { named ?? String(localized: "It") }
    private var whom: String { named ?? String(localized: "it") }
    private var whose: String { named.map { String(localized: "\($0)'s") } ?? String(localized: "its") }

    /// A caption only when Hints are on.
    private func hint(_ text: String?, seconds: Double = 3) {
        guard hints, let text else { return }
        say(text, seconds: seconds)
    }

    /// Why it says no to food, games or a new star, when that's the reason.
    private var whyNot: String? {
        if brain.sick { return String(localized: "\(who) is sick… give medicine first") }
        if brain.misbehaving { return String(localized: "\(who) is being naughty… scold first") }
        return nil
    }

    /// What it needs right now, in words, while it waits on the main
    /// screen (Hints on). Shown under the tomomix when no caption is up.
    var needHint: String? {
        guard hints, brain.phase == .alive, brain.canCare, !paused, prompt == nil else { return nil }
        if case .game(let g) = screen { return gameHint(g) }
        guard screen == .main, activeMoment(at: Date()) == nil else { return nil }
        if brain.wantsLightOff { return String(localized: "\(who) is sleepy… turn off the light") }
        if brain.asleep { return nil }
        if brain.sick {
            return brain.dosesLeft < brain.character.params.doses
                ? (brain.dosesLeft == 1 ? String(localized: "One more dose…") : String(localized: "\(brain.dosesLeft) more doses…"))
                : String(localized: "\(who) is sick! Give medicine")
        }
        if brain.misbehaving { return String(localized: "\(who) is being naughty! Scold \(whom)") }
        if brain.hunger == 0 && brain.happiness == 0 { return String(localized: "\(who) is hungry and bored!") }
        if brain.hunger == 0 { return String(localized: "\(who) is hungry! Give a meal") }
        if brain.happiness == 0 { return String(localized: "\(who) is bored! Play or give a snack") }
        if brain.poop(outdoors: outdoors) > 0, !UserDefaults.standard.bool(forKey: Self.poopTipKey) {
            return String(localized: "Poop can make \(whom) sick. Clean it up!")
        }
        // Poop in the other room: its smell lines drift in (TomoStage).
        if brain.poop(outdoors: !outdoors) > 0, !UserDefaults.standard.bool(forKey: Self.otherPoopTipKey) {
            return otherPoopText
        }
        // How to play, until the player has done it once.
        let tips = UserDefaults.standard
        if !tips.bool(forKey: Self.controlsTipKey) { return String(localized: "Tap an icon, or A to pick and B to choose") }
        if !tips.bool(forKey: Self.outdoorsTipKey) {
            return outdoors ? String(localized: "Tap the grass to go back inside") : String(localized: "Tap the room to go outside")
        }
        return nil
    }

    /// Weight the last Follow Me game took off (shown with its result).
    private var lastGameWeightLoss = 0

    /// Tapping while it sleeps: when it'll be up again.
    private var sleepingText: String {
        guard hints else { return String(localized: "Shh… sleeping") }
        if brain.napLeft != nil { return String(localized: "\(who) is napping… back soon") }
        guard let wake = brain.character.params.wake,
              // Its wake hour by its own (possibly shifted) clock, shown
              // as the phone's time.
              let date = GlobalClock.tomomixCalendar.date(bySettingHour: wake, minute: 0, second: 0, of: Date()) else {
            return String(localized: "\(who) is sleeping")
        }
        return String(localized: "\(who) is sleeping until \(date.formatted(date: .omitted, time: .shortened))")
    }

    /// Follow Me, in words: watch, copy, and what the result was worth.
    private func gameHint(_ g: GameState) -> String {
        if g.intro { return String(localized: "Follow Me! Copy the arrows") }
        if g.cheerAt != nil { return String(localized: "Well done! Now round \(g.round)…") }
        switch g.step {
        case .showing: return String(localized: "Watch… round \(g.round) of \(TomoRules.gameRounds)")
        case .input: return String(localized: "Your turn! Tap left or right (A / B)")
        case .result(let score, let reward):
            let lighter = lastGameWeightLoss > 0
                ? String(localized: " · \(Measurement(value: Double(lastGameWeightLoss), unit: UnitMass.kilograms).formatted(.measurement(width: .abbreviated, usage: .personWeight, numberFormatStyle: .number.precision(.fractionLength(0))))) lighter")
                : ""
            let of = String(localized: "\(score) of \(TomoRules.gameRounds)")
            if score == TomoRules.gameRounds { return String(localized: "Perfect! \(of)  +\(String(repeating: "♥", count: reward))\(lighter)") }
            if reward > 0 { return "\(of)  +\(String(repeating: "♥", count: reward))\(lighter)" }
            return String(localized: "\(of)… no hearts this time")
        }
    }

    private func beep(_ sound: TomoBeeper.Sound) {
        guard isRunning, !handlingWidgetAction, !muted else { return }
        beeper.play(sound)
    }

    /// A sound a moment later (e.g. the happy chime once a cure has sunk in).
    private func beep(_ sound: TomoBeeper.Sound, after seconds: Double) {
        guard !handlingWidgetAction else { return }
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(seconds))
            self?.beep(sound)
        }
    }

    // MARK: - Saving

    func save() {
        lastSave = Date()
        TomomixAlbum.markSeen(brain.character)   // child/teen forms count once seen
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

    /// One main-actor operation, with no sleeps between input and capture.
    /// A stopped Tomomix needs a clock update, not a UI, audio or a timer.
    /// A live page (including the Watch) keeps ownership of its session.
    func handleWidgetAction(_ button: InputController.Button?) {
        handlingWidgetAction = true
        defer { handlingWidgetAction = false }
        if !isRunning {
            lastInput = Date() // Don't time out the menu between widget taps.
            tick(publishIfDue: false)
        }
        if let button {
            press(button)
            release(button)
        }
        if !isRunning { finishSession() }
        publishWidgetFrame()
    }

    /// PetStats in one number.
    var petStats: Int32 {
        guard !waitingForStar, brain.phase == .alive else { return PetStats.noPet }
        return PetStats.pack(hunger: brain.hunger * 100 / TomoRules.maxLevel, happiness: brain.happiness * 100 / TomoRules.maxLevel,
                             mistakes: brain.careMistakes)
    }

    /// Devices drawer → "Fill Every Heart". Caught up first, then saved
    /// (which also reschedules its calls) and drawn, on screen or not.
    func fillHearts() -> Bool {
        if !isRunning { tick(publishIfDue: false) }
        guard !waitingForStar, brain.fillHearts() else { return false }
        if isRunning { save() } else { finishSession() }
        publishWidgetFrame()
        return true
    }

    func publishWidgetFrame() {
        PetCalls.set(!waitingForStar && brain.attention, DeviceCatalog.tomomix)
        guard let images = widgetImages(),
              WidgetSharedState.publish(image: images.full, device: DeviceCatalog.tomomix, homeImage: images.home) else {
            // Keep the previous PNG and retry soon without redrawing every tick.
            nextWidgetFrame = Date().addingTimeInterval(5)
            WidgetPressLog.add("tomomix widget: kept previous frame")
            return
        }
        nextWidgetFrame = Date().addingTimeInterval(Self.widgetFrameInterval)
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
        // The album comes back as it was saved with this backup: a backup made
        // before a synced copy came in undoes what that copy brought.
        try SavePaths(device: DeviceCatalog.tomomix).restore(backup)
        TomomixAlbum.replace(with: TomomixAlbum.load(), alive: TomomixStore.load()?.brain)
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
            throw TomomixExport.Failure(String(localized: "This isn't a Tomomix save file."))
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
        let player: String? = nil   // the player's own name is no longer asked for or used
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
            content.sound = NotificationScheduler.alertTune
            content.userInfo = [NotificationScheduler.deviceIDKey: DeviceCatalog.tomomix.id]
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: wait, repeats: false)
            center.add(UNNotificationRequest(identifier: "\(prefix)\(index)", content: content, trigger: trigger))
        }

        if let growUp, case let wait = growUp.0.timeIntervalSince(now), wait >= 1 {
            let content = UNMutableNotificationContent()
            content.title = pet ?? "Tomomix"
            content.body = growUpMessage(to: growUp.1, pet: pet, player: player)
            content.sound = NotificationScheduler.alertTune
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
            if brain.poop > 0 { _ = brain.clean(outdoors: false); _ = brain.clean(outdoors: true) }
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
        let it = pet ?? String(localized: "Your tomomix")
        let you = player.map { ", \($0)" } ?? ""
        switch stage {
        case .baby: return String(localized: "\(it) is here\(you)!")
        case .child: return String(localized: "\(it) isn't a baby anymore! Come see who they became\(you).")
        case .teen: return String(localized: "\(it) just became a teen! Come see who they became\(you).")
        case .adult: return String(localized: "\(it) is all grown up! Come meet the adult\(you).")
        }
    }

    /// Varied wording, so it doesn't read like an alarm clock (§16), with
    /// the tomomix's and the player's names when they gave them.
    static func message(for kind: TomoBrain.CallKind, turn: Int, pet: String?, player: String?) -> String {
        let it = pet ?? String(localized: "Your tomomix")
        let you = player.map { ", \($0)" } ?? ""
        let options: [String]
        switch kind {
        case .hunger:
            options = [String(localized: "\(it) is hungry\(you)!"), String(localized: "A little tummy is rumbling."), String(localized: "\(it) is calling: food, please!")]
        case .happiness:
            options = [String(localized: "\(it) wants some company\(you)."), String(localized: "\(it) is feeling a bit lonely."), String(localized: "\(it) misses you\(you).")]
        case .bedtime:
            options = [String(localized: "\(it) fell asleep with the light on."), String(localized: "Bedtime\(you)! \(it) needs the light off.")]
        case .misbehavior:
            options = [String(localized: "\(it) is calling for you\(you)."), String(localized: "\(it) wants your attention.")]
        case .critical:
            options = [String(localized: "\(it) is very sick and needs you now\(you).")]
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
        guard let view = captureView, view.window != nil, view.bounds.width > 0 else {
            WidgetPressLog.add("tomomix frame: no view (view=\(captureView != nil) window=\(captureView?.window != nil))")
            return nil
        }
        let format = UIGraphicsImageRendererFormat()
        format.scale = side / view.bounds.width
        format.opaque = true
        // Photos and video use the live display. The Watch can mirror the
        // layers in the background. Widgets have their own still renderer.
        let onDisplay = !WatchRemote.silenced
        if !onDisplay { view.layoutIfNeeded() }
        let image = UIGraphicsImageRenderer(size: view.bounds.size, format: format).image { ctx in
            if onDisplay {
                view.drawHierarchy(in: view.bounds, afterScreenUpdates: false)
            } else {
                view.layer.render(in: ctx.cgContext)
            }
        }
        return image.cgImage
    }
}
