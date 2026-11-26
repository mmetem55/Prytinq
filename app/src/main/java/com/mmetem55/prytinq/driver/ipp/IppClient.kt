package com.mmetem55.prytinq.driver.ipp

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

/** One cartridge / ink tank reported through IPP `marker-*` attributes. */
data class IppMarker(val name: String, val type: String, val colorHex: String, val levelPercent: Int, val lowLevel: Int)

data class IppMediaSize(val keyword: String?, val widthPt: Float, val heightPt: Float, val margins: FloatArray?)

/** What a printer says it can do, from Get-Printer-Attributes. Pure data; see PrinterProfile conversion in the printer package. */
class IppPrinterCaps(
    val makeAndModel: String,
    val name: String,
    val deviceId: String,
    val state: Int,
    val stateReasons: List<String>,
    val acceptingJobs: Boolean,
    val formats: List<String>,
    val mediaSizes: List<IppMediaSize>,
    val mediaKeywords: List<String>,
    val defaultMedia: String?,
    val mediaTypes: List<String>,
    val qualities: List<Int>,
    val colorModes: List<String>,
    val sides: List<String>,
    val copiesMax: Int,
    val pwgResolutions: List<IppResolution>,
    val pwgTypes: List<String>,
    val urf: List<String>,
    val markers: List<IppMarker>,
    val supportsScalingNone: Boolean,
) {
    /** The raster document format we can feed this printer, or null when it only takes PDF/PCL/etc. */
    val rasterFormat: String? get() = when {
        "image/pwg-raster" in formats -> "image/pwg-raster"
        else -> null
    }

    /** Printer state 3 idle, 4 processing, 5 stopped. */
    val isStopped get() = state == 5

    /** IPP `media` keyword matching a sheet of [wPt]x[hPt] points, or null. */
    fun mediaKeywordFor(wPt: Float, hPt: Float): String? {
        val s = minOf(wPt, hPt); val l = maxOf(wPt, hPt)
        fun matches(k: String): Boolean {
            val m = Regex("_(\\d+(?:\\.\\d+)?)x(\\d+(?:\\.\\d+)?)(mm|in)$").find(k) ?: return false
            val f = if (m.groupValues[3] == "in") 72f else 72f / 25.4f
            val a = m.groupValues[1].toFloat() * f; val b = m.groupValues[2].toFloat() * f
            return abs(minOf(a, b) - s) < 4f && abs(maxOf(a, b) - l) < 4f
        }
        return mediaSizes.firstOrNull { it.keyword != null && abs(minOf(it.widthPt, it.heightPt) - s) < 4f && abs(maxOf(it.widthPt, it.heightPt) - l) < 4f }?.keyword
            ?: mediaKeywords.firstOrNull(::matches)
    }
}

/** Per-job choices that map onto IPP job-template attributes. */
class IppJobOptions(
    val copies: Int = 1,
    /** 3 draft, 4 normal, 5 high. */
    val quality: Int? = null,
    /** "color" or "monochrome". */
    val colorMode: String? = null,
    val mediaKeyword: String? = null,
    val widthPt: Float = 0f,
    val heightPt: Float = 0f,
    val mediaType: String? = null,
    val sides: String? = null,
    val scalingNone: Boolean = true,
)

class IppException(val statusCode: Int, message: String) : IOException(message)

/** Talks IPP to one printer over any channel (TCP, TLS, USB). */
class IppClient(private val http: IppHttpClient, private val printerUri: String, private val path: String) {

    private val requestId = AtomicInteger(1)

    private fun baseRequest(op: Int): IppMessage {
        val m = IppMessage.request(op, requestId.getAndIncrement())
        val g = IppGroup(Tag.OPERATION_GROUP)
        g.attributes["attributes-charset"] = IppAttribute("attributes-charset", Tag.CHARSET, mutableListOf("utf-8"))
        g.attributes["attributes-natural-language"] = IppAttribute("attributes-natural-language", Tag.LANGUAGE, mutableListOf("en"))
        g.attributes["printer-uri"] = IppAttribute("printer-uri", Tag.URI, mutableListOf(printerUri))
        m.groups += g
        return m
    }

    private fun IppMessage.op(name: String, tag: Int, vararg v: Any) {
        group(Tag.OPERATION_GROUP)!!.attributes[name] = IppAttribute(name, tag, v.toMutableList())
    }

