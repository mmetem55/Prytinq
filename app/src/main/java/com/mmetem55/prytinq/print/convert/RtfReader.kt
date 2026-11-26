package com.mmetem55.prytinq.print.convert

import android.graphics.Color
import android.text.SpannableStringBuilder
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/**
 * Minimal RTF reader: character/paragraph formatting, code pages, Unicode escapes, colour/font tables, page breaks and simple \trowd tables. Pictures,
 * headers/footers, footnotes and other destinations are skipped.
 */
internal class RtfReader(private val data: ByteArray) {
    private data class State(
        var bold: Boolean = false,
        var italic: Boolean = false,
        var underline: Boolean = false,
        var strike: Boolean = false,
        var fontSizeHalf: Int = 24,
        var color: Int = 0,
        var font: Int = -1,
        var vert: Int = VERT_NONE,
        var hidden: Boolean = false,
        var uc: Int = 1,
        var dest: Int = DEST_TEXT,
        var align: Int = ALIGN_LEFT,
        var li: Int = 0,
        var ri: Int = 0,
        var fi: Int = 0,
        var sb: Int = 0,
        var sa: Int = 0,
        var lineMult: Float = 1f,
        var inTable: Boolean = false,
    )

    private var st = State()
    private val stack = ArrayDeque<State>()
    private val blocks = ArrayList<Block>()
    private var para = SpannableStringBuilder()
    private val textBuf = StringBuilder()
    private val pendingBytes = ByteArrayOutputStream()
    private var skipChars = 0
    private var charset: Charset = WINDOWS_1252
    private var defaultFont = 0

    private val fontFamilies = HashMap<Int, String>()
    private val fontCharsets = HashMap<Int, Charset>()
    private var fontNum = -1
    private var fontHint: String? = null
    private var fontCharset: Charset? = null
    private val fontName = StringBuilder()

    private val colors = ArrayList<Int?>()
    private var red = 0
    private var green = 0
    private var blue = 0
    private var colorSet = false

    private var tableRows = ArrayList<List<TableCell>>()
    private var rowCells = ArrayList<TableCell>()
    private var cellBlocks = ArrayList<Block>()
    private val cellX = ArrayList<Int>()
    private var tableWidths: FloatArray? = null

    fun read(): List<Block> {
        val head = String(data, 0, minOf(data.size, 64), Charsets.ISO_8859_1).trimStart('﻿', ' ', '\r', '\n', '\t', 'ï', '»', '¿')
        if (!head.startsWith("{\\rtf")) throw IllegalArgumentException("Not a valid RTF document.")
        var i = 0
        val n = data.size
        while (i < n) {
            when (val c = data[i].toInt() and 0xFF) {
                '{'.code -> {
                    flushText()
                    stack.addLast(st.copy())
                    skipChars = 0
                    i++
                }
                '}'.code -> {
                    flushText()
                    st = stack.removeLastOrNull() ?: st
                    skipChars = 0
                    i++
                }
                '\\'.code -> i = control(i)
                '\r'.code, '\n'.code -> i++
                else -> {
                    plainByte(c)
                    i++
                }
            }
        }
        flushText()
        if (para.isNotEmpty()) endParagraph()
        flushTable()
        return blocks
    }

    // ----- text accumulation -----

    private fun currentCharset(): Charset {
        val f = if (st.font >= 0) st.font else defaultFont
        return fontCharsets[f] ?: charset
    }

    private fun flushBytes() {
        if (pendingBytes.size() == 0) return
        textBuf.append(String(pendingBytes.toByteArray(), currentCharset()))
        pendingBytes.reset()
    }

    private fun flushText() {
        flushBytes()
        if (textBuf.isEmpty()) return
        if (st.dest == DEST_TEXT) para.appendStyled(textBuf.toString(), runStyle(), st.fontSizeHalf / 2f)
        textBuf.setLength(0)
    }

    private fun runStyle(): RunStyle {
        val f = if (st.font >= 0) st.font else defaultFont
        return RunStyle(
            bold = st.bold,
            italic = st.italic,
            underline = st.underline,
            strike = st.strike,
            sizePt = st.fontSizeHalf / 2f,
            color = colors.getOrNull(st.color),
            family = fontFamilies[f],
            vertAlign = st.vert,
            hidden = st.hidden,
        )
    }

