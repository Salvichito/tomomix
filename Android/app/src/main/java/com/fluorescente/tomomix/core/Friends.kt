package com.fluorescente.tomomix.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.fluorescente.tomomix.BuildConfig
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.TomomixApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

// The friends list (iOS: Friends/FriendsCore.swift and FriendsManager.swift, the same step for step).
// The server is Server/friends, whose README lists every call.

/** Four named parts. An unknown name (from a newer app) draws the plain part. */
@Serializable data class FriendAvatar(val color: String = "tan", val eyes: String = "look", val nose: String = "dot", val mouth: String = "smile")

/** Another player, as far as anyone may see them. [state] and [model] (played now, or last) are for friends only.
 *  [toys]: one model of each kind they can connect; null from an app too old to say, or while not there. */
@Serializable data class FriendPerson(
    val id: String, val nickname: String? = null, val avatar: FriendAvatar, val state: String? = null, val model: String? = null,
    val toys: List<String>? = null,
) {
    /** The nickname is null while one that was reset has no replacement yet. */
    val name: String get() = nickname ?: tr(R.string.friends_player)
}

@Serializable data class FriendDevice(val id: String, val name: String, val platform: String, val thisDevice: Boolean = false)

/** [mine]: sent by this player. [state]: open, accepted, unavailable, expired, declined, cancelled, cant or ended. */
@Serializable data class FriendInvite(
    val id: String, val mine: Boolean, val friend: FriendPerson? = null, val state: String, val model: String? = null,
    val seconds: Int = 0, val code: String? = null,
)

@Serializable data class FriendsMe(
    val id: String, val number: String, val nickname: String, val avatar: FriendAvatar,
    /** active, rename (must pick a new nickname) or suspended */
    val status: String, val disabled: Boolean, val appearOffline: Boolean, val requestsOpen: Boolean,
) { val shownNumber: String get() = Friends.shown(number) }

/** Everything the Friends screen shows (GET /v1/me). */
@Serializable data class FriendsState(
    val me: FriendsMe, val devices: List<FriendDevice> = emptyList(), val invite: FriendInvite? = null,
    val friends: List<FriendPerson> = emptyList(), val incoming: List<FriendPerson> = emptyList(), val outgoing: List<FriendPerson> = emptyList(),
)

/** The small answers, all in one. */
@Serializable data class FriendsAnswer(
    val error: String? = null, val seconds: Int? = null, val devices: List<FriendDevice>? = null, val result: String? = null,
    val code: String? = null, val recovery: String? = null, val invite: FriendInvite? = null, val blocked: List<FriendPerson>? = null,
)

/** Whose profile a code opens, before saying yes. */
@Serializable data class FoundProfile(val nickname: String? = null, val avatar: FriendAvatar = FriendAvatar(), val friends: Int = 0)

/** [word]: the server's (README), or "offline". */
class FriendsException(val word: String, val seconds: Int? = null, val devices: List<FriendDevice>? = null) : Exception(word) {
    val text: String get() = when (word) {
        "offline" -> tr(R.string.couldn_t_reach_the_tomomix_server_check)
        "nickname" -> tr(R.string.friends_e_nickname)
        "number" -> tr(R.string.friends_e_number)
        "yourself" -> tr(R.string.friends_e_yourself)
        "already_friends" -> tr(R.string.friends_e_already)
        "unavailable" -> tr(R.string.friends_e_unavailable)
        "friends_full" -> tr(R.string.friends_e_full)
        "requests_full" -> tr(R.string.friends_e_requests)
        "blocks_full" -> tr(R.string.friends_e_blocks)
        "devices_full" -> tr(R.string.friends_e_devices)
        "no_code" -> tr(R.string.friends_e_code)
        "no_request", "no_invite" -> tr(R.string.friends_e_gone)
        "slow_down" -> tr(R.string.friends_e_slow)
        "suspended" -> tr(R.string.friends_e_suspended)
        "off" -> tr(R.string.friends_e_off)
        "one_at_a_time" -> tr(R.string.friends_e_one)
        "cooldown" -> tr(R.string.friends_e_cooldown, seconds ?: 60)
        else -> tr(R.string.friends_e_other)
    }
}

