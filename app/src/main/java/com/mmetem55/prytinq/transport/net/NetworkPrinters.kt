package com.mmetem55.prytinq.transport.net

import com.mmetem55.prytinq.driver.epson.EscprCatalog
import com.mmetem55.prytinq.driver.hp.HpMatch
import com.mmetem55.prytinq.printer.Brand
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.mmetem55.prytinq.driver.ipp.IppClient
import com.mmetem55.prytinq.driver.ipp.IppHttpClient
import com.mmetem55.prytinq.driver.ipp.TcpChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.util.ArrayDeque

/** A printer reachable over the network with IPP (AirPrint / Mopria / IPP Everywhere). */
data class NetworkPrinter(
    val host: String,
    val port: Int,
    val tls: Boolean,
    /** Resource path, e.g. "/ipp/print". */
    val path: String,
    val name: String,
    val makeModel: String = "",
    val saved: Boolean = false,
    /** True for a printer reached by a raw print stream (port 9100 / LPR) and driven by a built-in driver (Epson ESC/P-R or HP PCL), not IPP. */
    val raw: Boolean = false,
    /** True when the raw printer is reached over Canon's BJNP (port 8611) instead of a plain socket. */
    val bjnp: Boolean = false,
) {
    val id: String get() = if (raw) "raw:$host:$port" else "net:$host:$port"
    val brand: Brand get() = Brand.fromText(makeModel.ifBlank { name })
    val uri: String get() = "${if (tls) "ipps" else "ipp"}://$host:$port$path"
}

/**
 * Finds IPP printers on the Wi-Fi network (mDNS `_ipp._tcp` / `_ipps._tcp` through Android's NsdManager), remembers printers the user added by address,
 * and probes an address for the right IPP resource path.
 */
class NetworkPrinters(context: Context) {

    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val store = File(context.applicationContext.filesDir, "network_printers.json")

    private val _discovered = MutableStateFlow<List<NetworkPrinter>>(emptyList())
    private val _saved = MutableStateFlow(loadSaved())
    private val _searching = MutableStateFlow(false)

    /** Saved printers first, then ones found by discovery that are not saved. */
    val printers: StateFlow<List<NetworkPrinter>> get() = merged
    private val merged = MutableStateFlow(mergeLists())
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    private var listeners = emptyList<NsdManager.DiscoveryListener>()
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    private fun mergeLists(): List<NetworkPrinter> {
        val saved = _saved.value
        return saved + _discovered.value.filter { d -> saved.none { it.id == d.id } }
    }

    private fun republish() { merged.value = mergeLists() }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val stopRunnable = Runnable { stopDiscovery() }

