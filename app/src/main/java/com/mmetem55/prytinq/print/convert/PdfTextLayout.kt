package com.mmetem55.prytinq.print.convert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import kotlin.math.max
import kotlin.math.min

// --------------------------------------------------------------------------- Block model shared by all document readers.
// ---------------------------------------------------------------------------

internal const val ALIGN_LEFT = 0
internal const val ALIGN_CENTER = 1
internal const val ALIGN_RIGHT = 2
internal const val ALIGN_JUSTIFY = 3

internal const val VERT_NONE = 0
internal const val VERT_SUPER = 1
internal const val VERT_SUB = 2

internal val WINDOWS_1252: Charset = Charset.forName("windows-1252")

/** Resolved paragraph layout parameters; all lengths in PostScript points. */
internal class ParaStyle(
    val align: Int = ALIGN_LEFT,
    val spaceBeforePt: Float = 0f,
    val spaceAfterPt: Float = 0f,
    val lineMult: Float = 1f,
    val leftPt: Float = 0f,
    val rightPt: Float = 0f,
    /** Relative to [leftPt]; negative means a hanging indent. */
    val firstLinePt: Float = 0f,
    /** Base text size, used for unstyled text and empty lines. */
    val fontSizePt: Float = 11f,
)

internal sealed class Block

internal class ParaBlock(val text: CharSequence, val style: ParaStyle) : Block()

/** Lazily loaded image; [widthPt]/[heightPt] of 0 mean "use the intrinsic size". */
internal class ImageBlock(
    val widthPt: Float,
    val heightPt: Float,
    val align: Int,
    val loader: () -> ByteArray?,
) : Block()

internal class TableCell(val blocks: List<Block>, val colSpan: Int = 1)

internal class TableBlock(
    val rows: List<List<TableCell>>,
    val colWidthsPt: FloatArray? = null,
    val borders: Boolean = true,
    val paddingPt: Float = 3f,
) : Block()

internal object PageBreakBlock : Block()

internal object RuleBlock : Block()

// --------------------------------------------------------------------------- Cascading style properties (nullable = "not specified at this level").
// ---------------------------------------------------------------------------

internal class RunStyle(
    var bold: Boolean? = null,
    var italic: Boolean? = null,
    var underline: Boolean? = null,
    var strike: Boolean? = null,
    var sizePt: Float? = null,
    var color: Int? = null,
    var family: String? = null,
    var vertAlign: Int? = null,
    var hidden: Boolean? = null,
) {
    fun mergeFrom(o: RunStyle?): RunStyle {
        if (o == null) return this
        o.bold?.let { bold = it }
        o.italic?.let { italic = it }
        o.underline?.let { underline = it }
        o.strike?.let { strike = it }
        o.sizePt?.let { sizePt = it }
        o.color?.let { color = it }
        o.family?.let { family = it }
        o.vertAlign?.let { vertAlign = it }
        o.hidden?.let { hidden = it }
        return this
    }

    fun copy(): RunStyle = RunStyle().mergeFrom(this)
}

internal class ParaProps(
    var align: Int? = null,
    var before: Float? = null,
    var after: Float? = null,
    var lineMult: Float? = null,
    var left: Float? = null,
    var right: Float? = null,
    var firstLine: Float? = null,
    var breakBefore: Boolean? = null,
    var breakAfter: Boolean? = null,
    var numId: Int? = null,
    var ilvl: Int? = null,
    var styleId: String? = null,
) {
    fun mergeFrom(o: ParaProps?): ParaProps {
        if (o == null) return this
        o.align?.let { align = it }
        o.before?.let { before = it }
        o.after?.let { after = it }
        o.lineMult?.let { lineMult = it }
        o.left?.let { left = it }
        o.right?.let { right = it }
        o.firstLine?.let { firstLine = it }
        o.breakBefore?.let { breakBefore = it }
        o.breakAfter?.let { breakAfter = it }
        o.numId?.let { numId = it }
        o.ilvl?.let { ilvl = it }
        o.styleId?.let { styleId = it }
        return this
    }

    fun copy(): ParaProps = ParaProps().mergeFrom(this)
}