/**
 * The friends list while the app is open: who's there, what this player plays, requests and invitations. Never in the
 * background, and never in the way: without internet it keeps the last list and tries again quietly. Main thread only.
 *
 * The connection between two Tamas is still [OnlineLink]'s. Once an invitation is accepted, [link] tells MainActivity
 * which side to start.
 */
object Friends {
    /** An accepted invitation: with a [code] join the friend's room, without one open a room for [invite]. */
    data class LinkStep(val invite: String, val code: String?, val deviceId: String, val friend: String)

    data class OpenInvite(val invite: FriendInvite, val deadline: Long) {
        val id: String get() = invite.id
        val name: String get() = invite.friend?.name.orEmpty()
        val secondsLeft: Int get() = secondsUntil(deadline)
    }

    /** The last known list, also while there's no internet. */
    var state by mutableStateOf<FriendsState?>(null); private set
    var offline by mutableStateOf(false); private set
    /** Said once on the Friends screen: a removed device. */
    var notice by mutableStateOf<String?>(null)
    /** How an invitation of ours ended. Also shown in the capsule. */
    var outcome by mutableStateOf<String?>(null)
    var invites by mutableStateOf<List<OpenInvite>>(emptyList()); private set
    private var cooldowns by mutableStateOf<Map<String, Long>>(emptyMap())
    var link by mutableStateOf<LinkStep?>(null)
    /** The avatar's temporary, wider form. */
    var capsule by mutableStateOf<String?>(null); private set
    /** A tapped friend link, for the Add page. */
    var pendingNumber by mutableStateOf<String?>(null)
    var key by mutableStateOf<String?>(null); private set
    /** Goes up once a second while something counts down, so that text redraws. */
    var tick by mutableLongStateOf(0L); private set

    val isSetUp: Boolean get() = key != null && state != null
    /** In good standing and switched on. */
    val isOn: Boolean get() = isSetUp && state?.me?.let { !it.disabled && it.status == "active" } == true
    val received: List<OpenInvite> get() = invites.filter { !it.invite.mine }
    val sent: OpenInvite? get() = invites.firstOrNull { it.invite.mine }
    /** The quiet dot. */
    val hasNews: Boolean get() = isOn && (!state?.incoming.isNullOrEmpty() || received.isNotEmpty())

    /** How many friends have Tomomix open, playing or busy. Null when that can't be known now: not set up, switched off
     *  or no internet. */
    val onlineCount: Int? get() = if (!isOn || offline) null else state?.friends?.count { it.state == "online" || it.state == "busy" }
    /** "Friends (5)", for the ⋯ menu. */
    val title: String get() = tr(R.string.friends_title) + (onlineCount?.let { " ($it)" } ?: "")

    private val scope = MainScope()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private val prefs by lazy { TomomixApp.instance.getSharedPreferences("friends", Context.MODE_PRIVATE) }
    /** Never backed up: each device has its own key. */
    private val secrets by lazy { TomomixApp.instance.getSharedPreferences("secrets", Context.MODE_PRIVATE) }

    fun load() {
        key = secrets.getString("friendsKey", null)
        if (key != null) state = prefs.getString("state", null)?.let { runCatching { json.decodeFromString<FriendsState>(it) }.getOrNull() }
    }

