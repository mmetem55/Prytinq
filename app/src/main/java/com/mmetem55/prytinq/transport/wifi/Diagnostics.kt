package com.mmetem55.prytinq.transport.wifi

import android.content.Context
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.StringRes
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog
import com.mmetem55.prytinq.transport.net.Bjnp
import com.mmetem55.prytinq.transport.net.Snmp
import com.mmetem55.prytinq.driver.epson.EscprCatalog
import com.mmetem55.prytinq.driver.hp.HpMatch
import com.mmetem55.prytinq.transport.net.NetworkPrinters
import com.mmetem55.prytinq.driver.hp.HpCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

enum class DiagLevel { OK, WARN, FAIL, INFO }

/** One line of the "printer not found?" checklist: what was checked, what came out, and what to do about it. */
data class DiagItem(val level: DiagLevel, @StringRes val title: Int, val detail: String, @StringRes val fix: Int? = null)

/**
 * Step-by-step "why can't I see my printer" check: phone network, mDNS discovery, then (for an address) subnet, ports, Canon BJNP, SNMP, IPP, catalog
 * match; and the USB devices Android reports. Every step reports what it saw; nothing is changed.
 */
class Diagnostics(private val ctx: Context, private val net: NetworkPrinters) {

    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private fun s(id: Int, vararg a: Any) = ctx.getString(id, *a)

