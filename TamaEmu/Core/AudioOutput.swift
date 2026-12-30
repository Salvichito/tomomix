import AVFoundation
import os

/// Synthesizes the Tamagotchi's piezo tone as a square wave — the real
/// hardware is a GPIO toggling a buzzer, not a sine source, matching
/// emu.h's "cycle-stamped T0 piezo events". Reads the core's current
/// on/frequency state directly from the emulator thread via the
/// `toneProvider` closure, rather than polling a lock: an aligned
/// Bool/Float read doesn't tear on arm64, the same informal cross-thread
/// pattern the C core and its Android port already rely on elsewhere.
final class AudioOutput {
    private let engine = AVAudioEngine()
    private var phase: Double = 0
    private let toneProvider: () -> (on: Bool, freq: Float)
    private let volumeProvider: () -> Float
    /// Set for a core that makes its own finished audio (T7Emu): fills the
    /// buffer with 16-bit mono samples at `outputFormat`'s rate instead of
    /// the square wave below. `restarted` is true on the first render after
    /// the engine (re)starts, so the core can drop stale buffered audio.
    /// toneProvider then only says whether anything is playing (idle pause).
    typealias PCMProvider = (_ out: UnsafeMutablePointer<Int16>, _ count: Int, _ restarted: Bool) -> Void
    private let pcmProvider: PCMProvider?
    /// Read and cleared by the render thread; set on each engine start.
    private var pcmRestarted = true
    /// Guards the small bits of state below, which are touched from the
    /// main thread (start/stop), the emulator thread (tick) and the
    /// session queue. Never held across an AVAudioEngine call.
    private let stateLock = NSLock()
    private var started = false
    /// Whether the engine *should* be rendering right now — see tick().
    private var engineWanted = false
    private var lastActivityNanos: UInt64 = 0
    private var tapInstalled = false
    /// Held across every engine.start()/pause()/stop(), so a stop() from
    /// the main thread can never interleave with a wake-up in flight on
    /// the session queue and leave the engine running after stop().
    private let engineLock = NSLock()
    private static let log = Logger(subsystem: "com.fluorescente.TamaEmu", category: "Audio")

    /// How long after the last beep (or button press) the engine keeps
    /// running before it's paused. The Tama is silent almost all the
    /// time, and a running AVAudioEngine keeps the audio hardware and its
    /// real-time thread awake even while rendering pure silence — measured
    /// at about as much CPU as the emulator itself.
    private static let idleNanos: UInt64 = 2_000_000_000

    /// Per-core trim on top of `VolumeCurve`, so every device sounds about
    /// equally loud at the same slider position (see VolumeCurve.Trim).
    private let loudness: Float

    /// Settings → Speed above 2× on the devices that run whole-device
    /// fast (first-gen, Tama-Go/Friends, V3): the beeps would only chirp,
    /// so they're silent, and the engine stays asleep (no wake-ups while
    /// the toy chirps). Set from the emulator thread; an aligned Bool
    /// read, same informal pattern as toneProvider.
    var isMuted = false
    /// The connected toy that isn't on screen (LocalLink). Kept by whoever
    /// owns the engine; read like isMuted.
    var isQuiet = false

