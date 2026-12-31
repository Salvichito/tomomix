import CTama
import Foundation

/// The "infrared window" between one running Tama and whatever carries its
/// signal to another Tama (today: NearbyLinkSession). The emulator thread
/// sits on one side, the network on the other, so all state is behind a
/// lock.
///
/// What travels through is the core's own link traffic, unchanged: for the
/// Plus Color that is a run of 4-byte "the light was on for this long,
/// after this long a pause" events.
///
/// ## Why the two Tamas step together while they talk
///
/// That signal is nothing but timing. The receiving Tama plays each step
/// back the moment the previous one ends, so a piece that arrives late
/// stretches a pause and makes the whole packet unreadable; and the Tamas
/// give up if an answer takes much more than a twelfth of a second. A
/// real wireless link is neither steady nor that fast, so no amount of
/// buffering satisfies both.
///
/// The way out is that these are emulated Tamas, so their sense of time
/// is ours to control. While a conversation is going on, the two advance
/// frame by frame *together*:
///
/// - each sends one message per frame of its own time (1/60 s), holding
///   whatever it transmitted in that frame, even if that is nothing;
/// - each plays exactly one of the other's frames per frame of its own,
///   and holds still if the next one hasn't arrived;
/// - neither runs more than a few frames ahead of what the other has
///   confirmed playing.
///
/// Measured in the Tamas' own time the delay between them is therefore
/// always the same few frames, however slow or uneven the network is. A
/// slow link doesn't garble anything; it just makes both Tamas run a
/// little slower for the couple of seconds the exchange takes.
///
/// Outside a conversation nothing is sent at all and the Tama runs
/// normally, so staying paired costs no speed and no radio traffic.
final class LinkPort: @unchecked Sendable {
    private let lock = NSLock()
    private var sendHandler: (@Sendable (Data) -> Void)?
    /// Held while the emulator's thread hands something to the network, so
    /// that nothing more leaves once setSendHandler returns.
    private let sending = NSLock()
    private func send(_ message: Data) {
        sending.lock(); defer { sending.unlock() }
        lock.lock(); let handler = sendHandler; lock.unlock()
        handler?(message)
    }

    /// Counts up whenever this Tama transmits something (FriendScreenLogic).
    private var transmissions: UInt32 = 0
    var transmitted: UInt32 {
        lock.lock(); defer { lock.unlock() }
        return transmissions
    }
    fileprivate func noteTransmitted() {
        lock.lock(); transmissions &+= 1; lock.unlock()
    }

    /// True from the first transmitted event (either side) until both
    /// have been silent for a while.
    private var talking = false
    /// The other Tama's frames, not yet played.
    private var waiting: [Data] = []
    /// Per waiting frame: how many of our frames the other side had played
    /// when it sent it (turn mode).
    private var waitingPlayed: [UInt32] = []
    /// Frames sent / frames the other side has confirmed playing.
    private var sent: UInt32 = 0
    private var confirmedByPeer: UInt32 = 0
    /// Frames of the other side's played (or discarded) here, and the
    /// last count we told it.
    private var played: UInt32 = 0
    private var playedReported: UInt32 = 0
    /// Frames in a row with nothing transmitted in either direction, as
    /// seen here and as last reported by the other side.
    private var quietFrames = 0
    private var peerQuietFrames = 0
    private var playedEventsThisFrame = false

    /// How many frames one Tama may run ahead of what the other has
    /// confirmed. Three frames is 50 ms of Tama time each way, inside what
    /// the firmware tolerates; the link runs at full speed as long as a
    /// message and its confirmation make the round trip in about that
    /// long, and proportionally slower beyond.
    private let window: UInt32

    /// Burst mode (`burstsOnly(for:)`): no lockstep. See `nextStep()`.
    private let bursts: Bool
    /// Burst mode: playing the other side's transmission, and how many
    /// quiet frames of it have been played since its last event.
    private var inBurst = false
    private var burstQuiet = 0
    /// A burst ends after this many frames without events: longer than
    /// any pause inside a Digimon packet (its 64 ms opening pulse is the
    /// longest).
    private static let burstEnd = 6