    private fun secondsUntil(at: Long) = ((at - SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0).toInt()
    private fun after(seconds: Int) = SystemClock.elapsedRealtime() + seconds * 1000L

    private fun keep(new: FriendsState) {
        new.invite?.let { take(it) }
        val kept = new.copy(invite = null)
        offline = false
        if (kept == state) return
        announce(kept)
        state = kept
        prefs.edit { putString("state", json.encodeToString(kept)) }
    }

    /** Said on the avatar for a moment: a request that came in, or one of ours that was accepted. Not over an
     *  invitation, which can't wait. */
    private fun announce(new: FriendsState) {
        val old = state ?: return
        if (received.isNotEmpty()) return
        val asked = new.incoming.firstOrNull { p -> old.incoming.none { it.id == p.id } }
        val accepted = new.friends.firstOrNull { p -> old.outgoing.any { it.id == p.id } }
        if (asked != null) show(tr(R.string.friends_x_asked, asked.name), 6000)
        else if (accepted != null) show(tr(R.string.friends_x_accepted, accepted.name), 6000)
    }

    private fun forget() {
        closeSocket()
        key = null
        state = null
        invites = emptyList()
        capsule = null
        secrets.edit { remove("friendsKey") }
        prefs.edit { clear() }
    }

    // ---- The server ----

    private const val SERVER = "https://friends.tomomix-relay.workers.dev"

    /** Debug builds can use a server on the Mac (`npm run dev`): tomomix://devfriends?url=http://10.0.2.2:8788 */
    private val server: String
        get() = (if (BuildConfig.DEBUG) prefs.getString("devServer", null) else null) ?: SERVER

    fun handleDevLink(uri: Uri?): Boolean {
        if (!BuildConfig.DEBUG || uri?.scheme != "tomomix" || uri.host != "devfriends") return false
        val url = uri.getQueryParameter("url")
        prefs.edit { if (url.isNullOrEmpty()) remove("devServer") else putString("devServer", url) }
        return true
    }

    fun shown(number: String) = if (number.length == 8) number.take(4) + "-" + number.drop(4) else number
    fun linkTo(number: String) = "$server/f/${shown(number)}"

    /** The friend number in a link: https://<server>/f/4829-1736, or tomomix://friend?number=48291736. */
    fun numberIn(uri: Uri?): String? = when {
        uri == null -> null
        uri.scheme == "tomomix" && uri.host == "friend" -> uri.getQueryParameter("number")
        uri.host == Uri.parse(server).host || uri.host == Uri.parse(SERVER).host -> uri.pathSegments.takeIf { it.size == 2 && it[0] == "f" }?.get(1)
        else -> null
    }?.let(::digits)

    /** The 8 digits of a typed number, or null. */
    fun digits(text: String): String? = text.filter { it in '0'..'9' }.takeIf { it.length == 8 }

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }

    private suspend fun send(key: String, method: String, path: String, body: Map<String, Any?>?): String {
        val sent = when {
            body != null -> JSONObject(body).toString()
            method == "POST" || method == "PATCH" -> "{}"
            else -> null
        }?.toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("$server/v1/$path").header("Authorization", "Bearer $key").method(method, sent).build()
        val (status, text) = try {
            withContext(Dispatchers.IO) { client.newCall(request).execute().use { it.code to it.body.string() } }
        } catch (_: IOException) {
            throw FriendsException("offline")
        }
        if (status == 200) return text
        val problem = runCatching { json.decodeFromString<FriendsAnswer>(text) }.getOrNull()
        throw FriendsException(problem?.error ?: "trouble", problem?.seconds, problem?.devices)
    }

    private inline fun <reified T> read(text: String): T =
        try { json.decodeFromString<T>(text) } catch (_: IllegalArgumentException) { throw FriendsException("trouble") }

    /** Every signed call goes through here. */
    private suspend fun ask(method: String, path: String, body: Map<String, Any?>? = null): String {
        val used = key ?: throw FriendsException("signed_out")
        try {
            return send(used, method, path, body).also { offline = false }
        } catch (e: FriendsException) {
            if (e.word == "offline") offline = true
            if (e.word == "signed_out" && used == key) { forget(); notice = tr(R.string.friends_unlinked) }
            throw e
        }
    }

    private suspend fun answer(method: String, path: String, body: Map<String, Any?>? = null): FriendsAnswer = read(ask(method, path, body))

    suspend fun refresh() {
        if (key == null) return
        try { keep(read(ask("GET", "me"))) } catch (_: FriendsException) { return }
        goOnline()
    }

    // ---- Setting up ----

    private fun makeKey(): String {
        fun hex(count: Int) = ByteArray(count).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        return hex(16) + "." + hex(32)
    }

    /** The same key for a second try, in case only the answer got lost. */
    private var newKey = makeKey()
    private val thisDevice: Map<String, Any?> get() = mapOf("platform" to "android", "deviceName" to (Build.MODEL ?: "Android").take(40))

    private suspend fun enter(path: String, body: Map<String, Any?> = emptyMap()) {
        val entered: FriendsState = read(send(newKey, "POST", path, body + thisDevice))
        secrets.edit { putString("friendsKey", newKey) }
        key = newKey
        newKey = makeKey()
        notice = null
        keep(entered)
        start()
    }

