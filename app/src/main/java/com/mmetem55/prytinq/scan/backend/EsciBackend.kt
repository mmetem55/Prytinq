package com.mmetem55.prytinq.scan.backend

import com.mmetem55.prytinq.scan.STANDARD_DPI
import com.mmetem55.prytinq.scan.ScanCaps
import com.mmetem55.prytinq.scan.ScanColor
import com.mmetem55.prytinq.scan.ScanException
import com.mmetem55.prytinq.scan.ScanLog
import com.mmetem55.prytinq.scan.ScanProtocol
import com.mmetem55.prytinq.scan.ScanRequest
import com.mmetem55.prytinq.scan.ScanSource
import com.mmetem55.prytinq.scan.ScanSourceCaps
import com.mmetem55.prytinq.scan.ScannerBackend
import com.mmetem55.prytinq.scan.export.JpegStreamEncoder
import java.io.IOException

/**
 * Epson ESC/I scanning (the "B7"/"B8" extended command set of Epson flatbeds and the scanner half of many
 * Stylus/Expression multifunction printers), spoken over the scanner's vendor USB interface.
 *
 * Written from the protocol as implemented in SANE's GPL-2 `epson2` backend (epson2.c, epson2-ops.c,
 * epson2-commands.c, epson2-io.c): reset, ESC I / ESC F / FS I identification, FS W scan parameters, FS G start
 * and ACK-paced data blocks. Only the extended ("FS") mode of level B7 and later is implemented; older levels
 * (B1..B6, D-series) need the line-sequential block mode and colour re-ordering and are reported as unsupported,
 * and ESC/I-2 (epsonds) devices answer differently and are reported as unsupported as well.
 *
 * Not tested against a real scanner: the unit test in the host harness drives it with an emulator written from the
 * same SANE source, which proves the framing and the image path, not the device's behaviour.
 *
 * @param link the claimed vendor interface
 * @param sleep how the warm-up wait pauses (replaced in tests)
 */
