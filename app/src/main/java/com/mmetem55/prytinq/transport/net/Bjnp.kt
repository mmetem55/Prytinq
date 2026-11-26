package com.mmetem55.prytinq.transport.net

import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer

/**
 * Canon's BJNP (UDP/TCP port 8611): how PIXMA printers take print data over the network, since they do not listen on
 * a raw socket. Protocol as implemented by the open-source cups-bjnp backend (GPL-2+, Louis Lagendijk).
 */
object Bjnp {
    const val PORT = 8611
    private const val CMD_DISCOVER = 0x01
    private const val CMD_JOB_DETAILS = 0x10
    private const val CMD_CLOSE = 0x11
    private const val CMD_GET_ID = 0x30
    private const val CMD_TCP_PRINT = 0x21
    private const val HEADER = 16
    private const val MAX_DATA = 4096
    /** BJL "start of job" command: always begins a new TCP packet (cups-bjnp does the same). */
    private val START_CMD = byteArrayOf(0x1B, 0x5B, 0x4B, 0x02, 0x00, 0x00)

    private fun header(cmd: Int, seq: Int, session: Int, payload: Int): ByteArray =
        ByteBuffer.allocate(HEADER).put("BJNP".toByteArray()).put(1).put(cmd.toByte()).putShort(0).putShort(seq.toShort())
            .putShort(session.toShort()).putInt(payload).array()

    private fun udp(host: String, packet: ByteArray, timeoutMs: Int = 2_000, attempts: Int = 3): ByteArray? {
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            val addr = InetAddress.getByName(host)
            repeat(attempts) {
                s.send(DatagramPacket(packet, packet.size, addr, PORT))
                val buf = ByteArray(8192); val p = DatagramPacket(buf, buf.size)
                if (runCatching { s.receive(p) }.isSuccess) return buf.copyOf(p.length)
            }
        }
        return null
    }

    /** IEEE-1284 id of the printer ("MFG:Canon;CMD:BJL,...;MDL:iP4300;..."), or null if it does not speak BJNP. */
    fun getId(host: String): String? = runCatching {
        val r = udp(host, header(CMD_GET_ID, 0, 0, 0)) ?: return null
        if (r.size < HEADER + 2 || String(r, 0, 4) != "BJNP") return null
        val idLen = ((r[HEADER].toInt() and 0xFF) shl 8 or (r[HEADER + 1].toInt() and 0xFF)) - 2
        if (idLen <= 0 || HEADER + 2 + idLen > r.size) return null
        String(r, HEADER + 2, idLen, Charsets.ISO_8859_1)
    }.getOrNull()

    /** Finds BJNP printers on the local network by UDP broadcast; returns their IPv4 addresses. */
    fun discover(timeoutMs: Int = 2_500): List<String> {
        val found = LinkedHashSet<String>()
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true; s.soTimeout = 400
                val pkt = header(CMD_DISCOVER, 0, 0, 0)
                s.send(DatagramPacket(pkt, pkt.size, InetAddress.getByName("255.255.255.255"), PORT))
                val end = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < end) {
                    val buf = ByteArray(2048); val p = DatagramPacket(buf, buf.size)
                    if (runCatching { s.receive(p) }.isFailure) continue
                    if (p.length >= HEADER && String(buf, 0, 4) == "BJNP" && (buf[5].toInt() and 0xFF) == 0x01) p.address.hostAddress?.let { found += it }
                }
            }
        }
        return found.toList()
    }

    private fun utf16(s: String, bytes: Int): ByteArray {
        val out = ByteArray(bytes)
        s.take(bytes / 2).forEachIndexed { i, c -> out[2 * i + 1] = c.code.toByte() }
        return out
    }

    private fun jobDetails(title: String): ByteArray {
        val payload = ByteBuffer.allocate(8 + 64 + 64 + 256)
        payload.put(ByteArray(8)).put(utf16("prytinq", 64)).put(utf16("prytinq", 64)).put(utf16(title, 256))
        return header(CMD_JOB_DETAILS, 0, 0, payload.capacity()) + payload.array()
    }

    /** Sends [file] [copies] times as one BJNP print session. Blocking. */
    fun send(host: String, file: File, copies: Int, cancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        val resp = udp(host, jobDetails("Prytinq")) ?: throw IOException("bjnp_no_answer")
        if (resp.size < HEADER) throw IOException("bjnp_bad_answer")
        val session = ((resp[10].toInt() and 0xFF) shl 8) or (resp[11].toInt() and 0xFF)
        var seq = 0
        val total = file.length() * copies
        var sent = 0L
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, PORT), 5_000); s.soTimeout = 20_000; s.tcpNoDelay = true
                val out = s.getOutputStream(); val inp = s.getInputStream()
                fun sendChunk(buf: ByteArray, off: Int, len: Int) {
                    while (true) {
                        if (cancelled()) throw com.mmetem55.prytinq.print.render.JobCancelledException()
                        seq = (seq + 1) and 0xFFFF
                        out.write(header(CMD_TCP_PRINT, seq, session, len)); out.write(buf, off, len); out.flush()
                        // The printer acknowledges every packet with the number of bytes it took.
                        val h = ByteArray(HEADER); readFully(inp, h)
                        val plen = ByteBuffer.wrap(h, 12, 4).int
                        if (plen < 4 || plen > 4096) throw IOException("bjnp_bad_ack")
                        val body = ByteArray(plen); readFully(inp, body)
                        if ((h[5].toInt() and 0xFF) != CMD_TCP_PRINT) continue          // not an ack: ignore and wait for ours
                        if ((((h[8].toInt() and 0xFF) shl 8) or (h[9].toInt() and 0xFF)) != seq) throw IOException("bjnp_seq")
                        val accepted = ByteBuffer.wrap(body, 0, 4).int
                        if (accepted == len) return
                        if (accepted == 0) { Thread.sleep(40); continue }              // printer busy: send the same data again
                        throw IOException("bjnp_short_ack")
                    }
                }
                val buf = ByteArray(MAX_DATA)
                repeat(copies) {
                    file.inputStream().buffered(64 * 1024).use { inp2 ->
                        var carry = 0
                        while (true) {
                            val n = inp2.read(buf, carry, MAX_DATA - carry)
                            if (n < 0) { if (carry > 0) { sendChunk(buf, 0, carry); sent += carry }; break }
                            var len = carry + n
                            // End a packet before a BJL start command so that command opens the next one.
                            val at = indexOf(buf, len, START_CMD, 1)
                            val take = if (at > 0) at else len
                            sendChunk(buf, 0, take); sent += take; progress(sent, total)
                            carry = len - take
                            if (carry > 0) System.arraycopy(buf, take, buf, 0, carry)
                        }
                    }
                }
            }
        } finally {
            runCatching { udp(host, header(CMD_CLOSE, (seq + 1) and 0xFFFF, session, 0), 1_500, 1) }
        }
    }

    private fun readFully(inp: java.io.InputStream, b: ByteArray) {
        var o = 0
        while (o < b.size) { val n = inp.read(b, o, b.size - o); if (n < 0) throw IOException("bjnp_closed"); o += n }
    }

    private fun indexOf(buf: ByteArray, len: Int, what: ByteArray, from: Int): Int {
        outer@ for (i in from..len - what.size) {
            for (j in what.indices) if (buf[i + j] != what[j]) continue@outer
            return i
        }
        return -1
    }
}