    /// Turn mode (`takesTurns(for:with:)`): see `nextTurnStep()`.
    private let turns: Bool
    /// Turn mode: running freely (true) or following the other frame by
    /// frame (false); whether the last frame transmitted / played events;
    /// and, while following, the first of the other's frames to play.
    private var leader = true
    private var transmittedLastFrame = false
    private var playedEventsLastFrame = false
    private var alignMin: UInt32 = 0
    /// Turn mode: the other waits too, and has played all we sent.
    private var peerHolds = false

    /// Two toys on this phone: while signals go back and forth without a
    /// pause, the engines run as fast as they can. They keep in step anyway,
    /// so the toys notice nothing. Android: link_port.h LP_RUSH.
    private let rush: Bool
    private var rushing = false
    /// One bit a frame, the newest lowest.
    private var said: UInt64 = 0
    private var heard: UInt64 = 0
    var isRushing: Bool {
        lock.lock(); defer { lock.unlock() }
        return rushing
    }
    /// For good: nothing waits for it any more.
    private var closed = false

    /// `window`: see `window(for:)`. `bursts`: see `burstsOnly(for:)`.
    /// `turns`: see `takesTurns(for:with:)`. `quick`: see `isQuick(for:with:)`.
    /// `bareBytes`: see `passesBareBytes(for:with:)`.
    init(window: UInt32 = 3, bursts: Bool = false, turns: Bool = false, quick: Bool = false, rush: Bool = false,
         bareBytes: Bool = false) {
        self.rush = rush
        self.bareBytes = bareBytes
        self.window = max(1, window)
        self.bursts = bursts
        self.turns = turns && !bursts
        quietToStop = window == 2 ? 18 : 120
        swap = quick ? ls_new() : nil
    }

    deinit { ls_free(swap) }

    /// A quick connection: link_swap.c does all of it, QuickRun runs the toy
    /// through it, and none of the above is used.
    fileprivate let swap: OpaquePointer?
    var isQuick: Bool { swap != nil }

    /// The quick way to connect over the internet (link_swap.h): each toy
    /// runs on without waiting for the other, goes back a little whenever
    /// something it should have heard arrives, and both run as fast as the
    /// phone can while they talk. For the color family and the Meets/On, and
    /// only when both apps can (OnlineLinkSession's hello, "sw":"1").
    /// Simulated 2026-12-25, two real cores, 40 ms +0-25 ms each way: an iD L
    /// visit takes about 6-13 s (lockstep: 126), a Meets with an On about 18
    /// (159), two Plus Colors about 6 (20). Nearby: isQuickNearby.
    static func isQuick(for deviceID: String, with peerDeviceID: String) -> Bool {
        let color: Set = ["plus-color", "plus-color-hexa", "id", "id-melody", "idl", "ps"]
        let both = [deviceID, peerDeviceID]
        return both.allSatisfy(color.contains) || both.allSatisfy(NearbyLinkSession.isMeetsOn)
    }

    /// Two nearby P's connect that way too, if both apps can (FriendScreenLogic
    /// version 3). Simulated 2026-12-31, 5, 15 and 30 ms each way: a visit
    /// takes about 7, 6 and 11 s (lockstep: 12, 27 and 53). The other pairs
    /// step together as before; they weren't tried at these short delays.
    static func isQuickNearby(for deviceID: String, with peerDeviceID: String) -> Bool {
        deviceID == "ps" && peerDeviceID == "ps"
    }