/** Text size span with a fractional point size (AbsoluteSizeSpan only takes ints). */
internal class PointSizeSpan(private val size: Float) : MetricAffectingSpan() {
    override fun updateMeasureState(textPaint: TextPaint) {
        textPaint.textSize = size
    }

    override fun updateDrawState(tp: TextPaint) {
        tp.textSize = size
    }
}

/** Appends [text] with spans describing [s]; hidden runs are dropped. */
internal fun SpannableStringBuilder.appendStyled(text: CharSequence, s: RunStyle, defaultSizePt: Float) {
    if (text.isEmpty() || s.hidden == true) return
    val start = length
    append(text)
    val end = length
    fun span(o: Any) = setSpan(o, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    s.family?.let { span(TypefaceSpan(it)) }
    val b = s.bold == true
    val i = s.italic == true
    if (b || i) {
        span(StyleSpan(if (b && i) Typeface.BOLD_ITALIC else if (b) Typeface.BOLD else Typeface.ITALIC))
    }
    if (s.underline == true) span(UnderlineSpan())
    if (s.strike == true) span(StrikethroughSpan())
    val size = (s.sizePt ?: defaultSizePt).coerceIn(2f, 200f)
    when (s.vertAlign) {
        VERT_SUPER -> {
            span(PointSizeSpan(size * 0.7f))
            span(SuperscriptSpan())
        }
        VERT_SUB -> {
            span(PointSizeSpan(size * 0.7f))
            span(SubscriptSpan())
        }
        else -> span(PointSizeSpan(size))
    }
    s.color?.let { if (it != Color.BLACK) span(ForegroundColorSpan(it)) }
}

/**
 * Collects the output of one source paragraph: text chunks, images and page breaks inside it become separate blocks, spacing before goes on the first
 * block and spacing after on the last one.
 */
internal class ParagraphSink(private val out: MutableList<Block>) {
    var props = ParaProps()
    var fontSize = 11f
    var text = SpannableStringBuilder()
        private set
    val trailing = ArrayList<Block>()
    private var emitted = false

    private fun emit(last: Boolean) {
        val p = props
        val style = ParaStyle(
            align = p.align ?: ALIGN_LEFT,
            spaceBeforePt = if (emitted) 0f else (p.before ?: 0f).coerceIn(0f, 200f),
            spaceAfterPt = if (last) (p.after ?: 0f).coerceIn(0f, 200f) else 0f,
            lineMult = (p.lineMult ?: 1f).coerceIn(0.6f, 4f),
            leftPt = p.left ?: 0f,
            rightPt = p.right ?: 0f,
            firstLinePt = p.firstLine ?: 0f,
            fontSizePt = fontSize,
        )
        out.add(ParaBlock(text, style))
        emitted = true
        text = SpannableStringBuilder()
    }

    fun pageBreak() {
        if (text.isNotEmpty()) emit(false)
        out.add(PageBreakBlock)
    }

    fun image(b: ImageBlock) {
        if (text.isNotEmpty()) emit(false)
        out.add(b)
        emitted = true
    }

    fun finish() {
        if (text.isNotEmpty() || !emitted) emit(true)
        out.addAll(trailing)
        trailing.clear()
    }
}

// --------------------------------------------------------------------------- Small parsing helpers shared by the readers.
// ---------------------------------------------------------------------------

internal fun localName(n: String): String {
    val i = n.indexOf(':')
    return if (i >= 0) n.substring(i + 1) else n
}

/** Attribute lookup by local name, ignoring the namespace prefix. */
internal fun XmlPullParser.attr(local: String): String? {
    for (i in 0 until attributeCount) {
        if (localName(getAttributeName(i)) == local) return getAttributeValue(i)
    }
    return null
}

/**
 * Walks the subtree of the current element (or the whole document when called at START_DOCUMENT) and returns at its end tag. Children that [onStart] does
 * not consume are descended into transparently, so their children are reported too.
 */
internal fun XmlPullParser.forEachNode(onStart: (String) -> Unit, onText: ((String) -> Unit)?) {
    val startDepth = depth
    while (true) {
        when (next()) {
            XmlPullParser.START_TAG -> onStart(localName(name))
            XmlPullParser.TEXT -> if (onText != null) onText(text)
            XmlPullParser.END_TAG -> if (depth == startDepth) return
            XmlPullParser.END_DOCUMENT -> return
        }
    }
}

internal fun XmlPullParser.forEachChild(onStart: (String) -> Unit) = forEachNode(onStart, null)

internal fun XmlPullParser.skipElement() = forEachNode({}, null)

/** All text inside the current element. */
internal fun XmlPullParser.readText(): String {
    val sb = StringBuilder()
    forEachNode({}, { sb.append(it) })
    return sb.toString()
}

internal fun newXmlParser(input: InputStream): XmlPullParser =
    Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setInput(input, null)
    }

