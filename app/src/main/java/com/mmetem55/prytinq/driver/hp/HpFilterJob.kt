package com.mmetem55.prytinq.driver.hp

import com.mmetem55.prytinq.print.render.RasterSink
import com.mmetem55.prytinq.driver.common.CupsHeader
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Converts the renderer's BGR rows into the page's CUPS color space: RGB (cs 1), RGBW (cs 17: HP's "KRGB", black separated out), 1-bit black (cs 3, bpc
 * 1, ordered dither) and 8-bit gray / black. These are the formats HPLIP's hpcups classes ask for.
 */
class CupsRowEncoder(private val cs: Int, private val bpc: Int, private val width: Int, val bytesPerLine: Int) {
    private var y = 0

    init {
        val ok = (cs == 1 && bpc == 8) || (cs == 17 && bpc == 8) || (cs == 3 && (bpc == 1 || bpc == 8)) || (cs == 0 && bpc == 8)
        if (!ok) throw IOException("hp_colorspace_unsupported:$cs/$bpc")
    }

    fun reset() { y = 0 }

    /** Value of a white pixel row in this color space, [bytesPerLine] long. */
    fun fillWhite(out: ByteArray, off: Int) {
        when {
            cs == 1 || cs == 17 || cs == 0 -> java.util.Arrays.fill(out, off, off + bytesPerLine, 0xFF.toByte())
            else -> java.util.Arrays.fill(out, off, off + bytesPerLine, 0)   // K: 0 = no ink
        }
    }

    /** Encodes one BGR row (3 bytes per pixel, [width] pixels) into [out] at [off]. */
    fun encode(bgr: ByteArray, out: ByteArray, off: Int) {
        when (cs) {
            1 -> { var s = 0; var d = off; for (x in 0 until width) { out[d] = bgr[s + 2]; out[d + 1] = bgr[s + 1]; out[d + 2] = bgr[s]; s += 3; d += 3 } }
            17 -> {
                var s = 0; var d = off
                for (x in 0 until width) {
                    val b = bgr[s].toInt() and 0xFF; val g = bgr[s + 1].toInt() and 0xFF; val r = bgr[s + 2].toInt() and 0xFF
                    s += 3
                    val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
                    val a = 255 - mx; val c = 255 - mn
                    val k = if (c == 0) 0 else a * a * a / (c * c)          // exactly cups-filters' RGBW black separation (verified on 1416 colors)
                    out[d] = minOf(255, r + k).toByte(); out[d + 1] = minOf(255, g + k).toByte(); out[d + 2] = minOf(255, b + k).toByte(); out[d + 3] = (255 - k).toByte()
                    d += 4
                }
            }
            0 -> { var s = 0; for (x in 0 until width) { out[off + x] = lum(bgr, s).toByte(); s += 3 } }
            3 -> if (bpc == 8) { var s = 0; for (x in 0 until width) { out[off + x] = (255 - lum(bgr, s)).toByte(); s += 3 } }
                 else {
                     java.util.Arrays.fill(out, off, off + bytesPerLine, 0)
                     val row = (y and 7) * 8
                     var s = 0
                     for (x in 0 until width) {
                         if (lum(bgr, s) < BAYER[row + (x and 7)]) out[off + (x shr 3)] = (out[off + (x shr 3)].toInt() or (0x80 shr (x and 7))).toByte()
                         s += 3
                     }
                 }
        }
        y++
    }

    private fun lum(bgr: ByteArray, s: Int): Int = (77 * (bgr[s + 2].toInt() and 0xFF) + 151 * (bgr[s + 1].toInt() and 0xFF) + 28 * (bgr[s].toInt() and 0xFF)) shr 8