    /** A character that counts towards the \uN fallback-skip rule. */
    private fun plainChar(ch: Char) {
        if (st.dest != DEST_TEXT) return
        if (skipChars > 0) {
            skipChars--
            return
        }
        flushBytes()
        textBuf.append(ch)
    }

    /** A character that is always emitted (control words such as \tab, \line, \u). */
    private fun literal(ch: Char) {
        if (st.dest != DEST_TEXT) return
        flushBytes()
        textBuf.append(ch)
    }

    private fun plainByte(c: Int) {
        when (st.dest) {
            DEST_SKIP -> {}
            DEST_FONTTBL -> if (c == ';'.code) commitFont() else fontName.append(c.toChar())
            DEST_COLORTBL -> if (c == ';'.code) {
                colors.add(if (colorSet) Color.rgb(red, green, blue) else null)
                red = 0
                green = 0
                blue = 0
                colorSet = false
            }
            else -> {
                if (skipChars > 0) {
                    skipChars--
                } else if (c == '\t'.code) {
                    flushBytes()
                    textBuf.append('\t')
                } else if (c >= 0x80) {
                    pendingBytes.write(c)
                } else if (c >= 0x20) {
                    flushBytes()
                    textBuf.append(c.toChar())
                }
            }
        }
    }

    private fun hexByte(h: Int) {
        if (st.dest != DEST_TEXT) return
        if (skipChars > 0) {
            skipChars--
            return
        }
        pendingBytes.write(h)
    }

    private fun commitFont() {
        if (fontNum >= 0) {
            val name = fontName.toString().trim()
            fontFamilies[fontNum] = fontFamilyFor(name, null) ?: fontHint ?: "sans-serif"
            fontCharset?.let { fontCharsets[fontNum] = it }
        }
        fontName.setLength(0)
        fontNum = -1
        fontHint = null
        fontCharset = null
    }

    // ----- control words -----

    private fun isLetter(b: Int) = (b in 'a'.code..'z'.code) || (b in 'A'.code..'Z'.code)
    private fun isDigit(b: Int) = b in '0'.code..'9'.code

    private fun hexValue(b: Int): Int = when (b) {
        in '0'.code..'9'.code -> b - '0'.code
        in 'a'.code..'f'.code -> b - 'a'.code + 10
        in 'A'.code..'F'.code -> b - 'A'.code + 10
        else -> -1
    }

    /** Handles the control sequence starting at [start] (a backslash); returns the next index. */
    private fun control(start: Int): Int {
        var i = start + 1
        if (i >= data.size) return i
        val c = data[i].toInt() and 0xFF
        if (c == '\''.code) {
            // Hex escapes are buffered (not flushed) so multi-byte code pages decode correctly.
            i++
            if (i + 1 < data.size) {
                val hi = hexValue(data[i].toInt() and 0xFF)
                val lo = hexValue(data[i + 1].toInt() and 0xFF)
                i += 2
                if (hi >= 0 && lo >= 0) hexByte(hi * 16 + lo)
            }
            return i
        }
        flushText()
        if (!isLetter(c)) {
            i++
            when (c.toChar()) {
                '\\', '{', '}' -> plainChar(c.toChar())
                '~' -> plainChar(' ')
                '_' -> plainChar('-')
                '*' -> st.dest = DEST_SKIP
                '\n', '\r' -> if (st.dest == DEST_TEXT) endParagraph()
                else -> {}
            }
            return i
        }
        val wordStart = i
        while (i < data.size && isLetter(data[i].toInt() and 0xFF) && i - wordStart < 32) i++
        val word = String(data, wordStart, i - wordStart, Charsets.US_ASCII)
        var param: Int? = null
        if (i < data.size) {
            val neg = data[i] == '-'.code.toByte()
            val digitStart = if (neg) i + 1 else i
            if (digitStart < data.size && isDigit(data[digitStart].toInt() and 0xFF)) {
                i = digitStart
                var v = 0L
                var digits = 0
                while (i < data.size && isDigit(data[i].toInt() and 0xFF)) {
                    if (digits < 10) v = v * 10 + (data[i] - '0'.code.toByte())
                    digits++
                    i++
                }
                if (neg) v = -v
                param = v.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            }
        }
        if (i < data.size && data[i] == ' '.code.toByte()) i++
        if (word == "bin") return i + maxOf(0, param ?: 0)
        controlWord(word, param)
        return i
    }

