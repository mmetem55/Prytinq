package com.mmetem55.prytinq.transport.net

import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** Sends a finished print stream to a network printer: raw socket (port 9100) first, LPR (port 515) when 9100 is closed. */
object StreamSender {
    fun send(host: String, port: Int, file: File, copies: Int, cancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        val total = file.length() * copies
        var sent = 0L
        val rawOk = runCatching { Socket().use { it.connect(InetSocketAddress(host, port), 2_000) } }.isSuccess
        if (rawOk) {
            repeat(copies) {
                Socket().use { s ->
                    s.connect(InetSocketAddress(host, port), 5_000)
                    s.soTimeout = 60_000; s.tcpNoDelay = true
                    val out = s.getOutputStream(); val buf = ByteArray(32 * 1024)
                    file.inputStream().use { inp ->
                        while (true) {
                            if (cancelled()) throw com.mmetem55.prytinq.print.render.JobCancelledException()
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); sent += n; progress(sent, total)
                        }
                    }
                    out.flush(); runCatching { s.shutdownOutput() }
                }
            }
            return
        }
        repeat(copies) {
            lpr(host, file, cancelled) { n -> sent += n; progress(sent, total) }
        }
    }

    /** RFC 1179 "receive a printer job": control file + data file. */
    private fun lpr(host: String, file: File, cancelled: () -> Boolean, onBytes: (Long) -> Unit) {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, 515), 4_000); s.soTimeout = 30_000
            val out = s.getOutputStream(); val inp = s.getInputStream()
            fun ack() { if (inp.read() != 0) throw IOException("lpr_rejected") }
            val queue = "lp"
            out.write("\u0002$queue\n".toByteArray()); out.flush(); ack()
            val job = "%03d".format((System.currentTimeMillis() / 1000 % 1000).toInt())
            val control = "Hprytinq\nPprytinq\nldfA$job" + "prytinq\nNprint\n"
            out.write("\u0002${control.length} cfA${job}prytinq\n".toByteArray()); out.flush(); ack()
            out.write(control.toByteArray()); out.write(0); out.flush(); ack()
            out.write("\u0003${file.length()} dfA${job}prytinq\n".toByteArray()); out.flush(); ack()
            val buf = ByteArray(32 * 1024)
            file.inputStream().use { f ->
                while (true) {
                    if (cancelled()) throw com.mmetem55.prytinq.print.render.JobCancelledException()
                    val n = f.read(buf); if (n < 0) break
                    out.write(buf, 0, n); onBytes(n.toLong())
                }
            }
            out.write(0); out.flush(); ack()
        }
    }
}
