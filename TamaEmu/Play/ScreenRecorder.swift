import AVFoundation
import QuartzCore
import SwiftUI

/// Renders the LCD pixels exactly as TamaPageView shows them — same
/// sharp-pixels/scanline AppStorage settings LCDView itself reads — into a
/// single square image (a station's is as wide as `side`, and lower), but unrounded: a saved JPEG/video can't carry
/// alpha, so LCDView's on-screen corner rounding would otherwise flatten
/// to solid black triangles once exported. Shared by the screenshot button
/// and, once per frame, by ScreenRecorder below.
@MainActor
func renderLCDSnapshot(image: CGImage?, side: CGFloat, scale: CGFloat = 3) -> CGImage? {
    let aspect = image.map { CGFloat($0.width) / CGFloat($0.height) } ?? 1
    let renderer = ImageRenderer(content: LCDView(image: image, aspect: aspect, rounded: false).frame(width: side, height: side / aspect))
    renderer.scale = scale
    return renderer.cgImage
}

/// A widget has its own refresh, timer and A/B/C controls. Use two clear
/// spots for the lit icons rather than putting them under those controls.
extension View {
    func widgetIndicator(side: CGFloat, attention: Bool) -> some View {
        position(x: side * (attention ? 0.89 : 0.37), y: side * (attention ? 0.88 : 0.095))
    }
}

/// V3 and Tama-Go/Friends share nine menu lights and an independent call light.
struct WidgetRingIndicators: View {
    let levels: [UInt8]
    let assets: [String]
    let ink: Color
    let side: CGFloat
    let iconSize: CGFloat

    var body: some View {
        let menu = levels.dropLast()
        let selected = menu.indices.max { menu[$0] < menu[$1] }
        ForEach(levels.indices, id: \.self) { i in
            if levels[i] > 0 && (i == selected || i == 9) {
                Image(assets[i])
                    .renderingMode(.template)
                    .resizable()
                    .scaledToFit()
                    .frame(width: iconSize, height: iconSize)
                    .foregroundStyle(ink)
                    .widgetIndicator(side: side, attention: i == 9)
            }
        }
    }
}

/// The P1 screen as a square picture -- drawn at the size it has in the
/// gallery (its icons are a fixed size, so the proportions only hold
/// there) and unrounded, for the same reason as renderLCDSnapshot above.
@MainActor
func renderP1Snapshot(state: P1ScreenState, deviceID: String, scale: CGFloat = 3, widgetIconsOnly: Bool = false) -> CGImage? {
    let renderer = ImageRenderer(content: P1ScreenView(state: state, deviceID: deviceID, rounded: false, widgetIconsOnly: widgetIconsOnly).frame(width: 280, height: 280).environment(\.displayScale, scale))
    renderer.scale = scale
    return renderer.cgImage
}

/// The Tama-Go/Friends screen as a square picture, the same way as
/// renderP1Snapshot above.
@MainActor
func renderT7Snapshot(state: T7ScreenState, isFriends: Bool, scale: CGFloat = 3, widgetIconsOnly: Bool = false) -> CGImage? {
    let renderer = ImageRenderer(content: T7ScreenView(state: state, isFriends: isFriends, rounded: false, widgetIconsOnly: widgetIconsOnly).frame(width: 280, height: 280).environment(\.displayScale, scale))
    renderer.scale = scale
    return renderer.cgImage
}

/// The Connection V3 screen as a square picture, the same way as
/// renderT7Snapshot above.
@MainActor
func renderV3Snapshot(state: V3ScreenState, scale: CGFloat = 3, widgetIconsOnly: Bool = false) -> CGImage? {
    let renderer = ImageRenderer(content: V3ScreenView(state: state, rounded: false, widgetIconsOnly: widgetIconsOnly).frame(width: 280, height: 280).environment(\.displayScale, scale))
    renderer.scale = scale
    return renderer.cgImage
}

