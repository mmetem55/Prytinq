package com.mmetem55.prytinq.print.convert

import android.text.SpannableStringBuilder
import android.text.TextPaint
import org.xmlpull.v1.XmlPullParser
import java.math.BigDecimal
import java.math.MathContext
import java.net.URLDecoder
import java.util.TreeMap
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// --------------------------------------------------------------------------- Zip / OPC helpers
// ---------------------------------------------------------------------------

private const val MAX_ENTRY_BYTES = 40L * 1024 * 1024
private const val EMU_PER_PT = 12700f
private val HEADING_SIZES = floatArrayOf(24f, 18f, 15f, 13f, 12f, 11f)

internal fun ZipFile.readEntryBytes(path: String): ByteArray? {
    val e = getEntry(path)
        ?: runCatching { getEntry(URLDecoder.decode(path, "UTF-8")) }.getOrNull()
        ?: return null
    if (e.size > MAX_ENTRY_BYTES) return null
    return getInputStream(e).use { it.readBytes() }
}

internal fun <T> ZipFile.parseEntry(path: String, block: (XmlPullParser) -> T): T? {
    val e = getEntry(path) ?: return null
    return getInputStream(e).use { block(newXmlParser(it)) }
}

internal fun resolveZipPath(baseDir: String, target: String): String {
    val raw = if (target.startsWith("/")) target.substring(1) else baseDir + target
    val parts = ArrayList<String>()
    for (s in raw.split('/')) {
        when (s) {
            "", "." -> {}
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts.add(s)
        }
    }
    return parts.joinToString("/")
}

internal class Rel(val id: String, val type: String, val target: String)

internal fun readRels(zip: ZipFile, relsPath: String, baseDir: String): List<Rel> {
    val list = ArrayList<Rel>()
    zip.parseEntry(relsPath) { p ->
        p.forEachChild { n ->
            if (n == "Relationship" && p.attr("TargetMode") != "External") {
                val id = p.attr("Id")
                val target = p.attr("Target")
                if (id != null && target != null) list.add(Rel(id, p.attr("Type") ?: "", resolveZipPath(baseDir, target)))
            }
        }
    }
    return list
}

private fun mainPartPath(zip: ZipFile, fallback: String): String {
    val rel = readRels(zip, "_rels/.rels", "").firstOrNull { it.type.endsWith("/officeDocument") }
    return rel?.target?.takeIf { zip.getEntry(it) != null } ?: fallback
}

private fun onOff(p: XmlPullParser): Boolean {
    val v = p.attr("val") ?: return true
    return !(v == "0" || v == "false" || v == "off" || v == "none")
}

private fun headingLevel(id: String?, name: String?): Int? {
    for (s in listOf(name, id)) {
        val n = s?.lowercase()?.replace(" ", "") ?: continue
        if (n == "title") return 0
        if (n.startsWith("heading")) n.removePrefix("heading").toIntOrNull()?.let { if (it in 1..9) return it }
    }
    return null
}

private fun headingRun(level: Int): RunStyle =
    RunStyle(bold = true, sizePt = HEADING_SIZES[min(level, HEADING_SIZES.size - 1)])

// --------------------------------------------------------------------------- DOCX
// ---------------------------------------------------------------------------

internal class DocxReader(private val zip: ZipFile) {
    private class Style(val basedOn: String?, val para: ParaProps, val run: RunStyle, val name: String)
    private class Level(val fmt: String, val text: String, val start: Int, val ind: ParaProps, val symbolFont: Boolean)
    private class Resolved(val para: ParaProps, val run: RunStyle, val fontSize: Float, val prefix: CharSequence?)

    private val styles = HashMap<String, Style>()
    private var defaultParaStyle: String? = null
    private val defaultRun = RunStyle(sizePt = 10f)
    private val defaultPara = ParaProps()
    private val abstractNums = HashMap<String, Array<Level?>>()
    private val nums = HashMap<Int, String>()
    private val counters = HashMap<Int, IntArray>()
    private val paraCache = HashMap<String, ParaProps>()
    private val runCache = HashMap<String, RunStyle>()
    private var images: Map<String, String> = emptyMap()

    fun read(): List<Block> {
        val main = mainPartPath(zip, "word/document.xml")
        if (zip.getEntry(main) == null) throw IllegalArgumentException("Not a Word document (word/document.xml is missing).")
        val dir = main.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val rels = readRels(zip, dir + "_rels/" + main.substringAfterLast('/') + ".rels", dir)
        images = rels.associate { it.id to it.target }
        parseStyles(rels.firstOrNull { it.type.endsWith("/styles") }?.target ?: (dir + "styles.xml"))
        parseNumbering(rels.firstOrNull { it.type.endsWith("/numbering") }?.target ?: (dir + "numbering.xml"))
        val blocks = ArrayList<Block>()
        zip.parseEntry(main) { p -> parseBlocks(p, blocks) }
        return blocks
    }

    // ----- styles -----

    private fun parseStyles(path: String) {
        zip.parseEntry(path) { p ->
            p.forEachChild { n ->
                when (n) {
                    "rPrDefault" -> p.forEachChild { if (it == "rPr") parseRPr(p, defaultRun) }
                    "pPrDefault" -> p.forEachChild { if (it == "pPr") parsePPr(p, defaultPara) }
                    "style" -> parseStyle(p)
                    "latentStyles" -> p.skipElement()
                }
            }
        }
    }

