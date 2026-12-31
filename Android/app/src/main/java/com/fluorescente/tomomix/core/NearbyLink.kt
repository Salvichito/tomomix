package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.Manifest
import android.content.Context
import android.os.Build
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Connect Nearby: two phones, two Tamas, talking over Bluetooth/Wi-Fi with
 * Nearby Connections (the Android counterpart of the iOS app's Multipeer
 * link). Only Tamas that have been seen to complete an exchange are paired
 * (the iOS NearbyLinkSession.linkablePairs).
 */
object NearbyLink {
    private const val SERVICE = "com.fluorescente.tomomix.link"

    data class Peer(val endpointId: String, val name: String, val deviceId: String, val compatible: Boolean)
    sealed class Phase {
        data object Idle : Phase()
        data object Searching : Phase()
        data class Connecting(val name: String) : Phase()
        data class Connected(val name: String, val peerDeviceId: String? = null) : Phase()
        /** The other phone dropped out (or this one did): finding each other again. */
        data class Reconnecting(val name: String, val peerDeviceId: String? = null) : Phase()
        data class Failed(val message: String) : Phase()
    }

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()
    private val _phase = MutableStateFlow<Phase>(Phase.Idle)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** The Tama this connection is for: the one it started with, then the one the player moved on to ([pageShown]). */
    private var controller: PageController? = null
    /** The Tama whose page the player is on. */
    private var wanted: PageController? = null
    private var live: LiveLink? = null
    private val gate = LinkGate()
    /** The friend's phone has been told which toy this one is on: nothing before the connection says it for sure. */
    private var toldToy = false
    private var endpoint: String? = null
    private var ctx: Context? = null

    // ---- Reconnecting (iOS NearbyLinkSession does the same) ----
    // Each phone makes up a token and tells the other once connected. When
    // the connection drops, both announce themselves and look under a
    // service of their own, with their token in the name, and pair up again
    // without asking. Older app versions never send a token (and
    // ignore ours: link_port.c skips unknown kinds), so with those a drop
    // ends the connection, as it always did.
    private const val AGAIN = "$SERVICE.again"
    private const val HELLO: Byte = 0x10
    private const val BYE: Byte = 0x11
    /** What [FriendScreen] and [LinkSwitch] say. Older apps skip it (link_port.c). */
    private const val SCREEN: Byte = 0x12
    private const val RETURN_MS = 120_000L
    private const val RETRY_MS = 3_000L
    private val me = java.util.UUID.randomUUID().toString().take(8)
    private var them: String? = null
    private var foundAgain: String? = null
    private var returnBy = 0L
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val giveUp = Runnable { reconnectFailed() }
    private val search = Runnable { lookAgain() }
    private val ask = Runnable { askAgain() }

