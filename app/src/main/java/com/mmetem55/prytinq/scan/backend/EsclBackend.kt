package com.mmetem55.prytinq.scan.backend

import com.mmetem55.prytinq.scan.STANDARD_DPI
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
 * eSCL ("AirScan", Apple/Mopria scan): HTTP + XML, spoken by HP, Epson, Canon, Brother and others over Wi-Fi, and over USB by printers with an IPP-USB
 * interface.
 */
class EsclBackend(private val http: IppHttpClient, private val root: String = "/eSCL") : ScannerBackend {

    override val protocol = ScanProtocol.ESCL

    override fun capabilities(): ScanCaps {
        val r = http.request("GET", "$root/ScannerCapabilities", readTimeoutMs = 15_000)
        ScanLog.add("eSCL GET ScannerCapabilities -> ${r.status} (${r.body.size} bytes)")
        if (r.status != 200) throw ScanException(ScanException.Code.UNSUPPORTED, "eSCL capabilities HTTP ${r.status}")
        val doc = parseXml(r.body) ?: throw ScanException(ScanException.Code.UNSUPPORTED, "eSCL capabilities are not XML")
        return parseCaps(doc)
    }

    internal fun parseCaps(doc: XNode): ScanCaps {
        fun inputs(parent: String, vararg inner: String): List<Pair<ScanSource, XNode>> {
            val p = doc.first(parent) ?: return emptyList()
            return inner.mapNotNull { n -> p.first(n)?.let { n to it } }.map { (n, node) ->
                (if (n == "AdfDuplexInputCaps") ScanSource.ADF_DUPLEX else if (parent == "Adf") ScanSource.ADF else ScanSource.PLATEN) to node
            }
        }
        val all = inputs("Platen", "PlatenInputCaps") + inputs("Adf", "AdfSimplexInputCaps", "AdfDuplexInputCaps")
        val sources = all.map { (src, n) ->
            val profiles = n.all("SettingProfile")
            val colors = profiles.flatMap { it.all("ColorMode") }.mapNotNull {
                when (it.text.lowercase()) {
                    "rgb24", "rgb48" -> ScanColor.COLOR
                    "grayscale8", "grayscale16" -> ScanColor.GRAY
                    "blackandwhite1" -> ScanColor.MONO
                    else -> null
                }
            }.toSet().ifEmpty { setOf(ScanColor.COLOR, ScanColor.GRAY) }
            val dpis = LinkedHashSet<Int>()
            for (r in n.all("DiscreteResolution")) r.intOf("XResolution")?.let { dpis += it }
            for (r in n.all("ResolutionRange")) {
                val x = r.first("XResolution") ?: continue
                val lo = x.intOf("Min") ?: continue
                val hi = x.intOf("Max") ?: continue
                STANDARD_DPI.filter { it in lo..hi }.forEach { dpis += it }
            }
            ScanSourceCaps(
                src,
                minWidth = n.intOf("MinWidth") ?: 16, minHeight = n.intOf("MinHeight") ?: 16,
                maxWidth = n.intOf("MaxWidth") ?: 2550, maxHeight = n.intOf("MaxHeight") ?: 3507,
                resolutions = dpis.sorted().ifEmpty { listOf(300) },
                colors = colors,
            )
        }
        if (sources.isEmpty()) throw ScanException(ScanException.Code.UNSUPPORTED, "scanner reports no inputs")
        val model = doc.textOf("MakeAndModel").orEmpty()
        return ScanCaps(ScanProtocol.ESCL, model, sources)
    }

