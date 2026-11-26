package com.mmetem55.prytinq.scan.export

import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Streaming baseline JPEG encoder (JFIF, 8x8 blocks, no subsampling) for scanners that deliver raw pixel rows. Rows are fed as they arrive so a 600 dpi
 * A4 page never needs a full-size bitmap in memory; only 8 rows are held.
 */
class JpegStreamEncoder(val width: Int, val height: Int, val channels: Int, private val dpi: Int, quality: Int = 90) {

    private val out = ByteArrayOutputStream(maxOf(64 * 1024, width * height / 6))
    private val bandRows = 8
    private val band = ByteArray(width * channels * bandRows)
    private var bandFill = 0          // rows currently held in band
    private var rowsIn = 0
    private var finished = false

    private var bitBuf = 0
    private var bitCnt = 0
    private val dcPred = IntArray(3)

    private val qLuma: IntArray
    private val qChroma: IntArray
    private val dcL = HuffTable(DC_LUMA_BITS, DC_LUMA_VALS)
    private val acL = HuffTable(AC_LUMA_BITS, AC_LUMA_VALS)
    private val dcC = HuffTable(DC_CHROMA_BITS, DC_CHROMA_VALS)
    private val acC = HuffTable(AC_CHROMA_BITS, AC_CHROMA_VALS)

    init {
        require(channels == 1 || channels == 3) { "channels must be 1 or 3" }
        require(width in 1..65535 && height in 1..65535) { "bad size" }
        val q = quality.coerceIn(1, 100)
        val scale = if (q < 50) 5000 / q else 200 - q * 2
        fun scaled(base: IntArray) = IntArray(64) { ((base[it] * scale + 50) / 100).coerceIn(1, 255) }
        qLuma = scaled(BASE_LUMA)
        qChroma = scaled(BASE_CHROMA)
        writeHeader()
    }

    /** Feeds [count] whole rows (each width*channels bytes, top to bottom) starting at [off]. */
    fun writeRows(data: ByteArray, off: Int, count: Int) {
        check(!finished) { "finished" }
        val rowLen = width * channels
        var o = off
        var left = count
        while (left > 0 && rowsIn < height) {
            System.arraycopy(data, o, band, bandFill * rowLen, rowLen)
            o += rowLen; left--; rowsIn++; bandFill++
            if (bandFill == bandRows) { encodeBand(); bandFill = 0 }
        }
    }

    /** Pads any missing rows with white (a scan cut short still gives a valid image) and returns the JPEG. */
    fun finish(): ByteArray {
        if (finished) return out.toByteArray()
        val rowLen = width * channels
        if (rowsIn < height) {
            val white = ByteArray(rowLen) { 0xFF.toByte() }
            while (rowsIn < height) writeRows(white, 0, 1)
        }
        if (bandFill > 0) {   // bottom edge: repeat the last row (height was a multiple of 8 only by luck)
            val last = (bandFill - 1) * rowLen
            while (bandFill < bandRows) { System.arraycopy(band, last, band, bandFill * rowLen, rowLen); bandFill++ }
            encodeBand(); bandFill = 0
        }
        flushBits()
        out.write(0xFF); out.write(0xD9)
        finished = true
        return out.toByteArray()
    }

    // ---- header ---------------------------------------------------------------------------------------

    private fun w16(v: Int) { out.write(v shr 8); out.write(v and 0xFF) }

    private fun writeHeader() {
        out.write(0xFF); out.write(0xD8)
        // JFIF APP0 with the pixel density
        out.write(0xFF); out.write(0xE0); w16(16)
        out.write("JFIF".toByteArray()); out.write(0)
        out.write(1); out.write(1); out.write(1)   // version 1.01, units = dots per inch
        w16(dpi.coerceIn(1, 65535)); w16(dpi.coerceIn(1, 65535)); out.write(0); out.write(0)
        // DQT (zig-zag order, as stored)
        fun dqt(id: Int, t: IntArray) { out.write(0xFF); out.write(0xDB); w16(67); out.write(id); for (v in t) out.write(v) }
        dqt(0, qLuma)
        if (channels == 3) dqt(1, qChroma)
        // SOF0
        out.write(0xFF); out.write(0xC0); w16(8 + 3 * channels); out.write(8)
        w16(height); w16(width); out.write(channels)
        for (c in 0 until channels) { out.write(c + 1); out.write(0x11); out.write(if (c == 0) 0 else 1) }
        // DHT
        fun dht(cls: Int, id: Int, bits: IntArray, vals: IntArray) {
            out.write(0xFF); out.write(0xC4); w16(2 + 1 + 16 + vals.size); out.write((cls shl 4) or id)
            for (b in bits) out.write(b); for (v in vals) out.write(v)
        }
        dht(0, 0, DC_LUMA_BITS, DC_LUMA_VALS); dht(1, 0, AC_LUMA_BITS, AC_LUMA_VALS)
        if (channels == 3) { dht(0, 1, DC_CHROMA_BITS, DC_CHROMA_VALS); dht(1, 1, AC_CHROMA_BITS, AC_CHROMA_VALS) }
        // SOS
        out.write(0xFF); out.write(0xDA); w16(6 + 2 * channels); out.write(channels)
        for (c in 0 until channels) { out.write(c + 1); out.write(if (c == 0) 0x00 else 0x11) }
        out.write(0); out.write(63); out.write(0)
    }

