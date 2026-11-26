package com.mmetem55.prytinq.transport.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import com.mmetem55.prytinq.driver.ipp.IppChannel
import com.mmetem55.prytinq.driver.ipp.IppChannelFactory
import com.mmetem55.prytinq.driver.hp.HpStatusParser
import com.mmetem55.prytinq.driver.hp.HpCatalog
import com.mmetem55.prytinq.driver.hp.PrinterStatus
import com.mmetem55.prytinq.driver.hp.PrinterIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.File
import java.io.FileInputStream

/**
 * Talks to a supported HP inkjet directly through Android's public USB-host API, entirely in user space (no root, no kernel `usblp`, no /dev
 * nodes).
 */
class UsbPrinterManager(private val context: Context) : Closeable {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.mmetem55.prytinq.USB_PERMISSION"
        private const val USB_CLASS_PRINTER = UsbConstants.USB_CLASS_PRINTER // 0x07
        private const val CHUNK = 16 * 1024
        private const val CHUNK_TIMEOUT_MS = 4_000
        /** A real printer may NAK for a long time while feeding/cleaning; give up only after this much silence. */
        private const val STALL_LIMIT_MS = 120_000L

        fun isSupportedPrinter(device: UsbDevice): Boolean = HpCatalog.isSupported(device)

