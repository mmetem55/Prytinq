package com.mmetem55.prytinq.scan.backend

import com.mmetem55.prytinq.scan.ScanCaps
import com.mmetem55.prytinq.scan.ScanColor
import com.mmetem55.prytinq.scan.ScanException
import com.mmetem55.prytinq.scan.ScanLog
import com.mmetem55.prytinq.scan.ScanProtocol
import com.mmetem55.prytinq.scan.ScanRequest
import com.mmetem55.prytinq.scan.ScanSource
import com.mmetem55.prytinq.scan.ScanSourceCaps
import com.mmetem55.prytinq.scan.ScannerBackend
import com.mmetem55.prytinq.scan.XNode
import com.mmetem55.prytinq.scan.parseXml
import com.mmetem55.prytinq.driver.ipp.IppHttpClient

/**
 * HP LEDM scanning (HPLIP scan-type 7): the scanner's embedded web server, `/Scan/ScanCaps`, `/Scan/Status` and `/Scan/Jobs`, reached over a USB vendor
 * interface (class 0xFF / subclass 0xCC) or over TCP port 80.
 */
class LedmBackend(private val http: IppHttpClient, private val host: String = "localhost") : ScannerBackend {

    override val protocol = ScanProtocol.LEDM

    private fun getHead(path: String, accept: String) =
        "GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: hplip\r\nAccept: $accept\r\nAccept-Language: en-us,en\r\n" +
            "Accept-Charset:utf-8\r\nKeep-Alive: 20\r\nProxy-Connection: keep-alive\r\nCookie: AccessCounter=new\r\n0\r\n\r\n"

    private fun get(path: String, accept: String = "text/xml", timeoutMs: Int = 20_000, cancelled: () -> Boolean = { false }): IppHttpClient.Response =
        http.request("GET", path, rawHead = getHead(path, accept), readTimeoutMs = timeoutMs, cancelled = cancelled)

    override fun capabilities(): ScanCaps {
        val r = get("/Scan/ScanCaps", timeoutMs = 15_000)
        ScanLog.add("LEDM GET /Scan/ScanCaps -> ${r.status} (${r.body.size} bytes)")
        if (r.status != 200) throw ScanException(ScanException.Code.UNSUPPORTED, "LEDM capabilities HTTP ${r.status}")
        val doc = parseXml(r.body) ?: throw ScanException(ScanException.Code.UNSUPPORTED, "LEDM capabilities are not XML")
        return parseCaps(doc)
    }

    internal fun parseCaps(doc: XNode): ScanCaps {
        val colors = doc.all("ColorType").mapNotNull {
            when (it.text) { "Color8", "Color16" -> ScanColor.COLOR; "Gray8", "Gray16" -> ScanColor.GRAY; "K1" -> ScanColor.MONO; else -> null }
        }.toSet().ifEmpty { setOf(ScanColor.COLOR, ScanColor.GRAY) }

        fun input(tag: String, source: ScanSource): ScanSourceCaps? {
            val n = doc.first(tag) ?: return null
            val dpis = n.all("Resolution").mapNotNull { it.intOf("XResolution") ?: it.text.toIntOrNull() }
                .filter { it > 0 }.distinct().sorted().ifEmpty { listOf(300) }
            return ScanSourceCaps(
                source,
                minWidth = n.intOf("MinWidth") ?: 16, minHeight = n.intOf("MinHeight") ?: 16,
                maxWidth = n.intOf("MaxWidth") ?: 2550, maxHeight = n.intOf("MaxHeight") ?: 3507,
                resolutions = dpis, colors = colors,
            )
        }
        val list = ArrayList<ScanSourceCaps>()
        input("Platen", ScanSource.PLATEN)?.let { list += it }
        input("Adf", ScanSource.ADF)?.let { adf ->
            list += adf
            if (doc.first("AdfDuplexer") != null) list += adf.copy(source = ScanSource.ADF_DUPLEX)
        }
        if (list.isEmpty()) throw ScanException(ScanException.Code.UNSUPPORTED, "scanner reports no inputs")
        return ScanCaps(ScanProtocol.LEDM, "", list)
    }

    private fun settingsXml(r: ScanRequest): String {
        val src = if (r.source == ScanSource.PLATEN) "Platen" else "Adf"
        val color = if (r.color == ScanColor.COLOR) "Color" else "Gray"
        val duplex = if (r.source == ScanSource.ADF_DUPLEX) "<AdfOptions><AdfOption>Duplex</AdfOption></AdfOptions>" else ""
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<ScanSettings xmlns=\"http://www.hp.com/schemas/imaging/con/cnx/scan/2008/08/19\">" +
            "<XResolution>${r.dpi}</XResolution><YResolution>${r.dpi}</YResolution>" +
            "<XStart>${r.xOffset}</XStart><Width>${r.width}</Width><YStart>${r.yOffset}</YStart><Height>${r.height}</Height>" +
            "<Format>Jpeg</Format><CompressionQFactor>0</CompressionQFactor>" +
            "<ColorSpace>$color</ColorSpace><BitDepth>8</BitDepth>" +
            "<InputSource>$src</InputSource><InputSourceType>$src</InputSourceType>$duplex" +
            "<GrayRendering>NTSC</GrayRendering><ToneMap><Gamma>0</Gamma><Brightness>1000</Brightness><Contrast>1000</Contrast>" +
            "<Highlite>0</Highlite><Shadow>0</Shadow></ToneMap><ContentType>Photo</ContentType></ScanSettings>"
    }

