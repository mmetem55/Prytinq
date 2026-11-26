package com.mmetem55.prytinq.driver.ipp

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** A byte pipe to an IPP endpoint: a TCP/TLS socket, or the bulk endpoints of a USB IPP interface. */
interface IppChannel : Closeable {
    fun write(buf: ByteArray, off: Int, len: Int)
    /** Reads up to [len] bytes; returns -1 on end of stream, 0 on timeout. */
    fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int
}

/** Opens a fresh [IppChannel] per HTTP connection. */
fun interface IppChannelFactory { fun open(): IppChannel }

class TcpChannel(host: String, port: Int, tls: Boolean, connectTimeoutMs: Int = 5_000) : IppChannel {
    private val socket: Socket
    init {
        val plain = Socket()
        plain.connect(InetSocketAddress(host, port), connectTimeoutMs)
        socket = if (tls) {
            // Printers use self-signed certificates on the local network; this is a LAN print job, not a login.
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(c: Array<X509Certificate>?, a: String?) {}
                override fun checkServerTrusted(c: Array<X509Certificate>?, a: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), null) }
            ctx.socketFactory.createSocket(plain, host, port, true)
        } else plain
        socket.tcpNoDelay = true
    }
    override fun write(buf: ByteArray, off: Int, len: Int) { socket.getOutputStream().write(buf, off, len) }
    override fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
        socket.soTimeout = timeoutMs
        return try { socket.getInputStream().read(buf, off, len) } catch (_: java.net.SocketTimeoutException) { 0 }
    }
    override fun close() { runCatching { socket.close() } }
}

/**
 * Minimal HTTP/1.1 client for `POST application/ipp`. Works over any [IppChannel] (so the same code drives network printers and IPP-over-USB). One
 * request per channel.
 */
class IppHttpClient(private val factory: IppChannelFactory, private val hostHeader: String = "localhost") {

    class Response(val status: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap())

    /**
     * Sends [ipp] (the IPP header+attributes) followed by [document] (may be null) and returns the HTTP response. [onProgress] gets bytes of the document
     * sent so far.
     */
    fun post(
        path: String,
        ipp: ByteArray,
        document: InputStream? = null,
        documentLength: Long = 0,
        cancelled: () -> Boolean = { false },
        onProgress: (Long) -> Unit = {},
        readTimeoutMs: Int = 60_000,
    ): Response {
        factory.open().use { ch ->
            val total = ipp.size + documentLength
            val head = "POST $path HTTP/1.1\r\nHost: $hostHeader\r\nUser-Agent: Prytinq\r\n" +
                "Content-Type: application/ipp\r\nContent-Length: $total\r\nConnection: close\r\n\r\n"
            val hb = head.toByteArray(Charsets.ISO_8859_1)
            ch.write(hb, 0, hb.size)
            ch.write(ipp, 0, ipp.size)
            if (document != null) {
                val buf = ByteArray(16 * 1024)
                var sent = 0L
                while (sent < documentLength) {
                    if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
                    val n = document.read(buf, 0, minOf(buf.size.toLong(), documentLength - sent).toInt())
                    if (n <= 0) throw IOException("document shorter than declared length")
                    ch.write(buf, 0, n)
                    sent += n
                    onProgress(sent)
                }
            }
            return readResponse(ch, readTimeoutMs, cancelled)
        }
    }

    /**
     * Plain HTTP request (used by the scanner protocols). [rawHead] replaces the generated request line + headers when a device only answers to its vendor's
     * exact bytes (HP LEDM); [body] is sent right after it.
     */
    fun request(
        method: String,
        path: String,
        body: ByteArray = ByteArray(0),
        contentType: String? = null,
        extraHeaders: String = "",
        rawHead: String? = null,
        cancelled: () -> Boolean = { false },
        readTimeoutMs: Int = 60_000,
    ): Response {
        factory.open().use { ch ->
            val head = rawHead ?: buildString {
                append("$method $path HTTP/1.1\r\nHost: $hostHeader\r\nUser-Agent: Prytinq\r\nAccept: */*\r\n")
                if (contentType != null) append("Content-Type: $contentType\r\n")
                if (body.isNotEmpty() || method == "POST" || method == "PUT") append("Content-Length: ${body.size}\r\n")
                append(extraHeaders)
                append("Connection: close\r\n\r\n")
            }
            val hb = head.toByteArray(Charsets.ISO_8859_1)
            ch.write(hb, 0, hb.size)
            if (body.isNotEmpty()) ch.write(body, 0, body.size)
            return readResponse(ch, readTimeoutMs, cancelled)
        }
    }

