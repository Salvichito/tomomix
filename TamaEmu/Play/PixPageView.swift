import SwiftUI
import AVFoundation
import CoreImage
import PhotosUI
import UIKit.UIGestureRecognizerSubclass
import CPixEmu
import TamaCore

/// One gallery page for a Tamagotchi Pix: its 128x128 color screen in the
/// same frame the color Tamas use, and the A/B/C buttons. Same gestures as
/// every page: tap the screen to pause, hold it to fast-forward (Premium).
/// Same shape as T18PageView, without the Meets/On extras.
struct PixPageView: View {
    let viewModel: PixPlayViewModel

    @Environment(PurchaseManager.self) private var purchases
    /// This Tama's theme; the screen glows only when it's Ambient.
    @AppStorage private var themeRaw: String?
    @State private var showingPaywall = false
    @State private var holdTask: Task<Void, Never>?
    @State private var heldForPaywall = false

    private static let holdThreshold: Duration = .milliseconds(180)

    init(viewModel: PixPlayViewModel) {
        self.viewModel = viewModel
        _themeRaw = AppStorage(AppSettings.Keys.theme(for: viewModel.selectedDevice))
    }

    private var ambientBackgroundEnabled: Bool {
        let device = viewModel.selectedDevice
        return AppTheme.stored(themeRaw, for: device)
            .effective(isPremium: purchases.isPremium, device: device) == .ambient
    }

    var body: some View {
        pageContent
            .sheet(isPresented: $showingPaywall) {
                PaywallView()
            }
    }

    private var pageContent: some View {
        PlayPageStack {
            VStack(spacing: 6) {
                PixShutter(viewModel: viewModel)
                display
            }
        } controls: {
            DeviceNameLabel(device: viewModel.selectedDevice) { viewModel.petStats }

            LinkBadge(isConnectedToy: viewModel.linkPeerName != nil)

            PixButtons(viewModel: viewModel)
                .disabled(viewModel.isLoading || viewModel.isPaused)
            if let errorMessage = viewModel.errorMessage {
                Text(errorMessage)
                    .font(.footnote)
                    .foregroundStyle(.red)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal)
            }
        }
        .padding()
        .onDisappear {
            holdTask?.cancel()
            holdTask = nil
            viewModel.endFastForward()
        }
    }

    private var display: some View {
        ZStack {
            PixLiveLCD(viewModel: viewModel, glow: ambientBackgroundEnabled)
                .shellLogo()
                .overlay(alignment: .topTrailing) {
                    if viewModel.isFastForwarding && !viewModel.isPaused {
                        FastForwardIndicator()
                    }
                }

            if viewModel.isPaused {
                PausedBadge()
            } else if viewModel.isLoading {
                VStack(spacing: 6) {
                    ProgressView()
                        .tint(.white)
                    Text("Catching up…")
                        .font(.caption2)
                    if let percent = viewModel.catchUpPercent {
                        Text(verbatim: "\(percent)%")
                            .font(.caption2.monospacedDigit())
                    }
                }
                .foregroundStyle(.white)
                .padding(10)
                .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }
        }
        .contentShape(Rectangle())
        .gesture(
            ScreenPress(
                onChanged: { if $0.isTapLike { beginPress() } else { holdTask?.cancel() } },
                onEnded: { endPress(tap: $0.isTapLike) }
            )
        )
    }

    private func beginPress() {
        guard holdTask == nil, !viewModel.isPaused else { return }
        holdTask = Task {
            try? await Task.sleep(for: Self.holdThreshold)
            guard !Task.isCancelled else { return }
            guard purchases.isPremium else {
                heldForPaywall = true
                showingPaywall = true
                return
            }
            viewModel.beginFastForward()
        }
    }

    private func endPress(tap: Bool) {
        let wasFastForwarding = viewModel.isFastForwarding
        let wasHeldForPaywall = heldForPaywall
        heldForPaywall = false
        holdTask?.cancel()
        holdTask = nil
        if wasFastForwarding {
            viewModel.endFastForward()
        } else if !wasHeldForPaywall && tap {
            viewModel.togglePauseByHand()
        }
    }
}

