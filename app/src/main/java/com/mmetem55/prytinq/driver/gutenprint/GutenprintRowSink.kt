package com.mmetem55.prytinq.driver.gutenprint

import com.mmetem55.prytinq.print.render.RasterSink

/** Rows of the printable area, placed inside a full-sheet line (white margins around), fed to the native Gutenprint job. */
class GutenprintRowSink(
    private val handle: Long, private val fullWidthPx: Int, private val offsetX: Int, private val imageWidthPx: Int, private val color: Boolean,
) : RasterSink {
    private val bpp = if (color) 3 else 1
    private val line = ByteArray(fullWidthPx * bpp) { 0xFF.toByte() }
    private val white = ByteArray(fullWidthPx * bpp) { 0xFF.toByte() }
    var rows = 0; private set

    private fun send(l: ByteArray) {
        check(GutenprintNative.writeRow(handle, l) == 0) { "gutenprint_write_failed" }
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
}