    private class Head(val status: Int, val headers: Map<String, String>, val rest: ByteArray)

    /** Reads until a complete status line + headers is available; returns what followed the blank line too. */
    private fun readHead(ch: IppChannel, seed: ByteArray, deadline: Long, cancelled: () -> Boolean): Head {
        val buf = ByteArray(8192)
        var raw = seed
        var end = indexOf(raw, "\r\n\r\n")
        while (end < 0) {
            if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
            val n = ch.read(buf, 0, buf.size, 1_000)
            if (n < 0) throw IOException("connection closed before response")
            if (n > 0) { raw += buf.copyOf(n); end = indexOf(raw, "\r\n\r\n") }
            else if (System.currentTimeMillis() > deadline) throw IOException("printer did not answer")
        }
        val text = String(raw, 0, end, Charsets.ISO_8859_1)
        val status = text.substringBefore("\r\n").split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("bad HTTP status line")
        val headers = text.split("\r\n").drop(1).mapNotNull { l ->
            val i = l.indexOf(':'); if (i > 0) l.substring(0, i).trim().lowercase() to l.substring(i + 1).trim() else null
        }.toMap()
        return Head(status, headers, raw.copyOfRange(end + 4, raw.size))
    }

    private fun readResponse(ch: IppChannel, timeoutMs: Int, cancelled: () -> Boolean): Response {
        val deadline = System.currentTimeMillis() + timeoutMs
        var head = readHead(ch, ByteArray(0), deadline, cancelled)
        while (head.status == 100) head = readHead(ch, head.rest, deadline, cancelled) // interim "Continue"
        val buf = ByteArray(8192)
        val body = ByteArrayOutputStream()
        body.write(head.rest)
        val chunked = head.headers["transfer-encoding"]?.contains("chunked", true) == true
        val length = head.headers["content-length"]?.toLongOrNull()
        if (chunked) return Response(head.status, readChunked(ch, head.rest, deadline, cancelled), head.headers)
        if (length != null) {
            while (body.size() < length) {
                if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
                val n = ch.read(buf, 0, buf.size, 1_000)
                if (n < 0) break
                if (n > 0) body.write(buf, 0, n) else if (System.currentTimeMillis() > deadline) throw IOException("printer did not answer")
            }
        } else {
            while (true) { // until the printer closes
                val n = ch.read(buf, 0, buf.size, 1_000)
                if (n < 0) break
                if (n > 0) body.write(buf, 0, n) else if (System.currentTimeMillis() > deadline) break
            }
        }
        return Response(head.status, body.toByteArray(), head.headers)
    }

    private fun readChunked(ch: IppChannel, initial: ByteArray, deadline: Long, cancelled: () -> Boolean): ByteArray {
        var data = initial
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        fun more(): Boolean {
            if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
            val n = ch.read(buf, 0, buf.size, 1_000)
            if (n < 0) return false
            if (n > 0) data += buf.copyOf(n) else if (System.currentTimeMillis() > deadline) throw IOException("printer did not answer")
            return true
        }
        var pos = 0
        while (true) {
            var eol = indexOf(data, "\r\n", pos)
            while (eol < 0) { if (!more()) return out.toByteArray(); eol = indexOf(data, "\r\n", pos) }
            val size = String(data, pos, eol - pos, Charsets.ISO_8859_1).substringBefore(';').trim().toInt(16)
            pos = eol + 2
            if (size == 0) return out.toByteArray()
            while (data.size < pos + size + 2) { if (!more()) return out.toByteArray() }
            out.write(data, pos, size)
            pos += size + 2
        }
    }

    private fun indexOf(a: ByteArray, s: String, from: Int = 0): Int {
        val p = s.toByteArray(Charsets.ISO_8859_1)
        outer@ for (i in from..a.size - p.size) {
            for (j in p.indices) if (a[i + j] != p[j]) continue@outer
            return i
        }
        return -1
    }
}