/// The live screen on its own, so a new picture re-renders only this view
/// and not the glass buttons next to it (see T18PageView's T18LiveLCD).
private struct PixLiveLCD: View {
    let viewModel: PixPlayViewModel
    let glow: Bool

    var body: some View {
        let framed = LCDView(image: viewModel.screenImage)
            .glassScreenFrame()
        if glow {
            framed.rimGlow(color: viewModel.glowColor)
        } else {
            framed
        }
    }
}

private struct PixButtons: View {
    let viewModel: PixPlayViewModel
    @Environment(\.isEnabled) private var enabled
    @AppStorage(AppSettings.Keys.hapticsEnabled) private var haptics = true
    @State private var contact: Int?
    @Environment(\.playLayout) private var layout

    /// How far the strip reaches past the row: to the page's edges (what
    /// falls outside the page gets no touches), or just short of the screen
    /// when that is on the left.
    private var besideRow: (left: CGFloat, right: CGFloat) {
        let far = max(24, layout.area.width / 2)
        return (layout.besideScreen ? 24 : far, far)
    }

    var body: some View {
        ButtonPad(onPress: { viewModel.pressButton($0) }, onRelease: { viewModel.releaseButton($0) })
            .allowsHitTesting(false)
            .overlay {
                PixPadLayer(contact: $contact, beside: besideRow, touch: viewModel.touch, touchAll: viewModel.touchAll)
                    .padding(.vertical, -PixPadSurface.reach)
                    .padding(.leading, -besideRow.left)
                    .padding(.trailing, -besideRow.right)
                    .allowsHitTesting(enabled)
                    .accessibilityHidden(true)
            }
            .overlay {
                if let contact {
                    Circle().fill(Color.primary.opacity(0.13))
                        .frame(width: ButtonPad.buttonSide)
                        .offset(x: CGFloat(contact - 1) * (ButtonPad.buttonSide + ButtonPad.gap))
                        .allowsHitTesting(false)
                }
            }
            .sensoryFeedback(trigger: contact) { _, new in
                haptics && new != nil ? .impact(weight: .light) : nil
            }
    }
}

private struct PixPadLayer: UIViewRepresentable {
    @Binding var contact: Int?
    let beside: (left: CGFloat, right: CGFloat)
    let touch: (Float?) -> Int?
    let touchAll: () -> Void
    func makeUIView(context: Context) -> PixPadSurface { PixPadSurface() }
    func updateUIView(_ view: PixPadSurface, context: Context) {
        view.contact = { contact = $0 }
        view.beside = beside
        view.touch = touch
        view.touchAll = touchAll
    }
    static func dismantleUIView(_ view: PixPadSurface, coordinator: ()) { _ = view.touch?(nil) }
}

/// The pads and a strip around them, across the page: a swipe that starts
/// anywhere in it is the toy's, never the pager's, which works elsewhere.
/// Next to the pads, only a whole slide across the row counts.
/// Android: PixPads.
/// The toy's pads follow the finger, as on the real one: it tells taps, slides
/// and holds apart itself (see ios_pix_touch).
/// Three fingers down press all three buttons at once, which the Pix asks for
/// to end a playdate.
final class PixPadSurface: UIView {
    /// How far above and below the pads it still counts fingers: three
    /// fingertips side by side don't fit in a row one button tall.
    static let reach: CGFloat = 28
    /// How far it goes left and right of the row.
    var beside: (left: CGFloat, right: CGFloat) = (0, 0)
    /// The row of pads itself.
    var pads: CGRect {
        CGRect(x: beside.left, y: Self.reach, width: max(1, bounds.width - beside.left - beside.right),
               height: max(1, bounds.height - 2 * Self.reach))
    }
    var contact: ((Int?) -> Void)?
    /// Where along the row the finger is, 0...1, or nil once it lifts; tells
    /// which pad (0-2) that is.
    var touch: ((Float?) -> Int?)?
    var touchAll: (() -> Void)?
    private var shown: Int?
    private var tracking = false
    /// Where a finger that started next to the pads did, until it slides.
    private var outside: Float?
    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        let fingers = PixFingerCounter(target: nil, action: nil)
        fingers.cancelsTouchesInView = false
        fingers.onThird = { [weak self] in self?.touchAll?() }
        fingers.onLast = { [weak self] in
            guard let self, !self.tracking else { return }
            self.move(to: nil)
        }
        addGestureRecognizer(fingers)
        let gesture = UILongPressGestureRecognizer(target: self, action: #selector(track(_:)))
        gesture.minimumPressDuration = 0
        gesture.allowableMovement = .greatestFiniteMagnitude
        // It follows the first finger only; PixFingerCounter counts them.
        gesture.delegate = self
        addGestureRecognizer(gesture)
    }
    required init?(coder: NSCoder) { nil }