    /// Sends what a quick connection has to say. `waiting`: nothing can run
    /// until the other answers.
    fileprivate func flushQuick(waiting: Bool) {
        withUnsafeTemporaryAllocation(of: UInt8.self, capacity: Int(LS_MAXMSG)) { buffer in
            guard let message = buffer.baseAddress else { return }
            while true {
                let count = ls_flush(swap, waiting, message)
                if count <= 0 { return }
                send(Data(bytes: message, count: Int(count)))
            }
        }
    }

    /// Two P's online take turns instead of stepping together
    /// frame by frame. Lockstep pays a full network round trip for every
    /// frame of a conversation, and a P's visit is about 1,200 frames, so
    /// over the internet it took minutes. Their infrared talk goes back and
    /// forth in turns (about 160 in a P's visit), and while one side is
    /// waiting for an answer nothing it does matters to the other: so the
    /// side that has just finished transmitting follows (plays the other's
    /// frames one per frame, holding still when the next hasn't arrived,
    /// starting from the frame in which the other saw the end of its
    /// transmission), and the other leads at full speed. A round trip is
    /// paid once per turn, and the follower still hears every answer at
    /// the very moment of its own time it was sent, as on one wire. Two
    /// emulated P's (headless, 2026-12-20, Android's identical
    /// link_port.c): a visit completes at 0, 40, 75 and 150+0-400 ms
    /// one-way, 4-6x faster than lockstep. When both sides follow at once
    /// neither would run again, so the first to notice leads (`peerHolds`).
    ///
    /// Only when both apps say they take turns (OnlineLinkSession's hello,
    /// "lk":"t1"): an app that doesn't (up to 1.13 (40), and the first
    /// turn-taking builds) steps together, and one side taking turns while
    /// the other steps together gets stuck on CONNECT (headless, 2026-12-22).
    /// The first try (2026-12-21) decided from the models alone and failed
    /// on Salvador's phones, probably for that reason. Connect Nearby
    /// doesn't take turns: two P's there connect the quick way (isQuickNearby),
    /// or step together with an older app.
    ///
    /// Only P's with P's: two iD L fail this way even at 10 ms of delay
    /// (same test; their sender repeats itself every 14 frames whatever the
    /// other does, so "whoever just transmitted waits" doesn't hold), so the
    /// iD family, and a P's with an iD L, keep the lockstep. Both sides must
    /// use the same mode, hence the pair.
    static func takesTurns(for deviceID: String, with peerDeviceID: String) -> Bool {
        deviceID == "ps" && peerDeviceID == "ps"
    }

    /// The m!x, the Smart and the Friends always take turns, nearby and online: no
    /// released app ever connected them, so there is nothing older to agree
    /// with. Their exchanges are long and strictly back and forth. Measured
    /// headless (2026-12-22): a Smart visit completes with 150 ms +0-200 ms
    /// each way, where the lockstep hadn't after five minutes at 75 ms.
    ///
    /// So does the Friends (2026-12-25): 36 of 36 bumps and visits, each
    /// done within 2 seconds at up to 200 +0-150 ms each way. The lockstep
    /// needed up to a minute there, longer than the toy waits.
    ///
    /// And the 4U and 4U+ (2026-12-25): every 64-byte piece is answered
    /// before the next. A game or gift completes at up to 60 +0-100 ms, a
    /// greeting at up to 200 +0-150 ms each way.
    ///
    /// And a Meets with an m!x (2026-12-30), both of them: a visit completes
    /// at 90 +0-54 ms each way in about a minute.
    static func alwaysTakesTurns(for deviceID: String, with peerDeviceID: String) -> Bool {
        NearbyLinkSession.isMeetsWithMix(deviceID, peerDeviceID) || deviceID == "mix" || deviceID == "smart" || deviceID == "tamagotchi-friends"
            || deviceID == "4u" || deviceID == "4u-plain"
    }

    /// An m!x tells another m!x when in the frame each byte was sent; a
    /// Meets sends and takes the bytes alone. With one, the m!x does too
    /// (ios_mix_link_plain).
    static func passesBareBytes(for deviceID: String, with peerDeviceID: String) -> Bool {
        deviceID == "mix" && NearbyLinkSession.isMeetsWithMix(deviceID, peerDeviceID)
    }
    let bareBytes: Bool

