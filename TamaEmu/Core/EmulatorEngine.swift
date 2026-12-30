import AVFoundation
import CTama
import Foundation
import Observation
import TamaCore

enum EmulatorError: Error, LocalizedError {
    case unknownDevice(String)
    case romTooLarge(got: Int, max: Int)

    var errorDescription: String? {
        switch self {
        case .unknownDevice(let id):
            return String(localized: "Unknown device '\(id)'.")
        case .romTooLarge(let got, let max):
            return String(localized: "Firmware is \(got) bytes, larger than this device's \(max)-byte ROM.")
        }
    }
}

/// Identifies this core/port's save format to state_load/state_save. Bump
/// this if the Emu struct's meaning changes in a way its own size check
/// wouldn't catch.
private let buildID = "tamaemu-ios-mvp-1"

/// Owns one running Tamagotchi core: a dedicated 60Hz thread stepping the
/// CPU, a thread-safe framebuffer handoff, and save/flash persistence.
final class EmulatorEngine {
    let device: TamaDevice
    let input = InputController()
    /// The Pocket Designer's touch screen.
    let touch = DesignerTouch()
    private let savePaths: SavePaths
    private let emu: UnsafeMutablePointer<Emu>
    private let frameStore: FrameStore

    /// For the line under the name (Settings > Display > Pet Stats).
    let petStats = PetStatsReader()
    private var thread: Thread?
    private let stopLock = NSLock()
    private var shouldStop = false
    private let stoppedSemaphore = DispatchSemaphore(value: 0)

    /// Momentary speed-up while the player holds down on the Tama's
    /// screen — not persisted, not saved, leaves no trace once released.
    /// Guarded the same way stopLock guards shouldStop: set from the main
    /// thread (PlayViewModel), read every frame by runLoop() on the
    /// emulator thread.
    private let fastForwardLock = NSLock()
    private var fastForwardMultiplier: Double = 1.0

    /// 1.0 is normal speed; call with 1.0 again to return to it. A value
    /// above 1.0 advances game time faster than real time — the same
    /// mechanism catch-up already uses, just live and interactive instead
    /// of a one-shot pass. The piezo's own tone frequency is untouched, but
    /// notes play back faster, so sound speeds up right along with the
    /// animation — a deliberate fast-forward effect, not a bug.
    func setFastForward(_ multiplier: Double) {
        fastForwardLock.lock(); fastForwardMultiplier = multiplier; fastForwardLock.unlock()
    }

    private func currentFastForwardMultiplier() -> Double {
        fastForwardLock.lock(); defer { fastForwardLock.unlock() }
        return fastForwardMultiplier
    }

    /// ⋯ "Random Tap" (4U, 4U+): touches something with NFC. Applied by the
    /// emulator thread at the next frame. Not while linked. Safe from any thread.
    func randomTap() {
        linkLock.lock(); pendingTap = true; linkLock.unlock()
    }
    private var pendingTap = false

    private func takeTapRequest() -> Bool {
        linkLock.lock(); defer { pendingTap = false; linkLock.unlock() }
        return pendingTap
    }

    // MARK: - Connecting to another Tama

    /// Set from the main thread (PlayViewModel), read once per frame by
    /// runLoop() on the emulator thread -- same pattern as fastForwardLock.
    private let linkLock = NSLock()
    private var requestedLinkPort: LinkPort?
    /// Emulator thread only (and stop()/deinit, once that thread is gone):
    /// the port the core's link is currently wired to.
    private var attachedLinkPort: LinkPort?

    /// Wires this Tama's infrared to `port` (nil unplugs it). Takes effect
    /// at the start of the next frame. Safe to call at any time, including
    /// before start().
    ///
    /// The core already has a complete model of the infrared hardware and
    /// a shared "bus" between Tamas (link.c); it is simply never given a
    /// partner unless this is called. Here the bus has two seats: seat 0
    /// is this Tama, seat 1 stands in for the remote one -- whatever this
    /// Tama sends lands in seat 1's inbox and is shipped out through the
    /// port, and whatever the port delivers is "sent" from seat 1 so it
    /// lands in this Tama's inbox. No sockets, no core changes.
    func setLinkPort(_ port: LinkPort?) {
        linkLock.lock(); requestedLinkPort = port; linkLock.unlock()
    }

    private func currentRequestedLinkPort() -> LinkPort? {
        linkLock.lock(); defer { linkLock.unlock() }
        return requestedLinkPort
    }

    /// Brings the core's link in step with what was last requested.
    private func syncLink(to port: LinkPort?) {
        guard port !== attachedLinkPort else { return }
        if let port {
            if emu.pointee.link == nil {
                let link = UnsafeMutablePointer<Link>.allocate(capacity: 1)
                memset(link, 0, MemoryLayout<Link>.size)
                emu.pointee.link = link
                emu.pointee.core_id = 0
            }
            // Also on a change of partner: nothing of the previous
            // conversation may leak into the new one.
            link_reset(emu.pointee.link)
            attachedLinkPort = port
        } else {
            detachLink()
        }
    }

    private func detachLink() {
        if let link = emu.pointee.link {
            emu.pointee.link = nil
            link.deallocate()
        }
        attachedLinkPort = nil
    }

    /// See LinkPort.maxWaitNanos.
    private static let linkWaitLimitNanos = LinkPort.maxWaitNanos

    /// Before this frame's CPU stepping: take the other Tama's next frame
    /// and hand it to the core -- waiting for it if it hasn't arrived yet
    /// (see LinkPort for why the two step together). Returns false if a
    /// stop was requested while waiting.
    private func deliverLinkInput() -> Bool {
        guard let port = attachedLinkPort, let link = emu.pointee.link else { return true }
        let started = DispatchTime.now().uptimeNanoseconds
        while true {
            switch port.nextStep() {
            case .run(let data):
                for byte in data {
                    link_tx(link, 1, byte)
                }
                return true
            case .wait:
                stopLock.lock(); let stop = shouldStop; stopLock.unlock()
                if stop { return false }
                if DispatchTime.now().uptimeNanoseconds &- started > Self.linkWaitLimitNanos {
                    port.giveUpWaiting()
                    return true
                }
                Thread.sleep(forTimeInterval: port.isRushing ? 0.0001 : 0.002)
            }
        }
    }

