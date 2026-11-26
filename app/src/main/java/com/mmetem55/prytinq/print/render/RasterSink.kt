package com.mmetem55.prytinq.print.render

import com.mmetem55.prytinq.driver.ipp.PwgRasterWriter

/** Receives the rasterized sheet row by row, in the imaging-area width, as BGR bytes. */
interface RasterSink {
    fun writeRow(bgr: ByteArray)
    /** [n] rows of pure white paper (cheap for every backend). */
    fun skipRows(n: Int)
}

/** PWG raster for IPP printers: the imaging rows are placed inside a full-sheet line (white margins around). */
class PwgSink(private val writer: PwgRasterWriter, fullWidthPx: Int, private val offsetX: Int, private val imageWidthPx: Int) : RasterSink {
    private val line = ByteArray(fullWidthPx * 3) { 0xFF.toByte() }
    override fun writeRow(bgr: ByteArray) {
        var s = 0
        var d = offsetX * 3
        for (x in 0 until imageWidthPx) {
            line[d] = bgr[s + 2]; line[d + 1] = bgr[s + 1]; line[d + 2] = bgr[s]
            s += 3; d += 3
        }
        writer.writeLine(line)
    }
    override fun skipRows(n: Int) = writer.writeWhite(n)
}

/** ESC/P-R (Epson driver): rows are placed inside a full-sheet line (white margins) and fed to the native session. */
class EscprRowSink(
    private val handle: Long, private val fullWidthPx: Int, private val offsetX: Int, private val imageWidthPx: Int, private val color: Boolean,
) : RasterSink {
    private val bpp = if (color) 3 else 1
    private val line = ByteArray(fullWidthPx * bpp) { 0xFF.toByte() }
    private val white = ByteArray(fullWidthPx * bpp) { 0xFF.toByte() }
    /** Lines handed to the driver so far on this page. */
    var rows = 0; private set

    private fun send(l: ByteArray) {
        check(com.mmetem55.prytinq.driver.epson.EscprNative.writeLine(handle, l) == 0) { "ESC/P-R WriteLine failed" }
        rows++
    }
    override fun writeRow(bgr: ByteArray) {
        var s = 0
        if (color) {
            var d = offsetX * 3
            for (x in 0 until imageWidthPx) { line[d] = bgr[s + 2]; line[d + 1] = bgr[s + 1]; line[d + 2] = bgr[s]; s += 3; d += 3 }
        } else {
            var d = offsetX
            for (x in 0 until imageWidthPx) { line[d++] = bgr[s]; s += 3 }
        }
        send(line)
    }
    override fun skipRows(n: Int) { repeat(n) { send(white) } }
    fun padTo(total: Int) { if (rows < total) skipRows(total - rows) }
    fun resetRows() { rows = 0 }
}

/**
 * ESC/POS raster (`GS v 0`) for Bluetooth receipt printers: rows are dithered to 1 bit (ordered 4x4), trailing white rows of a page are never sent, and
 * the paper is fed and cut after the page.
 */
class EscposSink(private val out: java.io.OutputStream, private val widthPx: Int) : RasterSink {
    private val widthBytes = (widthPx + 7) / 8
    private val strip = ArrayList<ByteArray>()
    private var pendingWhite = 0
    private var y = 0
    private val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    override fun writeRow(bgr: ByteArray) {
        val row = ByteArray(widthBytes)
        var any = false
        for (x in 0 until widthPx) {
            val g = bgr[x * 3].toInt() and 0xFF
            val threshold = (bayer[(y and 3) * 4 + (x and 3)] * 16 + 8)
            if (g < threshold) { row[x shr 3] = (row[x shr 3].toInt() or (0x80 shr (x and 7))).toByte(); any = true }
        }
        y++
        if (!any) { pendingWhite++; return }
        flushWhite()
        strip.add(row)
        if (strip.size >= STRIP) flushStrip()
    }

    override fun skipRows(n: Int) { pendingWhite += n; y += n }

    private fun flushWhite() {
        if (pendingWhite == 0) return
        flushStrip()
        // Emit the white gap as blank raster, in strips, so the page keeps its proportions.
        var left = pendingWhite
        val blank = ByteArray(widthBytes)
        while (left > 0) { val n = minOf(left, STRIP); strip.addAll(List(n) { blank }); flushStrip(); left -= n }
        pendingWhite = 0
    }

    private fun flushStrip() {
        if (strip.isEmpty()) return
        val h = strip.size
        out.write(byteArrayOf(0x1D, 0x76, 0x30, 0x00, (widthBytes and 0xFF).toByte(), (widthBytes shr 8).toByte(), (h and 0xFF).toByte(), (h shr 8).toByte()))
        for (r in strip) out.write(r)
        strip.clear()
    }

    /** End of a page: drop the trailing white, feed a little, and (after the last page) cut. */
    fun endPage(last: Boolean) {
        flushStrip(); pendingWhite = 0; y = 0
        out.write(byteArrayOf(0x1B, 0x64, if (last) 5 else 2))  // ESC d n: print and feed n lines
        if (last) out.write(byteArrayOf(0x1D, 0x56, 0x42, 0x00)) // GS V 66 0: feed and partial cut
    }

    private companion object { const val STRIP = 128 }
}
