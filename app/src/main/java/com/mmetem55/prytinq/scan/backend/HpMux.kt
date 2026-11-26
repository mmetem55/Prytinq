package com.mmetem55.prytinq.scan.backend

import com.mmetem55.prytinq.scan.ScanException
import com.mmetem55.prytinq.scan.ScanLog
import java.io.Closeable
import java.io.IOException

/** Failure of the multiplexed HP transport; [timeout] is true when the device simply stayed silent. */
class HpMuxException(val timeout: Boolean, message: String) : IOException(message)

/** One logical channel (for example "HP-SCAN") of an [HpMux]. Reads return 0 when nothing arrived within the timeout. */
interface HpChannel {
    fun write(buf: ByteArray, off: Int, len: Int)
    fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int
}

/**
 * The USB pipe an HP multifunction's multiplexed transport runs on: HPLIP's 7/1/3, ff/ff/ff or ff/d4/0 interface, or the ordinary bidirectional printer
 * interface (7/1/2) after a vendor "ECP channel 77" request.
 */
interface HpMuxLink : Closeable {
    val link: BulkLink

    /** True when the transport shares the printer interface (7/1/2): [ecp] must switch it to 1284.4 mode and back. */
    val needsEcp: Boolean

    /** The vendor control request HPLIP calls write_ecp_channel (IN | vendor | interface, request 0, value, index = interface). */
    fun ecp(value: Int): Boolean
}

/**
 * HP's multiplexed device transports for old multifunction printers, ported from HPLIP's hpmud (io/hpmud/mlc.c,
 * dot4.c and the musb_mlc_/musb_dot4_ channel functions, MIT licence): the MLC protocol in its "gusher" and "miser"
 * flow-control variants, and IEEE 1284.4 ("dot4"). Both put a 6-byte packet header in front of every data block and
 * move data under a credit scheme: the host may send only while the device has granted credit, and the device sends
 * only after the host granted credit.
 *
 * Only one channel is opened (the scan channel), so frames for other sockets are dropped. Not yet seen talking to a
 * real device: the unit test in the host harness drives it with an emulator written from the same HPLIP source.
 *
 * @param dot4 IEEE 1284.4 framing instead of MLC
 * @param miser MLC "miser" flow control from the start (gusher switches to it by itself when the device never grants credit)
 */