private val LENGTH_RE = Regex("^\\s*(-?[0-9]*\\.?[0-9]+)\\s*([a-z%]*)")

/** Parses a CSS/ODF length ("1.5cm", "12pt", "0.5in") into points; null for percentages/unknown. */
internal fun parseLengthPt(v: String?): Float? {
    if (v == null) return null
    val m = LENGTH_RE.find(v.lowercase()) ?: return null
    val n = m.groupValues[1].toFloatOrNull() ?: return null
    return when (m.groupValues[2]) {
        "pt", "" -> n
        "in", "inch" -> n * 72f
        "cm" -> n * 72f / 2.54f
        "mm" -> n * 72f / 25.4f
        "pc" -> n * 12f
        "px" -> n * 0.75f
        else -> null
    }
}

/** "FF0000" / "#ff0000" -> opaque ARGB, null for "auto" or malformed values. */
internal fun parseHexColor(v: String?): Int? {
    val s = v?.trim()?.removePrefix("#") ?: return null
    if (s.length != 6) return null
    val rgb = s.toIntOrNull(16) ?: return null
    return rgb or 0xFF000000.toInt()
}

private val MONO_FONTS = listOf("courier", "consolas", "mono", "menlo", "lucida console", "monaco", "fixedsys", "terminal")
private val SERIF_FONTS = listOf(
    "times", "georgia", "cambria", "garamond", "book antiqua", "palatino", "serif", "minion",
    "baskerville", "century schoolbook", "constantia", "bookman", "didot", "bodoni",
)

/** Maps a font face name to an Android generic family; [fallback] when the name is not recognised. */
internal fun fontFamilyFor(name: String?, fallback: String? = "sans-serif"): String? {
    val n = name?.lowercase()?.trim()?.trim('"', '\'') ?: return null
    if (n.isEmpty()) return null
    if (MONO_FONTS.any { n.contains(it) }) return "monospace"
    if (!n.contains("sans") && SERIF_FONTS.any { n.contains(it) }) return "serif"
    if (n.contains("sans") || n.contains("arial") || n.contains("helvetica") || n.contains("calibri")) return "sans-serif"
    return fallback
}

private val ROMAN = listOf(
    1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC",
    50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I",
)

internal fun toRoman(value: Int): String {
    if (value <= 0 || value >= 4000) return value.toString()
    var n = value
    val sb = StringBuilder()
    for ((v, s) in ROMAN) {
        while (n >= v) {
            sb.append(s)
            n -= v
        }
    }
    return sb.toString()
}

internal fun toLetters(value: Int): String {
    if (value <= 0) return value.toString()
    val ch = 'a' + (value - 1) % 26
    return ch.toString().repeat((value - 1) / 26 + 1)
}

// --------------------------------------------------------------------------- Layout engine: paginates blocks onto PdfDocument pages.
// ---------------------------------------------------------------------------

internal const val MAX_PAGES = 500
private const val MAX_IMAGE_SIDE = 1600