    private func move(to x: Float?) {
        let pad = touch?(x)
        if pad != shown { shown = pad; contact?(pad) }
    }

    @objc private func track(_ gesture: UILongPressGestureRecognizer) {
        let point = gesture.location(in: self)
        let row = pads
        let x = Float(min(1, max(0, (point.x - row.minX) / row.width)))
        switch gesture.state {
        case .began:
            tracking = true
            outside = row.contains(point) ? nil : x
            follow(x)
        case .changed:
            follow(x)
        default:
            // A quick slide can still be moving as it lifts.
            if gesture.state == .ended { follow(x) }
            tracking = false
            outside = nil
            move(to: nil)
        }
    }

    private func follow(_ x: Float) {
        if let start = outside {
            // From one outer pad's side to the other (ios_pix_touch's bounds).
            guard (start > 2 / 3 && x < 0.44) || (start < 1 / 3 && x > 0.56) else { return }
            outside = nil
            move(to: start)
        }
        move(to: x)
    }
}

extension PixPadSurface: UIGestureRecognizerDelegate {}

/// Tells when the third finger comes down and the last one lifts. Only counts: it never
/// recognizes anything, so it doesn't get in the way of the other gestures. A
/// recognizer sees each touch at once; the pager can hold a view's back.
private final class PixFingerCounter: UIGestureRecognizer {
    var onThird: (() -> Void)?
    var onLast: (() -> Void)?
    private var down = Set<UITouch>()
    private var told = false

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        if down.isEmpty { told = false }
        down.formUnion(touches)
        if down.count >= 3, !told { told = true; onThird?() }
    }
    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) { lifted(touches) }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) { lifted(touches) }
    private func lifted(_ touches: Set<UITouch>) {
        down.subtract(touches)
        if down.isEmpty { onLast?(); state = .failed }
    }
    override func reset() { down.removeAll() }
    override func canPrevent(_ other: UIGestureRecognizer) -> Bool { false }
    override func canBePrevented(by other: UIGestureRecognizer) -> Bool { false }
}

/// The toy's shutter follows the finger: a tap takes the photo, and holding it
/// in the living room opens the camera, as on the real one. Android: PixShutter.
private struct PixShutterButton: View {
    let viewModel: PixPlayViewModel
    @Environment(\.isEnabled) private var isEnabled
    /// @GestureState resets itself when the touch ends or is taken away, so
    /// the shutter is never left pressed.
    @GestureState private var pressing = false

    var body: some View {
        Image(systemName: "camera.fill")
            .frame(width: 84, height: 34)
            .background(.regularMaterial, in: Capsule())
            .opacity(!isEnabled ? 0.45 : pressing ? 0.6 : 1)
            .contentShape(Capsule())
            .gesture(DragGesture(minimumDistance: 0).updating($pressing) { _, state, _ in state = true })
            .onChange(of: pressing) { _, down in viewModel.shutter(down) }
            .onChange(of: isEnabled) { _, enabled in if !enabled { viewModel.shutter(false) } }
            .onDisappear { viewModel.shutter(false) }
            .accessibilityElement()
            .accessibilityLabel("Shutter")
            .accessibilityAddTraits(.isButton)
            // VoiceOver presses it as a whole tap.
            .accessibilityAction { viewModel.gesture(8) }
    }
}