    /// After this frame's CPU stepping: hand the port whatever this Tama
    /// transmitted (usually nothing; the port decides what, if anything,
    /// goes out). The core emits whole events only, so a frame's worth is
    /// always a whole number of them.
    private func collectLinkOutput() {
        guard let port = attachedLinkPort else { return }
        port.finishFrame(takeLinkOutput())
    }

    private func takeLinkOutput() -> Data {
        var out = Data()
        guard let link = emu.pointee.link else { return out }
        while true {
            let byte = link_rx(link, 1)
            if byte < 0 { break }
            out.append(UInt8(truncatingIfNeeded: byte))
        }
        return out
    }

    /// Where this Tama's clock stands against real time, as one fixed
    /// point: "when the core's own emulated-time counter (`emu_secs`) read
    /// `anchorEmuSecs`, the real wall-clock time was `anchorWall`". From
    /// that, the real moment the state is caught up to right now is always
    /// just `anchorWall + (emu_secs - anchorEmuSecs)` (see
    /// `stateWallTime`), and the time still owed is "now" minus that.
    ///
    /// This replaces separately tallying up every way time could be lost
    /// (a catch-up pass cut short by its budget, a stalled frame, a
    /// background pass that iOS suspended half-way and resumed hours
    /// later). Each of those tallies was a place to get it wrong, and
    /// several did: a pass computed its target from the time it *started*,
    /// so anything that delayed its save -- most of all iOS freezing the
    /// process mid-pass -- was recorded as "already caught up" and the
    /// Tama's clock fell behind by exactly that long. Deriving it from how
    /// far the core actually advanced can't drift that way: whatever
    /// didn't get emulated simply stays owed.
    private var anchorWall: Date
    private var anchorEmuSecs: Double

    /// The real wall-clock moment this state is caught up to.
    private var stateWallTime: Date {
        anchorWall.addingTimeInterval(emu.pointee.emu_secs - anchorEmuSecs)
    }

    /// Real seconds this Tama is still behind right now. Only meaningful
    /// while the emulator thread isn't running (it reads `emu`).
    private var owedSeconds: TimeInterval {
        max(0, Date().timeIntervalSince(stateWallTime))
    }

    /// Declares the Tama's clock correct as of this instant -- nothing
    /// owed. For anything that deliberately breaks the timeline: the
    /// player setting the clock, a restart, a recovery reset.
    private func reanchorToNow() {
        anchorWall = Date()
        anchorEmuSecs = emu.pointee.emu_secs
    }

    /// Whether another budgeted catch-up pass would make progress --
    /// PlayViewModel keeps running passes (continueCatchUp) while this
    /// page stays visible, rather than leaving the rest for the next time
    /// this engine is loaded. Always the whole gap (Dec 2026: the
    /// Off/1/6/24 h catch-up limit setting was removed on both apps).
    var canContinueCatchUp: Bool {
        owedSeconds > 0.5
    }

    /// Seconds still owed, for the percent under "Catching up…". Only
    /// meaningful while the emulator thread isn't running.
    var secondsBehind: TimeInterval { owedSeconds }

    /// Polled between batches of steps during catch-up; returning true
    /// stops the pass early. Whatever it didn't reach stays owed.
    private let shouldAbort: (() -> Bool)?

    private let callDetector = CallDetector()
    /// What the pet already called for when catching up began (care_call_news).
    private var callNews = CallNews()
    /// Set by whoever owns this engine to be told when the Tamagotchi
    /// starts calling for attention (M9c wires this to a local
    /// notification). May be called from the emulator thread or from
    /// init()'s catch-up pass — never assume a particular thread.
    var onCallDetected: (() -> Void)?
    /// During catch-up it went on calling for what it already called for
    /// before: the player knows, so it's no new call.
    private let onStillCalling: (() -> Void)?
    /// Told during catch-up how old the pet is.
    private var watch: CatchUpWatch?

    /// Whether a call detected during init()'s catch-up pass should still
    /// invoke `onCallDetected`. BackgroundRefresh wants this (it's the only
    /// chance to notify the player *before* they open the app). The
    /// foreground launch path (PlayViewModel) does not: that catch-up pass
    /// runs because the player just opened the app, so by the time it
    /// could fire, they're already looking at the live screen — a
    /// notification at that point is pure noise, not a heads-up. A call
    /// detected live, during `runLoop()`, always notifies regardless of
    /// this flag — that's a real-time event, not a backlog replay.
    private let notifyOnCatchUpCalls: Bool

    /// The piezo as samples, every note at its exact moment and length
    /// (tone_pcm.h). runLoop() writes it, the audio thread plays it.
    private let sound: OpaquePointer = tone_pcm_new()

    private lazy var audioOutput: AudioOutput = {
        // The closures hold the pointer, not self: deinit frees it only
        // after audioOutput's engine has been stopped by stop().
        let sound = self.sound
        // The render callback's rate is fixed when its engine is made.
        let rate = AudioRate()
        let output = AudioOutput(
            toneProvider: { (tone_pcm_busy(sound), 0) },
            volumeProvider: { Float(AppSettings.playbackVolume) },
            pcmProvider: { out, count, restarted in
                tone_pcm_pull(sound, out, UInt32(count), rate.hz, restarted)
            }
        )
        rate.hz = output.outputFormat.sampleRate
        return output
    }()

    private final class AudioRate { var hz = 48000.0 }

