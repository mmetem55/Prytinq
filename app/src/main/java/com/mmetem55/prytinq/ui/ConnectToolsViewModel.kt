package com.mmetem55.prytinq.ui

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mmetem55.prytinq.HpPrintApplication
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.driver.ipp.IppChannelFactory
import com.mmetem55.prytinq.driver.ipp.IppHttpClient
import com.mmetem55.prytinq.driver.ipp.TcpChannel
import com.mmetem55.prytinq.transport.usb.UsbPrinterManager
import com.mmetem55.prytinq.transport.wifi.DiagItem
import com.mmetem55.prytinq.transport.wifi.Diagnostics
import com.mmetem55.prytinq.transport.wifi.HpWifiSetup
import com.mmetem55.prytinq.transport.wifi.WifiDirect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** State of the Wi-Fi setup tab. [stage] 0 = start, 1 = pick a network, 2 = sent. */
data class WifiSetupUi(
    val busy: Boolean = false,
    val stage: Int = 0,
    val via: String? = null,
    val networks: List<HpWifiSetup.Network> = emptyList(),
    @StringRes val error: Int? = null,
    val errorDetail: String? = null,
    /** Address the printer reported after joining; null if it could not be read (the phone must be on the same network to add it). */
    val printerIp: String? = null,
    val ssid: String? = null,
)

/** Wi-Fi Direct, "set up the printer's Wi-Fi" and "printer not found?" screens. */
class ConnectToolsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as HpPrintApplication
    private val usb: UsbPrinterManager = app.usbPrinterManager
    val direct = WifiDirect(application)

    /** The printer the app is using now; the tools adapt to its maker and connection. */
    val active = app.printerHub.active

    // ---- diagnostics ----
    private val diagnostics = Diagnostics(application, app.printerHub.network)
    private val _diag = MutableStateFlow<List<DiagItem>>(emptyList())
    val diag: StateFlow<List<DiagItem>> = _diag.asStateFlow()
    private val _diagRunning = MutableStateFlow(false)
    val diagRunning: StateFlow<Boolean> = _diagRunning.asStateFlow()

    fun runDiagnostics(target: String?) {
        if (_diagRunning.value) return
        _diag.value = emptyList()
        _diagRunning.value = true
        viewModelScope.launch {
            try { diagnostics.run(target) { item -> _diag.update { it + item } } } finally { _diagRunning.value = false }
        }
    }

    fun diagnosticsReport(): String = diagnostics.report(_diag.value)

    // ---- HP Wi-Fi setup ----
    private val _setup = MutableStateFlow(WifiSetupUi())
    val setup: StateFlow<WifiSetupUi> = _setup.asStateFlow()
    private var hp: HpWifiSetup? = null
    private var adapter: HpWifiSetup.Adapter? = null
    private var job: Job? = null

    fun usbConnected() = usb.state.value is UsbPrinterManager.State.Connected

    fun resetSetup() { job?.cancel(); hp = null; adapter = null; _setup.value = WifiSetupUi() }

    /** Looks for HP's Wi-Fi interface through USB ([host] = null) or HTTP port 80 of [host], then lists the networks the printer sees. */
    fun startSetup(host: String?) {
        if (_setup.value.busy) return
        _setup.value = WifiSetupUi(busy = true, via = host ?: "USB")
        job = viewModelScope.launch {
            val result = withContext<Triple<List<HpWifiSetup.Network>?, HpWifiSetup.Adapter?, Int?>>(Dispatchers.IO) {
                val candidates: List<Pair<IppChannelFactory, String>> =
                    if (host != null) listOf(IppChannelFactory { TcpChannel(host, 80, false, 4_000) } to host)
                    else listOfNotNull(usb.scanChannelFactory(), usb.ippChannelFactory(), usb.secondaryIppChannelFactory()).map { it to "localhost" }
                if (candidates.isEmpty()) return@withContext Triple(null, null, R.string.tools_setup_no_link)
                for ((factory, hostHeader) in candidates) {
                    val s = HpWifiSetup(IppHttpClient(factory, hostHeader), hostHeader)
                    val a = runCatching { s.detect() }.getOrNull() ?: continue
                    runCatching { s.powerOn(a) }
                    val nets = runCatching { s.scan(a) }
                    return@withContext if (nets.isSuccess) { hp = s; adapter = a; Triple(nets.getOrThrow(), a, null) }
                    else Triple(null, null, R.string.tools_setup_scan_failed)
                }
                Triple(null, null, R.string.tools_setup_unsupported)
            }
            val (nets, _, err) = result
            _setup.value = if (nets != null) WifiSetupUi(stage = 1, via = _setup.value.via, networks = nets) else WifiSetupUi(error = err, via = _setup.value.via)
        }
    }

    /** Sends the network to the printer, then (over USB only; the setup access point disappears) waits for the address it got. */
    fun sendNetwork(net: HpWifiSetup.Network, passphrase: String) {
        val s = hp ?: return
        val a = adapter ?: return
        if (_setup.value.busy) return
        val viaUsb = _setup.value.via == "USB"
        _setup.update { it.copy(busy = true, error = null, errorDetail = null) }
        job = viewModelScope.launch {
            val err = withContext(Dispatchers.IO) {
                runCatching { s.associate(a, net, passphrase) }.exceptionOrNull()
            }
            if (err != null) {
                val res = if (err is HpWifiSetup.SetupException && err.code == HpWifiSetup.SetupException.Code.UNSUPPORTED_SECURITY) R.string.tools_setup_security else R.string.tools_setup_refused
                _setup.update { it.copy(busy = false, error = res, errorDetail = err.message) }
                return@launch
            }
            var ip: String? = null
            if (viaUsb) {
                repeat(12) {
                    if (ip == null) { delay(5_000); ip = withContext(Dispatchers.IO) { runCatching { s.ipv4(a) }.getOrNull() } }
                }
            }
            _setup.update { it.copy(busy = false, stage = 2, printerIp = ip, ssid = net.ssid) }
        }
    }

    override fun onCleared() {
        direct.stop()
        super.onCleared()
    }
}