class HpMux(
    private val hl: HpMuxLink,
    private val dot4: Boolean,
    private var miser: Boolean = false,
    private val cancelled: () -> Boolean = { false },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val exceptionTimeoutMs: Int = 45_000,
) : Closeable {

    private val link = hl.link
    private var transportUp = false
    private var ecpOn = false
    private var channelOpen = false
    private var sockId = 0
    private var serviceName = ""

    // transport attributes of the single channel
    private var h2pSize = 0
    private var p2hSize = 0
    private var h2pCredit = 0
    private var p2hCredit = 0
    private val rbuf = ByteArray(BUFFER)
    private var rcnt = 0
    private var rindex = 0

    // ---- raw io ------------------------------------------------------------------------------------------------

    private fun checkCancel() { if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled") }

    private fun writeRaw(b: ByteArray, off: Int = 0, len: Int = b.size) {
        if (len <= 0) return
        link.write(b, off, len)
    }

    /** Reads at least one byte (up to [n]) or returns 0 after [timeoutMs] of silence; -1 if the device is gone. */
    private fun readSome(buf: ByteArray, off: Int, n: Int, timeoutMs: Int): Int {
        var idle = 0
        while (true) {
            checkCancel()
            val slice = minOf(1_000, timeoutMs - idle).coerceAtLeast(1)
            val r = link.read(buf, off, n, slice)
            if (r < 0) throw HpMuxException(false, "device disconnected")
            if (r > 0) return r
            idle += slice
            if (idle >= timeoutMs) return 0
        }
    }

    private fun readFully(buf: ByteArray, off: Int, n: Int, timeoutMs: Int) {
        var got = 0
        while (got < n) {
            val r = readSome(buf, off + got, n - got, timeoutMs)
            if (r == 0) throw HpMuxException(true, "timeout waiting for $n bytes (got $got)")
            got += r
        }
    }

    private fun be16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun put16(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 8).toByte(); b[o + 1] = v.toByte() }

    /** A command packet: 6-byte header (ids 0/0) followed by [body]. [credit] is the dot4 transaction credit (MLC: reserved, 0). */
    private fun cmdPacket(credit: Int, vararg body: Int): ByteArray {
        val p = ByteArray(6 + body.size)
        put16(p, 2, p.size)
        p[4] = credit.toByte()
        for (i in body.indices) p[6 + i] = body[i].toByte()
        return p
    }

    private fun txCredit() = if (dot4) 1 else 0

    // ---- reverse (device to host) packets --------------------------------------------------------------------------

    private fun storeIncomingData(pkt: ByteArray) {
        val size = be16(pkt, 2) - 6
        if (p2hCredit <= 0) { ScanLog.add("hp-mux: data packet without credit dropped"); return }
        if (size > BUFFER - rcnt - rindex) { ScanLog.add("hp-mux: data packet too large dropped"); return }
        System.arraycopy(pkt, 6, rbuf, rindex + rcnt, size)
        rcnt += size
        if (pkt[4].toInt() != 0) h2pCredit += pkt[4].toInt() and 0xFF   // piggy-back credit is one byte wide
        p2hCredit--
    }

    /**
     * Handles one packet from the device that is not the reply being waited for: a credit grant (answered), a credit request (answered with none), a data
     * packet. Returns true when the device reported a protocol error.
     */
    private fun execReverse(pkt: ByteArray): Boolean {
        val a = pkt[0].toInt() and 0xFF
        val b = pkt[1].toInt() and 0xFF
        if (!(a == 0 && b == 0)) {
            if (a == b && a == sockId) storeIncomingData(pkt)
            else ScanLog.add("hp-mux: unsolicited data packet ids=$a/$b len=${be16(pkt, 2)}")
            return false
        }
        if (pkt.size < 7) return false
        when (val cmd = pkt[6].toInt() and 0xFF) {
            CMD_CREDIT -> {
                if (pkt.size < 11) return true
                val sock = pkt[7].toInt() and 0xFF
                val credit = be16(pkt, 9)
                if (sock == sockId) h2pCredit += credit
                writeRaw(
                    if (dot4) cmdPacket(1, cmd or 0x80, 0, sockId, sockId)
                    else cmdPacket(0, cmd or 0x80, 0)
                )
            }
            CMD_CREDIT_REQUEST -> {
                if (pkt.size < 9) return true
                ScanLog.add("hp-mux: unexpected credit request from the device")
                writeRaw(
                    if (dot4) cmdPacket(1, cmd or 0x80, 0, pkt[8].toInt() and 0xFF, pkt[8].toInt() and 0xFF, 0, 0)
                    else cmdPacket(0, cmd or 0x80, 0, 0, 0)
                )
            }
            CMD_ERROR -> {
                ScanLog.add("hp-mux: device reported a transport error (${if (pkt.size > 8) pkt[8].toInt() and 0xFF else -1})")
                return true
            }
            else -> {
                ScanLog.add("hp-mux: unexpected command ${"%02x".format(cmd)}")
                writeRaw(cmdPacket(txCredit(), cmd or 0x80, 1))
            }
        }
        return false
    }

    /** Reads one whole packet; [firstTimeoutMs] applies to the first header byte. Returns null if nothing arrived. */
    private fun readPacket(firstTimeoutMs: Int): ByteArray? {
        val hdr = ByteArray(6)
        var got = readSome(hdr, 0, 6, firstTimeoutMs)
        if (got == 0) return null
        while (got < 6) {
            val r = readSome(hdr, got, 6 - got, exceptionTimeoutMs)
            if (r == 0) throw HpMuxException(true, "short packet header")
            got += r
        }
        val pklen = be16(hdr, 2)
        if (pklen < 6 || pklen > BUFFER) throw HpMuxException(false, "invalid packet length $pklen")
        val pkt = ByteArray(pklen)
        System.arraycopy(hdr, 0, pkt, 0, 6)
        if (pklen > 6) readFully(pkt, 6, pklen - 6, exceptionTimeoutMs)
        return pkt
    }

    /** Waits for the reply to a command, handling reverse commands that come first. */
    private fun reverseReply(): ByteArray {
        while (true) {
            val pkt = readPacket(4_000) ?: throw HpMuxException(true, "no reply from the device")
            val isCmd = pkt[0].toInt() == 0 && pkt[1].toInt() == 0
            if (isCmd && pkt.size >= 7 && (pkt[6].toInt() and 0x80) != 0) return pkt
            if (execReverse(pkt)) throw HpMuxException(false, "transport error reported by the device")
        }
    }

    /** One reverse command from the device (used while waiting for send credit). Returns 0 when handled, 1 on error. */
    private fun reverseCmd(): Int {
        val pkt = readPacket(exceptionTimeoutMs) ?: return 1
        return if (execReverse(pkt)) 1 else 0
    }

    // ---- transport and channel setup -----------------------------------------------------------------------------

    private fun expect(reply: ByteArray, cmd: Int, what: String, minLen: Int = 8) {
        if (reply.size < minLen || (reply[6].toInt() and 0xFF) != (0x80 or cmd) || reply[7].toInt() != 0)
            throw HpMuxException(false, "invalid $what reply (cmd=${"%02x".format(reply.getOrElse(6) { 0 }.toInt() and 0xFF)} result=${reply.getOrElse(7) { 0 }.toInt() and 0xFF})")
    }

    private fun initTransport() {
        val pkt = if (dot4) cmdPacket(1, CMD_INIT, 0x20) else cmdPacket(0, CMD_INIT, 3)
        writeRaw(pkt)
        var retried = false
        while (true) {
            try {
                val r = reverseReply()
                expect(r, CMD_INIT, "init", 9)
                return
            } catch (e: HpMuxException) {
                if (retried) throw e
                retried = true
                if (e.timeout) {
                    ScanLog.add("hp-mux: no init reply, sending the command again")
                    writeRaw(pkt)       // HPLIP "hack for Tahoe / Fullhouse, Swami and Northstar"
                } else {
                    ScanLog.add("hp-mux: init failed (${e.message}), retrying")
                    sleep(1_000)
                }
            } catch (e: IOException) {
                if (retried) throw e
                retried = true
                sleep(1_000)
            }
        }
    }

    private fun exitTransport() {
        writeRaw(cmdPacket(if (dot4) 1 else 0, CMD_EXIT))
        expect(reverseReply(), CMD_EXIT, "exit")
    }

    private fun mlcConfigSocket() {
        val p = ByteArray(13)
        put16(p, 2, 13)
        p[6] = CMD_CONFIG_SOCKET.toByte(); p[7] = sockId.toByte()
        put16(p, 8, BUFFER); put16(p, 10, BUFFER); p[12] = 0
        writeRaw(p)
        val r = reverseReply()
        expect(r, CMD_CONFIG_SOCKET, "config socket", 13)
        h2pSize = be16(r, 8); p2hSize = be16(r, 10)
    }

    private fun mlcOpenChannel() {
        writeRaw(cmdPacket(0, CMD_OPEN_CHANNEL, sockId, sockId, 0, 0))
        val r = reverseReply()
        expect(r, CMD_OPEN_CHANNEL, "open channel", 10)
        h2pCredit = be16(r, 8)
    }

    private fun dot4GetSocket(service: String) {
        val name = service.toByteArray(Charsets.ISO_8859_1)
        val body = IntArray(1 + name.size) { if (it == 0) CMD_GET_SOCKET else name[it - 1].toInt() and 0xFF }
        writeRaw(cmdPacket(1, *body))
        val r = reverseReply()
        expect(r, CMD_GET_SOCKET, "get socket", 9)
        sockId = r[8].toInt() and 0xFF
    }

    private fun dot4OpenChannel() {
        val p = ByteArray(15)
        put16(p, 2, 15); p[4] = 1
        p[6] = CMD_OPEN_CHANNEL.toByte(); p[7] = sockId.toByte(); p[8] = sockId.toByte()
        put16(p, 9, BUFFER); put16(p, 11, BUFFER); put16(p, 13, 0xFFFF)
        writeRaw(p)
        val r = reverseReply()
        expect(r, CMD_OPEN_CHANNEL, "open channel", 18)
        h2pSize = be16(r, 10); p2hSize = be16(r, 12); h2pCredit = be16(r, 16)
    }

    /** Brings the transport up and opens the logical channel [service] whose MLC socket id is [socket] (dot4 asks the device for it). */
    fun open(service: String, socket: Int): HpChannel {
        serviceName = service
        if (hl.needsEcp) {
            if (!hl.ecp(77)) throw HpMuxException(false, "the printer interface refused 1284.4 mode")
            ecpOn = true
        }
        try {
            h2pSize = 0; p2hSize = 0; h2pCredit = 0; p2hCredit = 0; rcnt = 0; rindex = 0
            sockId = socket
            initTransport()
            transportUp = true
            if (dot4) { dot4GetSocket(service); dot4OpenChannel() } else { mlcConfigSocket(); mlcOpenChannel() }
            channelOpen = true
        } catch (e: Throwable) {
            runCatching { shutdown() }
            throw e
        }
        return object : HpChannel {
            override fun write(buf: ByteArray, off: Int, len: Int) = channelWrite(buf, off, len)
            override fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int) = channelRead(buf, off, len, timeoutMs)
        }
    }

    // ---- data -------------------------------------------------------------------------------------------------------

    private fun sendCredit(credit: Int) {
        val p = if (dot4) cmdPacket(1, CMD_CREDIT, sockId, sockId, credit shr 8, credit)
        else cmdPacket(0, CMD_CREDIT, sockId, sockId, credit shr 8, credit)
        writeRaw(p)
        val r = reverseReply()
        expect(r, CMD_CREDIT, "credit")
        p2hCredit += credit
    }

    private fun sendCreditRequest() {
        val p = if (dot4) cmdPacket(1, CMD_CREDIT_REQUEST, sockId, sockId, 0xFF, 0xFF)
        else cmdPacket(0, CMD_CREDIT_REQUEST, sockId, sockId, 0, 1)
        writeRaw(p)
        val r = reverseReply()
        expect(r, CMD_CREDIT_REQUEST, "credit request", 10)
        h2pCredit += be16(r, 8)
    }

    private fun forwardData(buf: ByteArray, off: Int, len: Int) {
        val h = ByteArray(6)
        h[0] = sockId.toByte(); h[1] = sockId.toByte()
        put16(h, 2, 6 + len)
        writeRaw(h)
        writeRaw(buf, off, len)
    }

    private fun channelWrite(buf: ByteArray, off: Int, length: Int) {
        if (!channelOpen) throw HpMuxException(false, "channel closed")
        var size = length
        var total = 0
        val dlen = h2pSize - 6
        if (dlen <= 0) throw HpMuxException(false, "device announced an unusable packet size ($h2pSize)")
        var spins = 0
        while (size > 0) {
            checkCancel()
            val len = minOf(size, dlen)
            if (h2pCredit == 0 && miser) sendCreditRequest()
            if (h2pCredit == 0) {
                val ret = reverseCmd()
                if (h2pCredit == 0) {
                    if (ret == 0) { if (++spins > 100) throw HpMuxException(false, "the device grants no send credit"); continue }
                    if (!dot4 && !miser) {
                        ScanLog.add("hp-mux: device grants no credit, trying miser flow control")
                        miser = true
                        continue
                    }
                    throw HpMuxException(false, "the device grants no send credit")
                }
            }
            forwardData(buf, off + total, len)
            h2pCredit--
            size -= len
            total += len
            spins = 0
        }
    }

    /** Moves up to [len] buffered bytes out of the packet buffer. */
    private fun cut(buf: ByteArray, off: Int, len: Int): Int {
        val n = minOf(len, rcnt)
        System.arraycopy(rbuf, rindex, buf, off, n)
        rindex += n; rcnt -= n
        if (rcnt == 0) rindex = 0
        return n
    }

    /**
     * Reads the payload of the next data packet from the device for the channel. [firstTimeoutMs] applies while waiting for the packet to start. Returns the
     * payload size, 0 on timeout.
     */
    private fun reverseData(firstTimeoutMs: Int): Int {
        while (true) {
            val pkt = readPacket(firstTimeoutMs) ?: return 0
            val a = pkt[0].toInt() and 0xFF
            val b = pkt[1].toInt() and 0xFF
            if (a != sockId && b != sockId) {
                if (a == 0 && b == 0) { if (execReverse(pkt)) throw HpMuxException(false, "transport error reported by the device"); continue }
                execReverse(pkt)    // data of another socket: dropped
                continue
            }
            if (pkt[4].toInt() != 0) h2pCredit += pkt[4].toInt() and 0xFF
            val size = pkt.size - 6
            if (size > BUFFER - rcnt - rindex) throw HpMuxException(false, "data packet does not fit the buffer")
            System.arraycopy(pkt, 6, rbuf, rindex + rcnt, size)
            return size
        }
    }

    private fun channelRead(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
        if (!channelOpen) throw HpMuxException(false, "channel closed")
        if (p2hSize == 0) throw HpMuxException(false, "channel read before the channel was configured")
        if (rcnt > 0) return cut(buf, off, len)
        // one outstanding credit lets the device send one packet; after a timeout that credit is still out there
        if (p2hCredit == 0) sendCredit(1)
        if (rcnt > 0) return cut(buf, off, len)
        rindex = 0
        val n = reverseData(timeoutMs)
        if (n > 0) { rcnt += n; p2hCredit-- }
        return cut(buf, off, len)
    }

    // ---- teardown ---------------------------------------------------------------------------------------------------

    private fun shutdown() {
        var wasUp = false
        if (channelOpen) {
            channelOpen = false
            runCatching {
                val p = if (dot4) cmdPacket(1, CMD_CLOSE_CHANNEL, sockId, sockId) else cmdPacket(0, CMD_CLOSE_CHANNEL, sockId, sockId)
                writeRaw(p)
                expect(reverseReply(), CMD_CLOSE_CHANNEL, "close channel")
            }.onFailure { ScanLog.add("hp-mux: close channel: ${it.message}") }
        }
        if (transportUp) {
            wasUp = true
            transportUp = false
            runCatching { exitTransport() }.onFailure { ScanLog.add("hp-mux: exit: ${it.message}") }
        }
        if (ecpOn) {
            ecpOn = false
            hl.ecp(78)
            if (!dot4 && wasUp) runCatching { writeRaw(byteArrayOf(0)) }
            hl.ecp(0)
        }
        if (wasUp) sleep(1_000)    // HPLIP waits a second here so that back-to-back scans do not fail to open the channel
    }

    override fun close() {
        shutdown()
        runCatching { hl.close() }
    }

    companion object {
        const val BUFFER = 16384

        const val CMD_INIT = 0
        const val CMD_OPEN_CHANNEL = 1
        const val CMD_CLOSE_CHANNEL = 2
        const val CMD_CREDIT = 3
        const val CMD_CREDIT_REQUEST = 4
        const val CMD_CONFIG_SOCKET = 7
        const val CMD_EXIT = 8
        const val CMD_GET_SOCKET = 9
        const val CMD_ERROR = 0x7F

        /** HPLIP's channel (socket) id of the SCL scan service "HP-SCAN". */
        const val SCAN_SOCKET = 4
    }
}
