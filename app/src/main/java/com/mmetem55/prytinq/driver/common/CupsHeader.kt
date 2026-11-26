package com.mmetem55.prytinq.driver.common

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor

/**
 * What HP's `hpcups` filter needs from a PPD, as plain data (no Android types, so it is unit-testable on a JVM): the `setpagedevice` dictionaries of
 * every option choice, the default choice of each option.
 */
class CupsPpd(
    val defaults: Map<String, String>,
    /** Options in PPD order; each maps choice key -> the dictionary its `setpagedevice` code sets. */
    val options: List<CupsOption>,
    /** Page size key -> imageable area [left, bottom, right, top] in points. */
    val area: Map<String, FloatArray>,
    /** Page size key -> [width, height] in points. */
    val dim: Map<String, FloatArray>,
)

class CupsOption(val name: String, val choices: Map<String, Map<String, Any?>>)

/** The PPD attributes hpcups reads (`hpPrinterLanguage`, `HPMechOffset`, ...) and the option tables. */
class HpDriverData(val cups: CupsPpd, val attrs: Map<String, String>) {
    /** hpcups encapsulator class: pcl3, pcl3gui, pcl3gui2, lidil, ljmono, ljcolor, ljfastraster, ... */
    val language: String get() = attrs["hpPrinterLanguage"].orEmpty()

    /** The attribute file handed to the native filter (`*Name: "value"` lines, the subset of a PPD it parses). */
    fun ppdText(): String = buildString { for ((k, v) in attrs) append('*').append(k).append(": \"").append(v).append("\"\n") }

    companion object {
        /**
         * Driver classes that are byte-identical to HPLIP's hpcups on the host test and shipped enabled. hbpl1 (PCLm), quickconnect and ljjetready (JPEG) run on
         * the vendored libjpeg-turbo; ljzjstream/ljzxstream need HP's closed plugin and stay off.
         */
        val SUPPORTED = setOf("pcl3", "pcl3gui", "pcl3gui2", "lidil", "ljmono", "ljcolor", "ljfastraster", "hbpl1", "quickconnect", "ljjetready")
    }
}

/** A CUPS raster page header (cups_page_header2_t, 1796 bytes) as hpcups reads it. */
class CupsHeader {
    var mediaType = ""; var outputType = ""
    var duplex = 0; var tumble = 0
    var hres = 100; var vres = 100
    val bbox = IntArray(4)            // ImagingBoundingBox
    val margins = IntArray(2)
    var mediaPosition = 0
    var numCopies = 1
    val pageSize = IntArray(2)
    var cupsWidth = 0; var cupsHeight = 0
    var cupsMediaType = 0L
    var bitsPerColor = 1; var bitsPerPixel = 1; var bytesPerLine = 0
    var colorOrder = 0; var colorSpace = 0; var compression = 0; var rowCount = 0; var rowFeed = 0; var rowStep = 0; var numColors = 1
    val borderlessScaling = 1f
    val cupsPageSize = FloatArray(2)
    val cupsImagingBBox = FloatArray(4)
    val ints = IntArray(16)
    val reals = FloatArray(16)
    val strings = Array(16) { "" }
    var pageSizeName = ""
    var renderingIntent = "auto"
    /** Anything else a dictionary set, kept for the plain unsigned fields (AdvanceDistance, Jog, ...). */
    val extra = HashMap<String, Long>()

    /**
     * Sends plain RGB (cs 1) where the PPD asks for RGBW (cs 17, "KRGB"). RGBW makes hpcups drive the black cartridge separately (sharper black text); RGB is
     * the colour-only pipeline this app first shipped and verified on a real Deskjet 1050A.
     */
    fun rgbInsteadOfRgbw() {
        if (colorSpace != 17) return
        colorSpace = 1
        numColors = CupsHeaders.numColors(colorSpace)
        bitsPerPixel = bitsPerColor * numColors
        bytesPerLine = (bitsPerPixel * cupsWidth + 7) / 8
    }