    init(
        toneProvider: @escaping () -> (on: Bool, freq: Float),
        volumeProvider: @escaping () -> Float,
        loudness: Float = VolumeCurve.Trim.squareTone,
        pcmProvider: PCMProvider? = nil
    ) {
        self.loudness = loudness
        self.toneProvider = toneProvider
        self.volumeProvider = volumeProvider
        self.pcmProvider = pcmProvider
        let format = engine.mainMixerNode.outputFormat(forBus: 0)
        let sampleRate = format.sampleRate
        // Preallocated so the real-time render thread never allocates.
        let pcmCapacity = 4096
        let pcmBuffer = UnsafeMutablePointer<Int16>.allocate(capacity: pcmCapacity)
        pcmBuffer.initialize(repeating: 0, count: pcmCapacity)

        let sourceNode = AVAudioSourceNode(format: format) { [weak self] _, _, frameCount, audioBufferList in
            guard let self else { return noErr }
            let amplitude = self.isMuted || self.isQuiet ? 0 : VolumeCurve.amplitude(slider: self.volumeProvider()) * self.loudness
            let buffers = UnsafeMutableAudioBufferListPointer(audioBufferList)
            if let pcm = self.pcmProvider {
                let restarted = self.pcmRestarted
                self.pcmRestarted = false
                let scale = amplitude / 32768
                var done = 0
                let total = Int(frameCount)
                while done < total {
                    let n = min(pcmCapacity, total - done)
                    pcm(pcmBuffer, n, restarted && done == 0)
                    for i in 0..<n {
                        let sample = Float(pcmBuffer[i]) * scale
                        for buffer in buffers {
                            buffer.mData?.assumingMemoryBound(to: Float.self)[done + i] = sample
                        }
                    }
                    done += n
                }
                return noErr
            }
            let (on, freq) = self.toneProvider()
            var localPhase = self.phase
            for frame in 0..<Int(frameCount) {
                var sample: Float = 0
                if on, freq > 0, amplitude > 0 {
                    sample = localPhase < 0.5 ? amplitude : -amplitude
                    localPhase += Double(freq) / sampleRate
                    if localPhase >= 1.0 { localPhase -= 1.0 }
                }
                for buffer in buffers {
                    buffer.mData?.assumingMemoryBound(to: Float.self)[frame] = sample
                }
            }
            self.phase = localPhase
            return noErr
        }

        engine.attach(sourceNode)
        engine.connect(sourceNode, to: engine.mainMixerNode, format: format)
    }

    /// Every AVAudioSession call (`setCategory`, `setActive`) and every
    /// engine wake-up runs on this queue rather than the caller's thread:
    /// AVAudioSession itself warns that calling them synchronously on the
    /// main thread can cause real UI unresponsiveness, and the emulator
    /// thread must never wait on the audio hardware. Every caller already
    /// treats audio as fire-and-forget, best-effort.
    private static let sessionQueue = DispatchQueue(label: "TamaEmu.AudioSession", qos: .userInitiated)

    /// How many AudioOutputs are between start() and stop(). Only touched
    /// on sessionQueue. The session is shared by the whole app, so it's
    /// only ever released when the last one stops.
    private static var runningCount = 0

    func start() {
        stateLock.lock()
        guard !started else { stateLock.unlock(); return }
        started = true
        // Starts warm: a Tama usually plays its jingle right after boot.
        engineWanted = true
        lastActivityNanos = DispatchTime.now().uptimeNanoseconds
        stateLock.unlock()
        Self.sessionQueue.async { [weak self] in
            Self.runningCount += 1
            Self.setCategoryNow()
            try? AVAudioSession.sharedInstance().setActive(true)
            self?.syncEngine()
        }
    }

    /// Call from the emulator thread, about once per frame. Costs a lock
    /// and a clock read — no extra wake-ups of its own. Wakes the engine
    /// the moment a tone starts and lets it go back to sleep once the Tama
    /// has been quiet for `idleNanos`.
    ///
    /// A held button counts as activity too: nearly every press is
    /// answered with a beep a few frames later, so waking on the press
    /// gives the audio hardware a head start and the beep's first few
    /// milliseconds aren't lost to its start-up time.
    func tick(buttonsDown: Bool) {
        let active = !isMuted && !isQuiet && (buttonsDown || toneProvider().on)
        let now = DispatchTime.now().uptimeNanoseconds
        stateLock.lock()
        guard started else { stateLock.unlock(); return }
        if active { lastActivityNanos = now }
        let wanted = tapInstalled || now &- lastActivityNanos < Self.idleNanos
        let changed = wanted != engineWanted
        engineWanted = wanted
        stateLock.unlock()
        if changed {
            Self.sessionQueue.async { [weak self] in self?.syncEngine() }
        }
    }

    /// Whether the engine is (or is about to be) rendering. A PCM core
    /// stops making samples while this is false, so nothing stale piles up.
    var isEngineWanted: Bool {
        stateLock.lock(); defer { stateLock.unlock() }
        return started && engineWanted
    }

