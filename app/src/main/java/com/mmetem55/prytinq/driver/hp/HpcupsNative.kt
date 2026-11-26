package com.mmetem55.prytinq.driver.hp

/**
 * JNI entry point for HPLIP's real `hpcups` filter, vendored under `app/src/main/cpp/hpcups` and compiled for
 * arm64-v8a (see `docs/THIRD-PARTY.md` for the per-file licences). The filter is a CUPS filter: this class feeds it a
 * real CUPS raster stream through a pipe and collects the printer bytes it writes. One job at a time.
 *
 * Call order: [nativeFilterOpen] -> ([nativeFilterWrite] / [nativeFilterDrain])* -> [nativeFilterClose]. After
 * [nativeFilterClose] has returned the filter's exit code is no longer available, so read [nativeFilterResult] first
 * when it matters (0 = the job was processed).
 */
object HpcupsNative {

    val isAvailable: Boolean = runCatching { System.loadLibrary("hpcups_bridge") }.isSuccess

    /**
     * Starts the filter on [ppdFile] (a PPD-style attribute file: HPMechOffset, hpPrinterLanguage, ...) with the CUPS [options] string, scratch files in
     * [tmpDir]. Returns an opaque handle, or 0 when another job is running.
     */
    external fun nativeFilterOpen(ppdFile: String, options: String, tmpDir: String): Long

    /** Writes [len] bytes of the CUPS raster stream; blocks while the filter is busy. False once the filter stopped reading. */
    external fun nativeFilterWrite(handle: Long, data: ByteArray, off: Int, len: Int): Boolean

    /** Printer bytes produced so far (cleared), never blocks. */
    external fun nativeFilterDrain(handle: Long): ByteArray?

    /** Exit code of the filter (0 = ok), or -1 while it is still running. */
    external fun nativeFilterResult(handle: Long): Int

    /** Exit code of the filter run that the last [nativeFilterClose] ended (0 = ok). */
    external fun nativeFilterLastResult(): Int

    /** End of stream: waits for the filter, returns the remaining printer bytes and frees the handle. */
    external fun nativeFilterClose(handle: Long): ByteArray?
}