    /// The Digimon waits well over a second for an answer (measured
    /// headless 2026-12-07: a battle completes with 1.5 s each way), so
    /// it needs none of the lockstep: each side runs at full speed and
    /// plays the other's frames as they come, skipping quiet frames it is
    /// behind on, and holds still only in the middle of the other's
    /// transmission, so a transmission is always played back whole, frame
    /// after frame. Measured through Android's identical link_port.c with
    /// 15, 150 and 400 ms of one-way delay: full speed, battle completes.
    /// The lockstep crawled at 150 ms (one frame per round trip).
    static func burstsOnly(for deviceID: String) -> Bool {
        // The Pix only passes a picture of its code across, repeated once a
        // second, so nothing in it depends on timing.
        deviceID.hasPrefix("digimon-") || deviceID.hasPrefix("pix")
    }

    /// Three frames suits every model but the Connection V3 (and the
    /// Uratama, which sends the same way), which gives
    /// up when an answer is 4 frames late (measured headless 2026-11-28:
    /// 3 frames of delay completes a game, 4 doesn't), so it gets 2.
    ///
    /// The Meets/On is far stricter (an answer more than ~25 ms late
    /// fails) yet works with 3: one side starts and the other only
    /// answers, so the frames pair up one to one and each answer arrives
    /// the very next frame whatever the window. Measured 2026-11-30 with
    /// this class between two cores: a playdate completes at 15, 50 and
    /// 200 ms one-way delay with window 3; with 1, every frame waits a
    /// full round trip, and at 200 ms that passes the 500 ms give-up.
    static func window(for deviceID: String) -> UInt32 {
        deviceID == "connection-v3" || deviceID == "uratama" ? 2 : 3
    }
    /// How long a Tama in the middle of a conversation holds still for the
    /// other one before dropping it and carrying on alone (every engine
    /// uses this). It was half a second, which internet play hits all the
    /// time: a relay hop now and then stalls for longer, and the P's,
    /// whose exchange runs for minutes over the internet, failed every
    /// time (measured headless 2026-12-20: two P's through this port with
    /// 150 ms +0-400 ms of delay fail at 0.5 s, complete at 5 s). Holding
    /// still costs nothing: the Tama's own time stops with it. A friend
    /// who vanishes without the connection closing freezes this Tama for
    /// at most this long, once.
    static let maxWaitNanos: UInt64 = 5_000_000_000

    /// Silence, in frames, after which the conversation counts as over (2
    /// s; the Tamas resend about once a second while they are trying).
    ///
    /// The Connection V3 and the Uratama (window 2) stop after 0.3 s. Online
    /// every frame of the wait is held up by the network, and the Uratama
    /// plays its "Ready" tune right then, so its notes came out in pieces.
    /// Some pauses in the middle of their talk are longer than that; the next
    /// signal just starts it again. Headless, 2026-12-29: they connect as
    /// often as with 120, also when only one side has this.
    private let quietToStop: Int

    private enum Kind: UInt8 { case frame = 1, confirm = 2, done = 3 }

    enum Step {
        /// Run this frame; hand the core these bytes first (may be empty).
        case run(Data)
        /// The other Tama isn't ready for us to go on. Hold still and ask
        /// again shortly.
        case wait
    }

    /// Where outgoing messages go. Set once, by the session that owns
    /// this port, before the port is handed to an engine.
    func setSendHandler(_ handler: (@Sendable (Data) -> Void)?) {
        sending.lock(); defer { sending.unlock() }
        lock.lock(); sendHandler = handler; lock.unlock()
    }

    // MARK: - Emulator thread

