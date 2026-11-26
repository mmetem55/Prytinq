package com.mmetem55.prytinq.transport.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.mmetem55.prytinq.printer.Brand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.util.UUID

/** A Bluetooth printer the user paired (or picked) in Android's Bluetooth settings. */
data class BtPrinter(val address: String, val name: String, val likelyPrinter: Boolean) {
    val id: String get() = "bt:$address"
    val brand: Brand get() = Brand.fromText(name)
}

/**
 * Bluetooth Classic printers over RFCOMM / SPP (the serial profile nearly every Bluetooth printer offers): lists paired devices (printers first), and
 * sends a finished print stream to one.
 */
@SuppressLint("MissingPermission")
class BluetoothPrinters(private val context: Context) {

    private val adapter: BluetoothAdapter? = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private val picked = context.getSharedPreferences("bt_printers", Context.MODE_PRIVATE)

    private val _paired = MutableStateFlow<List<BtPrinter>>(emptyList())
    /** Paired devices that look like printers, or that the user picked by hand. */
    val printers: StateFlow<List<BtPrinter>> = _paired.asStateFlow()

    val available: Boolean get() = adapter != null
    val enabled: Boolean get() = adapter?.isEnabled == true

    fun hasPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Every paired device, for the "add Bluetooth printer" picker. */
    fun allPaired(): List<BtPrinter> {
        if (!hasPermission()) return emptyList()
        return runCatching { adapter?.bondedDevices.orEmpty().map { toPrinter(it) } }.getOrDefault(emptyList()).sortedBy { it.name.lowercase() }
    }

    fun refresh() {
        val chosen = picked.getStringSet("addresses", emptySet()).orEmpty()
        _paired.value = allPaired().filter { it.likelyPrinter || it.address in chosen }
    }

    fun pick(p: BtPrinter) {
        picked.edit().putStringSet("addresses", (picked.getStringSet("addresses", emptySet()).orEmpty() + p.address).toSet()).apply()
        refresh()
    }

    fun forget(address: String) {
        picked.edit().putStringSet("addresses", (picked.getStringSet("addresses", emptySet()).orEmpty() - address).toSet()).apply()
        refresh()
    }

    fun find(address: String): BtPrinter? = _paired.value.firstOrNull { it.address == address } ?: allPaired().firstOrNull { it.address == address }

    private fun toPrinter(d: BluetoothDevice): BtPrinter {
        val major = runCatching { d.bluetoothClass?.majorDeviceClass }.getOrNull()
        val imaging = major == BluetoothClass.Device.Major.IMAGING
        val name = runCatching { d.name }.getOrNull() ?: d.address
        val byName = Regex("print|epson|canon|brother|hp |pos|tm-|rpp|mtp|mpt|pt-|zebra|sunmi|bixolon|star", RegexOption.IGNORE_CASE).containsMatchIn(name)
        return BtPrinter(d.address, name, imaging || byName)
    }

    /** Sends [file] [copies] times over one RFCOMM connection. Blocking. */
    fun send(address: String, file: File, copies: Int, cancelled: () -> Boolean, progress: (Long, Long) -> Unit, escpos: Boolean = false) {
        val ad = adapter ?: throw IOException("bluetooth_unavailable")
        if (!ad.isEnabled) throw IOException("bluetooth_off")
        if (!hasPermission()) throw IOException("bluetooth_permission")
        val device = ad.getRemoteDevice(address)
        runCatching { ad.cancelDiscovery() }
        val socket = open(device)
        val total = file.length() * copies
        var sent = 0L
        // Status checks are only for ESC/POS streams (Epson ESC/P-R and HP PCL printers get no extra bytes), only between copies, never inside the raster data,
        // and a printer that does not answer (UNSUPPORTED) never blocks the job.
        var statusSupported = escpos
        fun check(beforeData: Boolean) {
            if (!statusSupported) return
            val st = queryStatus(socket)
            BtStatusBoard.set(address, st)
            if (st.state == BtState.UNSUPPORTED) { statusSupported = false; return }
            if (st.blocksPrinting && (beforeData || st.state != BtState.OFFLINE)) throw IOException(st.errorCode ?: "bt_printer_error")
        }
        try {
            check(true)
            val out = socket.outputStream
            val buf = ByteArray(2048)
            repeat(copies) { copyIndex ->
                if (copyIndex > 0) check(false)
                file.inputStream().use { inp ->
                    while (true) {
                        if (cancelled()) throw com.mmetem55.prytinq.print.render.JobCancelledException()
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); sent += n; progress(sent, total)
                    }
                }
            }
            out.flush()
            Thread.sleep(600) // let the printer drain its buffer before the link drops
            check(false)      // paper ran out or the cover opened while printing
        } finally { runCatching { socket.close() } }
    }

    /**
     * Asks the printer for its ESC/POS status. Blocking (about 1 s at most plus the connect time); call from a worker thread. Updates [BtStatusBoard]. Never
     * throws: no answer is UNSUPPORTED, no connection is UNREACHABLE.
     */
    fun probe(address: String): BtStatus {
        val st = runCatching {
            val ad = adapter ?: return@runCatching BtStatus(BtState.UNREACHABLE, System.currentTimeMillis())
            if (!ad.isEnabled || !hasPermission()) return@runCatching BtStatus(BtState.UNREACHABLE, System.currentTimeMillis())
            runCatching { ad.cancelDiscovery() }
            val socket = open(ad.getRemoteDevice(address))
            try { queryStatus(socket) } finally { runCatching { socket.close() } }
        }.getOrElse { BtStatus(BtState.UNREACHABLE, System.currentTimeMillis()) }
        BtStatusBoard.set(address, st)
        return st
    }

    /** Sends `DLE EOT 1..4` and waits up to 900 ms for four status bytes; a short or odd answer means "not supported". */
    private fun queryStatus(socket: BluetoothSocket): BtStatus {
        val now = System.currentTimeMillis()
        return runCatching {
            val inp = socket.inputStream
            // Drop anything the printer sent on its own before asking.
            while (inp.available() > 0) inp.read()
            socket.outputStream.write(EscposStatus.REQUEST); socket.outputStream.flush()
            val got = java.io.ByteArrayOutputStream()
            val deadline = System.currentTimeMillis() + 900
            while (got.size() < 4 && System.currentTimeMillis() < deadline) {
                if (inp.available() > 0) got.write(inp.read()) else Thread.sleep(25)
            }
            EscposStatus.parse(got.toByteArray(), now)
        }.getOrElse { BtStatus(BtState.UNSUPPORTED, now) }
    }

    private fun open(device: BluetoothDevice): BluetoothSocket {
        val attempts = listOf<() -> BluetoothSocket>(
            { device.createRfcommSocketToServiceRecord(SPP) },
            { device.createInsecureRfcommSocketToServiceRecord(SPP) },
            // Some printers only answer on channel 1 without advertising the serial profile.
            { device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType).invoke(device, 1) as BluetoothSocket },
        )
        var last: Throwable? = null
        for (make in attempts) {
            val s = runCatching(make).getOrElse { last = it; null } ?: continue
            try { s.connect(); return s } catch (t: Throwable) { last = t; runCatching { s.close() } }
        }
        throw IOException("bluetooth_connect_failed: ${last?.message}")
    }

    companion object { val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB") }
}