    private fun postJob(xml: String): IppHttpClient.Response {
        val footer = "\r\n0\r\n\r\n"
        val head = "POST /Scan/Jobs HTTP/1.1\r\nHost: $host\r\nUser-Agent: hplip\r\nAccept: text/plain, */*\r\nAccept-Language: en-us,en\r\n" +
            "Accept-Charset: ISO-8859-1,utf-8\r\nKeep-Alive: 1000\r\nProxy-Connection: keep-alive\r\n" +
            "Content-Type: */*; charset=UTF-8\r\nX-Requested-With: XMLHttpRequest\r\n" +
            "Content-Length: ${xml.toByteArray().size + footer.length}\r\nCookie: AccessCounter=new\r\nPragma: no-cache\r\nCache-Control: no-cache\r\n\r\n"
        return http.request("POST", "/Scan/Jobs", (xml + footer).toByteArray(), rawHead = head, readTimeoutMs = 20_000)
    }

    private fun cancelJob(url: String) {
        val data = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<j:Job xmlns:j=\"http://www.hp.com/schemas/imaging/con/ledm/jobs/2009/04/30\" " +
            "xmlns:dd=\"http://www.hp.com/schemas/imaging/con/dictionaries/1.0/\" xmlns:fax=\"http://www.hp.com/schemas/imaging/con/fax/2008/06/13\" " +
            "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:schemaLocation=\"http://www.hp.com/schemas/imaging/con/ledm/jobs/2009/04/30 ../schemas/Jobs.xsd\">" +
            "<j:JobState>Canceled</j:JobState></j:Job>"
        val head = "PUT $url HTTP/1.1\r\nHost: $host\r\nUser-Agent: hplip\r\nAccept: text/plain\r\nAccept-Language: en-us,en\r\nAccept-Charset:utf-8\r\n" +
            "Keep-Alive: 10\r\nContent-Type: text/xml\r\nProxy-Connection: Keep-alive\r\nX-Requested-With: XMLHttpRequest\r\nReferer: localhost\r\n" +
            "Content-Length: ${data.toByteArray().size}\r\nCookie: AccessCounter=new\r\n\r\n"
        runCatching { http.request("PUT", url, data.toByteArray(), rawHead = head, readTimeoutMs = 5_000) }
    }

    override fun scan(req: ScanRequest, cancelled: () -> Boolean, onStatus: (String) -> Unit, onPage: (ByteArray) -> Unit) {
        // 1. wait until the scanner is idle
        val idleDeadline = System.currentTimeMillis() + 15_000
        while (true) {
            if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
            val st = get("/Scan/Status")
            val text = String(st.body, Charsets.ISO_8859_1)
            ScanLog.add("LEDM GET /Scan/Status -> ${st.status} ${Regex("<ScannerState>(.*?)</ScannerState>").find(text)?.groupValues?.get(1).orEmpty()}")
            if (text.contains("<ScannerState>Idle</ScannerState>")) break
            if (System.currentTimeMillis() > idleDeadline) throw ScanException(ScanException.Code.BUSY, "scanner busy")
            Thread.sleep(1_000)
        }

        // 2. create the job
        val created = postJob(settingsXml(req))
        ScanLog.add("LEDM POST /Scan/Jobs -> ${created.status} ${created.headers["location"].orEmpty()}")
        val loc = created.headers["location"]
        if (loc == null || created.status !in 200..299) {
            throw ScanException(if (created.status == 400) ScanException.Code.UNSUPPORTED else ScanException.Code.FAILED, "scanner answered HTTP ${created.status}")
        }
        val jobUrl = if (loc.startsWith("http", true)) "/" + loc.substringAfter("://").substringAfter('/') else loc
        onStatus("scanning")

        // 3. collect pages
        var completed = false
        try {
            var pages = 0
            var lastBinary = ""
            val limit = if (req.source == ScanSource.PLATEN) 1 else 200
            var waitUntil = System.currentTimeMillis() + 90_000
            while (pages < limit) {
                if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
                val r = get(jobUrl, accept = "text/plain", timeoutMs = 15_000)
                val xml = String(r.body, Charsets.ISO_8859_1)
                val binary = Regex("<BinaryURL>(.*?)</BinaryURL>").find(xml)?.groupValues?.get(1)
                when {
                    xml.contains("<j:JobState>Canceled</j:JobState>") || xml.contains("CanceledByDevice") || xml.contains("CanceledByClient") -> {
                        if (pages == 0) throw ScanException(ScanException.Code.NO_DOCS, "scan cancelled by the device")
                        completed = true; return
                    }
                    xml.contains("<PageState>ReadyToUpload</PageState>") && binary != null && binary != lastBinary -> {
                        val img = get(binary, accept = "image/jpeg, */*", timeoutMs = 180_000, cancelled = cancelled)
                        ScanLog.add("LEDM GET $binary -> ${img.status} (${img.body.size} bytes)")
                        if (img.status != 200 || img.body.size < 100) throw ScanException(ScanException.Code.FAILED, "image download failed (HTTP ${img.status})")
                        lastBinary = binary
                        pages++
                        onPage(img.body)
                        waitUntil = System.currentTimeMillis() + 60_000
                    }
                    xml.contains("<j:JobState>Completed</j:JobState>") -> {
                        if (pages == 0) throw ScanException(ScanException.Code.NO_DOCS, "no document")
                        completed = true; return
                    }
                    else -> {
                        if (System.currentTimeMillis() > waitUntil) throw ScanException(ScanException.Code.FAILED, "scanner did not deliver a page")
                        Thread.sleep(500)
                    }
                }
            }
            completed = true
        } finally {
            if (!completed) cancelJob(jobUrl)
        }
    }
}