        /**
         * Bytes to hand to one bulk-OUT call: exactly one packet. A timed-out multi-packet transfer may already have delivered some packets while the call
         * reports only "timeout" (usbfs loses the partial count), so retrying it would send those bytes twice and shift the printer's data stream by that
         * much (the symptom: the first pages are fine, then garbage, and the app still reports success). One packet is either delivered whole or not at
         * all, so a retry after a timeout is always safe.
         */
        fun unitFor(ep: UsbEndpoint, remaining: Int): Int = minOf(remaining, ep.maxPacketSize.coerceAtLeast(64))
    }

    sealed interface State {
        data object Idle : State
        data class AwaitingPermission(val device: UsbDevice) : State
        data class PermissionDenied(val device: UsbDevice) : State
        data class Connected(val info: ConnectedPrinter) : State
        data class Error(val message: String) : State
    }

    data class ConnectedPrinter(
        val device: UsbDevice,
        val usbInterface: UsbInterface,
        val endpointOut: UsbEndpoint,
        val endpointIn: UsbEndpoint?,
        val identity: PrinterIdentity,
        /** IEEE-1284 device id string (MFG:..;MDL:..;), when the printer answered. */
        val deviceId: String?,
    )

    /** Decoded GET_PORT_STATUS byte. */
    data class PortStatus(val paperEmpty: Boolean, val selected: Boolean, val noError: Boolean) {
        val ready get() = !paperEmpty && selected && noError
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _status = MutableStateFlow<PrinterStatus?>(null)
    /** Ink levels and printer condition decoded from the device id's `S:` field (HPLIP status type 2). */
    val status: StateFlow<PrinterStatus?> = _status.asStateFlow()

    private val _attached = MutableStateFlow(findPrinter() != null)
    /** True while a supported printer is plugged in (even if not yet connected/permitted). */
    val attached: StateFlow<Boolean> = _attached.asStateFlow()

    @Volatile private var connection: UsbDeviceConnection? = null
    private var claimedInterface: UsbInterface? = null
    private val ioLock = Any()

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val device = intent.getUsbDeviceCompat() ?: return
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                openAndClaim(device)
            } else {
                _state.value = State.PermissionDenied(device)
            }
        }
    }

    private val attachDetachReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val device = intent.getUsbDeviceCompat() ?: return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (isSupportedPrinter(device)) {
                        _attached.value = true
                        // Android shows its own "allow access?" dialog for the attached device (our activity matches the attach filter). Never add a second prompt on top of it:
                        // connect only if access is already granted; MainActivity connects once the dialog was answered.
                        if (_state.value !is State.Connected && usbManager.hasPermission(device)) connect()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device.deviceId == currentDeviceId()) disconnect()
                    _attached.value = findPrinter() != null
                }
            }
        }
    }

    private var receiversRegistered = false

    fun registerReceivers() {
        if (receiversRegistered) return
        val permFilter = IntentFilter(ACTION_USB_PERMISSION)
        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(permissionReceiver, permFilter, Context.RECEIVER_NOT_EXPORTED)
            context.registerReceiver(attachDetachReceiver, usbFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(permissionReceiver, permFilter)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(attachDetachReceiver, usbFilter)
        }
        receiversRegistered = true
    }

    fun unregisterReceivers() {
        if (!receiversRegistered) return
        runCatching { context.unregisterReceiver(permissionReceiver) }
        runCatching { context.unregisterReceiver(attachDetachReceiver) }
        receiversRegistered = false
    }

    /** Scans already-attached USB devices for a supported HP printer. */
    fun findPrinter(): UsbDevice? =
        usbManager.deviceList.values.firstOrNull { isSupportedPrinter(it) }

    /** Find + request permission + claim, in one go. Safe to call repeatedly. */
    @Synchronized
    fun connect() {
        if (_state.value is State.Connected) return
        val device = findPrinter()
        _attached.value = device != null
        if (device == null) {
            _state.value = State.Error("no_device")
            return
        }
        if (usbManager.hasPermission(device)) {
            openAndClaim(device)   // also covers permission granted by the system's attach dialog
            return
        }
        // A permission dialog for this device is already on screen: never stack a second one.
        if ((_state.value as? State.AwaitingPermission)?.device?.deviceId == device.deviceId) return
        requestPermission(device)
    }

    /**
     * Blocks the calling (background) thread until the printer is connected, asking for permission if needed. Returns false on timeout, denial or
     * absence.
     */
    fun awaitConnected(timeoutMs: Long, cancelled: () -> Boolean = { false }): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var lastTry = 0L
        while (SystemClock.elapsedRealtime() < deadline && !cancelled()) {
            when (val s = _state.value) {
                is State.Connected -> return true
                is State.PermissionDenied -> return false
                is State.Error -> {
                    // "no printer yet" is worth waiting for (user is plugging it in); real failures are not.
                    if (s.message != "no_device") return false
                }
                else -> {}
            }
            val now = SystemClock.elapsedRealtime()
            if (_state.value !is State.AwaitingPermission && now - lastTry > 1_000) { lastTry = now; connect() }
            Thread.sleep(150)
        }
        if (_state.value is State.AwaitingPermission) _state.value = State.Idle
        return _state.value is State.Connected
    }

    private fun requestPermission(device: UsbDevice) {
        _state.value = State.AwaitingPermission(device)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags
        )
        usbManager.requestPermission(device, pi)
    }

    @Synchronized
    private fun openAndClaim(device: UsbDevice) {
        if (_state.value is State.Connected) return
        val printerInterface = findPrinterInterface(device)
        if (printerInterface == null) {
            _state.value = State.Error("no_printer_interface")
            return
        }
        val conn = usbManager.openDevice(device)
        if (conn == null) {
            _state.value = State.Error("open_failed")
            return
        }
        // force=true detaches a kernel `usblp` driver if one is bound; part of the public API, no root.
        if (!conn.claimInterface(printerInterface, true)) {
            conn.close()
            _state.value = State.Error("claim_failed")
            return
        }
        if (printerInterface.alternateSetting != 0) conn.setInterface(printerInterface)

        val endpoints = (0 until printerInterface.endpointCount).map { printerInterface.getEndpoint(it) }
        val out = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        val inp = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_IN && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        if (out == null) {
            conn.releaseInterface(printerInterface)
            conn.close()
            _state.value = State.Error("no_bulk_out_endpoint")
            return
        }

        val id = readDeviceId(conn, printerInterface)
        connection = conn
        claimedInterface = printerInterface
        _status.value = HpStatusParser.fromDeviceId(id)
        _state.value = State.Connected(
            ConnectedPrinter(device, printerInterface, out, inp, HpCatalog.identify(device), id)
        )
    }

    /** Prefers the bidirectional printer protocol (2), then unidirectional (1); never 1284.4 (3) unless nothing else. */
    private fun findPrinterInterface(device: UsbDevice): UsbInterface? =
        if (HpCatalog.identify(device).ippUsb) findIppInterface(device) else findPrinterInterfaceClassic(device)

    /** The IPP-over-USB interface that has both bulk endpoints (a printer may expose several; any one works). */
    private fun findIppInterface(device: UsbDevice): UsbInterface? =
        (0 until device.interfaceCount).map { device.getInterface(it) }.firstOrNull { i ->
            i.interfaceClass == USB_CLASS_PRINTER && i.interfaceSubclass == 1 && i.interfaceProtocol == 4 &&
                (0 until i.endpointCount).map { i.getEndpoint(it) }.let { eps ->
                    eps.any { it.direction == UsbConstants.USB_DIR_OUT && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK } &&
                        eps.any { it.direction == UsbConstants.USB_DIR_IN && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
                }
        }

    private fun findPrinterInterfaceClassic(device: UsbDevice): UsbInterface? =
        (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .filter { it.interfaceClass == USB_CLASS_PRINTER }
            .sortedBy {
                when (it.interfaceProtocol) { 2 -> 0; 1 -> 1; else -> 2 } * 10 + it.alternateSetting
            }
            .firstOrNull()

    private fun readDeviceId(conn: UsbDeviceConnection, iface: UsbInterface, timeoutMs: Int = 2_000): String? = runCatching {
        val buf = ByteArray(1024)
        // GET_DEVICE_ID: IN | class | interface, bRequest 0, wValue = config index, wIndex = iface<<8 | alt
        val n = conn.controlTransfer(0xA1, 0, 0, (iface.id shl 8) or iface.alternateSetting, buf, buf.size, timeoutMs)
        if (n < 3) return@runCatching null
        val declared = ((buf[0].toInt() and 0xFF) shl 8) or (buf[1].toInt() and 0xFF)
        val len = (if (declared in 3..n) declared else n) - 2
        String(buf, 2, len.coerceAtLeast(0), Charsets.ISO_8859_1).trim().ifEmpty { null }
    }.getOrNull()

    /**
     * Channel factory for IPP-over-USB (printers that expose a protocol-4 interface). Each channel is one HTTP connection: the interface alt-setting is
     * re-selected first, which resets the printer's connection state.
     */
    fun ippChannelFactory(): IppChannelFactory? {
        val c = (state.value as? State.Connected)?.info ?: return null
        if (!c.identity.ippUsb || c.endpointIn == null) return null
        val iface = claimedInterface
        return IppChannelFactory { UsbBulkChannel(c.endpointOut, c.endpointIn, iface, ippLock) }
    }

    /**
     * One HTTP connection over a pair of bulk endpoints (IPP-over-USB, or HP's vendor scan interface). The interface's alt-setting is re-selected first,
     * which resets the device's connection state; [gate] serialises users.
     */
    private open inner class UsbBulkChannel(
        private val out: UsbEndpoint,
        private val inp: UsbEndpoint,
        private val iface: UsbInterface?,
        private val gate: java.util.concurrent.locks.ReentrantLock,
    ) : IppChannel {
        init {
            gate.lock()
            try {
                val conn = connection ?: throw java.io.IOException("not_connected")
                val i = iface ?: throw java.io.IOException("not_connected")
                runCatching { conn.setInterface(i) }
            } catch (t: Throwable) { gate.unlock(); throw t }
        }
        override fun write(buf: ByteArray, off: Int, len: Int) {
            val conn = connection ?: throw java.io.IOException("not_connected")
            var pos = off
            var lastProgress = SystemClock.elapsedRealtime()
            while (pos < off + len) {
                val n = conn.bulkTransfer(out, buf, pos, unitFor(out, off + len - pos), CHUNK_TIMEOUT_MS)
                if (n > 0) { pos += n; lastProgress = SystemClock.elapsedRealtime() }
                else if (SystemClock.elapsedRealtime() - lastProgress > STALL_LIMIT_MS) throw java.io.IOException("printer_not_responding")
                else if (state.value !is State.Connected) throw java.io.IOException("not_connected")
            }
        }
        override fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
            val conn = connection ?: return -1
            val tmp = ByteArray(minOf(len, 16 * 1024))
            val n = conn.bulkTransfer(inp, tmp, tmp.size, timeoutMs)
            if (n > 0) { System.arraycopy(tmp, 0, buf, off, n); return n }
            return if (state.value !is State.Connected) -1 else 0   // -1 from bulkTransfer = timeout/error: keep waiting
        }
        override fun close() { gate.unlock() }
    }

    private var scanInterface: UsbInterface? = null
    private val scanLock = java.util.concurrent.locks.ReentrantLock()

    /** HP's vendor scan interface (class 0xFF, subclass 0xCC, protocol 0), when the connected device has one. */
    private fun findScanInterface(device: UsbDevice): UsbInterface? =
        (0 until device.interfaceCount).map { device.getInterface(it) }.firstOrNull { i ->
            i.interfaceClass == 0xFF && i.interfaceSubclass == 0xCC && i.interfaceProtocol == 0 &&
                (0 until i.endpointCount).map { i.getEndpoint(it) }.let { eps ->
                    eps.any { it.direction == UsbConstants.USB_DIR_OUT && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK } &&
                        eps.any { it.direction == UsbConstants.USB_DIR_IN && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
                }
        }

    /** Channel factory for the scanner interface (HTTP over bulk endpoints); claims the interface on first use. */
    @Synchronized
    fun scanChannelFactory(): IppChannelFactory? {
        val c = (state.value as? State.Connected)?.info ?: return null
        val conn = connection ?: return null
        val iface = scanInterface ?: findScanInterface(c.device)?.also { found ->
            if (!conn.claimInterface(found, true)) return null
            scanInterface = found
        } ?: return null
        val eps = (0 until iface.endpointCount).map { iface.getEndpoint(it) }
        val out = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK } ?: return null
        val inp = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_IN && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK } ?: return null
        return IppChannelFactory { UsbBulkChannel(out, inp, iface, scanLock) }
    }

    private val ippLock = java.util.concurrent.locks.ReentrantLock()

    // ---- extra scanner interfaces (Epson ESC/I vendor interface, second IPP-USB interface) -----------------------

    private val extraInterfaces = ArrayList<UsbInterface>()
    private var vendorScanLink: BulkLinkImpl? = null
    private var secondaryIpp: UsbInterface? = null
    private val secondaryIppLock = java.util.concurrent.locks.ReentrantLock()

    private fun bulkPair(i: UsbInterface): Pair<UsbEndpoint, UsbEndpoint>? {
        val eps = (0 until i.endpointCount).map { i.getEndpoint(it) }
        val out = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK } ?: return null
        val inp = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_IN && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK } ?: return null
        return out to inp
    }

    /**
     * A plain byte pipe to the scanner half of an Epson multifunction (vendor-specific interface, class 0xFF with subclass/protocol 0xFF), for the ESC/I
     * protocol. Claimed on first use next to the printer interface.
     */
    @Synchronized
    fun epsonScanLink(): com.mmetem55.prytinq.scan.backend.BulkLink? {
        vendorScanLink?.let { return it }
        val c = (state.value as? State.Connected)?.info ?: return null
        val conn = connection ?: return null
        val found = (0 until c.device.interfaceCount).map { c.device.getInterface(it) }
            .firstOrNull { it.interfaceClass == 0xFF && it.interfaceSubclass == 0xFF && it.interfaceProtocol == 0xFF && bulkPair(it) != null }
            ?: return null
        if (!conn.claimInterface(found, true)) return null
        extraInterfaces += found
        val (out, inp) = bulkPair(found)!!
        return BulkLinkImpl(out, inp).also { vendorScanLink = it }
    }

    /** Raw bulk pipe with no protocol of its own; reads and writes are serialised by [lock]. */
    private inner class BulkLinkImpl(private val out: UsbEndpoint, private val inp: UsbEndpoint) : com.mmetem55.prytinq.scan.backend.BulkLink {
        private val lock = Any()
        override fun write(buf: ByteArray, off: Int, len: Int) {
            synchronized(lock) {
                val conn = connection ?: throw java.io.IOException("not_connected")
                var pos = off
                var lastProgress = SystemClock.elapsedRealtime()
                while (pos < off + len) {
                    val n = conn.bulkTransfer(out, buf, pos, unitFor(out, off + len - pos), CHUNK_TIMEOUT_MS)
                    if (n > 0) { pos += n; lastProgress = SystemClock.elapsedRealtime() }
                    else if (SystemClock.elapsedRealtime() - lastProgress > 20_000L) throw java.io.IOException("scanner_not_responding")
                    else if (state.value !is State.Connected) throw java.io.IOException("not_connected")
                }
            }
        }
        override fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
            synchronized(lock) {
                val conn = connection ?: return -1
                val tmp = ByteArray(minOf(len, 64 * 1024))
                val n = conn.bulkTransfer(inp, tmp, tmp.size, timeoutMs)
                if (n > 0) { System.arraycopy(tmp, 0, buf, off, n); return n }
                return if (state.value !is State.Connected) -1 else 0
            }
        }
        override fun close() { /* the interface stays claimed for the life of the connection */ }
    }

    // ---- HP multiplexed scanner transport (MLC / IEEE 1284.4) for old multifunctions ---------------------------------------

    private val muxSlot = java.util.concurrent.Semaphore(1)
    /** True while the printer interface itself is switched into 1284.4 mode for a scan: nothing else may use it. */
    @Volatile private var muxOnPrinterInterface = false

    /**
     * The pipe for HPLIP's MLC / 1284.4 scanner channel, in hpmud's order: the 7/1/3 interface, else ff/ff/ff, else ff/d4/0, else the bidirectional printer
     * interface (7/1/2) after the vendor "ECP channel 77" request.
     */
    fun hpMuxLink(): com.mmetem55.prytinq.scan.backend.HpMuxLink? {
        val c = (state.value as? State.Connected)?.info ?: return null
        val conn = connection ?: return null
        if (!muxSlot.tryAcquire(30, java.util.concurrent.TimeUnit.SECONDS)) throw java.io.IOException("scanner_busy")
        var handedOut = false
        try {
            val all = (0 until c.device.interfaceCount).map { c.device.getInterface(it) }
            fun find(cls: Int, sub: Int, proto: Int) =
                all.firstOrNull { it.interfaceClass == cls && it.interfaceSubclass == sub && it.interfaceProtocol == proto && bulkPair(it) != null }
            for (cand in listOfNotNull(find(0x07, 0x01, 0x03), find(0xFF, 0xFF, 0xFF), find(0xFF, 0xD4, 0x00))) {
                val (out, inp) = bulkPair(cand) ?: continue
                val usable = cand.id == claimedInterface?.id || synchronized(this) {
                    extraInterfaces.any { it.id == cand.id } ||
                        conn.claimInterface(cand, true).also { claimed -> if (claimed) extraInterfaces += cand }
                }
                if (!usable) continue
                handedOut = true
                return HpMuxLinkImpl(BulkLinkImpl(out, inp), needsEcp = false, interfaceId = cand.id)
            }
            val p = claimedInterface
            val inp = c.endpointIn
            if (p != null && inp != null && p.interfaceClass == 0x07 && p.interfaceSubclass == 0x01 && p.interfaceProtocol == 0x02) {
                handedOut = true
                muxOnPrinterInterface = true
                return HpMuxLinkImpl(BulkLinkImpl(c.endpointOut, inp), needsEcp = true, interfaceId = p.id)
            }
            return null
        } finally {
            if (!handedOut) muxSlot.release()
        }
    }

    private inner class HpMuxLinkImpl(
        override val link: com.mmetem55.prytinq.scan.backend.BulkLink,
        override val needsEcp: Boolean,
        private val interfaceId: Int,
    ) : com.mmetem55.prytinq.scan.backend.HpMuxLink {
        private var released = false

        /** HPLIP write_ecp_channel(): IN | vendor | interface request 0 (GET_STATUS) with wValue = the channel. */
        override fun ecp(value: Int): Boolean {
            val conn = connection ?: return false
            val b = ByteArray(1)
            return synchronized(ioLock) { conn.controlTransfer(0xC1, 0, value, interfaceId, b, 1, 2_000) } == 1
        }

        override fun close() {
            if (released) return
            released = true
            muxOnPrinterInterface = false
            muxSlot.release()
        }
    }

    /**
     * eSCL scanning for a printer that is driven over its classic printer interface but also offers an IPP-USB interface (class 7, protocol 4): that second
     * interface is claimed and spoken to with HTTP. Null if there is none.
     */
    @Synchronized
    fun secondaryIppChannelFactory(): IppChannelFactory? {
        val c = (state.value as? State.Connected)?.info ?: return null
        val conn = connection ?: return null
        if (c.identity.ippUsb) return null   // the claimed interface already is the IPP-USB one: use ippChannelFactory()
        val iface = secondaryIpp ?: findIppInterface(c.device)?.also { found ->
            if (!conn.claimInterface(found, true)) return null
            extraInterfaces += found
            secondaryIpp = found
        } ?: return null
        val (out, inp) = bulkPair(iface) ?: return null
        return IppChannelFactory { UsbBulkChannel(out, inp, iface, secondaryIppLock) }
    }

    /** Re-reads the device id and publishes the decoded status. Safe to call while idle; returns null if unavailable. */
    fun refreshStatus(): PrinterStatus? {
        val conn = connection ?: return null
        val iface = claimedInterface ?: return null
        if (muxOnPrinterInterface) return _status.value   // the interface is in 1284.4 mode for a scan
        // One read at a time: taps and the periodic poll must never pile up behind the USB lock (that froze the app).
        if (!statusBusy.compareAndSet(false, true)) return _status.value
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastStatusAt < 800) return _status.value
            lastStatusAt = now
            val id = synchronized(ioLock) { readDeviceId(conn, iface, 800) } ?: return _status.value
            return HpStatusParser.fromDeviceId(id).also { _status.value = it }
        } finally { statusBusy.set(false) }
    }
    private val statusBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lastStatusAt = 0L

    /** Reads the printer-class port status byte (paper empty / selected / error), or null if unsupported. */
    fun readPortStatus(): PortStatus? {
        val conn = connection ?: return null
        val iface = claimedInterface ?: return null
        if (muxOnPrinterInterface) return null
        return runCatching {
            val b = ByteArray(1)
            // GET_PORT_STATUS: bRequest 1. Bits: 5 = paper empty, 4 = selected, 3 = not-error.
            val n = synchronized(ioLock) { conn.controlTransfer(0xA1, 1, 0, iface.id, b, 1, 1_000) }
            if (n < 1) return null
            val v = b[0].toInt()
            PortStatus(paperEmpty = v and 0x20 != 0, selected = v and 0x10 != 0, noError = v and 0x08 != 0)
        }.getOrNull()
    }

    /**
     * Streams [file] to the printer, [copies] times back to back. [onProgress] gets bytes sent / total across all copies. Throws on USB failure, detach,
     * stall timeout, or when [cancelled] turns true.
     */
    fun sendFile(
        file: File,
        copies: Int = 1,
        cancelled: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ) {
        activeWriters.incrementAndGet()
        try { sendFileImpl(file, copies, cancelled, onProgress) } finally { activeWriters.decrementAndGet() }
    }

    /** Number of job writers in [sendFile] / [write] right now; [exchange] must never slip a command into a job's byte stream. */
    private val activeWriters = java.util.concurrent.atomic.AtomicInteger(0)

    private fun sendFileImpl(
        file: File,
        copies: Int,
        cancelled: () -> Boolean,
        onProgress: (Long, Long) -> Unit,
    ) {
        val total = file.length() * copies
        var sent = 0L
        repeat(copies) {
            FileInputStream(file).use { input ->
                val buf = ByteArray(CHUNK)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    writeFully(buf, n, cancelled)
                    sent += n
                    onProgress(sent, total)
                }
            }
        }
    }

    /** Convenience for small payloads. */
    fun write(data: ByteArray, cancelled: () -> Boolean = { false }) {
        activeWriters.incrementAndGet()
        try {
            var off = 0
            while (off < data.size) {
                val n = minOf(CHUNK, data.size - off)
                writeFully(data.copyOfRange(off, off + n), n, cancelled)
                off += n
            }
        } finally { activeWriters.decrementAndGet() }
    }

    /**
     * One request / reply over the claimed printer interface's bulk endpoints (used for the Epson remote-mode status query). Returns the reply bytes once
     * [accept] says they are complete, else null.
     */
    fun exchange(request: ByteArray, timeoutMs: Int = 2_500, maxReply: Int = 4_096, accept: (ByteArray) -> Boolean): ByteArray? {
        val info = (state.value as? State.Connected)?.info ?: return null
        val inp = info.endpointIn ?: return null
        if (activeWriters.get() > 0 || muxOnPrinterInterface) return null
        return runCatching {
            synchronized(ioLock) {
                val conn = connection ?: return@synchronized null
                if (activeWriters.get() > 0) return@synchronized null
                // anything the printer left unread from earlier must not be mistaken for the answer
                val scratch = ByteArray(512)
                repeat(4) { if (conn.bulkTransfer(inp, scratch, scratch.size, 30) <= 0) return@repeat }
                if (conn.bulkTransfer(info.endpointOut, request, request.size, 1_000) < request.size) return@synchronized null
                val acc = java.io.ByteArrayOutputStream()
                val tmp = ByteArray(1_024)
                val deadline = SystemClock.elapsedRealtime() + timeoutMs
                while (SystemClock.elapsedRealtime() < deadline && acc.size() < maxReply) {
                    val n = conn.bulkTransfer(inp, tmp, tmp.size, 400)
                    if (n > 0) { acc.write(tmp, 0, n); val cur = acc.toByteArray(); if (accept(cur)) return@synchronized cur }
                }
                null
            }
        }.getOrNull()
    }

    /** Flushes a half-sent job out of the printer's parser (HPLIP's cancel pattern). Best effort, never throws. */
    fun sendAbortSequence() {
        runCatching {
            val seq = ByteArray(4087) + "\u001B%-12345X".toByteArray(Charsets.ISO_8859_1)
            var off = 0
            while (off < seq.size) {
                val n = minOf(CHUNK, seq.size - off)
                writeFully(seq.copyOfRange(off, off + n), n, { false }, stallLimitMs = 3_000)
                off += n
            }
        }
    }

    private fun writeFully(buf: ByteArray, length: Int, cancelled: () -> Boolean, stallLimitMs: Long = STALL_LIMIT_MS) {
        if (muxOnPrinterInterface) throw java.io.IOException("scanner_busy")   // a scan has the interface in 1284.4 mode
        val current = (state.value as? State.Connected)?.info ?: throw IllegalStateException("not_connected")
        var off = 0
        var lastProgress = SystemClock.elapsedRealtime()
        while (off < length) {
            if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
            val conn = connection ?: throw IllegalStateException("not_connected")
            val n = synchronized(ioLock) { conn.bulkTransfer(current.endpointOut, buf, off, unitFor(current.endpointOut, length - off), CHUNK_TIMEOUT_MS) }
            val started = SystemClock.elapsedRealtime()
            if (n > 0) {
                off += n
                lastProgress = SystemClock.elapsedRealtime()
            } else if (SystemClock.elapsedRealtime() - lastProgress > stallLimitMs) {
                throw java.io.IOException("printer_not_responding")
            } else if (state.value !is State.Connected) {
                throw IllegalStateException("not_connected")
            } else if (n < 0 && SystemClock.elapsedRealtime() - started < CHUNK_TIMEOUT_MS / 2) {
                // Failed fast = a real transfer error (e.g. halted endpoint), not a busy-printer timeout.
                synchronized(ioLock) { connection?.controlTransfer(0x02, 1, 0, current.endpointOut.address, null, 0, 500) }
                Thread.sleep(200)
            }
            // Otherwise: timeout while the printer is busy feeding/printing — just retry within the budget.
        }
    }

    fun disconnect() {
        close()
        _state.value = State.Idle
    }

    override fun close() {
        synchronized(ioLock) {
            claimedInterface?.let { iface -> runCatching { connection?.releaseInterface(iface) } }
            scanInterface?.let { iface -> runCatching { connection?.releaseInterface(iface) } }
            synchronized(this) {
                extraInterfaces.forEach { iface -> runCatching { connection?.releaseInterface(iface) } }
                extraInterfaces.clear(); vendorScanLink = null; secondaryIpp = null
            }
            runCatching { connection?.close() }
            connection = null
            claimedInterface = null
            scanInterface = null
        }
        _status.value = null
    }

    private fun currentDeviceId(): Int? = (state.value as? State.Connected)?.info?.device?.deviceId

    private fun Intent.getUsbDeviceCompat(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
}