    suspend fun create(nickname: String, avatar: FriendAvatar) {
        enter("profile", mapOf("nickname" to capitalizedName(nickname), "avatar" to parts(avatar), "rules" to true))
        justCreated = true
    }

    /** A new profile: the Friends screen mentions the recovery code, once. */
    var justCreated by mutableStateOf(false)

    suspend fun previewPair(code: String): FoundProfile = read(send(newKey, "GET", "pair/$code", null))
    suspend fun previewRecovery(code: String): FoundProfile = read(send(newKey, "POST", "recover", mapOf("code" to code, "preview" to true) + thisDevice))
    suspend fun linkHere(code: String) = enter("pair/$code")
    /** [retire]: the device to let go when the profile already has five. */
    suspend fun restore(code: String, retire: String? = null) = enter("recover", mapOf("code" to code) + (retire?.let { mapOf("retire" to it) } ?: emptyMap()))

    private fun parts(a: FriendAvatar) = JSONObject(mapOf("color" to a.color, "eyes" to a.eyes, "nose" to a.nose, "mouth" to a.mouth))

    // ---- My profile ----

    suspend fun change(nickname: String? = null, avatar: FriendAvatar? = null) {
        val body = buildMap<String, Any?> {
            nickname?.let { put("nickname", capitalizedName(it)) }
            avatar?.let { put("avatar", parts(it)) }
        }
        keep(read(ask("PATCH", "me", body)))
        start()
    }

    /** appearOffline, requestsOpen or disabled. */
    suspend fun turn(setting: String, on: Boolean) {
        keep(read(ask("PATCH", "me", mapOf(setting to on))))
        if (state?.me?.disabled == true) { closeSocket(); invites = emptyList() } else start()
    }

    suspend fun newNumber() { ask("POST", "me/number"); refresh() }
    suspend fun recoveryCode(new: Boolean = false): String = answer(if (new) "POST" else "GET", "me/recovery").recovery.orEmpty()
    suspend fun pairCode(): String = answer("POST", "pair").code.orEmpty()
    fun cancelPairCode() { quietly { ask("DELETE", "pair") } }
    suspend fun rename(device: FriendDevice, name: String) = keep(read(ask("PATCH", "devices/${device.id}", mapOf("name" to name))))
    suspend fun remove(device: FriendDevice) { ask("DELETE", "devices/${device.id}"); if (device.thisDevice) forget() else refresh() }
    suspend fun deleteProfile() { ask("DELETE", "me"); forget() }

    /** A call nobody waits for. */
    private fun quietly(block: suspend () -> Unit) { scope.launch { try { block() } catch (_: FriendsException) {} } }

    // ---- Friends ----

    /** True when that made them friends at once (their request was waiting). */
    suspend fun add(number: String): Boolean = (answer("POST", "requests", mapOf("number" to number)).result == "friends").also { refresh() }
    suspend fun accept(p: FriendPerson) { ask("POST", "requests/${p.id}/accept"); refresh() }
    /** Declines a request, or cancels our own. */
    suspend fun dropRequest(p: FriendPerson) { ask("DELETE", "requests/${p.id}"); refresh() }
    suspend fun unfriend(p: FriendPerson) { ask("DELETE", "friends/${p.id}"); refresh() }
    suspend fun block(p: FriendPerson, changeNumber: Boolean) {
        ask("POST", "blocks", mapOf("id" to p.id, "changeNumber" to changeNumber))
        invites = invites.filter { it.invite.friend?.id != p.id }
        refresh()
    }
    suspend fun blocked(): List<FriendPerson> = answer("GET", "blocks").blocked.orEmpty()
    suspend fun unblock(p: FriendPerson) { ask("DELETE", "blocks/${p.id}") }
    /** nickname, harassment or other. */
    suspend fun report(p: FriendPerson, reason: String) { ask("POST", "reports", mapOf("id" to p.id, "reason" to reason)) }

    // ---- Invitations ----

    /** Which Tama plays in an invitation answered or sent on this phone. */
    private val chosen = mutableMapOf<String, String>()
    private var acceptedAt by mutableStateOf<Map<String, Long>>(emptyMap())
    private val linked = mutableSetOf<String>()
    private var watching: Job? = null
    /** How invitations of ours ended that we don't know yet: the friend's phone can be faster than the answer to our own call. */
    private val early = mutableMapOf<String, FriendInvite>()
    /** Joined by now: waiting for the sender's room. */
    val isAnswering: Boolean get() = invites.any { it.id in acceptedAt }