    private fun send(m: IppMessage, doc: InputStream? = null, len: Long = 0, cancelled: () -> Boolean = { false }, progress: (Long) -> Unit = {}): IppMessage {
        val r = http.post(path, m.encode(), doc, len, cancelled, progress)
        if (r.status !in 200..299) throw IppException(r.status, "HTTP ${r.status}")
        val resp = IppMessage.decode(r.body)
        if (!resp.isSuccess) throw IppException(resp.code, "IPP status 0x%04x".format(resp.code))
        return resp
    }

    fun getPrinterAttributes(): IppPrinterCaps {
        val m = baseRequest(Op.GET_PRINTER_ATTRIBUTES)
        m.op("requested-attributes", Tag.KEYWORD, *REQUESTED.toTypedArray())
        return parseCaps(send(m).printerAttrs())
    }

    /** Sends one document; returns the job id (or 0 when the printer does not report one). */
    fun printJob(
        jobName: String,
        format: String,
        opts: IppJobOptions,
        doc: InputStream,
        length: Long,
        cancelled: () -> Boolean = { false },
        progress: (Long) -> Unit = {},
    ): Int {
        val m = baseRequest(Op.PRINT_JOB)
        m.op("requesting-user-name", Tag.NAME, "prytinq")
        m.op("job-name", Tag.NAME, jobName)
        m.op("document-format", Tag.MIME, format)
        val g = IppGroup(Tag.JOB_GROUP)
        fun add(a: IppAttribute) { g.attributes[a.name] = a }
        if (opts.copies > 1) add(IppAttribute("copies", Tag.INTEGER, mutableListOf(opts.copies)))
        opts.quality?.let { add(IppAttribute("print-quality", Tag.ENUM, mutableListOf(it))) }
        opts.colorMode?.let { add(IppAttribute("print-color-mode", Tag.KEYWORD, mutableListOf(it))) }
        if (opts.mediaKeyword != null) add(IppAttribute("media", Tag.KEYWORD, mutableListOf(opts.mediaKeyword)))
        else if (opts.widthPt > 0) {
            val size = IppCollection(linkedMapOf(
                "x-dimension" to IppAttribute("x-dimension", Tag.INTEGER, mutableListOf((opts.widthPt / 72f * 2540f).roundToInt())),
                "y-dimension" to IppAttribute("y-dimension", Tag.INTEGER, mutableListOf((opts.heightPt / 72f * 2540f).roundToInt())),
            ))
            add(IppAttribute("media-col", Tag.BEG_COLLECTION, mutableListOf(IppCollection(linkedMapOf("media-size" to IppAttribute("media-size", Tag.BEG_COLLECTION, mutableListOf(size)))))))
        }
        opts.mediaType?.let { add(IppAttribute("media-type", Tag.KEYWORD, mutableListOf(it))) }
        opts.sides?.let { add(IppAttribute("sides", Tag.KEYWORD, mutableListOf(it))) }
        if (opts.scalingNone) add(IppAttribute("print-scaling", Tag.KEYWORD, mutableListOf("none")))
        if (g.attributes.isNotEmpty()) m.groups += g
        val resp = send(m, doc, length, cancelled, progress)
        return resp.jobAttrs()["job-id"]?.ints()?.firstOrNull() ?: 0
    }

    /** Returns (job-state, reasons): 3 pending, 4 held, 5 processing, 6 stopped, 7 canceled, 8 aborted, 9 completed. */
    fun jobState(jobId: Int): Pair<Int, List<String>> {
        val m = baseRequest(Op.GET_JOB_ATTRIBUTES)
        m.op("job-id", Tag.INTEGER, jobId)
        m.op("requested-attributes", Tag.KEYWORD, "job-state", "job-state-reasons")
        val a = send(m).jobAttrs()
        return (a["job-state"]?.ints()?.firstOrNull() ?: 0) to (a["job-state-reasons"]?.strings() ?: emptyList())
    }

    fun cancelJob(jobId: Int) {
        val m = baseRequest(Op.CANCEL_JOB)
        m.op("job-id", Tag.INTEGER, jobId)
        runCatching { send(m) }
    }

