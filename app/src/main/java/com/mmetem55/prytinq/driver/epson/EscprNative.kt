package com.mmetem55.prytinq.driver.epson

/**
 * JNI bridge to Epson's open-source ESC/P-R library (epson-inkjet-printer-escpr, GPL-2.0-or-later).
 * One session at a time per process. Every call returns the library's EPS_ERR code (0 = ok,
 * negative = error); [ESCPR_ERR_BUSY]..[ESCPR_ERR_SINK] are the bridge's own codes.
 * [open] returns 0 on failure; [lastError] then says why.
 *
 * Rows are RGB (3 bytes/pixel) when [open] got color=true, else gray (1 byte/pixel), exactly
 * widthPx wide; they are scaled to the printable area of the chosen media.
 */
object EscprNative {
    const val ESCPR_ERR_BUSY = -9001
    const val ESCPR_ERR_BAD_STATE = -9002
    const val ESCPR_ERR_BAD_ARG = -9003
    const val ESCPR_ERR_UNSUPPORTED = -9004
    const val ESCPR_ERR_SINK = -9005

    init { System.loadLibrary("escprbridge") }

    /**
     * media: "A4", "Letter", "4X6", ...; a leading 'T' means borderless ("TA4"). quality: "<MEDIATYPE>_<QUALITY>", e.g. "PLAIN_NORMAL". duplex must be
     * "None". quiet: on/off.
     */
    external fun open(
        model: String, widthPx: Int, heightPx: Int, dpi: Int, color: Boolean,
        media: String, quality: String, duplex: String, inputSlot: String,
        brightness: Int, contrast: Int, saturation: Int, quiet: Boolean, sink: EscprSink,
    ): Long

    external fun lastError(): Int

    /** [remaining]: pages that follow this one (0 for the last or only page; 1; 2 = more than one). */
    external fun startPageN(h: Long, remaining: Int): Int
    fun startPage(h: Long): Int = startPageN(h, 0)

    external fun writeLine(h: Long, line: ByteArray): Int
    external fun endPage(h: Long, last: Boolean): Int
    external fun endJob(h: Long): Int
    external fun cancel(h: Long)
    external fun close(h: Long)
}
