package com.mmetem55.prytinq.create

import java.time.DayOfWeek
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/** Drawing primitives in PostScript points, origin top-left. The Android side (CreatorPdf) interprets them. */
sealed interface Prim
data class FillRect(val x: Float, val y: Float, val w: Float, val h: Float, val color: Int) : Prim
data class StrokeRect(val x: Float, val y: Float, val w: Float, val h: Float, val color: Int, val widthPt: Float) : Prim
data class LineP(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val color: Int, val widthPt: Float, val dashed: Boolean = false) : Prim
/** [align]: 0 left, 1 center, 2 right; [y] is the baseline. */
data class TextP(val x: Float, val y: Float, val text: String, val sizePt: Float, val bold: Boolean = false, val align: Int = 0, val color: Int = BLACK) : Prim
data class PhotoP(val photo: Int, val x: Float, val y: Float, val w: Float, val h: Float, val crop: Crop) : Prim

class PageSpec(val widthPt: Float, val heightPt: Float, val prims: List<Prim>)

const val BLACK = 0xFF000000.toInt()
const val GRAY = 0xFF777777.toInt()
const val LIGHT = 0xFFCCCCCC.toInt()

fun mmToPt(mm: Float) = mm * 72f / 25.4f

/** User crop of a photo inside its frame: [zoom] >= 1 and pan in -1..1 (0 = centered). */
data class Crop(val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f) {
    /** Source rectangle (l, t, r, b) in source pixels that fills a frame of aspect [dw]:[dh] ("cover"). */
    fun srcRect(sw: Float, sh: Float, dw: Float, dh: Float): FloatArray {
        val frameAspect = dw / dh
        var cw = sw
        var ch = sw / frameAspect
        if (ch > sh) { ch = sh; cw = sh * frameAspect }
        val z = zoom.coerceAtLeast(1f)
        cw /= z; ch /= z
        val l = (sw - cw) / 2f + panX.coerceIn(-1f, 1f) * (sw - cw) / 2f
        val t = (sh - ch) / 2f + panY.coerceIn(-1f, 1f) * (sh - ch) / 2f
        return floatArrayOf(l, t, l + cw, t + ch)
    }
}

/** The part of a sheet the content may use: the hardware margins (L, B, R, T in pt) plus a small safety gap. */
class SheetArea(val widthPt: Float, val heightPt: Float, margins: FloatArray, safetyMm: Float = 1.5f) {
    private val s = mmToPt(safetyMm)
    val left = margins[0] + s
    val top = margins[3] + s
    val right = widthPt - margins[2] - s
    val bottom = heightPt - margins[1] - s
    val w get() = right - left
    val h get() = bottom - top

    companion object {
        /** A sheet turned to landscape: the margins are not rotated reliably, so use the largest one on every side. */
        fun landscape(widthPt: Float, heightPt: Float, margins: FloatArray): SheetArea {
            val m = margins.max()
            return SheetArea(heightPt, widthPt, floatArrayOf(m, m, m, m))
        }
    }
}

object CreatorLayouts {

    // ---- QR / barcode label sheets --------------------------------------------------------

    sealed interface LabelContent {
        class Qr(val code: QrCode, val caption: String?) : LabelContent
        class Bar(val bars: BarcodeModules) : LabelContent
    }

