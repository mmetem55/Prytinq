package com.mmetem55.prytinq.scan.backend

import java.io.Closeable
import java.io.IOException

/**
 * A raw byte pipe to a scanner over a pair of USB bulk endpoints. Unlike an HTTP channel, nothing is added or reset between calls, so command/response
 * protocols such as Epson ESC/I can keep their state.
 */
interface BulkLink : Closeable {
    /** Writes all of [len] bytes or throws [IOException]. */
    fun write(buf: ByteArray, off: Int, len: Int)

    /** Reads up to [len] bytes; returns the count, 0 when nothing arrived within [timeoutMs], -1 when the device is gone. */
    fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int
}
