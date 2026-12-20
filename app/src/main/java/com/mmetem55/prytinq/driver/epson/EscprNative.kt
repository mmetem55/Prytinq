package com.mmetem55.prytinq.driver.epson

import com.mmetem55.prytinq.driver.core.PrytinqCoreNative

/**
 * JNI façade for Epson's ESC/P-R engine hosted inside the unified Rust core (`libprytinq_core.so`).
 * Output is batched in 256 KB chunks before calling [EscprSink.write].
 */
object EscprNative {
    const val ESCPR_ERR_BUSY = -9001
    const val ESCPR_ERR_BAD_STATE = -9002
    const val ESCPR_ERR_BAD_ARG = -9003
    const val ESCPR_ERR_UNSUPPORTED = -9004
    const val ESCPR_ERR_SINK = -9005

    init { PrytinqCoreNative.ensureLoaded() }

    external fun open(
        model: String, widthPx: Int, heightPx: Int, dpi: Int, color: Boolean,
        media: String, quality: String, duplex: String, inputSlot: String,
        brightness: Int, contrast: Int, saturation: Int, quiet: Boolean, sink: EscprSink,
    ): Long

    external fun lastError(): Int

    external fun startPageN(h: Long, remaining: Int): Int
    fun startPage(h: Long): Int = startPageN(h, 0)

    external fun writeLine(h: Long, line: ByteArray): Int
    external fun endPage(h: Long, last: Boolean): Int
    external fun endJob(h: Long): Int
    external fun cancel(h: Long)
    external fun close(h: Long)
}