private struct PixShutter: View {
    let viewModel: PixPlayViewModel
    @Environment(\.scenePhase) private var phase
    @State private var camera = PixCamera()
    @State private var front = false
    @State private var live = false
    @State private var unavailable = false
    /// A picture from the photo library standing in for the camera, ready
    /// as the sensor's 320x240 BGRA, and whether it's what the Pix sees now.
    @State private var photo: [UInt8]?
    @State private var usingPhoto = false
    @State private var picking = false
    @State private var pickedItem: PhotosPickerItem?

    /// iPads and phones without a camera get the photo library by default.
    private static let hasCamera = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .unspecified) != nil

    private var active: Bool { viewModel.cameraActive && phase == .active }

    var body: some View {
        HStack(spacing: 8) {
            if viewModel.cameraActive {
                Button { picking = true } label: {
                    Image(systemName: "photo.on.rectangle").frame(width: 44, height: 40)
                }
                .accessibilityLabel("Choose photo")
            }
            PixShutterButton(viewModel: viewModel)
                .disabled(viewModel.isLoading || viewModel.isPaused)
            if viewModel.cameraActive {
                if !Self.hasCamera {
                    // Keeps the shutter centered against the photo button.
                    Color.clear.frame(width: 44, height: 40)
                } else if usingPhoto {
                    Button {
                        usingPhoto = false
                        enable()
                    } label: {
                        Image(systemName: "camera").frame(width: 44, height: 40)
                    }
                    .accessibilityLabel("Use camera")
                } else {
                    Button {
                        front.toggle()
                        if live { enable() }
                    } label: {
                        Image(systemName: "camera.rotate").frame(width: 44, height: 40)
                    }
                    .disabled(!live)
                    .accessibilityLabel("Switch camera")
                }
            }
        }
        .frame(height: 44)
        .buttonStyle(.plain)
        // The game's camera shows the phone's camera live (or a picked
        // photo); the simulated colors are only the fallback when neither
        // can be used.
        .onChange(of: active) { _, value in if value { enable() } else { stop() } }
        .onAppear { if active { enable() } }
        .onDisappear { stop() }
        .photosPicker(isPresented: $picking, selection: $pickedItem, matching: .images)
        .onChange(of: pickedItem) { _, item in
            guard let item else { return }
            pickedItem = nil
            Task { @MainActor in
                guard let data = try? await item.loadTransferable(type: Data.self),
                      let image = UIImage(data: data),
                      let pixels = Self.sensorPixels(image) else { return }
                photo = pixels
                usingPhoto = true
                live = false
                camera.show(pixels, copy: viewModel.coreCopy)
            }
        }
        .alert("Camera unavailable. Pix will use simulated colors.", isPresented: $unavailable) {
            Button("OK", role: .cancel) {}
        }
    }

    private func enable() {
        if usingPhoto, let photo {
            camera.show(photo, copy: viewModel.coreCopy)
            return
        }
        guard Self.hasCamera else {
            // No camera: the photo library is the default.
            if let photo {
                usingPhoto = true
                camera.show(photo, copy: viewModel.coreCopy)
            } else if viewModel.cameraActive {
                picking = true
            }
            return
        }
        Task { @MainActor in
            let allowed = await AVCaptureDevice.requestAccess(for: .video)
            guard viewModel.cameraActive, !usingPhoto else { return }
            guard allowed else { unavailable = true; return }
            live = true
            camera.start(front: front, copy: viewModel.coreCopy) {
                live = false
                unavailable = true
            }
        }
    }

    private func stop() {
        live = false
        camera.stop()
    }

    /// The photo, upright and center-cropped to fill the sensor's 4:3, as BGRA.
    private static func sensorPixels(_ image: UIImage) -> [UInt8]? {
        let w = 320, h = 240
        var pixels = [UInt8](repeating: 0, count: w * h * 4)
        let ok = pixels.withUnsafeMutableBytes { buf -> Bool in
            guard let ctx = CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                      space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue)
            else { return false }
            // UIKit draws top-down, so row 0 ends up as the picture's top.
            ctx.translateBy(x: 0, y: CGFloat(h))
            ctx.scaleBy(x: 1, y: -1)
            ctx.interpolationQuality = .high
            let size = image.size
            guard size.width > 0, size.height > 0 else { return false }
            let scale = max(CGFloat(w) / size.width, CGFloat(h) / size.height)
            let drawn = CGSize(width: size.width * scale, height: size.height * scale)
            UIGraphicsPushContext(ctx)
            image.draw(in: CGRect(x: (CGFloat(w) - drawn.width) / 2, y: (CGFloat(h) - drawn.height) / 2,
                                  width: drawn.width, height: drawn.height))
            UIGraphicsPopContext()
            return true
        }
        return ok ? pixels : nil
    }
}

