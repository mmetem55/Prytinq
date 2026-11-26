package com.mmetem55.prytinq.scan.export

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Size, colour components and nominal size in inches of one JPEG scan page. */
class JpegInfo(val width: Int, val height: Int, val components: Int, val dpi: Int)

object ScanExport {

    /** Reads the SOF marker of a baseline/progressive JPEG; null when [jpeg] is not a JPEG. */
    fun inspect(jpeg: ByteArray, dpiHint: Int): JpegInfo? {
        if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + 9 < jpeg.size) {
            if (jpeg[i] != 0xFF.toByte()) { i++; continue }
            val m = jpeg[i + 1].toInt() and 0xFF
            if (m == 0xFF) { i++; continue }
            if (m == 0xD8 || m == 0x01 || m in 0xD0..0xD7) { i += 2; continue }
            val len = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                val h = ((jpeg[i + 5].toInt() and 0xFF) shl 8) or (jpeg[i + 6].toInt() and 0xFF)
                val w = ((jpeg[i + 7].toInt() and 0xFF) shl 8) or (jpeg[i + 8].toInt() and 0xFF)
                val comps = jpeg[i + 9].toInt() and 0xFF
                return JpegInfo(w, h, comps, dpiHint)
            }
            i += 2 + len
        }
        return null
    }

    /**
     * A PDF with one page per JPEG, each page exactly the scanned size. The JPEG bytes are embedded as they are (DCTDecode), so nothing is re-compressed and
     * the file stays small.
     */
    fun pdf(pages: List<ByteArray>, dpis: List<Int>, out: OutputStream) {
        require(pages.isNotEmpty())
        val infos = pages.mapIndexed { i, p -> inspect(p, dpis[i]) ?: throw IllegalArgumentException("not a JPEG") }
        val offsets = ArrayList<Long>()
        var pos = 0L
        fun w(b: ByteArray) { out.write(b); pos += b.size }
        fun w(s: String) = w(s.toByteArray(Charsets.ISO_8859_1))
        fun obj(n: Int) { while (offsets.size < n) offsets.add(0); offsets[n - 1] = pos }

        w("%PDF-1.4\n%âãÏÓ\n")
        // objects: 1 catalog, 2 pages, then per page: page, content, image
        val kids = pages.indices.joinToString(" ") { "${3 + it * 3} 0 R" }
        obj(1); w("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        obj(2); w("2 0 obj\n<< /Type /Pages /Kids [$kids] /Count ${pages.size} >>\nendobj\n")
        for ((i, info) in infos.withIndex()) {
            val pageObj = 3 + i * 3
            val wPt = info.width * 72.0 / info.dpi
            val hPt = info.height * 72.0 / info.dpi
            val cs = if (info.components == 1) "/DeviceGray" else if (info.components == 4) "/DeviceCMYK" else "/DeviceRGB"
            val content = "q ${fmt(wPt)} 0 0 ${fmt(hPt)} 0 0 cm /Im0 Do Q"
            obj(pageObj)
            w("$pageObj 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${fmt(wPt)} ${fmt(hPt)}] /Resources << /XObject << /Im0 ${pageObj + 2} 0 R >> >> /Contents ${pageObj + 1} 0 R >>\nendobj\n")
            obj(pageObj + 1)
            w("${pageObj + 1} 0 obj\n<< /Length ${content.length} >>\nstream\n$content\nendstream\nendobj\n")
            obj(pageObj + 2)
            w("${pageObj + 2} 0 obj\n<< /Type /XObject /Subtype /Image /Width ${info.width} /Height ${info.height} /ColorSpace $cs /BitsPerComponent 8 /Filter /DCTDecode " +
                (if (info.components == 4) "/Decode [1 0 1 0 1 0 1 0] " else "") + "/Length ${pages[i].size} >>\nstream\n")
            w(pages[i])
            w("\nendstream\nendobj\n")
        }
        val xref = pos
        val count = offsets.size + 1
        w("xref\n0 $count\n0000000000 65535 f \n")
        for (o in offsets) w(String.format(java.util.Locale.US, "%010d 00000 n \n", o))
        w("trailer\n<< /Size $count /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    }

    private fun fmt(d: Double) = String.format(java.util.Locale.US, "%.2f", d)

    /** A .docx with one page per scan, the image filling the page. Page size follows the first scan. */
    fun docx(pages: List<ByteArray>, dpis: List<Int>, out: OutputStream) {
        require(pages.isNotEmpty())
        val infos = pages.mapIndexed { i, p -> inspect(p, dpis[i]) ?: throw IllegalArgumentException("not a JPEG") }
        // Word page size in twips (1/1440 in), image size in EMU (914400 per inch); text area = whole page.
        val pageW = (infos[0].width * 1440L / infos[0].dpi).toInt().coerceIn(1440, 31680)
        val pageH = (infos[0].height * 1440L / infos[0].dpi).toInt().coerceIn(1440, 31680)
        val zip = ZipOutputStream(out)
        fun entry(name: String, data: ByteArray, stored: Boolean = false) {
            val e = ZipEntry(name)
            if (stored) {
                e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                e.crc = CRC32().also { it.update(data) }.value
            }
            zip.putNextEntry(e); zip.write(data); zip.closeEntry()
        }
        fun entry(name: String, text: String) = entry(name, text.toByteArray(Charsets.UTF_8))

        entry("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="jpg" ContentType="image/jpeg"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""")
        entry("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""")
        val rels = StringBuilder("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        val body = StringBuilder()
        for ((i, info) in infos.withIndex()) {
            val n = i + 1
            rels.append("""<Relationship Id="rIdImg$n" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/scan$n.jpg"/>""")
            // fit inside the page (minus nothing: margins are zero) keeping the aspect ratio
            val cx = info.width * 914400L / info.dpi
            val cy = info.height * 914400L / info.dpi
            val maxX = pageW * 635L; val maxY = pageH * 635L     // twips -> EMU (914400 / 1440 = 635)
            val k = minOf(1.0, maxX.toDouble() / cx, maxY.toDouble() / cy) * 0.97
            val ex = (cx * k).toLong(); val ey = (cy * k).toLong()
            val pageBreak = if (i > 0) "<w:pageBreakBefore/>" else ""
            body.append("""<w:p><w:pPr>$pageBreak<w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/></w:pPr><w:r><w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent cx="$ex" cy="$ey"/><wp:docPr id="$n" name="Scan $n"/><a:graphic xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:nvPicPr><pic:cNvPr id="$n" name="scan$n.jpg"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="rIdImg$n"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$ex" cy="$ey"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>""")
        }
        rels.append("</Relationships>")
        entry("word/_rels/document.xml.rels", rels.toString())
        entry("word/document.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"><w:body>$body<w:sectPr><w:pgSz w:w="$pageW" w:h="$pageH"/><w:pgMar w:top="0" w:right="0" w:bottom="0" w:left="0" w:header="0" w:footer="0" w:gutter="0"/></w:sectPr></w:body></w:document>""")
        for ((i, p) in pages.withIndex()) entry("word/media/scan${i + 1}.jpg", p, stored = true)
        zip.finish()
    }

    /** An OpenDocument text file (.odt) with one scan per page, read by LibreOffice, Google Docs, Word and others. */
    fun odt(pages: List<ByteArray>, dpis: List<Int>, out: OutputStream) {
        require(pages.isNotEmpty())
        val infos = pages.mapIndexed { i, p -> inspect(p, dpis[i]) ?: throw IllegalArgumentException("not a JPEG") }
        fun inch(v: Double) = String.format(java.util.Locale.US, "%.4fin", v)
        val pw = infos[0].width.toDouble() / infos[0].dpi
        val ph = infos[0].height.toDouble() / infos[0].dpi
        val ns = "xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\" xmlns:style=\"urn:oasis:names:tc:opendocument:xmlns:style:1.0\" " +
            "xmlns:text=\"urn:oasis:names:tc:opendocument:xmlns:text:1.0\" xmlns:draw=\"urn:oasis:names:tc:opendocument:xmlns:drawing:1.0\" " +
            "xmlns:fo=\"urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0\" xmlns:svg=\"urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0\" " +
            "xmlns:xlink=\"http://www.w3.org/1999/xlink\" office:version=\"1.2\""
        val body = StringBuilder()
        for ((i, info) in infos.withIndex()) {
            val k = minOf(1.0, pw / (info.width.toDouble() / info.dpi), ph / (info.height.toDouble() / info.dpi)) * 0.97
            val w = info.width.toDouble() / info.dpi * k
            val h = info.height.toDouble() / info.dpi * k
            val style = if (i == 0) "P0" else "P1"
            body.append("<text:p text:style-name=\"$style\"><draw:frame draw:name=\"scan${i + 1}\" text:anchor-type=\"as-char\" svg:width=\"${inch(w)}\" svg:height=\"${inch(h)}\">" +
                "<draw:image xlink:href=\"Pictures/scan${i + 1}.jpg\" xlink:type=\"simple\" xlink:show=\"embed\" xlink:actuate=\"onLoad\"/></draw:frame></text:p>")
        }
        val zip = ZipOutputStream(out)
        fun stored(name: String, data: ByteArray) {
            val e = ZipEntry(name); e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
            e.crc = CRC32().also { it.update(data) }.value
            zip.putNextEntry(e); zip.write(data); zip.closeEntry()
        }
        fun text(name: String, t: String) { zip.putNextEntry(ZipEntry(name)); zip.write(t.toByteArray(Charsets.UTF_8)); zip.closeEntry() }
        stored("mimetype", "application/vnd.oasis.opendocument.text".toByteArray())   // must be first and uncompressed
        text("META-INF/manifest.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><manifest:manifest xmlns:manifest=\"urn:oasis:names:tc:opendocument:xmlns:manifest:1.0\" manifest:version=\"1.2\">" +
            "<manifest:file-entry manifest:full-path=\"/\" manifest:media-type=\"application/vnd.oasis.opendocument.text\"/>" +
            "<manifest:file-entry manifest:full-path=\"content.xml\" manifest:media-type=\"text/xml\"/><manifest:file-entry manifest:full-path=\"styles.xml\" manifest:media-type=\"text/xml\"/>" +
            pages.indices.joinToString("") { "<manifest:file-entry manifest:full-path=\"Pictures/scan${it + 1}.jpg\" manifest:media-type=\"image/jpeg\"/>" } + "</manifest:manifest>")
        text("styles.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><office:document-styles $ns><office:automatic-styles>" +
            "<style:page-layout style:name=\"pm1\"><style:page-layout-properties fo:page-width=\"${inch(pw)}\" fo:page-height=\"${inch(ph)}\" fo:margin-top=\"0in\" fo:margin-bottom=\"0in\" fo:margin-left=\"0in\" fo:margin-right=\"0in\" style:print-orientation=\"${if (pw > ph) "landscape" else "portrait"}\"/></style:page-layout>" +
            "</office:automatic-styles><office:master-styles><style:master-page style:name=\"Standard\" style:page-layout-name=\"pm1\"/></office:master-styles></office:document-styles>")
        text("content.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><office:document-content $ns><office:automatic-styles>" +
            "<style:style style:name=\"P0\" style:family=\"paragraph\" style:master-page-name=\"Standard\"><style:paragraph-properties fo:margin-top=\"0in\" fo:margin-bottom=\"0in\"/></style:style>" +
            "<style:style style:name=\"P1\" style:family=\"paragraph\"><style:paragraph-properties fo:margin-top=\"0in\" fo:margin-bottom=\"0in\" fo:break-before=\"page\"/></style:style>" +
            "</office:automatic-styles><office:body><office:text>$body</office:text></office:body></office:document-content>")
        for ((i, p) in pages.withIndex()) stored("Pictures/scan${i + 1}.jpg", p)
        zip.finish()
    }

    /** An RTF file (opens in Word, WordPad, LibreOffice, most note apps) with one scan per page. */
    fun rtf(pages: List<ByteArray>, dpis: List<Int>, out: OutputStream) {
        require(pages.isNotEmpty())
        val infos = pages.mapIndexed { i, p -> inspect(p, dpis[i]) ?: throw IllegalArgumentException("not a JPEG") }
        val pw = (infos[0].width * 1440L / infos[0].dpi).toInt()
        val ph = (infos[0].height * 1440L / infos[0].dpi).toInt()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0 Arial;}}\\paperw$pw\\paperh$ph\\margl0\\margr0\\margt0\\margb0\n")
        val hex = "0123456789abcdef".toByteArray()
        for ((i, info) in infos.withIndex()) {
            val k = minOf(1.0, pw.toDouble() / (info.width * 1440.0 / info.dpi), ph.toDouble() / (info.height * 1440.0 / info.dpi)) * 0.97
            val gw = (info.width * 1440.0 / info.dpi * k).toInt()
            val gh = (info.height * 1440.0 / info.dpi * k).toInt()
            w("{\\pard\\sl0\\sb0\\sa0 {\\pict\\jpegblip\\picw${info.width}\\pich${info.height}\\picwgoal$gw\\pichgoal$gh\n")
            val data = pages[i]
            val line = ByteArray(2 * 64 + 1)
            var n = 0
            for (b in data) {
                val v = b.toInt() and 0xFF
                line[n++] = hex[v ushr 4]; line[n++] = hex[v and 15]
                if (n >= 128) { line[n++] = '\n'.code.toByte(); out.write(line, 0, n); n = 0 }
            }
            if (n > 0) { line[n++] = '\n'.code.toByte(); out.write(line, 0, n) }
            w("}\\par}")
            if (i < infos.size - 1) w("\\page\n")
        }
        w("}")
    }
}