    // ---- entropy coding ---------------------------------------------------------------------------------

    private class HuffTable(bits: IntArray, vals: IntArray) {
        val code = IntArray(256)
        val size = IntArray(256)
        init {
            var c = 0; var k = 0
            for (len in 1..16) {
                for (i in 0 until bits[len - 1]) { code[vals[k]] = c; size[vals[k]] = len; c++; k++ }
                c = c shl 1
            }
        }
    }

    private fun putBits(code: Int, len: Int) {
        if (len == 0) return
        bitBuf = (bitBuf shl len) or (code and ((1 shl len) - 1))
        bitCnt += len
        while (bitCnt >= 8) {
            val b = (bitBuf shr (bitCnt - 8)) and 0xFF
            out.write(b); if (b == 0xFF) out.write(0)
            bitCnt -= 8
        }
        bitBuf = bitBuf and ((1 shl bitCnt) - 1)
    }

    private fun flushBits() { if (bitCnt > 0) putBits(0x7F, 8 - bitCnt) }

    private val tmp = FloatArray(64)
    private val blk = IntArray(64)
    private val px = FloatArray(64)

    private fun encodeBand() {
        val rowLen = width * channels
        var bx = 0
        while (bx < width) {
            for (c in 0 until channels) {
                // gather an 8x8 block (edge columns are repeated)
                for (y in 0 until 8) {
                    val rowOff = y * rowLen
                    for (x in 0 until 8) {
                        val sx = minOf(bx + x, width - 1)
                        val p = rowOff + sx * channels
                        px[y * 8 + x] = if (channels == 1) {
                            (band[p].toInt() and 0xFF) - 128f
                        } else {
                            val r = band[p].toInt() and 0xFF; val g = band[p + 1].toInt() and 0xFF; val b = band[p + 2].toInt() and 0xFF
                            when (c) {
                                0 -> 0.299f * r + 0.587f * g + 0.114f * b - 128f
                                1 -> -0.168736f * r - 0.331264f * g + 0.5f * b
                                else -> 0.5f * r - 0.418688f * g - 0.081312f * b
                            }
                        }
                    }
                }
                dct(px)
                val q = if (c == 0) qLuma else qChroma
                for (i in 0 until 64) blk[i] = (px[ZIGZAG_NAT[i]] / q[i]).roundToInt()
                encodeBlock(c, if (c == 0) dcL else dcC, if (c == 0) acL else acC)
            }
            bx += 8
        }
    }

    private fun encodeBlock(c: Int, dc: HuffTable, ac: HuffTable) {
        val diff = blk[0] - dcPred[c]; dcPred[c] = blk[0]
        val dcBits = bitLen(diff)
        putBits(dc.code[dcBits], dc.size[dcBits])
        if (dcBits > 0) putBits(if (diff < 0) diff - 1 else diff, dcBits)
        var run = 0
        for (i in 1 until 64) {
            val v = blk[i]
            if (v == 0) { run++; continue }
            while (run > 15) { putBits(ac.code[0xF0], ac.size[0xF0]); run -= 16 }
            val n = bitLen(v)
            val sym = (run shl 4) or n
            putBits(ac.code[sym], ac.size[sym])
            putBits(if (v < 0) v - 1 else v, n)
            run = 0
        }
        if (run > 0) putBits(ac.code[0x00], ac.size[0x00])
    }

    private fun bitLen(v: Int): Int { var a = if (v < 0) -v else v; var n = 0; while (a != 0) { n++; a = a shr 1 }; return n }

    /** Separable 8x8 DCT-II in place (row-major). */
    private fun dct(d: FloatArray) {
        for (y in 0 until 8) for (u in 0 until 8) {
            var s = 0f
            for (x in 0 until 8) s += d[y * 8 + x] * COS[u * 8 + x]
            tmp[y * 8 + u] = s
        }
        for (u in 0 until 8) for (v in 0 until 8) {
            var s = 0f
            for (y in 0 until 8) s += tmp[y * 8 + u] * COS[v * 8 + y]
            d[v * 8 + u] = s
        }
    }

