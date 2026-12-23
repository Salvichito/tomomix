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
        data class Failed(val message: String) : Phase()
    }

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()
    private val _phase = MutableStateFlow<Phase>(Phase.Idle)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private var controller: TamaController? = null
    private var endpoint: String? = null
    private var ctx: Context? = null

    private val pairs = listOf(
        setOf("tamago"), setOf("connection-v3"), setOf("plus-color"), setOf("id"), setOf("idl"), setOf("ps"),
        setOf("id", "idl"), setOf("idl", "ps"), setOf("id-melody"), setOf("id-melody", "id"), setOf("id-melody", "idl"),
        // Meets / On, any edition with any (iOS NearbyLinkSession, measured 2026-11-30)
        setOf("meets-on"),
        // Digimon V1/V2/V3 battles over the battle wire (iOS NearbyLinkSession, 2026-12-07)
        setOf("digimon"),
        // By infrared, by sound and by a code for the camera (iOS NearbyLinkSession, 2026-12-22)
        setOf("mix"), setOf("smart"), setOf("pix"),
    )
    private val meetsOn by lazy { Catalog.all().filter { it.family == Family.T18 }.map { it.id }.toSet() }
    private fun fam(id: String) = when {
        id in meetsOn -> "meets-on"
        id.startsWith("digimon-") -> "digimon"
        id.startsWith("pix-") -> "pix"
        id == "plus-color-hexa" -> "plus-color"
        else -> id
    }
    fun supports(d: TamaDevice) = pairs.any { fam(d.modelID) in it }
    fun canLink(a: String, b: String) = pairs.any { it == setOf(fam(a), fam(b)) }
    /** Frames one Tama may run ahead (iOS LinkPort.window(for:), which explains why the Meets/On is fine with 3).
     *  0 = burst mode, no lockstep (link_port.h, iOS LinkPort.burstsOnly): the Digimon waits over a second for an answer,
     *  and the Pix only passes a picture of its code across.
     *  -1 = turn mode (link_port.h, iOS LinkPort.takesTurns): the m!x and the Smart always (iOS LinkPort.alwaysTakesTurns),
     *  others only when [OnlineLink] found both apps can (P's with P's). */
    fun window(id: String, turns: Boolean) = when {
        id.startsWith("digimon-") || id.startsWith("pix") -> 0
        turns || id == "mix" || id == "smart" -> -1
        id == "connection-v3" -> 2
        else -> 3
    }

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
        ctx = context.applicationContext
        controller = c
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
        if (_phase.value !is Phase.Connected && _phase.value !is Phase.Connecting) stop()
        else ctx?.let { runCatching { client().stopAdvertising(); client().stopDiscovery() } }
    }

    fun stop() {
        ctx?.let {
            runCatching { client().stopAdvertising(); client().stopDiscovery(); client().stopAllEndpoints() }
        }
        // Only drop a link this session made: the same Tama may be linked
        // over the internet (OnlineLink), and closing Connect after that
        // used to cut it (iOS NearbyLinkSession.teardown does the same check).
        if (endpoint != null) controller?.setLink(null, null)
        endpoint = null
        _peers.value = emptyList()
        _phase.value = Phase.Idle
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
            val dev = info.endpointName.substringAfter('|', "")
            val mine = controller?.device?.modelID
            if (mine == null || !canLink(mine, dev)) { client().rejectConnection(id); return }
            _phase.value = Phase.Connecting(info.endpointName.substringBefore('|'))
            pendingPeerDevice = dev
            client().acceptConnection(id, payloads)
        }
        override fun onConnectionResult(id: String, result: ConnectionResolution) {
            if (!result.status.isSuccess) { _phase.value = Phase.Failed(tr(R.string.the_other_phone_didn_t_connect)); return }
            endpoint = id
            runCatching { client().stopAdvertising(); client().stopDiscovery() }
            val name = (_phase.value as? Phase.Connecting)?.name ?: tr(R.string.a_friend)
            _phase.value = Phase.Connected(name, pendingPeerDevice)
            controller?.setLink({ bytes -> client().sendPayload(id, Payload.fromBytes(bytes)) }, name)
        }
        override fun onDisconnected(id: String) {
            if (id != endpoint) return
            controller?.setLink(null, null)
            endpoint = null
            _phase.value = Phase.Idle
        }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return
            controller?.linkReceive(bytes)?.let { reply -> client().sendPayload(id, Payload.fromBytes(reply)) }
        }
        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {}
    }
}
