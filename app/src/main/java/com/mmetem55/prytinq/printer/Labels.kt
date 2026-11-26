package com.mmetem55.prytinq.printer

import android.content.Context
import com.mmetem55.prytinq.R

/** Localised names for the HP quality modes and paper types; unknown ids fall back to HPLIP's English label. */
object Labels {
    fun quality(ctx: Context, m: PrintMode): String {
        val dpi = if (m.hres == m.vres) "${m.hres} dpi" else "${m.hres}×${m.vres} dpi"
        return "${qualityName(ctx, m)} · $dpi"
    }

    private fun qualityName(ctx: Context, m: PrintMode): String = when (m.id) {
        "FastDraft" -> if (m.label.contains("Draft", true) && m.outputType <= -2) ctx.getString(R.string.quality_fast_draft) else m.label
        "Draft" -> ctx.getString(R.string.quality_draft)
        "FastNormal" -> ctx.getString(R.string.quality_fast_normal)
        "Normal" -> ctx.getString(R.string.quality_normal)
        "Best" -> ctx.getString(R.string.quality_best)
        "Photo" -> ctx.getString(R.string.quality_photo)
        "Auto" -> ctx.getString(R.string.quality_auto)
        "GpDraft" -> ctx.getString(R.string.gp_quality_draft_fastest)
        else -> m.label
    }

    fun media(ctx: Context, k: MediaKind): String = when (k.id) {
        "Plain", "Plain1" -> ctx.getString(R.string.media_plain)
        "PlainPaperLight", "Recycled" -> ctx.getString(R.string.media_recycled)
        "Glossy", "FastGlossy", "FastGlossy1", "Photo" -> ctx.getString(R.string.media_photo)
        "TransparencyFilm" -> ctx.getString(R.string.media_transparency)
        "CoatedMatte", "Coated", "Coated1", "Coated2" -> ctx.getString(R.string.media_matte)
        "Brochure", "BrochureGlosy", "CoatedBrochure", "Brochure3" -> ctx.getString(R.string.media_brochure)
        "BrochureHagaki" -> ctx.getString(R.string.media_hagaki)
        "stationery", "stationery-inkjet", "stationery-lightweight" -> ctx.getString(R.string.media_plain)
        "photographic", "photographic-glossy", "photographic-high-gloss", "photographic-semi-gloss", "photographic-satin" -> ctx.getString(R.string.media_photo)
        "photographic-matte" -> ctx.getString(R.string.media_matte)
        "auto" -> ctx.getString(R.string.quality_auto)
        else -> k.label
    }
}