    /** Draws one label into the box (x, y, w, h) without its border. */
    fun labelPrims(content: LabelContent, x: Float, y: Float, w: Float, h: Float): List<Prim> {
        val out = ArrayList<Prim>()
        val pad = mmToPt(1.5f)
        when (content) {
            is LabelContent.Qr -> {
                val capH = if (content.caption.isNullOrBlank()) 0f else minOf(h * 0.18f, 12f)
                val n = content.code.size + 8   // 4 modules of quiet zone on every side
                val side = minOf(w - 2 * pad, h - 2 * pad - capH)
                val m = side / n
                val ox = x + (w - m * n) / 2f
                val oy = y + pad
                for (row in 0 until content.code.size) {
                    var col = 0
                    while (col < content.code.size) {
                        if (content.code.isDark(col, row)) {
                            var end = col
                            while (end + 1 < content.code.size && content.code.isDark(end + 1, row)) end++
                            out.add(FillRect(ox + (col + 4) * m, oy + (row + 4) * m, (end - col + 1) * m, m, BLACK))
                            col = end + 1
                        } else col++
                    }
                }
                if (capH > 0f) out.add(TextP(x + w / 2f, y + h - pad - 1f, ellipsize(content.caption!!, 40), minOf(capH * 0.8f, 8f), false, 1))
            }
            is LabelContent.Bar -> {
                val total = content.bars.modules.size + 20   // 10 modules of quiet zone each side
                val m = (w - 2 * pad) / total
                val capH = minOf(h * 0.22f, 12f)
                val barH = h - 2 * pad - capH
                val ox = x + pad + 10 * m
                var i = 0
                while (i < content.bars.modules.size) {
                    if (content.bars.modules[i]) {
                        var j = i
                        while (j + 1 < content.bars.modules.size && content.bars.modules[j + 1]) j++
                        out.add(FillRect(ox + i * m, y + pad, (j - i + 1) * m, barH, BLACK))
                        i = j + 1
                    } else i++
                }
                out.add(TextP(x + w / 2f, y + h - pad - 1f, content.bars.caption, minOf(capH * 0.85f, 9f), false, 1))
            }
        }
        return out
    }

    private fun ellipsize(s: String, max: Int): String {
        val one = s.replace('\n', ' ')
        return if (one.length <= max) one else one.take(max - 1) + "…"
    }

    /** Repeats a label on the sheet: [count] <= 0 fills the page. Returns one or more pages. */
    fun labelSheets(sheetW: Float, sheetH: Float, margins: FloatArray, content: LabelContent, labelWmm: Float, labelHmm: Float, gapMm: Float, count: Int, cutMarks: Boolean): List<PageSpec> {
        val a = SheetArea(sheetW, sheetH, margins)
        val lw = mmToPt(labelWmm); val lh = mmToPt(labelHmm); val gap = mmToPt(gapMm)
        val cols = maxOf(1, ((a.w + gap) / (lw + gap)).toInt())
        val rows = maxOf(1, ((a.h + gap) / (lh + gap)).toInt())
        val perPage = cols * rows
        val total = if (count <= 0) perPage else count
        val pages = ArrayList<PageSpec>()
        var left = total
        while (left > 0) {
            val n = minOf(left, perPage)
            left -= n
            val usedRows = (n + cols - 1) / cols
            val usedCols = if (usedRows == 1) n else cols
            val gridW = usedCols * lw + (usedCols - 1) * gap
            val gridH = usedRows * lh + (usedRows - 1) * gap
            val gx = a.left + (a.w - gridW) / 2f
            val gy = a.top + (a.h - gridH) / 2f
            val prims = ArrayList<Prim>()
            for (i in 0 until n) {
                val x = gx + (i % cols) * (lw + gap)
                val y = gy + (i / cols) * (lh + gap)
                prims += labelPrims(content, x, y, lw, lh)
                if (cutMarks) prims.add(StrokeRect(x, y, lw, lh, LIGHT, 0.5f))
            }
            pages.add(PageSpec(sheetW, sheetH, prims))
        }
        return pages
    }

    // ---- photo sheets ---------------------------------------------------------------------

    data class PhotoSize(val id: String, val wMm: Float, val hMm: Float)

    /** ID/passport sizes and common print sizes (width x height, portrait). */
    val PHOTO_SIZES = listOf(
        PhotoSize("id_35x45", 35f, 45f),
        PhotoSize("id_50x50", 50f, 50f),
        PhotoSize("id_51x51", 51f, 51f),
        PhotoSize("id_40x50", 40f, 50f),
        PhotoSize("id_25x35", 25f, 35f),
        PhotoSize("p_9x13", 89f, 127f),
        PhotoSize("p_10x15", 102f, 152f),
        PhotoSize("p_13x18", 127f, 178f),
        PhotoSize("p_15x20", 152f, 203f),
    )

