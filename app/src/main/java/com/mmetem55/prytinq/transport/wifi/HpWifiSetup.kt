package com.mmetem55.prytinq.transport.wifi

import com.mmetem55.prytinq.driver.ipp.IppHttpClient
import com.mmetem55.prytinq.scan.parseXml

/**
 * Sends a home Wi-Fi name and password to an HP printer through HP's LEDM web interface (`/IoMgmt/Adapters/...`), the same requests HPLIP's
 * `hp-wifisetup` makes for models with `wifi-config=3` (323 of 1572 models in HPLIP 3.23.12).
 */
class HpWifiSetup(private val http: IppHttpClient, private val host: String = "localhost") {

    class Adapter(val name: String, val type: String)
    class Network(val ssid: String, val encryption: String, val mode: String, val signal: Int)

    class SetupException(val code: Code, message: String) : Exception(message) {
        enum class Code { UNSUPPORTED, UNSUPPORTED_SECURITY, REFUSED, TIMEOUT }
    }

    private fun getHead(path: String) =
        "GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: hplip/3.0\r\nContent-Type: text/xml; charset=utf-8\r\nContent-Length: 0\r\n\r\n"

    private fun putHead(path: String, len: Int) =
        "PUT $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: hplip/3.0\r\nContent-Type: text/xml; charset=utf-8\r\nContent-Length: $len\r\n\r\n"

    private fun get(path: String, timeoutMs: Int = 15_000) = http.request("GET", path, rawHead = getHead(path), readTimeoutMs = timeoutMs)

    private fun put(path: String, xml: String, timeoutMs: Int = 60_000): IppHttpClient.Response {
        val body = xml.toByteArray(Charsets.UTF_8)
        return http.request("PUT", path, body, rawHead = putHead(path, body.size), readTimeoutMs = timeoutMs)
    }

    /** The printer's Wi-Fi adapter, or null when it has none / does not speak LEDM. */
    fun detect(): Adapter? {
        val r = runCatching { get(BASE.trimEnd('/')) }.getOrNull() ?: return null
        if (r.status != 200) return null
        val doc = parseXml(r.body) ?: return null
        for (a in doc.all("Adapter")) {
            val type = a.textOf("DeviceConnectivityPortType").orEmpty()
            if (type.lowercase() !in setOf("wifiembedded", "wifiaccessory")) continue
            val name = a.child("HardwareConfig")?.textOf("Name") ?: a.textOf("Name") ?: continue
            return Adapter(name, type)
        }
        return null
    }

    /** Switches the radio on (HPLIP does this before scanning); a failure is ignored because scanning will then fail on its own. */
    fun powerOn(a: Adapter) {
        val path = BASE + a.name
        val r = runCatching { put(path, POWER_1, 60_000) }.getOrNull()
        if (r == null || r.status !in setOf(200, 204)) runCatching { put(path, POWER_2, 60_000) }
    }

    /** Networks the printer can see. The printer answers 202 while it is still scanning. */
    fun scan(a: Adapter, maxWaitMs: Long = 45_000): List<Network> {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (true) {
            val r = get(BASE + a.name + "/WifiNetworks", 30_000)
            when (r.status) {
                200 -> return parseNetworks(r.body)
                202 -> {
                    if (System.currentTimeMillis() > deadline) throw SetupException(SetupException.Code.TIMEOUT, "scan timed out")
                    Thread.sleep(1_000)
                }
                else -> throw SetupException(SetupException.Code.UNSUPPORTED, "scan HTTP ${r.status}")
            }
        }
    }

    internal fun parseNetworks(body: ByteArray): List<Network> {
        val doc = parseXml(body) ?: return emptyList()
        return doc.all("WifiNetwork").mapNotNull { n ->
            val ssid = decodeSsid(n.textOf("SSID").orEmpty())
            if (ssid.isBlank() || ssid == "(unknown)") null
            else Network(ssid, n.textOf("EncryptionType").orEmpty(), n.textOf("CommunicationMode").orEmpty(), n.textOf("SignalStrength")?.toIntOrNull() ?: 0)
        }.groupBy { it.ssid }.map { (_, v) -> v.maxBy { it.signal } }.sortedByDescending { it.signal }
    }

