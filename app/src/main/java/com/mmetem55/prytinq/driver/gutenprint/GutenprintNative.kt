package com.mmetem55.prytinq.driver.gutenprint

/** Receives the printer bytes Gutenprint produces, as they appear. Return false to abort the job. */
fun interface GutenprintSink { fun write(data: ByteArray, len: Int): Boolean }

/** JNI bridge to Gutenprint 5.3.5 (the whole library: canon, escp2/Epson, pcl, lexmark, dyesub, dpl, ps and raw). */
object GutenprintNative {
    init { System.loadLibrary("gutenprintbridge") }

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
