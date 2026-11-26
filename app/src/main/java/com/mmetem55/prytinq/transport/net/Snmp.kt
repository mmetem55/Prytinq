package com.mmetem55.prytinq.transport.net

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/** Minimal SNMPv1 GET (community "public", UDP 161): enough to read a printer's model string. */
object Snmp {
    /** hrDeviceDescr.1: "EPSON L3250 Series" on Epson printers. */
    const val OID_DEVICE_DESCR = "1.3.6.1.2.1.25.3.2.1.3.1"
    const val OID_SYS_DESCR = "1.3.6.1.2.1.1.1.0"

    fun getString(host: String, oid: String, timeoutMs: Int = 1500): String? = runCatching {
        val req = buildGet(oid)
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            s.send(DatagramPacket(req, req.size, InetAddress.getByName(host), 161))
            val buf = ByteArray(1500)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            parseString(buf, p.length)
        }
    }.getOrNull()

    /** SNMPv1 GET of an INTEGER / gauge / counter (e.g. Printer-MIB prtMarkerSuppliesLevel); null on timeout, error or other types. */
    fun getInt(host: String, oid: String, timeoutMs: Int = 1500): Long? = runCatching {
        val req = buildGet(oid)
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            s.send(DatagramPacket(req, req.size, InetAddress.getByName(host), 161))
            val buf = ByteArray(1500)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            parseInt(buf, p.length)
        }
    }.getOrNull()

    private fun tlv(tag: Int, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(); o.write(tag)
        if (body.size < 128) o.write(body.size) else { o.write(0x81); o.write(body.size) }
        o.write(body); return o.toByteArray()
    }

    private fun oidBytes(oid: String): ByteArray {
        val n = oid.split('.').map { it.toLong() }
        val o = ByteArrayOutputStream(); o.write((n[0] * 40 + n[1]).toInt())
        for (v in n.drop(2)) {
            val parts = ArrayList<Int>(); var x = v
            do { parts.add((x and 0x7F).toInt()); x = x shr 7 } while (x > 0)
            for (i in parts.indices.reversed()) o.write(parts[i] or (if (i > 0) 0x80 else 0))
        }
        return o.toByteArray()
    }

    private fun buildGet(oid: String): ByteArray {
        val varbind = tlv(0x30, tlv(0x06, oidBytes(oid)) + tlv(0x05, ByteArray(0)))
        val pdu = tlv(0xA0, tlv(0x02, byteArrayOf(0x2A)) + tlv(0x02, byteArrayOf(0)) + tlv(0x02, byteArrayOf(0)) + tlv(0x30, varbind))
        return tlv(0x30, tlv(0x02, byteArrayOf(0)) + tlv(0x04, "public".toByteArray()) + pdu)
    }

    private fun parseInt(b: ByteArray, len: Int): Long? {
        var pos = 0
        fun readLen(): Int { var l = b[pos++].toInt() and 0xFF; if (l >= 0x80) { val n = l and 0x7F; l = 0; repeat(n) { l = (l shl 8) or (b[pos++].toInt() and 0xFF) } }; return l }
        fun enter(tag: Int) { if ((b[pos++].toInt() and 0xFF) != tag) throw IllegalStateException(); readLen() }
        fun skip() { pos++; val l = readLen(); pos += l }
        enter(0x30); skip(); skip()
        pos++; readLen()
        skip(); skip(); skip()
        enter(0x30); enter(0x30); skip()
        val tag = b[pos++].toInt() and 0xFF
        if (tag != 0x02 && tag != 0x41 && tag != 0x42 && tag != 0x43 && tag != 0x46) return null
        val l = readLen()
        if (l < 1 || l > 8 || pos + l > len) return null
        var v = if (tag == 0x02 && (b[pos].toInt() and 0x80) != 0) -1L else 0L   // INTEGER is signed (-2 = unknown, -3 = some remaining)
        for (i in 0 until l) v = (v shl 8) or (b[pos + i].toLong() and 0xFF)
        return v
    }

    /** Walks the BER tree down to the first varbind value and returns it when it is an OCTET STRING. */
    private fun parseString(b: ByteArray, len: Int): String? {
        var pos = 0
        fun readLen(): Int { var l = b[pos++].toInt() and 0xFF; if (l >= 0x80) { val n = l and 0x7F; l = 0; repeat(n) { l = (l shl 8) or (b[pos++].toInt() and 0xFF) } }; return l }
        fun enter(tag: Int) { if ((b[pos++].toInt() and 0xFF) != tag) throw IllegalStateException(); readLen() }
        fun skip() { pos++; val l = readLen(); pos += l }
        enter(0x30); skip(); skip()      // message, version, community
        pos++; readLen()                 // response PDU (0xA2)
        skip(); skip(); skip()           // request id, error status, error index
        enter(0x30); enter(0x30); skip() // varbind list, varbind, oid
        if ((b[pos++].toInt() and 0xFF) != 0x04) return null
        val l = readLen()
        if (pos + l > len) return null
        return String(b, pos, l, Charsets.ISO_8859_1).trim().ifEmpty { null }
    }
}
