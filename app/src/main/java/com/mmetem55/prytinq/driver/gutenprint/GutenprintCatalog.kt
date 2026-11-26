package com.mmetem55.prytinq.driver.gutenprint

import android.content.Context
import com.mmetem55.prytinq.printer.Brand
import org.json.JSONArray
import org.json.JSONObject

/** One paper size as Gutenprint reports it: sheet size and printable area in points (y measured from the sheet's top edge). */
data class GpSize(val name: String, val label: String, val w: Float, val h: Float, val left: Float, val bottomY: Float, val right: Float, val topY: Float) {
    /** Hardware margins left, bottom, right, top in points. */
    val margins: FloatArray get() = floatArrayOf(left, h - bottomY, w - right, topY)
}

/** A named choice (Gutenprint keyword + label), e.g. MediaType "Plain" / "Plain Paper". */
data class GpChoice(val name: String, val label: String)

/**
 * A printer model of Gutenprint 5.3.5 (`assets/gutenprint/catalog.json`, generated from libgutenprint itself): [family] is the driver module (canon,
 * escp2, pcl, lexmark, dyesub, dpl, ps, raw), [brandName] the manufacturer.
 */
data class GpModel(
    val driver: String, val name: String, val family: String, val brandName: String, val modelId: Int, val mdl: String, val deviceId: String,
    val sizes: List<GpSize>, val defaultSize: String,
    val media: List<GpChoice>, val defaultMedia: String,
    val slots: List<GpChoice>, val defaultSlot: String,
    val resolutions: List<GpChoice>, val defaultResolution: String,
    val qualities: List<GpChoice>, val defaultQuality: String,
    val duplex: Boolean, val bw: Boolean, val color: Boolean,
    /** Gutenprint offers its "FullBleed" (borderless) parameter for this printer. */
    val borderless: Boolean = false,
) {
    /** Logo brand: Canon, Epson and HP have one; every other maker is [Brand.OTHER] (use [brandName] to label it). */
    val brand: Brand get() = Brand.fromText(brandName)

    fun size(name: String) = sizes.firstOrNull { it.name == name }
    fun sizeFor(wPt: Float, hPt: Float) = sizes.firstOrNull { it.name != "Custom" && Math.abs(it.w - wPt) < 3f && Math.abs(it.h - hPt) < 3f }

    /** Index of [quality] in the list the filter indexes (or -1 = printer default). */
    fun qualityIndex(quality: String?) = qualities.indexOfFirst { it.name == quality }.takeIf { quality != null } ?: -1
    fun resolutionIndex(res: String?) = resolutions.indexOfFirst { it.name == res }.takeIf { res != null } ?: -1

    /**
     * Index (in [resolutions], the list the filter indexes) of the coarsest plain resolution the model offers, for the "fast draft" mode: the fewest printed
     * dots, hence the least dithering work.
     */
    val draftResolutionIndex: Int? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (family !in DRAFT_FAMILIES) return@lazy null
        fun dots(n: String): Long? = RES_NAME.matchEntire(n)?.let { m ->
            val x = m.groupValues[1].toLong(); x * (m.groupValues[2].ifEmpty { m.groupValues[1] }.toLong())
        }
        var best = -1; var bestKey = Long.MAX_VALUE
        var most = 0L
        resolutions.forEachIndexed { i, r ->
            val d = dots(r.name) ?: return@forEachIndexed
            if (d > most) most = d
            val key = d * 4 + (if (RES_NAME.matchEntire(r.name)!!.groupValues[3].isNotEmpty()) 0 else 1)
            if (key < bestKey) { bestKey = key; best = i }
        }
        if (best < 0) return@lazy null
        val dd = dots(resolutions[best].name)!!
        val def = dots(defaultResolution)
        // no gain when the coarsest choice is the only one, or is not below the printer's default resolution
        if (dd >= most || (def != null && dd >= def)) null else best
    }

    /** Index of the "None" (manual control) quality, so that an explicit resolution is not overridden by a quality preset; -1 when absent. */
    val manualQualityIndex: Int get() = qualities.indexOfFirst { it.name == "None" }

    companion object {
        private val DRAFT_FAMILIES = setOf("escp2", "canon", "pcl", "lexmark")
        private val RES_NAME = Regex("^(\\d+)(?:x(\\d+))?(?:dpi|sw|mw|hq\\d*)?(_draft)?$")
    }
}