    /// At the start of each frame.
    func nextStep() -> Step {
        lock.lock()
        guard talking else { lock.unlock(); return .run(Data()) }
        if bursts { return nextBurstStep() }
        if turns { return nextTurnStep() }
        if sent &- confirmedByPeer >= window || waiting.isEmpty {
            let confirm = confirmationIfNeeded()
            lock.unlock()
            if let confirm { send(confirm) }
            return .wait
        }
        let events = waiting.removeFirst()
        waitingPlayed.removeFirst()
        played &+= 1
        playedEventsThisFrame = !events.isEmpty
        lock.unlock()
        return .run(events)
    }

    /// nextStep() in burst mode. Called with the lock held; unlocks.
    private func nextBurstStep() -> Step {
        // Behind on quiet frames: skip them (they only space bursts out).
        while !inBurst && waiting.count > 1 && waiting[0].isEmpty {
            dropFirstWaiting()
        }
        if waiting.isEmpty {
            if inBurst {
                let confirm = confirmationIfNeeded()
                lock.unlock()
                if let confirm { send(confirm) }
                return .wait
            }
            playedEventsThisFrame = false
            lock.unlock()
            return .run(Data())
        }
        let events = waiting.removeFirst()
        waitingPlayed.removeFirst()
        played &+= 1
        if !events.isEmpty {
            inBurst = true
            burstQuiet = 0
        } else if inBurst {
            burstQuiet += 1
            if burstQuiet >= Self.burstEnd { inBurst = false }
        }
        playedEventsThisFrame = !events.isEmpty
        lock.unlock()
        return .run(events)
    }

    /// nextStep() in turn mode. Called with the lock held; unlocks.
    private func nextTurnStep() -> Step {
        if leader {
            // Run freely. The follower only sends quiet frames; skip any we
            // are behind on.
            while waiting.count > 1 && waiting[0].isEmpty { dropFirstWaiting() }
            if waiting.isEmpty {
                playedEventsThisFrame = false
                playedEventsLastFrame = false
                lock.unlock()
                return .run(Data())
            }
        } else {
            // Start from the frame in which the other saw the end of our
            // transmission.
            while let first = waiting.first, first.isEmpty, Int32(bitPattern: waitingPlayed[0] &- alignMin) < 0 {
                dropFirstWaiting()
            }
            if waiting.isEmpty {
                let confirm = confirmationIfNeeded()
                // Both finished transmitting at the same moment, so both
                // follow and wait for a frame neither will send (until the
                // 5 s give-up): lead again.
                let stuck = peerHolds
                if stuck {
                    leader = true
                    peerHolds = false
                    playedEventsThisFrame = false
                    playedEventsLastFrame = false
                }
                lock.unlock()
                if let confirm { send(confirm) }
                return stuck ? .run(Data()) : .wait
            }
        }
        let events = waiting.removeFirst()
        waitingPlayed.removeFirst()
        played &+= 1
        playedEventsThisFrame = !events.isEmpty
        // The other has finished transmitting: our turn to lead.
        if !leader && events.isEmpty && playedEventsLastFrame { leader = true }
        playedEventsLastFrame = !events.isEmpty
        lock.unlock()
        return .run(events)
    }

    /// At the end of each frame, with what this Tama transmitted during
    /// it (usually nothing).
    func finishFrame(_ events: Data) {
        lock.lock()
        if !events.isEmpty { transmissions &+= 1 }
        if !talking {
            guard !events.isEmpty, !closed else { lock.unlock(); return }
            startTalking(leads: true)
        }
        if events.isEmpty && !playedEventsThisFrame {
            quietFrames += 1
        } else {
            quietFrames = 0
        }
        if rush {
            // Both spoke in the last second or so, and half of the last 32
            // frames had a signal: not the odd one of a game being played.
            said = said << 1 | (events.isEmpty ? 0 : 1)
            heard = heard << 1 | (playedEventsThisFrame ? 1 : 0)
            rushing = said != 0 && heard != 0 && UInt32(truncatingIfNeeded: said | heard).nonzeroBitCount >= 16
        }
        playedEventsThisFrame = false
        var message: Data
        if quietFrames >= quietToStop && peerQuietFrames >= quietToStop - quietToStop / 6 {
            stopTalking()
            message = Data([Kind.done.rawValue])
        } else {
            message = Data([Kind.frame.rawValue])
            appendCount(played, to: &message)
            message.append(UInt8(min(quietFrames, 255)))
            message.append(events)
            sent &+= 1
            peerHolds = false
            playedReported = played
            if turns {
                // Just finished transmitting: follow until the other has
                // seen all of it.
                if events.isEmpty && transmittedLastFrame {
                    leader = false
                    alignMin = sent
                }
                transmittedLastFrame = !events.isEmpty
            }
        }
        lock.unlock()
        send(message)
    }

