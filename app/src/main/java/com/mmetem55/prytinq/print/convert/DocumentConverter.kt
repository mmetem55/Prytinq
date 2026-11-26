package com.mmetem55.prytinq.print.convert

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Html
import android.text.SpannableStringBuilder
import org.xmlpull.v1.XmlPullParserException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Converts non-PDF documents (DOCX, ODT, RTF, plain text, HTML, XLSX) into a paginated PDF so the regular PDF rasterisation path can print
 * them.
 */
object DocumentConverter {
    enum class Kind { PDF, IMAGE, DOCX, ODT, RTF, TEXT, HTML, XLSX, LEGACY_OFFICE, UNSUPPORTED }

    private const val LEGACY_MESSAGE = "This format cannot be rendered in-app; export it as PDF and print that."
    private const val UNSUPPORTED_MESSAGE = "This file type is not supported; export it as PDF and print that."
    private const val MAX_INPUT_BYTES = 100L * 1024 * 1024
    private const val MAX_TEXT_BYTES = 8 * 1024 * 1024
    private const val MAX_RTF_BYTES = 64 * 1024 * 1024

    private val DOCX_MIMES = setOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
        "application/vnd.ms-word.document.macroenabled.12",
        "application/vnd.ms-word.template.macroenabled.12",
    )
    private val XLSX_MIMES = setOf(
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
        "application/vnd.ms-excel.sheet.macroenabled.12",
        "application/vnd.ms-excel.template.macroenabled.12",
    )
    private val TEXT_MIMES = setOf(
        "application/json", "application/xml", "application/x-sh", "application/javascript",
        "application/x-javascript", "application/x-yaml", "application/yaml", "application/csv",
        "application/x-csv", "application/sql", "application/x-subrip", "application/x-tex",
    )
    private val TEXT_EXTENSIONS = setOf(
        "txt", "text", "md", "markdown", "log", "csv", "tsv", "json", "xml", "ini", "cfg", "conf", "yaml",
        "yml", "properties", "sh", "bat", "cmd", "ps1", "java", "kt", "kts", "c", "h", "cpp", "hpp", "cc",
        "py", "js", "ts", "css", "sql", "srt", "vtt", "tex", "gradle", "toml", "rst", "asc", "nfo", "diff",
        "patch", "go", "rs", "rb", "php", "pl", "swift", "lua",
    )
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif")
    private val LEGACY_EXTENSIONS = setOf(
        "doc", "dot", "xls", "xlt", "xlsb", "ppt", "pps", "pot", "pptx", "pptm", "ppsx", "potx",
        "ods", "odp", "odg", "pages", "numbers", "key", "wps", "wpd",
    )

    /** Detect by MIME type (contentResolver.getType) first, then by file extension of displayName. */
    fun detect(context: Context, uri: Uri): Kind {
        val rawMime: String? = try {
            context.contentResolver.getType(uri)
        } catch (e: Exception) {
            null
        }
        val mime = rawMime?.lowercase()?.substringBefore(';')?.trim()
        val byMime = mime?.let { kindForMime(it) }
        if (byMime != null && byMime != Kind.TEXT && byMime != Kind.LEGACY_OFFICE) return byMime
        // Generic "text/plain", legacy MIME types some providers report for .csv ("application/vnd.ms-excel"), or no MIME at all: the extension is more
        // informative.
        val ext = displayName(context, uri).substringAfterLast('.', "").lowercase()
        val byExt = kindForExtension(ext)
        if (byExt != null) return byExt
        if (byMime != null) return byMime
        return sniff(context, uri)
    }

    /** Best display name for the uri (OpenableColumns.DISPLAY_NAME, fallback last path segment). */
    fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (e: Exception) {
            // Providers may refuse the query; fall back to the path.
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "document"
    }

    /**
     * Converts DOCX/ODT/RTF/TEXT/HTML/XLSX to a multi-page PDF written to [out]. Page is [pageWidthPt] x [pageHeightPt] PostScript points (72/in); content is
     * laid out inside [marginPt] on every side.
     */
    fun convertToPdf(
        context: Context,
        uri: Uri,
        kind: Kind,
        pageWidthPt: Int,
        pageHeightPt: Int,
        marginPt: Float,
        out: File,
    ) {
        when (kind) {
            Kind.LEGACY_OFFICE -> throw UnsupportedOperationException(LEGACY_MESSAGE)
            Kind.UNSUPPORTED -> throw UnsupportedOperationException(UNSUPPORTED_MESSAGE)
            Kind.PDF, Kind.IMAGE -> throw UnsupportedOperationException("PDF and image files are printed directly and need no conversion.")
            else -> {}
        }
        require(pageWidthPt >= 144 && pageHeightPt >= 144) { "Page size ${pageWidthPt}x$pageHeightPt pt is too small." }
        require(marginPt >= 0f && marginPt * 2 < minOf(pageWidthPt, pageHeightPt) - 72) { "Margin $marginPt pt is too large for the page." }

        val label = when (kind) {
            Kind.DOCX -> "Word"
            Kind.ODT -> "OpenDocument"
            Kind.XLSX -> "Excel"
            Kind.RTF -> "RTF"
            Kind.HTML -> "HTML"
            else -> "text"
        }
        val src = copyToCache(context, uri)
        try {
            val engine = PdfLayoutEngine(pageWidthPt, pageHeightPt, marginPt)
            when (kind) {
                Kind.DOCX, Kind.ODT, Kind.XLSX -> ZipFile(src).use { zip ->
                    val blocks = when (kind) {
                        Kind.DOCX -> DocxReader(zip).read()
                        Kind.ODT -> OdtReader(zip).read()
                        else -> XlsxReader(zip, engine.contentWidth).read()
                    }
                    engine.render(blocks, out)
                }
                Kind.RTF -> {
                    val (bytes, truncated) = readCapped(src, MAX_RTF_BYTES)
                    val blocks = RtfReader(bytes).read().toMutableList()
                    if (truncated) blocks.add(truncationNote())
                    engine.render(blocks, out)
                }
                Kind.HTML -> {
                    val (bytes, truncated) = readCapped(src, MAX_TEXT_BYTES)
                    val blocks = htmlBlocks(bytes).toMutableList()
                    if (truncated) blocks.add(truncationNote())
                    engine.render(blocks, out)
                }
                else -> {
                    val (bytes, truncated) = readCapped(src, MAX_TEXT_BYTES)
                    engine.render(textBlocks(decodeText(bytes, null, truncated), truncated), out)
                }
            }
        } catch (e: UnsupportedOperationException) {
            out.delete()
            throw e
        } catch (e: IllegalArgumentException) {
            out.delete()
            throw e
        } catch (e: ZipException) {
            out.delete()
            throw IOException("The $label file is damaged or is not a valid $label document.", e)
        } catch (e: IOException) {
            out.delete()
            throw e
        } catch (e: XmlPullParserException) {
            out.delete()
            throw IllegalArgumentException("The $label file is damaged (invalid XML: ${e.message}).", e)
        } catch (e: OutOfMemoryError) {
            out.delete()
            throw IOException("The document is too large to convert on this device.")
        } catch (e: RuntimeException) {
            out.delete()
            throw IllegalArgumentException("Could not read the $label file: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            src.delete()
        }
    }

    // ----- detection helpers -----

    private fun kindForMime(m: String): Kind? = when {
        m == "application/pdf" -> Kind.PDF
        m == "image/svg+xml" -> Kind.UNSUPPORTED
        m.startsWith("image/") -> Kind.IMAGE
        m in DOCX_MIMES -> Kind.DOCX
        m in XLSX_MIMES -> Kind.XLSX
        m == "application/vnd.oasis.opendocument.text" || m == "application/vnd.oasis.opendocument.text-template" -> Kind.ODT
        m == "application/rtf" || m == "text/rtf" || m == "application/x-rtf" || m == "text/richtext" -> Kind.RTF
        m == "text/html" || m == "application/xhtml+xml" -> Kind.HTML
        m == "application/msword" || m.startsWith("application/vnd.ms-") ||
            m.startsWith("application/vnd.openxmlformats-officedocument.presentationml") ||
            m.startsWith("application/vnd.oasis.opendocument.") -> Kind.LEGACY_OFFICE
        m.startsWith("text/") || m in TEXT_MIMES -> Kind.TEXT
        else -> null
    }

    private fun kindForExtension(ext: String): Kind? = when (ext) {
        "" -> null
        "pdf" -> Kind.PDF
        in IMAGE_EXTENSIONS -> Kind.IMAGE
        "docx", "docm", "dotx", "dotm" -> Kind.DOCX
        "odt", "ott" -> Kind.ODT
        "rtf" -> Kind.RTF
        "htm", "html", "xhtml" -> Kind.HTML
        "xlsx", "xlsm", "xltx", "xltm" -> Kind.XLSX
        in LEGACY_EXTENSIONS -> Kind.LEGACY_OFFICE
        in TEXT_EXTENSIONS -> Kind.TEXT
        else -> null
    }

    /** Last resort: look at the first bytes (and zip entry names) of the content. */
    private fun sniff(context: Context, uri: Uri): Kind {
        val head = ByteArray(16)
        val n = try {
            context.contentResolver.openInputStream(uri)?.use { s ->
                var off = 0
                while (off < head.size) {
                    val r = s.read(head, off, head.size - off)
                    if (r < 0) break
                    off += r
                }
                off
            } ?: 0
        } catch (e: Exception) {
            0
        }
        if (n < 4) return Kind.UNSUPPORTED
        val ascii = String(head, 0, n, Charsets.ISO_8859_1)
        val b0 = head[0].toInt() and 0xFF
        val b1 = head[1].toInt() and 0xFF
        return when {
            ascii.startsWith("%PDF") -> Kind.PDF
            ascii.startsWith("{\\rtf") -> Kind.RTF
            b0 == 0x89 && ascii.startsWith("PNG", 1) -> Kind.IMAGE
            b0 == 0xFF && b1 == 0xD8 -> Kind.IMAGE
            ascii.startsWith("GIF8") || ascii.startsWith("BM") -> Kind.IMAGE
            ascii.startsWith("RIFF") && n >= 12 && ascii.startsWith("WEBP", 8) -> Kind.IMAGE
            b0 == 0xD0 && b1 == 0xCF -> Kind.LEGACY_OFFICE
            ascii.startsWith("PK") -> sniffZip(context, uri)
            ascii.trimStart().lowercase().let { it.startsWith("<!doc") || it.startsWith("<html") } -> Kind.HTML
            else -> Kind.UNSUPPORTED
        }
    }

    private fun sniffZip(context: Context, uri: Uri): Kind = try {
        context.contentResolver.openInputStream(uri)?.use { s ->
            val zin = ZipInputStream(s)
            var result = Kind.UNSUPPORTED
            var count = 0
            while (count < 400) {
                val e = zin.nextEntry ?: break
                count++
                val name = e.name
                val k = when {
                    name == "word/document.xml" -> Kind.DOCX
                    name == "xl/workbook.xml" -> Kind.XLSX
                    name.startsWith("ppt/") -> Kind.LEGACY_OFFICE
                    name == "mimetype" -> {
                        val mt = String(zin.readBytes().take(100).toByteArray(), Charsets.US_ASCII).trim()
                        if (mt == "application/vnd.oasis.opendocument.text") Kind.ODT else Kind.LEGACY_OFFICE
                    }
                    else -> null
                }
                if (k != null) {
                    result = k
                    break
                }
            }
            result
        } ?: Kind.UNSUPPORTED
    } catch (e: Exception) {
        Kind.UNSUPPORTED
    }

    // ----- I/O helpers -----

    private fun copyToCache(context: Context, uri: Uri): File {
        val dir = File(context.cacheDir, "convert").apply { mkdirs() }
        val f = File.createTempFile("src", ".bin", dir)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open the document.")
            input.use { i ->
                FileOutputStream(f).use { o ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val r = i.read(buf)
                        if (r < 0) break
                        total += r
                        if (total > MAX_INPUT_BYTES) throw IOException("The document is larger than 100 MB and cannot be converted.")
                        o.write(buf, 0, r)
                    }
                }
            }
            return f
        } catch (e: Throwable) {
            f.delete()
            throw e
        }
    }

    /** Reads at most [cap] bytes; the flag tells whether the file was longer. */
    private fun readCapped(f: File, cap: Int): Pair<ByteArray, Boolean> {
        if (f.length() <= cap) return f.readBytes() to false
        val buf = ByteArray(cap)
        var off = 0
        FileInputStream(f).use { s ->
            while (off < cap) {
                val r = s.read(buf, off, cap - off)
                if (r < 0) break
                off += r
            }
        }
        return (if (off == cap) buf else buf.copyOf(off)) to true
    }

    private fun truncationNote(): Block = ParaBlock("[truncated: file too large]", ParaStyle(spaceBeforePt = 6f, fontSizePt = 9f))

    /** BOM-aware decoding; strict UTF-8 with a windows-1252 fallback when no charset is declared. */
    private fun decodeText(bytes: ByteArray, declared: Charset?, truncated: Boolean): String {
        fun b(i: Int) = bytes[i].toInt() and 0xFF
        if (bytes.size >= 3 && b(0) == 0xEF && b(1) == 0xBB && b(2) == 0xBF) return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        if (bytes.size >= 2 && b(0) == 0xFF && b(1) == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        if (bytes.size >= 2 && b(0) == 0xFE && b(1) == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        if (declared != null) return String(bytes, declared)
        var len = bytes.size
        if (truncated) {
            // Do not let a multi-byte sequence cut at the cap force the fallback charset.
            var k = 0
            while (len > 0 && k < 3 && (b(len - 1) and 0xC0) == 0x80) {
                len--
                k++
            }
            if (len > 0 && b(len - 1) >= 0xC0) len--
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, 0, len))
                .toString()
        } catch (e: CharacterCodingException) {
            String(bytes, WINDOWS_1252)
        }
    }

    // ----- plain text -----

    private fun expandTabs(s: String): String {
        if (s.none { it < ' ' }) return s
        val sb = StringBuilder(s.length + 16)
        for (ch in s) {
            when {
                ch == '\t' -> {
                    val spaces = 4 - (sb.length % 4)
                    repeat(spaces) { sb.append(' ') }
                }
                ch < ' ' -> sb.append(' ')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun textBlocks(text: String, truncated: Boolean): List<Block> {
        val size = 10f
        val style = ParaStyle(fontSizePt = size)
        val mono = RunStyle(family = "monospace")
        val blocks = ArrayList<Block>()
        val chunk = StringBuilder()
        var lines = 0
        fun flush() {
            if (lines == 0) return
            val ssb = SpannableStringBuilder()
            ssb.appendStyled(chunk, mono, size)
            blocks.add(ParaBlock(ssb, style))
            chunk.setLength(0)
            lines = 0
        }
        val body = when {
            text.endsWith("\r\n") -> text.substring(0, text.length - 2)
            text.endsWith("\n") || text.endsWith("\r") -> text.substring(0, text.length - 1)
            else -> text
        }
        for (raw in body.lineSequence()) {
            val parts = raw.split('\u000C')
            for ((k, part) in parts.withIndex()) {
                if (k > 0) {
                    flush()
                    blocks.add(PageBreakBlock)
                }
                if (lines > 0) chunk.append('\n')
                chunk.append(expandTabs(part))
                lines++
                if (lines >= 120) flush()
            }
        }
        flush()
        if (truncated) blocks.add(truncationNote())
        return blocks
    }

    // ----- HTML -----

    private val CHARSET_RE = Regex("charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-:.]+)", RegexOption.IGNORE_CASE)
    private val DROP_ELEMENTS_RE = Regex("(?is)<(script|style|head|noscript|template)\\b.*?</\\1\\s*>")
    private val CELL_END_RE = Regex("(?i)</t[dh]\\s*>")
    private val ROW_END_RE = Regex("(?i)</tr\\s*>")
    private val HR_RE = Regex("(?i)<hr\\b[^>]*>")

    private fun htmlBlocks(bytes: ByteArray): List<Block> {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val declared = CHARSET_RE.find(head)?.groupValues?.get(1)?.let { name ->
            try {
                Charset.forName(name)
            } catch (e: Exception) {
                null
            }
        }
        var html = decodeText(bytes, declared, false)
        html = DROP_ELEMENTS_RE.replace(html, " ")
        html = CELL_END_RE.replace(html, "&nbsp;&nbsp;&nbsp; ")
        html = ROW_END_RE.replace(html, "<br>")
        html = HR_RE.replace(html, "<br>\u2014\u2014\u2014\u2014\u2014\u2014\u2014\u2014<br>")
        // Images are not fetched; a zero-size drawable keeps the "missing image" icon out.
        val imageGetter = Html.ImageGetter { _ -> ColorDrawable(Color.TRANSPARENT).apply { setBounds(0, 0, 0, 0) } }
        val spanned = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT, imageGetter, null)
        val ssb = SpannableStringBuilder(spanned)
        var end = ssb.length
        while (end > 0 && ssb[end - 1].isWhitespace()) end--
        if (end < ssb.length) ssb.delete(end, ssb.length)
        return listOf(ParaBlock(ssb, ParaStyle(fontSizePt = 11f)))
    }
}
