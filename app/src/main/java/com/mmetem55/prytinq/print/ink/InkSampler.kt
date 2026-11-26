package com.mmetem55.prytinq.print.ink

import com.mmetem55.prytinq.print.DuplexMode
import com.mmetem55.prytinq.print.render.JobRenderer

/**
 * Estimates the ink a job will use by sampling up to [maxSheets] of its sheets at low resolution. Blocking and CPU-bound: call it off the main thread;
 * [cancelled] is polled between sheets.
 */
fun JobRenderer.estimateInk(copies: Int, qualityFactor: Float, maxSheets: Int = 24, sampleWidthPx: Int = 140, cancelled: () -> Boolean = { false }): InkJob? {
    val n = sheetCount
    val picks = InkSampling.pickSheets(n, maxSheets)
    if (picks.isEmpty()) return null
    var sum = InkUse.ZERO
    var done = 0
    for (i in picks) {
        if (cancelled()) return null
        val bmp = renderInkSample(i, sampleWidthPx)
        try {
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            sum += InkSampling.coverageOf(px)
            done++
        } finally {
            bmp.recycle()
        }
    }
    if (done == 0) return null
    val c = copies.coerceAtLeast(1)
    val duplex = settings.duplex != DuplexMode.NONE
    return InkJob(n, InkModel.papersFor(n, c, duplex), c, sum * (qualityFactor / done))
}