    suspend fun run(target: String?, onItem: (DiagItem) -> Unit) = withContext(Dispatchers.IO) {
        // 1. Phone network
        var phoneIp: Inet4Address? = null
        var prefix = 24
        val n = cm.activeNetwork
        val caps = n?.let { cm.getNetworkCapabilities(it) }
        val lp = n?.let { cm.getLinkProperties(it) }
        lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.let { phoneIp = it.address as Inet4Address; prefix = it.prefixLength }
        when {
            n == null || caps == null -> onItem(DiagItem(DiagLevel.FAIL, R.string.tools_t_network, s(R.string.tools_d_net_none), R.string.tools_f_wifi_on))
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                onItem(DiagItem(DiagLevel.FAIL, R.string.tools_t_network, s(R.string.tools_d_net_cell), R.string.tools_f_wifi_on))
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ->
                onItem(DiagItem(DiagLevel.WARN, R.string.tools_t_network, s(R.string.tools_d_net_vpn, phoneIp?.hostAddress ?: "?"), R.string.tools_f_vpn))
            else -> onItem(DiagItem(DiagLevel.OK, R.string.tools_t_network, s(R.string.tools_d_net_ok, "${phoneIp?.hostAddress ?: "?"}/$prefix")))
        }

        // 2. mDNS discovery
        net.startDiscovery(10_000)
        delay(6_000)
        val found = net.printers.value
        if (found.isEmpty()) onItem(DiagItem(DiagLevel.WARN, R.string.tools_t_discovery, s(R.string.tools_d_disc_0), R.string.tools_f_mdns))
        else onItem(DiagItem(DiagLevel.OK, R.string.tools_t_discovery, s(R.string.tools_d_disc_n, found.size, found.joinToString { "${it.name} (${it.host})" })))

        // 3. One printer address
        val host = target?.trim()?.substringBefore(':')?.takeIf { it.isNotBlank() } ?: found.firstOrNull()?.host
        if (host == null) {
            onItem(DiagItem(DiagLevel.INFO, R.string.tools_t_target, s(R.string.tools_d_target_none)))
        } else {
            onItem(DiagItem(DiagLevel.INFO, R.string.tools_t_target, s(R.string.tools_d_target, host)))
            val ip = runCatching { InetAddress.getByName(host) }.getOrNull()
            val pip = phoneIp
            if (ip is Inet4Address && pip != null) {
                if (sameSubnet(pip, ip, prefix)) onItem(DiagItem(DiagLevel.OK, R.string.tools_t_subnet, s(R.string.tools_d_subnet_same, "${pip.hostAddress}/$prefix", host)))
                else onItem(DiagItem(DiagLevel.WARN, R.string.tools_t_subnet, s(R.string.tools_d_subnet_diff, "${pip.hostAddress}/$prefix", host), R.string.tools_f_subnet))
            }
            val open = listOf(631, 9100, 515, 80, 443).filter { p ->
                runCatching { Socket().use { it.connect(InetSocketAddress(host, p), 1_500) } }.isSuccess
            }
            if (open.isEmpty()) onItem(DiagItem(DiagLevel.FAIL, R.string.tools_t_ports, s(R.string.tools_d_ports_none), R.string.tools_f_ports))
            else onItem(DiagItem(DiagLevel.OK, R.string.tools_t_ports, s(R.string.tools_d_ports_open, open.joinToString())))

            val bjnp = Bjnp.getId(host)
            onItem(if (bjnp != null) DiagItem(DiagLevel.OK, R.string.tools_t_bjnp, s(R.string.tools_d_bjnp_ok, bjnp.take(120)))
            else DiagItem(DiagLevel.INFO, R.string.tools_t_bjnp, s(R.string.tools_d_bjnp_no)))

            val snmp = Snmp.getString(host, Snmp.OID_DEVICE_DESCR) ?: Snmp.getString(host, Snmp.OID_SYS_DESCR)
            onItem(if (snmp != null) DiagItem(DiagLevel.OK, R.string.tools_t_snmp, s(R.string.tools_d_snmp_ok, snmp))
            else DiagItem(DiagLevel.INFO, R.string.tools_t_snmp, s(R.string.tools_d_snmp_no)))

            val ipp = runCatching { net.probe(host) }.getOrNull()
            onItem(if (ipp != null) DiagItem(DiagLevel.OK, R.string.tools_t_ipp, s(R.string.tools_d_ipp_ok, ipp.name, if (ipp.raw) "raw" else ipp.uri))
            else DiagItem(DiagLevel.WARN, R.string.tools_t_ipp, s(R.string.tools_d_ipp_no), R.string.tools_f_ipp))

            val descr = listOfNotNull(ipp?.makeModel, ipp?.name, snmp, bjnp?.let { Regex("MDL:([^;]*);").find(it)?.groupValues?.get(1) }).firstOrNull { it.isNotBlank() }
            if (descr != null) {
                val match = HpMatch.find(descr)?.let { "HP ${it.name} (${it.driver.ifBlank { "hpcups" }}${if (it.driverOk) "" else ", ${s(R.string.tools_d_plugin)}"})" }
                    ?: EscprCatalog.find(null, descr)?.let { "Epson ESC/P-R ${it.ppdName}" }
                    ?: GutenprintCatalog.find(makeAndModel = descr)?.let { "Gutenprint ${it.name}" }
                onItem(if (match != null) DiagItem(DiagLevel.OK, R.string.tools_t_model, s(R.string.tools_d_model_ok, match))
                else DiagItem(DiagLevel.INFO, R.string.tools_t_model, s(R.string.tools_d_model_no, descr), R.string.tools_f_model))
            }
        }

        // 4. USB
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val devices = um.deviceList.values.toList()
        if (devices.isEmpty()) onItem(DiagItem(DiagLevel.INFO, R.string.tools_t_usb, s(R.string.tools_d_usb_none), R.string.tools_f_otg))
        for (d in devices) {
            val ifaces = (0 until d.interfaceCount).joinToString(" ") { val i = d.getInterface(it); "${i.interfaceClass}/${i.interfaceSubclass}/${i.interfaceProtocol}" }
            val printerClass = (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == 7 }
            val supported = runCatching { HpCatalog.isSupported(d) }.getOrDefault(false)
            val perm = um.hasPermission(d)
            val name = runCatching { d.productName }.getOrNull() ?: "%04x:%04x".format(d.vendorId, d.productId)
            val text = s(R.string.tools_d_usb_dev, name, "%04x:%04x".format(d.vendorId, d.productId), ifaces,
                s(if (perm) R.string.tools_d_perm_yes else R.string.tools_d_perm_no), s(if (supported) R.string.tools_d_sup_yes else R.string.tools_d_sup_no))
            onItem(when {
                supported && perm -> DiagItem(DiagLevel.OK, R.string.tools_t_usb, text)
                supported -> DiagItem(DiagLevel.WARN, R.string.tools_t_usb, text, R.string.tools_f_usb_perm)
                printerClass -> DiagItem(DiagLevel.WARN, R.string.tools_t_usb, text, R.string.tools_f_usb_unsupported)
                else -> DiagItem(DiagLevel.INFO, R.string.tools_t_usb, text)
            })
        }
    }

    private fun sameSubnet(a: Inet4Address, b: Inet4Address, prefix: Int): Boolean {
        val x = a.address; val y = b.address
        var bits = prefix
        for (i in 0 until 4) {
            val m = if (bits >= 8) 0xFF else if (bits <= 0) 0 else (0xFF shl (8 - bits)) and 0xFF
            if ((x[i].toInt() and m) != (y[i].toInt() and m)) return false
            bits -= 8
        }
        return true
    }

    /** Plain text a person can paste into a bug report. Contains addresses of the local network and USB ids, no passwords. */
    fun report(items: List<DiagItem>): String = buildString {
        appendLine("Prytinq diagnostics")
        appendLine("Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        appendLine()
        for (it in items) {
            appendLine("[${it.level}] ${s(it.title)}: ${it.detail}")
            it.fix?.let { f -> appendLine("    -> ${s(f)}") }
        }
    }
}