    private companion object {
        /** 8x8 Bayer thresholds 2..254: pure white never prints, pure black always does, text stays crisp. */
        val BAYER = IntArray(64).also { t ->
            val m = intArrayOf(0, 2, 3, 1)
            for (yy in 0 until 8) for (xx in 0 until 8) {
                var v = 0; var sz = 4
                var ax = xx; var ay = yy
                while (sz >= 1) { v = v * 4 + m[((ay / sz) % 2) * 2 + ((ax / sz) % 2)]; sz /= 2 }
                t[yy * 8 + xx] = v * 4 + 2
            }
        }
    }
}

/** One hpcups run: writes a CUPS raster stream into the native filter and copies the printer bytes it produces into [os]. */
class HpFilterJob(private val os: OutputStream, attrsText: String, options: String, tmpDir: File) {
    private val ppd = File.createTempFile("hpf", ".ppd", tmpDir)
    private var handle = 0L
    private var firstPage = true

    init {
        ppd.writeText(attrsText)
        // The filter has process-wide state, so one job runs at a time; another job (the system print service, a second copy) may be finishing right now: wait
        // for it rather than fail.
        var tries = 0
        while (handle == 0L && tries++ < 120) {
            handle = HpcupsNative.nativeFilterOpen(ppd.absolutePath, options, tmpDir.absolutePath)
            if (handle == 0L) Thread.sleep(500)
        }
        if (handle == 0L) { ppd.delete(); throw IOException("hp_filter_busy") }
    }

    private fun raw(buf: ByteArray, off: Int, len: Int) {
        if (!HpcupsNative.nativeFilterWrite(handle, buf, off, len)) throw IOException("hp_filter_stopped")
        drain()
    }

    fun drain() { HpcupsNative.nativeFilterDrain(handle)?.let { if (it.isNotEmpty()) os.write(it) } }

    /** Starts a page: the raster stream's sync word (first page only) and the page header. */
    fun startPage(header: CupsHeader) {
        if (firstPage) { raw(byteArrayOf(0x33, 0x53, 0x61, 0x52), 0, 4); firstPage = false }   // "3SaR" = RaS3 in little-endian order
        val h = header.toBytes(); raw(h, 0, h.size)
    }

    fun rows(buf: ByteArray, len: Int) = raw(buf, 0, len)

    /** End of the stream: the filter finishes the job; returns false when it reported a failure. */
    fun finish(): Boolean {
        val rest = HpcupsNative.nativeFilterClose(handle)
        handle = 0
        rest?.let { if (it.isNotEmpty()) os.write(it) }
        val rc = HpcupsNative.nativeFilterLastResult()
        ppd.delete()
        return rc == 0
    }

    /** Abandons the job (cancel / error): closes the stream and discards the output. */
    fun abort() {
        if (handle != 0L) { runCatching { HpcupsNative.nativeFilterClose(handle) }; handle = 0 }
        ppd.delete()
    }
}

/** Receives the renderer's rows for one page and feeds them to the filter in chunks. */
class CupsPageSink(private val job: HpFilterJob, private val enc: CupsRowEncoder, private val height: Int) : RasterSink {
    private val bpl = enc.bytesPerLine
    private val chunkRows = (2_000_000 / bpl.coerceAtLeast(1)).coerceIn(16, 512)
    private val buf = ByteArray(bpl * chunkRows)
    private var inBuf = 0
    var rows = 0; private set

    init { enc.reset() }

    private fun flush() { if (inBuf > 0) { job.rows(buf, inBuf * bpl); inBuf = 0 } }

    override fun writeRow(bgr: ByteArray) {
        if (rows >= height) return
        enc.encode(bgr, buf, inBuf * bpl); inBuf++; rows++
        if (inBuf == chunkRows) flush()
    }

    override fun skipRows(n: Int) {
        var left = minOf(n, height - rows)
        while (left > 0) {
            enc.fillWhite(buf, inBuf * bpl); inBuf++; rows++; left--
            if (inBuf == chunkRows) flush()
        }
    }

    /** Completes the page with white rows if the renderer wrote fewer than the header promised. */
    fun finishPage() { if (rows < height) skipRows(height - rows); flush() }
}