    /// Waited as long as is reasonable (the other Tama was paused, closed
    /// or lost). Drop the conversation and run normally again.
    func giveUpWaiting() {
        if let swap {
            ls_give_up(swap)
            flushQuick(waiting: false)
            return
        }
        lock.lock()
        stopTalking()
        lock.unlock()
        send(Data([Kind.done.rawValue]))
    }

    /// The connection is over. An engine that still holds the port, maybe in
    /// the middle of waiting for the other Tama, runs on alone at once,
    /// whatever is still on its way.
    func close() {
        setSendHandler(nil)
        lock.lock(); closed = true; lock.unlock()
        giveUpWaiting()
    }

    // MARK: - Network side

    /// A message from the other Tama arrived.
    func receive(_ message: Data) {
        if let swap {
            message.withUnsafeBytes { raw in
                guard let bytes = raw.bindMemory(to: UInt8.self).baseAddress else { return }
                ls_receive(swap, bytes, Int32(raw.count))
            }
            return
        }
        guard let first = message.first, let kind = Kind(rawValue: first) else { return }
        let body = message.dropFirst()
        var reply: Data?
        lock.lock()
        guard !closed else { lock.unlock(); return }
        switch kind {
        case .frame:
            guard body.count >= 5 else { break }
            let peerPlayed = readCount(body)
            noteConfirmed(peerPlayed)
            peerHolds = false
            peerQuietFrames = Int(body[body.startIndex + 4])
            let events = Data(body.dropFirst(5))
            if !talking && events.isEmpty {
                // Left over from a conversation that has already ended
                // here. Count it so the sender isn't left waiting on it.
                played &+= 1
                reply = confirmationIfNeeded()
            } else {
                if !talking { startTalking(leads: false) }
                waiting.append(events)
                waitingPlayed.append(peerPlayed)
            }
        case .confirm:
            guard body.count >= 4 else { break }
            let count = readCount(body)
            noteConfirmed(count)
            // Only a Tama that holds still sends these.
            peerHolds = turns && talking && count == sent
        case .done:
            stopTalking()
        }
        let handler = sendHandler
        lock.unlock()
        if let reply { handler?(reply) }
    }

    // MARK: - Helpers (call with the lock held)

    /// `leads`: this side started it by transmitting (turn mode).
    private func startTalking(leads: Bool) {
        talking = true
        quietFrames = 0
        peerQuietFrames = 0
        playedEventsThisFrame = false
        leader = leads
        transmittedLastFrame = false
        playedEventsLastFrame = false
        alignMin = 0
        peerHolds = false
    }

    private func dropFirstWaiting() {
        waiting.removeFirst()
        waitingPlayed.removeFirst()
        played &+= 1
    }

    private func stopTalking() {
        talking = false
        rushing = false
        said = 0
        heard = 0
        inBurst = false
        // Nothing is owed in either direction any more.
        played &+= UInt32(waiting.count)
        waiting.removeAll()
        waitingPlayed.removeAll()
        confirmedByPeer = sent
    }