    fun cooldown(p: FriendPerson): Int = cooldowns[p.id]?.let(::secondsUntil) ?: 0
    private fun coolDown(id: String, seconds: Int) { cooldowns = cooldowns + (id to after(seconds)); watch() }

    /** Finishes even if its sheet closes meanwhile: the server's answer says which Tama this is about. */
    suspend fun invite(p: FriendPerson, device: TamaDevice) = withContext(NonCancellable) {
        // One connection at a time.
        if (busy) throw FriendsException("one_at_a_time")
        outcome = null
        early.clear()
        try {
            val invite = answer("POST", "invites", mapOf("friend" to p.id, "model" to device.modelID)).invite ?: throw FriendsException("trouble")
            if (invite.mine) chosen[invite.id] = device.id
            val now = early.remove(invite.id) ?: invite
            if (now.state == "open" || now.state == "accepted") take(now) else ended(now.state, p.id, p.name)
            // Theirs, sent just before ours, with a Tama nothing here connects with.
            if (!invite.mine && fitting(invite.model).isEmpty()) sayCant(p)
        } catch (e: FriendsException) {
            when (e.word) {
                "cooldown" -> coolDown(p.id, e.seconds ?: 60)
                "unavailable" -> { outcome = tr(R.string.friends_x_unavailable, p.name); refresh() }
                else -> throw e
            }
        }
    }

    fun cancelInvite() {
        val open = sent ?: return
        invites = invites - open
        open.invite.friend?.let { coolDown(it.id, 60) }
        quietly { ask("POST", "invites/${open.id}/cancel") }
    }

    suspend fun accept(open: OpenInvite, device: TamaDevice) = withContext(NonCancellable) {
        chosen[open.id] = device.id
        acceptedAt = acceptedAt + (open.id to SystemClock.elapsedRealtime())
        try {
            answer("POST", "invites/${open.id}/accept", mapOf("model" to device.modelID)).invite?.let(::take)
            Unit
        } catch (e: FriendsException) {
            acceptedAt = acceptedAt - open.id
            if (e.word == "no_invite") drop(open.id)
            throw e
        }
    }

    fun decline(open: OpenInvite) {
        drop(open.id)
        quietly { ask("POST", "invites/${open.id}/decline") }
    }

    /** Connected to someone: one answered now would cut that connection. */
    private fun closeInvites() {
        received.filter { it.id !in acceptedAt }.forEach(::decline)
        cancelInvite()
    }

    /** The room for an accepted invitation is open: the friend may come in. */
    fun opened(code: String, invite: String) = quietly {
        for (attempt in 0..2) {
            try { ask("POST", "invites/$invite/room", mapOf("code" to code)); return@quietly } catch (e: FriendsException) {
                if (e.word != "offline") return@quietly
                delay(1000)
            }
        }
    }

    /** The owned Tamas that connect with this model. */
    fun fitting(model: String?): List<TamaDevice> = Gallery.owned.value.filter {
        NearbyLink.supports(it) && (model == null || NearbyLink.canLink(it.modelID, model))
    }

    /** Those that connect with something this friend has. All of them while that isn't known. */
    fun fitting(p: FriendPerson): List<TamaDevice> = fitting(null).let { all ->
        p.toys?.let { toys -> all.filter { d -> toys.any { NearbyLink.canLink(d.modelID, it) } } } ?: all
    }

    private fun drop(id: String) {
        invites = invites.filter { it.id != id }
        if (received.isEmpty()) capsule = null
    }

