package com.mmetem55.prytinq.printer

import com.mmetem55.prytinq.driver.epson.EpsonStatus
import com.mmetem55.prytinq.driver.epson.EscprCatalog
import com.mmetem55.prytinq.driver.epson.EscprProfiles
import com.mmetem55.prytinq.driver.escpos.EscposProfiles
import com.mmetem55.prytinq.driver.hp.HpMatch
import com.mmetem55.prytinq.driver.hp.HpCatalog
import com.mmetem55.prytinq.driver.hp.PrinterIdentity
import com.mmetem55.prytinq.driver.hp.PrinterStatus
import com.mmetem55.prytinq.driver.ipp.IppProfiles
import com.mmetem55.prytinq.transport.net.NetworkPrinter
import com.mmetem55.prytinq.transport.net.NetworkPrinters
import android.content.Context
import com.mmetem55.prytinq.driver.ipp.IppChannelFactory
import com.mmetem55.prytinq.driver.ipp.IppClient
import com.mmetem55.prytinq.driver.ipp.IppHttpClient
import com.mmetem55.prytinq.driver.ipp.IppPrinterCaps
import com.mmetem55.prytinq.driver.ipp.TcpChannel
import com.mmetem55.prytinq.print.SettingsStore
import com.mmetem55.prytinq.scan.ScanCaps
import com.mmetem55.prytinq.scan.ScanEndpoint
import com.mmetem55.prytinq.scan.ScanException
import com.mmetem55.prytinq.scan.ScanProtocol
import com.mmetem55.prytinq.scan.ScannerBackend
import com.mmetem55.prytinq.scan.ScannerLocator
import com.mmetem55.prytinq.transport.usb.UsbPrinterManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Transport { USB, WIFI, BLUETOOTH }

/**
 * Single place that knows every printer the app can use (HP over USB, IPP over USB, network printers) and which one is active. The print engine, the
 * settings screen and the system print service all go through it.
 */
