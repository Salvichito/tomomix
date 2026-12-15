import SwiftUI
import WebKit

/// Test (debug and TestFlight builds only, see isAvailable): the Mixing Meets fan site in the app's own
/// browser, with the running Meets/On standing in for the real toy. The site
/// talks to the toy over Web Bluetooth; Safari and WKWebView have none, so a
/// small script gives the page one whose only "device" is this Tama: its
/// writes go to the emulated Bluetooth module (ios_t18_ble_*) and the
/// module's notifications come back to the page. No radio is involved.
///
/// The web view is kept for the life of the app, so the site's login and
/// page survive closing and reopening the sheet.
@MainActor
final class MixingMeetsBrowser: NSObject, WKScriptMessageHandler, WKNavigationDelegate, WKUIDelegate {
    static let shared = MixingMeetsBrowser()
    /// Still a test: debug builds and TestFlight only, never the App Store
    /// (TestFlight installs carry a sandbox receipt).
    nonisolated static let isAvailable: Bool = {
        #if DEBUG
        return true
        #else
        return Bundle.main.appStoreReceiptURL?.lastPathComponent == "sandboxReceipt"
        #endif
    }()
    static let home = URL(string: "https://mixing-meets.com/")!
    static let hosts: Set<String> = ["mixing-meets.com", "www.mixing-meets.com"]
    private static let handlerName = "tomomixMeets"

    let status = MixingMeetsStatus()
    private(set) lazy var webView: WKWebView = makeWebView()
    /// The Tama whose page opened the sheet.
    weak var tama: T18PlayViewModel?