    private val pairs = listOf(
        // By radio bump (iOS NearbyLinkSession, 2026-12-25)
        setOf("tamagotchi-friends"),
        // 4U and 4U+ by NFC touch (iOS NearbyLinkSession, 2026-12-25)
        setOf("4u"),
        setOf("tamago"), setOf("connection-v3"), setOf("uratama"), setOf("plus-color"), setOf("id"), setOf("idl"), setOf("ps"),
        setOf("id", "idl"), setOf("idl", "ps"), setOf("id-melody"), setOf("id-melody", "id"), setOf("id-melody", "idl"),
        // The iD side speaks the Plus Color's older kind of signal (iOS NearbyLinkSession, 2026-12-31)
        setOf("plus-color", "id"), setOf("plus-color", "id-melody"), setOf("plus-color", "idl"),
        // Meets / On, any edition with any (iOS NearbyLinkSession, measured 2026-11-30)
        setOf("meets-on"),
        // Digimon V1/V2/V3 battles over the battle wire (iOS NearbyLinkSession, 2026-12-07)
        setOf("digimon"),
        // By infrared, by sound and by a code for the camera (iOS NearbyLinkSession, 2026-12-22)
        setOf("mix"), setOf("smart"), setOf("pix"),
    )
    private val meetsOn by lazy { Catalog.all().filter { it.family == Family.T18 }.map { it.id }.toSet() }
    internal fun fam(id: String) = when {
        id in meetsOn -> "meets-on"
        id.startsWith("digimon-") -> "digimon"
        id.startsWith("pix-") -> "pix"
        id == "plus-color-hexa" -> "plus-color"
        id == "4u-plain" -> "4u"
        else -> id
    }
    fun supports(d: TamaDevice) = pairs.any { fam(d.modelID) in it }
    /** Not the Hexagontchi with the iD L: the real ones don't either (iOS NearbyLinkSession.canLink). */
    fun canLink(a: String, b: String) = setOf(a, b) != setOf("idl", "plus-color-hexa") && pairs.any { it == setOf(fam(a), fam(b)) } || meetsWithMix(a, b)
    /** A Meets with an m!x, whichever comes first: a visit and a gift (iOS NearbyLinkSession.isMeetsWithMix, 2026-12-30). Not the On or the Some. */
    fun meetsWithMix(a: String, b: String?) = (a == "mix" && b?.startsWith("meets-") == true) || (b == "mix" && a.startsWith("meets-"))
    /** Frames one Tama may run ahead (iOS LinkPort.window(for:), which explains why the Meets/On is fine with 3).
     *  0 = burst mode, no lockstep (link_port.h, iOS LinkPort.burstsOnly): the Digimon waits over a second for an answer,
     *  and the Pix only passes a picture of its code across.
     *  -1 = turn mode (link_port.h, iOS LinkPort.takesTurns): the m!x, the Smart, the Friends and the 4U always (iOS LinkPort.alwaysTakesTurns),
     *  others only when [OnlineLink] found both apps can (P's with P's).
     *  -3 = turn mode for an m!x with a Meets, whose bytes come without their time (link_port.h LP_PLAIN, iOS LinkPort.passesBareBytes).
     *  -2 = quick (link_swap.h, iOS LinkPort.isQuick): only when both apps can, see [quick] and [quickNearby]. */
    fun window(id: String, peer: String?, turns: Boolean, quick: Boolean) = when {
        quick -> -2
        meetsWithMix(id, peer) -> if (id == "mix") -3 else -1
        id.startsWith("digimon-") || id.startsWith("pix") -> 0
        turns || id == "mix" || id == "smart" || id == "tamagotchi-friends" || id == "4u" || id == "4u-plain" -> -1
        id == "connection-v3" || id == "uratama" -> 2
        else -> 3
    }

    /** Pairs that connect the quick way over the internet (iOS LinkPort.isQuick, which has the measurements). */
    fun quick(a: String, b: String) = listOf(a, b).let { ab ->
        ab.all { it in quickColour } || ab.all { it in meetsOn }
    }
    /** Pairs that connect the quick way nearby (iOS LinkPort.isQuickNearby, which has the measurements). */
    fun quickNearby(a: String, b: String) = a == "ps" && b == "ps"
    private val quickColour = setOf("plus-color", "plus-color-hexa", "id", "id-melody", "idl", "ps")