class PrinterHub(
    private val context: Context,
    val usb: UsbPrinterManager,
    private val store: SettingsStore,
    private val scope: CoroutineScope,
) {
    val network = NetworkPrinters(context)
    val bluetooth = com.mmetem55.prytinq.transport.bluetooth.BluetoothPrinters(context)

    private val _selected = MutableStateFlow(store.selectedPrinter)
    /** null = automatic (the USB printer when connected). */
    val selected: StateFlow<String?> = _selected.asStateFlow()

    private val _caps = MutableStateFlow<Map<String, IppPrinterCaps>>(emptyMap())
    private val workingPaths = HashMap<String, String>()
    // Declared before `active` and `init`: their coroutines start on another thread while the constructor is still running.
    private val scanners = HashMap<String, Pair<ScannerBackend, ScanCaps>>()
    private val escprProfiles = HashMap<String, PrinterProfile>()

    /** Ink / condition read by [inkLoop] for printers that have no IPP markers: Epson remote status over USB, Printer-MIB over SNMP. Key: [inkKey]. */
    private val _ink = MutableStateFlow<Map<String, PrinterStatus>>(emptyMap())
    private fun inkKey(a: ActivePrinter) = a.id + "|" + a.name

    private val realActive: StateFlow<ActivePrinter?> = combine(usb.state, usb.status, network.printers, _selected, _caps) { st, hpStatus, nets, sel, caps ->
        compute(st, hpStatus, nets, sel, caps)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** The active printer, with ink read over USB or SNMP merged in when it reports none itself. */
    val active: StateFlow<ActivePrinter?> = combine(realActive, _ink) { real, ink ->
        real?.let { r -> if (r.status == null) ink[inkKey(r)]?.let { st -> r.copy(status = st) } ?: r else r }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    init {
        // A reconnected USB device has new interface handles: probe its scanner again.
        scope.launch { usb.state.collect { forgetScanner() } }
        // Ink levels of Epson-over-USB and raw-socket (SNMP) printers, which have no IPP markers.
        scope.launch { inkLoop() }
        // Keep ink levels / state of the active IPP printer fresh.
        scope.launch {
            while (true) {
                val a = active.value
                if (a != null && !a.isHpUsb && !a.escprUsb && a.network?.raw != true && a.bluetooth == null && a.gp == null && (a.connected || a.transport == Transport.WIFI)) {
                    withContext(Dispatchers.IO) { runCatching { refreshCaps(a.id) } }
                }
                delay(if (a?.status == null) 4_000 else 15_000)
            }
        }
    }

    /** True when [a] is a printer [readInk] can ask: an Epson on USB, or any raw-socket network printer (SNMP). */
    private fun inkPollable(a: ActivePrinter): Boolean {
        if (a.bluetooth != null || !a.connected) return false
        val n = a.network
        if (n != null) return n.raw && !n.bjnp
        return a.transport == Transport.USB && !a.isHpUsb && a.brand == Brand.EPSON && (a.escprUsb || a.gp != null)
    }

    /** One status read for [a] (blocking, off the main thread): null when the printer or its link does not answer. */
    private fun readInk(a: ActivePrinter): PrinterStatus? {
        val n = a.network
        if (n != null) return com.mmetem55.prytinq.transport.net.SnmpInk.read(n.host)
        val raw = usb.exchange(EpsonStatus.REQUEST, accept = EpsonStatus::isComplete) ?: return null
        return EpsonStatus.parse(raw)
    }

    /** Reads the ink status of the active printer now (the ink card's refresh button); false when this printer is not one [inkLoop] covers. */
    fun refreshInk(): Boolean {
        val a = realActive.value ?: return false
        if (a.status != null || !inkPollable(a)) return false
        readInk(a)?.let { st -> _ink.update { it + (inkKey(a) to st) } }
        return true
    }

    private suspend fun inkLoop() {
        var misses = 0
        var lastKey = ""
        while (true) {
            val a = realActive.value
            var got = false
            if (a != null && inkPollable(a)) {
                val key = inkKey(a)
                if (key != lastKey) { lastKey = key; misses = 0 }
                val st = withContext(Dispatchers.IO) { runCatching { readInk(a) }.getOrNull() }
                if (st != null) { _ink.update { it + (key to st) }; got = true; misses = 0 } else misses++
            }
            // A printer that never answers (no SNMP, a model without the remote status command) is not poked every few seconds forever: that would wake it from sleep
            // for nothing. The ink card's refresh button still tries at any time.
            delay(if (got) 20_000 else if (misses < 3) 6_000 else 300_000)
        }
    }

    private fun compute(
        st: UsbPrinterManager.State,
        hpStatus: PrinterStatus?,
        nets: List<NetworkPrinter>,
        sel: String?,
        caps: Map<String, IppPrinterCaps>,
    ): ActivePrinter? {
        if (sel != null && sel.startsWith("bt:")) {
            val p = bluetooth.find(sel.removePrefix("bt:"))
            if (p != null) {
                val model = EscprCatalog.find(null, p.name)
                val hp = if (model == null) HpMatch.findBluetooth(p.name) else null
                if (hp != null) return ActivePrinter(sel, hp.name, Brand.HP, Transport.BLUETOOTH, bluetooth.enabled, hp.profile, null, family = hp.techClass, bluetooth = p, hpRaw = true)
                val gpB = if (model == null) com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog.find(productName = p.name) else null
                if (gpB != null) return ActivePrinter(sel, gpB.name, gpB.brand, Transport.BLUETOOTH, bluetooth.enabled,
                    escprProfiles.getOrPut("gp:" + gpB.driver) { com.mmetem55.prytinq.driver.gutenprint.GutenprintProfiles.profileFor(gpB) }, null, bluetooth = p, gp = gpB)
                val prof = model?.let { escprProfiles.getOrPut(it.mdl) { EscprProfiles.profileFor(it) } } ?: EscposProfiles.profile
                return ActivePrinter(sel, model?.ppdName ?: p.name, if (model != null) Brand.EPSON else p.brand, Transport.BLUETOOTH, bluetooth.enabled, prof, null, escpr = model, bluetooth = p)
            }
        }
        if (sel != null && (sel.startsWith("net:") || sel.startsWith("raw:"))) {
            val n = nets.firstOrNull { it.id == sel }
            if (n != null && n.raw) {
                val model = EscprCatalog.find(null, n.makeModel.ifBlank { n.name })
                val hp = if (model == null) HpMatch.find(n.makeModel.ifBlank { n.name }) else null
                if (hp != null) return ActivePrinter(n.id, hp.name, Brand.HP, Transport.WIFI, true, hp.profile, null, family = hp.techClass, network = n, hpRaw = true)
                val gpN = if (model == null) com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog.find(makeAndModel = n.makeModel.ifBlank { n.name }) else null
                if (gpN != null) return ActivePrinter(n.id, gpN.name, gpN.brand, Transport.WIFI, true,
                    escprProfiles.getOrPut("gp:" + gpN.driver) { com.mmetem55.prytinq.driver.gutenprint.GutenprintProfiles.profileFor(gpN) }, null, network = n, gp = gpN)
                val prof = model?.let { escprProfiles.getOrPut(it.mdl) { EscprProfiles.profileFor(it) } } ?: HpCatalog.defaultProfile
                return ActivePrinter(n.id, model?.ppdName ?: n.name, Brand.EPSON, Transport.WIFI, model != null, prof, null, network = n, escpr = model)
            }
            if (n != null) {
                val c = caps[n.id]
                val brand = if (n.brand != Brand.OTHER) n.brand else Brand.fromText(c?.makeAndModel)
                return ActivePrinter(
                    id = n.id, name = c?.makeAndModel?.ifBlank { null } ?: n.name, brand = brand, transport = Transport.WIFI,
                    connected = c != null, profile = c?.let { IppProfiles.profileFor(it) } ?: HpCatalog.defaultProfile,
                    status = c?.let { IppProfiles.statusFor(it) }, network = n,
                )
            }
        }
        val usbInfo = (st as? UsbPrinterManager.State.Connected)?.info
        if (usbInfo != null) {
            val id = usbInfo.identity
            if (id.ippUsb) {
                val c = caps[USB_ID]
                return ActivePrinter(
                    USB_ID, c?.makeAndModel?.ifBlank { null } ?: id.name, id.brand, Transport.USB, true,
                    c?.let { IppProfiles.profileFor(it) } ?: id.profile, c?.let { IppProfiles.statusFor(it) }, usbIdentity = id,
                )
            }
            if (id.gutenprint || (id.escpr && EscprCatalog.find(usbInfo.deviceId, id.name) == null)) {
                val gp = com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog.find(deviceId = usbInfo.deviceId, productName = id.name)
                val prof = gp?.let { escprProfiles.getOrPut("gp:" + it.driver) { com.mmetem55.prytinq.driver.gutenprint.GutenprintProfiles.profileFor(it) } } ?: id.profile
                return ActivePrinter(USB_ID, gp?.name ?: id.name, gp?.brand ?: id.brand, Transport.USB, true, prof, null, usbIdentity = id, gp = gp)
            }
            if (id.escpr) {
                val model = EscprCatalog.find(usbInfo.deviceId, id.name)
                val prof = model?.let { escprProfiles.getOrPut(it.mdl) { EscprProfiles.profileFor(it) } } ?: id.profile
                return ActivePrinter(USB_ID, model?.ppdName ?: id.name, Brand.EPSON, Transport.USB, true, prof, null, usbIdentity = id, escprUsb = true, escpr = model)
            }
            return ActivePrinter(
                USB_ID, id.name, Brand.HP, Transport.USB, true, id.profile, hpStatus,
                family = id.family, isHpUsb = true, cleanType = id.cleanType, alignType = id.alignType, usbIdentity = id,
            )
        }
        return null
    }

    fun select(id: String?) {
        _selected.value = id
        store.selectedPrinter = id
        if (id != null && id != USB_ID && !id.startsWith("raw:") && !id.startsWith("bt:")) scope.launch(Dispatchers.IO) { runCatching { refreshCaps(id) } }
    }

    /** What a job should be sent through right now; null when no printer is usable. */
    fun currentTarget(): PrintTarget? {
        val a = active.value ?: return null
        if (a.isHpUsb) return PrintTarget.HpUsb
        a.gp?.let { gp ->
            return when {
                a.bluetooth != null -> PrintTarget.Gutenprint(gp, bt = a.bluetooth.address)
                a.network != null -> PrintTarget.Gutenprint(gp, host = a.network.host, port = a.network.port, bjnp = a.network.bjnp)
                else -> PrintTarget.Gutenprint(gp)
            }
        }
        if (a.bluetooth != null) return PrintTarget.Bluetooth(a.bluetooth.address, a.escpr, a.hpRaw)
        if (a.escprUsb) return PrintTarget.EscprUsb(a.escpr)
        if (a.network?.raw == true) return if (a.hpRaw) PrintTarget.HpNet(a.network.host, a.network.port) else PrintTarget.EscprNet(a.network.host, a.network.port, a.escpr)
        return ippTarget(a.id)
    }

    fun ippTarget(id: String): PrintTarget.Ipp? {
        if (id == USB_ID) {
            val f = usb.ippChannelFactory() ?: return null
            val path = workingPaths[id] ?: "/ipp/print"
            return PrintTarget.Ipp(id, f, "ipp://localhost$path", path, "localhost")
        }
        val n = network.find(id) ?: return null
        val path = workingPaths[id] ?: n.path
        val factory = IppChannelFactory { TcpChannel(n.host, n.port, n.tls) }
        return PrintTarget.Ipp(id, factory, "${if (n.tls) "ipps" else "ipp"}://${n.host}:${n.port}$path", path, n.host)
    }

    fun client(t: PrintTarget.Ipp) = IppClient(IppHttpClient(t.factory, t.hostHeader), t.uri, t.path)

    /** Capabilities of IPP printer [id], from cache. */
    fun capsFor(id: String): IppPrinterCaps? = _caps.value[id]

    /**
     * Fetches Get-Printer-Attributes for [id] (blocking). Tries the usual IPP resource paths if the first one is rejected, remembers the one that
     * works.
     */
    fun refreshCaps(id: String): IppPrinterCaps? {
        val base = ippTarget(id) ?: return null
        val candidates = (listOf(base.path) + listOf("/ipp/print", "/ipp/printer", "/ipp", "/")).distinct()
        var last: Throwable? = null
        for (path in candidates) {
            val uri = base.uri.substringBefore("://") + "://" + base.uri.substringAfter("://").substringBefore("/") + path
            val client = IppClient(IppHttpClient(base.factory, base.hostHeader), uri, path)
            try {
                val caps = client.getPrinterAttributes()
                workingPaths[id] = path
                _caps.update { it + (id to caps) }
                return caps
            } catch (t: Throwable) {
                last = t
                if (id == USB_ID && t is java.io.IOException && t !is com.mmetem55.prytinq.driver.ipp.IppException) break // channel-level failure
            }
        }
        _caps.update { it - id }
        if (last != null) android.util.Log.d("PrinterHub", "caps failed for $id: $last")
        return null
    }

    // ---- scanning -------------------------------------------------------------------------------------------

    /**
     * False when the active printer is known to have no scanner this app can drive (an HP model whose scanner uses a protocol other than LEDM); true when it
     * might (unknown IPP/network printers are probed on first use).
     */
    fun scanSupported(a: ActivePrinter? = active.value): Boolean {
        a ?: return true
        // LEDM (7) and eSCL (9) are ported; an HP model not in the database is probed, since it may speak either.
        if (a.network?.raw == true || a.bluetooth != null || a.gp != null) return false
        // Epson over USB: eSCL via a second IPP-USB interface, or ESC/I (B7/B8) over the vendor scan interface; probed on first use. Old HP multifunctions (SCL
        // over MLC / 1284.4) are ported too; PML-class ones are refused when probed.
        if (a.isHpUsb) return a.usbIdentity?.let { it.scanType == 7 || it.scanType == 9 || isSclUsb(it) || !it.known } ?: true
        return true
    }

    private fun scanEndpoints(a: ActivePrinter): List<ScanEndpoint> {
        val out = ArrayList<ScanEndpoint>()
        if (a.transport == Transport.USB) {
            val ledmFirst = listOf(ScanProtocol.LEDM, ScanProtocol.ESCL)
            usb.scanChannelFactory()?.let { out += ScanEndpoint("usb-scan-interface", it, "localhost", if (a.isHpUsb) ledmFirst else ledmFirst.reversed()) }
            if (!a.isHpUsb) usb.ippChannelFactory()?.let { out += ScanEndpoint("ipp-usb", it, "localhost", listOf(ScanProtocol.ESCL)) }
            if (!a.isHpUsb) usb.secondaryIppChannelFactory()?.let { out += ScanEndpoint("ipp-usb-2", it, "localhost", listOf(ScanProtocol.ESCL)) }
        } else {
            val n = a.network ?: return out
            val ports = listOf(80 to false, 443 to true, 8080 to false, n.port to n.tls).distinct()
            for ((port, tls) in ports) {
                out += ScanEndpoint("${n.host}:$port", IppChannelFactory { TcpChannel(n.host, port, tls, 3_000) }, n.host,
                    listOf(ScanProtocol.ESCL, ScanProtocol.LEDM))
            }
        }
        return out
    }

    /** Backend and capabilities of the active printer's scanner (blocking; call off the main thread). */
    fun scanner(): Pair<ScannerBackend, ScanCaps> {
        val a = active.value ?: throw ScanException(ScanException.Code.FAILED, "no printer")
        if (!scanSupported(a)) throw ScanException(ScanException.Code.UNSUPPORTED, "scanner protocol not supported")
        val key = a.id + ":" + (a.usbIdentity?.name ?: "")
        synchronized(scanners) { scanners[key] }?.let { return it }
        val found = try { ScannerLocator.locate(scanEndpoints(a)) } catch (e: ScanException) { nativeScanner(a) ?: throw e }
        synchronized(scanners) { scanners[key] = found }
        return found
    }

    /** True for the old HP multifunctions whose scanner speaks SCL over MLC or 1284.4 (models.dat scan-type 1 / 6 with a known transport). */
    private fun isSclUsb(id: PrinterIdentity) = (id.scanType == 1 || id.scanType == 6) && id.mfpMode in 3..7

    /** HP's SCL scanner: a fresh MLC / 1284.4 session over the device's multiplexed interface for every probe and scan. */
    private fun sclScanner(id: PrinterIdentity): Pair<ScannerBackend, ScanCaps>? {
        val deviceId = (usb.state.value as? UsbPrinterManager.State.Connected)?.info?.deviceId
        val model = deviceId?.let { com.mmetem55.prytinq.scan.backend.HpSclBackend.generalizeModel(it) }?.ifBlank { null }
            ?: id.name.trim().replace(Regex("[ /]+"), "_")
        val mode = id.mfpMode
        val backend = com.mmetem55.prytinq.scan.backend.HpSclBackend(model, id.scanSrc, { cancelled ->
            val hl = try { usb.hpMuxLink() } catch (e: java.io.IOException) {
                throw ScanException(ScanException.Code.BUSY, "the scanner is busy")
            } ?: throw ScanException(ScanException.Code.UNSUPPORTED, "this printer has no multiplexed scanner interface")
            com.mmetem55.prytinq.scan.backend.HpMux(hl, dot4 = mode == 3, miser = mode == 7, cancelled = cancelled)
        })
        return backend to backend.capabilities()
    }

    /** Scanners that do not speak HTTP: HP SCL, or Epson ESC/I over the vendor interface. Null when the device has no such interface. */
    private fun nativeScanner(a: ActivePrinter): Pair<ScannerBackend, ScanCaps>? {
        if (a.transport == Transport.USB && a.isHpUsb) a.usbIdentity?.takeIf { isSclUsb(it) }?.let { return sclScanner(it) }
        if (a.transport != Transport.USB || !a.escprUsb) return null
        val link = usb.epsonScanLink() ?: return null
        val backend = com.mmetem55.prytinq.scan.backend.EsciBackend(link)
        return backend to backend.capabilities()
    }

    fun forgetScanner() { synchronized(scanners) { scanners.clear() } }

    fun profileNow(): PrinterProfile = active.value?.profile ?: HpCatalog.defaultProfile

    companion object {
        const val USB_ID = "usb"
    }
}