    private func makeWebView() -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default() // keeps the site's login
        let content = WKUserContentController()
        content.addUserScript(WKUserScript(
            source: Self.pageScript, injectionTime: .atDocumentStart, forMainFrameOnly: true, in: .page
        ))
        content.add(self, contentWorld: .page, name: Self.handlerName)
        config.userContentController = content
        let view = WKWebView(frame: .zero, configuration: config)
        view.navigationDelegate = self
        view.uiDelegate = self
        view.allowsBackForwardNavigationGestures = true
        view.isInspectable = true // Safari's Web Inspector, for this test
        view.load(URLRequest(url: Self.home))
        return view
    }

    // MARK: Page → app

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        let origin = message.frameInfo.securityOrigin
        guard message.webView === webView, message.frameInfo.isMainFrame,
              origin.protocol == "https", Self.hosts.contains(origin.host),
              let body = message.body as? [String: Any],
              let kind = body["kind"] as? String,
              let id = (body["id"] as? NSNumber)?.intValue
        else { return }
        if kind != "write" { log("site: \(kind)") }
        switch kind {
        case "ready":
            guard let tama, tama.webBLEWaitForReady(id: id) else {
                reply(id, error: "Open a running Meets or On in Tomomix first.")
                status.text = "No running Meets/On. Open its page and unpause it."
                return
            }
            status.text = "Site is looking for the toy: on your Tama choose CONNECTION > APP > VISIT (or GO BACK)."
        case "connect":
            reply(id)
            status.text = "Connected to the site."
        case "write":
            guard let numbers = body["data"] as? [NSNumber], (1...60).contains(numbers.count),
                  let tama, tama.webBLEWrite(id: id, bytes: numbers.map { UInt8(truncatingIfNeeded: $0.intValue) })
            else { reply(id, error: "Write refused."); return }
            status.sent += numbers.count
            log("site>", numbers.map { UInt8(truncatingIfNeeded: $0.intValue) })
        case "disconnect":
            tama?.webBLEDisconnect()
            reply(id)
            status.text = "The site disconnected."
        default:
            reply(id, error: "Unknown request.")
        }
    }

    // MARK: Engine → page (main thread)

    func handle(_ event: T18EmulatorEngine.WebBLEEvent) {
        switch event {
        case .ready(let id):
            log("tama: ready")
            status.text = "Toy is ready, talking to the site…"
            reply(id)
        case .written(let id):
            reply(id)
        case .failed(let id, let message):
            log("failed: \(message)")
            reply(id, error: message)
        case .notify(let bytes):
            status.received += bytes.count
            log("tama>", bytes)
            if bytes.count >= 2 { status.lastFromTama = bytes.prefix(4).map { String(format: "%02X", $0) }.joined(separator: " ") }
            send(["kind": "notify", "data": bytes.map { Int($0) }])
        case .module(let up):
            log(up ? "tama: module up" : "tama: module down")
            // The toy switching its Bluetooth off ends the link, as a real phone sees it (after a marriage
            // package the toy does this right away); the site is told the device disconnected.
            if !up {
                status.text = "The Tama closed the connection."
                send(["kind": "lost"])
            }
        case .lost:
            log("tama: lost")
            status.text = "The Tama stopped (page closed or paused). Connect again on the site."
            send(["kind": "lost"])
        }
    }

    // MARK: Traffic log (Copy in the sheet), to see where a stall happens

    private var logLines: [String] = []
    private let logStart = Date()

    private func log(_ what: String, _ bytes: [UInt8] = []) {
        let ms = Int(Date().timeIntervalSince(logStart) * 1000)
        let hex = bytes.map { String(format: "%02X", $0) }.joined(separator: " ")
        logLines.append("\(ms) \(what) \(hex)")
        if logLines.count > 3000 { logLines.removeFirst(500) }
    }

    func copyLog() {
        UIPasteboard.general.string = logLines.joined(separator: "\n")
        status.text = "Log copied (\(logLines.count) lines). Paste it to Claude."
    }

    private func reply(_ id: Int, error: String? = nil) {
        var message: [String: Any] = ["kind": "reply", "id": id]
        if let error { message["error"] = error }
        send(message)
    }

    private func send(_ message: [String: Any]) {
        webView.callAsyncJavaScript(
            "if (window.__tomomixMeets) window.__tomomixMeets(m);",
            arguments: ["m": message], in: nil, in: .page, completionHandler: nil
        )
    }

    // MARK: Navigation

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        // A new page has a fresh script: whatever the old one waited for is gone.
        tama?.webBLEDisconnect()
    }

    /// Links that open a new window open here instead.
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if action.targetFrame == nil { webView.load(action.request) }
        return nil
    }

    // MARK: The page's Bluetooth

    /// Gives the page a navigator.bluetooth with one device, this Tama:
    /// service FFF0, notifications on FFF1, writes on FFF2 (the toy's own).
    private static let pageScript = #"""
    (() => {
      if (window.top !== window || location.protocol !== 'https:' ||
          !/^(www\.)?mixing-meets\.com$/.test(location.hostname)) return;
      const host = window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.tomomixMeets;
      if (!host) return;
      const full = s => '0000' + s + '-0000-1000-8000-00805f9b34fb';
      const uuid = u => typeof u === 'number' ? full(u.toString(16).padStart(4, '0'))
        : (/^[0-9a-f]{4}$/i.test(String(u)) ? full(String(u)) : String(u)).toLowerCase();
      const SERVICE = full('fff0'), NOTIFY = full('fff1'), WRITE = full('fff2');
      const err = (msg, name) => new DOMException(msg, name || 'NetworkError');

      let lastId = 0;
      const pending = new Map();
      const ask = (kind, data, ms) => new Promise((resolve, reject) => {
        const id = ++lastId;
        const timer = setTimeout(() => { pending.delete(id); reject(err('Tomomix did not answer in time.')); }, ms);
        pending.set(id, { resolve, reject, timer });
        host.postMessage({ kind, id, data: data || null });
      });

      const fire = (target, type, handler) => {
        target.dispatchEvent(new Event(type));
        if (typeof target[handler] === 'function') { try { target[handler]({ type, target }); } catch (e) { console.error(e); } }
      };

      const device = new EventTarget();
      const server = { device, connected: false };
      const service = { uuid: SERVICE, isPrimary: true, device };
      const notify = new EventTarget();
      const write = new EventTarget();
      Object.assign(device, { id: 'tomomix', name: 'TMGC_meets', gatt: server });

      const lose = () => {
        const was = server.connected;
        server.connected = false;
        for (const p of pending.values()) { clearTimeout(p.timer); p.reject(err('Disconnected from the Tama.')); }
        pending.clear();
        if (was) fire(device, 'gattserverdisconnected', 'ongattserverdisconnected');
      };

      Object.assign(server, {
        connect: async () => { await ask('connect', null, 10000); server.connected = true; return server; },
        disconnect: () => { if (server.connected) { ask('disconnect', null, 5000).catch(() => {}); lose(); } },
        getPrimaryService: async u => {
          if (uuid(u) !== SERVICE) throw err('No Services matching UUID found in Device.', 'NotFoundError');
          return service;
        },
        getPrimaryServices: async u => (u === undefined || uuid(u) === SERVICE) ? [service] : []
      });
      Object.assign(service, {
        getCharacteristic: async u => {
          const id = uuid(u);
          if (id === NOTIFY) return notify;
          if (id === WRITE) return write;
          throw err('No Characteristics matching UUID found in Service.', 'NotFoundError');
        },
        getCharacteristics: async () => [notify, write]
      });

      // A marriage package (op 22, command 56 at byte 94): once the toy says it has an answer waiting, ask for it
      // at once, as Tomomix's own marriage does (MyMeets: within a millisecond), instead of the site's 0.8 s later;
      // the site's own request that follows is then answered without passing it on. The visit is left as it is.
      let pkOff = -1, pkMarry = false, afterMarry = false, askedRead = false;
      const watch = b => {
        if (b.length === 2 && b[0] === 0xF0 && b[1] === 0x8D) { pkOff = 0; pkMarry = false; return; }
        if (b.length === 2 && b[0] === 0xF0 && b[1] === 0xCD) { afterMarry = pkMarry; pkOff = -1; return; }
        if (pkOff < 0) return;
        if (pkOff <= 94 && pkOff + b.length > 94) pkMarry = b[94 - pkOff] === 56;
        pkOff += b.length;
      };
      const sendBytes = async value => {
        if (!server.connected) throw err('GATT Server is disconnected.');
        const b = value instanceof ArrayBuffer ? new Uint8Array(value)
          : new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
        if (askedRead && b.length === 3 && b[0] === 0xF0 && b[1] === 0x8E && b[2] === 0x0D) { askedRead = false; return; }
        watch(b);
        for (let i = 0; i < b.length; i += 60) await ask('write', Array.from(b.subarray(i, i + 60)), 10000);
      };
      Object.assign(notify, {
        uuid: NOTIFY, service, value: null,
        properties: { notify: true, read: false, write: false, writeWithoutResponse: false, indicate: false },
        startNotifications: async () => notify,
        stopNotifications: async () => notify,
        readValue: async () => { throw err('Not readable.', 'NotSupportedError'); }
      });
      Object.assign(write, {
        uuid: WRITE, service, value: null,
        properties: { notify: false, read: false, write: true, writeWithoutResponse: true, indicate: false },
        writeValue: sendBytes, writeValueWithResponse: sendBytes, writeValueWithoutResponse: sendBytes,
        startNotifications: async () => { throw err('Not notifiable.', 'NotSupportedError'); },
        readValue: async () => { throw err('Not readable.', 'NotSupportedError'); }
      });

      Object.defineProperty(window, '__tomomixMeets', { value: m => {
        if (!m) return;
        if (m.kind === 'reply') {
          const p = pending.get(m.id);
          if (!p) return;
          pending.delete(m.id); clearTimeout(p.timer);
          m.error ? p.reject(err(m.error)) : p.resolve();
        } else if (m.kind === 'notify') {
          const d = m.data;
          if (afterMarry && d.length >= 4 && d[0] === 0xF0 && d[1] === 0x0C && !(d[2] === 0 && d[3] === 2)) {
            afterMarry = false; askedRead = true;
            ask('write', [0xF0, 0x8E, 0x0D], 10000).catch(() => {});
          }
          notify.value = new DataView(Uint8Array.from(m.data).buffer);
          fire(notify, 'characteristicvaluechanged', 'oncharacteristicvaluechanged');
        } else if (m.kind === 'lost') {
          lose();
        }
      } });

      const bluetooth = {
        getAvailability: async () => true,
        getDevices: async () => [],
        // The site's "Connect": answered once the Tama's module is up (APP > VISIT).
        requestDevice: async () => { await ask('ready', null, 120000); return device; },
        addEventListener: () => {}, removeEventListener: () => {}
      };
      Object.defineProperty(Navigator.prototype, 'bluetooth', { configurable: true, get: () => bluetooth });
    })();
    """#
}

@Observable
final class MixingMeetsStatus {
    var text = "Log in, then press Connect on the site."
    var sent = 0
    var received = 0
    var lastFromTama = "–"
}

/// The sheet: the site, a status line and Done. Half height lets the Tama's
/// buttons stay usable underneath; drag up for the full site.
struct MixingMeetsView: View {
    let viewModel: T18PlayViewModel
    @Environment(\.dismiss) private var dismiss
    private let browser = MixingMeetsBrowser.shared

    var body: some View {
        NavigationStack {
            MixingMeetsWebView(webView: browser.webView)
                .ignoresSafeArea(edges: .bottom)
                .safeAreaInset(edge: .top, spacing: 0) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(browser.status.text)
                        Text("From site \(browser.status.sent) bytes · from Tama \(browser.status.received) bytes · last \(browser.status.lastFromTama)")
                            .foregroundStyle(.secondary)
                    }
                    .font(.caption)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal)
                    .padding(.vertical, 6)
                    .background(.bar)
                }
                .navigationTitle("Mixing Meets (test)")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) {
                        Button { browser.webView.reload() } label: { Image(systemName: "arrow.clockwise") }
                    }
                    ToolbarItem(placement: .topBarLeading) {
                        Button { browser.copyLog() } label: { Image(systemName: "doc.on.doc") }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") { dismiss() }
                    }
                }
        }
        .onAppear { browser.tama = viewModel }
    }
}

private struct MixingMeetsWebView: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}