    class PhotoItem(val photo: Int, val crop: Crop)

    /** Packs [items] (each a frame of [size]) on sheets, optionally with cut lines between them. */
    fun photoSheets(sheetW: Float, sheetH: Float, margins: FloatArray, size: PhotoSize, items: List<PhotoItem>, gapMm: Float, cutLines: Boolean, rotateFrames: Boolean): List<PageSpec> {
        val a = SheetArea(sheetW, sheetH, margins)
        val fw = mmToPt(if (rotateFrames) size.hMm else size.wMm)
        val fh = mmToPt(if (rotateFrames) size.wMm else size.hMm)
        val gap = mmToPt(gapMm)
        val cols = ((a.w + gap) / (fw + gap)).toInt()
        val rows = ((a.h + gap) / (fh + gap)).toInt()
        require(cols >= 1 && rows >= 1) { "size does not fit the sheet" }
        val perPage = cols * rows
        val pages = ArrayList<PageSpec>()
        for (chunk in items.chunked(perPage)) {
            val usedRows = (chunk.size + cols - 1) / cols
            val usedCols = if (usedRows == 1) chunk.size else cols
            val gridW = usedCols * fw + (usedCols - 1) * gap
            val gridH = usedRows * fh + (usedRows - 1) * gap
            val gx = a.left + (a.w - gridW) / 2f
            val gy = a.top + (a.h - gridH) / 2f
            val prims = ArrayList<Prim>()
            chunk.forEachIndexed { i, it ->
                prims.add(PhotoP(it.photo, gx + (i % cols) * (fw + gap), gy + (i / cols) * (fh + gap), fw, fh, it.crop))
            }
            if (cutLines) {
                // hairlines along the frame edges, extended a few mm past the grid (never into the photo)
                val ext = mmToPt(3f)
                for (c in 0..usedCols) {
                    val x = if (c == 0) gx - gap / 2f else if (c == usedCols) gx + gridW + gap / 2f else gx + c * (fw + gap) - gap / 2f
                    prims.add(LineP(x, gy - ext, x, gy - 1f, LIGHT, 0.4f)); prims.add(LineP(x, gy + gridH + 1f, x, gy + gridH + ext, LIGHT, 0.4f))
                }
                for (r in 0..usedRows) {
                    val y = if (r == 0) gy - gap / 2f else if (r == usedRows) gy + gridH + gap / 2f else gy + r * (fh + gap) - gap / 2f
                    prims.add(LineP(gx - ext, y, gx - 1f, y, LIGHT, 0.4f)); prims.add(LineP(gx + gridW + 1f, y, gx + gridW + ext, y, LIGHT, 0.4f))
                }
            }
            pages.add(PageSpec(sheetW, sheetH, prims))
        }
        return pages
    }

    // ---- collage --------------------------------------------------------------------------

    /** A cell in a cols x rows grid. */
    class GridCell(val col: Int, val row: Int, val colSpan: Int = 1, val rowSpan: Int = 1)
    class CollageLayout(val id: String, val cols: Int, val rows: Int, val cells: List<GridCell>)

    val COLLAGES = listOf(
        CollageLayout("two_rows", 1, 2, listOf(GridCell(0, 0), GridCell(0, 1))),
        CollageLayout("two_cols", 2, 1, listOf(GridCell(0, 0), GridCell(1, 0))),
        CollageLayout("big_two", 2, 2, listOf(GridCell(0, 0, 1, 2), GridCell(1, 0), GridCell(1, 1))),
        CollageLayout("grid4", 2, 2, listOf(GridCell(0, 0), GridCell(1, 0), GridCell(0, 1), GridCell(1, 1))),
        CollageLayout("big_five", 3, 3, listOf(GridCell(0, 0, 2, 2), GridCell(2, 0), GridCell(2, 1), GridCell(0, 2), GridCell(1, 2), GridCell(2, 2))),
        CollageLayout("grid6", 2, 3, (0 until 6).map { GridCell(it % 2, it / 2) }),
        CollageLayout("grid9", 3, 3, (0 until 9).map { GridCell(it % 3, it / 3) }),
    )

