package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.content.Context
import android.net.Uri
import com.fluorescente.tomomix.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Connect far away: a friend anywhere, on Android or iPhone, through
 * Tomomix's own small relay (Server/relay). The inviter gets a 6-letter
 * code and a link to share; the friend taps the link (or types the code)
 * and the relay puts both phones in one room. No accounts, nothing stored.
 *
 * The same as the iOS OnlineLinkSession, message for message, so the two
 * can play together: binary [0x01 + link-port bytes] or [0x02 + hello
 * JSON {dev, title}]; text from the relay {"t":"room","code"[,"key"]} / {"t":"peer"};
 * the relay closes with 4000 left, 4404 no such code, 4408 expired,
 * 4409 already joined.
 */
object OnlineLink {
    sealed class Phase {
        data object Idle : Phase()
        data object Opening : Phase()
        data class WaitingForFriend(val code: String) : Phase()
        data class Joining(val code: String) : Phase()
        data object Connecting : Phase()
        data class Connected(val name: String, val peerDeviceId: String) : Phase()
    }

    data class Invite(val code: String, val modelId: String?)

    private val _phase = MutableStateFlow<Phase>(Phase.Idle)
    val phase: StateFlow<Phase> = _phase.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    /** A tapped invite link, waiting for a Tama to answer it (MainActivity). */
    private val _pending = MutableStateFlow<Invite?>(null)
    val pending: StateFlow<Invite?> = _pending.asStateFlow()

    /** The Tama this connection is for. */
    var controller: TamaController? = null
        private set

    private const val IR: Byte = 1
    private const val HELLO: Byte = 2