    fun toBytes(): ByteArray {
        val b = ByteBuffer.allocate(1796).order(ByteOrder.LITTLE_ENDIAN)
        fun str(off: Int, s: String) { val bytes = s.toByteArray(Charsets.ISO_8859_1); for (i in 0 until minOf(63, bytes.size)) b.put(off + i, bytes[i]) }
        fun u(off: Int, v: Long) { b.putInt(off, v.toInt()) }
        str(128, mediaType); str(192, outputType)
        for ((k, off) in PLAIN) extra[k]?.let { u(off, it) }
        u(272, duplex.toLong()); u(276, hres.toLong()); u(280, vres.toLong())
        for (i in 0 until 4) u(284 + 4 * i, bbox[i].toLong())
        u(312, margins[0].toLong()); u(316, margins[1].toLong())
        u(324, mediaPosition.toLong()); u(340, numCopies.toLong())
        u(352, pageSize[0].toLong()); u(356, pageSize[1].toLong()); u(368, tumble.toLong())
        u(372, cupsWidth.toLong()); u(376, cupsHeight.toLong()); u(380, cupsMediaType)
        u(384, bitsPerColor.toLong()); u(388, bitsPerPixel.toLong()); u(392, bytesPerLine.toLong())
        u(396, colorOrder.toLong()); u(400, colorSpace.toLong()); u(404, compression.toLong())
        u(408, rowCount.toLong()); u(412, rowFeed.toLong()); u(416, rowStep.toLong()); u(420, numColors.toLong())
        b.putFloat(424, borderlessScaling)
        for (i in 0 until 2) b.putFloat(428 + 4 * i, cupsPageSize[i])
        for (i in 0 until 4) b.putFloat(436 + 4 * i, cupsImagingBBox[i])
        for (i in 0 until 16) b.putInt(452 + 4 * i, ints[i])
        for (i in 0 until 16) b.putFloat(516 + 4 * i, reals[i])
        for (i in 0 until 16) str(580 + 64 * i, strings[i])
        str(1668, renderingIntent); str(1732, pageSizeName)
        return b.array()
    }

    private companion object {
        val PLAIN = mapOf("AdvanceDistance" to 256, "AdvanceMedia" to 260, "Collate" to 264, "CutMedia" to 268, "InsertSheet" to 300, "Jog" to 304,
            "LeadingEdge" to 308, "ManualFeed" to 320, "MediaWeight" to 328, "MirrorPrint" to 332, "NegativePrint" to 336, "Orientation" to 344,
            "OutputFaceUp" to 348, "Separations" to 360, "TraySwitch" to 364)
    }
}

/**
 * "PPD + chosen options -> CUPS raster header": the interpretation CUPS (cups-filters' pdftoraster) applies before it hands a page to hpcups. Checked
 * field by field against pdftoraster's real headers on all 883 HPLIP hpcups PPDs.
 */
object CupsHeaders {
    private const val MM = 72.0 / 25.4
    private val STD = listOf(
        210 * MM to 297 * MM, 297 * MM to 420 * MM, 148 * MM to 210 * MM, 105 * MM to 148 * MM, 176 * MM to 250 * MM, 182 * MM to 257 * MM,
        612.0 to 792.0, 612.0 to 1008.0, 522.0 to 756.0, 792.0 to 1224.0, 396.0 to 612.0, 288.0 to 432.0, 360.0 to 504.0, 576.0 to 720.0,
        252.0 to 360.0, 100 * MM to 148 * MM, 110 * MM to 220 * MM, 162 * MM to 229 * MM, 297 * MM to 210 * MM, 216 * MM to 279 * MM,
        8.5 * 72 to 13.0 * 72, 1224.0 to 792.0, 114 * MM to 162 * MM, 89 * MM to 127 * MM, 102 * MM to 152 * MM,
    )

    /** Components per pixel of a CUPS color space. */
    fun numColors(cs: Int) = when (cs) {
        0, 3, 12, 13, 14, 18 -> 1
        1, 4, 5, 15, 16, 19, 20 -> 3
        2, 6, 7, 8, 10, 11, 17 -> 4
        9 -> 6
        else -> 3
    }

    private fun rnd(x: Double) = floor(x + 0.5).toInt()
    private fun pwg(v: Double) = Math.rint(v * 2540.0 / 72.0) * 72.0 / 2540.0   // PWG hundredths of a millimetre, round-half-even

    private fun snap(w: Double, h: Double): Pair<Double, Double> {
        for ((sw, sh) in STD) if (abs(w - sw) < 1.0 && abs(h - sh) < 1.0) return sw to sh
        return w to h
    }

    private fun asDouble(v: Any?): Double = when (v) { is Number -> v.toDouble(); is String -> v.toDoubleOrNull() ?: 0.0; is Boolean -> if (v) 1.0 else 0.0; else -> 0.0 }
    private fun asLong(v: Any?): Long = asDouble(v).toLong()

