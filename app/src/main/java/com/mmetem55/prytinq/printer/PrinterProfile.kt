package com.mmetem55.prytinq.printer

import com.mmetem55.prytinq.driver.common.CupsOption
import com.mmetem55.prytinq.driver.common.CupsPpd
import com.mmetem55.prytinq.driver.common.HpDriverData
import com.mmetem55.prytinq.print.ColorMode
import com.mmetem55.prytinq.print.Paper
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** A print-quality mode of a printer (HPLIP PPD `OutputMode`): quality code plus raster resolution. */
data class PrintMode(val id: String, val label: String, val outputType: Int, val hres: Int, val vres: Int) {
    /** Fast → good ordering used for display. */
    val rank get() = outputType
}

/** A paper type of a printer (HPLIP PPD `MediaType`). */
data class MediaKind(val id: String, val label: String, val code: Int, val subtype: Int)

/** A sheet size a printer accepts, with its PCL media code and (optionally) its own hardware margins. */
data class ProfileSize(val id: String, val label: String, val widthPt: Float, val heightPt: Float, val pclId: Int, val margins: FloatArray?)

/**
 * HP PostScript printers (HPLIP's `hpps` models: LaserJets, Business Inkjets, DesignJets ...): what the PostScript job writer needs from the model's
 * PPD.
 */
class PsDriverData(
    /** PostScript language level of the interpreter (2 or 3); level 3 can take Flate-compressed images. */
    val level: Int,
    val color: Boolean,
    val duplex: Boolean,
    val mode: String,
    val pjl: String,
    val jclBegin: String,
    val jclInterpreter: String,
    val jclEnd: String,
    /** Smallest `HWResolution` of 600 dpi or more the PPD offers (the "Best" mode asks for it), 0 = none. */
    val bestResolution: Int,
)

/**
 * Everything the app needs to know to drive one HP printer family, generated from HPLIP's own PPD files (`prnt/ppd` + `hpcups.drv.in`): margins, mech
 * offset, paper sizes, paper types, quality modes, color modes and the UI constraints between them.
 */