    /** The relay's address (Server/relay, `npm run deploy`). */
    private const val DEFAULT_RELAY = "https://relay.tomomix-relay.workers.dev"
    private const val DEV_KEY = "online.devRelay"
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("online", Context.MODE_PRIVATE)
    }

    /** Debug builds can use a relay on the Mac: tomomix://devrelay?url=http://10.0.2.2:8787 */
    val relay: String
        get() = (if (BuildConfig.DEBUG) prefs?.getString(DEV_KEY, null) else null) ?: DEFAULT_RELAY

    fun inviteUrl(code: String, modelId: String?): String =
        "$relay/j/$code" + (modelId?.let { "?m=" + Uri.encode(it) } ?: "")

    fun normalizedCode(text: String): String? {
        val code = text.uppercase().filter { !it.isWhitespace() && it != '-' }
        return code.takeIf { it.length == 6 && it.all { c -> c in 'A'..'Z' } }
    }

    /** An invite inside a link: https://<relay>/j/CODE?m=model or tomomix://join?code=CODE&m=model. */
    fun invite(from: Uri?): Invite? {
        from ?: return null
        val model = from.getQueryParameter("m")
        val code = when {
            from.scheme == "tomomix" && from.host == "join" -> from.getQueryParameter("code")
            from.scheme == "https" || from.scheme == "http" ->
                from.pathSegments.takeIf { it.size == 2 && it[0] == "j" }?.get(1)
            else -> null
        }
        return normalizedCode(code ?: return null)?.let { Invite(it, model) }
    }

    /** Debug: tomomix://devrelay?url=... (no url = back to the real relay). */
    fun handleDevRelay(uri: Uri?): Boolean {
        if (!BuildConfig.DEBUG || uri?.scheme != "tomomix" || uri.host != "devrelay") return false
        val url = uri.getQueryParameter("url")
        prefs?.edit()?.apply { if (url.isNullOrEmpty()) remove(DEV_KEY) else putString(DEV_KEY, url) }?.apply()
        return true
    }

    fun receivedInvite(invite: Invite) {
        // Busy with another friend: don't drop them for a second link.
        val p = _phase.value
        if (p != Phase.Idle && p !is Phase.WaitingForFriend) { _notice.value = tr(R.string.disconnect_first_to_answer_a_new_invite); return }
        _pending.value = invite
    }

    fun dropPending(reason: String) { _pending.value = null; _notice.value = reason }

    /** Answer the pending invite with this Tama. */
    fun acceptPending(c: TamaController) {
        val invite = _pending.value ?: return
        _pending.value = null
        if (invite.modelId != null && !NearbyLink.canLink(c.device.modelID, invite.modelId)) {
            stop()
            _notice.value = tr(R.string.that_invite_is_for_a_tama_that_can_t_con, c.device.title)
            return
        }
        join(invite.code, c)
    }

    private val client by lazy {
        // Mobile networks drop quiet connections; the relay answers pings for free.
        OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    }
    private var socket: WebSocket? = null
    private var sentHello = false
    /** Lets this phone come back to its own invite (/ws/rehost) after the
     *  connection dropped, e.g. while the player was in another app sending
     *  the code. Same as iOS. */
    @Volatile private var resumeKey: String? = null
    private var reconnectAttempts = 0
    private var inForeground = true
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val retry = Runnable { rehost() }

    /** MainActivity onStart: back from sending the code, pick the invite up
     *  again at once (harmless if the socket survived: the relay swaps it). */
    fun appForegrounded() {
        inForeground = true
        main.post {
            if (_phase.value is Phase.WaitingForFriend && resumeKey != null) {
                reconnectAttempts = 0
                rehost()
            }
        }
    }

    /** MainActivity onStop: don't burn retries while in the background. */
    fun appBackgrounded() { inForeground = false }

    fun inviteFriend(c: TamaController) {
        if (_phase.value is Phase.Connected) return
        stop()
        controller = c
        _notice.value = null
        _phase.value = Phase.Opening
        open("ws/new?resume=1")
    }

    fun join(text: String, c: TamaController) {
        val code = normalizedCode(text) ?: return
        if (_phase.value is Phase.Connected) return
        stop()
        controller = c
        _notice.value = null
        _phase.value = Phase.Joining(code)
        open("ws/join/$code")
    }

    /** The sheet closed: drop a half-made connection, keep a shared code. */
    fun sheetClosed() {
        when (_phase.value) {
            Phase.Opening, Phase.Connecting, is Phase.Joining -> stop()
            else -> {}
        }
    }

    fun stop() {
        main.removeCallbacks(retry)
        resumeKey = null
        reconnectAttempts = 0
        val ws = socket
        socket = null
        ws?.close(1000, null)
        val wasConnected = _phase.value is Phase.Connected
        if (wasConnected) controller?.setLink(null, null)
        controller = null
        sentHello = false
        _phase.value = Phase.Idle
    }

    private fun open(path: String) {
        val url = relay.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/" + path
        val ws = client.newWebSocket(Request.Builder().url(url).build(), Listener())
        socket = ws
    }

    /** Let go of the socket without ending the invite. Not 1000: to the
     *  relay that means Cancel Invite. */
    private fun dropSocket() {
        val ws = socket
        socket = null
        ws?.close(1001, null)
    }

    /** Reconnect to this phone's own invite, same code. */
    private fun rehost() {
        main.removeCallbacks(retry)
        val code = (_phase.value as? Phase.WaitingForFriend)?.code ?: return
        val key = resumeKey ?: return
        dropSocket()
        open("ws/rehost/$code?key=" + Uri.encode(key))
    }

    /** The connection dropped while waiting for a friend: try again soon,
     *  or once the app is back in front. Runs on the main thread. */
    private fun scheduleRehost() {
        main.removeCallbacks(retry)
        dropSocket()
        if (!inForeground) return
        if (reconnectAttempts >= 6) {
            stop()
            _notice.value = tr(R.string.couldn_t_reach_the_tomomix_server_check)
            return
        }
        val delay = minOf(1L shl reconnectAttempts, 8L) * 1000
        reconnectAttempts++
        main.postDelayed(retry, delay)
    }

    private fun sendHello(ws: WebSocket) {
        val c = controller ?: return
        if (sentHello) return
        sentHello = true
        // "lk":"t1" = this app can take turns (link_port.h turn mode), as iOS. A string: older iOS apps read the hello as all strings.
        val body = JSONObject().put("dev", c.device.modelID).put("title", c.device.title).put("lk", "t1").toString().toByteArray()
        ws.send((byteArrayOf(HELLO) + body).toByteString())
    }

    private class Listener : WebSocketListener() {
        private fun mine(ws: WebSocket) = ws === socket

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!mine(webSocket)) return
            val m = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (m.optString("t")) {
                "room" -> {
                    m.optString("key").takeIf { it.isNotEmpty() }?.let { resumeKey = it }
                    main.post { reconnectAttempts = 0 }
                    if (_phase.value == Phase.Opening) _phase.value = Phase.WaitingForFriend(m.optString("code"))
                }
                "peer" -> { _phase.value = Phase.Connecting; sendHello(webSocket) }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!mine(webSocket) || bytes.size == 0) return
            val data = bytes.toByteArray()
            when (data[0]) {
                IR -> controller?.linkReceive(data.copyOfRange(1, data.size))?.let { reply ->
                    webSocket.send((byteArrayOf(IR) + reply).toByteString())
                }
                HELLO -> hello(webSocket, data.copyOfRange(1, data.size))
            }
        }

        private fun hello(ws: WebSocket, body: ByteArray) {
            val c = controller ?: return
            if (_phase.value != Phase.Connecting) return
            sendHello(ws)
            val info = runCatching { JSONObject(String(body)) }.getOrNull()
            val theirs = info?.optString("dev").orEmpty()
            val title = info?.optString("title")?.takeIf { it.isNotEmpty() } ?: tr(R.string.a_different_device)
            if (!NearbyLink.canLink(c.device.modelID, theirs)) {
                stop()
                _notice.value = tr(R.string.your_friend_is_on_x_which_can_t_connect, title, c.device.title)
                return
            }
            val name = tr(R.string.your_friend_s_x, title)
            _phase.value = Phase.Connected(name, theirs)
            // Take turns only if both apps can and it's P's with P's (iOS LinkPort.takesTurns).
            val turns = info?.optString("lk") == "t1" && c.device.modelID == "ps" && theirs == "ps"
            c.setLink({ out -> ws.send((byteArrayOf(IR) + out).toByteString()) }, name, turns)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            closed(webSocket, code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            android.util.Log.w("OnlineLink", "connection failed", t)
            closed(webSocket, -1)
        }

        private fun closed(ws: WebSocket, code: Int) {
            if (!mine(ws)) return
            val was = _phase.value
            // Waiting for a friend and the connection dropped: keep the same
            // code and reconnect, unless the relay itself ended the invite.
            if (was is Phase.WaitingForFriend && resumeKey != null && code !in listOf(4000, 4404, 4408, 4409)) {
                main.post { if (mine(ws) && _phase.value is Phase.WaitingForFriend) scheduleRehost() }
                return
            }
            stop()
            _notice.value = when (code) {
                4404 -> if (was is Phase.WaitingForFriend) tr(R.string.your_invite_expired_send_a_new_one) else tr(R.string.that_code_didn_t_work_it_may_be_mistyped)
                4408 -> tr(R.string.your_invite_expired_send_a_new_one)
                4409 -> tr(R.string.someone_already_joined_with_that_code)
                4000 -> if (was is Phase.Connected || was == Phase.Connecting) tr(R.string.the_connection_to_your_friend_ended) else tr(R.string.your_friend_left)
                else -> if (was is Phase.Connected) tr(R.string.the_connection_to_your_friend_ended)
                    else tr(R.string.couldn_t_reach_the_tomomix_server_check)
            }
        }
    }
}