    private func noteConfirmed(_ count: UInt32) {
        // Counts only ever go up; an older message arriving late must not
        // take one back. (Wrap-around would need 800 days of talking.)
        if count > confirmedByPeer && count <= sent { confirmedByPeer = count }
    }

    private func confirmationIfNeeded() -> Data? {
        guard played != playedReported else { return nil }
        playedReported = played
        var message = Data([Kind.confirm.rawValue])
        appendCount(played, to: &message)
        return message
    }

    private func appendCount(_ value: UInt32, to data: inout Data) {
        data.append(UInt8(truncatingIfNeeded: value))
        data.append(UInt8(truncatingIfNeeded: value >> 8))
        data.append(UInt8(truncatingIfNeeded: value >> 16))
        data.append(UInt8(truncatingIfNeeded: value >> 24))
    }

    private func readCount(_ body: Data) -> UInt32 {
        let i = body.startIndex
        return UInt32(body[i]) | UInt32(body[i + 1]) << 8 | UInt32(body[i + 2]) << 16 | UInt32(body[i + 3]) << 24
    }
}

/// Runs one toy through a quick connection (`LinkPort.isQuick`): makes and
/// puts back the copies, and runs frames back to back while the two talk.
/// Stepping thread only. Android: link_quick.c.
final class QuickRun {
    /// Copies there may be at a time.
    static let slots = Int(LS_SLOTS)

    /// What the engine does for it. Every copy goes in one of `slots` slots,
    /// `size` bytes each.
    struct Toy {
        let size: Int
        /// Copies the toy as it is before `frame` runs. No copy from before
        /// `settled` will be gone back to.
        let save: (_ slot: Int, _ to: UnsafeMutablePointer<UInt8>, _ frame: UInt32, _ settled: UInt32) -> Void
        let load: (_ slot: Int, _ from: UnsafePointer<UInt8>, _ frame: UInt32) -> Void
        /// No copy will be gone back to.
        let end: () -> Void
    }

    /// One frame: with these buttons, having heard this. Gives what the toy
    /// sent. `quiet`: frames run back to back, or again, so no sound.
    /// `again`: it ran before.
    typealias Frame = (_ buttons: UInt8, _ heard: UnsafeBufferPointer<UInt8>, _ quiet: Bool, _ again: Bool) -> Data

    /// Of a 16.7 ms screen frame: the rest is for the picture and the sound.
    private static let budgetNanos: UInt64 = 12_000_000

    private let toy: Toy
    private var copies: UnsafeMutablePointer<UInt8>?
    private weak var port: LinkPort?
    private let heard = UnsafeMutablePointer<UInt8>.allocate(capacity: Int(LS_MAXEV))

    /// The two are talking, and frames may be taken back.
    var isTalking: Bool { copies != nil }
    /// What the toy shows may be taken back: keep the last picture.
    private(set) var isUnsure = false

    init(_ toy: Toy) { self.toy = toy }
    deinit { end(); heard.deallocate() }

    /// A screen frame's worth. False if `stop` said so.
    func step(_ port: LinkPort, buttons: UInt8, stop: () -> Bool, frame: Frame) -> Bool {
        guard let swap = port.swap else { return true }
        if self.port !== port {
            ls_attach(swap)
            self.port = port
        }
        var started = DispatchTime.now().uptimeNanoseconds
        while !tick(port, swap, buttons, frame) {
            if stop() { return false }
            if DispatchTime.now().uptimeNanoseconds &- started > LinkPort.maxWaitNanos {
                port.giveUpWaiting()
                started = DispatchTime.now().uptimeNanoseconds
            }
            Thread.sleep(forTimeInterval: 0.001)
        }
        return true
    }

    /// Also when the engine stops.
    func end() {
        isUnsure = false
        guard let copies else { return }
        toy.end()
        copies.deallocate()
        self.copies = nil
    }

