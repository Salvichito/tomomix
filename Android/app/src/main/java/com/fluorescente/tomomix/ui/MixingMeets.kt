package com.fluorescente.tomomix.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.fluorescente.tomomix.core.NativeEngine
import com.fluorescente.tomomix.core.TamaController
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Test (debug builds only): the Mixing Meets fan site in the app's own browser, with the running Meets/On standing
 * in for the real toy. Port of iOS MixingMeetsView. The site talks to the toy over Web Bluetooth, which Android's
 * WebView doesn't have, so a small script gives the page one whose only "device" is this Tama: its writes go to the
 * emulated Bluetooth module (web_ble.c) and the module's notifications come back. No radio is involved.
 *
 * The WebView lives as long as the app, so the site's login and page survive closing and reopening the panel.
 */
@SuppressLint("StaticFieldLeak")
object MixingMeets {
    private const val HOME = "https://mixing-meets.com/"
    private val origins = setOf("https://mixing-meets.com", "https://www.mixing-meets.com")

    /** The Tama whose page opened the panel. */
    var tama: TamaController? = null
    val status = MutableStateFlow("Log in, then press Connect on the site.")
    val fromSite = MutableStateFlow(0)
    val fromTama = MutableStateFlow(0)
    /** The first bytes of the toy's last notification, for the status line. */
    val lastFromTama = MutableStateFlow("–")

    private var web: WebView? = null
    private val context = MutableContextWrapper(null)
    private var reply: JavaScriptReplyProxy? = null
    private val scope = MainScope()
    private var poll: Job? = null

    fun attach(ctx: Context): WebView {
        context.baseContext = ctx
        val w = web ?: create()
        (w.parent as? ViewGroup)?.removeView(w)
        return w
    }