    private fun controlWord(word: String, param: Int?) {
        when (st.dest) {
            DEST_SKIP -> return
            DEST_FONTTBL -> {
                fontTableWord(word, param)
                return
            }
            DEST_COLORTBL -> {
                when (word) {
                    "red" -> { red = (param ?: 0).coerceIn(0, 255); colorSet = true }
                    "green" -> { green = (param ?: 0).coerceIn(0, 255); colorSet = true }
                    "blue" -> { blue = (param ?: 0).coerceIn(0, 255); colorSet = true }
                }
                return
            }
        }
        val on = param != 0
        when (word) {
            "fonttbl" -> st.dest = DEST_FONTTBL
            "colortbl" -> {
                st.dest = DEST_COLORTBL
                colors.clear()
            }
            in SKIP_DESTINATIONS -> st.dest = DEST_SKIP
            "ansicpg" -> param?.let { cp -> charsetFor(cp)?.let { charset = it } }
            "mac" -> charsetFor(10000)?.let { charset = it }
            "pc" -> charsetFor(437)?.let { charset = it }
            "pca" -> charsetFor(850)?.let { charset = it }
            "deff" -> defaultFont = param ?: 0
            "f" -> st.font = param ?: -1
            "uc" -> st.uc = (param ?: 1).coerceIn(0, 10)
            "u" -> {
                var code = param ?: 0
                if (code < 0) code += 65536
                literal(code.toChar())
                skipChars = st.uc
            }
            "par", "sect" -> endParagraph()
            "line" -> literal('\n')
            "tab" -> literal('\t')
            "page" -> {
                if (para.isNotEmpty()) endParagraph()
                flushTable()
                blocks.add(PageBreakBlock)
            }
            "emdash" -> literal('—')
            "endash" -> literal('–')
            "bullet" -> literal('•')
            "lquote" -> literal('‘')
            "rquote" -> literal('’')
            "ldblquote" -> literal('“')
            "rdblquote" -> literal('”')
            "emspace", "enspace", "qmspace" -> literal(' ')
            "plain" -> {
                st.bold = false
                st.italic = false
                st.underline = false
                st.strike = false
                st.fontSizeHalf = 24
                st.color = 0
                st.font = -1
                st.vert = VERT_NONE
                st.hidden = false
            }
            "b" -> st.bold = on
            "i" -> st.italic = on
            "strike", "striked" -> st.strike = on
            "ul", "uld", "uldb", "ulw", "ulth", "uldash", "uldashd", "uldashdd", "ulwave", "ulhwave" -> st.underline = on
            "ulnone" -> st.underline = false
            "fs" -> st.fontSizeHalf = (param ?: 24).coerceIn(2, 400)
            "cf" -> st.color = param ?: 0
            "super" -> st.vert = VERT_SUPER
            "sub" -> st.vert = VERT_SUB
            "nosupersub" -> st.vert = VERT_NONE
            "v" -> st.hidden = on
            "pard" -> {
                st.align = ALIGN_LEFT
                st.li = 0
                st.ri = 0
                st.fi = 0
                st.sb = 0
                st.sa = 0
                st.lineMult = 1f
                st.inTable = false
            }
            "ql" -> st.align = ALIGN_LEFT
            "qc" -> st.align = ALIGN_CENTER
            "qr" -> st.align = ALIGN_RIGHT
            "qj", "qd" -> st.align = ALIGN_JUSTIFY
            "li", "lin" -> st.li = param ?: 0
            "ri", "rin" -> st.ri = param ?: 0
            "fi" -> st.fi = param ?: 0
            "sb" -> st.sb = param ?: 0
            "sa" -> st.sa = param ?: 0
            "sl" -> {
                val p = param ?: 0
                st.lineMult = if (p > 0) (p / 240f).coerceIn(0.8f, 3f) else 1f
            }
            "intbl" -> st.inTable = true
            "trowd" -> cellX.clear()
            "cellx" -> cellX.add(param ?: 0)
            "cell" -> endCell()
            "row" -> endRow()
        }
    }

    private fun fontTableWord(word: String, param: Int?) {
        when (word) {
            "f" -> {
                if (fontNum >= 0) commitFont()
                fontName.setLength(0)
                fontNum = param ?: -1
            }
            "froman" -> fontHint = "serif"
            "fmodern" -> fontHint = "monospace"
            "fswiss", "fnil", "fscript", "fdecor", "ftech", "fbidi" -> fontHint = "sans-serif"
            "fcharset" -> fontCharset = FCHARSET_CODEPAGES[param ?: 0]?.let { charsetFor(it) }
        }
    }