    /// False: nothing could run, the other side must answer first.
    private func tick(_ port: LinkPort, _ swap: OpaquePointer, _ buttons: UInt8, _ frame: Frame) -> Bool {
        let started = DispatchTime.now().uptimeNanoseconds
        var ran = false
        while true {
            var step = LsStep()
            ls_next(swap, buttons, heard, &step)
            if step.load >= 0, let copies {
                toy.load(Int(step.load), copies + Int(step.load) * toy.size, step.frame)
            }
            if !step.run { break }
            if step.fresh || step.save < 0 { end() }
            if step.save >= 0 {
                let all = copies ?? UnsafeMutablePointer<UInt8>.allocate(capacity: toy.size * Self.slots)
                copies = all
                toy.save(Int(step.save), all + Int(step.save) * toy.size, step.frame, step.floor)
            }
            let sent = frame(step.buttons, UnsafeBufferPointer(start: heard, count: Int(step.n)), step.again || ls_fast(swap) || ls_unsure(swap), step.again)
            if !sent.isEmpty { port.noteTransmitted() }
            sent.withUnsafeBytes { raw in
                ls_end(swap, raw.bindMemory(to: UInt8.self).baseAddress, Int32(raw.count))
            }
            port.flushQuick(waiting: false)
            ran = true
            // What runs again was already on screen once.
            guard step.again || ls_fast(swap), DispatchTime.now().uptimeNanoseconds &- started < Self.budgetNanos else { break }
        }
        if !ran { port.flushQuick(waiting: true) }
        isUnsure = ls_unsure(swap)
        return ran
    }
}

/// The live connection's port, behind a lock so incoming signal can go
/// straight in from the network's own thread. LiveLink makes the ports on the
/// main actor, one for each pair of toys the players choose. Only the signals
/// meant for the port's pair reach it; what arrives before it is ready is
/// kept for it, or the two sides' frame counts would never match (Android's
/// LinkGate, rule for rule).
final class LinkPortBox: @unchecked Sendable {
    private let lock = NSLock()
    private var port: LinkPort?
    /// The pair `port` is for, and the pair the signals arriving now are for.
    private var ready: LinkSwitch.Counts?
    private var arriving = LinkSwitch.Counts()
    /// nil: no connection.
    private var early: [Data]?
    /// LiveLink has taken over.
    private var isLive = false

    func receive(_ message: Data) {
        lock.lock(); defer { lock.unlock() }
        if let port, ready == arriving {
            port.receive(message)
        } else if let count = early?.count, count < 2_000 {
            early?.append(message)
        }
    }

    /// A LinkSwitch `open` arrived. From the thread the signals arrive on:
    /// its place among them is what counts.
    func opened(_ counts: LinkSwitch.Counts) {
        lock.lock(); defer { lock.unlock() }
        guard early != nil else { return }
        arriving = counts
        early = []
    }

    /// A connection is up and its first port is about to be put in.
    func expectPort() {
        lock.lock(); defer { lock.unlock() }
        guard !isLive else { return }
        arriving = LinkSwitch.Counts()
        early = []
    }

    /// The port for this pair is ready, or there is none (nil). The one
    /// before it is silent when this returns.
    func put(_ new: LinkPort?, for counts: LinkSwitch.Counts = .init()) {
        silence()
        lock.lock(); defer { lock.unlock() }
        isLive = true
        if early == nil { early = [] }
        guard let new else { return }
        port = new
        ready = counts
        guard counts == arriving else { return }
        early?.forEach { new.receive($0) }
        early = []
    }

    /// The engine may be in the middle of waiting for the other Tama on the
    /// old port: that ends now too. Without the lock: the engine may also be
    /// sending something, which is waited for.
    private func silence() {
        lock.lock()
        let old = port
        port = nil
        ready = nil
        lock.unlock()
        old?.close()
    }

    /// The connection is gone: its port falls silent.
    func clear() {
        silence()
        lock.lock(); defer { lock.unlock() }
        early = nil
        isLive = false
    }
}
