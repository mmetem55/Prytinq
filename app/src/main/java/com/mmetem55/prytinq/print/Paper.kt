package com.mmetem55.prytinq.print

import com.mmetem55.prytinq.printer.PrinterProfile
import com.mmetem55.prytinq.printer.ProfileSize
import kotlin.math.abs

/** Coarse grouping used to organise the paper-size list. */
enum class PaperGroup { STANDARD, PHOTO, ENVELOPE, OTHER }

/**
 * A physical sheet size with its PCL media code (HP "cupsInteger0"). The catalog is the union of every size HPLIP lists for the supported printers
 * ([install]); a printer's own [PrinterProfile] says which of them it can actually print.
 */
data class Paper(val id: String, val label: String, val widthPt: Float, val heightPt: Float, val pclId: Int) {

    val group: PaperGroup get() = when {
        id.startsWith("Env") -> PaperGroup.ENVELOPE
        id.startsWith("Photo") || label.contains("Photo", true) -> PaperGroup.PHOTO
        id.matches(Regex("(A\\d|B\\d|JB\\d|JIS.*|Letter|Legal|Executive|Statement|Tabloid|Ledger|FLSA|Folio|Super.*)")) -> PaperGroup.STANDARD
        else -> PaperGroup.OTHER
    }

    val widthMm get() = widthPt / 72f * 25.4f
    val heightMm get() = heightPt / 72f * 25.4f

    companion object {
        val A4 = Paper("A4", "A4 210x297mm", 595.44f, 841.68f, 26)
        val LETTER = Paper("Letter", "Letter 8.5x11in", 612f, 792f, 2)

        /** Standard sizes some printers support but that may be missing from a given PPD set. */
        private val EXTRAS = listOf(
            Paper("A3", "A3 297x420mm", 841.68f, 1190.4f, 27),
            Paper("Tabloid", "Tabloid 11x17in", 792f, 1224f, 6),
            Paper("B4", "JIS B4 257x364mm", 728.6f, 1031.8f, 46),
        )

        @Volatile var all: List<Paper> = listOf(A4, LETTER)
            private set

        fun fromId(id: String?): Paper = all.firstOrNull { it.id == id } ?: A4

        /** Builds the catalog from the sizes found in the printer profiles. */
        fun install(sizes: List<ProfileSize>) {
            val out = ArrayList<Paper>()
            fun add(p: Paper) {
                if (out.none { it.id == p.id || (it.pclId == p.pclId && abs(it.widthPt - p.widthPt) < 3f && abs(it.heightPt - p.heightPt) < 3f) }) out += p
            }
            sizes.sortedBy { it.id }.forEach { add(Paper(it.id, it.label, it.widthPt, it.heightPt, it.pclId)) }
            EXTRAS.forEach(::add)
            val order = listOf("A3", "A4", "A5", "A6", "Letter", "Legal", "Executive", "Statement")
            all = out.sortedWith(
                compareBy<Paper> { it.group.ordinal }
                    .thenBy { order.indexOf(it.id).let { i -> if (i < 0) 99 else i } }
                    .thenByDescending { it.widthPt * it.heightPt }
            )
        }

        /** Catalog sheet matching [wPt]x[hPt] (tolerance 3 pt, either orientation), or a new one named [label]; adds new ones to [all]. */
        @Synchronized
        fun ensure(wPt: Float, hPt: Float, label: String?): Paper? {
            if (wPt < 36f || hPt < 36f) return null
            val s = minOf(wPt, hPt); val l = maxOf(wPt, hPt)
            all.firstOrNull { abs(it.widthPt - s) < 3f && abs(it.heightPt - l) < 3f }?.let { return it }
            val name = label ?: "${(s / 72f * 25.4f).toInt()}x${(l / 72f * 25.4f).toInt()} mm"
            val p = Paper("ipp_" + name.lowercase().replace(Regex("[^a-z0-9]+"), "_"), name, s, l, 0)
            all = (all + p).sortedWith(compareBy<Paper> { it.group.ordinal }.thenByDescending { it.widthPt * it.heightPt })
            return p
        }

        /** Closest standard sheet to [wPt]x[hPt] (either orientation); null if nothing is within [tolPt]. */
        fun matching(wPt: Float, hPt: Float, tolPt: Float = 6f, among: List<Paper> = all): Paper? {
            val s = minOf(wPt, hPt)
            val l = maxOf(wPt, hPt)
            return among
                .filter { abs(it.widthPt - s) <= tolPt && abs(it.heightPt - l) <= tolPt }
                .minByOrNull { abs(it.widthPt - s) + abs(it.heightPt - l) }
        }
    }
}