/// What ScreenRecorder needs from whichever Tama is on screen: a picture
/// of its display whenever asked, and a way to listen in on its sound.
@MainActor
protocol ScreenRecordable: AnyObject {
    var audioFormat: AVAudioFormat? { get }
    func installRecordingTap(format: AVAudioFormat, bufferSize: AVAudioFrameCount, block: @escaping AVAudioNodeTapBlock)
    func removeRecordingTap()
    /// The display as it should appear in the video, or nil if there's
    /// nothing to show yet.
    func recordingFrame(side: CGFloat) -> CGImage?
}

/// Captures the LCD into an H.264/AAC video file for as long as the record
/// button is held, with the Tama's own audio tapped straight off
/// AudioOutput's mixer node — never the microphone, so no extra
/// permission is ever requested for this.
///
/// `start`/`stop`/`captureFrame` only ever run on the main actor (the same
/// pattern PlayViewModel's own display timer uses). `appendAudio` is the
/// one method that doesn't: it's called directly from AVAudioEngine's
/// real-time render thread via the tap installed in `start`, and touches
/// only this recorder's own audio bookkeeping, never `viewModel` or
/// anything else main-actor-isolated.
///
/// `@unchecked Sendable` because the Timer and audio-tap closures above
/// are themselves `@Sendable` (Foundation/AVFoundation's own doing, not a
/// choice made here) and need to capture `self` to call back into this
/// recorder — the actual cross-thread safety is the manual, per-property
/// reasoning in each method's own doc comment, the same informal pattern
/// AudioOutput uses for its render callback.
final class ScreenRecorder: @unchecked Sendable {
    enum RecorderError: Error {
        case cannotStart
    }

    private var width: CGFloat = 512
    private var height: CGFloat = 512
    private let frameRate: Int32 = 30
    /// The Tomomix frame around the screen, or nil for the plain screen
    /// (Settings → Photos & Videos).
    private var frame: CaptureFrame?

    private var writer: AVAssetWriter?
    private var videoInput: AVAssetWriterInput?
    private var pixelBufferAdaptor: AVAssetWriterInputPixelBufferAdaptor?
    private var audioInput: AVAssetWriterInput?
    private var frameCount: Int64 = 0
    /// When recording started (CACurrentMediaTime), and the last frame's
    /// timestamp. Frames are stamped with the real time they were taken,
    /// never `frameCount / frameRate`: the timer can't always keep up with
    /// 30 fps (the Tomomix frame makes every frame much heavier to draw,
    /// and a busy main thread skips ticks), and counting frames then made
    /// the picture play faster than the sound and run out before it.
    private var startTime: CFTimeInterval = 0
    private var lastVideoTime: CMTime = .invalid
    /// Guards the writer inputs between the audio thread and stop(): the
    /// tap can still fire for a moment after stop() asks for its removal,
    /// and appending after markAsFinished throws (a crash).
    private let finishLock = NSLock()
    private var finished = false
    private var audioSampleCount: Int64 = 0
    private var audioSampleRate: Double = 44_100
    private var captureTimer: Timer?
    private weak var viewModel: (any ScreenRecordable)?

    @discardableResult
    @MainActor
    func start(viewModel: any ScreenRecordable, frame: CaptureFrame? = nil) throws -> URL {
        self.frame = frame
        width = frame?.pixelSize.width ?? 512
        height = frame?.pixelSize.height ?? 512
        if frame == nil, viewModel is PlayViewModel, let sample = viewModel.recordingFrame(side: 64) { // a station is wide
            // Even, as H.264 asks.
            height = (width / 2 * CGFloat(sample.height) / CGFloat(sample.width)).rounded() * 2
        }
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString)
            .appendingPathExtension("mp4")
        let writer = try AVAssetWriter(outputURL: url, fileType: .mp4)