class PrinterProfile(
    val id: String,
    /** Hardware margins left, bottom, right, top in points. */
    val margins: FloatArray,
    val mechOffset: Int,
    val mechOffsetBSize: Int?,
    val sizes: List<ProfileSize>,
    val media: List<MediaKind>,
    val modes: List<PrintMode>,
    val colorModes: List<ColorMode>,
    private val colorIds: Map<ColorMode, String>,
    private val constraints: List<List<String>>,
    /** hpcups driver data (PPD option tables + attributes) for HP models; null for IPP / Epson / generic profiles. */
    val hp: HpDriverData? = null,
    /**
     * Double-sided / borderless support of the driver for this model (Epson ESC/P-R and Gutenprint only; null = the model or driver has no such feature, so
     * the settings screen hides it).
     */
    val duplexAllowed: ((sizeId: String?, mediaId: String, modeId: String) -> Boolean)? = null,
    val borderlessAllowed: ((sizeId: String?, mediaId: String, modeId: String) -> Boolean)? = null,
    /** PostScript driver data for HP PostScript-only models (hpps); null for every other printer. */
    val ps: PsDriverData? = null,
) {
    val marginLeft get() = margins[0]
    val marginBottom get() = margins[1]
    val marginRight get() = margins[2]
    val marginTop get() = margins[3]

    /** Profile entry matching [paper] by PCL code and size, or null if this printer cannot print it. */
    fun sizeFor(paper: Paper): ProfileSize? =
        sizes.firstOrNull { it.pclId == paper.pclId && abs(it.widthPt - paper.widthPt) < 3f && abs(it.heightPt - paper.heightPt) < 3f }
            ?: sizes.firstOrNull { it.id == paper.id }

    fun supports(paper: Paper) = sizeFor(paper) != null

    /** The model can print double-sided at all / borderless at all (for some paper); drives whether the controls are shown. */
    val hasDuplex get() = duplexAllowed != null
    val hasBorderless get() = borderlessAllowed != null
    fun canDuplex(paper: Paper, mediaId: String, modeId: String) = duplexAllowed?.invoke(sizeFor(paper)?.id, mediaId, modeId) == true
    fun canBorderless(paper: Paper, mediaId: String, modeId: String) = borderlessAllowed?.invoke(sizeFor(paper)?.id, mediaId, modeId) == true

    fun marginsFor(paper: Paper): FloatArray = sizeFor(paper)?.margins ?: margins

    fun mechOffsetFor(paper: Paper): Int =
        if (paper.widthPt > 612f && mechOffsetBSize != null) mechOffsetBSize else mechOffset

    fun mode(id: String?): PrintMode = modes.firstOrNull { it.id == id } ?: defaultMode()
    fun media(id: String?): MediaKind = media.firstOrNull { it.id == id } ?: media.firstOrNull() ?: MediaKind("Plain", "Plain", 0, 0)

    fun defaultMode(): PrintMode = modes.firstOrNull { it.id == "Normal" } ?: modes.firstOrNull { it.outputType == 0 } ?: modes.first()

    /** True when HPLIP's UIConstraints forbid this combination. */
    fun conflicts(modeId: String, mediaId: String, color: ColorMode): Boolean {
        val values = mapOf("OutputMode" to modeId, "MediaType" to mediaId, "ColorModel" to colorModelId(color))
        return constraints.any { c -> values[c[0]] == c[1] && values[c[2]] == c[3] }
    }

    private fun colorModelId(c: ColorMode) = colorIds[c] ?: ""

    /** The PPD `ColorModel` choice for [c], or null when this printer has no such mode. */
    fun colorChoiceFor(c: ColorMode): String? = colorIds[c]

    /** Options for each setting that do not conflict with the other two current choices. */
    fun compatibleModes(mediaId: String, color: ColorMode) = modes.filter { !conflicts(it.id, mediaId, color) }
    fun compatibleMedia(modeId: String, color: ColorMode) = media.filter { !conflicts(modeId, it.id, color) }
    fun compatibleColors(modeId: String, mediaId: String) = colorModes.filter { !conflicts(modeId, mediaId, it) }

    companion object {
        fun fromJson(o: JSONObject, dicts: List<Map<String, Any?>> = emptyList()): PrinterProfile {
            fun arr(name: String) = o.getJSONArray(name)
            fun <T> JSONArray.mapObjects(f: (JSONArray) -> T): List<T> = (0 until length()).map { f(getJSONArray(it)) }
            val m = arr("margins")
            val ids = LinkedHashMap<ColorMode, String>()
            arr("colors").mapObjects { it.getString(0) to it.getInt(2) }.forEach { (id, step) ->
                val mode = when (step) { 0 -> ColorMode.COLOR; 1 -> ColorMode.GRAY; 2 -> ColorMode.BLACK_ONLY; else -> null }
                if (mode != null && mode !in ids) ids[mode] = id
            }
            if (ids.isEmpty()) ids[ColorMode.COLOR] = "RGB"
            val colors = ids.keys.toList()
            val ps = o.optJSONObject("ps")?.let { p ->
                PsDriverData(
                    p.optInt("ll", 2), p.optInt("c") == 1, p.optInt("d") == 1, p.optString("m", "raw"), p.optString("pj"),
                    p.optString("jb"), p.optString("ji"), p.optString("je"), p.optInt("hr"),
                )
            }
            return PrinterProfile(
                id = o.getString("id"),
                margins = floatArrayOf(m.getDouble(0).toFloat(), m.getDouble(1).toFloat(), m.getDouble(2).toFloat(), m.getDouble(3).toFloat()),
                mechOffset = o.optInt("mech", 0),
                mechOffsetBSize = if (o.isNull("mechB")) null else o.optInt("mechB"),
                sizes = arr("sizes").mapObjects { s ->
                    val mg = if (s.isNull(5)) null else s.getJSONArray(5).let { a -> FloatArray(4) { a.getDouble(it).toFloat() } }
                    ProfileSize(s.getString(0), s.getString(1), s.getDouble(2).toFloat(), s.getDouble(3).toFloat(), s.getInt(4), mg)
                },
                media = arr("media").mapObjects { MediaKind(it.getString(0), it.getString(1), it.getInt(2), it.getInt(3)) },
                modes = arr("modes").mapObjects { PrintMode(it.getString(0), it.getString(1), it.getInt(2), it.getInt(3), it.getInt(4)) }
                    .sortedBy { it.outputType },
                colorModes = colors,
                colorIds = ids,
                constraints = arr("cons").mapObjects { c -> listOf(c.getString(0), c.getString(1), c.getString(2), c.getString(3)) },
                hp = if (o.has("cups")) hpData(o, dicts) else null,
                // A PostScript printer takes the duplex mode from the PPD's Duplex option (setpagedevice /Duplex): any paper, any quality.
                duplexAllowed = if (ps?.duplex == true) { _, _, _ -> true } else null,
                ps = ps,
            )
        }

        /** JSON value -> plain Kotlin (Long/Double/String/Boolean/List/null), for the PPD dictionaries. */
        private fun plain(v: Any?): Any? = when (v) {
            null, JSONObject.NULL -> null
            is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }
            is Int -> v.toLong()
            else -> v
        }

        private fun floatMap(o: JSONObject): Map<String, FloatArray> =
            o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } } }

        private fun hpData(o: JSONObject, dicts: List<Map<String, Any?>>): HpDriverData {
            val c = o.getJSONObject("cups")
            val d = c.getJSONObject("d")
            val options = c.getJSONArray("o").let { oa ->
                (0 until oa.length()).map { i ->
                    val e = oa.getJSONArray(i)
                    val ch = e.getJSONArray(1)
                    val map = LinkedHashMap<String, Map<String, Any?>>()
                    for (j in 0 until ch.length()) { val pr = ch.getJSONArray(j); map[pr.getString(0)] = dicts[pr.getInt(1)] }
                    CupsOption(e.getString(0), map)
                }
            }
            val attrs = o.optJSONObject("attrs")?.let { a -> a.keys().asSequence().associateWith { a.getString(it) } } ?: emptyMap()
            return HpDriverData(
                CupsPpd(d.keys().asSequence().associateWith { d.getString(it) }, options, floatMap(c.getJSONObject("a")), floatMap(c.getJSONObject("m"))),
                attrs,
            )
        }

        /** Decodes the shared dictionary table of printers.json (schema 2). */
        fun decodeDicts(a: JSONArray): List<Map<String, Any?>> = (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            o.keys().asSequence().associateWith { k -> plain(o.get(k)) }
        }
    }
}