    private fun take(invite: FriendInvite) {
        val known = invites.any { it.id == invite.id }
        val name = invite.friend?.name ?: tr(R.string.friends_player)
        when (invite.state) {
            "open" -> {
                if (known) return
                if (!invite.mine && fitting(invite.model).isEmpty()) {
                    // Nothing here connects with it: say so, without a word.
                    quietly { ask("POST", "invites/${invite.id}/cant") }
                    return
                }
                if (busy && !invite.mine) {
                    // On its way while we connected to someone else.
                    quietly { ask("POST", "invites/${invite.id}/decline") }
                    return
                }
                invites = invites + OpenInvite(invite, after(invite.seconds))
                if (!invite.mine) show(tr(R.string.friends_x_wants, name), 6000)
                watch()
            }
            "accepted" -> {
                val device = chosen[invite.id]
                // Never over a connection that began in the meantime.
                if (device == null || invite.id in linked || busy) {
                    acceptedAt = acceptedAt - invite.id
                    drop(invite.id)
                    return
                }
                if (!invite.mine && invite.code == null) { watch(); return }
                linked += invite.id
                acceptedAt = acceptedAt - invite.id
                drop(invite.id)
                link = LinkStep(invite.id, invite.code.takeIf { !invite.mine }, device, name)
            }
            else -> {
                drop(invite.id)
                acceptedAt = acceptedAt - invite.id
                if (!invite.mine) return
                if (known) ended(invite.state, invite.friend?.id, name) else early[invite.id] = invite
            }
        }
    }

    /** An invitation of ours is over, without a connection. */
    private fun ended(state: String, friend: String?, name: String) {
        if (state == "unavailable") friend?.let { coolDown(it, 60) }
        say(tr(if (state == "cant") R.string.friends_x_cant else R.string.friends_x_unavailable, name))
    }

    /** Connect was tapped, and nothing here connects with what they have. */
    fun sayCant(p: FriendPerson) { outcome = tr(R.string.friends_x_cant, p.name) }

    private fun say(text: String) {
        outcome = text
        show(text, 4000)
    }

    /** Looks after what counts down: invitations run out, and a lost message is made up for by asking. */
    private fun watch() {
        if (watching?.isActive == true) return
        watching = scope.launch {
            var count = 0
            while (invites.isNotEmpty() || cooldowns.isNotEmpty()) {
                delay(1000)
                count++
                tick++
                cooldowns.filterValues { secondsUntil(it) > 0 }.let { if (it.size != cooldowns.size) cooldowns = it }
                for (open in invites) {
                    val since = acceptedAt[open.id]
                    if (since != null && SystemClock.elapsedRealtime() - since > 25_000) {
                        acceptedAt = acceptedAt - open.id
                        drop(open.id)
                        say(tr(R.string.friends_x_failed, open.name))
                        continue
                    }
                    if (since == null && SystemClock.elapsedRealtime() > open.deadline + 3000) {
                        drop(open.id)
                        if (open.invite.mine) {
                            open.invite.friend?.let { cooldowns = cooldowns + (it.id to after(57)) }
                            say(tr(R.string.friends_x_unavailable, open.name))
                        }
                        continue
                    }
                    if (count % 5 == 0) try { answer("GET", "invites/${open.id}").invite?.let(::take) } catch (_: FriendsException) {}
                }
            }
        }
    }

    private var capsuleJob: Job? = null
    private fun show(text: String, ms: Long) {
        capsule = text
        capsuleJob?.cancel()
        capsuleJob = scope.launch { delay(ms); capsule = null }
    }

    // ---- Being online ----

    private var socket: WebSocket? = null
    private var inFront = false
    private var starting: Job? = null
    private var pinging: Job? = null
    private var retrying: Job? = null
    private var tries = 0
    private var answered = true
    private var watchingNetwork = false

