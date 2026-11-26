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
 * Scanning with old HP multifunction printers (OfficeJet, PSC, early Photosmart, Deskjet F2xx/F4xx ...), whose scanner
 * speaks HP's SCL command language over the MLC or IEEE 1284.4 transport of [HpMux].
 *
 * Ported from HPLIP's SANE backend (scan/sane/scl.c, sclpml.c and mfpdtf.c, MIT licence): reset, device lock, the
 * capability inquiries of setSCLParams(), the option programming of hpaioProgramOptions(), "scan window" start and
 * the MFPDTF block parser. Differences from HPLIP, all on purpose:
 *  - images always travel uncompressed (HPLIP prefers the scanner's own JPEG, which needs HP's colour pipeline), so
 *    resolution is limited to 600 dpi; lineart is scanned as grey and thresholded on the phone;
 *  - duplex feeders (they need the PML channel) are not offered, the feeder works single-sided;
 *  - OfficeJet Pro 1150/1170 (colour map and gamma tables) and the PML-class scanners (LaserJet, OfficeJet 300..700,
 *    T series) are reported as unsupported.
 *
 * Not yet used against a real scanner: the host test runs it against an emulator written from the same HPLIP source,
 * which proves the framing and the image path, not the device's behaviour.
 *
 * @param model the generalised model name from the IEEE-1284 id (HPLIP's hpmud_get_model), e.g. "psc_750"
 * @param scanSrc models.dat scan-src bits: 1 flatbed, 2 document feeder
 * @param openMux creates a fresh multiplexed transport for one session (every call opens and closes the device, like HPLIP)
 */
class HpSclBackend(
    private val model: String,
    private val scanSrc: Int,
    private val openMux: (cancelled: () -> Boolean) -> HpMux,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) : ScannerBackend {

    override val protocol = ScanProtocol.SCL

    /** What setSCLParams() learned. */
    private class Info(
        val deviceModel: String,
        val unit: Int,                 // device pixels per inch used for positions and extents (normally 300)
        val mfpdtf: Boolean,
        val minRes: Int, val maxRes: Int,
        val adf: Boolean, val minResAdf: Int, val maxResAdf: Int,
        val flatbed: Boolean,
        val maxX: Int, val maxY: Int,  // in [unit]
    )

    @Volatile private var info: Info? = null

    // ---- sessions --------------------------------------------------------------------------------------------------

    private fun <T> session(cancelled: () -> Boolean, block: (SclSession) -> T): T {
        val mux = openMux(cancelled)
        try {
            val ch = try { mux.open("HP-SCAN", HpMux.SCAN_SOCKET) } catch (e: ScanException) {
                throw e
            } catch (e: HpMuxException) {
                throw ScanException(ScanException.Code.FAILED, "the scanner channel could not be opened: ${e.message}")
            } catch (e: IOException) {
                throw ScanException(ScanException.Code.FAILED, "the scanner channel could not be opened: ${e.message}")
            }
            val s = SclSession(ch, cancelled)
            try {
                s.send("\u001BE")             // reset, as hpaioResetScanner() does
                sleep(1_000)                  // "delay for embedded jetdirect scl scanners"
                return block(s)
            } catch (e: ScanException) {
                throw e
            } catch (e: IOException) {
                throw ScanException(ScanException.Code.FAILED, e.message ?: "scanner io error")
            } finally {
                runCatching { s.send("\u001BE") }    // end of job: reset
            }
        } finally {
            runCatching { mux.close() }
        }
    }

    // ---- capabilities ------------------------------------------------------------------------------------------------

    override fun capabilities(): ScanCaps {
        if (isPmlModel(model)) throw ScanException(ScanException.Code.UNSUPPORTED, "this scanner uses HP's PML command set, which is not supported")
        val i = session({ false }) { probe(it) }
        info = i
        return toCaps(i)
    }

    private fun probe(s: SclSession): Info {
        s.clearErrors()

        val m11 = s.inquire('E', INQ_HP_MODEL_11)
        val m12 = s.inquire('E', INQ_HP_MODEL_12)
        val d11 = m11?.text().orEmpty()
        val d12 = m12?.text().orEmpty()
        ScanLog.add("SCL model11='$d11' model12='$d12'")
        val is1150 = m11 != null && m12 == null
        if (is1150 || d12 == "5400A")
            throw ScanException(ScanException.Code.UNSUPPORTED, "OfficeJet Pro 1150/1170 scanners need HP colour tables that are not ported")
        val deviceModel = when (d12) {
            "5500A" -> "OfficeJet R"; "5600A" -> "OfficeJet G"; "5700A" -> "OfficeJet K"
            "5800A" -> "OfficeJet D"; "5900A" -> "OfficeJet 6100"; else -> if (m11 != null || m12 != null) "OfficeJet" else model
        }

        val unit = s.inquire('E', INQ_DEVICE_PIXELS_PER_INCH)?.value?.takeIf { it in 75..2400 } ?: 300

        // is MFPDTF supported?
        s.clearErrors()
        s.cmd('m', 'S', 2)
        val mfpdtf = s.currentError() == null
        if (!mfpdtf) ScanLog.add("SCL: scanner does not support MFPDTF, using the plain data stream")

        fun range(l2: Char, l1: Char, l2c: Char, add: Int = 0): Int = s.inquire(l2, code(l1, l2c) + add)?.value ?: 0
        val minRes = maxOf(range('L', 'a', 'R'), range('L', 'a', 'S'))
        val maxRes = range('H', 'a', 'R').let { x -> range('H', 'a', 'S').let { y -> if (x == 0) y else if (y == 0) x else minOf(x, y) } }

        val adfCap = s.inquire('E', INQ_ADF_CAPABILITY)?.value ?: 0
        var minResAdf = 0
        var maxResAdf = 0
        if (adfCap != 0) {
            minResAdf = maxOf(range('L', 'a', 'R', 2000), range('L', 'a', 'S', 2000))
            val x = range('H', 'a', 'R', 2000); val y = range('H', 'a', 'S', 2000)
            maxResAdf = if (x == 0) y else if (y == 0) x else minOf(x, y)
        }

        val maxX = s.inquire('H', code('f', 'P'))?.value ?: 0
        val maxY = s.inquire('H', code('f', 'Q'))?.value ?: 0
        ScanLog.add("SCL caps: unit=$unit res=$minRes..$maxRes adf=$adfCap ($minResAdf..$maxResAdf) extent=${maxX}x$maxY mfpdtf=$mfpdtf")
        if (maxRes <= 0 || maxX <= 0 || maxY <= 0)
            throw ScanException(ScanException.Code.UNSUPPORTED, "the scanner reports no usable scan area")
        return Info(deviceModel, unit, mfpdtf, minRes, maxRes, adfCap != 0, minResAdf, maxResAdf, scanSrc and 1 != 0 || (scanSrc == 0 && adfCap == 0), maxX, maxY)
    }

    private fun toCaps(i: Info): ScanCaps {
        fun dpis(min: Int, max: Int): List<Int> {
            val hi = minOf(max, MAX_DPI)
            return STANDARD_DPI.filter { it in maxOf(min, 1)..hi }.ifEmpty { listOf(hi.coerceAtLeast(maxOf(min, 1))) }
        }
        fun to300(v: Int) = (v.toLong() * 300 / i.unit).toInt()
        val colors = setOf(ScanColor.COLOR, ScanColor.GRAY, ScanColor.MONO)
        val list = ArrayList<ScanSourceCaps>()
        if (i.flatbed) list += ScanSourceCaps(ScanSource.PLATEN, 16, 16, to300(i.maxX), to300(i.maxY), dpis(i.minRes, i.maxRes), colors)
        if (i.adf) list += ScanSourceCaps(ScanSource.ADF, 16, 16, to300(i.maxX), to300(i.maxY), dpis(i.minResAdf, i.maxResAdf), colors)
        if (list.isEmpty()) throw ScanException(ScanException.Code.UNSUPPORTED, "the scanner reports no input")
        return ScanCaps(ScanProtocol.SCL, i.deviceModel, list)
    }

    // ---- scanning ------------------------------------------------------------------------------------------------------

    override fun scan(req: ScanRequest, cancelled: () -> Boolean, onStatus: (String) -> Unit, onPage: (ByteArray) -> Unit) {
        val known = info ?: run { capabilities(); info!! }
        if (isPmlModel(model)) throw ScanException(ScanException.Code.UNSUPPORTED, "this scanner uses HP's PML command set, which is not supported")
        val adf = req.source != ScanSource.PLATEN
        if (adf && !known.adf) throw ScanException(ScanException.Code.UNSUPPORTED, "no document feeder")
        session(cancelled) { s ->
            onStatus("scanning")
            lockDevice(s)
            var pages = 0
            while (true) {
                if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
                if (adf) {
                    val loaded = s.inquire('E', INQ_ADF_DOCUMENT_LOADED)?.value ?: 0
                    if (loaded == 0) { if (pages == 0) throw ScanException(ScanException.Code.NO_DOCS, "no paper in the feeder") else break }
                    s.clearErrors()
                    s.cmd('u', 'X', 0)           // change document (simplex): pulls the next sheet onto the glass
                    s.errorToException()
                }
                onPage(scanOnePage(s, known, req, adf, cancelled))
                pages++
                if (!adf) break
            }
        }
    }

    /** Reserves the scanner (HPLIP hpaioConnPrepareScan): lock, then wait until it reports a session id. */
    private fun lockDevice(s: SclSession) {
        s.cmd('f', 'H', 1)
        s.cmd('f', 'I', 0)
        var i = 0
        while (true) {
            val a = s.inquire('E', INQ_SESSION_ID) ?: throw ScanException(ScanException.Code.FAILED, "the scanner does not report a session id")
            val locked = if (a.binary) a.data.any { it != '0'.code.toByte() } else a.value != 0
            if (locked) return
            if (i++ >= LOCK_RETRIES) throw ScanException(ScanException.Code.BUSY, "the scanner is in use")
            sleep(1_000)
        }
    }

    private fun scanOnePage(s: SclSession, i: Info, req: ScanRequest, adf: Boolean, cancelled: () -> Boolean): ByteArray {
        val color = req.color == ScanColor.COLOR
        val ch = if (color) 3 else 1
        val dpi = req.dpi.coerceIn(maxOf(if (adf) i.minResAdf else i.minRes, 1), minOf(if (adf) i.maxResAdf else i.maxRes, MAX_DPI))

        fun unitOf(v300: Int) = ((v300.toLong() * i.unit + 150) / 300).toInt()
        val x0 = unitOf(req.xOffset).coerceIn(0, i.maxX - 1)
        val y0 = unitOf(req.yOffset).coerceIn(0, i.maxY - 1)
        val w = unitOf(req.width).coerceIn(1, i.maxX - x0)
        val h = unitOf(req.height).coerceIn(1, i.maxY - y0)

        // hpaioProgramOptions()
        s.cmd('a', 'T', if (color) DATA_TYPE_COLOR else DATA_TYPE_GRAY)
        s.cmd('a', 'G', if (color) 24 else 8)
        s.cmd('m', 'S', if (i.mfpdtf) 2 else 0)
        s.cmd('a', 'C', 0)                  // no compression
        s.cmd('m', 'Q', 10)                 // JPEG factor: sent by HPLIP in every case, ignored without JPEG
        s.cmd('a', 'R', dpi)
        s.cmd('a', 'S', dpi)
        s.cmd('f', 'X', x0)
        s.cmd('f', 'Y', y0)
        s.cmd('f', 'P', w)
        s.cmd('f', 'Q', h)
        s.cmd('a', 'K', 0)                  // contrast
        s.cmd('a', 'L', 0)                  // brightness

        val lines = s.inquire('E', INQ_NUMBER_OF_SCAN_LINES)?.value ?: -1
        val pixelsPerLine = s.inquire('E', INQ_PIXELS_PER_SCAN_LINE)?.value ?: -1
        val bytesPerLine = s.inquire('E', INQ_BYTES_PER_SCAN_LINE)?.value ?: -1
        val estWidth = (w.toLong() * dpi / i.unit).toInt().coerceAtLeast(1)
        val estLines = (h.toLong() * dpi / i.unit).toInt().coerceAtLeast(1)
        val width = if (pixelsPerLine > 0) pixelsPerLine else estWidth
        val height = if (lines > 0) lines else estLines
        ScanLog.add("SCL scan: ${width}x$height at $dpi dpi, device bytes/line=$bytesPerLine, ${if (i.mfpdtf) "MFPDTF" else "plain"}")

        s.clearErrors()
        s.cmd('f', 'S', 0)                  // scan window: start

        val rowLen = width * ch
        val mono = req.color == ScanColor.MONO
        if (width > 65535 || height > 65535 || width.toLong() * height > 400_000_000L)
            throw ScanException(ScanException.Code.FAILED, "scan too large")

        val reader = if (i.mfpdtf) MfpdtfReader(s.channel, STREAM_TIMEOUT_MS, cancelled) else null
        if (reader != null) {
            try { reader.prime() } catch (e: IOException) { throw scanFailure(s, e) }
            if (reader.ended) throw scanFailure(s, IOException("the scanner sent no image data"))
            if (reader.pixelsPerRow > 0 && reader.pixelsPerRow != width) {
                ScanLog.add("SCL: start-of-page record says ${reader.pixelsPerRow} pixels per row, inquiry said $width")
            }
        }

        val enc = JpegStreamEncoder(width, height, ch, dpi)
        val row = ByteArray(rowLen)
        var fill = 0
        var rowsDone = 0
        val chunk = ByteArray(HpMux.BUFFER)
        try {
            while (rowsDone < height) {
                if (cancelled()) { runCatching { s.send("\u001BE") }; throw ScanException(ScanException.Code.CANCELLED, "cancelled") }
                val n = if (reader != null) reader.read(chunk, 0, chunk.size) else readPlain(s, chunk, minOf(chunk.size.toLong(), (rowLen.toLong() * (height - rowsDone) - fill)).toInt())
                if (n <= 0) break
                var o = 0
                while (o < n && rowsDone < height) {
                    val take = minOf(rowLen - fill, n - o)
                    System.arraycopy(chunk, o, row, fill, take)
                    fill += take; o += take
                    if (fill == rowLen) {
                        if (mono) for (k in row.indices) row[k] = if ((row[k].toInt() and 0xFF) < 0x80) 0 else 0xFF.toByte()
                        enc.writeRows(row, 0, 1)
                        fill = 0; rowsDone++
                    }
                }
            }
        } catch (e: ScanException) {
            throw e
        } catch (e: IOException) {
            // HPLIP shows whatever arrived when the scanner goes quiet at the end ("OJ F380 can time out after the last scan")
            if (rowsDone == 0) throw scanFailure(s, e)
            ScanLog.add("SCL: data stream ended early after $rowsDone of $height rows: ${e.message}")
        }
        if (rowsDone < height) ScanLog.add("SCL: scanner sent $rowsDone of $height lines; the rest is padded white")
        if (rowsDone == 0) throw scanFailure(s, IOException("the scanner sent no image data"))
        // all rows are in: read up to the end-of-page record so nothing is left in the pipe for the next sheet's inquiries
        if (reader != null && rowsDone >= height && !reader.ended) {
            try { reader.drain(chunk) } catch (e: IOException) { ScanLog.add("SCL: end of page not seen: ${e.message}") }
        }
        return enc.finish()
    }

    /** The plain (non-MFPDTF) data stream: exactly the announced number of bytes. */
    private fun readPlain(s: SclSession, buf: ByteArray, want: Int): Int {
        if (want <= 0) return 0
        val r = s.channel.read(buf, 0, minOf(want, buf.size), STREAM_TIMEOUT_MS)
        if (r < 0) throw IOException("scanner disconnected")
        if (r == 0) throw IOException("the scanner stopped sending data")
        return r
    }

    /** Turns a transport failure during a scan into the scanner's own explanation when it has one on its error stack. */
    private fun scanFailure(s: SclSession, e: IOException): ScanException {
        val reported = runCatching { s.errorException() }.getOrNull()
        return reported ?: ScanException(ScanException.Code.FAILED, e.message ?: "scan failed")
    }

    // ---- SCL session ----------------------------------------------------------------------------------------------------

    /** An answer to an SCL inquiry: a number, optionally followed by that many bytes of binary data. */
    private class SclAnswer(val value: Int, val data: ByteArray, val binary: Boolean) {
        fun text() = String(data, Charsets.ISO_8859_1).trim { it <= ' ' || it == '\u0000' }
    }

    private class SclSession(val channel: HpChannel, private val cancelled: () -> Boolean) {
        fun send(s: String) {
            val b = s.toByteArray(Charsets.ISO_8859_1)
            channel.write(b, 0, b.size)
        }

        fun cmd(l1: Char, l2: Char, param: Int) = send("\u001B*$l1$param$l2")

        fun clearErrors() = send("\u001B*oE")

        /** HPLIP SclChannelRead(isSclResponse=1): keeps reading while a binary answer ("...W<n>") is still incomplete. */
        private fun readReply(): ByteArray {
            val buf = ByteArray(LEN_SCL_BUFFER)
            var countup = 0
            var countdown = LEN_SCL_BUFFER
            while (true) {
                if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
                val len = channel.read(buf, countup, countdown, REPLY_TIMEOUT_MS)
                if (len <= 0) break
                countup += len
                countdown = partialReply(buf, countup)
                if (countup + countdown > LEN_SCL_BUFFER) countdown = LEN_SCL_BUFFER - countup
                if (countdown <= 0) break
            }
            return buf.copyOf(countup)
        }

        /** HPLIP SclBufferIsPartialReply(): how many bytes of a binary answer are still missing (0 = complete or not binary). */
        private fun partialReply(d: ByteArray, n: Int): Int {
            var i = 0
            if (i >= n || d[i++].toInt() != 27) return 0
            if (i >= n || d[i++].toInt() != '*'.code) return 0
            if (i >= n || d[i++].toInt() != 's'.code) return 0
            while (true) { if (i >= n) return 0; if (d[i] - '0'.code.toByte() !in 0..9) break; i++ }
            val letter = d[i++].toInt()
            if (letter < 'a'.code || letter > 'z'.code) return 0
            var value = 0
            while (true) {
                if (i >= n) return 0
                val digit = d[i] - '0'.code.toByte()
                if (digit !in 0..9) break
                i++
                value = value * 10 + digit
            }
            if (i >= n) return 0
            if (d[i++].toInt() != 'W'.code) return 0
            return (i + value - n).coerceAtLeast(0)
        }

        /** HPLIP SclInquire(): null when the scanner answers "N" (command or parameter not supported). */
        fun inquire(l2: Char, param: Int): SclAnswer? {
            send("\u001B*s$param$l2")
            var expectedChar = l2.code - 'A'.code + 'a'.code - 1
            if (expectedChar == 'q'.code) expectedChar--
            val expected = "\u001B*s$param${expectedChar.toChar()}".toByteArray(Charsets.ISO_8859_1)
            val resp = readReply()
            if (resp.size <= expected.size || !resp.copyOf(expected.size).contentEquals(expected))
                throw IOException("invalid SCL answer to inquiry $l2 $param (${resp.size} bytes)")
            var p = expected.size
            if (resp[p].toInt() == 'N'.code) return null
            var neg = false
            if (resp[p].toInt() == '-'.code) { neg = true; p++ } else if (resp[p].toInt() == '+'.code) p++
            val digitsStart = p
            var value = 0L
            while (p < resp.size && resp[p] - '0'.code.toByte() in 0..9) { value = value * 10 + (resp[p] - '0'.code.toByte()); p++ }
            if (p == digitsStart || p >= resp.size) throw IOException("invalid SCL integer answer to inquiry $l2 $param")
            val v = (if (neg) -value else value).toInt()
            return when (resp[p].toInt().toChar()) {
                'V' -> SclAnswer(v, ByteArray(0), false)
                'W' -> {
                    val data = resp.copyOfRange(p + 1, resp.size)
                    if (data.size != v) throw IOException("invalid SCL binary answer to inquiry $l2 $param: ${data.size} bytes for a length of $v")
                    SclAnswer(v, data, true)
                }
                else -> throw IOException("invalid SCL answer to inquiry $l2 $param: unexpected '${resp[p].toInt().toChar()}'")
            }
        }

        /** The scanner's current error number, or null when its error stack is empty. */
        fun currentError(): Int? = inquire('E', INQ_CURRENT_ERROR)?.value

        /** [currentError] translated like HPLIP's hpaioScannerToSaneError(). */
        fun errorException(): ScanException? {
            val e = currentError() ?: return null
            ScanLog.add("SCL error $e")
            return when (e) {
                ERR_UNRECOGNIZED_COMMAND, ERR_PARAMETER_ERROR -> ScanException(ScanException.Code.UNSUPPORTED, "the scanner does not accept these settings (error $e)")
                ERR_CANCELLED -> ScanException(ScanException.Code.CANCELLED, "cancelled at the scanner")
                ERR_PEN_DOOR_OPEN -> ScanException(ScanException.Code.COVER_OPEN, "cover open")
                ERR_SCANNER_HEAD_LOCKED, ERR_ADF_PAPER_JAM, ERR_HOME_POSITION_MISSING, ERR_ORIGINAL_ON_GLASS ->
                    ScanException(ScanException.Code.JAM, "paper jam or scanner head locked (error $e)")
                ERR_PAPER_NOT_LOADED -> ScanException(ScanException.Code.NO_DOCS, "no paper in the feeder")
                else -> ScanException(ScanException.Code.FAILED, "scanner error $e")
            }
        }

        fun errorToException() { errorException()?.let { throw it } }
    }

    // ---- MFPDTF ------------------------------------------------------------------------------------------------------------

    /**
     * Reads HP's MFPDTF stream (HPLIP mfpdtf.c): blocks with an 8-byte fixed header (block length, header length, data type, page flags), inside them
     * records: start of page (35 bytes), raster data (3-byte header with a byte count) and end of page.
     */
    private class MfpdtfReader(private val ch: HpChannel, private var timeoutMs: Int, private val cancelled: () -> Boolean) {
        var pixelsPerRow = -1
        var bitsPerPixel = -1
        var rowsThisPage = -1
        var encoding = -1
        var ended = false
        private var blockLeft = 0
        private var rasterLeft = 0

        private fun readExact(b: ByteArray, off: Int, n: Int) {
            var t = 0
            while (t < n) {
                if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
                val r = ch.read(b, off + t, minOf(n - t, HpMux.BUFFER), timeoutMs)
                if (r <= 0) throw IOException("the scanner stopped sending data")
                t += r
            }
        }

        private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        private fun le32(b: ByteArray, o: Int) = le16(b, o) or (le16(b, o + 2) shl 16)

        private fun newBlock() {
            val h = ByteArray(8)
            readExact(h, 0, 8)
            val blockLength = le32(h, 0)
            val headerLength = le16(h, 4)
            val dataType = h[6].toInt() and 0xFF
            if (dataType != DT_SCAN) throw IOException("invalid MFPDTF data type $dataType")
            if (blockLength < 8 || blockLength > 64 * 1024 * 1024 || headerLength < 8 || headerLength > blockLength)
                throw IOException("invalid MFPDTF block (length $blockLength, header $headerLength)")
            blockLeft = blockLength - 8
            val variant = headerLength - 8
            if (variant > 0) { readExact(ByteArray(variant), 0, variant); blockLeft -= variant }
        }

        /** Advances to the first raster record (or the end of the page). */
        fun prime() { while (!ended && rasterLeft <= 0) step() }

        private fun step() {
            if (blockLeft <= 0) { newBlock(); return }
            val id = ByteArray(1)
            readExact(id, 0, 1); blockLeft--
            when (id[0].toInt() and 0xFF) {
                ID_RASTER_DATA -> {
                    val h = ByteArray(3)
                    readExact(h, 0, 3); blockLeft -= 3
                    rasterLeft = minOf(le16(h, 1), blockLeft.coerceAtLeast(0))
                }
                ID_START_PAGE -> {
                    val r = ByteArray(35)
                    readExact(r, 0, 35); blockLeft -= 35
                    encoding = r[0].toInt() and 0xFF
                    pixelsPerRow = le16(r, 3); bitsPerPixel = le16(r, 5); rowsThisPage = le32(r, 7)
                }
                ID_END_PAGE -> {
                    readExact(ByteArray(11), 0, 11); blockLeft -= 11
                    ended = true
                }
                else -> throw IOException("invalid MFPDTF record id ${id[0].toInt() and 0xFF}")
            }
        }

        /** Throws away what is left of the page (the scanner pads it, then sends the end-of-page record). */
        fun drain(scratch: ByteArray) {
            timeoutMs = DRAIN_TIMEOUT_MS
            while (read(scratch, 0, scratch.size) > 0) { /* discard */ }
        }

        /** Raster bytes of the page; 0 once the end-of-page record has been seen. */
        fun read(buf: ByteArray, off: Int, len: Int): Int {
            while (true) {
                if (rasterLeft > 0) {
                    val n = minOf(len, rasterLeft, blockLeft)
                    if (n <= 0) throw IOException("MFPDTF raster record overruns its block")
                    readExact(buf, off, n)
                    rasterLeft -= n; blockLeft -= n
                    return n
                }
                if (ended) return 0
                step()
            }
        }
    }

    companion object {
        private const val LEN_SCL_BUFFER = 256
        private const val REPLY_TIMEOUT_MS = 45_000
        private const val STREAM_TIMEOUT_MS = 45_000
        private const val DRAIN_TIMEOUT_MS = 5_000
        private const val LOCK_RETRIES = 4
        private const val MAX_DPI = 600       // images are fetched uncompressed
        private val STANDARD_DPI = listOf(50, 75, 100, 150, 200, 300, 600)

        private const val DT_SCAN = 2
        private const val ID_START_PAGE = 0
        private const val ID_RASTER_DATA = 1
        private const val ID_END_PAGE = 2

        private const val DATA_TYPE_GRAY = 4
        private const val DATA_TYPE_COLOR = 5

        private const val INQ_HP_MODEL_11 = 18
        private const val INQ_HP_MODEL_12 = 19
        private const val INQ_ADF_CAPABILITY = 24
        private const val INQ_ADF_DOCUMENT_LOADED = 25
        private const val INQ_CURRENT_ERROR = 259
        private const val INQ_SESSION_ID = 505
        private const val INQ_PIXELS_PER_SCAN_LINE = 1024
        private const val INQ_BYTES_PER_SCAN_LINE = 1025
        private const val INQ_NUMBER_OF_SCAN_LINES = 1026
        private const val INQ_DEVICE_PIXELS_PER_INCH = 1028

        private const val ERR_UNRECOGNIZED_COMMAND = 1
        private const val ERR_PARAMETER_ERROR = 2
        private const val ERR_SCANNER_HEAD_LOCKED = 501
        private const val ERR_CANCELLED = 502
        private const val ERR_PEN_DOOR_OPEN = 503
        private const val ERR_ADF_PAPER_JAM = 1024
        private const val ERR_HOME_POSITION_MISSING = 1025
        private const val ERR_PAPER_NOT_LOADED = 1026
        private const val ERR_ORIGINAL_ON_GLASS = 1027

        /** HPLIP's SCL_CMD(a, b): the numeric id of a two-letter SCL command, used as the parameter of min/max inquiries. */
        fun code(l1: Char, l2: Char): Int = (('*'.code - '!'.code + 1) shl 10) + ((l1.code - '`'.code + 1) shl 5) + (l2.code - '@'.code + 1)

        /** hpmud_get_model(): the model of an IEEE-1284 id with spaces and slashes turned into underscores. */
        fun generalizeModel(deviceId: String): String {
            val at = deviceId.indexOf("MDL:").let { if (it >= 0) it + 4 else deviceId.indexOf("MODEL:").let { m -> if (m >= 0) m + 6 else return "" } }
            val raw = deviceId.substring(at).substringBefore(';').trimStart(' ')
            val sb = StringBuilder()
            var dd = false
            for (c in raw) {
                if (c == ' ' || c == '/') { if (!dd) { sb.append('_'); dd = true } } else { sb.append(c); dd = false }
            }
            return sb.toString().trimEnd('_')
        }

        private val PML_MODELS = setOf(
            "officejet", "officejet_lx", "officejet_series_300", "officejet_series_500", "all-in-one_ijp-v100",
            "officejet_series_600", "printer/scanner/copier_300", "officejet_series_700", "officejet_t_series",
        )

        /** HPLIP decides SCL versus PML from the model string (sclpml.c filldata()); PML scanners are not supported here. */
        fun isPmlModel(model: String): Boolean {
            val m = model.lowercase()
            return m.contains("laserjet") || m in PML_MODELS
        }
    }
}