object GutenprintCatalog {
    @Volatile private var all: List<GpModel> = emptyList()
    private var byNorm: Map<String, List<GpModel>> = emptyMap()
    private var byMdl: Map<String, List<GpModel>> = emptyMap()
    private var loaded = false

    val models: List<GpModel> get() = all
    val count: Int get() = all.size

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val root = JSONObject(context.assets.open("gutenprint/catalog.json").bufferedReader().use { it.readText() })
            val t = root.getJSONObject("tabs")
            fun JSONArray.arrays() = (0 until length()).map { getJSONArray(it) }
            val ps = t.getJSONArray("ps").arrays().map { tab -> tab.arrays().map { s ->
                GpSize(s.getString(0), s.getString(1), s.getDouble(2).toFloat(), s.getDouble(3).toFloat(), s.getDouble(4).toFloat(),
                    s.getDouble(5).toFloat(), s.getDouble(6).toFloat(), s.getDouble(7).toFloat())
            } }
            fun choices(key: String) = t.getJSONArray(key).arrays().map { tab -> tab.arrays().map { GpChoice(it.getString(0), it.getString(1)) } }
            val mt = choices("mt"); val sl = choices("is"); val rs = choices("rs"); val q = choices("q")
            val arr = root.getJSONArray("models")
            all = (0 until arr.length()).map { arr.getJSONObject(it) }.map { m ->
                GpModel(m.getString("d"), m.getString("n"), m.getString("f"), m.getString("b"), m.getInt("m"), m.getString("mdl"), m.getString("id"),
                    ps[m.getInt("ps")], m.getString("psd"), mt[m.getInt("mt")], m.getString("mtd"), sl[m.getInt("is")], m.getString("isd"),
                    rs[m.getInt("rs")], m.getString("rsd"), q[m.getInt("q")], m.getString("qd"),
                    m.getInt("dx") == 1, m.getInt("bw") == 1, m.getInt("col") == 1, m.optInt("fb") == 1)
            }
            byNorm = all.groupBy { norm(it.name) }
            byMdl = all.filter { it.mdl.isNotBlank() }.groupBy { norm(it.mdl) }
        }
    }

    private val noise = listOf("canon", "epson", "hewlett", "packard", "lexmark", "kodak", "pixma", "series", "printer", "allinone", "multifunction", "inkjet")

    /** Lower-case, no maker word, no punctuation: "Canon PIXMA iP4300" and "Canon iP4300 series" both become "ip4300". */
    fun norm(s: String?): String {
        var t = s.orEmpty().lowercase().replace("all-in-one", "allinone")
        t = t.replace(Regex("\\bhp\\b"), " ")
        for (w in noise) t = t.replace(w, " ")
        return t.filter { it.isLetterOrDigit() }
    }

    fun byDriver(driver: String) = all.firstOrNull { it.driver == driver }

    /**
     * The model for an IEEE-1284 id (`MDL:iP4300;`), a USB product name or a make-and-model string (mDNS `ty`, SNMP hrDeviceDescr, IPP
     * printer-make-and-model, Bluetooth name). Any of the three may be null.
     */
    fun find(deviceId: String? = null, productName: String? = null, makeAndModel: String? = null): GpModel? {
        val mdl = deviceId?.let { Regex("(?:MDL|MODEL):([^;]*);", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        val candidates = listOf(mdl, productName, makeAndModel).map { norm(it) }.filter { it.length >= 3 }
        for (c in candidates) byMdl[c]?.let { return it.first() }
        for (c in candidates) byNorm[c]?.let { return it.first() }
        for (c in candidates) {
            if (c.length < 4) continue
            // only keys that carry a model number: "photo" must not match every "... Photosmart ..." string
            val hits = byNorm.filterKeys { k -> k.length >= 4 && k.any { it.isDigit() } && (c.contains(k) || k.contains(c)) }
            val best = hits.keys.maxByOrNull { it.length } ?: continue
            return hits.getValue(best).first()
        }
        return null
    }
}