    /** MainActivity onStart. */
    fun appOpened() {
        inFront = true
        if (!watchingNetwork) {
            watchingNetwork = true
            scope.launch { Gallery.owned.collect { tellToys() } }
            runCatching {
                TomomixApp.instance.getSystemService(ConnectivityManager::class.java)
                    .registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            scope.launch { if (inFront && (offline || socket == null)) { tries = 0; start() } }
                        }
                    })
            }
        }
        tries = 0
        start()
    }

    /** MainActivity onStop: friends see it at once. */
    fun appLeft() {
        inFront = false
        starting?.cancel()
        closeSocket()
    }

    private fun start() {
        val used = key ?: return
        if (!inFront || socket != null || starting?.isActive == true) return
        retrying?.cancel()
        starting = scope.launch {
            refresh()
            if (!inFront || socket != null || used != key) return@launch
            if (offline) retryLater() else goOnline()
        }
    }

    /** Opens the socket if there should be one. Also after every refresh: Friends may have been turned back on from
     *  another device. */
    private fun goOnline() {
        val used = key ?: return
        if (!inFront || socket != null || !isOn || offline) return
        retrying?.cancel()
        answered = true
        told = null
        toldToys = null
        val ws = client.newWebSocket(Request.Builder().url("$server/v1/live").header("Authorization", "Bearer $used").build(), Listener())
        socket = ws
        tellPlaying()
        tellToys()
        pinging?.cancel()
        pinging = scope.launch {
            var pings = 0
            while (isActive) {
                delay(12_000)
                if (ws !== socket) break
                if (!answered) { dropped(ws, -1); break }
                answered = false
                ws.send("ping")
                // Every 5 minutes, in case a phone vanished without a word.
                if (++pings % 25 == 0 && !state?.friends.isNullOrEmpty()) refresh()
            }
        }
    }

    private fun closeSocket() {
        pinging?.cancel()
        retrying?.cancel()
        val old = socket
        socket = null
        old?.close(1000, null)
    }

    private fun dropped(old: WebSocket, code: Int) {
        if (old !== socket) return
        socket = null
        pinging?.cancel()
        old.cancel()
        if (!inFront) return
        // 4001: removed or switched off elsewhere. 4000: replaced by a newer one of this phone.
        if (code == 4001) scope.launch { refresh() } else if (code != 4000) retryLater()
    }

    private fun retryLater() {
        val wait = minOf(2L shl minOf(tries, 5), 60L)
        tries++
        retrying?.cancel()
        retrying = scope.launch { delay(wait * 1000); retrying = null; start() }
    }

    private class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            scope.launch {
                if (webSocket !== socket) return@launch
                tries = 0
                answered = true
                if (text != "pong") heard(text)
            }
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            scope.launch { dropped(webSocket, code) }
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { scope.launch { dropped(webSocket, -1) } }
    }

    private fun heard(text: String) {
        val message = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (message.optString("t")) {
            "news" -> scope.launch { refresh() }
            "invite" -> message.optJSONObject("invite")
                ?.let { runCatching { json.decodeFromString<FriendInvite>(it.toString()) }.getOrNull() }?.let(::take)
            // One came or left. What they play is asked for with the list.
            "friend" -> state?.let { s ->
                val id = message.optString("id")
                val now = message.optString("state")
                keep(s.copy(friends = s.friends.map { if (it.id == id) it.copy(state = now) else it }))
            }
            // Another phone of ours was touched last; the next press here takes over again.
            "passive" -> { told = null; settled = false }
        }
    }

    // ---- What's being played ----

    private var page: String? = null
    /** Really played: a button was pressed, or the page stayed a while. */
    private var settled = false
    /** Connected to someone, nearby or online: Connect is off then. */
    var busy by mutableStateOf(false); private set
    private var told: String? = null
    private var settling: Job? = null

    /** Swiping past a Tama doesn't count as playing it. */
    fun pageShown(model: String?) {
        settling?.cancel()
        if (model == null) return
        if (page != model) { page = model; settled = false }
        settling = scope.launch { delay(10_000); settled = true; tellPlaying() }
    }

    /** A button was pressed. */
    fun touched() {
        if (socket == null || settled && told != null) return
        settled = true
        tellPlaying()
    }

    fun connected(now: Boolean) {
        if (busy == now) return
        busy = now
        if (now) {
            settled = true
            closeInvites()
        }
        tellPlaying()
    }

    private var toldToys: String? = null

    /** One Tama of each kind that connects, so friends are only offered what both have. Told on every new socket and when
     *  the Tamas change. */
    private fun tellToys() {
        val ws = socket ?: return
        val models = fitting(null).map { it.modelID }.sorted().distinctBy(NearbyLink::fam)
        val text = JSONObject().put("t", "toys").put("models", org.json.JSONArray(models)).toString()
        if (text == toldToys) return
        toldToys = text
        ws.send(text)
    }

    private fun tellPlaying() {
        val ws = socket ?: return
        val model = page ?: return
        if (!settled) return
        val text = JSONObject().put("t", "play").put("model", model).put("busy", busy).toString()
        if (text == told) return
        told = text
        ws.send(text)
    }
}
