package com.mmetem55.prytinq.driver.epson

/** Receives the ESC/P-R byte stream in order. Return false to abort the job. */
fun interface EscprSink {
    fun write(data: ByteArray, len: Int): Boolean
}