internal class PdfLayoutEngine(
    private val pageWidth: Int,
    private val pageHeight: Int,
    private val margin: Float,
) {
    val contentWidth: Float = pageWidth - 2 * margin
    private val contentHeight: Float = pageHeight - 2 * margin
    private val bottom: Float = pageHeight - margin

    private lateinit var doc: PdfDocument
    private lateinit var canvas: Canvas
    private var page: PdfDocument.Page? = null
    private var pageCount = 0
    private var y = 0f
    private var pageHasContent = false
    private var truncated = false
    private val pageBitmaps = ArrayList<Bitmap>()

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.6f
        color = Color.rgb(80, 80, 80)
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private class PageLimitReached : RuntimeException()

    private class CellItem(
        val top: Float,
        val layout: StaticLayout?,
        val dx: Float,
        val bytes: ByteArray?,
        val dims: FloatArray?,
        val align: Int,
    )

    private class CellLayout(val x: Float, val width: Float, val pad: Float, val items: List<CellItem>, val height: Float)

    /** Lays out [blocks] and writes the resulting PDF to [out]. */
    fun render(blocks: List<Block>, out: File) {
        doc = PdfDocument()
        try {
            startNewPage()
            try {
                for (b in blocks) drawBlock(b)
            } catch (e: PageLimitReached) {
                truncated = true
            }
            if (truncated) drawTruncationNote()
            finishCurrentPage()
            FileOutputStream(out).use { doc.writeTo(it) }
        } finally {
            page?.let { p -> runCatching { doc.finishPage(p) } }
            page = null
            recyclePageBitmaps()
            doc.close()
        }
    }

    private fun finishCurrentPage() {
        page?.let { doc.finishPage(it) }
        page = null
        recyclePageBitmaps()
    }

    private fun recyclePageBitmaps() {
        for (b in pageBitmaps) b.recycle()
        pageBitmaps.clear()
    }

    private fun startNewPage() {
        if (pageCount >= MAX_PAGES) {
            truncated = true
            throw PageLimitReached()
        }
        finishCurrentPage()
        pageCount++
        val p = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageCount).create())
        page = p
        canvas = p.canvas
        y = margin
        pageHasContent = false
    }

    private fun drawTruncationNote() {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 9f
            color = Color.DKGRAY
            typeface = Typeface.DEFAULT_BOLD
        }
        val ty = min(y + 12f, pageHeight - 4f)
        canvas.drawText("[truncated: output limited to $MAX_PAGES pages]", margin, ty, paint)
    }

    private fun drawBlock(b: Block) {
        when (b) {
            is ParaBlock -> drawParagraph(b)
            is ImageBlock -> drawImage(b)
            is TableBlock -> drawTable(b)
            PageBreakBlock -> if (pageHasContent) startNewPage()
            RuleBlock -> drawRule()
        }
    }

    private fun drawRule() {
        if (bottom - y < 8f && pageHasContent) startNewPage()
        y += 4f
        canvas.drawLine(margin, y, margin + contentWidth, y, borderPaint)
        y += 4f
        pageHasContent = true
    }

    /** Builds the StaticLayout for [b] at [width]; returns it with its x offset. */
    private fun buildLayout(b: ParaBlock, width: Float): Pair<StaticLayout, Float> {
        val st = b.style
        val base = max(0f, min(st.leftPt, st.leftPt + st.firstLinePt)).coerceAtMost(width * 0.6f)
        val w = max(24f, width - base - max(0f, st.rightPt)).toInt()
        val maxIndent = (w * 0.6f).toInt()
        val first = (st.leftPt + st.firstLinePt - base).toInt().coerceIn(0, maxIndent)
        val rest = (st.leftPt - base).toInt().coerceIn(0, maxIndent)
        var text: CharSequence = b.text
        if ((first > 0 || rest > 0) && text.isNotEmpty()) {
            val ssb = SpannableStringBuilder(text)
            ssb.setSpan(LeadingMarginSpan.Standard(first, rest), 0, ssb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            text = ssb
        }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = st.fontSizePt
            color = Color.BLACK
        }
        val alignment = when (st.align) {
            ALIGN_CENTER -> Layout.Alignment.ALIGN_CENTER
            ALIGN_RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, w)
            .setAlignment(alignment)
            .setLineSpacing(0f, st.lineMult)
            .setIncludePad(false)
        if (st.align == ALIGN_JUSTIFY) builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        return builder.build() to base
    }

    private fun drawParagraph(b: ParaBlock) {
        val st = b.style
        if (pageHasContent) y += st.spaceBeforePt
        val (layout, dx) = buildLayout(b, contentWidth)
        val n = layout.lineCount
        var line = 0
        while (line < n) {
            val top = layout.getLineTop(line)
            val avail = bottom - y
            var end = line
            while (end < n && layout.getLineBottom(end) - top <= avail) end++
            if (end == line) {
                if (pageHasContent) {
                    startNewPage()
                    continue
                }
                end = line + 1 // a single line taller than the page: draw it clipped
            }
            val endBottom = layout.getLineBottom(end - 1)
            canvas.save()
            canvas.translate(margin + dx, y - top)
            canvas.clipRect(-margin - dx, top.toFloat(), pageWidth.toFloat(), endBottom.toFloat())
            layout.draw(canvas)
            canvas.restore()
            y += (endBottom - top).toFloat()
            pageHasContent = true
            line = end
            if (line < n) startNewPage()
        }
        y += st.spaceAfterPt
    }

    /** Returns [displayW, displayH, srcW, srcH] or null when the bytes are not a decodable image. */
    private fun imageDims(b: ImageBlock, bytes: ByteArray, maxW: Float, maxH: Float): FloatArray? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val aspect = o.outHeight.toFloat() / o.outWidth
        var w: Float
        var h: Float
        if (b.widthPt > 0f) {
            w = b.widthPt
            h = if (b.heightPt > 0f) b.heightPt else w * aspect
        } else if (b.heightPt > 0f) {
            h = b.heightPt
            w = h / aspect
        } else {
            w = o.outWidth * 0.75f // assume 96 dpi
            h = w * aspect
        }
        if (w > maxW) {
            h *= maxW / w
            w = maxW
        }
        if (h > maxH) {
            w *= maxH / h
            h = maxH
        }
        if (w < 1f || h < 1f) return null
        return floatArrayOf(w, h, o.outWidth.toFloat(), o.outHeight.toFloat())
    }

    private fun loadBytes(b: ImageBlock): ByteArray? =
        try {
            b.loader()
        } catch (e: Exception) {
            null
        }

    private fun drawBitmap(bytes: ByteArray, d: FloatArray, x: Float, top: Float) {
        val srcMax = max(d[2], d[3]).toInt()
        var sample = 1
        while (srcMax / sample > MAX_IMAGE_SIDE) sample *= 2
        val decoded: Bitmap? = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: OutOfMemoryError) {
            null
        }
        val bmp = decoded ?: return
        canvas.drawBitmap(bmp, null, RectF(x, top, x + d[0], top + d[1]), bitmapPaint)
        // The page records a reference; recycle only after the page is finished.
        pageBitmaps.add(bmp)
    }

    private fun alignOffset(align: Int, avail: Float, w: Float): Float = when (align) {
        ALIGN_CENTER -> (avail - w) / 2f
        ALIGN_RIGHT -> avail - w
        else -> 0f
    }

    private fun drawImage(b: ImageBlock) {
        val bytes = loadBytes(b) ?: return
        val d = imageDims(b, bytes, contentWidth, contentHeight) ?: return
        if (d[1] > bottom - y && pageHasContent) startNewPage()
        drawBitmap(bytes, d, margin + alignOffset(b.align, contentWidth, d[0]), y)
        y += d[1] + 3f
        pageHasContent = true
    }

    /** Nested tables and page breaks are not supported inside cells; they are flattened. */
    private fun flatten(blocks: List<Block>): List<Block> {
        if (blocks.none { it is TableBlock || it is PageBreakBlock }) return blocks
        val out = ArrayList<Block>()
        for (b in blocks) {
            when (b) {
                is TableBlock -> b.rows.forEach { r -> r.forEach { c -> out.addAll(flatten(c.blocks)) } }
                PageBreakBlock -> {}
                else -> out.add(b)
            }
        }
        return out
    }

    private fun columnWidths(t: TableBlock, ncols: Int): FloatArray {
        val w = FloatArray(ncols)
        val given = t.colWidthsPt
        val positive = given?.filter { it > 0f } ?: emptyList()
        if (positive.isNotEmpty()) {
            val avg = positive.average().toFloat()
            for (i in 0 until ncols) {
                val g = if (given != null && i < given.size) given[i] else 0f
                w[i] = if (g > 0f) g else avg
            }
        } else {
            w.fill(contentWidth / ncols)
        }
        for (i in 0 until ncols) w[i] = max(w[i], 6f)
        val sum = w.sum()
        if (sum > contentWidth) {
            val k = contentWidth / sum
            for (i in 0 until ncols) w[i] *= k
        }
        return w
    }

    private fun measureCell(cell: TableCell, x: Float, w: Float, pad: Float): CellLayout {
        val inner = max(8f, w - 2 * pad)
        val items = ArrayList<CellItem>()
        var h = pad
        var first = true
        for (b in flatten(cell.blocks)) {
            if (b is ParaBlock) {
                if (!first) h += b.style.spaceBeforePt
                val (layout, dx) = buildLayout(b, inner)
                items.add(CellItem(h, layout, dx, null, null, ALIGN_LEFT))
                h += layout.height + b.style.spaceAfterPt
                first = false
            } else if (b is ImageBlock) {
                val bytes = loadBytes(b)
                val d = if (bytes != null) imageDims(b, bytes, inner, contentHeight * 0.9f) else null
                if (bytes != null && d != null) {
                    items.add(CellItem(h, null, 0f, bytes, d, b.align))
                    h += d[1] + 2f
                    first = false
                }
            }
        }
        return CellLayout(x, w, pad, items, h + pad)
    }

    private fun drawCell(c: CellLayout, rowY: Float) {
        val x = c.x + c.pad
        for (item in c.items) {
            val layout = item.layout
            val bytes = item.bytes
            val dims = item.dims
            if (layout != null) {
                canvas.save()
                canvas.translate(x + item.dx, rowY + item.top)
                layout.draw(canvas)
                canvas.restore()
            } else if (bytes != null && dims != null) {
                drawBitmap(bytes, dims, x + alignOffset(item.align, c.width - 2 * c.pad, dims[0]), rowY + item.top)
            }
        }
    }

    private fun drawTable(t: TableBlock) {
        if (t.rows.isEmpty()) return
        val ncols = t.rows.maxOf { r -> r.sumOf { it.colSpan.coerceAtLeast(1) } }.coerceAtLeast(1)
        val widths = columnWidths(t, ncols)
        if (pageHasContent) y += 3f
        for (row in t.rows) {
            val cells = ArrayList<CellLayout>()
            var col = 0
            var x = margin
            for (cell in row) {
                if (col >= ncols) break
                val span = cell.colSpan.coerceIn(1, ncols - col)
                var w = 0f
                for (k in col until col + span) w += widths[k]
                cells.add(measureCell(cell, x, w, t.paddingPt))
                x += w
                col += span
            }
            val rowH = max(cells.maxOfOrNull { it.height } ?: 0f, 4f)
            if (rowH > bottom - y && pageHasContent) startNewPage()
            if (rowH > bottom - y) {
                // Row taller than a whole page: fall back to flowing its cells as paragraphs.
                for (cell in row) for (b in flatten(cell.blocks)) drawBlock(b)
                drawRule()
                continue
            }
            for (c in cells) {
                drawCell(c, y)
                if (t.borders) canvas.drawRect(c.x, y, c.x + c.width, y + rowH, borderPaint)
            }
            y += rowH
            pageHasContent = true
        }
        y += 6f
    }
}