    private fun parseStyle(p: XmlPullParser) {
        val id = p.attr("styleId")
        if (id == null) {
            p.skipElement()
            return
        }
        val type = p.attr("type")
        val isDefault = p.attr("default").let { it == "1" || it == "true" }
        var basedOn: String? = null
        var name = id
        val para = ParaProps()
        val run = RunStyle()
        p.forEachChild { n ->
            when (n) {
                "name" -> name = p.attr("val") ?: id
                "basedOn" -> basedOn = p.attr("val")
                "pPr" -> parsePPr(p, para)
                "rPr" -> parseRPr(p, run)
                "tblPr", "tblStylePr", "trPr", "tcPr" -> p.skipElement()
            }
        }
        if (type == "paragraph" && isDefault) defaultParaStyle = id
        styles[id] = Style(basedOn, para, run, name ?: id)
    }

    private fun resolvePara(id: String?, depth: Int = 0): ParaProps {
        if (id == null || depth > 20) return ParaProps()
        paraCache[id]?.let { return it }
        val s = styles[id] ?: return ParaProps()
        val r = resolvePara(s.basedOn, depth + 1).copy().mergeFrom(s.para)
        r.styleId = null
        paraCache[id] = r
        return r
    }

    private fun resolveRun(id: String?, depth: Int = 0): RunStyle {
        if (id == null || depth > 20) return RunStyle()
        runCache[id]?.let { return it }
        val s = styles[id] ?: return RunStyle()
        val r = resolveRun(s.basedOn, depth + 1).copy().mergeFrom(s.run)
        runCache[id] = r
        return r
    }

    private fun twips(p: XmlPullParser, vararg names: String): Float? {
        for (n in names) p.attr(n)?.toFloatOrNull()?.let { return it / 20f }
        return null
    }

    private fun parsePPr(p: XmlPullParser, pp: ParaProps) {
        p.forEachChild { n ->
            when (n) {
                "pStyle" -> pp.styleId = p.attr("val")
                "jc" -> pp.align = when (p.attr("val")) {
                    "center" -> ALIGN_CENTER
                    "right", "end" -> ALIGN_RIGHT
                    "both", "distribute", "justify", "lowKashida", "mediumKashida", "highKashida", "thaiDistribute" -> ALIGN_JUSTIFY
                    else -> ALIGN_LEFT
                }
                "ind" -> {
                    twips(p, "left", "start")?.let { pp.left = it }
                    twips(p, "right", "end")?.let { pp.right = it }
                    twips(p, "firstLine")?.let { pp.firstLine = it }
                    twips(p, "hanging")?.let { pp.firstLine = -it }
                }
                "spacing" -> {
                    twips(p, "before")?.let { pp.before = it }
                    twips(p, "after")?.let { pp.after = it }
                    val line = p.attr("line")?.toFloatOrNull()
                    val rule = p.attr("lineRule")
                    if (line != null && line > 0f && (rule == null || rule == "auto")) pp.lineMult = line / 240f
                }
                "numPr" -> p.forEachChild { c ->
                    when (c) {
                        "ilvl" -> pp.ilvl = p.attr("val")?.toIntOrNull()
                        "numId" -> pp.numId = p.attr("val")?.toIntOrNull()
                    }
                }
                "pageBreakBefore" -> pp.breakBefore = onOff(p)
                "sectPr" -> {
                    var type: String? = null
                    p.forEachChild { c -> if (c == "type") type = p.attr("val") }
                    if (type != "continuous") pp.breakAfter = true
                }
                "rPr", "pPrChange", "tabs", "pBdr", "framePr" -> p.skipElement()
            }
        }
    }

    /** Parses run properties into [rs]; returns the character style id, if any. */
    private fun parseRPr(p: XmlPullParser, rs: RunStyle): String? {
        var rStyle: String? = null
        p.forEachChild { n ->
            when (n) {
                "rStyle" -> rStyle = p.attr("val")
                "b" -> rs.bold = onOff(p)
                "i" -> rs.italic = onOff(p)
                "u" -> rs.underline = p.attr("val").let { it == null || (it != "none" && it != "0") }
                "strike", "dstrike" -> rs.strike = onOff(p)
                "sz" -> p.attr("val")?.toFloatOrNull()?.let { rs.sizePt = it / 2f }
                "color" -> parseHexColor(p.attr("val"))?.let { rs.color = it }
                "rFonts" -> fontFamilyFor(p.attr("ascii") ?: p.attr("hAnsi"))?.let { rs.family = it }
                "vertAlign" -> rs.vertAlign = when (p.attr("val")) {
                    "superscript" -> VERT_SUPER
                    "subscript" -> VERT_SUB
                    else -> VERT_NONE
                }
                "vanish", "webHidden" -> rs.hidden = onOff(p)
                "rPrChange" -> p.skipElement()
            }
        }
        return rStyle
    }

    // ----- numbering -----

    private fun parseNumbering(path: String) {
        zip.parseEntry(path) { p ->
            p.forEachChild { n ->
                when (n) {
                    "abstractNum" -> {
                        val id = p.attr("abstractNumId") ?: ""
                        val levels = arrayOfNulls<Level>(9)
                        p.forEachChild { c ->
                            if (c == "lvl") {
                                val l = p.attr("ilvl")?.toIntOrNull() ?: 0
                                val level = parseLevel(p)
                                if (l in 0..8) levels[l] = level
                            }
                        }
                        abstractNums[id] = levels
                    }
                    "num" -> {
                        val numId = p.attr("numId")?.toIntOrNull()
                        var abs: String? = null
                        p.forEachChild { c -> if (c == "abstractNumId") abs = p.attr("val") }
                        val a = abs
                        if (numId != null && a != null) nums[numId] = a
                    }
                }
            }
        }
    }

