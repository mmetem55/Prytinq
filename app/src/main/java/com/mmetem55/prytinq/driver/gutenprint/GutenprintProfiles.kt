package com.mmetem55.prytinq.driver.gutenprint

import com.mmetem55.prytinq.print.ColorMode
import com.mmetem55.prytinq.print.Paper
import com.mmetem55.prytinq.printer.MediaKind
import com.mmetem55.prytinq.printer.PrintMode
import com.mmetem55.prytinq.printer.PrinterProfile
import com.mmetem55.prytinq.printer.ProfileSize

/** Builds the app's [PrinterProfile] (what the settings screen offers) from a Gutenprint model. */
object GutenprintProfiles {

    /** Mode id of the "fast draft" preset: the model's coarsest plain resolution (see [GpModel.draftResolutionIndex]), rendered at 150 dpi. */
    const val DRAFT_ID = "GpDraft"

    /** Source-raster resolution the app renders at for a Gutenprint quality preset; Gutenprint resamples to the printer's. */
    fun renderDpi(quality: String): Int = when (quality) {
        "Fast", "FastEconomy", "Economy", "Draft" -> 150
        "High", "Best", "Photo", "HighPhoto", "UltraPhoto" -> 600
        else -> 300
    }

    fun profileFor(m: GpModel): PrinterProfile {
        val sizes = m.sizes.filter { it.name != "Custom" && it.w > 20f && it.h > 20f }.mapNotNull { s ->
            val p = Paper.ensure(s.w, s.h, s.label) ?: return@mapNotNull null
            ProfileSize(p.id, p.label, p.widthPt, p.heightPt, p.pclId, s.margins)
        }.distinctBy { it.id }.ifEmpty {
            listOf(Paper.A4, Paper.LETTER).map { ProfileSize(it.id, it.label, it.widthPt, it.heightPt, it.pclId, null) }
        }
        val margins = sizes.firstNotNullOfOrNull { it.margins } ?: floatArrayOf(8.5f, 8.5f, 8.5f, 8.5f)
        val qs = m.qualities.filter { it.name != "None" }
        val qualityModes = qs.mapIndexed { i, q -> val d = renderDpi(q.name); PrintMode(q.name, q.label, i, d, d) }
            .ifEmpty { listOf(PrintMode("Standard", "Standard", 0, 300, 300)) }
        // outputType -1 keeps the preset out of defaultMode() (which looks for 0) and lists it first
        val modes = if (m.draftResolutionIndex != null) listOf(PrintMode(DRAFT_ID, "Draft (fastest)", -1, 150, 150)) + qualityModes else qualityModes
        val media = m.media.map { MediaKind(it.name, it.label, 0, 0) }.ifEmpty { listOf(MediaKind("auto", "Automatic", 0, 0)) }
        val colors = ArrayList<ColorMode>(); val ids = LinkedHashMap<ColorMode, String>()
        if (m.color || !m.bw) { colors += ColorMode.COLOR; ids[ColorMode.COLOR] = "Color" }
        if (m.bw) { colors += ColorMode.GRAY; ids[ColorMode.GRAY] = "BW" }
        // Gutenprint offers "Duplex" / "FullBleed" per printer; the engines apply them (back-side flip, overspray), so any size / paper type is passed on.
        val yes = { _: String?, _: String, _: String -> true }
        return PrinterProfile("gp-" + m.driver, margins, 0, null, sizes, media, modes, colors, ids, emptyList(),
            duplexAllowed = yes.takeIf { m.duplex }, borderlessAllowed = yes.takeIf { m.borderless })
    }
}