    /** One page: cell i shows photo [photos]\[i % photos.size] (or an empty light frame when there are none). */
    fun collage(sheetW: Float, sheetH: Float, margins: FloatArray, layout: CollageLayout, photoIndexOfCell: List<Int?>, crops: List<Crop>, gapMm: Float, landscape: Boolean): PageSpec {
        val a = if (landscape) SheetArea.landscape(sheetW, sheetH, margins) else SheetArea(sheetW, sheetH, margins)
        val gap = mmToPt(gapMm)
        val cw = (a.w - gap * (layout.cols - 1)) / layout.cols
        val ch = (a.h - gap * (layout.rows - 1)) / layout.rows
        val prims = ArrayList<Prim>()
        layout.cells.forEachIndexed { i, c ->
            val x = a.left + c.col * (cw + gap)
            val y = a.top + c.row * (ch + gap)
            val w = c.colSpan * cw + (c.colSpan - 1) * gap
            val h = c.rowSpan * ch + (c.rowSpan - 1) * gap
            val p = photoIndexOfCell.getOrNull(i)
            if (p == null) prims.add(StrokeRect(x, y, w, h, LIGHT, 0.5f)) else prims.add(PhotoP(p, x, y, w, h, crops.getOrElse(i) { Crop() }))
        }
        return if (landscape) PageSpec(a.widthPt + 0f, a.heightPt + 0f, prims) else PageSpec(sheetW, sheetH, prims)
    }

    // ---- calendar -------------------------------------------------------------------------

    /** One month page: title, optional header photo (frame returned in [PhotoP]), weekday header and day grid. */
    fun calendarMonth(sheetW: Float, sheetH: Float, margins: FloatArray, ym: YearMonth, mondayFirst: Boolean, photo: Int?, crop: Crop, locale: Locale): PageSpec {
        val a = SheetArea(sheetW, sheetH, margins)
        val prims = ArrayList<Prim>()
        var y = a.top
        if (photo != null) {
            val ph = a.h * 0.38f
            prims.add(PhotoP(photo, a.left, y, a.w, ph, crop))
            y += ph + mmToPt(4f)
        }
        val title = ym.month.getDisplayName(TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.titlecase(locale) } + " " + ym.year
        val titleSize = 26f
        prims.add(TextP(a.left, y + titleSize, title, titleSize, true))
        y += titleSize + mmToPt(5f)

        val first = if (mondayFirst) DayOfWeek.MONDAY else DayOfWeek.SUNDAY
        val colW = a.w / 7f
        val days = (0 until 7).map { first.plus(it.toLong()) }
        days.forEachIndexed { i, d ->
            prims.add(TextP(a.left + i * colW + colW / 2f, y + 10f, d.getDisplayName(TextStyle.SHORT_STANDALONE, locale), 10f, true, 1, GRAY))
        }
        y += 16f
        val lead = (ym.atDay(1).dayOfWeek.value - first.value + 7) % 7
        val rows = (lead + ym.lengthOfMonth() + 6) / 7
        val rowH = (a.bottom - y) / rows
        for (r in 0..rows) prims.add(LineP(a.left, y + r * rowH, a.right, y + r * rowH, LIGHT, 0.5f))
        for (c in 0..7) prims.add(LineP(a.left + c * colW, y, a.left + c * colW, y + rows * rowH, LIGHT, 0.5f))
        for (day in 1..ym.lengthOfMonth()) {
            val idx = lead + day - 1
            val col = idx % 7; val row = idx / 7
            val weekend = ym.atDay(day).dayOfWeek.let { it == DayOfWeek.SATURDAY || it == DayOfWeek.SUNDAY }
            prims.add(TextP(a.left + col * colW + 4f, y + row * rowH + 13f, day.toString(), 12f, false, 0, if (weekend) 0xFFB00020.toInt() else BLACK))
        }
        return PageSpec(sheetW, sheetH, prims)
    }
}