    /** [selection] maps an option name (PageSize, MediaType, OutputMode, ColorModel, ...) to a choice key; others use the PPD default. */
    fun build(ppd: CupsPpd, selection: Map<String, String>): CupsHeader {
        val h = CupsHeader()
        var pageW = 612.0; var pageH = 792.0
        var size = selection["PageSize"]
        val sizeOpt = ppd.options.firstOrNull { it.name == "PageSize" }
        if (size == null || sizeOpt?.choices?.containsKey(size) != true) size = ppd.defaults["PageSize"]
        for (opt in ppd.options) {
            if (opt.name == "PageRegion") continue
            var choice = if (opt.name == "PageSize") size else selection[opt.name]
            if (choice == null || !opt.choices.containsKey(choice)) choice = ppd.defaults[opt.name]
            val d = opt.choices[choice] ?: continue
            for ((k, v) in d) {
                when {
                    k == "PageSize" -> { val l = v as? List<*>; if (l != null && l.size >= 2) { pageW = asDouble(l[0]); pageH = asDouble(l[1]) } }
                    k == "ImagingBBox" -> {}
                    k.startsWith("cupsInteger") && k.length > 11 -> k.substring(11).toIntOrNull()?.takeIf { it in 0..15 }?.let { h.ints[it] = asLong(v).toInt() }
                    k.startsWith("cupsReal") && k.length > 8 -> k.substring(8).toIntOrNull()?.takeIf { it in 0..15 }?.let { h.reals[it] = asDouble(v).toFloat() }
                    k.startsWith("cupsString") && k.length > 10 -> k.substring(10).toIntOrNull()?.takeIf { it in 0..15 }?.let { h.strings[it] = v?.toString().orEmpty() }
                    k == "HWResolution" -> { val l = v as? List<*>; if (l != null && l.isNotEmpty()) { h.hres = asLong(l[0]).toInt(); h.vres = asLong(l.getOrElse(1) { l[0] }).toInt() } else { h.hres = asLong(v).toInt(); h.vres = h.hres } }
                    k == "Duplex" -> h.duplex = if (asDouble(v) != 0.0) 1 else 0
                    k == "Tumble" -> h.tumble = if (asDouble(v) != 0.0) 1 else 0
                    k == "MediaType" -> h.mediaType = v?.toString().orEmpty()
                    k == "OutputType" -> h.outputType = v?.toString().orEmpty()
                    k == "MediaPosition" -> h.mediaPosition = asLong(v).toInt()
                    k == "NumCopies" -> h.numCopies = asLong(v).toInt()
                    k == "cupsMediaType" -> h.cupsMediaType = asLong(v) and 0xFFFFFFFFL
                    k == "cupsBitsPerColor" -> h.bitsPerColor = asLong(v).toInt()
                    k == "cupsColorSpace" -> h.colorSpace = asLong(v).toInt()
                    k == "cupsColorOrder" -> h.colorOrder = asLong(v).toInt()
                    k == "cupsCompression" || k == "cupsComperssion" -> h.compression = asLong(v).toInt()
                    k == "cupsRowStep" -> h.rowStep = asLong(v).toInt()
                    k == "cupsRowCount" -> h.rowCount = asLong(v).toInt()
                    k == "cupsRowFeed" -> h.rowFeed = asLong(v).toInt()
                    k == "cupsPageSizeName" -> {}
                    else -> h.extra[k] = asLong(v)
                }
            }
        }
        h.pageSizeName = size.orEmpty()
        val dim = ppd.dim[size]; val area = ppd.area[size]
        var pw = dim?.get(0)?.toDouble() ?: pageW; var ph = dim?.get(1)?.toDouble() ?: pageH
        var l = area?.get(0)?.toDouble() ?: 0.0; var b = area?.get(1)?.toDouble() ?: 0.0
        var r = area?.get(2)?.toDouble() ?: pw; var t = area?.get(3)?.toDouble() ?: ph
        val (sw, sh) = snap(pw, ph)
        r = sw - (pw - r); t = sh - (ph - t); pw = sw; ph = sh
        h.pageSize[0] = rnd(pageW); h.pageSize[1] = rnd(pageH)
        val ql = pwg(l); val qb = pwg(b); val qr = pwg(r); val qt = pwg(t)
        h.cupsPageSize[0] = pwg(pw).toFloat(); h.cupsPageSize[1] = pwg(ph).toFloat()
        h.cupsImagingBBox[0] = ql.toFloat(); h.cupsImagingBBox[1] = qb.toFloat(); h.cupsImagingBBox[2] = qr.toFloat(); h.cupsImagingBBox[3] = qt.toFloat()
        h.bbox[0] = rnd(ql); h.bbox[1] = rnd(qb); h.bbox[2] = rnd(qr); h.bbox[3] = rnd(qt)
        h.margins[0] = rnd(ql); h.margins[1] = rnd(qb)
        h.cupsWidth = rnd((qr - ql) * h.hres / 72.0); h.cupsHeight = rnd((qt - qb) * h.vres / 72.0)
        h.numColors = numColors(h.colorSpace)
        h.bitsPerPixel = h.bitsPerColor * h.numColors
        h.bytesPerLine = (h.bitsPerPixel * h.cupsWidth + 7) / 8
        return h
    }
}