class EsciBackend(
    private val link: BulkLink,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) : ScannerBackend {

    override val protocol = ScanProtocol.ESCI

    // ---- identity learned in capabilities() -----------------------------------------------------------------
    private var level = ""
    private var basicRes = 0
    private var minRes = 0
    private var maxRes = 0
    private var flatW = 0
    private var flatH = 0
    private var adfW = 0
    private var adfH = 0
    private var duplex = false
    private var model = ""
    private var hasFeedCmd = false
    /** Silence tolerated while waiting for an answer: short while probing (a non-Epson device never answers), longer while scanning. */
    private var idleDefault = 3_000

    // ---- low level -----------------------------------------------------------------------------------------

    private fun send(vararg b: Int) {
        val a = ByteArray(b.size) { b[it].toByte() }
        send(a)
    }

    private fun send(a: ByteArray) {
        try { link.write(a, 0, a.size) } catch (e: IOException) { throw ScanException(ScanException.Code.FAILED, "usb write: ${e.message}") }
    }

    /** Reads exactly [n] bytes; gives up after [idleMs] without any byte. */
    private fun recv(n: Int, idleMs: Int = idleDefault, cancelled: () -> Boolean = { false }): ByteArray {
        val out = ByteArray(n)
        var got = 0
        var idle = 0
        while (got < n) {
            if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
            val slice = minOf(1_000, idleMs)
            val r = link.read(out, got, n - got, slice)
            when {
                r < 0 -> throw ScanException(ScanException.Code.FAILED, "scanner disconnected")
                r == 0 -> { idle += slice; if (idle >= idleMs) throw ScanException(ScanException.Code.FAILED, "scanner did not answer ($got/$n bytes)") }
                else -> { got += r; idle = 0 }
            }
        }
        return out
    }

    /** Drops any stale bytes a previous aborted session left in the pipe. */
    private fun drain() {
        val tmp = ByteArray(512)
        var rounds = 0
        while (rounds++ < 64) { val r = link.read(tmp, 0, tmp.size, 60); if (r <= 0) break }
    }

    /** Sends a command and expects ACK (true) or NAK (false). Any other byte counts as ACK, like SANE does. */
    private fun cmdSimple(vararg b: Int): Boolean {
        send(*b)
        return recv(1)[0].toInt() != NAK
    }

    private fun cmdSimple(a: ByteArray): Boolean { send(a); return recv(1)[0].toInt() != NAK }

    /** 4-byte info block (STX, status, 16-bit payload length) followed by the payload. */
    private fun infoBlock(vararg cmd: Int): Pair<Int, ByteArray> {
        send(*cmd)
        val first = recv(1)[0].toInt() and 0xFF
        if (first == NAK) throw ScanException(ScanException.Code.UNSUPPORTED, "scanner does not know command ${cmd.joinToString(" ") { "%02x".format(it) }}")
        if (first != STX) throw ScanException(ScanException.Code.UNSUPPORTED, "not an ESC/I scanner (reply ${"%02x".format(first)})")
        val h = byteArrayOf(first.toByte()) + recv(3)
        val len = (h[2].toInt() and 0xFF) or ((h[3].toInt() and 0xFF) shl 8)
        val payload = if (len > 0) recv(len) else ByteArray(0)
        return (h[1].toInt() and 0xFF) to payload
    }

    private fun le32(b: ByteArray, o: Int) =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun putLe32(b: ByteArray, o: Int, v: Int) {
        b[o] = v.toByte(); b[o + 1] = (v shr 8).toByte(); b[o + 2] = (v shr 16).toByte(); b[o + 3] = (v shr 24).toByte()
    }

    // ---- capabilities --------------------------------------------------------------------------------------

    override fun capabilities(): ScanCaps {
        try {
            return readCapabilities()
        } catch (e: ScanException) {
            ScanLog.add("ESC/I: ${e.message}")
            throw if (e.code == ScanException.Code.CANCELLED) e else ScanException(ScanException.Code.UNSUPPORTED, e.message ?: "ESC/I probe failed")
        }
    }

    private fun readCapabilities(): ScanCaps {
        idleDefault = 3_000
        drain()
        cmdSimple(ESC, '@'.code)                               // initialize; a NAK is harmless

        // ESC I: identity (command level + resolution list + maximum area)
        val (_, ident) = infoBlock(ESC, 'I'.code)
        if (ident.size < 2) throw ScanException(ScanException.Code.UNSUPPORTED, "empty ESC/I identity")
        level = "" + (ident[0].toInt().toChar()) + (ident[1].toInt().toChar())
        ScanLog.add("ESC/I identity: command level $level (${ident.size} bytes)")
        val resList = ArrayList<Int>()
        var n = 2
        while (n < ident.size) {
            when (ident[n].toInt().toChar()) {
                'R' -> { if (n + 3 > ident.size) break; resList += (ident[n + 1].toInt() and 0xFF) or ((ident[n + 2].toInt() and 0xFF) shl 8); n += 3 }
                'A' -> n += 5
                else -> break   // unknown record: SANE would loop here, we stop
            }
        }

        // ESC F: status (does the scanner speak the extended commands?)
        send(ESC, 'F'.code)
        val first = recv(1)[0].toInt() and 0xFF
        if (first != STX) throw ScanException(ScanException.Code.UNSUPPORTED, "unexpected ESC F reply")
        val status = recv(3)[0].toInt() and 0xFF
        if (status and STATUS_EXT_COMMANDS == 0)
            throw ScanException(ScanException.Code.UNSUPPORTED, "Epson command level $level without extended commands is not supported")
        val levelNum = level.getOrNull(1)?.digitToIntOrNull() ?: 0
        if (level[0] != 'B' || levelNum < 7)
            throw ScanException(ScanException.Code.UNSUPPORTED, "Epson command level $level is not supported (only B7/B8)")
        hasFeedCmd = levelNum >= 8

        // FS I: extended identity, 80 raw bytes
        send(FS, 'I'.code)
        val x = recv(80)
        basicRes = le32(x, 4).toInt(); minRes = le32(x, 8).toInt(); maxRes = le32(x, 12).toInt()
        flatW = le32(x, 20).toInt(); flatH = le32(x, 24).toInt()
        adfW = le32(x, 28).toInt(); adfH = le32(x, 32).toInt()
        val cap1 = x[44].toInt() and 0xFF
        duplex = cap1 and CAP1_ADFS != 0
        model = String(x, 46, 16, Charsets.ISO_8859_1).trim { it <= ' ' || it == '\u0000' }
        ScanLog.add("ESC/I extended identity: $model res $minRes..$maxRes basic $basicRes flatbed ${flatW}x$flatH adf ${adfW}x$adfH")
        if (basicRes <= 0 || flatW <= 0 || flatH <= 0) throw ScanException(ScanException.Code.UNSUPPORTED, "scanner reports no usable area")

        val dpis = (resList + STANDARD_DPI).filter { it in maxOf(minRes, 50)..maxRes }.distinct().sorted().ifEmpty { listOf(minOf(300, maxRes)) }
        val colors = setOf(ScanColor.COLOR, ScanColor.GRAY, ScanColor.MONO)
        fun caps(src: ScanSource, w: Int, h: Int) =
            ScanSourceCaps(src, 16, 16, w * 300 / basicRes, h * 300 / basicRes, dpis, colors)
        val list = ArrayList<ScanSourceCaps>()
        if (cap1 and CAP1_NOTFBF == 0) list += caps(ScanSource.PLATEN, flatW, flatH)
        if (adfW > 0 && adfH > 0) {
            list += caps(ScanSource.ADF, adfW, adfH)
            if (duplex) list += caps(ScanSource.ADF_DUPLEX, adfW, adfH)
        }
        if (list.isEmpty()) throw ScanException(ScanException.Code.UNSUPPORTED, "scanner reports no inputs")
        idleDefault = 10_000
        return ScanCaps(ScanProtocol.ESCI, model, list)
    }

    // ---- scanning --------------------------------------------------------------------------------------------

    override fun scan(req: ScanRequest, cancelled: () -> Boolean, onStatus: (String) -> Unit, onPage: (ByteArray) -> Unit) {
        if (basicRes == 0) capabilities()
        val useAdf = req.source != ScanSource.PLATEN
        var pages = 0
        try {
            while (true) {
                if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
                if (useAdf) {
                    when (adfCondition()) {
                        AdfState.EMPTY -> if (pages == 0) throw ScanException(ScanException.Code.NO_DOCS, "no paper in the feeder") else break
                        AdfState.JAM -> throw ScanException(ScanException.Code.JAM, "paper jam")
                        AdfState.OPEN -> throw ScanException(ScanException.Code.COVER_OPEN, "cover open")
                        AdfState.OK -> Unit
                    }
                }
                onStatus("scanning")
                onPage(scanOnePage(req, useAdf, cancelled, onStatus))
                pages++
                if (!useAdf) break
            }
        } finally {
            if (useAdf && pages > 0) runCatching { if (adfCondition() == AdfState.EMPTY) cmdSimple(FORM_FEED) }
        }
    }

    private enum class AdfState { OK, EMPTY, JAM, OPEN }

    /** FS F: 16 raw status bytes; byte 0 = main unit, byte 1 = ADF. */
    private fun scannerStatus(): ByteArray { send(FS, 'F'.code); return recv(16) }

    private fun adfCondition(): AdfState {
        val s = scannerStatus()
        val adf = s[1].toInt() and 0xFF
        return when {
            adf and ADF_PE != 0 -> AdfState.EMPTY
            adf and ADF_PJ != 0 -> AdfState.JAM
            adf and ADF_OPN != 0 -> AdfState.OPEN
            else -> AdfState.OK
        }
    }

    private fun scanOnePage(req: ScanRequest, useAdf: Boolean, cancelled: () -> Boolean, onStatus: (String) -> Unit): ByteArray {
        val dpi = req.dpi.coerceIn(maxOf(minRes, 1), maxRes)
        val areaW = (if (useAdf) adfW else flatW)
        val areaH = (if (useAdf) adfH else flatH)
        val maxPxW = (areaW.toLong() * dpi / basicRes).toInt()
        val maxPxH = (areaH.toLong() * dpi / basicRes).toInt()
        val left = minOf((req.xOffset.toLong() * dpi / 300).toInt(), maxPxW - 8).coerceAtLeast(0)
        val top = minOf((req.yOffset.toLong() * dpi / 300).toInt(), maxPxH - 1).coerceAtLeast(0)
        // the scanner delivers whole bytes per line: width is a multiple of 8 pixels
        val width = (minOf((req.width.toLong() * dpi / 300).toInt(), maxPxW - left) and 7.inv()).coerceAtLeast(8)
        val lines = minOf((req.height.toLong() * dpi / 300).toInt(), maxPxH - top).coerceAtLeast(1)
        val color = req.color == ScanColor.COLOR
        val ch = if (color) 3 else 1
        val bytesPerLine = width * ch
        val lcount = (128 * 1024 / bytesPerLine).coerceIn(1, 255)

        // FS W + 64 parameter bytes
        val p = ByteArray(64)
        putLe32(p, 0, dpi); putLe32(p, 4, dpi)
        putLe32(p, 8, left); putLe32(p, 12, top)
        putLe32(p, 16, width); putLe32(p, 20, lines)
        p[24] = (if (color) 0x13 else 0x00).toByte()      // colour: pixel-interleaved RGB, grey: 0
        p[25] = 8                                         // 8 bit per channel
        p[26] = (if (!useAdf) 0 else if (req.source == ScanSource.ADF_DUPLEX) 2 else 1).toByte()
        p[27] = 0                                         // normal speed
        p[28] = lcount.toByte()
        p[29] = 0x02                                      // default gamma for grey/colour
        p[31] = 0x01                                      // automatic colour correction
        p[33] = 0x80.toByte()                             // threshold (unused: bilevel is done on the phone)
        if (!cmdSimple(FS, 'W'.code) || !cmdSimple(p)) throw ScanException(ScanException.Code.FAILED, "the scanner rejected the scan settings")

        waitWarmUp(cancelled, onStatus)
        if (useAdf && hasFeedCmd) cmdSimple(FEED_ADF)

        // FS G: start; 14 bytes = STX, status, block size, block count, last block size
        send(FS, 'G'.code)
        val g = recv(14, idleMs = 30_000, cancelled = cancelled)
        if ((g[0].toInt() and 0xFF) != STX) throw ScanException(ScanException.Code.FAILED, "unexpected reply to scan start")
        val gs = g[1].toInt() and 0xFF
        if (gs and STATUS_FER != 0) throw ScanException(ScanException.Code.FAILED, "scanner reports a fatal error")
        if (gs and STATUS_NOT_READY != 0) throw ScanException(ScanException.Code.BUSY, "scanner is in use on another interface")
        var blockLen = le32(g, 2).toInt()
        var blocks = le32(g, 6).toInt()
        val lastLen = le32(g, 10).toInt()
        if (lastLen != 0) blocks++
        if (blockLen == 0 && lastLen != 0) blockLen = lastLen
        if (blockLen < 0 || blocks <= 0 || blockLen > 16 * 1024 * 1024) throw ScanException(ScanException.Code.FAILED, "scanner announced an odd block layout ($blockLen x $blocks)")
        ScanLog.add("ESC/I scan: ${width}x$lines @ $dpi dpi, $blocks blocks of $blockLen")

        val enc = JpegStreamEncoder(width, lines, ch, dpi)
        val rowBuf = ByteArray(bytesPerLine)
        var rowFill = 0
        var rowsDone = 0
        val bw = req.color == ScanColor.MONO
        for (counter in 1..blocks) {
            val len = if (counter == blocks && lastLen != 0) lastLen else blockLen
            val data = recv(len + 1, idleMs = 30_000, cancelled = { cancelled().also { if (it) abortScan() } })
            val st = data[len].toInt() and 0xFF
            if (st and FSG_CANCEL_REQ != 0) { cmdCancel(); throw ScanException(ScanException.Code.CANCELLED, "cancelled at the scanner") }
            if (st and (FSG_FER or FSG_NOT_READY) != 0) throw ScanException(ScanException.Code.FAILED, "scanner error while reading (status ${"%02x".format(st)})")
            // data[0 until len] -> rows
            var o = 0
            while (o < len && rowsDone < lines) {
                val take = minOf(bytesPerLine - rowFill, len - o)
                System.arraycopy(data, o, rowBuf, rowFill, take)
                rowFill += take; o += take
                if (rowFill == bytesPerLine) {
                    if (bw) for (i in rowBuf.indices) rowBuf[i] = if ((rowBuf[i].toInt() and 0xFF) < 0x80) 0 else 0xFF.toByte()
                    enc.writeRows(rowBuf, 0, 1)
                    rowFill = 0; rowsDone++
                }
            }
            if (counter < blocks) {
                if (cancelled()) { abortScan(); throw ScanException(ScanException.Code.CANCELLED, "cancelled") }
                send(ACK)
            }
        }
        if (rowsDone < lines) ScanLog.add("ESC/I: scanner sent $rowsDone of $lines lines; rest padded white")
        return enc.finish()
    }

    private fun waitWarmUp(cancelled: () -> Boolean, onStatus: (String) -> Unit) {
        var tries = 0
        while (true) {
            if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
            val s = scannerStatus()
            if ((s[0].toInt() and FSF_MAIN_WU) == 0) return
            if (++tries > MAX_WARMUP_TRIES) throw ScanException(ScanException.Code.BUSY, "scanner stays in warm-up")
            onStatus("warming up")
            sleep(5_000)
        }
    }

    private fun cmdCancel() { runCatching { send(CAN); recv(1, idleMs = 2_000) } }

    /** Stops a running transfer: CAN, then throw away whatever is still in flight. */
    private fun abortScan() { runCatching { send(CAN); drain() } }

    companion object {
        private const val STX = 0x02
        private const val ACK = 0x06
        private const val NAK = 0x15
        private const val CAN = 0x18
        private const val ESC = 0x1B
        private const val FS = 0x1C
        private const val FORM_FEED = 0x0C
        private const val FEED_ADF = 0x19

        private const val STATUS_FER = 0x80
        private const val STATUS_NOT_READY = 0x40
        private const val STATUS_EXT_COMMANDS = 0x02
        private const val CAP1_NOTFBF = 0x40
        private const val CAP1_ADFS = 0x10
        private const val ADF_PE = 0x08
        private const val ADF_PJ = 0x04
        private const val ADF_OPN = 0x02
        private const val FSF_MAIN_WU = 0x02
        private const val FSG_FER = 0x80
        private const val FSG_NOT_READY = 0x40
        private const val FSG_CANCEL_REQ = 0x10
        private const val MAX_WARMUP_TRIES = 14

        private val STANDARD_DPI = listOf(75, 100, 150, 200, 300, 400, 600, 1200, 2400)
    }
}