    companion object {
        /** COS[u*8+x] = c(u)/2 * cos((2x+1)u*pi/16), with c(0)=1/sqrt(2). */
        private val COS = FloatArray(64) { i ->
            val u = i / 8; val x = i % 8
            val cu = if (u == 0) (1.0 / sqrt(2.0)) else 1.0
            (cu / 2.0 * cos((2 * x + 1) * u * PI / 16.0)).toFloat()
        }

        /** Natural (row-major) index of the i-th zig-zag position. */
        private val ZIGZAG_NAT = IntArray(64).also { z ->
            var i = 0; var x = 0; var y = 0; var up = true
            while (i < 64) {
                z[i++] = y * 8 + x
                if (up) { if (x == 7) { y++; up = false } else if (y == 0) { x++; up = false } else { x++; y-- } }
                else { if (y == 7) { x++; up = true } else if (x == 0) { y++; up = true } else { x--; y++ } }
            }
        }

    private val BASE_LUMA = intArrayOf(
        16, 11, 12, 14, 12, 10, 16, 14, 13, 14, 18, 17, 16, 19, 24, 40,
        26, 24, 22, 22, 24, 49, 35, 37, 29, 40, 58, 51, 61, 60, 57, 51,
        56, 55, 64, 72, 92, 78, 64, 68, 87, 69, 55, 56, 80, 109, 81, 87,
        95, 98, 103, 104, 103, 62, 77, 113, 121, 112, 100, 120, 92, 101, 103, 99)
    private val BASE_CHROMA = intArrayOf(
        17, 18, 18, 24, 21, 24, 47, 26, 26, 47, 99, 66, 56, 66, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99)
    private val DC_LUMA_BITS = intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0)
    private val DC_LUMA_VALS = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)
    private val AC_LUMA_BITS = intArrayOf(0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 125)
    private val AC_LUMA_VALS = intArrayOf(
        1, 2, 3, 0, 4, 17, 5, 18, 33, 49, 65, 6, 19, 81, 97, 7,
        34, 113, 20, 50, 129, 145, 161, 8, 35, 66, 177, 193, 21, 82, 209, 240,
        36, 51, 98, 114, 130, 9, 10, 22, 23, 24, 25, 26, 37, 38, 39, 40,
        41, 42, 52, 53, 54, 55, 56, 57, 58, 67, 68, 69, 70, 71, 72, 73,
        74, 83, 84, 85, 86, 87, 88, 89, 90, 99, 100, 101, 102, 103, 104, 105,
        106, 115, 116, 117, 118, 119, 120, 121, 122, 131, 132, 133, 134, 135, 136, 137,
        138, 146, 147, 148, 149, 150, 151, 152, 153, 154, 162, 163, 164, 165, 166, 167,
        168, 169, 170, 178, 179, 180, 181, 182, 183, 184, 185, 186, 194, 195, 196, 197,
        198, 199, 200, 201, 202, 210, 211, 212, 213, 214, 215, 216, 217, 218, 225, 226,
        227, 228, 229, 230, 231, 232, 233, 234, 241, 242, 243, 244, 245, 246, 247, 248,
        249, 250)
    private val DC_CHROMA_BITS = intArrayOf(0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0)
    private val DC_CHROMA_VALS = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)
    private val AC_CHROMA_BITS = intArrayOf(0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 119)
    private val AC_CHROMA_VALS = intArrayOf(
        0, 1, 2, 3, 17, 4, 5, 33, 49, 6, 18, 65, 81, 7, 97, 113,
        19, 34, 50, 129, 8, 20, 66, 145, 161, 177, 193, 9, 35, 51, 82, 240,
        21, 98, 114, 209, 10, 22, 36, 52, 225, 37, 241, 23, 24, 25, 26, 38,
        39, 40, 41, 42, 53, 54, 55, 56, 57, 58, 67, 68, 69, 70, 71, 72,
        73, 74, 83, 84, 85, 86, 87, 88, 89, 90, 99, 100, 101, 102, 103, 104,
        105, 106, 115, 116, 117, 118, 119, 120, 121, 122, 130, 131, 132, 133, 134, 135,
        136, 137, 138, 146, 147, 148, 149, 150, 151, 152, 153, 154, 162, 163, 164, 165,
        166, 167, 168, 169, 170, 178, 179, 180, 181, 182, 183, 184, 185, 186, 194, 195,
        196, 197, 198, 199, 200, 201, 202, 210, 211, 212, 213, 214, 215, 216, 217, 218,
        226, 227, 228, 229, 230, 231, 232, 233, 234, 242, 243, 244, 245, 246, 247, 248,
        249, 250)
    }
}
