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
 * can play together: binary [0x01 + link-port bytes], [0x02 + hello
 * JSON {dev, title}] or [0x05 + FriendScreenLogic or LinkSwitch bytes]; text from the relay {"t":"room","code"[,"key"]} / {"t":"peer"[,"back"]}
 * / {"t":"seat","key"} / {"t":"away"};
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
        /** One of the two phones dropped out (its app left the screen) and may return. */
        data class Reconnecting(val name: String, val peerDeviceId: String) : Phase()
    }

    data class Invite(val code: String, val modelId: String?)

    private val _phase = MutableStateFlow<Phase>(Phase.Idle)
    val phase: StateFlow<Phase> = _phase.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    /** A tapped invite link, waiting for a Tama to answer it (MainActivity). */
    private val _pending = MutableStateFlow<Invite?>(null)
    val pending: StateFlow<Invite?> = _pending.asStateFlow()

    /** Set when this connection is with someone from the friends list: the name to show for them, and, on the inviting
     *  side, the accepted invitation that waits for this room's code ([Friends]). */
    @Volatile var friendName: String? = null
        private set
    @Volatile var friendInvite: String? = null
        private set
    /** Both phones are there already, so connecting takes seconds or fails. */
    private val friendTimeout = Runnable {
        val friend = friendName ?: return@Runnable
        if (_phase.value is Phase.Connected || _phase.value is Phase.Reconnecting) return@Runnable
        stop()
        _notice.value = tr(R.string.friends_x_failed, friend)
    }
    private fun expect(friend: String?, invite: String?) {
        friendName = friend
        friendInvite = invite
        if (friend != null) main.postDelayed(friendTimeout, 30_000)
    }

    /** The Tama this connection is for: the one it started with, then the one the player moved on to ([pageShown]). */
    private var controller: PageController? = null
    /** The Tama whose page the player is on. */
    private var wanted: PageController? = null
    private var live: LiveLink? = null
    private val gate = LinkGate()

    private const val IR: Byte = 1
    private const val HELLO: Byte = 2
    /** What [FriendScreen] and [LinkSwitch] say. Older apps skip it. The same on iOS. */
    private const val SCREEN: Byte = 5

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
    /** The room's code, and whether both apps can return to it after a drop
     *  (/ws/back, with [resumeKey]), as the relay's "peer" says. */
    @Volatile private var roomCode: String? = null
    @Volatile private var canReturn = false
    /** How long a dropped connection is waited for (relay: RETURN_MINUTES). */
    private const val RETURN_MS = 120_000L
    private var returnBy = 0L
    @Volatile private var pongDue = false
    private var reconnectAttempts = 0
    private var inForeground = true
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val retry = Runnable { rehost(); goBack() }
    private val giveUp = Runnable { returnFailed() }
    /** No answer to the ping sent on return: that socket is dead. */
    private val noPong = Runnable { if (pongDue) { linkLost(); goBack() } }

    /** MainActivity onStart: back from sending the code, pick the invite up
     *  again at once (harmless if the socket survived: the relay swaps it). */
    fun appForegrounded() {
        inForeground = true
        main.post {
            if (_phase.value is Phase.WaitingForFriend && resumeKey != null) {
                reconnectAttempts = 0
                rehost()
            }
            if (canReturn) when (_phase.value) {
                is Phase.Reconnecting -> {
                    reconnectAttempts = 0
                    if (android.os.SystemClock.elapsedRealtime() > returnBy) returnFailed() else goBack()
                }
                // Perhaps cut while away without this phone noticing: ask.
                is Phase.Connected -> {
                    pongDue = true
                    socket?.send("ping")
                    main.removeCallbacks(noPong)
                    main.postDelayed(noPong, 3000)
                }
                else -> {}
            }
        }
    }

    /** The connection is down, on either side, and may come back. */
    private fun linkLost() {
        val was = _phase.value as? Phase.Connected ?: return
        _phase.value = Phase.Reconnecting(was.name, was.peerDeviceId)
        live?.end()
        live = null
        sentHello = false
        FriendScreen.stop(lost = true)
        controller?.setLink(null, was.name)
        follow()
        returnBy = android.os.SystemClock.elapsedRealtime() + RETURN_MS
        main.removeCallbacks(giveUp)
        main.postDelayed(giveUp, RETURN_MS)
    }

    /** The player has settled on this Tama's page: the connection moves there, if the friend's app can follow. */
    fun pageShown(c: PageController) {
        if (_phase.value == Phase.Idle) return
        wanted = c
        follow()
    }

    private fun follow() {
        val to = wanted ?: return
        val from = controller ?: return
        if (to === from) return
        val was = _phase.value
        val link = live
        if (was is Phase.Connected && link != null) {
            if (!FriendScreen.friendSwitches) return
            from.setLink(null, null)
            controller = to
            FriendScreen.moved(to)
            link.moveTo(to)
        } else if (was is Phase.Reconnecting && FriendScreen.state.value.everywhere && !sentHello) {
            // The hello will say it. Once that is out, it waits for the connection.
            from.setLink(null, null)
            controller = to
            to.setLink(null, was.name)
            FriendScreen.waitingOn(to)
        }
    }

    /** The two toys now have this port, or can't connect (null). */
    private fun linked(link: LiveLink, port: LinkPort?) {
        val model = link.friendModel.orEmpty()
        val name = friendName ?: tr(R.string.your_friend_s_x, Catalog.findModel(model)?.modelTitle ?: tr(R.string.a_different_device))
        _phase.value = Phase.Connected(name, model)
        FriendScreen.linked(port, name, model, link.fits)
        link.page.setLink(port, name)
    }

    private fun returnFailed() {
        if (_phase.value !is Phase.Reconnecting) return
        val c = controller
        stop()
        _notice.value = tr(R.string.the_connection_to_your_friend_ended)
        c?.tellPlayer(tr(R.string.the_connection_to_your_friend_ended))
    }

    /** Return to a connection this phone dropped out of. */
    private fun goBack() {
        if (_phase.value !is Phase.Reconnecting) return
        main.removeCallbacks(retry)
        val code = roomCode ?: return
        val key = resumeKey ?: return
        dropSocket()
        open("ws/back/$code?key=" + Uri.encode(key))
    }

    /** MainActivity onStop: don't burn retries while in the background. */
    fun appBackgrounded() { inForeground = false }

    /** With [friend] and [invite], for an accepted Friends invitation. */
    fun inviteFriend(c: TamaController, friend: String? = null, invite: String? = null) {
        if (_phase.value is Phase.Connected) return
        stop()
        LocalLink.stop()
        expect(friend, invite)
        controller = c
        wanted = c
        _notice.value = null
        _phase.value = Phase.Opening
        open("ws/new?resume=1&back=1")
    }

    fun join(text: String, c: TamaController, friend: String? = null) {
        val code = normalizedCode(text) ?: return
        if (_phase.value is Phase.Connected) return
        stop()
        LocalLink.stop()
        expect(friend, null)
        controller = c
        wanted = c
        _notice.value = null
        _phase.value = Phase.Joining(code)
        roomCode = code
        open("ws/join/$code?back=1")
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
        main.removeCallbacks(giveUp)
        main.removeCallbacks(noPong)
        main.removeCallbacks(friendTimeout)
        friendName = null
        friendInvite = null
        pongDue = false
        canReturn = false
        roomCode = null
        resumeKey = null
        reconnectAttempts = 0
        val ws = socket
        socket = null
        ws?.close(1000, null)
        val wasConnected = _phase.value is Phase.Connected || _phase.value is Phase.Reconnecting
        live?.end()
        live = null
        if (wasConnected) {
            FriendScreen.stop(lost = false)
            controller?.setLink(null, null)
        }
        controller = null
        wanted = null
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

    /** The connection dropped while waiting for a friend, or in the middle
     *  of one: try again soon, or once the app is back in front. Runs on the
     *  main thread. A connection's tries end with [giveUp]. */
    private fun scheduleRetry() {
        main.removeCallbacks(retry)
        dropSocket()
        if (!inForeground) return
        if (reconnectAttempts >= 6 && _phase.value is Phase.WaitingForFriend) {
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
        // "sw":"1" = this app can connect the quick way (link_swap.h). Raise it if its messages ever change.
        // "fs":"2" = it can move the connection to another toy (LinkSwitch).
        // The toy's own name, never the player's name for it.
        val body = JSONObject().put("dev", c.device.modelID).put("title", c.device.modelTitle).put("lk", "t1").put("sw", "1").put("fs", "2").toString().toByteArray()
        ws.send((byteArrayOf(HELLO) + body).toByteString())
    }

    private class Listener : WebSocketListener() {
        private fun mine(ws: WebSocket) = ws === socket

        /** Everything but the signals, in the order it came. */
        private fun onMain(ws: WebSocket, then: () -> Unit) { main.post { if (mine(ws)) then() } }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!mine(webSocket)) return
            if (text == "pong") { pongDue = false; return }
            val m = runCatching { JSONObject(text) }.getOrNull() ?: return
            // A fresh start on both sides. Here, not on the main thread: the friend's first signals may follow at once.
            if (m.optString("t") == "peer") gate.reset()
            onMain(webSocket) { relaySaid(webSocket, m) }
        }

        private fun relaySaid(ws: WebSocket, m: JSONObject) {
            when (m.optString("t")) {
                "room" -> {
                    m.optString("key").takeIf { it.isNotEmpty() }?.let { resumeKey = it }
                    reconnectAttempts = 0
                    if (_phase.value == Phase.Opening) {
                        roomCode = m.optString("code")
                        _phase.value = Phase.WaitingForFriend(m.optString("code"))
                    }
                }
                "seat" -> resumeKey = m.optString("key").takeIf { it.isNotEmpty() }
                "away" -> linkLost()
                "peer" -> {
                    canReturn = m.optBoolean("back")
                    // Again, after one of the two returned: both start their link afresh.
                    linkLost()
                    if (_phase.value !is Phase.Reconnecting) _phase.value = Phase.Connecting
                    sentHello = false
                    sendHello(ws)
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!mine(webSocket) || bytes.size == 0) return
            val data = bytes.toByteArray()
            val body = data.copyOfRange(1, data.size)
            when (data[0]) {
                IR -> gate.receive(body)
                SCREEN -> {
                    val pair = LinkSwitch.opened(body)
                    // In its place among the signals.
                    if (pair != null) gate.opened(pair) else onMain(webSocket) { friendSaid(body) }
                }
                HELLO -> onMain(webSocket) { hello(webSocket, body) }
            }
        }

        private fun friendSaid(message: ByteArray) {
            if (message.firstOrNull() == LinkSwitch.TOY) {
                val link = live ?: return
                link.receive(message)
                FriendScreen.friendMoved()
            } else {
                FriendScreen.receive(message)
                follow()
            }
        }

        private fun hello(ws: WebSocket, body: ByteArray) {
            val c = controller ?: return
            if (_phase.value != Phase.Connecting && _phase.value !is Phase.Reconnecting) return
            sendHello(ws)
            val info = runCatching { JSONObject(String(body)) }.getOrNull()
            val theirs = info?.optString("dev").orEmpty()
            // If both apps can move on to other toys, these two needn't fit.
            val switches = (info?.optString("fs")?.toIntOrNull() ?: 0) >= 2
            if (!switches && !NearbyLink.canLink(c.device.modelID, theirs)) {
                stop()
                // Older apps send the player's own name for it: go by the model.
                _notice.value = tr(R.string.your_friend_is_on_x_which_can_t_connect,
                    Catalog.findModel(theirs)?.modelTitle ?: tr(R.string.a_different_device), c.device.title)
                return
            }
            main.removeCallbacks(giveUp)
            reconnectAttempts = 0
            val say = { it: ByteArray -> ws.send((byteArrayOf(SCREEN) + it).toByteString()); Unit }
            val link = LiveLink(c, theirs, gate, friendTakesTurns = info?.optString("lk") == "t1", friendIsQuick = info?.optString("sw") == "1",
                signal = { ws.send((byteArrayOf(IR) + it).toByteString()) }, say = say, onPort = ::linked)
            live = link
            link.start()
            FriendScreen.start(c, friendName, switches, say)
            follow()
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            closed(webSocket, code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            android.util.Log.w("OnlineLink", "connection failed", t)
            closed(webSocket, -1)
        }

        private fun closed(ws: WebSocket, code: Int) = onMain(ws) { ended(code) }

        private fun ended(code: Int) {
            val was = _phase.value
            // Waiting for a friend and the connection dropped: keep the same
            // code and reconnect, unless the relay itself ended the invite.
            if (was is Phase.WaitingForFriend && resumeKey != null && code !in listOf(4000, 4404, 4408, 4409)) {
                scheduleRetry()
                return
            }
            // The same in the middle of a connection, if both apps can return to it.
            if ((was is Phase.Connected || was is Phase.Reconnecting) && canReturn && resumeKey != null &&
                code !in listOf(4000, 4404, 4408, 4409)) {
                linkLost()
                scheduleRetry()
                return
            }
            if (was is Phase.Reconnecting) { returnFailed(); return }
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
