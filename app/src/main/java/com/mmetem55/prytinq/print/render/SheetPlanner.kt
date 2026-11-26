package com.mmetem55.prytinq.print.render

import com.mmetem55.prytinq.print.Orientation
import com.mmetem55.prytinq.print.PageSelection
import com.mmetem55.prytinq.print.PrintSettings
import com.mmetem55.prytinq.print.Scaling
import android.graphics.Matrix

/** One logical page placed on a physical sheet: [toSheet] maps page points to physical-sheet points. */
class Placement(val pageIndex: Int, val toSheet: Matrix)

/** One physical sheet (portrait paper as fed into the printer) with the pages composed on it. */
class Sheet(val placements: List<Placement>, val landscape: Boolean)

/** Turns a page list + [PrintSettings] into physical sheets: selection, ordering, n-up, rotation, fit/fill. */
class SheetPlanner(
    private val settings: PrintSettings,
    /** Hardware margins of the chosen paper: left, bottom, right, top (points). */
    margins: FloatArray,
    private val sizeOf: (Int) -> Pair<Float, Float>,
) {
    private val marginLeft = margins[0]
    private val marginBottom = margins[1]
    private val marginRight = margins[2]
    private val marginTop = margins[3]
    val paperW = settings.paper.widthPt
    val paperH = settings.paper.heightPt

    /** Printable (imaging) rectangle in physical-sheet points: the part the print head can actually reach. */
    val imagingLeft = marginLeft
    val imagingTop = marginTop
    val imagingWidth = paperW - marginLeft - marginRight
    val imagingHeight = paperH - marginTop - marginBottom

    /** Source page indices after range and odd/even have been applied (document order). */
    fun selectPages(pageCount: Int): List<Int> {
        val pages = parseRange(settings.pageRange, pageCount)
        return when (settings.pageSelection) {
            PageSelection.ALL -> pages
            PageSelection.ODD -> pages.filter { (it + 1) % 2 == 1 }
            PageSelection.EVEN -> pages.filter { (it + 1) % 2 == 0 }
        }
    }

    /** Reverse reorders whole sheets (so n-up still reads left-to-right inside each sheet). */
    fun plan(pageCount: Int): List<Sheet> {
        val sheets = selectPages(pageCount).chunked(settings.pagesPerSheet).map { planSheet(it) }
        return if (settings.reverse) sheets.reversed() else sheets
    }

    private fun planSheet(pages: List<Int>): Sheet {
        val n = settings.pagesPerSheet
        val (fw, fh) = sizeOf(pages.first())
        val firstIsLandscape = fw > fh
        val landscape = when (settings.orientation) {
            Orientation.PORTRAIT -> false
            Orientation.LANDSCAPE -> true
            Orientation.AUTO -> if (n == 2) !firstIsLandscape else firstIsLandscape
        }

        // Logical sheet = the sheet as the reader sees it (rotated for landscape).
        val lw = if (landscape) paperH else paperW
        val lh = if (landscape) paperW else paperH
        // Printable rectangle expressed in logical coordinates (rotation maps physical right edge to logical top).
        val pl: Float; val pt: Float; val pr: Float; val pb: Float
        if (!landscape) {
            pl = marginLeft; pt = marginTop; pr = lw - marginRight; pb = lh - marginBottom
        } else {
            pl = marginTop; pt = marginRight; pr = lw - marginBottom; pb = lh - marginLeft
        }
        val m = if (n == 1 && settings.scaling != Scaling.ACTUAL) settings.extraMarginPt else if (n > 1) maxOf(settings.extraMarginPt, 0f) else 0f
        val areaL = pl + m; val areaT = pt + m; val areaR = pr - m; val areaB = pb - m

        val gap = if (n > 1) 8f else 0f
        val (cols, rows) = bestGrid(n, areaR - areaL, areaB - areaT, gap, fw, fh)
        val cellW = (areaR - areaL - gap * (cols - 1)) / cols
        val cellH = (areaB - areaT - gap * (rows - 1)) / rows

        val rot = Matrix().apply {
            if (landscape) setValues(floatArrayOf(0f, -1f, paperW, 1f, 0f, 0f, 0f, 0f, 1f))
        }

        val placements = pages.mapIndexed { i, pageIndex ->
            val (pw, ph) = sizeOf(pageIndex)
            val col = i % cols
            val row = i / cols
            val cx = areaL + col * (cellW + gap)
            val cy = areaT + row * (cellH + gap)
            val scale: Float
            val tx: Float
            val ty: Float
            if (n == 1 && settings.scaling == Scaling.ACTUAL) {
                scale = 1f
                tx = (lw - pw) / 2f
                ty = (lh - ph) / 2f
            } else {
                val fit = minOf(cellW / pw, cellH / ph)
                val fill = maxOf(cellW / pw, cellH / ph)
                scale = if (n == 1 && settings.scaling == Scaling.FILL) fill else fit
                tx = cx + (cellW - pw * scale) / 2f
                ty = cy + (cellH - ph * scale) / 2f
            }
            val logical = Matrix().apply { setScale(scale, scale); postTranslate(tx, ty) }
            logical.postConcat(rot)
            Placement(pageIndex, logical)
        }
        return Sheet(placements, landscape)
    }

    /** Grid (columns, rows) with at least [n] cells that makes the pages largest on the printable area. */
    private fun bestGrid(n: Int, areaW: Float, areaH: Float, gap: Float, pw: Float, ph: Float): Pair<Int, Int> {
        if (n <= 1) return 1 to 1
        var best = 1 to n
        var bestScale = -1f
        var bestCells = Int.MAX_VALUE
        for (c in 1..n) {
            val r = (n + c - 1) / c
            val cw = (areaW - gap * (c - 1)) / c
            val ch = (areaH - gap * (r - 1)) / r
            val sc = minOf(cw / pw, ch / ph)
            val cells = c * r
            if (sc > bestScale + 1e-4f || (kotlin.math.abs(sc - bestScale) <= 1e-4f && cells < bestCells)) {
                best = c to r; bestScale = sc; bestCells = cells
            }
        }
        return best
    }

    companion object {
        /** "1-3,5,8-" → zero-based indices clamped to [pageCount]; blank/invalid → all pages. */
        fun parseRange(text: String, pageCount: Int): List<Int> {
            if (pageCount <= 0) return emptyList()
            if (text.isBlank()) return (0 until pageCount).toList()
            val out = LinkedHashSet<Int>()
            for (tokenRaw in text.split(',', ';', ' ')) {
                val token = tokenRaw.trim()
                if (token.isEmpty()) continue
                val dash = token.indexOf('-')
                if (dash < 0) {
                    token.toIntOrNull()?.let { if (it in 1..pageCount) out += it - 1 }
                } else {
                    val a = token.substring(0, dash).trim().toIntOrNull() ?: 1
                    val b = token.substring(dash + 1).trim().toIntOrNull() ?: pageCount
                    for (p in a.coerceAtLeast(1)..b.coerceAtMost(pageCount)) out += p - 1
                }
            }
            return if (out.isEmpty()) (0 until pageCount).toList() else out.toList()
        }
    }
}
