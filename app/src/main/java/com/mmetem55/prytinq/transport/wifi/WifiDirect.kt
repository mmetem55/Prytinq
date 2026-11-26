package com.mmetem55.prytinq.transport.wifi

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WpsInfo
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.mmetem55.prytinq.printer.Brand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address

/**
 * Two ways to reach a printer that is not on the home network: 1. Wi-Fi Direct (Android's [WifiP2pManager]): find printers nearby, connect with
 * push-button (PBC), and hand the printer's address to the normal network-printer path (IPP / raw / BJNP). 2.
 */
class WifiDirect(context: Context) {

    private val app = context.applicationContext
    private val p2p = app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiverOn = false
    private var connectingName = ""

    data class Peer(val address: String, val name: String, val type: String?, val status: Int, val brand: Brand, val printerLike: Boolean)

    sealed interface Phase {
        data object Idle : Phase
        data object Discovering : Phase
        data class Connecting(val name: String) : Phase
        /** [host] is the printer's address; null when this phone became the group owner (then the printer must be found by discovery). */
        data class Connected(val name: String, val host: String?) : Phase
        /** [code]: -1 permission missing, -2 Wi-Fi Direct not available, otherwise a WifiP2pManager error (0 error, 1 unsupported, 2 busy). */
        data class Failed(val code: Int) : Phase
    }

    sealed interface ApPhase {
        data object Idle : ApPhase
        data class Joining(val ssid: String) : ApPhase
        data class Joined(val ssid: String, val host: String?) : ApPhase
        data class Failed(val reason: String) : ApPhase
    }

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()
    private val _phase = MutableStateFlow<Phase>(Phase.Idle)
    val phase: StateFlow<Phase> = _phase.asStateFlow()
    private val _ap = MutableStateFlow<ApPhase>(ApPhase.Idle)
    val ap: StateFlow<ApPhase> = _ap.asStateFlow()

    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasPermission() = permissions().all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun p2pAvailable() = p2p != null && app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, i: Intent) {
            val m = p2p ?: return
            val ch = channel ?: return
            when (i.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> runCatching {
                    m.requestPeers(ch) { list ->
                        _peers.value = list.deviceList.map { d -> peerOf(d) }.sortedWith(compareByDescending<Peer> { it.printerLike }.thenBy { it.name })
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> runCatching {
                    m.requestConnectionInfo(ch) { info ->
                        if (info != null && info.groupFormed) {
                            val host = if (info.isGroupOwner) null else info.groupOwnerAddress?.hostAddress
                            _phase.value = Phase.Connected(connectingName, host)
                        } else if (_phase.value is Phase.Connected) {
                            _phase.value = Phase.Idle
                        }
                    }
                }
            }
        }
    }

    private fun peerOf(d: WifiP2pDevice): Peer {
        val name = d.deviceName.orEmpty()
        val type = d.primaryDeviceType
        return Peer(d.deviceAddress.orEmpty(), name, type, d.status, WifiDirectNames.brandOf(name), WifiDirectNames.looksLikePrinter(name, type))
    }

    @SuppressLint("MissingPermission")
    fun start() {
        val m = p2p
        if (m == null || !p2pAvailable()) { _phase.value = Phase.Failed(-2); return }
        if (!hasPermission()) { _phase.value = Phase.Failed(-1); return }
        runCatching {
            if (channel == null) channel = m.initialize(app, Looper.getMainLooper(), null)
            if (!receiverOn) {
                val f = IntentFilter().apply {
                    addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                    addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                }
                ContextCompat.registerReceiver(app, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
                receiverOn = true
            }
            _phase.value = Phase.Discovering
            m.discoverPeers(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {}
                override fun onFailure(reason: Int) { _phase.value = Phase.Failed(reason) }
            })
        }.onFailure { _phase.value = Phase.Failed(if (it is SecurityException) -1 else 0) }
    }

    /** Stops searching; an established group stays up. */
    @SuppressLint("MissingPermission")
    fun stop() {
        runCatching { channel?.let { p2p?.stopPeerDiscovery(it, null) } }
        if (receiverOn) { runCatching { app.unregisterReceiver(receiver) }; receiverOn = false }
        if (_phase.value is Phase.Discovering) _phase.value = Phase.Idle
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun connect(peer: Peer) {
        val m = p2p ?: return
        val ch = channel ?: return
        connectingName = peer.name
        val cfg = WifiP2pConfig().apply {
            deviceAddress = peer.address
            wps.setup = WpsInfo.PBC
        }
        _phase.value = Phase.Connecting(peer.name)
        runCatching {
            m.connect(ch, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {}   // the connection-changed broadcast moves us to Connected
                override fun onFailure(reason: Int) { _phase.value = Phase.Failed(reason) }
            })
        }.onFailure { _phase.value = Phase.Failed(if (it is SecurityException) -1 else 0) }
    }

    fun disconnect() {
        val ch = channel
        if (ch != null) runCatching { p2p?.removeGroup(ch, null) }
        _phase.value = Phase.Idle
    }

    // ---- printer's own access point -------------------------------------------------------------------------

    private var apCallback: ConnectivityManager.NetworkCallback? = null

    fun apSupported() = Build.VERSION.SDK_INT >= 29

    /** Joins [ssid] (WPA2 when [passphrase] is non-empty, open otherwise) as a local-only network and binds this process to it. */
    fun joinAccessPoint(ssid: String, passphrase: String?) {
        if (!apSupported()) { _ap.value = ApPhase.Failed("android10"); return }
        leaveAccessPoint()
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).apply {
            if (!passphrase.isNullOrEmpty()) setWpa2Passphrase(passphrase)
        }.build()
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        _ap.value = ApPhase.Joining(ssid)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runCatching { cm.bindProcessToNetwork(network) }
                _ap.value = ApPhase.Joined(ssid, gatewayOf(cm.getLinkProperties(network)))
            }
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                val cur = _ap.value
                if (cur is ApPhase.Joined) _ap.value = ApPhase.Joined(ssid, gatewayOf(lp) ?: cur.host)
            }
            override fun onUnavailable() { _ap.value = ApPhase.Failed("unavailable") }
            override fun onLost(network: Network) {
                runCatching { cm.bindProcessToNetwork(null) }
                _ap.value = ApPhase.Idle
            }
        }
        apCallback = cb
        runCatching { cm.requestNetwork(req, cb, 60_000) }.onFailure { _ap.value = ApPhase.Failed(it.message ?: "error") }
    }

    private fun gatewayOf(lp: LinkProperties?): String? =
        lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress

    fun leaveAccessPoint() {
        apCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        apCallback = null
        runCatching { cm.bindProcessToNetwork(null) }
        _ap.value = ApPhase.Idle
    }
}
