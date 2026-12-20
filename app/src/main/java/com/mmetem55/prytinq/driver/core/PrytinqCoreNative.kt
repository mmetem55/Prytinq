package com.mmetem55.prytinq.driver.core

/**
 * Single native library loader for the unified Rust core engine (`libprytinq_core.so`),
 * which statically links HPLIP hpcups, Epson ESC/P-R, and Gutenprint behind one JNI boundary.
 */
object PrytinqCoreNative {
    val isAvailable: Boolean = runCatching {
        System.loadLibrary("prytinq_core")
    }.isSuccess

    fun ensureLoaded() {
        check(isAvailable) { "Native engine (libprytinq_core) is not available on this device." }
    }

    @JvmStatic
    external fun nativeEngineVersion(): String
}