    /// `onCallDetected` must be supplied here, not assigned after — init()
    /// itself may run a catch-up pass that detects a call, and a handler
    /// attached only after init() returns would silently miss it.
    ///
    /// `catchUpWallClockBudget` runs synchronously inside this init(), on
    /// whatever thread constructs it — every real caller (PlayViewModel's
    /// startEngine(), BackgroundRefresh) now does that off the main
    /// thread specifically so this can take however long it actually
    /// needs without the UI appearing to hang. The small 1.0s default
    /// here only matters if some future caller constructs this directly
    /// on a thread that *does* need to stay responsive. Any gap too large
    /// to fully catch up in the given budget isn't lost either way (see
    /// anchorWall) — it's picked up gradually over the next attempt.
    init(
        device: TamaDevice,
        savePaths: SavePaths,
        catchUpWallClockBudget: TimeInterval = 1.0,
        isPaused: Bool = false,
        notifyOnCatchUpCalls: Bool = true,
        shouldAbort: (() -> Bool)? = nil,
        onStillCalling: (() -> Void)? = nil,
        watch: CatchUpWatch? = nil,
        onCallDetected: (() -> Void)? = nil
    ) throws {
        guard let profile = device_find(device.modelID) else {
            throw EmulatorError.unknownDevice(device.id)
        }
        self.device = device
        self.savePaths = savePaths
        self.frameStore = FrameStore(width: device.lcdWidth, height: device.lcdHeight)
        self.notifyOnCatchUpCalls = notifyOnCatchUpCalls
        self.shouldAbort = shouldAbort
        self.onStillCalling = onStillCalling
        self.watch = watch
        self.onCallDetected = onCallDetected

        // Don't assume the caller already created these — state_save/the
        // flash-image write would otherwise fail silently (missing
        // directory) the first time a device is driven without going
        // through the import flow.
        try? savePaths.ensureDirectoriesExist()

        let e = UnsafeMutablePointer<Emu>.allocate(capacity: 1)
        memset(e, 0, MemoryLayout<Emu>.stride)
        e.pointee.dev = profile.pointee
        // Touches the store reader for the 4U's bingo and gashapon, as
        // upstream does.
        e.pointee.auto_touch = true

        let romSize = Int(profile.pointee.rom_size)
        // A station's extra memory follows its ROM (station.c).
        let bufferSize = Int(rom_alloc_size(profile))
        let romBuffer = UnsafeMutablePointer<UInt8>.allocate(capacity: bufferSize)
        romBuffer.initialize(repeating: 0xFF, count: romSize)
        (romBuffer + romSize).initialize(repeating: 0, count: bufferSize - romSize)

        // The live flash image (if any) carries whatever the firmware has
        // saved into it; the pristine import is only the fallback.
        let sourceURL = FileManager.default.fileExists(atPath: savePaths.liveFlashPath.path)
            ? savePaths.liveFlashPath
            : savePaths.importedROMPath
        let romData = try Data(contentsOf: sourceURL)
        guard romData.count <= romSize else {
            romBuffer.deallocate()
            e.deallocate()
            throw EmulatorError.romTooLarge(got: romData.count, max: romSize)
        }
        romData.withUnsafeBytes { raw in
            if let base = raw.bindMemory(to: UInt8.self).baseAddress {
                romBuffer.update(from: base, count: romData.count)
            }
        }
        e.pointee.rom = romBuffer
        self.emu = e

        var why = [CChar](repeating: 0, count: 256)
        let result = savePaths.stateBasePath.path.withCString { base in
            buildID.withCString { bid in
                state_load(e, base, bid, &why, why.count)
            }
        }
        // Before any stepping: catch-up runs right below.
        periph_set_crystal(e)
        let now = Date()
        anchorEmuSecs = e.pointee.emu_secs
        if result == STATE_LOADED {
            // A paused Tama's clock is frozen on purpose: nothing is owed
            // for the time it sat paused, so it's simply current as of now.
            // Clamped to "now" either way -- a state can legitimately be a
            // little ahead of real time (tap-and-hold fast-forward), which
            // is carried as-is so the next stretch away absorbs it, but
            // anything further ahead than that is a changed device clock,
            // not something to wait out.
            // If it's known when it was paused, its save keeps its old time:
            // unpausing moves that on by the pause (SavePaths.skipPause).
            let saved = savePaths.wallTime(forEmuSecs: e.pointee.emu_secs) ?? now
            // A station has nobody in it to live through the time away.
            // The Pocket Designer's clock moves on by itself, in one step.
            if device.isDesigner, !isPaused { designer_time_away(e, now.timeIntervalSince(saved)) }
            let caughtUpTo = device.isStation && !(device.isDesigner && isPaused) ? now
                : isPaused ? (DevicePauseState.pausedAt(device) == nil ? now : saved)
                : CatchUpLimit.start(saved, for: device, now: now)
            anchorWall = caughtUpTo.timeIntervalSince(now) > 3600 ? now : caughtUpTo
            if !isPaused, !device.isStation {
                catchUp(wallClockBudget: catchUpWallClockBudget)
            }
        } else {
            anchorWall = now
            cpu_reset(e)
        }
        applySettings()
    }

    /// Pushes the live-adjustable settings (speed, stay-awake) onto the
    /// running core. Safe to call any time — these are plain struct fields
    /// the core reads every tick, not something requiring a restart, and
    /// Android's own equivalent settings take effect immediately too.
    func applySettings() {
        // Only the toy's clock chip runs faster (rtc_mult), as in upstream's
        // front ends; pictures, buttons and sound keep their pace. runLoop
        // sets it, so never on time away. Android: fam_ctama.c fc_frame.
        speedLock.lock(); speed = max(1, AppSettings.speedMultiplier(for: device)); speedLock.unlock()
        emu.pointee.stay_awake = AppSettings.stayAwake(for: device)
    }

    /// Settings → Speed. Set from the main thread, read every frame by
    /// runLoop() on the emulator thread.
    private let speedLock = NSLock()
    private var speed = 1

    private func currentSpeed() -> Int {
        speedLock.lock(); defer { speedLock.unlock() }
        return speed
    }

    /// Soft reset: same ROM/flash/RAM, just CPU state and the program
    /// counter reset to the firmware's reset vector — "battery out and
    /// in", not a wipe. Only safe to call while the dedicated thread is
    /// stopped (same precondition as save()).
    func resetCPU() {
        cpu_reset(emu)
        reanchorToNow()
    }

    /// Jumps the firmware's own RTC registers straight to a wall-clock
    /// time. This is a JUMP, unlike catch-up (which steps every emulated
    /// second) — matches the Android port's own setClock exactly, writing
    /// through periph_write8 (not a raw ioram poke) so any side effects
    /// periph.c attaches to these addresses still run; in practice none do
    /// for the RTC seconds/minutes/hours registers, confirmed by reading
    /// periph_write8's own dispatch.
    @discardableResult
    func setClock(hour: Int, minute: Int, second: Int) -> Bool {
        guard (0...23).contains(hour), (0...59).contains(minute), (0...59).contains(second) else {
            return false
        }
        func bcd(_ v: Int) -> UInt8 { UInt8((v / 10) << 4 | (v % 10)) }
        periph_write8(emu, 0x301910, bcd(second))
        periph_write8(emu, 0x301914, bcd(minute))
        periph_write8(emu, 0x301918, bcd(hour))
        // The player just told us what time it is -- whatever was still
        // owed from before is moot, and replaying it on the next resume
        // would push the clock they just set ahead by that much.
        reanchorToNow()
        return true
    }