/// Serializes configuration, frame delivery and shutdown. No microphone or
/// photo library access: a picked photo comes from the system picker.
private final class PixCamera: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, @unchecked Sendable {
    private let queue = DispatchQueue(label: "tomomix.pix.camera")
    private lazy var context = CIContext(options: [.cacheIntermediates: false])
    private var session: AVCaptureSession?
    private lazy var pixels = [UInt8](repeating: 0, count: 320 * 240 * 4)
    /// The core's copy that the toy being shown this runs on.
    private var copy: Int32 = 0

    func start(front: Bool, copy: Int32, failed: @escaping @MainActor () -> Void) {
        queue.async { [self] in
            close()
            self.copy = copy
            let capture = AVCaptureSession()
            let output = AVCaptureVideoDataOutput()
            output.alwaysDiscardsLateVideoFrames = true
            output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
            guard let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: front ? .front : .back),
                  let input = try? AVCaptureDeviceInput(device: device), capture.canAddInput(input) else {
                DispatchQueue.main.async { failed() }
                return
            }
            capture.addInput(input)
            if capture.canSetSessionPreset(.vga640x480) { capture.sessionPreset = .vga640x480 }
            guard capture.canAddOutput(output) else {
                DispatchQueue.main.async { failed() }
                return
            }
            capture.addOutput(output)
            if let link = output.connection(with: .video) {
                // Ask the system which way this camera is mounted: a fixed 90°
                // turned the front camera upside down on some phones.
                let angle = AVCaptureDevice.RotationCoordinator(device: device, previewLayer: nil)
                    .videoRotationAngleForHorizonLevelCapture
                if link.isVideoRotationAngleSupported(angle) { link.videoRotationAngle = angle }
                else if link.isVideoRotationAngleSupported(90) { link.videoRotationAngle = 90 }
                if link.isVideoMirroringSupported {
                    link.automaticallyAdjustsVideoMirroring = false
                    link.isVideoMirrored = front
                }
            }
            output.setSampleBufferDelegate(self, queue: queue)
            session = capture
            capture.startRunning()
        }
    }

    func stop() { queue.async { [self] in close() } }

    /// Shows the Pix a still picture (320x240 BGRA) instead of the camera.
    /// The core keeps the last picture it was given, so once is enough.
    func show(_ photo: [UInt8], copy: Int32) {
        queue.async { [self] in
            close()
            self.copy = copy
            photo.withUnsafeBufferPointer { buf in
                guard let address = buf.baseAddress else { return }
                CoreCopy.run(copy) { ios_pix_camera_bgra(address, 1280) }
            }
        }
    }

    private func close() {
        guard let session else { return }
        session.stopRunning()
        self.session = nil
        CoreCopy.run(copy) { ios_pix_camera_reset() }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard session?.outputs.first === output, let buffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let image = CIImage(cvPixelBuffer: buffer)
        let scale = max(320 / image.extent.width, 240 / image.extent.height)
        let scaled = image.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let crop = CGRect(x: scaled.extent.midX - 160, y: scaled.extent.midY - 120, width: 320, height: 240)
        pixels.withUnsafeMutableBytes { bytes in
            guard let address = bytes.baseAddress else { return }
            context.render(scaled, toBitmap: address, rowBytes: 1280, bounds: crop,
                           format: .BGRA8, colorSpace: CGColorSpaceCreateDeviceRGB())
            CoreCopy.run(copy) { ios_pix_camera_bgra(address.assumingMemoryBound(to: UInt8.self), 1280) }
        }
    }
}