    private fun parseLevel(p: XmlPullParser): Level {
        var fmt = "decimal"
        var text = ""
        var start = 1
        var symbol = false
        val ind = ParaProps()
        p.forEachChild { c ->
            when (c) {
                "numFmt" -> fmt = p.attr("val") ?: "decimal"
                "lvlText" -> text = p.attr("val") ?: ""
                "start" -> start = p.attr("val")?.toIntOrNull() ?: 1
                "pPr" -> parsePPr(p, ind)
                "rFonts" -> {
                    val f = p.attr("ascii") ?: p.attr("hAnsi") ?: ""
                    symbol = f.contains("Symbol", true) || f.contains("Wingdings", true) || f.contains("Webdings", true)
                }
            }
        }
        ind.styleId = null
        return Level(fmt, text, start, ind, symbol)
    }

    private fun formatListNumber(n: Int, fmt: String): String = when (fmt) {
        "lowerLetter" -> toLetters(n)
        "upperLetter" -> toLetters(n).uppercase()
        "lowerRoman" -> toRoman(n).lowercase()
        "upperRoman" -> toRoman(n)
        "decimalZero" -> if (n < 10) "0$n" else n.toString()
        "none" -> ""
        else -> n.toString()
    }

    /** Advances the list counter for (numId, ilvl) and returns the label plus level indentation. */
    private fun listLabel(numId: Int, ilvl: Int): Pair<String, ParaProps>? {
        val levels = nums[numId]?.let { abstractNums[it] } ?: return null
        val lvl = ilvl.coerceIn(0, 8)
        val level = levels[lvl] ?: return null
        val c = counters.getOrPut(numId) { IntArray(9) }
        c[lvl] = if (c[lvl] == 0) level.start else c[lvl] + 1
        for (k in lvl + 1 until 9) c[k] = 0
        val label = when (level.fmt) {
            "bullet" -> {
                val t = level.text
                if (!level.symbolFont && t.length == 1 && t[0].code !in 0xE000..0xF8FF) t else BULLETS[lvl % BULLETS.size]
            }
            "none" -> ""
            else -> {
                var t = level.text.ifEmpty { "%${lvl + 1}." }
                for (k in 0..8) {
                    val token = "%${k + 1}"
                    if (t.contains(token)) {
                        val v = if (c[k] == 0) (levels[k]?.start ?: 1) else c[k]
                        t = t.replace(token, formatListNumber(v, levels[k]?.fmt ?: "decimal"))
                    }
                }
                t
            }
        }
        return label to level.ind
    }

    private fun resolveParagraph(direct: ParaProps): Resolved {
        val sid = direct.styleId ?: defaultParaStyle
        val styleRun = resolveRun(sid)
        val run = RunStyle().mergeFrom(defaultRun)
        val heading = headingLevel(sid, sid?.let { styles[it]?.name })
        if (heading != null && styleRun.sizePt == null) run.mergeFrom(headingRun(heading))
        run.mergeFrom(styleRun)
        val para = ParaProps().mergeFrom(defaultPara).mergeFrom(resolvePara(sid))
        if (heading != null && sid != null && styles[sid] == null) {
            para.before = 12f
            para.after = 6f
        }
        val numId = direct.numId ?: para.numId
        val ilvl = direct.ilvl ?: para.ilvl ?: 0
        val size = run.sizePt ?: 10f
        var prefix: CharSequence? = null
        if (numId != null && numId > 0) {
            listLabel(numId, ilvl)?.let { (label, ind) ->
                para.mergeFrom(ind)
                if (label.isNotEmpty()) {
                    prefix = SpannableStringBuilder().apply { appendStyled("$label ", run, size) }
                }
            }
        }
        para.mergeFrom(direct)
        return Resolved(para, run, size, prefix)
    }

    // ----- body -----

    private fun parseBlocks(p: XmlPullParser, out: MutableList<Block>) {
        p.forEachChild { n ->
            when (n) {
                "p" -> DocxParagraph(out).parse(p)
                "tbl" -> out.add(parseTable(p))
                "sectPr", "sdtPr", "sdtEndPr", "Fallback", "del", "moveFrom", "background" -> p.skipElement()
            }
        }
    }