    /// Byte offset into the raw `Emu` struct where each ROM we've mapped
    /// so far keeps its points/wallet total, as a plain little-endian
    /// 16-bit value. Found empirically, one device at a time, by diffing
    /// .state saves while earning/spending a known amount in-game and
    /// watching which byte moved by exactly that amount (confirmed twice
    /// per device, at different points totals, to rule out coincidence).
    /// Each entry is specific to that one ROM's own firmware layout —
    /// there's no reason to expect it to match another device, and it
    /// hasn't (each one really is different). Unlike `setClock`, this
    /// isn't a `periph_write8` call — it's a raw poke into plain working
    /// RAM, not a memory-mapped hardware register, so there's no
    /// dedicated write path to go through.
    ///
    /// The 2026-11-26 entries were found headless instead: set a guessed
    /// spot to 1234, open the status page that shows points, and narrow
    /// the guesses down until "1234G" appeared (P's: also seen going
    /// 300 → 800 when evolving gave +500). Each was checked to still show
    /// the new value after a minute of play. iD L and 4U+ keep a 32-bit
    /// total, so the upper half is cleared too (left alone it showed a
    /// garbled 8-digit number).
    private static let pointsField: [String: (offset: Int, bytes: Int)] = [
        "plus-color": (45792, 2),  // confirmed 750→760 after earning 10
        "id": (45920, 2),          // confirmed 650→680 after earning 30
        "4u-plain": (5220, 2),     // confirmed 260→280 after earning 20
        "id-melody": (45920, 2),   // same spot as the iD
        "idl": (46012, 4),
        // English iD L ("IDLE"): found 2026-12-06 by logging which memory
        // the status page reads; 1234G and 99999G showed, still there a
        // minute later.
        RomLayout.idlEnglish: (46048, 4),
        "ps": (5224, 2),
        "4u": (4956, 4),           // 4U+
        // Found by logging which memory the money page reads: a search
        // that only watched part of the screen had missed it.
        "plus-color-hexa": (45796, 4),
    ]

    /// Which firmware build this Tama runs, for the points and name spots
    /// (see RomLayout). The first 8 MB of a color ROM is never rewritten
    /// by saves at the jump address, so reading it once is enough.
    private lazy var layoutID: String = readFlash { RomLayout.layoutID(modelID: device.modelID, rom: $0) }

    /// Whether Set Points works on this model yet.
    static func supportsPoints(_ deviceID: String) -> Bool {
        pointsField[deviceID] != nil
    }

    /// Sets the points/wallet total for a device in `pointsField`; a
    /// no-op (returns `nil`) for anything not yet mapped there. Clamped
    /// to 0...65535 on 16-bit fields and 0...99999 (the 5 digits the UI
    /// allows) on 32-bit ones. Call only while the engine's thread is
    /// stopped (same precondition as `save()`).
    @discardableResult
    func setPoints(_ value: Int) -> Int? {
        guard let field = Self.pointsField[layoutID] else { return nil }
        let ptr = UnsafeMutableRawPointer(emu).advanced(by: field.offset).assumingMemoryBound(to: UInt8.self)
        let clamped = max(0, min(field.bytes == 4 ? 99999 : 65535, value))
        for i in 0..<field.bytes {
            ptr[i] = UInt8((clamped >> (8 * i)) & 0xFF)
        }
        return clamped
    }

    /// ⋯ "Fill Hearts": hunger and happiness to full (care.c), on the same
    /// models as Set Points. Call only while the engine's thread is
    /// stopped, like `setPoints`.
    func fillHearts() {
        _ = care_fill_hearts(emu)
    }

    /// "Fill Every Heart" (HeartsFill), on an engine that was never started:
    /// fills, and plays a few seconds so the toy settles. Save it after.
    func fillHeartsClosed() -> Bool {
        guard care_fill_hearts(emu) else { return false }
        catchUp(wallClockBudget: 5, seconds: HeartsFill.settleSeconds)
        return true
    }

    /// Writes the owner's name (Settings → Your Name); `bytes` come from
    /// `OwnerName.encode`. Returns false for a model without a known spot.
    /// Call only while the engine's thread is stopped, like `setPoints`.
    @discardableResult
    func setOwnerName(_ bytes: [UInt8]) -> Bool {
        let offset: Int
        switch OwnerName.format(for: layoutID) {
        case .kana5(let o), .color5(let o), .patched5(let o), .latin5(let o), .pairs8(let o): offset = o
        default: return false
        }
        let ptr = UnsafeMutableRawPointer(emu).advanced(by: offset).assumingMemoryBound(to: UInt8.self)
        for (i, b) in bytes.enumerated() { ptr[i] = b }
        return true
    }

    deinit {
        if let link = emu.pointee.link {
            link.deallocate()
        }
        if let rom = emu.pointee.rom {
            rom.deallocate()
        }
        emu.deallocate()
        tone_pcm_free(sound)
    }

    func start() {
        guard thread == nil else { return }
        stopLock.lock(); shouldStop = false; stopLock.unlock()
        let t = Thread { [weak self] in self?.runLoop() }
        t.name = "EmulatorEngine"
        // .userInteractive tells the OS this thread can never be
        // deprioritized, keeping performance cores spun up for as long as
        // the app is open — but runLoop() already paces itself with its
        // own sleep-to-deadline timing, not scheduling priority, so it
        // doesn't need that. .userInitiated still keeps it ahead of
        // ordinary background work without pinning the CPU in a higher
        // power state for the whole session.
        //
        // .utility was tried here on real-device profiler data: it moved
        // ~86% of this thread's CPU time off performance cores and onto
        // efficiency cores (a real, measured power win on paper). But
        // on-device it visibly broke real-time pacing — the OS schedules
        // .utility threads loosely enough that this thread, which needs
        // to run on a precise 60Hz cadence (every emulated frame of game
        // logic depends on it), started missing its own deadlines and the
        // whole Tama visibly ran in slow motion. Confirmed by playing on
        // a real device, not simulator — reverted back to .userInitiated
        // for that reason. Don't retry .utility (or anything lower) here
        // without re-confirming smooth, real-time playback on-device, not
        // just checking the profiler's core-time numbers look better.
        t.qualityOfService = .userInitiated
        thread = t
        // Before the thread, not after: `audioOutput` is a lazy var and
        // the thread's run loop calls audioOutput.tick() straight away.
        // Started the other way round, both threads raced to create it,
        // each got its own copy, and the one that was started here was
        // the one thrown away — no sound at all.
        audioOutput.start()
        t.start()
    }