    /** Searches the network for [timeoutMs] (default 20 s), then stops by itself. Calling it again restarts the timer. */
    @Synchronized
    fun startDiscovery(timeoutMs: Long = 20_000L) {
        handler.removeCallbacks(stopRunnable)
        handler.postDelayed(stopRunnable, timeoutMs)
        if (listeners.isNotEmpty()) return
        _searching.value = true
        Thread { runCatching { discoverBjnp() } }.apply { isDaemon = true }.start()
        listeners = listOf("_ipp._tcp", "_ipps._tcp", "_pdl-datastream._tcp").map { type ->
            val l = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { _searching.value = false }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onServiceFound(info: NsdServiceInfo) { enqueueResolve(info) }
                override fun onServiceLost(info: NsdServiceInfo) {
                    _discovered.update { list -> list.filterNot { it.name == info.serviceName } }
                    republish()
                }
            }
            runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l) }
            l
        }
    }

    /** Canon PIXMA printers answer a UDP broadcast on port 8611 (BJNP); the model comes from their IEEE-1284 id. */
    private fun discoverBjnp() {
        for (ip in com.mmetem55.prytinq.transport.net.Bjnp.discover()) {
            val id = com.mmetem55.prytinq.transport.net.Bjnp.getId(ip) ?: continue
            val model = com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog.find(deviceId = id) ?: continue
            val p = NetworkPrinter(ip, com.mmetem55.prytinq.transport.net.Bjnp.PORT, false, "", model.name, model.mdl.ifBlank { model.name }, raw = true, bjnp = true)
            _discovered.update { list -> if (list.any { it.host == ip }) list else list + p }
            republish()
        }
    }

    @Synchronized
    fun stopDiscovery() {
        handler.removeCallbacks(stopRunnable)
        listeners.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
        listeners = emptyList()
        synchronized(resolveQueue) { resolveQueue.clear(); resolving = false }
        _searching.value = false
    }

    private fun enqueueResolve(info: NsdServiceInfo) {
        synchronized(resolveQueue) { resolveQueue.add(info) }
        resolveNext()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        val info: NsdServiceInfo
        synchronized(resolveQueue) {
            if (resolving) return
            info = resolveQueue.poll() ?: return
            resolving = true
        }
        runCatching {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { done() }
                override fun onServiceResolved(s: NsdServiceInfo) {
                    val addr = s.host
                    // Only IPv4: link-local IPv6 needs a scope id that plain sockets can't use here.
                    if (addr is Inet4Address) {
                        val tls = s.serviceType.contains("_ipps")
                        val txt = s.attributes ?: emptyMap()
                        fun t(k: String) = txt[k]?.toString(Charsets.UTF_8)?.trim().orEmpty()
                        val rp = t("rp").trim('/').ifBlank { "ipp/print" }
                        val make = t("ty").ifBlank { t("product").trim('(', ')') }
                        val isRaw = s.serviceType.contains("_pdl-datastream")
                        val name = s.serviceName.replace("\\032", " ")
                        // A raw-socket printer is only useful when Epson's driver knows the model.
                        if (isRaw && EscprCatalog.find(null, make.ifBlank { name }) == null && HpMatch.find(make.ifBlank { name }) == null &&
                            com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog.find(makeAndModel = make.ifBlank { name }) == null) { done(); return }
                        val p = NetworkPrinter(addr.hostAddress ?: "", s.port, tls, if (isRaw) "" else "/$rp", name, make, raw = isRaw)
                        _discovered.update { list ->
                            val sameHost = list.firstOrNull { it.host == p.host }
                            // IPP wins over the raw socket of the same printer.
                            if (p.raw && sameHost != null && !sameHost.raw) return@update list
                            if (!p.raw && sameHost != null && sameHost.raw) return@update list - sameHost + p
                            // _ipp and _ipps both announce the same printer: keep one entry per host, preferring plain IPP
                            val existing = list.firstOrNull { it.host == p.host }
                            when {
                                existing == null -> list + p
                                existing.tls && !p.tls -> list - existing + p
                                !existing.tls && p.tls -> list
                                else -> list - existing + p
                            }
                        }
                        republish()
                    }
                    done()
                }
                private fun done() { synchronized(resolveQueue) { resolving = false }; resolveNext() }
            })
        }.onFailure { synchronized(resolveQueue) { resolving = false } }
    }

    /**
     * Asks the printer at [host] (optionally [port]) for its attributes, trying the usual IPP ports and paths. Blocking; call from a worker thread. Returns
     * null if nothing answered like a printer.
     */
    fun probe(host: String, port: Int? = null): NetworkPrinter? {
        val ports = if (port != null) listOf(port to false, port to true) else listOf(631 to false, 80 to false, 631 to true, 443 to true)
        val paths = listOf("/ipp/print", "/ipp/printer", "/ipp", "/")
        for ((p, tls) in ports) for (path in paths) {
            val client = IppClient(IppHttpClient({ TcpChannel(host, p, tls, 2_500) }, host), "${if (tls) "ipps" else "ipp"}://$host:$p$path", path)
            val caps = runCatching { client.getPrinterAttributes() }.getOrNull() ?: continue
            return NetworkPrinter(host, p, tls, path, caps.name.ifBlank { caps.makeAndModel.ifBlank { host } }, caps.makeAndModel, saved = true)
        }
        return probeRaw(host)
    }

    /** No IPP answer: an Epson printer may still take a raw stream on 9100 (or LPR 515); SNMP tells which model it is. */
    private fun probeRaw(host: String): NetworkPrinter? {
        com.mmetem55.prytinq.transport.net.Bjnp.getId(host)?.let { id ->
            com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog.find(deviceId = id)?.let { m ->
                return NetworkPrinter(host, com.mmetem55.prytinq.transport.net.Bjnp.PORT, false, "", m.name, m.mdl.ifBlank { m.name }, saved = true, raw = true, bjnp = true)
            }
        }
        val open = listOf(9100, 515).firstOrNull { p -> runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(host, p), 1_500) } }.isSuccess } ?: return null
        val descr = com.mmetem55.prytinq.transport.net.Snmp.getString(host, com.mmetem55.prytinq.transport.net.Snmp.OID_DEVICE_DESCR)
            ?: com.mmetem55.prytinq.transport.net.Snmp.getString(host, com.mmetem55.prytinq.transport.net.Snmp.OID_SYS_DESCR) ?: return null
        val name = EscprCatalog.find(null, descr)?.ppdName ?: HpMatch.find(descr)?.name
            ?: com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog.find(makeAndModel = descr)?.name ?: return null
        return NetworkPrinter(host, if (open == 515) 9100 else open, false, "", name, descr, saved = true, raw = true)
    }

    fun save(p: NetworkPrinter) {
        _saved.update { list -> list.filterNot { it.id == p.id } + p.copy(saved = true) }
        persist(); republish()
    }

    fun forget(id: String) {
        _saved.update { list -> list.filterNot { it.id == id } }
        persist(); republish()
    }

    fun find(id: String): NetworkPrinter? = merged.value.firstOrNull { it.id == id }

    private fun persist() {
        runCatching {
            val arr = JSONArray()
            _saved.value.forEach {
                arr.put(JSONObject().put("host", it.host).put("port", it.port).put("tls", it.tls).put("path", it.path).put("name", it.name).put("make", it.makeModel).put("raw", it.raw).put("bjnp", it.bjnp))
            }
            store.writeText(arr.toString())
        }
    }

    private fun loadSaved(): List<NetworkPrinter> = runCatching {
        val arr = JSONArray(store.readText())
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            NetworkPrinter(o.getString("host"), o.getInt("port"), o.getBoolean("tls"), o.getString("path"), o.getString("name"), o.optString("make"), saved = true, raw = o.optBoolean("raw"), bjnp = o.optBoolean("bjnp"))
        }
    }.getOrDefault(emptyList())
}
