import Foundation
import Observation
import os
import UIKit
import WatchConnectivity
import WatchKit

/// The watch half of the remote (the phone half is WatchRemote in the iOS
/// app; see it for the message format). Only talks to the phone while this
/// app is in the foreground: lowering the wrist stops everything.
@MainActor
@Observable
final class WatchLink: NSObject {
    /// The Tama's screen, as last sent by the phone.
    private(set) var image: UIImage?
    private(set) var name = ""
    /// True while the phone is running the Tama and sending its screen.
    private(set) var live = false
    /// The phone is still catching the Tama up on time spent asleep.
    private(set) var loading = false
    /// Paused on the phone; a tap here resumes it.
    private(set) var paused = false
    /// What this Tama is played with (WatchControls in the iOS app).
    private(set) var controls = "abc"
    /// Buttons and pads work.
    var ready: Bool { live && !loading && !switching && !paused }
    /// A swipe asked the phone for the next/previous Tama and it hasn't
    /// answered yet (the old picture is dimmed meanwhile).
    private(set) var switching = false
    /// The last hello/ping didn't get through to the phone.
    private(set) var unreachable = false
    /// Hellos/pings in a row that failed. One alone (a brief radio gap)
    /// doesn't stop play: it dimmed the screen and switched the buttons
    /// off until the next ping got through, 3 s or more later.
    @ObservationIgnored private var failures = 0
    /// The phone answered but has no Tama to run (none added yet).
    private(set) var phoneHasNoTama = false

    nonisolated static let log = Logger(subsystem: "com.fluorescente.TamaEmu.watchkitapp", category: "WatchLink")
    @ObservationIgnored private var heartbeat: Timer?
    /// The pad under the finger (0: none), since when, and what the phone
    /// hasn't been told yet.
    @ObservationIgnored private var pad = 0
    @ObservationIgnored private var lastContact = Date.distantPast
    @ObservationIgnored private var unsent: (pads: [Int], gaps: [Double]) = ([], [])
    @ObservationIgnored private var holdTimer: Task<Void, Never>?
    @ObservationIgnored private var shutterDown = false
    /// The screen is up and wants the phone; if the session wasn't ready
    /// yet when it asked, activation finishing says hello for it.
    @ObservationIgnored private var wantsLink = false
    @ObservationIgnored private let session: WCSession? = WCSession.isSupported() ? .default : nil

    /// A tapped notification's Tama, to ask the phone for with the next
    /// hello/ping until the phone answers. Static: the tap can arrive
    /// before the app's WatchLink exists (it may be what launched the app).
    @ObservationIgnored private static var wantedDevice: String?
    @ObservationIgnored private static weak var instance: WatchLink?

    /// A notification about this Tama was tapped on the watch.
    static func requestDevice(_ id: String) {
        wantedDevice = id
        // Already open and talking to the phone: ask right away.
        if let instance, instance.heartbeat != nil { instance.ask("hello") }
    }

    override init() {
        super.init()
        WatchLink.instance = self
        session?.delegate = self
        session?.activate()
    }