    private inner class DocxParagraph(private val out: MutableList<Block>) {
        private val sink = ParagraphSink(out)
        private val direct = ParaProps()
        private var resolved: Resolved? = null

        private fun res(): Resolved {
            resolved?.let { return it }
            val r = resolveParagraph(direct)
            resolved = r
            if (r.para.breakBefore == true) out.add(PageBreakBlock)
            sink.props = r.para
            sink.fontSize = r.fontSize
            r.prefix?.let { sink.text.append(it) }
            return r
        }

        fun parse(p: XmlPullParser) {
            p.forEachChild { n ->
                when (n) {
                    "pPr" -> parsePPr(p, direct)
                    "r" -> parseRun(p)
                    "del", "moveFrom", "Fallback", "sdtPr", "sdtEndPr", "rPr" -> p.skipElement()
                }
            }
            val r = res()
            sink.finish()
            if (r.para.breakAfter == true) out.add(PageBreakBlock)
        }

        private fun parseRun(p: XmlPullParser) {
            val runDirect = RunStyle()
            var rStyle: String? = null
            var eff: RunStyle? = null
            fun style(): RunStyle {
                eff?.let { return it }
                val s = RunStyle().mergeFrom(res().run).mergeFrom(resolveRun(rStyle)).mergeFrom(runDirect)
                eff = s
                return s
            }
            fun append(s: String) {
                val st = style()
                sink.text.appendStyled(s, st, res().fontSize)
            }
            p.forEachChild { n ->
                when (n) {
                    "rPr" -> rStyle = parseRPr(p, runDirect)
                    "t" -> append(p.readText())
                    "tab", "ptab" -> append("\t")
                    "br" -> if (p.attr("type") == "page") {
                        res()
                        sink.pageBreak()
                    } else {
                        append("\n")
                    }
                    "cr" -> append("\n")
                    "noBreakHyphen" -> append("-")
                    "drawing", "pict", "object" -> parseDrawing(p)
                    "Fallback", "instrText", "delText", "delInstrText" -> p.skipElement()
                }
            }
        }

        private fun parseDrawing(p: XmlPullParser) {
            var embed: String? = null
            var cx = 0f
            var cy = 0f
            p.forEachChild { n ->
                when (n) {
                    "extent" -> if (cx == 0f) {
                        cx = (p.attr("cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        cy = (p.attr("cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "blip" -> if (embed == null) embed = p.attr("embed")
                    "imagedata" -> if (embed == null) embed = p.attr("id")
                    "shape" -> if (cx == 0f) {
                        val style = p.attr("style") ?: ""
                        cx = parseLengthPt(VML_W.find(style)?.groupValues?.get(1)) ?: 0f
                        cy = parseLengthPt(VML_H.find(style)?.groupValues?.get(1)) ?: 0f
                    }
                    "txbxContent" -> {
                        val nested = ArrayList<Block>()
                        parseBlocks(p, nested)
                        sink.trailing.addAll(nested)
                    }
                    "Fallback" -> p.skipElement()
                }
            }
            val path = embed?.let { images[it] } ?: return
            val r = res()
            sink.image(ImageBlock(cx, cy, r.para.align ?: ALIGN_LEFT) { zip.readEntryBytes(path) })
        }
    }

    private fun parseTable(p: XmlPullParser): TableBlock {
        val grid = ArrayList<Float>()
        val rows = ArrayList<List<TableCell>>()
        var borders = true
        p.forEachChild { n ->
            when (n) {
                "tblPr" -> borders = parseTableBorders(p)
                "tblGrid" -> p.forEachChild { c -> if (c == "gridCol") grid.add((p.attr("w")?.toFloatOrNull() ?: 0f) / 20f) }
                "tr" -> rows.add(parseRow(p))
                "tblPrEx", "Fallback", "del" -> p.skipElement()
            }
        }
        return TableBlock(rows, if (grid.isEmpty()) null else grid.toFloatArray(), borders)
    }

    private fun parseTableBorders(p: XmlPullParser): Boolean {
        var found = false
        var allNone = true
        p.forEachChild { n ->
            if (n in BORDER_NAMES) {
                val v = p.attr("val")
                if (v != null) {
                    found = true
                    if (v != "none" && v != "nil") allNone = false
                }
            }
        }
        return !(found && allNone)
    }

    private fun parseRow(p: XmlPullParser): List<TableCell> {
        val cells = ArrayList<TableCell>()
        p.forEachChild { n ->
            when (n) {
                "tc" -> cells.add(parseCell(p))
                "trPr", "tblPrEx", "Fallback" -> p.skipElement()
            }
        }
        return cells
    }

    private fun parseCell(p: XmlPullParser): TableCell {
        var span = 1
        val blocks = ArrayList<Block>()
        p.forEachChild { n ->
            when (n) {
                "tcPr" -> p.forEachChild { c -> if (c == "gridSpan") span = p.attr("val")?.toIntOrNull() ?: 1 }
                "p" -> DocxParagraph(blocks).parse(p)
                "tbl" -> blocks.add(parseTable(p))
                "Fallback", "sdtPr", "sdtEndPr" -> p.skipElement()
            }
        }
        return TableCell(blocks, span.coerceAtLeast(1))
    }

    private companion object {
        val BULLETS = arrayOf("•", "◦", "▪")
        val BORDER_NAMES = setOf("top", "left", "bottom", "right", "start", "end", "insideH", "insideV")
        val VML_W = Regex("(?:^|;)\\s*width\\s*:\\s*([0-9.]+[a-z]*)")
        val VML_H = Regex("(?:^|;)\\s*height\\s*:\\s*([0-9.]+[a-z]*)")
    }
}

// --------------------------------------------------------------------------- ODT
// ---------------------------------------------------------------------------

internal class OdtReader(private val zip: ZipFile) {
    private class OStyle(val parent: String?, val para: ParaProps, val run: RunStyle, val sizePct: Float?, val colWidth: Float?)
    private class ListLevel(
        val numbered: Boolean,
        val format: String,
        val prefix: String,
        val suffix: String,
        val bullet: String,
        val start: Int,
        val left: Float?,
        val indent: Float?,
    )
    private class ListInfo(val label: String?, val left: Float, val first: Float)

    private val styles = HashMap<String, OStyle>()
    private val listStyles = HashMap<String, Array<ListLevel?>>()
    private val defaultRun = RunStyle(sizePt = 12f)
    private val defaultPara = ParaProps()
    private val runCache = HashMap<String, RunStyle>()
    private val paraCache = HashMap<String, ParaProps>()

    fun read(): List<Block> {
        if (zip.getEntry("content.xml") == null) throw IllegalArgumentException("Not an OpenDocument text file (content.xml is missing).")
        zip.parseEntry("styles.xml") { p ->
            p.forEachChild { n ->
                when (n) {
                    "styles", "automatic-styles" -> parseStyleContainer(p)
                    "master-styles", "font-face-decls" -> p.skipElement()
                }
            }
        }
        val blocks = ArrayList<Block>()
        zip.parseEntry("content.xml") { p ->
            p.forEachChild { n ->
                when (n) {
                    "automatic-styles" -> parseStyleContainer(p)
                    "text" -> parseBlocks(p, blocks)
                    "font-face-decls", "scripts" -> p.skipElement()
                }
            }
        }
        return blocks
    }

    // ----- styles -----

    private fun parseStyleContainer(p: XmlPullParser) {
        p.forEachChild { n ->
            when (n) {
                "style" -> parseStyle(p, false)
                "default-style" -> parseStyle(p, true)
                "list-style" -> parseListStyle(p)
                else -> p.skipElement()
            }
        }
    }

    private fun parseStyle(p: XmlPullParser, isDefault: Boolean) {
        val name = p.attr("name")
        val family = p.attr("family") ?: "paragraph"
        val parent = p.attr("parent-style-name")
        val para = ParaProps()
        val run = RunStyle()
        var pct: Float? = null
        var col: Float? = null
        p.forEachChild { n ->
            when (n) {
                "paragraph-properties" -> readParaProps(p, para)
                "text-properties" -> pct = readTextProps(p, run)
                "table-column-properties" -> col = parseLengthPt(p.attr("column-width"))
            }
        }
        if (isDefault) {
            if (family == "paragraph") {
                defaultRun.mergeFrom(run)
                defaultPara.mergeFrom(para)
            }
        } else if (name != null) {
            styles["$family:$name"] = OStyle(parent, para, run, pct, col)
        }
    }

    private fun readParaProps(p: XmlPullParser, pp: ParaProps) {
        when (p.attr("text-align")) {
            "center" -> pp.align = ALIGN_CENTER
            "end", "right" -> pp.align = ALIGN_RIGHT
            "justify" -> pp.align = ALIGN_JUSTIFY
            "start", "left" -> pp.align = ALIGN_LEFT
        }
        val margin = parseLengthPt(p.attr("margin"))
        (parseLengthPt(p.attr("margin-left")) ?: margin)?.let { pp.left = it }
        (parseLengthPt(p.attr("margin-right")) ?: margin)?.let { pp.right = it }
        (parseLengthPt(p.attr("margin-top")) ?: margin)?.let { pp.before = it }
        (parseLengthPt(p.attr("margin-bottom")) ?: margin)?.let { pp.after = it }
        parseLengthPt(p.attr("text-indent"))?.let { pp.firstLine = it }
        if (p.attr("break-before") == "page") pp.breakBefore = true
        if (p.attr("break-after") == "page") pp.breakAfter = true
        p.attr("line-height")?.let { lh ->
            if (lh.endsWith("%")) lh.removeSuffix("%").toFloatOrNull()?.let { pp.lineMult = it / 100f }
        }
        p.skipElement()
    }

    /** Reads text properties into [rs]; returns a relative font size (fraction) if given as a percentage. */
    private fun readTextProps(p: XmlPullParser, rs: RunStyle): Float? {
        var pct: Float? = null
        p.attr("font-weight")?.let { w ->
            rs.bold = w == "bold" || (w.toIntOrNull() ?: 400) >= 600
        }
        p.attr("font-style")?.let { rs.italic = it == "italic" || it == "oblique" }
        val fs = p.attr("font-size")
        if (fs != null && fs.endsWith("%")) {
            pct = fs.removeSuffix("%").toFloatOrNull()?.div(100f)
        } else if (fs != null) {
            val pt = parseLengthPt(fs)
            if (pt != null) rs.sizePt = pt
        }
        parseHexColor(p.attr("color"))?.let { rs.color = it }
        p.attr("text-underline-style")?.let { rs.underline = it != "none" }
        p.attr("text-line-through-style")?.let { rs.strike = it != "none" }
        fontFamilyFor(p.attr("font-name") ?: p.attr("font-family"))?.let { rs.family = it }
        p.attr("text-position")?.let { tp ->
            val first = tp.trim().substringBefore(' ')
            rs.vertAlign = when {
                first == "super" -> VERT_SUPER
                first == "sub" -> VERT_SUB
                first.endsWith("%") && (first.removeSuffix("%").toFloatOrNull() ?: 0f) > 0f -> VERT_SUPER
                first.endsWith("%") && (first.removeSuffix("%").toFloatOrNull() ?: 0f) < 0f -> VERT_SUB
                else -> VERT_NONE
            }
        }
        if (p.attr("display") == "none") rs.hidden = true
        p.skipElement()
        return pct
    }

    private fun parseListStyle(p: XmlPullParser) {
        val name = p.attr("name")
        if (name == null) {
            p.skipElement()
            return
        }
        val levels = arrayOfNulls<ListLevel>(10)
        p.forEachChild { n ->
            if (n == "list-level-style-number" || n == "list-level-style-bullet" || n == "list-level-style-image") {
                val lvl = ((p.attr("level")?.toIntOrNull() ?: 1) - 1).coerceIn(0, 9)
                val numbered = n == "list-level-style-number"
                val format = p.attr("num-format") ?: "1"
                val prefix = p.attr("num-prefix") ?: ""
                val suffix = p.attr("num-suffix") ?: ""
                val bullet = p.attr("bullet-char") ?: "•"
                val start = p.attr("start-value")?.toIntOrNull() ?: 1
                var left: Float? = null
                var indent: Float? = null
                var spaceBefore: Float? = null
                var minLabel: Float? = null
                p.forEachChild { c ->
                    when (c) {
                        "list-level-properties" -> {
                            spaceBefore = parseLengthPt(p.attr("space-before"))
                            minLabel = parseLengthPt(p.attr("min-label-width"))
                        }
                        "list-level-label-alignment" -> {
                            left = parseLengthPt(p.attr("margin-left"))
                            indent = parseLengthPt(p.attr("text-indent"))
                        }
                    }
                }
                if (left == null && (spaceBefore != null || minLabel != null)) {
                    val ml = minLabel ?: 0f
                    left = (spaceBefore ?: 0f) + ml
                    indent = -ml
                }
                levels[lvl] = ListLevel(numbered, format, prefix, suffix, bullet, start, left, indent)
            }
        }
        listStyles[name] = levels
    }

    private fun resolveRun(family: String, name: String?, depth: Int = 0): RunStyle {
        if (name == null || depth > 20) return RunStyle()
        val key = "$family:$name"
        runCache[key]?.let { return it }
        val s = styles[key] ?: return RunStyle()
        val parent = resolveRun(family, s.parent, depth + 1)
        val r = parent.copy().mergeFrom(s.run)
        s.sizePct?.let { r.sizePt = (parent.sizePt ?: defaultRun.sizePt ?: 12f) * it }
        runCache[key] = r
        return r
    }

    private fun resolvePara(name: String?, depth: Int = 0): ParaProps {
        if (name == null || depth > 20) return ParaProps()
        val key = "paragraph:$name"
        paraCache[key]?.let { return it }
        val s = styles[key] ?: return ParaProps()
        val r = resolvePara(s.parent, depth + 1).copy().mergeFrom(s.para)
        paraCache[key] = r
        return r
    }

    // ----- body -----

    private fun parseBlocks(p: XmlPullParser, out: MutableList<Block>) {
        p.forEachChild { n ->
            when (n) {
                "p", "h" -> parseParagraph(p, out, n == "h", null)
                "list" -> parseList(p, out, null, 0)
                "table" -> out.add(parseTable(p))
                "sequence-decls", "variable-decls", "user-field-decls", "tracked-changes", "forms",
                "annotation", "note-body", "soft-page-break" -> p.skipElement()
                else -> if (n.endsWith("-source")) p.skipElement()
            }
        }
    }

    private fun bulletFor(lv: ListLevel?, level: Int): String {
        val b = lv?.bullet
        return if (b != null && b.length == 1 && b[0].code !in 0xE000..0xF8FF) b else ODT_BULLETS[level % ODT_BULLETS.size]
    }

    private fun formatOdfNumber(n: Int, fmt: String): String = when (fmt) {
        "a" -> toLetters(n)
        "A" -> toLetters(n).uppercase()
        "i" -> toRoman(n).lowercase()
        "I" -> toRoman(n)
        "" -> ""
        else -> n.toString()
    }

    private fun parseList(p: XmlPullParser, out: MutableList<Block>, inherited: String?, level: Int) {
        val styleName = p.attr("style-name") ?: inherited
        val lv = styleName?.let { listStyles[it] }?.getOrNull(level.coerceIn(0, 9))
        var counter = (lv?.start ?: 1) - 1
        val left = lv?.left?.takeIf { it > 0f } ?: (18f * (level + 1))
        val indent = lv?.indent ?: -14f
        p.forEachChild { n ->
            if (n == "list-item" || n == "list-header") {
                val header = n == "list-header"
                p.attr("start-value")?.toIntOrNull()?.let { counter = it - 1 }
                if (!header) counter++
                val label = when {
                    header -> null
                    lv == null || !lv.numbered -> bulletFor(lv, level)
                    else -> lv.prefix + formatOdfNumber(counter, lv.format) + lv.suffix
                }
                var first = true
                p.forEachChild { c ->
                    when (c) {
                        "p", "h" -> {
                            parseParagraph(p, out, c == "h", ListInfo(if (first) label else null, left, if (first) indent else 0f))
                            first = false
                        }
                        "list" -> parseList(p, out, styleName, level + 1)
                        "table" -> out.add(parseTable(p))
                    }
                }
            }
        }
    }

    private fun parseParagraph(p: XmlPullParser, out: MutableList<Block>, isHeading: Boolean, list: ListInfo?) {
        val styleName = p.attr("style-name")
        val outline = (p.attr("outline-level")?.toIntOrNull() ?: 1).coerceAtLeast(1)
        val para = ParaProps().mergeFrom(defaultPara).mergeFrom(resolvePara(styleName))
        val styleRun = resolveRun("paragraph", styleName)
        val run = RunStyle().mergeFrom(defaultRun)
        if (isHeading && styleRun.sizePt == null) run.mergeFrom(headingRun(outline))
        run.mergeFrom(styleRun)
        if (list != null) {
            para.left = list.left
            para.firstLine = list.first
        }
        val size = run.sizePt ?: 12f
        if (para.breakBefore == true) out.add(PageBreakBlock)
        val ctx = OdtParagraph(out, size)
        ctx.sink.props = para
        ctx.sink.fontSize = size
        list?.label?.let { if (it.isNotEmpty()) ctx.sink.text.appendStyled("$it ", run, size) }
        ctx.parseInline(p, run)
        ctx.sink.finish()
        if (para.breakAfter == true) out.add(PageBreakBlock)
    }

    private inner class OdtParagraph(out: MutableList<Block>, private val size: Float) {
        val sink = ParagraphSink(out)
        private var atStart = true

        private fun append(s: String, style: RunStyle) {
            var t = s
            if (atStart) {
                t = t.trimStart()
                if (t.isEmpty()) return
            }
            atStart = false
            sink.text.appendStyled(t, style, size)
        }

        private fun appendLiteral(s: String, style: RunStyle) {
            atStart = false
            sink.text.appendStyled(s, style, size)
        }

        fun parseInline(p: XmlPullParser, style: RunStyle) {
            p.forEachNode({ n ->
                when (n) {
                    "span" -> parseInline(p, style.copy().mergeFrom(resolveRun("text", p.attr("style-name"))))
                    "s" -> appendLiteral(" ".repeat((p.attr("c")?.toIntOrNull() ?: 1).coerceIn(1, 200)), style)
                    "tab" -> appendLiteral("\t", style)
                    "line-break" -> appendLiteral("\n", style)
                    "frame" -> parseFrame(p)
                    "note-body", "annotation", "tracked-changes", "bookmark-ref-placeholder" -> p.skipElement()
                }
            }, { t -> append(WS.replace(t, " "), style) })
        }

        private fun parseFrame(p: XmlPullParser) {
            val w = parseLengthPt(p.attr("width")) ?: 0f
            val h = parseLengthPt(p.attr("height")) ?: 0f
            var href: String? = null
            p.forEachChild { n ->
                when (n) {
                    "image" -> {
                        val hr = p.attr("href")
                        val cur = href
                        if (hr != null && !hr.contains("://") && (cur == null || cur.endsWith(".svg", true))) href = hr
                    }
                    "text-box" -> {
                        val nested = ArrayList<Block>()
                        parseBlocks(p, nested)
                        sink.trailing.addAll(nested)
                    }
                    "object", "object-ole" -> p.skipElement()
                }
            }
            val path = href?.let { resolveZipPath("", it.removePrefix("./")) } ?: return
            sink.image(ImageBlock(w, h, sink.props.align ?: ALIGN_LEFT) { zip.readEntryBytes(path) })
            atStart = true
        }
    }

    private fun parseTable(p: XmlPullParser): TableBlock {
        val widths = ArrayList<Float>()
        val rows = ArrayList<List<TableCell>>()
        p.forEachChild { n ->
            when (n) {
                "table-column" -> {
                    val rep = (p.attr("number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 64)
                    val w = p.attr("style-name")?.let { styles["table-column:$it"]?.colWidth } ?: 0f
                    repeat(rep) { widths.add(w) }
                }
                "table-row" -> rows.add(parseRow(p))
            }
        }
        val colWidths = if (widths.isNotEmpty() && widths.all { it > 0f }) widths.toFloatArray() else null
        return TableBlock(rows, colWidths, true)
    }

    private fun parseRow(p: XmlPullParser): List<TableCell> {
        val cells = ArrayList<TableCell>()
        p.forEachChild { n ->
            when (n) {
                "table-cell" -> {
                    val span = (p.attr("number-columns-spanned")?.toIntOrNull() ?: 1).coerceAtLeast(1)
                    val blocks = ArrayList<Block>()
                    parseBlocks(p, blocks)
                    cells.add(TableCell(blocks, span))
                }
                "covered-table-cell" -> p.skipElement()
            }
        }
        return cells
    }

    private companion object {
        val WS = Regex("[ \\t\\r\\n]+")
        val ODT_BULLETS = arrayOf("•", "◦", "▪")
    }
}

// --------------------------------------------------------------------------- XLSX
// ---------------------------------------------------------------------------

internal class XlsxReader(private val zip: ZipFile, private val contentWidth: Float) {
    private var cellCount = 0
    private var cellsTruncated = false

    fun read(): List<Block> {
        val main = mainPartPath(zip, "xl/workbook.xml")
        if (zip.getEntry(main) == null) throw IllegalArgumentException("Not an Excel workbook (xl/workbook.xml is missing).")
        val dir = main.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val rels = readRels(zip, dir + "_rels/" + main.substringAfterLast('/') + ".rels", dir)
        val relById = rels.associateBy { it.id }
        val shared = readSharedStrings(rels.firstOrNull { it.type.endsWith("/sharedStrings") }?.target ?: (dir + "sharedStrings.xml"))

        val sheets = ArrayList<Pair<String, String>>()
        zip.parseEntry(main) { p ->
            p.forEachChild { n ->
                if (n == "sheet") {
                    val name = p.attr("name") ?: "Sheet ${sheets.size + 1}"
                    val state = p.attr("state")
                    val rel = p.attr("id")?.let { relById[it] }
                    if (rel != null && rel.type.endsWith("/worksheet") && state != "hidden" && state != "veryHidden") {
                        sheets.add(name to rel.target)
                    }
                }
            }
        }
        if (sheets.isEmpty()) {
            val names = ArrayList<String>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement().name
                if (SHEET_ENTRY.matches(e)) names.add(e)
            }
            names.sortBy { SHEET_ENTRY.find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
            names.forEachIndexed { i, e -> sheets.add("Sheet ${i + 1}" to e) }
        }

        val blocks = ArrayList<Block>()
        for ((index, sheet) in sheets.withIndex()) {
            if (index > 0) blocks.add(PageBreakBlock)
            val title = SpannableStringBuilder().apply { appendStyled(sheet.first, RunStyle(bold = true), 13f) }
            blocks.add(ParaBlock(title, ParaStyle(spaceAfterPt = 6f, fontSizePt = 13f)))
            val grid = readSheet(sheet.second, shared)
            if (grid.isEmpty()) {
                blocks.add(ParaBlock("(empty sheet)", ParaStyle(fontSizePt = 10f)))
            } else {
                blocks.add(buildTable(grid))
            }
            if (cellsTruncated) {
                blocks.add(ParaBlock("[truncated: sheet too large]", ParaStyle(spaceBeforePt = 4f, fontSizePt = 9f)))
                break
            }
        }
        if (blocks.isEmpty()) blocks.add(ParaBlock("(This workbook has no worksheets.)", ParaStyle()))
        return blocks
    }

    private fun readRichText(p: XmlPullParser): String {
        val sb = StringBuilder()
        p.forEachChild { n ->
            when (n) {
                "t" -> sb.append(p.readText())
                "rPh", "phoneticPr" -> p.skipElement()
            }
        }
        return sb.toString()
    }

    private fun readSharedStrings(path: String): List<String> {
        val list = ArrayList<String>()
        zip.parseEntry(path) { p -> p.forEachChild { n -> if (n == "si") list.add(readRichText(p)) } }
        return list
    }

    private fun colIndex(ref: String): Int? {
        var n = 0
        for (ch in ref) {
            val u = ch.uppercaseChar()
            if (u in 'A'..'Z') n = n * 26 + (u - 'A' + 1) else break
        }
        return if (n == 0) null else n - 1
    }

    private fun formatCellNumber(raw: String): String {
        val s = raw.trim()
        val d = s.toDoubleOrNull() ?: return raw
        if (d.isNaN() || d.isInfinite()) return raw
        if (d == floor(d) && abs(d) < 1e15) return d.toLong().toString()
        return runCatching { BigDecimal(s).round(MathContext(12)).stripTrailingZeros().toPlainString() }.getOrDefault(s)
    }

    private fun readCell(p: XmlPullParser, type: String?, shared: List<String>): String? {
        var v: String? = null
        var inline: String? = null
        p.forEachChild { n ->
            when (n) {
                "v" -> v = p.readText()
                "is" -> inline = readRichText(p)
                "f", "extLst" -> p.skipElement()
            }
        }
        val value = v
        return when (type) {
            "s" -> value?.trim()?.toIntOrNull()?.let { shared.getOrNull(it) }
            "inlineStr" -> inline ?: value
            "str", "e", "d" -> value
            "b" -> if (value == null) null else if (value.trim() == "1") "TRUE" else "FALSE"
            else -> value?.let { formatCellNumber(it) }
        }
    }

    /** Dense grid of the used range (trailing empty rows/columns dropped). */
    private fun readSheet(path: String, shared: List<String>): List<Array<String>> {
        val rows = TreeMap<Int, HashMap<Int, String>>()
        var nextRow = 0
        zip.parseEntry(path) { p ->
            p.forEachChild { n ->
                if (n == "row") {
                    val r = p.attr("r")?.toIntOrNull()?.minus(1) ?: nextRow
                    nextRow = r + 1
                    if (r < 0 || r >= MAX_ROWS || cellsTruncated) {
                        if (r >= MAX_ROWS) cellsTruncated = true
                        p.skipElement()
                    } else {
                        val cells = HashMap<Int, String>()
                        var nextCol = 0
                        p.forEachChild { c ->
                            if (c == "c") {
                                val col = p.attr("r")?.let { colIndex(it) } ?: nextCol
                                nextCol = col + 1
                                val type = p.attr("t")
                                val value = readCell(p, type, shared)
                                if (col < MAX_COLS && !value.isNullOrBlank()) cells[col] = value
                            }
                        }
                        if (cells.isNotEmpty()) {
                            rows[r] = cells
                            cellCount += cells.size
                            if (cellCount > MAX_CELLS) cellsTruncated = true
                        }
                    }
                }
            }
        }
        if (rows.isEmpty()) return emptyList()
        val lastRow = rows.lastKey()
        val lastCol = rows.values.maxOf { it.keys.max() }
        val grid = ArrayList<Array<String>>(lastRow + 1)
        for (r in 0..lastRow) {
            val src = rows[r]
            grid.add(Array(lastCol + 1) { c -> src?.get(c) ?: "" })
        }
        return grid
    }

    private fun buildTable(grid: List<Array<String>>): TableBlock {
        val ncols = grid[0].size
        val pad = 2f
        val measure = TextPaint().apply { textSize = 10f }
        val natural = FloatArray(ncols)
        for (row in grid) {
            for (c in 0 until ncols) {
                val s = row[c]
                if (s.isEmpty()) continue
                var widest = 0f
                for (line in s.lineSequence()) widest = max(widest, measure.measureText(line, 0, min(line.length, 120)))
                natural[c] = max(natural[c], widest)
            }
        }
        val cap = contentWidth * 0.5f
        for (c in 0 until ncols) natural[c] = (natural[c] + 2 * pad + 2f).coerceIn(14f, cap)
        val total = natural.sum()
        val size = if (total > contentWidth) max(8f, 10f * contentWidth / total) else 10f
        val widths = FloatArray(ncols) { natural[it] * size / 10f }
        val leftStyle = ParaStyle(fontSizePt = size)
        val rightStyle = ParaStyle(align = ALIGN_RIGHT, fontSizePt = size)
        val empty = ParaBlock("", leftStyle)
        val rows = ArrayList<List<TableCell>>(grid.size)
        for (row in grid) {
            rows.add(row.map { s ->
                val block = when {
                    s.isEmpty() -> empty
                    s.toDoubleOrNull() != null -> ParaBlock(s, rightStyle)
                    else -> ParaBlock(s, leftStyle)
                }
                TableCell(listOf(block))
            })
        }
        return TableBlock(rows, widths, true, pad)
    }

    private companion object {
        const val MAX_ROWS = 20000
        const val MAX_COLS = 256
        const val MAX_CELLS = 200_000
        val SHEET_ENTRY = Regex("xl/worksheets/sheet(\\d+)\\.xml")
    }
}