    /// Signals the emulator thread to stop and blocks until it actually has
    /// — `save()` reads the whole Emu struct, so it must never run while
    /// the thread could still be concurrently stepping it. The 1s timeout
    /// is only a safety net against a true hang; the thread normally exits
    /// within one frame.
    func stop() {
        guard thread != nil else { return }
        stopLock.lock(); shouldStop = true; stopLock.unlock()
        let exited = stoppedSemaphore.wait(timeout: .now() + 1.0) == .success
        thread = nil
        audioOutput.stop()
        // Unplugged before anything saves: the snapshot is a copy of the
        // whole core, and a pointer to this session's link has no business
        // in it. Only once the thread is really gone -- it is the one user.
        if exited { detachLink() }
    }

    /// Pass-throughs for ScreenRecorder — see AudioOutput's own doc
    /// comments for why tapping the mixer node is safe to do alongside
    /// normal playback and never touches the microphone.
    var audioFormat: AVAudioFormat { audioOutput.outputFormat }

    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        audioOutput.installRecordingTap(format: format, bufferSize: bufferSize, block: block)
    }

    func removeRecordingTap() {
        audioOutput.removeRecordingTap()
    }

    /// Not heard: the connected toy that isn't on screen (LocalLink).
    var isQuiet: Bool {
        get { audioOutput.isQuiet }
        set { audioOutput.isQuiet = newValue }
    }

    /// Read-only look at the Tama's flash image (firmware + everything it
    /// has stored, downloads included). Call only after stop() has
    /// returned.
    func readFlash<T>(_ body: (UnsafeBufferPointer<UInt8>) -> T) -> T {
        body(UnsafeBufferPointer(start: emu.pointee.rom, count: Int(emu.pointee.dev.rom_size)))
    }

    /// Lets `body` change the flash image in place -- the same bytes the
    /// firmware programs when it stores something itself -- and marks it
    /// to be written out by the next save(), which also re-stamps the
    /// snapshot so the two keep matching. The CPU/RAM state is untouched,
    /// so the Tama carries on exactly where it was. Call only after stop()
    /// has returned.
    func editFlash<T>(_ body: (UnsafeMutableBufferPointer<UInt8>) -> T) -> T {
        let result = body(UnsafeMutableBufferPointer(start: emu.pointee.rom, count: Int(emu.pointee.dev.rom_size)))
        emu.pointee.flash_dirty = true
        return result
    }

    /// Set when the once-a-minute save couldn't write the flash image, so
    /// the next save tries again. Only touched on the emulator thread's
    /// behalf through this lock.
    private let flashLock = NSLock()
    private var flashUnsaved = false

    private func setFlashUnsaved(_ value: Bool) {
        flashLock.lock(); flashUnsaved = value; flashLock.unlock()
    }

    private func flashNeedsWriting() -> Bool {
        flashLock.lock(); let unsaved = flashUnsaved; flashLock.unlock()
        return emu.pointee.flash_dirty || unsaved
            || !FileManager.default.fileExists(atPath: savePaths.liveFlashPath.path)
    }

    /// Persists the full snapshot and, if the firmware has written to its
    /// flash, the live flash image too. Call only after stop() has
    /// returned — never while the emulator thread might still be running.
    func save() {
        // The once-a-minute save writes the same files.
        AutoSave.finish()
        let writeFlash = flashNeedsWriting()
        let (flashWritten, note) = Self.write(emu, to: savePaths, flash: writeFlash, caughtUpTo: stateWallTime)
        note?()
        if flashWritten {
            emu.pointee.flash_dirty = false
            setFlashUnsaved(false)
        }
    }

    /// The once-a-minute save (AutoSave): copies the whole core, flash image
    /// included, between two frames on the emulator thread. Writing it, and
    /// checksumming the flash image (megabytes), happens on AutoSave's queue
    /// while the Tama plays on.
    private func snapshotForSaving() -> AutoSave.Write? {
        guard let rom = emu.pointee.rom else { return nil }
        let writeFlash = flashNeedsWriting()
        let romSize = Int(rom_alloc_size(&emu.pointee.dev))
        let romCopy = UnsafeMutablePointer<UInt8>.allocate(capacity: romSize)
        romCopy.initialize(from: rom, count: romSize)
        let copy = UnsafeMutablePointer<Emu>.allocate(capacity: 1)
        copy.initialize(from: emu, count: 1)
        copy.pointee.rom = romCopy
        copy.pointee.link = nil
        let caughtUpTo = stateWallTime
        emu.pointee.flash_dirty = false
        setFlashUnsaved(false)
        return { [savePaths, weak self] in
            let (flashWritten, note) = Self.write(copy, to: savePaths, flash: writeFlash, caughtUpTo: caughtUpTo)
            if !flashWritten { self?.setFlashUnsaved(true) }
            copy.deallocate()
            romCopy.deallocate()
            return note
        }
    }

    /// Writes one core's files. `flashWritten` is false if its flash image was
    /// due and couldn't be written; `note` is what to set in UserDefaults
    /// afterwards (see AutoSave.Write).
    private static func write(_ emu: UnsafeMutablePointer<Emu>, to savePaths: SavePaths, flash: Bool, caughtUpTo: Date) -> (flashWritten: Bool, note: (() -> Void)?) {
        // Flash first, snapshot second. The snapshot records a checksum of
        // the flash it belongs with and is refused on the next load if the
        // file on disk doesn't match (the Tama then restarts from its
        // flash). Two files can't be written in one indivisible step, so
        // if the app is killed between them, this order leaves the newest
        // flash with an older snapshot -- a restart that still has the
        // latest in-game save -- rather than the other way round.
        //
        // Also written whenever the file is simply missing, not only when
        // the firmware has changed it: with no file, the next load falls
        // back to the pristine firmware, which no snapshot matches.
        var flashWritten = true
        if flash, let rom = emu.pointee.rom {
            let data = Data(bytesNoCopy: rom, count: Int(emu.pointee.dev.rom_size), deallocator: .none)
            flashWritten = (try? data.write(to: savePaths.liveFlashPath, options: .atomic)) != nil
        }
        var why = [CChar](repeating: 0, count: 256)
        let saved = savePaths.stateBasePath.path.withCString { base in
            buildID.withCString { bid in
                state_save(emu, base, bid, &why, why.count)
            }
        }
        guard saved != 0 else { return (flashWritten, nil) }
        let emuSecs = emu.pointee.emu_secs
        return (flashWritten, {
            // Both describe the same thing -- the real moment this exact
            // state is caught up to -- derived from how far the core
            // actually ran, never from "now". The anchor is what the next
            // load trusts (see SavePaths.clockAnchor for why);
            // lastSavedAt is kept in step for anything still reading it.
            savePaths.clockAnchor = SavePaths.ClockAnchor(emuSecs: emuSecs, wall: caughtUpTo)
            savePaths.lastSavedAt = caughtUpTo
        })
    }

    func latestFrame() -> [UInt32]? {
        frameStore.readIfChanged()
    }

    /// Renders the current frame synchronously, for one-off uses (e.g.
    /// publishing to the widget right after init()'s catch-up pass, before
    /// the dedicated thread has rendered anything into FrameStore yet).
    /// Safe to call before start() (nothing else is touching `emu` yet)
    /// or after stop() has joined (same reasoning as save()).
    func renderCurrentFrame() -> [UInt32] {
        var pixels = [UInt32](repeating: 0xFF000000, count: device.lcdWidth * device.lcdHeight)
        var w: Int32 = 0
        var h: Int32 = 0
        pixels.withUnsafeMutableBufferPointer { buf in
            lcd_render(emu, buf.baseAddress, &w, &h)
        }
        return pixels
    }

    /// Call after every batch of steps (each batch returns on a tone
    /// edge), from any loop (normal real-time or catch-up) — the melody
    /// edge that signals a call can happen at any point in either. `duringCatchUp` controls whether a
    /// detection here is allowed to notify — see `notifyOnCatchUpCalls`.
    private func checkCallDetection(duringCatchUp: Bool = false) {
        if device.isStation { return } // its tunes call nobody
        let detected = callDetector.checkToneEdge(
            toneOn: emu.pointee.tone_on != 0,
            toneFreq: emu.pointee.tone_freq,
            emuSecs: emu.pointee.emu_secs
        )
        guard duringCatchUp else {
            if detected { onCallDetected?() }
            return
        }
        // Time away: only what it wasn't calling for yet is a call.
        let news = Int(care_call_news(emu, &callNews, detected))
        guard notifyOnCatchUpCalls else { return }
        if news == CALL_NEW { onCallDetected?() } else if news == CALL_AGAIN { onStillCalling?() }
    }

    /// Fast-forwards simulated time with no real-time pacing, to catch up
    /// on real time that passed while nothing was running (app closed,
    /// between background wake-ups) — mirrors the Android port's own
    /// catch-up behavior. Capped on wall-clock compute time (checked periodically, not
    /// every step, since that would dominate the cost of catching up
    /// millions of instructions) since BGAppRefreshTask has a strict
    /// execution budget — stopping early here just means less of the gap
    /// got caught up, not a crash or lost progress.
    /// `seconds`: this long instead of what's owed (nextCall).
    private func catchUp(wallClockBudget: TimeInterval = 5.0, seconds: TimeInterval? = nil) {
        // Whatever is owed right now, measured fresh -- not handed in by
        // the caller -- so there's no stale figure to go wrong. Anything
        // beyond what this pass's budget reaches just stays owed for the
        // next pass.
        let cappedSeconds = seconds ?? owedSeconds
        guard cappedSeconds > 0 else { return }
        let startSecs = emu.pointee.emu_secs
        let targetSecs = startSecs + cappedSeconds
        let deadline = DispatchTime.now().uptimeNanoseconds + UInt64(wallClockBudget * 1_000_000_000)
        // Most of a long gap is spent halted (device asleep, nothing to
        // do), where cpu_step would otherwise pace itself at a fixed 16
        // cycles per call — fine for live play, but during an unpaced
        // catch-up that per-call overhead (not actual work) dominates,
        // and scales with the device's own clock speed. The 4096 here
        // strides through halted time in bigger jumps instead — runLoop()
        // keeps calling plain cpu_step(), so live play is untouched.
        //
        // The stepping itself runs in batches inside C (cpu_run_catchup)
        // rather than one Swift→C round trip per instruction. It hands
        // back control on every tone on/off edge, so checking the melody
        // after each return sees exactly the transitions a per-step check
        // would — primed once up front for a tone already sounding in the
        // loaded state.
        checkCallDetection(duringCatchUp: true)
        while emu.pointee.emu_secs < targetSecs && !emu.pointee.stopped {
            _ = cpu_run_catchup(emu, targetSecs, 4096, 4096)
            checkCallDetection(duringCatchUp: true)
            if watch?.look(stage: care_stage(emu), at: emu.pointee.emu_secs - startSecs) == true { break }
            if DispatchTime.now().uptimeNanoseconds >= deadline { break }
            if shouldAbort?() == true { break }
        }

        // A long, unpaced catch-up can run millions of steps in one go —
        // far more than normal real-time play ever does between saves —
        // so a rare core edge case (wild jump, bad decode) is far more
        // likely to actually fire here. `stop()` sets `emu.pointee.stopped`
        // permanently (cleared only by cpu_reset), and runLoop() gates its
        // own stepping on that same flag, so leaving it set would freeze
        // the engine — and whatever was on screen at the moment it died —
        // forever. Recovering here, the same way a corrupt/missing save
        // already falls back to cpu_reset() in init(), costs the Tama's
        // exact position but is far better than a permanently dead screen.
        if emu.pointee.stopped {
            cpu_reset(emu)
            reanchorToNow()
        }
    }

    /// Runs another budgeted pass against whatever is still owed after a
    /// previous pass ran out of wall-clock time — call only before
    /// `start()`, never once the live thread is running (both touch `emu`
    /// with no synchronization between them).
    func continueCatchUp(wallClockBudget: TimeInterval) {
        catchUp(wallClockBudget: wallClockBudget)
    }

    /// NextCallAlerts: plays a copy of the saved pet ahead to its next call
    /// after `behind` seconds. Seconds from the save to it (nil: none), how
    /// far it looked and when it first grows up (nil: not seen; looked for up
    /// to `enough` seconds after `behind` once a call is found), or nil if `shouldAbort` stopped it. Saves nothing.
    static func nextCall(
        device: TamaDevice, savePaths: SavePaths,
        from behind: TimeInterval, maxSeconds: TimeInterval, enough: TimeInterval, wallClockBudget: TimeInterval,
        shouldAbort: @escaping () -> Bool
    ) -> (call: TimeInterval?, looked: TimeInterval, grew: TimeInterval?)? {
        let deadline = Date().addingTimeInterval(wallClockBudget)
        // "Paused" only keeps init() from catching up by itself.
        guard let engine = try? EmulatorEngine(device: device, savePaths: savePaths, isPaused: true,
                                               shouldAbort: shouldAbort) else { return nil }
        let start = engine.emu.pointee.emu_secs
        func played() -> TimeInterval { engine.emu.pointee.emu_secs - start }
        if behind > 0 {
            engine.catchUp(wallClockBudget: wallClockBudget, seconds: behind)
            guard !shouldAbort(), played() > behind - 1 else { return nil }
        }
        let watch = CatchUpWatch(enough: enough), before = played()
        engine.watch = watch
        engine.onCallDetected = watch.heardCall
        engine.catchUp(wallClockBudget: max(0, deadline.timeIntervalSinceNow), seconds: maxSeconds - played())
        // The core crashed and was reset: what it did isn't what the pet will do.
        guard engine.anchorEmuSecs == start else { return nil }
        let call = watch.callAt.map { before + $0 }
        if call == nil, shouldAbort() { return nil }
        return (call, played(), watch.grewAt.map { before + $0 })
    }

    private func runLoop() {
        let frameNanos: UInt64 = 1_000_000_000 / 60
        var nextDeadlineNanos = DispatchTime.now().uptimeNanoseconds + frameNanos
        var pixels = [UInt32](repeating: 0xFF000000, count: device.lcdWidth * device.lcdHeight)
        var w: Int32 = 0
        var h: Int32 = 0

        // Accumulated across iterations, matching the Android port's own
        // `t_ziel` — NOT recomputed fresh from emu_secs each time. Its own
        // comment explains why that distinction matters: if a single frame
        // overshoots (see the cycle ceiling below), recomputing from the
        // new, already-overshot emu_secs would just keep that excess
        // forever; accumulating means the next frame's target is
        // unaffected by the overshoot, so the loop simply skips stepping
        // until real time catches back up to where emu_secs already is —
        // paying the excess back instead of banking it.
        var targetSecs = emu.pointee.emu_secs
        var wakeHold = 0
        var wakeRest = 0
        var tap = RandomTap() // random_tap.c
        var tones = emu.pointee.tone_ev_w
        let autoSave = AutoSave()

        // Quick connections (QuickRun): these go back with the toy.
        var paces = [(target: Double, hold: Int, rest: Int, tones: UInt32)](repeating: (0, 0, 0, 0), count: QuickRun.slots)
        let quick = QuickRun(.init(
            size: Int(emu_copy_size()),
            save: { [emu] slot, to, frame, settled in
                paces[slot] = (targetSecs, wakeHold, wakeRest, tones)
                emu_copy_save(emu, to, frame, settled)
            },
            load: { [emu] slot, from, frame in
                (targetSecs, wakeHold, wakeRest, tones) = paces[slot]
                emu_copy_load(emu, from, frame)
            },
            end: { emu_copy_end() }
        ))

        /// 1/60 s of the toy's time. `quiet`, `again`: see QuickRun.Frame.
        func runFrame(_ held: UInt8, quiet: Bool = false, again: Bool = false) {
            // Settings → Speed: the clock chip's pace. Never while linked.
            let speed = currentRequestedLinkPort() == nil ? currentSpeed() : 1
            let fastForward = quick.isTalking ? 1 : currentFastForwardMultiplier()
            targetSecs += (1.0 / 60.0) * fastForward
            // Mirrors the Android port's own "notbremse" (emergency brake).
            // The firmware's clock isn't constant — e.g. entering its
            // low-power sleep mode mid-frame drops OSC3's ~20MHz down to
            // OSC1's 32.768kHz watch crystal. rtc_tick() computes
            // emu_secs += cycles/hz, so the moment hz collapses, every
            // further cycle in that same frame suddenly represents a much
            // bigger slice of emu_secs — without a ceiling, a handful of
            // cycles right at that transition can masquerade as many
            // real seconds of simulated time. That hits idle animation
            // specifically hard, since sleep/wake cycling is exactly what
            // happens while idling. Capping cycles-per-frame at roughly
            // what full speed would need, plus slack for legitimately
            // catching up a small lag, bounds how bad one transition can
            // be — identical in spirit to upstream's own fix for this.
            let mclk = emu.pointee.cmu.mclk_hz > 0 ? emu.pointee.cmu.mclk_hz : emu.pointee.dev.osc3_hz
            // Scaled by the same fastForward factor as targetSecs above, so
            // a frame fast-forwarding at 2x is actually allowed to run
            // roughly twice the cycles needed to catch its target up within
            // this one real frame, instead of being throttled back down to
            // normal speed by a ceiling sized for 1x.
            let cycleCeiling = emu.pointee.cycles &+ UInt64(mclk / 60.0 * fastForward) &+ 100_000
            // Applied before this frame's cpu_step calls, not after — a
            // press/release that lands anywhere in the current real-time
            // frame is live for the whole of this frame's CPU stepping, so
            // the firmware's interrupt handler can see it immediately
            // instead of only starting next frame. That shaves a full
            // wasted frame (~16ms) off perceived input lag for free: it
            // changes nothing about btn_mask's value or when the ITC edge
            // fires relative to wall-clock time, only how many of this
            // frame's instructions get to react to it.
            // Stay awake (Salvador, Dec 2026): the moment the firmware puts
            // its panel to sleep (Sleep In / Display Off), press C for 9
            // frames. With the panel off, a press only wakes it, so nothing
            // is chosen, and the pet keeps moving instead of freezing on its
            // last picture (also right after catching up). Then 2 s before
            // another try. Android: fam_ctama.c fc_frame.
            // Above 1x Speed too, which keeps the toy awake
            // (cpu_run_frame_awake) but can start with it already asleep.
            var mask = held
            let panelAsleep = !emu.pointee.lcd.sleep_out || !emu.pointee.lcd.disp_on
            let keepAwake = (emu.pointee.stay_awake || speed > 1) && !device.isStation
            // Not while linked: C would cancel a connection.
            if mask == 0, keepAwake, panelAsleep, wakeHold == 0, wakeRest == 0, currentRequestedLinkPort() == nil { wakeHold = 9 }
            if wakeHold > 0 {
                mask |= 0b100
                wakeHold -= 1
                if wakeHold == 0 { wakeRest = 120 }
            } else if wakeRest > 0 {
                wakeRest -= 1
            }
            let tapRequest = takeTapRequest()
            if currentRequestedLinkPort() != nil {
                random_tap_stop(emu, &tap)
            } else if tapRequest {
                random_tap_start(emu, &tap)
            }
            if random_tap_frame(emu, &tap, &mask) == RANDOM_TAP_MISSED { RandomTapNews.post(.missed) }
            periph_buttons(emu, mask)
            if device.isDesigner { emu.pointee.touch_type = Int32(touch.frame()) }
            // The stepping runs in batches inside C (cpu_run_frame), not
            // one instruction at a time from here: per-instruction
            // bookkeeping in Swift cost more than the emulation itself in
            // Debug builds and made slower devices miss the 60Hz deadline
            // (everything in slow motion). It hands back control on every
            // change of the tone, so the melody check after each return sees
            // exactly the transitions a per-step check would, and the sound
            // gets each note at its exact moment.
            let frameStartSecs = emu.pointee.emu_secs
            emu.pointee.rtc_mult = Int32(speed)
            while emu.pointee.emu_secs < targetSecs && emu.pointee.cycles < cycleCeiling && !emu.pointee.stopped {
                if keepAwake {
                    cpu_run_frame_awake(emu, targetSecs, cycleCeiling)
                } else {
                    cpu_run_frame(emu, targetSecs, cycleCeiling)
                }
                if emu.pointee.tone_ev_w != tones {
                    tones = emu.pointee.tone_ev_w
                    let at = (emu.pointee.emu_secs - frameStartSecs) / fastForward * 60
                    tone_pcm_change(sound, at, emu.pointee.tone_on != 0 && !quiet, emu.pointee.tone_freq)
                }
                if !again { checkCallDetection() }
            }
            emu.pointee.rtc_mult = 1
            tone_pcm_end_frame(sound)
        }

        func isStopping() -> Bool {
            stopLock.lock(); defer { stopLock.unlock() }
            return shouldStop
        }

        var shownNanos: UInt64 = 0
        while !isStopping() {
            let port = currentRequestedLinkPort()
            // Two toys on this phone, talking: no pause between frames, no
            // sound, and a picture as often as the screen shows one
            // (LinkPort.rush).
            var rushing = false
            syncLink(to: port)
            let held = input.currentMask()
            if let port, port.isQuick {
                let went = quick.step(port, buttons: held, stop: isStopping) { buttons, heard, quiet, again in
                    for byte in heard { link_tx(emu.pointee.link, 1, byte) }
                    runFrame(buttons, quiet: quiet, again: again)
                    return takeLinkOutput()
                }
                if !went { break }
            } else {
                quick.end()
                if !deliverLinkInput() { break }
                rushing = attachedLinkPort?.isRushing ?? false
                runFrame(held, quiet: rushing)
                collectLinkOutput()
            }
            audioOutput.tick(buttonsDown: input.currentMask() != 0)

            let shownAgo = DispatchTime.now().uptimeNanoseconds &- shownNanos
            if !quick.isUnsure, !rushing || shownAgo > 15_000_000 {
                shownNanos = DispatchTime.now().uptimeNanoseconds
                pixels.withUnsafeMutableBufferPointer { buf in
                    lcd_render(emu, buf.baseAddress, &w, &h)
                }
                frameStore.write(pixels)
                petStats.look { care_stats(emu) }
            }
            autoSave.tick(linked: attachedLinkPort != nil) { self.snapshotForSaving() }

            let nowNanos = DispatchTime.now().uptimeNanoseconds
            if rushing {
                nextDeadlineNanos = nowNanos
            } else if nextDeadlineNanos > nowNanos {
                Thread.sleep(forTimeInterval: Double(nextDeadlineNanos - nowNanos) / 1_000_000_000)
            } else {
                // Overran this frame's budget — the next iteration just
                // starts immediately with no sleep. Deliberately NOT
                // corrected live by running extra cycles (that visibly
                // speeds up animation; see the fixed 1/60 increment
                // above). The real time lost here, however small or large,
                // isn't lost track of: save() works out where this state
                // stands from how far emu_secs actually advanced (see
                // anchorWall), so the shortfall is simply still owed at
                // the next session-boundary catch-up.
                nextDeadlineNanos = nowNanos
            }
            nextDeadlineNanos += frameNanos
        }
        quick.end()
        stoppedSemaphore.signal()
    }
}

