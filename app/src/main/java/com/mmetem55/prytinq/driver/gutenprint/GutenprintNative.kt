package com.mmetem55.prytinq.driver.gutenprint

import com.mmetem55.prytinq.driver.core.PrytinqCoreNative

/** Receives the printer bytes Gutenprint produces, as they appear. Return false to abort the job. */
fun interface GutenprintSink { fun write(data: ByteArray, len: Int): Boolean }

/** JNI façade for Gutenprint 5.3.5 hosted inside the unified Rust core (`libprytinq_core.so`). */
object GutenprintNative {
    init { PrytinqCoreNative.ensureLoaded() }

    external fun init(dataDir: String): Int
    external fun open(
        driver: String, pageSize: String, pageWpt: Int, pageHpt: Int, widthPx: Int, heightPx: Int, dpi: Int, color: Boolean,
        resolutionIdx: Int, qualityIdx: Int, mediaType: String, inputSlot: String, duplex: Int, options: String,
        ppdPath: String, sink: GutenprintSink,
    ): Long
    external fun startPage(h: Long): Int
    external fun writeRow(h: Long, row: ByteArray): Int
    external fun cancel(h: Long)
    external fun finish(h: Long): Int
    external fun close(h: Long)
    external fun lastError(): Int
}