    fun permissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 37 -> arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.NEARBY_WIFI_DEVICES, "android.permission.ACCESS_LOCAL_NETWORK")
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.NEARBY_WIFI_DEVICES)
        Build.VERSION.SDK_INT >= 31 -> arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION)
        else -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun client() = Nearby.getConnectionsClient(ctx!!)

    fun start(context: Context, c: TamaController) {
        stop()
        LocalLink.stop()
        ctx = context.applicationContext
        controller = c
        wanted = c
        _peers.value = emptyList()
        _phase.value = Phase.Searching
        val name = "${Build.MODEL}|${c.device.modelID}"
        client().startAdvertising(name, SERVICE, lifecycle, AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build())
            .addOnFailureListener { couldntSearch(it) }
        client().startDiscovery(SERVICE, discovery, DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build())
            .addOnFailureListener { couldntSearch(it) }
    }

    private fun couldntSearch(e: Exception) {
        android.util.Log.w("NearbyLink", "start failed", e)
        if (_phase.value is Phase.Failed) return
        runCatching { client().stopAdvertising(); client().stopDiscovery() }
        _phase.value = Phase.Failed(tr(R.string.couldn_t_look_for_phones_nearby_check_th))
    }

    /** The other phone's device, for the "What to do now" steps. */
    private var pendingPeerDevice: String? = null

    fun connect(p: Peer) {
        if (ctx == null) return
        _phase.value = Phase.Connecting(p.name)
        pendingPeerDevice = p.deviceId
        client().requestConnection("${Build.MODEL}|${controller?.device?.modelID}", p.endpointId, lifecycle)
            .addOnFailureListener { _phase.value = Phase.Failed(tr(R.string.couldn_t_connect_to_x, p.name)) }
    }

    /** Closing the sheet while still searching stops looking; a live link stays. */
    fun sheetClosed() {
        if (_phase.value is Phase.Reconnecting) return
        if (_phase.value !is Phase.Connected && _phase.value !is Phase.Connecting) stop()
        else ctx?.let { runCatching { client().stopAdvertising(); client().stopDiscovery() } }
    }

    fun stop() {
        val on = endpoint
        ctx?.let {
            runCatching { client().stopAdvertising(); client().stopDiscovery() }
            if (on != null && them != null) {
                // On purpose: say so, or the other phone waits for this one to return.
                runCatching { client().sendPayload(on, Payload.fromBytes(byteArrayOf(BYE))) }
                main.postDelayed({ runCatching { client().disconnectFromEndpoint(on) } }, 500)
            } else runCatching { client().stopAllEndpoints() }
        }
        clearReconnect()
        // Only drop a link this session made: the same Tama may be linked
        // over the internet (OnlineLink), and closing Connect after that
        // used to cut it (iOS NearbyLinkSession.teardown does the same check).
        if (on != null || _phase.value is Phase.Reconnecting) ended()
        endpoint = null
        them = null
        _peers.value = emptyList()
        _phase.value = Phase.Idle
    }

    private fun ended() {
        live?.end()
        live = null
        FriendScreen.stop(lost = false)
        controller?.setLink(null, null)
        controller = null
        wanted = null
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
        val was = _phase.value
        val link = live
        if (was is Phase.Connected && link != null) {
            if (!FriendScreen.friendSwitches || (toldToy && to === from)) return
            toldToy = true
            if (to !== from) {
                from.setLink(null, null)
                controller = to
            }
            FriendScreen.moved(to)
            link.moveTo(to)
        } else if (was is Phase.Reconnecting && FriendScreen.state.value.everywhere && to !== from) {
            from.setLink(null, null)
            controller = to
            to.setLink(null, was.name)
            FriendScreen.waitingOn(to)
        }
    }

    /** The two toys now have this port, or can't connect (null). */
    private fun linked(link: LiveLink, port: LinkPort?) {
        val name = (_phase.value as? Phase.Connected)?.name ?: return
        _phase.value = Phase.Connected(name, link.friendModel)
        FriendScreen.linked(port, name, link.friendModel, link.fits)
        link.page.setLink(port, name)
    }

    private fun friendSaid(message: ByteArray) {
        val pair = LinkSwitch.opened(message)
        if (pair != null) gate.opened(pair)
        else if (message.firstOrNull() == LinkSwitch.TOY) {
            val link = live ?: return
            link.receive(message)
            FriendScreen.friendMoved()
        } else {
            FriendScreen.receive(message)
            follow()
        }
    }

    private fun clearReconnect() {
        main.removeCallbacks(giveUp); main.removeCallbacks(search); main.removeCallbacks(ask)
        foundAgain = null
    }

    private fun reconnect(name: String, device: String?) {
        _phase.value = Phase.Reconnecting(name, device)
        live?.end()
        live = null
        FriendScreen.stop(lost = true)
        controller?.setLink(null, name)
        follow()
        returnBy = android.os.SystemClock.elapsedRealtime() + RETURN_MS
        main.postDelayed(giveUp, RETURN_MS)
        lookAgain()
    }

    private fun lookAgain() {
        main.removeCallbacks(search)
        if (_phase.value !is Phase.Reconnecting || ctx == null) return
        foundAgain = null
        runCatching { client().stopAdvertising(); client().stopDiscovery() }
        val name = "${Build.MODEL}|${controller?.device?.modelID}|$me"
        val retry = { e: Exception ->
            android.util.Log.w("NearbyLink", "looking again failed", e)
            main.removeCallbacks(search)
            main.postDelayed(search, RETRY_MS)
            Unit
        }
        client().startAdvertising(name, AGAIN, lifecycle, AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build())
            .addOnFailureListener { retry(it) }
        client().startDiscovery(AGAIN, againDiscovery, DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build())
            .addOnFailureListener { retry(it) }
    }

    /** One of the two asks (the lower token), the other accepts. */
    private fun askAgain() {
        main.removeCallbacks(ask)
        val id = foundAgain ?: return
        if (_phase.value !is Phase.Reconnecting || me > (them ?: return)) return
        client().requestConnection("${Build.MODEL}|${controller?.device?.modelID}|$me", id, lifecycle)
            .addOnFailureListener { main.postDelayed(ask, RETRY_MS) }
    }

    private fun reconnectFailed() {
        if (_phase.value !is Phase.Reconnecting) return
        controller?.tellPlayer(tr(R.string.the_connection_to_your_friend_ended))
        stop()
    }

    /** MainActivity onStart: searches may not survive the background. */
    fun appForegrounded() {
        if (_phase.value !is Phase.Reconnecting) return
        if (android.os.SystemClock.elapsedRealtime() > returnBy) reconnectFailed() else lookAgain()
    }

    private val againDiscovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            if (info.endpointName.split('|').getOrNull(2) != them) return
            foundAgain = id
            askAgain()
        }
        override fun onEndpointLost(id: String) { if (id == foundAgain) foundAgain = null }
    }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            val (name, dev) = info.endpointName.split('|').let { (it.getOrNull(0) ?: tr(R.string.phone)) to (it.getOrNull(1) ?: "") }
            val mine = controller?.device?.modelID ?: return
            _peers.value = _peers.value.filter { it.endpointId != id } + Peer(id, name, dev, canLink(mine, dev))
        }
        override fun onEndpointLost(id: String) { _peers.value = _peers.value.filter { it.endpointId != id } }
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            if (_phase.value is Phase.Reconnecting) {
                if (them != null && info.endpointName.split('|').getOrNull(2) == them) {
                    // Perhaps on another toy since.
                    pendingPeerDevice = info.endpointName.split('|').getOrNull(1) ?: pendingPeerDevice
                    client().acceptConnection(id, payloads)
                }
                else client().rejectConnection(id)
                return
            }
            val dev = info.endpointName.substringAfter('|', "")
            val mine = controller?.device?.modelID
            if (mine == null || !canLink(mine, dev)) { client().rejectConnection(id); return }
            _phase.value = Phase.Connecting(info.endpointName.substringBefore('|'))
            pendingPeerDevice = dev
            client().acceptConnection(id, payloads)
        }
        override fun onConnectionResult(id: String, result: ConnectionResolution) {
            val again = _phase.value as? Phase.Reconnecting
            if (!result.status.isSuccess && again != null) { main.postDelayed(ask, RETRY_MS); return }
            if (!result.status.isSuccess) { _phase.value = Phase.Failed(tr(R.string.the_other_phone_didn_t_connect)); return }
            endpoint = id
            runCatching { client().stopAdvertising(); client().stopDiscovery() }
            clearReconnect()
            val name = again?.name ?: (_phase.value as? Phase.Connecting)?.name ?: tr(R.string.a_friend)
            _phase.value = Phase.Connected(name, pendingPeerDevice)
            client().sendPayload(id, Payload.fromBytes(byteArrayOf(HELLO) + me.toByteArray()))
            val c = controller ?: return
            val say = { it: ByteArray -> client().sendPayload(id, Payload.fromBytes(byteArrayOf(SCREEN) + it)); Unit }
            gate.reset()
            toldToy = false
            val link = LiveLink(c, (_phase.value as Phase.Connected).peerDeviceId, gate, friendIsQuickNearby = { FriendScreen.friendIsQuickNearby },
                signal = { client().sendPayload(id, Payload.fromBytes(it)) }, say = say, onPort = ::linked)
            live = link
            link.start()
            FriendScreen.start(c, send = say)
            follow()
        }
        override fun onDisconnected(id: String) {
            if (id != endpoint) return
            endpoint = null
            val was = _phase.value as? Phase.Connected
            if (was != null && them != null) { reconnect(was.name, was.peerDeviceId); return }
            ended()
            _phase.value = Phase.Idle
        }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return
            if (id != endpoint) return
            when (bytes.firstOrNull()) {
                HELLO -> them = String(bytes, 1, bytes.size - 1)
                SCREEN -> friendSaid(bytes.copyOfRange(1, bytes.size))
                BYE -> { them = null; stop() }
                else -> gate.receive(bytes)
            }
        }
        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {}
    }
}