    /// Brings the engine in line with `engineWanted`. Session queue only.
    private func syncEngine() {
        engineLock.lock()
        defer { engineLock.unlock() }
        stateLock.lock()
        // Never while silenced for the watch or a widget button: in the
        // background iOS refuses the audio session anyway (logged errors).
        let shouldRun = started && engineWanted && !WatchRemote.silenced
        stateLock.unlock()
        if shouldRun, !engine.isRunning {
            // Re-activating an already-active session is a no-op; after a
            // phone call or another app took the session away, this is
            // what gets it back. A failure here (still mid-call, say) is
            // retried naturally on the next beep after an idle period.
            do {
                try AVAudioSession.sharedInstance().setActive(true)
            } catch {
                Self.log.error("setActive failed: \(error.localizedDescription, privacy: .public)")
            }
            pcmRestarted = true
            do {
                try engine.start()
                Self.log.info("engine started, running=\(self.engine.isRunning)")
            } catch {
                Self.log.error("engine.start failed: \(error.localizedDescription, privacy: .public)")
            }
        } else if !shouldRun, engine.isRunning {
            // pause(), not stop(): the audio hardware is released either
            // way, but pause keeps the engine's resources prepared so the
            // next wake-up is as quick as it can be.
            engine.pause()
            Self.log.info("engine paused")
        }
    }

    /// The session category is one app-wide choice, not per Tama, so this
    /// is static — Settings calls it directly when a sound option changes
    /// and it takes effect immediately, whichever engine is running.
    static func applySessionCategory() {
        sessionQueue.async {
            setCategoryNow()
            if runningCount > 0 {
                // Needed for a switch to "Pause other audio" to actually
                // pause what's playing now rather than on the next launch.
                try? AVAudioSession.sharedInstance().setActive(true)
            }
        }
    }

    /// Two independent choices map onto four session set-ups:
    ///
    ///                      mix with others        pause others
    ///   respect silent     .ambient               .soloAmbient
    ///   ignore silent      .playback + mix        .playback
    private static func setCategoryNow() {
        let session = AVAudioSession.sharedInstance()
        let respectSilent = !AppSettings.ignoreSilentSwitch
        let pauseOthers = AppSettings.pauseOtherAudio
        switch (respectSilent, pauseOthers) {
        case (true, false): try? session.setCategory(.ambient)
        case (true, true): try? session.setCategory(.soloAmbient)
        case (false, false): try? session.setCategory(.playback, options: [.mixWithOthers])
        case (false, true): try? session.setCategory(.playback)
        }
    }

    /// When mixing, deliberately does NOT deactivate the shared
    /// AVAudioSession — only the engine. start()/stop() run on every
    /// scenePhase change, so a session that's fully deactivated here and
    /// reactivated on the next foreground is a *cold* activation each
    /// time, which — even with mixing on — has been observed to still
    /// interrupt whatever else (e.g. Music/Spotify) was playing. Leaving
    /// the session active makes that reactivation a no-op instead.
    ///
    /// With "Pause other audio" on it's the opposite: the session is
    /// handed back, telling the paused app it may resume.
    func stop() {
        stateLock.lock()
        guard started else { stateLock.unlock(); return }
        started = false
        engineWanted = false
        stateLock.unlock()
        engineLock.lock()
        engine.stop()
        engineLock.unlock()
        Self.sessionQueue.async {
            Self.runningCount = max(0, Self.runningCount - 1)
            if Self.runningCount == 0, AppSettings.pauseOtherAudio {
                try? AVAudioSession.sharedInstance()
                    .setActive(false, options: [.notifyOthersOnDeactivation])
            }
        }
    }

    /// The exact format the render callback above outputs on — ScreenRecorder
    /// reads this to configure a matching AAC encoder before tapping this
    /// node for a video's audio track.
    var outputFormat: AVAudioFormat { engine.mainMixerNode.outputFormat(forBus: 0) }