    /**
     * Gives the printer the network to join. Open networks and WPA/WPA2 passphrases only: HPLIP's request body only has a WPA passphrase form, so WEP and
     * enterprise networks are refused instead of guessed.
     */
    fun associate(a: Adapter, net: Network, passphrase: String) {
        val enc = net.encryption.lowercase()
        val open = enc == "none"
        if (!open && !enc.contains("wpa")) throw SetupException(SetupException.Code.UNSUPPORTED_SECURITY, "encryption ${net.encryption}")
        if (!open && passphrase.isEmpty()) throw SetupException(SetupException.Code.UNSUPPORTED_SECURITY, "passphrase missing")
        val authMode = if (open) "open" else net.encryption
        val key = if (open) "" else KEY_INFO.replace("%PASS%", hex(passphrase))
        val xml = PROFILE.replace("%SSID%", hex(net.ssid)).replace("%MODE%", esc(net.mode)).replace("%ENC%", esc(net.encryption))
            .replace("%AUTH%", esc(authMode)).replace("%KEY%", key)
        val r = put(BASE + a.name + "/Profiles/Active", xml)
        if (r.status !in setOf(200, 202, 204)) throw SetupException(SetupException.Code.REFUSED, "profile HTTP ${r.status}")
    }

    /** The IPv4 address the printer got on the new network, or null while it has none. */
    fun ipv4(a: Adapter): String? {
        val r = runCatching { get(BASE + a.name + "/Protocols") }.getOrNull() ?: return null
        if (r.status != 200) return null
        val doc = parseXml(r.body) ?: return null
        val quad = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        return doc.all("IPv4Address").map { it.text }.firstOrNull { quad.matches(it) && it != "0.0.0.0" && !it.startsWith("169.254.") }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    companion object {
        const val BASE = "/IoMgmt/Adapters/"

        fun hex(s: String): String = s.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }

        /** The printer reports SSIDs hex-encoded; fall back to the text as is when it is not valid hex. */
        fun decodeSsid(s: String): String {
            val t = s.trim()
            if (t.isNotEmpty() && t.length % 2 == 0 && t.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                return runCatching { String(ByteArray(t.length / 2) { t.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, Charsets.UTF_8) }.getOrDefault(t)
            }
            return t
        }

        private const val NS = "xmlns:io=\"http://www.hp.com/schemas/imaging/con/ledm/iomgmt/2008/11/30\" xmlns:dd=\"http://www.hp.com/schemas/imaging/con/dictionaries/1.0/\""
        private const val POWER_1 = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><io:Adapters $NS><io:Adapter><io:HardwareConfig><dd:Power>on</dd:Power></io:HardwareConfig></io:Adapter></io:Adapters>"
        private const val POWER_2 = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?><io:Adapter xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" $NS xmlns:wifi=\"http://www.hp.com/schemas/imaging/con/wifi/2009/06/26\">  <io:HardwareConfig> <dd:Power>on</dd:Power> </io:HardwareConfig> </io:Adapter>"
        private const val PROFILE = "<io:Profile $NS xmlns:wifi=\"http://www.hp.com/schemas/imaging/con/wifi/2009/06/26\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">" +
            "<io:AdapterProfile><io:WifiProfile><wifi:SSID>%SSID%</wifi:SSID><wifi:CommunicationMode>%MODE%</wifi:CommunicationMode>" +
            "<wifi:EncryptionType>%ENC%</wifi:EncryptionType><wifi:AuthenticationMode>%AUTH%</wifi:AuthenticationMode>%KEY%</io:WifiProfile></io:AdapterProfile></io:Profile>"
        private const val KEY_INFO = "<io:KeyInfo><io:WpaPassPhraseInfo><wifi:RsnEncryption>AESOrTKIP</wifi:RsnEncryption><wifi:RsnAuthorization>autoWPA</wifi:RsnAuthorization><wifi:PassPhrase>%PASS%</wifi:PassPhrase></io:WpaPassPhraseInfo></io:KeyInfo>"
    }
}