    private fun charsetFor(cp: Int): Charset? {
        val names = when (cp) {
            932 -> listOf("Shift_JIS", "windows-31j")
            936 -> listOf("GBK")
            949 -> listOf("EUC-KR")
            950 -> listOf("Big5")
            65001 -> listOf("UTF-8")
            10000 -> listOf("x-MacRoman", "MacRoman")
            else -> listOf("windows-$cp", "cp$cp", "x-windows-$cp")
        }
        for (name in names) {
            try {
                return Charset.forName(name)
            } catch (e: Exception) {
                // try the next alias
            }
        }
        return null
    }

    // ----- paragraphs and tables -----

    private fun paraStyle(): ParaStyle = ParaStyle(
        align = st.align,
        spaceBeforePt = (st.sb / 20f).coerceIn(0f, 200f),
        spaceAfterPt = (st.sa / 20f).coerceIn(0f, 200f),
        lineMult = st.lineMult,
        leftPt = st.li / 20f,
        rightPt = st.ri / 20f,
        firstLinePt = st.fi / 20f,
        fontSizePt = st.fontSizeHalf / 2f,
    )

    private fun endParagraph() {
        flushText()
        val block = ParaBlock(para, paraStyle())
        para = SpannableStringBuilder()
        if (st.inTable) {
            cellBlocks.add(block)
        } else {
            flushTable()
            blocks.add(block)
        }
    }

    private fun endCell() {
        flushText()
        if (para.isNotEmpty() || cellBlocks.isEmpty()) {
            cellBlocks.add(ParaBlock(para, paraStyle()))
            para = SpannableStringBuilder()
        }
        rowCells.add(TableCell(cellBlocks))
        cellBlocks = ArrayList()
    }

    private fun endRow() {
        flushText()
        if (para.isNotEmpty() || cellBlocks.isNotEmpty()) endCell()
        if (rowCells.isEmpty()) return
        if (tableRows.isEmpty()) tableWidths = widthsFromCellX()
        tableRows.add(rowCells)
        rowCells = ArrayList()
    }

    private fun widthsFromCellX(): FloatArray? {
        if (cellX.isEmpty()) return null
        val w = FloatArray(cellX.size)
        var prev = 0
        for ((k, x) in cellX.withIndex()) {
            w[k] = (x - prev) / 20f
            prev = x
        }
        return if (w.all { it > 0f }) w else null
    }

    private fun flushTable() {
        if (rowCells.isNotEmpty() || cellBlocks.isNotEmpty()) endRow()
        if (tableRows.isEmpty()) return
        blocks.add(TableBlock(tableRows, tableWidths))
        tableRows = ArrayList()
        tableWidths = null
    }

    private companion object {
        const val DEST_TEXT = 0
        const val DEST_SKIP = 1
        const val DEST_FONTTBL = 2
        const val DEST_COLORTBL = 3

        val SKIP_DESTINATIONS = setOf(
            "stylesheet", "info", "pict", "header", "headerl", "headerr", "headerf", "footer", "footerl",
            "footerr", "footerf", "footnote", "themedata", "colorschememapping", "datastore", "latentstyles",
            "listtable", "listoverridetable", "rsidtbl", "generator", "xmlnstbl", "filetbl", "revtbl",
            "pgdsctbl", "pn", "pntxta", "pntxtb", "fldinst", "nonshppict", "shppict", "shp", "shpinst",
            "objdata", "bkmkstart", "bkmkend", "xe", "tc", "tcn", "ftnsep", "ftnsepc", "ftncn", "aftnsep",
            "aftnsepc", "aftncn", "do", "template", "userprops", "docvar", "mmathPr", "wgrffmtfilter",
            "listpicture", "atnid", "atnauthor", "annotation", "atrfstart", "atrfend", "background",
            "operator", "title", "subject", "author", "keywords", "comment", "doccomm", "company",
            "fontemb", "fontfile", "blipuid", "passwordhash", "protusertbl",
        )

        val FCHARSET_CODEPAGES = mapOf(
            0 to 1252, 77 to 10000, 128 to 932, 129 to 949, 134 to 936, 136 to 950, 161 to 1253,
            162 to 1254, 163 to 1258, 177 to 1255, 178 to 1256, 186 to 1257, 204 to 1251, 222 to 874,
            238 to 1250,
        )
    }
}
