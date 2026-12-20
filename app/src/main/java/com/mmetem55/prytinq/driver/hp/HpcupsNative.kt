package com.mmetem55.prytinq.driver.hp

import com.mmetem55.prytinq.driver.core.PrytinqCoreNative

/**
 * JNI façade for HPLIP's `hpcups` engine hosted inside the unified Rust core (`libprytinq_core.so`).
 * One job at a time.
 */
object HpcupsNative {

    val isAvailable: Boolean get() = PrytinqCoreNative.isAvailable

    external fun nativeFilterOpen(ppdFile: String, options: String, tmpDir: String): Long

    external fun nativeFilterWrite(handle: Long, data: ByteArray, off: Int, len: Int): Boolean

    external fun nativeFilterDrain(handle: Long): ByteArray?

    external fun nativeFilterResult(handle: Long): Int

    external fun nativeFilterLastResult(): Int

    external fun nativeFilterClose(handle: Long): ByteArray?
}