    /// Taps the mixer node non-destructively — sourceNode above keeps
    /// rendering to the speaker exactly as before — so ScreenRecorder can
    /// route the Tama's own sound into a video's audio track. Never the
    /// microphone; no extra permission is needed for this.
    ///
    /// The tap goes on from the session queue, under engineLock, like every
    /// other engine call: installing it from the main thread while that
    /// queue was starting or pausing the engine (the engine sleeps when
    /// the Tama is quiet, and recording wakes it) could crash or stall the
    /// first moment of a recording. It takes the mixer's own format at that
    /// moment (format nil), so a route change since the recorder read
    /// `outputFormat` can't make it throw a format mismatch.
    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock) {
        Self.sessionQueue.async { [weak self] in
            guard let self else { return }
            self.engineLock.lock()
            self.engine.mainMixerNode.removeTap(onBus: 0)
            self.engine.mainMixerNode.installTap(onBus: 0, bufferSize: bufferSize, format: nil, block: block)
            self.engineLock.unlock()
        }
        // A recording needs a continuous audio track, silence included, so
        // the engine stays awake for as long as the tap is installed.
        setTapInstalled(true)
    }

    func removeRecordingTap() {
        Self.sessionQueue.async { [weak self] in
            guard let self else { return }
            self.engineLock.lock()
            self.engine.mainMixerNode.removeTap(onBus: 0)
            self.engineLock.unlock()
        }
        setTapInstalled(false)
    }

    private func setTapInstalled(_ installed: Bool) {
        stateLock.lock()
        tapInstalled = installed
        if installed { engineWanted = true }
        stateLock.unlock()
        Self.sessionQueue.async { [weak self] in self?.syncEngine() }
    }
}

/// How the volume slider becomes a sample amplitude. Mirrored exactly in
/// Android's audio.c (and TomoBeeper.kt); change both together.
///
/// Two problems with the old `0.8 * slider²` mapping:
///  * Too loud. 100% was a near-full-scale square wave (about -2 dBFS), far
///    above any other sound on the phone, so at full device volume the
///    usable range was a sliver around 20%.
///  * Too steep where it was usable. Squaring still crams most of the
///    audible change into a small part of the slider.
///
/// Now the slider is linear in decibels: each step of the slider changes
/// the loudness by the same amount, which is how ears judge it. The top is
/// `referenceAmplitude` (a full-on piezo tone at about -27 dBFS, a touch
/// above where people with the phone at full volume had been setting the
/// old slider, ~18–22%, i.e. -31 to -28 dBFS) and the slider spans
/// `rangeDb` below that, curving smoothly into true silence at 0:
///   100% = -27 dBFS, 75% ≈ -37, 50% ≈ -48, 25% ≈ -60, 0% = silent.
/// Above this the phone's own volume buttons take over, like any app.
enum VolumeCurve {
    static let referenceAmplitude: Float = 0.045
    static let rangeDb: Float = 40

    /// 0...1 gain for a slider position, 0 → silent, 1 → 1, linear in dB
    /// in between (the "- 1" only bends the bottom few percent to zero).
    static func gain(slider: Float) -> Float {
        let s = min(max(slider, 0), 1)
        let top = powf(10, rangeDb / 20)
        return (powf(10, rangeDb * s / 20) - 1) / (top - 1)
    }

    static func amplitude(slider: Float) -> Float { referenceAmplitude * gain(slider: slider) }

    /// Loudness trims per core, measured from each core's own synth at full
    /// output (RMS, also A-weighted to account for pitch): the plain square
    /// tone (V1/TamaLib, Tomomix) and T7's envelope at its peak both sit at
    /// about -2 dBFS; V3 and T18 draw their square at 26000/32768, 2 dB
    /// lower; the J2ME MIDI synth gives each voice 0.16 of full scale, so a
    /// tune is 13–16 dB lower (one voice -18 dBFS, two -15). m!x and Pix
    /// are brought to the V3's square in their C bridges, so they share its
    /// trim. Smart plays sampled sounds (peaks about 3x their average), which
    /// its bridge raises as far as 16 bits allow; the last 10 dB are here,
    /// in floating point, so they can't clip (measured on Raw EN, Dec 2026).
    enum Trim {
        static let squareTone: Float = 1
        static let v3T18: Float = 1.26   // +2 dB
        static let smart: Float = 4      // +12 dB
        static let j2me: Float = 5       // +14 dB
    }

    /// The slider position that plays as loud as `old` did under the old
    /// `0.8 * old²` mapping (capped at 100%), so updating doesn't change
    /// anyone's level. Mirrored in Android's Settings.volume.
    static func migrated(fromOld old: Double) -> Double {
        let level = 0.8 * old * old / Double(referenceAmplitude)
        let top = pow(10, Double(rangeDb) / 20)
        return min(max(log10(1 + (top - 1) * min(level, 1)) / (Double(rangeDb) / 20), 0), 1)
    }
}