    /// The app came to the foreground: wake the Tama on the phone (it can
    /// stay locked in a pocket) and keep it awake with a ping every 3 s.
    func hello() {
        wantsLink = true
        failures = 0
        ask("hello")
        heartbeat?.invalidate()
        let t = Timer(timeInterval: 3, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.ask("ping") }
        }
        RunLoop.main.add(t, forMode: .common)
        heartbeat = t
    }

    /// The app left the foreground: let the phone save and sleep now
    /// rather than waiting for the pings to stop.
    func bye() {
        wantsLink = false
        heartbeat?.invalidate()
        heartbeat = nil
        if let session, session.activationState == .activated, session.isReachable {
            session.sendMessage(["t": "bye"], replyHandler: nil, errorHandler: nil)
        }
        live = false
        loading = false
        switching = false
        holdTimer?.cancel()
        unsent = ([], [])
        pad = 0
        shutterDown = false
    }

    /// Swiped on the screen, or turned the crown: the next (1) or previous (-1) Tama, in the
    /// order of the phone's pages. The phone knows the order; at either
    /// end it just answers with the same Tama. Allowed while the current
    /// one isn't running too, so a synced Tama that is busy on another
    /// device can be swiped past.
    func swipe(_ step: Int) {
        guard !phoneHasNoTama, !switching, let session, session.isReachable else { return }
        switching = true
        ask("hello", step: step)
    }

    private func ask(_ kind: String, step: Int? = nil) {
        guard let session, session.activationState == .activated else { switching = false; return }
        guard session.isReachable else { unreachable = true; live = false; switching = false; return }
        var message: [String: Any] = ["t": kind]
        let wanted = Self.wantedDevice
        if let wanted { message["d"] = wanted }
        if let step { message["go"] = step }
        if kind == "ping", pad == 0, !shutterDown { message["idle"] = true }
        session.sendMessage(message, replyHandler: { reply in
            let copy = reply as NSDictionary
            Task { @MainActor in
                // The phone has it: stop asking (unless another tap came since).
                if wanted != nil, Self.wantedDevice == wanted { Self.wantedDevice = nil }
                self.unreachable = false
                self.apply(copy as! [String: Any])
                if step != nil { self.switching = false }
            }
        }, errorHandler: { error in
            // Usually a timeout while the phone app is still starting up in
            // the background (20 s for a Debug build in the Simulator):
            // keep saying "Waking…", the next ping will get through. Only
            // the phone being out of range counts as unreachable.
            WatchLink.log.error("\(kind, privacy: .public) failed: \(error.localizedDescription, privacy: .public)")
            Task { @MainActor in
                self.failures += 1
                if self.failures > 1 { self.live = false }
                if step != nil { self.switching = false }
            }
        })
    }

    func press(_ button: Int) { send(["t": "down", "b": button]) }
    func release(_ button: Int) { send(["t": "up", "b": button]) }

    /// The pad under the finger, from 1, or 0 when it lifts.
    func touch(_ next: Int) {
        guard next != pad, pad != 0 || ready else { return }
        let landed = pad == 0
        pad = next
        let now = Date()
        unsent.pads.append(next)
        unsent.gaps.append(min(now.timeIntervalSince(lastContact), 0.25))
        lastContact = now
        if landed { WKInterfaceDevice.current().play(.click) }
        guard landed, controls == "smart" else { return sendTouches() }
        // The Smart takes a touch of 0.2 s for a hold, which scrolls and
        // opens menus. A lift that travels slower than its touch could make
        // one of any tap, so a tap goes as a whole once it's over.
        holdTimer = Task {
            try? await Task.sleep(for: .milliseconds(200))
            if !Task.isCancelled { sendTouches() }
        }
    }

    private func sendTouches() {
        holdTimer?.cancel()
        holdTimer = nil
        send(["t": "touch", "p": unsent.pads, "s": unsent.gaps])
        unsent = ([], [])
    }

    func shutter(_ down: Bool) {
        shutterDown = down
        send(["t": "shutter", "on": down])
    }
    func pressAll() { send(["t": "all"]) }
    func resume() { send(["t": "resume"]) }

    private func send(_ message: [String: Any]) {
        guard live, let session, session.isReachable else { return }
        session.sendMessage(message, replyHandler: nil, errorHandler: nil)
    }

    #if DEBUG
    /// Test-only: `simctl launch … -autoPress 0` presses that button once,
    /// a few seconds after the phone first answers live (the Simulator
    /// tools can't tap a watch screen).
    @ObservationIgnored private var autoPressDone = false
    private func autoPressIfRequested() {
        guard !autoPressDone, live, !loading,
              let raw = UserDefaults.standard.string(forKey: "autoPress"), let b = Int(raw) else { return }
        autoPressDone = true
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(3))
            WatchLink.log.notice("autoPress \(b)")
            self.press(b)
            try? await Task.sleep(for: .milliseconds(150))
            self.release(b)
        }
    }
    #endif

    fileprivate func apply(_ message: [String: Any]) {
        guard !message.isEmpty else { return }
        failures = 0
        if let live = message["live"] as? Bool {
            self.live = live
            phoneHasNoTama = !live && (message["name"] as? String ?? "").isEmpty
        }
        loading = (message["loading"] as? Bool) ?? false
        paused = (message["paused"] as? Bool) ?? false
        if let controls = message["controls"] as? String { self.controls = controls }
        if let name = message["name"] as? String, !name.isEmpty { self.name = name }
        if let data = message["img"] as? Data, let img = UIImage(data: data) { image = img }
        #if DEBUG
        autoPressIfRequested()
        #endif
    }

    /// The last picture the phone left behind, for when it isn't open.
    fileprivate func applySaved() {
        guard let context = session?.receivedApplicationContext, !context.isEmpty, !live else { return }
        if let name = context["name"] as? String, !name.isEmpty { self.name = name }
        if let data = context["img"] as? Data, let img = UIImage(data: data) { image = img }
    }
}

extension WatchLink: WCSessionDelegate {
    nonisolated func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {
        Task { @MainActor in
            self.applySaved()
            // Launched from the watch face, the app can still count as
            // "inactive" here even though its screen is up, so this goes by
            // whether the screen asked (wantsLink), not the app state.
            if self.wantsLink || WKApplication.shared().applicationState == .active { self.hello() }
        }
    }

    nonisolated func sessionReachabilityDidChange(_ session: WCSession) {
        Task { @MainActor in
            if session.isReachable {
                if self.heartbeat != nil { self.ask("hello") }
            } else {
                self.unreachable = true
                self.live = false
            }
        }
    }

    nonisolated func session(_ session: WCSession, didReceiveMessage message: [String: Any]) {
        let copy = message as NSDictionary
        Task { @MainActor in self.apply(copy as! [String: Any]) }
    }

    /// Screen pictures: confirming each one is what lets the phone send
    /// the next (see WatchRemote.framesInFlight).
    nonisolated func session(_ session: WCSession, didReceiveMessage message: [String: Any], replyHandler: @escaping ([String: Any]) -> Void) {
        let copy = message as NSDictionary
        replyHandler([:])
        Task { @MainActor in self.apply(copy as! [String: Any]) }
    }

    nonisolated func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) {
        Task { @MainActor in self.applySaved() }
    }
}