    fun reload() { web?.reload() }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    private fun create(): WebView {
        val w = WebView(context)
        web = w
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        CookieManager.getInstance().setAcceptCookie(true) // keeps the site's login
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                // A new page has a fresh script: whatever the old one waited for is gone.
                reply = null
                NativeEngine.nWebDisconnect()
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        ) {
            WebViewCompat.addDocumentStartJavaScript(w, PAGE_SCRIPT, origins)
            WebViewCompat.addWebMessageListener(w, "tomomixMeets", origins) { _, message, origin, isMainFrame, proxy ->
                onMessage(message, origin, isMainFrame, proxy)
            }
        } else {
            status.value = "This phone's Android System WebView is too old for the connection. Update it in Play."
        }
        w.loadUrl(HOME)
        return w
    }

    // Page → app

    private fun onMessage(message: WebMessageCompat, origin: Uri, isMainFrame: Boolean, proxy: JavaScriptReplyProxy) {
        if (!isMainFrame || origin.scheme != "https" || "https://${origin.host}" !in origins) return
        reply = proxy
        val m = runCatching { JSONObject(message.data ?: return) }.getOrNull() ?: return
        val id = m.optInt("id")
        if (m.optString("kind") != "write") log("site: " + m.optString("kind"))
        when (m.optString("kind")) {
            "ready" -> {
                if (tama?.webBleReady != true) {
                    answer(id, "Open a running Meets or On in Tomomix first.")
                    status.value = "No running Meets/On. Open its page and unpause it."
                    return
                }
                NativeEngine.nWebReady(id)
                startPolling()
                status.value = "Site is looking for the toy: on your Tama choose CONNECTION > APP > VISIT (or GO BACK)."
            }
            "connect" -> {
                answer(id)
                status.value = "Connected to the site."
            }
            "write" -> {
                val arr = m.optJSONArray("data")
                if (arr == null || arr.length() !in 1..60 || tama?.webBleReady != true) { answer(id, "Write refused."); return }
                val bytes = ByteArray(arr.length()) { arr.optInt(it).toByte() }
                if (!NativeEngine.nWebWrite(id, bytes)) { answer(id, "Too many writes waiting."); return }
                fromSite.value += bytes.size
                log("site>", bytes)
            }
            "disconnect" -> {
                NativeEngine.nWebDisconnect()
                answer(id)
                status.value = "The site disconnected."
            }
            else -> answer(id, "Unknown request.")
        }
    }

    // Engine → page

    private fun startPolling() {
        if (poll?.isActive == true) return
        poll = scope.launch {
            while (isActive) {
                NativeEngine.nWebPoll()?.let(::deliver)
                delay(8)
            }
        }
    }

    private fun deliver(b: ByteArray) {
        var i = 0
        while (i + 6 <= b.size) {
            val type = b[i].toInt()
            val id = (b[i + 1].toInt() and 255) or ((b[i + 2].toInt() and 255) shl 8) or
                ((b[i + 3].toInt() and 255) shl 16) or ((b[i + 4].toInt() and 255) shl 24)
            val n = b[i + 5].toInt() and 255
            val data = b.copyOfRange(i + 6, minOf(b.size, i + 6 + n))
            i += 6 + n
            when (type) {
                1 -> { log("tama: ready"); status.value = "Toy is ready, talking to the site…"; answer(id) }
                2 -> answer(id)
                3 -> { log("failed"); answer(id, "Not connected to the Tama.") }
                4 -> {
                    fromTama.value += data.size
                    log("tama>", data)
                    if (data.size >= 2) lastFromTama.value = data.take(4).joinToString(" ") { "%02X".format(it.toInt() and 255) }
                    send(JSONObject().put("kind", "notify").put("data", JSONArray(data.map { it.toInt() and 255 })))
                }
                6 -> {
                    log(if (id != 0) "tama: module up" else "tama: module down")
                    // The toy switching its Bluetooth off ends the link, as a real phone sees it (after a
                    // marriage package the toy does this right away); the site is told the device disconnected.
                    if (id == 0) {
                        status.value = "The Tama closed the connection."
                        send(JSONObject().put("kind", "lost"))
                    }
                }
                5 -> {
                    log("tama: lost")
                    status.value = "The Tama stopped (page closed or paused). Connect again on the site."
                    send(JSONObject().put("kind", "lost"))
                }
            }
        }
    }

    // Traffic log (copy button on the panel), to see where a stall happens
    private val logLines = ArrayDeque<String>()
    private val logStart = System.currentTimeMillis()

    private fun log(what: String, bytes: ByteArray = ByteArray(0)) {
        val hex = bytes.joinToString(" ") { "%02X".format(it.toInt() and 255) }
        logLines.addLast("${System.currentTimeMillis() - logStart} $what $hex")
        while (logLines.size > 3000) logLines.removeFirst()
    }

    fun copyLog(ctx: Context) {
        ctx.getSystemService(android.content.ClipboardManager::class.java)
            ?.setPrimaryClip(android.content.ClipData.newPlainText("Mixing Meets log", logLines.joinToString("\n")))
        status.value = "Log copied (${logLines.size} lines). Paste it to Claude."
    }

    private fun answer(id: Int, error: String? = null) {
        val m = JSONObject().put("kind", "reply").put("id", id)
        if (error != null) m.put("error", error)
        send(m)
    }

    @SuppressLint("RequiresFeature")
    private fun send(m: JSONObject) {
        runCatching { reply?.postMessage(m.toString()) }
    }

    /**
     * Gives the page a navigator.bluetooth with one device, this Tama: service FFF0, notifications on FFF1, writes
     * on FFF2 (the toy's own). Same as iOS MixingMeetsBrowser.pageScript but for the message channel.
     */
    private val PAGE_SCRIPT = """
    (() => {
      if (window.top !== window || location.protocol !== 'https:' ||
          !/^(www\.)?mixing-meets\.com${'$'}/.test(location.hostname)) return;
      const host = window.tomomixMeets;
      if (!host) return;
      const full = s => '0000' + s + '-0000-1000-8000-00805f9b34fb';
      const uuid = u => typeof u === 'number' ? full(u.toString(16).padStart(4, '0'))
        : (/^[0-9a-f]{4}${'$'}/i.test(String(u)) ? full(String(u)) : String(u)).toLowerCase();
      const SERVICE = full('fff0'), NOTIFY = full('fff1'), WRITE = full('fff2');
      const err = (msg, name) => new DOMException(msg, name || 'NetworkError');

      let lastId = 0;
      const pending = new Map();
      const ask = (kind, data, ms) => new Promise((resolve, reject) => {
        const id = ++lastId;
        const timer = setTimeout(() => { pending.delete(id); reject(err('Tomomix did not answer in time.')); }, ms);
        pending.set(id, { resolve, reject, timer });
        host.postMessage(JSON.stringify({ kind, id, data: data || null }));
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

      host.onmessage = e => {
        let m;
        try { m = JSON.parse(e.data); } catch (x) { return; }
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
      };

      const bluetooth = {
        getAvailability: async () => true,
        getDevices: async () => [],
        // The site's "Connect": answered once the Tama's module is up (APP > VISIT).
        requestDevice: async () => { await ask('ready', null, 120000); return device; },
        addEventListener: () => {}, removeEventListener: () => {}
      };
      Object.defineProperty(Navigator.prototype, 'bluetooth', { configurable: true, get: () => bluetooth });
    })();
    """.trimIndent()
}

/** The panel: half the screen so the Tama's buttons stay usable above it; ⌃ for (almost) all of it. */
@Composable
fun MixingMeetsPanel(c: TamaController, maxHeight: Dp, modifier: Modifier = Modifier, onClose: () -> Unit) {
    LaunchedEffect(c) { MixingMeets.tama = c }
    var full by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val status by MixingMeets.status.collectAsState()
    val fromSite by MixingMeets.fromSite.collectAsState()
    val fromTama by MixingMeets.fromTama.collectAsState()
    val lastFromTama by MixingMeets.lastFromTama.collectAsState()
    Surface(
        modifier.fillMaxWidth().height(if (full) maxHeight * 0.92f else maxHeight * 0.5f),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        tonalElevation = 6.dp, shadowElevation = 8.dp,
    ) {
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars).imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Mixing Meets (test)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconButton({ MixingMeets.reload() }) { Icon(Icons.Rounded.Refresh, "Reload") }
                IconButton({ MixingMeets.copyLog(ctx) }) { Icon(Icons.Rounded.ContentCopy, "Copy log") }
                IconButton({ full = !full }) { Icon(if (full) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess, "Resize") }
                IconButton(onClose) { Icon(Icons.Rounded.Close, "Close") }
            }
            Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
            Text(
                "From site $fromSite bytes · from Tama $fromTama bytes · last $lastFromTama",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
            )
            AndroidView(factory = { ctx -> MixingMeets.attach(ctx) }, modifier = Modifier.fillMaxSize())
        }
    }
}