        let videoInput = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264,
            AVVideoWidthKey: Int(width),
            AVVideoHeightKey: Int(height),
        ])
        videoInput.expectsMediaDataInRealTime = true
        let adaptor = AVAssetWriterInputPixelBufferAdaptor(
            assetWriterInput: videoInput,
            sourcePixelBufferAttributes: [
                kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
                kCVPixelBufferWidthKey as String: Int(width),
                kCVPixelBufferHeightKey as String: Int(height),
            ]
        )

        let audioFormat = viewModel.audioFormat ?? AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 1)!
        let audioInput = AVAssetWriterInput(mediaType: .audio, outputSettings: [
            AVFormatIDKey: kAudioFormatMPEG4AAC,
            AVSampleRateKey: audioFormat.sampleRate,
            AVNumberOfChannelsKey: Int(audioFormat.channelCount),
            AVEncoderBitRateKey: 64_000,
        ])
        audioInput.expectsMediaDataInRealTime = true

        guard writer.canAdd(videoInput), writer.canAdd(audioInput) else {
            throw RecorderError.cannotStart
        }
        writer.add(videoInput)
        writer.add(audioInput)
        guard writer.startWriting() else {
            throw writer.error ?? RecorderError.cannotStart
        }
        writer.startSession(atSourceTime: .zero)

        self.writer = writer
        self.videoInput = videoInput
        self.pixelBufferAdaptor = adaptor
        self.audioInput = audioInput
        self.frameCount = 0
        self.startTime = CACurrentMediaTime()
        self.lastVideoTime = .invalid
        self.audioSampleCount = 0
        self.audioSampleRate = audioFormat.sampleRate
        self.viewModel = viewModel

        viewModel.installRecordingTap(format: audioFormat, bufferSize: 1_024) { [weak self] buffer, _ in
            self?.appendAudio(buffer)
        }
        captureTimer = Timer.scheduledTimer(withTimeInterval: 1.0 / Double(frameRate), repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.captureFrame() }
        }

        return url
    }

    @MainActor
    private func captureFrame() {
        guard !finished, let videoInput, videoInput.isReadyForMoreMediaData,
              let pool = pixelBufferAdaptor?.pixelBufferPool,
              let image = viewModel?.recordingFrame(side: frame?.screenSidePoints ?? width)
        else { return }

        var pixelBufferOut: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, pool, &pixelBufferOut)
        guard let pixelBuffer = pixelBufferOut else { return }

        CVPixelBufferLockBaseAddress(pixelBuffer, [])
        if let context = CGContext(
            data: CVPixelBufferGetBaseAddress(pixelBuffer),
            width: CVPixelBufferGetWidth(pixelBuffer),
            height: CVPixelBufferGetHeight(pixelBuffer),
            bitsPerComponent: 8,
            bytesPerRow: CVPixelBufferGetBytesPerRow(pixelBuffer),
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        ) {
            if let frame {
                frame.draw(image, in: context)
            } else {
                context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            }
        }
        CVPixelBufferUnlockBaseAddress(pixelBuffer, [])

        // Real elapsed time, so a slow or skipped tick just holds the
        // previous picture a little longer instead of speeding the video
        // up. The first frame sits at zero so the video doesn't open on
        // nothing; later ones always move forward by at least one tick.
        var time = frameCount == 0
            ? CMTime.zero
            : CMTime(seconds: CACurrentMediaTime() - startTime, preferredTimescale: 600)
        if lastVideoTime.isValid, time <= lastVideoTime {
            time = lastVideoTime + CMTime(value: 1, timescale: 600)
        }
        if pixelBufferAdaptor?.append(pixelBuffer, withPresentationTime: time) == true {
            lastVideoTime = time
            frameCount += 1
        }
    }

    /// Runs on AVAudioEngine's real-time render thread, not the main actor
    /// — touches only `audioInput`/`audioSampleCount`/`audioSampleRate`,
    /// each written by this thread alone for the life of one recording.
    private func appendAudio(_ buffer: AVAudioPCMBuffer) {
        finishLock.lock()
        defer { finishLock.unlock() }
        guard !finished, let audioInput else { return }
        // A buffer the writer can't take is skipped, but its time still
        // passes, so the sound after it stays in step with the picture.
        guard audioInput.isReadyForMoreMediaData else {
            audioSampleCount += Int64(buffer.frameLength)
            return
        }

        // The buffer's own rate, which is what the mixer really runs at
        // (it can differ from the one read when recording started).
        audioSampleRate = buffer.format.sampleRate
        var asbd = buffer.format.streamDescription.pointee
        var formatDescription: CMAudioFormatDescription?
        guard CMAudioFormatDescriptionCreate(
            allocator: kCFAllocatorDefault,
            asbd: &asbd,
            layoutSize: 0,
            layout: nil,
            magicCookieSize: 0,
            magicCookie: nil,
            extensions: nil,
            formatDescriptionOut: &formatDescription
        ) == noErr, let formatDescription else { return }

        var timing = CMSampleTimingInfo(
            duration: CMTime(value: 1, timescale: Int32(audioSampleRate)),
            presentationTimeStamp: CMTime(value: audioSampleCount, timescale: Int32(audioSampleRate)),
            decodeTimeStamp: .invalid
        )
        var sampleBuffer: CMSampleBuffer?
        guard CMSampleBufferCreate(
            allocator: kCFAllocatorDefault,
            dataBuffer: nil,
            dataReady: false,
            makeDataReadyCallback: nil,
            refcon: nil,
            formatDescription: formatDescription,
            sampleCount: CMItemCount(buffer.frameLength),
            sampleTimingEntryCount: 1,
            sampleTimingArray: &timing,
            sampleSizeEntryCount: 0,
            sampleSizeArray: nil,
            sampleBufferOut: &sampleBuffer
        ) == noErr, let sampleBuffer else { return }

        guard CMSampleBufferSetDataBufferFromAudioBufferList(
            sampleBuffer,
            blockBufferAllocator: kCFAllocatorDefault,
            blockBufferMemoryAllocator: kCFAllocatorDefault,
            flags: 0,
            bufferList: buffer.audioBufferList
        ) == noErr else { return }

        audioInput.append(sampleBuffer)
        audioSampleCount += Int64(buffer.frameLength)
    }

    /// Stops capture. `discard: true` throws the partial recording away
    /// (used when the hold never produced anything worth keeping) instead
    /// of finishing the file; otherwise finalizes it and hands back the
    /// finished file's URL via `completion` (nil on failure either way).
    @MainActor
    func stop(discard: Bool, completion: @escaping (URL?) -> Void) {
        captureTimer?.invalidate()
        captureTimer = nil
        // A stop right after the start (before the first timer tick, or
        // before the Tama had a picture) used to finish a file with no
        // video at all, which Photos refuses (PHPhotosErrorDomain 3302).
        // Take one last picture now so the clip always has one.
        if !discard, frameCount == 0 { captureFrame() }
        viewModel?.removeRecordingTap()
        viewModel = nil

        finishLock.lock()
        finished = true
        let audioEnd = CMTime(value: audioSampleCount, timescale: Int32(audioSampleRate))
        finishLock.unlock()

        guard let writer, !discard, frameCount > 0, writer.status == .writing else {
            writer?.cancelWriting()
            completion(nil)
            return
        }
        let url = writer.outputURL
        videoInput?.markAsFinished()
        audioInput?.markAsFinished()
        // The video lasts as long as the longer track, the last picture
        // held to the end, so neither track is cut short.
        let videoEnd = lastVideoTime + CMTime(value: 1, timescale: frameRate)
        writer.endSession(atSourceTime: max(videoEnd, audioEnd))
        // finishWriting's completion handler is itself `@Sendable`
        // (AVFoundation's doing), so it can't capture the local `writer`
        // constant directly — only `self` (capturing it here, `[self]`,
        // rather than the usual `[weak self]`, is deliberate: this
        // recorder has nothing left to do after this closure runs, so
        // there's no reason to let it deallocate before finishWriting's
        // callback fires). `self` is fine to cross that boundary because
        // the class itself is declared `@unchecked Sendable` above.
        writer.finishWriting { [self] in
            // `status` (a plain enum, Sendable for free) is what actually
            // crosses into the Task below — never `writer`/`self` itself.
            let status = self.writer?.status
            // finishWriting's handler fires on an arbitrary queue, never
            // guaranteed to be the main thread — unlike captureFrame's
            // Timer, this genuinely needs a hop back, not just an
            // assumeIsolated assertion.
            Task { @MainActor in
                completion(status == .completed ? url : nil)
            }
        }
    }
}