/// Fingers on the Pocket Designer's screen, on their way to the toy
/// (station.c). Android: fam_ctama.c fc_touch.
final class DesignerTouch: @unchecked Sendable {
    private let lock = NSLock()
    private var taps = DesignerTaps()

    /// The area under the finger, 1 to 12 from the top left, or 0 once it lifts.
    func finger(on area: Int) {
        lock.lock(); defer { lock.unlock() }
        designer_finger(&taps, Int32(area))
    }

    /// Once per 1/60 s: the area the toy feels.
    fileprivate func frame() -> Int {
        lock.lock(); defer { lock.unlock() }
        return Int(designer_frame(&taps))
    }
}

/// What a "Random Tap" (⋯ on 4U, 4U+ and Friends) has to tell the player when
/// nothing plays. The gallery shows `message` and clears it.
@MainActor
@Observable
final class RandomTapNews {
    static let shared = RandomTapNews()
    var message: String?

    enum Outcome: Sendable { case missed, noneLeft }

    nonisolated static func supports(_ modelID: String) -> Bool {
        ["4u", "4u-plain", "tamagotchi-friends"].contains(modelID)
    }

    /// From an emulator thread.
    nonisolated static func post(_ outcome: Outcome) {
        Task { @MainActor in
            shared.message = switch outcome {
            case .missed: String(localized: "Nothing happened. Your pet has to be awake, healthy and on its home screen.")
            case .noneLeft: String(localized: "No bumps left today. This device allows 5 a day, and gets 5 more in the morning.")
            }
        }
    }
}