    private fun settingsXml(r: ScanRequest): String {
        val src = when (r.source) { ScanSource.PLATEN -> "Platen"; else -> "Feeder" }
        val color = when (r.color) { ScanColor.COLOR -> "RGB24"; ScanColor.GRAY -> "Grayscale8"; ScanColor.MONO -> "BlackAndWhite1" }
        val duplex = if (r.source == ScanSource.ADF_DUPLEX) "<scan:Duplex>true</scan:Duplex>" else ""
        return """<?xml version="1.0" encoding="UTF-8"?>
<scan:ScanSettings xmlns:pwg="http://www.pwg.org/schemas/2010/12/sm" xmlns:scan="http://schemas.hp.com/imaging/escl/2011/05/03">
<pwg:Version>2.0</pwg:Version>
<pwg:ScanRegions><pwg:ScanRegion><pwg:ContentRegionUnits>escl:ThreeHundredthsOfInches</pwg:ContentRegionUnits><pwg:Height>${r.height}</pwg:Height><pwg:Width>${r.width}</pwg:Width><pwg:XOffset>${r.xOffset}</pwg:XOffset><pwg:YOffset>${r.yOffset}</pwg:YOffset></pwg:ScanRegion></pwg:ScanRegions>
<pwg:InputSource>$src</pwg:InputSource>
<scan:ColorMode>$color</scan:ColorMode>
<scan:XResolution>${r.dpi}</scan:XResolution><scan:YResolution>${r.dpi}</scan:YResolution>
<pwg:DocumentFormat>image/jpeg</pwg:DocumentFormat>
$duplex</scan:ScanSettings>"""
    }

    override fun scan(req: ScanRequest, cancelled: () -> Boolean, onStatus: (String) -> Unit, onPage: (ByteArray) -> Unit) {
        // Create the job; a busy scanner answers 503, wait a little for it.
        var job: String? = null
        val deadline = System.currentTimeMillis() + 20_000
        while (job == null) {
            if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
            val r = http.request("POST", "$root/ScanJobs", settingsXml(req).toByteArray(), "text/xml", readTimeoutMs = 30_000)
            ScanLog.add("eSCL POST ScanJobs -> ${r.status} ${r.headers["location"].orEmpty()}")
            when {
                r.status == 201 || r.status == 200 -> {
                    val loc = r.headers["location"] ?: throw ScanException(ScanException.Code.FAILED, "scanner gave no job address")
                    job = jobPath(loc)
                }
                r.status == 503 || r.status == 409 -> {
                    if (System.currentTimeMillis() > deadline) throw ScanException(ScanException.Code.BUSY, "scanner busy")
                    Thread.sleep(1_000)
                }
                r.status == 400 || r.status == 415 -> throw ScanException(ScanException.Code.UNSUPPORTED, "scanner rejected the settings (HTTP ${r.status})")
                else -> throw ScanException(ScanException.Code.FAILED, "scanner answered HTTP ${r.status}")
            }
        }
        onStatus("scanning")
        var pages = 0
        var lastProgress = System.currentTimeMillis()
        try {
            while (true) {
                if (cancelled()) throw ScanException(ScanException.Code.CANCELLED, "cancelled")
                val r = http.request("GET", "$job/NextDocument", cancelled = cancelled, readTimeoutMs = 180_000)
                ScanLog.add("eSCL GET NextDocument -> ${r.status} (${r.body.size} bytes)")
                when (r.status) {
                    200 -> {
                        if (r.body.size < 100) throw ScanException(ScanException.Code.FAILED, "scanner sent an empty image")
                        pages++
                        lastProgress = System.currentTimeMillis()
                        onPage(r.body)
                        if (req.source == ScanSource.PLATEN) return
                    }
                    404, 410 -> {
                        if (pages == 0) throw ScanException(ScanException.Code.NO_DOCS, "no document")
                        return
                    }
                    503 -> {   // still scanning / next sheet not ready
                        if (System.currentTimeMillis() - lastProgress > 120_000) throw ScanException(ScanException.Code.FAILED, "scanner did not deliver a page")
                        Thread.sleep(700)
                    }
                    409 -> throw ScanException(ScanException.Code.BUSY, "scanner busy")
                    else -> throw ScanException(ScanException.Code.FAILED, "scanner answered HTTP ${r.status}")
                }
            }
        } finally {
            runCatching { http.request("DELETE", job, readTimeoutMs = 5_000) }
        }
    }

    private fun jobPath(location: String): String {
        val p = if (location.startsWith("http", true)) location.substringAfter("://").let { "/" + it.substringAfter('/') } else location
        return p.trimEnd('/')
    }
}
