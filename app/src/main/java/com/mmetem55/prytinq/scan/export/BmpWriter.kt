package com.mmetem55.prytinq.scan.export

import android.graphics.Bitmap
import java.io.OutputStream

/** 24-bit uncompressed BMP, written row by row so a large scan does not need a second full-size buffer. */
fun ScanExport.bmp(bitmap: Bitmap, out: OutputStream) {
    val w = bitmap.width
    val h = bitmap.height
    val rowBytes = (w * 3 + 3) and 3.inv()
    val size = 54L + rowBytes.toLong() * h
    fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    out.write(byteArrayOf('B'.code.toByte(), 'M'.code.toByte()))
    out.write(le32(size)); out.write(le32(0)); out.write(le32(54))
    out.write(le32(40)); out.write(le32(w.toLong())); out.write(le32(h.toLong()))
    out.write(byteArrayOf(1, 0, 24, 0)); out.write(le32(0)); out.write(le32(rowBytes.toLong() * h))
    out.write(le32(2835)); out.write(le32(2835)); out.write(le32(0)); out.write(le32(0))
    val px = IntArray(w)
    val row = ByteArray(rowBytes)
    for (y in h - 1 downTo 0) {
        bitmap.getPixels(px, 0, w, 0, y, w, 1)
        var o = 0
        for (c in px) { row[o++] = c.toByte(); row[o++] = (c shr 8).toByte(); row[o++] = (c shr 16).toByte() }
        out.write(row)
    }
}
