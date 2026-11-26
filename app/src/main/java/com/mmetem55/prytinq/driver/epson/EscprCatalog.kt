package com.mmetem55.prytinq.driver.epson

import com.mmetem55.prytinq.printer.MediaKind
import com.mmetem55.prytinq.printer.PrintMode
import com.mmetem55.prytinq.printer.PrinterProfile
import com.mmetem55.prytinq.printer.ProfileSize
import android.content.Context
import com.mmetem55.prytinq.print.ColorMode
import com.mmetem55.prytinq.print.Paper
import org.json.JSONArray
import org.json.JSONObject

/** One paper size of an ESC/P-R model, straight from Epson's PPD: key, label, sheet size and printable area (points). */
data class EscprSize(val key: String, val label: String, val w: Float, val h: Float, val left: Float, val bottom: Float, val right: Float, val top: Float) {
    val borderless get() = key.startsWith("T") && label.contains("Borderless", true)
}

/** One MediaType of the PPD (paper type + quality in one key, e.g. PLAIN_NORMAL) with its raster resolution. */
data class EscprMedia(val key: String, val label: String, val dpi: Int)

/**
 * The PPD `*UIConstraints` the app enforces: (MediaType, borderless PageSize) pairs that cannot be combined, and the media types / page sizes that cannot
 * be printed double-sided. Everything else is left to the driver.
 */
class EscprConstraints(val borderlessForbidden: Set<Pair<String, String>>, val duplexMedia: Set<String>, val duplexSizes: Set<String>) {
    companion object { val NONE = EscprConstraints(emptySet(), emptySet(), emptySet()) }
}

/** A printer Epson's open-source ESC/P-R driver supports (620 models), from `assets/escpr_models.json`. */
data class EscprModel(
    val ppdName: String, val mdl: String, val color: Boolean, val mono: Boolean,
    val sizes: List<EscprSize>, val media: List<EscprMedia>, val defaultSize: String?, val defaultMedia: String?,
    /** The PPD lists `*Duplex DuplexNoTumble`: the model has a duplex unit. */
    val duplex: Boolean = false,
    val constraints: EscprConstraints = EscprConstraints.NONE,
) {
    fun size(key: String) = sizes.firstOrNull { it.key == key }

    /** The borderless twin ("TA4" for "A4") of PPD size [sizeKey], or null when the model has none. */
    fun borderlessSize(sizeKey: String?) = sizeKey?.let { k -> sizes.firstOrNull { it.borderless && it.key == "T$k" } }

    /** Borderless on PPD size [sizeKey] with PPD MediaType [mediaKey] ("PHOTO_NORMAL"): the twin size exists and the PPD does not forbid the pair. */
    fun canBorderless(sizeKey: String?, mediaKey: String) =
        borderlessSize(sizeKey) != null && (mediaKey to "T$sizeKey") !in constraints.borderlessForbidden

    /** Duplex on PPD size [sizeKey] with PPD MediaType [mediaKey]. */
    fun canDuplex(sizeKey: String?, mediaKey: String) =
        duplex && mediaKey !in constraints.duplexMedia && (sizeKey == null || sizeKey !in constraints.duplexSizes)

    /** True when borderless is possible for at least one size with at least one media type. */
    val hasBorderless: Boolean get() = sizes.any { it.borderless }
    fun sizeFor(wPt: Float, hPt: Float) =
        sizes.firstOrNull { !it.borderless && Math.abs(it.w - wPt) < 3f && Math.abs(it.h - hPt) < 3f }
    val dpi: Int get() = media.firstOrNull()?.dpi ?: 360
}