    companion object {
        private val REQUESTED = listOf(
            "printer-make-and-model", "printer-name", "printer-device-id", "printer-state", "printer-state-reasons", "printer-is-accepting-jobs",
            "document-format-supported", "media-supported", "media-size-supported", "media-default", "media-type-supported",
            "media-col-database", "print-quality-supported", "print-color-mode-supported", "sides-supported", "copies-supported",
            "pwg-raster-document-resolution-supported", "pwg-raster-document-type-supported", "urf-supported",
            "marker-names", "marker-types", "marker-colors", "marker-levels", "marker-low-levels", "print-scaling-supported",
        )

        private fun Float.pt100() = this * 72f / 2540f

        fun parseCaps(a: Map<String, IppAttribute>): IppPrinterCaps {
            fun strs(n: String) = a[n]?.strings() ?: emptyList()
            fun ints(n: String) = a[n]?.ints() ?: emptyList()
            // media sizes: from media-size-supported (collections) and, with margins, from media-col-database
            val sizes = ArrayList<IppMediaSize>()
            fun dim(c: IppCollection?, n: String): Int? = c?.int(n)
            val margins = HashMap<Pair<Int, Int>, FloatArray>()
            a["media-col-database"]?.collections()?.forEach { col ->
                val ms = col.collection("media-size")
                val x = dim(ms, "x-dimension"); val y = dim(ms, "y-dimension")
                if (x != null && y != null) {
                    val l = col.int("media-left-margin"); val b = col.int("media-bottom-margin")
                    val r = col.int("media-right-margin"); val t = col.int("media-top-margin")
                    if (l != null && b != null && r != null && t != null) {
                        val cur = margins[x to y]
                        val m = floatArrayOf(l.toFloat().pt100(), b.toFloat().pt100(), r.toFloat().pt100(), t.toFloat().pt100())
                        // several entries per size (borderless 0 / normal): keep the normal (largest) margins
                        if (cur == null || m.sum() > cur.sum()) margins[x to y] = m
                    }
                }
            }
            val keywords = strs("media-supported")
            a["media-size-supported"]?.collections()?.forEach { c ->
                val x = c.int("x-dimension"); val y = c.int("y-dimension")
                if (x != null && y != null) {
                    val kw = keywords.firstOrNull { k ->
                        Regex("_(\\d+(?:\\.\\d+)?)x(\\d+(?:\\.\\d+)?)(mm|in)$").find(k)?.let { m ->
                            val f = if (m.groupValues[3] == "in") 2540f else 100f
                            abs(m.groupValues[1].toFloat() * f - x) < 60f && abs(m.groupValues[2].toFloat() * f - y) < 60f
                        } == true
                    }
                    sizes += IppMediaSize(kw, x.toFloat().pt100(), y.toFloat().pt100(), margins[x to y])
                }
            }
            if (sizes.isEmpty()) margins.forEach { (k, v) -> sizes += IppMediaSize(null, k.first.toFloat().pt100(), k.second.toFloat().pt100(), v) }

            val names = strs("marker-names"); val types = strs("marker-types"); val colors = strs("marker-colors")
            val levels = ints("marker-levels"); val low = ints("marker-low-levels")
            val markers = names.indices.mapNotNull { i ->
                val level = levels.getOrNull(i) ?: return@mapNotNull null
                if (level < 0) return@mapNotNull null // -1 unknown, -2 unavailable, -3 low-but-unknown
                IppMarker(names[i], types.getOrNull(i) ?: "", colors.getOrNull(i) ?: "", level.coerceIn(0, 100), low.getOrNull(i) ?: 10)
            }
            return IppPrinterCaps(
                makeAndModel = strs("printer-make-and-model").firstOrNull() ?: "",
                name = strs("printer-name").firstOrNull() ?: "",
                deviceId = strs("printer-device-id").firstOrNull() ?: "",
                state = ints("printer-state").firstOrNull() ?: 3,
                stateReasons = strs("printer-state-reasons"),
                acceptingJobs = a["printer-is-accepting-jobs"]?.bools()?.firstOrNull() ?: true,
                formats = strs("document-format-supported"),
                mediaSizes = sizes,
                mediaKeywords = keywords,
                defaultMedia = strs("media-default").firstOrNull(),
                mediaTypes = strs("media-type-supported"),
                qualities = ints("print-quality-supported"),
                colorModes = strs("print-color-mode-supported"),
                sides = strs("sides-supported"),
                copiesMax = a["copies-supported"]?.ranges()?.firstOrNull()?.hi ?: 1,
                pwgResolutions = a["pwg-raster-document-resolution-supported"]?.resolutions() ?: emptyList(),
                pwgTypes = strs("pwg-raster-document-type-supported"),
                urf = strs("urf-supported"),
                markers = markers,
                supportsScalingNone = strs("print-scaling-supported").let { it.isEmpty() || "none" in it },
            )
        }
    }
}
