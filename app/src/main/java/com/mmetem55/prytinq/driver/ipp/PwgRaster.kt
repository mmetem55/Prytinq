package com.mmetem55.prytinq.driver.ipp

import java.io.OutputStream

/**
 * Writer for PWG Raster (PWG 5102.4, `image/pwg-raster`), the page format every Mopria/AirPrint-class printer accepts. Pages are 8-bit sRGB (3 bytes per
 * pixel) or sGray (1 byte), line-run-length compressed.
 */
class PwgRasterWriter(private val out: OutputStream) {

    private var started = false
    private var width = 0
    private var height = 0
    private var bpp = 3
    private var linesWritten = 0
    private var pendingLine: ByteArray? = null
    private var pendingRepeat = 0

    /** Writes the "RaS2" sync word once, before the first page. */
    private fun fileHeader() {
        if (started) return
        out.write(byteArrayOf('R'.code.toByte(), 'a'.code.toByte(), 'S'.code.toByte(), '2'.code.toByte()))
        started = true
    }

    /**
     * Starts a page of [widthPx]x[heightPx] pixels at [hres]x[vres] dpi. [pageWpt]/[pageHpt] is the sheet in points. [gray] selects 8-bit sGray instead of
     * sRGB. [quality] is the IPP print-quality (3/4/5) or 0.
     */
    fun startPage(widthPx: Int, heightPx: Int, hres: Int, vres: Int, pageWpt: Int, pageHpt: Int, gray: Boolean = false, quality: Int = 0, totalPages: Int = 0) {
        fileHeader()
        width = widthPx; height = heightPx; bpp = if (gray) 1 else 3; linesWritten = 0
        val h = ByteArray(1796)
        fun str(off: Int, s: String) { s.toByteArray(Charsets.ISO_8859_1).copyInto(h, off) }
        fun u32(off: Int, v: Int) { h[off] = (v ushr 24).toByte(); h[off + 1] = (v ushr 16).toByte(); h[off + 2] = (v ushr 8).toByte(); h[off + 3] = v.toByte() }
        str(0, "PwgRaster")
        u32(276, hres); u32(280, vres)                       // HWResolution
        u32(344, 0)                                          // Orientation: portrait
        u32(352, pageWpt); u32(356, pageHpt)                 // PageSize (points)
        u32(372, widthPx); u32(376, heightPx)
        u32(384, 8); u32(388, 8 * bpp); u32(392, widthPx * bpp)
        u32(396, 0)                                          // ColorOrder: chunked
        u32(400, if (gray) 18 else 19)                       // ColorSpace: sGray / sRGB
        u32(420, bpp)                                        // NumColors
        u32(452, totalPages)                                 // TotalPageCount
        u32(456, 1); u32(460, 1)                             // Cross/Feed transform
        u32(464, 0); u32(468, 0); u32(472, widthPx); u32(476, heightPx)  // ImageBox
        u32(480, 0xFFFFFF)                                   // AlternatePrimary: white
        u32(484, quality)                                    // PrintQuality
        out.write(h)
    }

    /** Appends [times] copies of [line] ([width]*bpp bytes: RGB or gray). */
    fun writeLine(line: ByteArray, times: Int = 1) {
        require(line.size == width * bpp) { "line must be ${width * bpp} bytes, got ${line.size}" }
        var remaining = times
        val p = pendingLine
        if (p != null && p.contentEquals(line)) {
            val room = 256 - pendingRepeat
            val take = minOf(room, remaining)
            pendingRepeat += take; remaining -= take
        }
        while (remaining > 0) {
            flushPending()
            val take = minOf(256, remaining)
            pendingLine = line.copyOf(); pendingRepeat = take; remaining -= take
        }
        linesWritten += times
    }

    /** Appends [times] white lines. */
    fun writeWhite(times: Int) {
        if (times <= 0) return
        writeLine(ByteArray(width * bpp) { 0xFF.toByte() }, times)
    }

    private fun flushPending() {
        val line = pendingLine ?: return
        out.write(pendingRepeat - 1)
        packLine(line)
        pendingLine = null; pendingRepeat = 0
    }

    private fun packLine(line: ByteArray) {
        val n = width
        var i = 0
        fun same(a: Int, b: Int): Boolean { for (k in 0 until bpp) if (line[a * bpp + k] != line[b * bpp + k]) return false; return true }
        while (i < n) {
            // run of identical pixels?
            var run = 1
            while (i + run < n && run < 128 && same(i, i + run)) run++
            if (run >= 2) {
                out.write(run - 1); out.write(line, i * bpp, bpp)
                i += run
            } else {
                // literal: pixels until the next run of >= 2 (max 128)
                var lit = 1
                while (i + lit < n && lit < 128 && !(i + lit + 1 < n && same(i + lit, i + lit + 1))) lit++
                if (lit == 1) { out.write(0); out.write(line, i * bpp, bpp) }
                else { out.write(257 - lit); out.write(line, i * bpp, lit * bpp) }
                i += lit
            }
        }
    }

    /** Ends the page; pads with white if fewer than [height] lines were written. */
    fun endPage() {
        if (linesWritten < height) writeWhite(height - linesWritten)
        flushPending()
    }
}