object EscprCatalog {
    @Volatile private var models: List<EscprModel> = emptyList()
    private var loaded = false

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val root = JSONObject(context.assets.open("escpr_models.json").bufferedReader().use { it.readText() })
            fun JSONArray.objs() = (0 until length()).map { getJSONArray(it) }
            val sizeTabs = root.getJSONArray("sizes").objs().map { t ->
                (0 until t.length()).map { i -> t.getJSONArray(i) }.map { s ->
                    EscprSize(s.getString(0), s.getString(1), s.getDouble(2).toFloat(), s.getDouble(3).toFloat(),
                        s.getDouble(4).toFloat(), s.getDouble(5).toFloat(), s.getDouble(6).toFloat(), s.getDouble(7).toFloat())
                }
            }
            val mediaTabs = root.getJSONArray("media").objs().map { t ->
                (0 until t.length()).map { i -> t.getJSONArray(i) }.map { EscprMedia(it.getString(0), it.getString(1), it.getInt(2)) }
            }
            val consTabs = root.optJSONArray("cons")?.let { ct ->
                (0 until ct.length()).map { i ->
                    val t = ct.getJSONArray(i)
                    fun strs(a: JSONArray) = (0 until a.length()).map { a.getString(it) }.toSet()
                    val pairs = t.getJSONArray(0).let { a -> (0 until a.length()).map { j -> a.getJSONArray(j).let { it.getString(0) to it.getString(1) } }.toSet() }
                    EscprConstraints(pairs, strs(t.getJSONArray(1)), strs(t.getJSONArray(2)))
                }
            }
            val arr = root.getJSONArray("models")
            models = (0 until arr.length()).map { arr.getJSONObject(it) }.map { m ->
                EscprModel(m.getString("n"), m.getString("m"), m.getInt("c") == 1, m.getInt("k") == 1,
                    sizeTabs[m.getInt("ps")], mediaTabs[m.getInt("pm")], m.optString("ds").ifBlank { null }, m.optString("dm").ifBlank { null },
                    duplex = m.optInt("dx") == 1,
                    constraints = if (m.has("cx") && consTabs != null) consTabs[m.getInt("cx")] else EscprConstraints.NONE)
            }
        }
    }

    private fun norm(s: String?) = s.orEmpty().lowercase().replace("epson", "").replace("series", "").filter { it.isLetterOrDigit() }

    /** Matches the printer's IEEE-1284 id (`MDL:L3250 Series;`) or USB product name against the PPD model list. */
    fun find(deviceId: String?, productName: String?): EscprModel? {
        val mdl = deviceId?.let { Regex("(?:MDL|MODEL):([^;]*);", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        for (candidate in listOf(mdl, productName)) {
            val n = norm(candidate)
            if (n.isEmpty()) continue
            models.firstOrNull { norm(it.mdl) == n }?.let { return it }
        }
        return null
    }

    val count get() = models.size
    val all: List<EscprModel> get() = models
}

/** Builds the app's [PrinterProfile] (what the settings screen offers) from an ESC/P-R model. */
object EscprProfiles {
    private val suffixes = linkedMapOf("SUPERDRAFT" to ("FastDraft" to -3), "DRAFT" to ("Draft" to -2), "NORMAL" to ("Normal" to 0), "HIGH" to ("Best" to 1))

    private fun split(key: String): Pair<String, String> {
        for (s in suffixes.keys) if (key.endsWith("_$s")) return key.removeSuffix("_$s") to s
        return key to "NORMAL"
    }

    fun profileFor(m: EscprModel): PrinterProfile {
        val sizes = m.sizes.filter { !it.borderless }.mapNotNull { s ->
            val paper = Paper.ensure(s.w, s.h, s.label) ?: return@mapNotNull null
            ProfileSize(paper.id, paper.label, paper.widthPt, paper.heightPt, paper.pclId, floatArrayOf(s.left, s.bottom, s.w - s.right, s.h - s.top))
        }.distinctBy { it.id }
        val margins = sizes.firstOrNull()?.margins ?: floatArrayOf(8.4f, 8.4f, 8.4f, 8.4f)
        val dpi = m.dpi
        val bases = m.media.map { split(it.key).first }.distinct()
        val present = m.media.map { split(it.key) }.toSet()
        val usedSuffixes = suffixes.keys.filter { s -> present.any { it.second == s } }
        val modes = usedSuffixes.map { s -> val (id, out) = suffixes.getValue(s); PrintMode(id, id, out, dpi, dpi) }
            .ifEmpty { listOf(PrintMode("Normal", "Normal", 0, dpi, dpi)) }
        val media = bases.map { b ->
            val label = m.media.first { split(it.key).first == b }.label.substringBefore(" - ")
            MediaKind(b, label, 0, 0)
        }
        val cons = ArrayList<List<String>>()
        for (b in bases) for (s in usedSuffixes) if ((b to s) !in present) cons += listOf("OutputMode", suffixes.getValue(s).first, "MediaType", b)
        val colors = ArrayList<ColorMode>(); val ids = LinkedHashMap<ColorMode, String>()
        if (m.color) { colors += ColorMode.COLOR; ids[ColorMode.COLOR] = "COLOR" }
        if (m.mono || !m.color) { colors += ColorMode.GRAY; ids[ColorMode.GRAY] = "MONO" }
        // profile size id (Paper.id) -> the PPD page-size key it came from, for the borderless / duplex rules
        val keyByPaper = HashMap<String, String>()
        m.sizes.filter { !it.borderless }.forEach { s -> Paper.ensure(s.w, s.h, s.label)?.let { keyByPaper.putIfAbsent(it.id, s.key) } }
        val duplexFn = { sizeId: String?, mediaId: String, modeId: String -> m.canDuplex(sizeId?.let { keyByPaper[it] }, mediaKey(m, mediaId, modeId)) }
        val borderlessFn = { sizeId: String?, mediaId: String, modeId: String -> m.canBorderless(sizeId?.let { keyByPaper[it] }, mediaKey(m, mediaId, modeId)) }
        return PrinterProfile("escpr-" + m.mdl.hashCode().toUInt().toString(16), margins, 0, null, sizes.ifEmpty {
            listOf(Paper.A4, Paper.LETTER).map { ProfileSize(it.id, it.label, it.widthPt, it.heightPt, it.pclId, null) }
        }, media, modes, colors, ids, cons,
            duplexAllowed = duplexFn.takeIf { m.duplex },
            borderlessAllowed = borderlessFn.takeIf { m.hasBorderless })
    }

    /** The PPD MediaType key for a chosen media base + mode id (falls back to the model default). */
    fun mediaKey(m: EscprModel, mediaBase: String, modeId: String): String {
        val suffix = suffixes.entries.firstOrNull { it.value.first == modeId }?.key ?: "NORMAL"
        val key = "${mediaBase}_$suffix"
        return m.media.firstOrNull { it.key == key }?.key ?: m.defaultMedia ?: m.media.first().key
    }
}
