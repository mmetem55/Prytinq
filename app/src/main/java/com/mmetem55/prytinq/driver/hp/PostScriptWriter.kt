package com.mmetem55.prytinq.driver.hp

import com.mmetem55.prytinq.print.render.RasterSink
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** PostScript job writer for HP's PostScript-only printers (HPLIP `hpps` models). */
class PsJobSpec(
    /** PostScript language level of the printer: 3 allows FlateDecode, 2 falls back to RunLengthDecode. */
    val level: Int,
    /** "hpps": HP's PJL header (what HPLIP's hpps filter writes); "jcl": the PPD's JCL strings; "raw": bare PostScript + Ctrl-D. */
    val mode: String,
    /** PJL `SET` lines (each ending in a newline) HPLIP's hpps filter writes for the PPD defaults, "hpps" mode only. */
    val pjl: String = "",
    /** The PPD's JCLBegin / JCLToPSInterpreter / JCLEnd strings in PPD notation (`<1B>` hex bytes), "jcl" mode only. */
    val jclBegin: String = "",
    val jclInterpreter: String = "",
    val jclEnd: String = "",
    val pages: Int,
    val user: String = "prytinq",
    val jobId: String = "1",
    val title: String = "Prytinq",
)

/** One sheet: where the image sits on the page (points, origin bottom-left) and how big its pixel grid is. */
class PsPage(
    val pageW: Float, val pageH: Float,
    val x: Float, val y: Float, val w: Float, val h: Float,
    val pxW: Int, val pxH: Int,
    val gray: Boolean,
    /** 0 = one-sided, 1 = long-edge, 2 = short-edge binding. */
    val duplex: Int = 0,
    /** Printer resolution to request (`/HWResolution`), 0 = leave the printer's default. */
    val hwResolution: Int = 0,
)

class PostScriptWriter(private val out: OutputStream, private val spec: PsJobSpec) {

    private var pageNo = 0
    private var rowsLeft = 0
    private var rowBytes = 0
    private var a85: Ascii85Stream? = null
    private var data: OutputStream? = null
    private var deflater: Deflater? = null

    fun begin() {
        when (spec.mode) {
            "hpps" -> {
                // HPLIP hppsfilter.c WriteHeader(): UEL + job name + user name + job name, then the PJL settings, then PostScript.
                val user = clean(spec.user)
                out.write(
                    (UEL + "@PJL JOBNAME=hplip_${user}_${clean(spec.jobId)}\n" + "@PJL SET USERNAME=\"$user\"\n" +
                        "@PJL SET JOBNAME=\"${clean(spec.title)}\"\n" + spec.pjl + "@PJL ENTER LANGUAGE=POSTSCRIPT\n").toByteArray(Charsets.ISO_8859_1),
                )
            }
            "jcl" -> { out.write(decodeJcl(spec.jclBegin)); out.write(decodeJcl(spec.jclInterpreter)) }
        }
        out.write(
            ("%!PS-Adobe-3.0\n%%Creator: Prytinq\n%%Title: ${clean(spec.title)}\n%%LanguageLevel: ${if (spec.level >= 3) 3 else 2}\n" +
                "%%DocumentData: Clean7Bit\n%%Pages: ${spec.pages}\n%%EndComments\n%%BeginProlog\n%%EndProlog\n").toByteArray(Charsets.ISO_8859_1),
        )
    }

    fun startPage(p: PsPage) {
        check(rowsLeft == 0) { "previous page not complete" }
        pageNo++
        val comps = if (p.gray) 1 else 3
        val device = StringBuilder("<< /PageSize [${f(p.pageW)} ${f(p.pageH)}] /ImagingBBox null")
        if (p.duplex != 0) device.append(" /Duplex true /Tumble ").append(if (p.duplex == 2) "true" else "false")
        if (p.hwResolution > 0) device.append(" /HWResolution [${p.hwResolution} ${p.hwResolution}]")
        device.append(" >> setpagedevice\n")
        val filters = if (spec.level >= 3) "/ASCII85Decode filter /FlateDecode filter" else "/ASCII85Decode filter /RunLengthDecode filter"
        val s = "%%Page: $pageNo $pageNo\n%%BeginPageSetup\n$device%%EndPageSetup\ngsave\n${f(p.x)} ${f(p.y)} translate ${f(p.w)} ${f(p.h)} scale\n" +
            (if (p.gray) "/DeviceGray" else "/DeviceRGB") + " setcolorspace\n" +
            "<< /ImageType 1 /Width ${p.pxW} /Height ${p.pxH} /BitsPerComponent 8 /Decode [" + (if (p.gray) "0 1" else "0 1 0 1 0 1") + "]\n" +
            "/ImageMatrix [${p.pxW} 0 0 -${p.pxH} 0 ${p.pxH}] /Interpolate false\n/DataSource currentfile $filters >> image\n"
        out.write(s.toByteArray(Charsets.ISO_8859_1))
        rowBytes = p.pxW * comps
        rowsLeft = p.pxH
        val ascii = Ascii85Stream(out)
        a85 = ascii
        if (spec.level >= 3) {
            val d = Deflater(6)
            deflater = d
            data = DeflaterOutputStream(ascii, d, 64 * 1024)
        } else {
            data = RunLengthStream(ascii)
        }
    }

    /** One pixel row, [rowBytes] long: RGB triples, or one gray byte per pixel for a gray page. */
    fun writeRow(row: ByteArray) {
        check(rowsLeft > 0) { "too many rows" }
        data!!.write(row, 0, rowBytes)
        rowsLeft--
    }

    fun endPage() {
        check(rowsLeft == 0) { "page incomplete: $rowsLeft rows missing" }
        when (val d = data) {
            is DeflaterOutputStream -> d.finish()
            is RunLengthStream -> d.finish()
        }
        deflater?.end(); deflater = null
        a85?.finish(); a85 = null; data = null
        out.write("grestore\nshowpage\n".toByteArray(Charsets.ISO_8859_1))
    }

    fun finish() {
        out.write("%%Trailer\n%%EOF\n".toByteArray(Charsets.ISO_8859_1))
        when (spec.mode) {
            "hpps" -> out.write((UEL + "@PJL EOJ\n" + UEL).toByteArray(Charsets.ISO_8859_1))
            "jcl" -> out.write(decodeJcl(spec.jclEnd))
            else -> out.write(0x04) // Ctrl-D ends a PostScript job on printers without PJL
        }
        out.flush()
    }

    companion object {
        const val UEL = "\u001B%-12345X"

        /** The PPD writes JCL as text with `<1B>`-style hex bytes. */
        fun decodeJcl(s: String): ByteArray {
            val o = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '<' && i + 3 < s.length && s[i + 3] == '>' && s[i + 1].isHex() && s[i + 2].isHex()) {
                    o.write(s.substring(i + 1, i + 3).toInt(16)); i += 4
                } else { o.write(c.code and 0xFF); i++ }
            }
            return o.toByteArray()
        }

        private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

        /** PJL / PostScript comments must stay on one line and inside quotes. */
        private fun clean(s: String): String = s.map { if (it.code < 0x20 || it == '"' || it > '~') '_' else it }.joinToString("").take(80)

        internal fun f(v: Float): String = java.math.BigDecimal(v.toDouble()).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }
}

/** PostScript ASCII85: groups of four bytes as five characters (`z` for four zero bytes), lines of 72 characters, ended by `~>`. */
internal class Ascii85Stream(private val out: OutputStream) : OutputStream() {
    private val tuple = ByteArray(4)
    private var n = 0
    private val line = ByteArray(8192)
    private var len = 0
    private var col = 0

    private fun put(c: Int) {
        if (len == line.size) { out.write(line, 0, len); len = 0 }
        line[len++] = c.toByte()
        if (++col == 72) {
            if (len == line.size) { out.write(line, 0, len); len = 0 }
            line[len++] = '\n'.code.toByte(); col = 0
        }
    }

    private fun group(count: Int) {
        var v = 0L
        for (i in 0 until 4) v = (v shl 8) or (if (i < count) (tuple[i].toLong() and 0xFF) else 0L)
        if (count == 4 && v == 0L) { put('z'.code); return }
        val c = IntArray(5)
        var x = v
        for (i in 4 downTo 0) { c[i] = (x % 85).toInt() + '!'.code; x /= 85 }
        for (i in 0..count) put(c[i])
    }

    override fun write(b: Int) {
        tuple[n++] = b.toByte()
        if (n == 4) { group(4); n = 0 }
    }

    override fun write(b: ByteArray, off: Int, length: Int) {
        for (i in off until off + length) {
            tuple[n++] = b[i]
            if (n == 4) { group(4); n = 0 }
        }
    }

    /** Writes the partial group and the end-of-data marker; the underlying stream stays open. */
    fun finish() {
        if (n > 0) { group(n); n = 0 }
        put('~'.code); put('>'.code)
        if (len == line.size) { out.write(line, 0, len); len = 0 }
        line[len++] = '\n'.code.toByte()
        out.write(line, 0, len); len = 0
    }

    override fun flush() { /* data is only complete after finish() */ }
}

/** PostScript RunLengthDecode encoder: 0..127 = copy n+1 literal bytes, 129..255 = repeat the next byte 257-n times, 128 = end. */
internal class RunLengthStream(private val out: OutputStream) : OutputStream() {
    private val buf = ByteArray(1 + 128)

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, length: Int) {
        val end = off + length
        var i = off
        while (i < end) {
            var run = 1
            while (i + run < end && run < 128 && b[i + run] == b[i]) run++
            if (run >= 2) {
                out.write(257 - run); out.write(b[i].toInt() and 0xFF)
                i += run
            } else {
                // literal: up to 128 bytes, stopping where a run of three or more starts
                var l = 1
                while (i + l < end && l < 128) {
                    if (i + l + 2 < end && b[i + l] == b[i + l + 1] && b[i + l] == b[i + l + 2]) break
                    l++
                }
                out.write(l - 1); out.write(b, i, l)
                i += l
            }
        }
    }

    fun finish() { out.write(128) }
}

/** Receives the rendered rows of a sheet (BGR) and feeds them to the [PostScriptWriter] as RGB or gray. */
class PsRowSink(private val writer: PostScriptWriter, private val widthPx: Int, private val gray: Boolean) : RasterSink {
    private val comps = if (gray) 1 else 3
    private val row = ByteArray(widthPx * comps)
    private val white = ByteArray(widthPx * comps) { 0xFF.toByte() }
    var rows = 0; private set

    override fun writeRow(bgr: ByteArray) {
        if (gray) {
            for (x in 0 until widthPx) row[x] = bgr[x * 3]
        } else {
            var s = 0
            for (x in 0 until widthPx) { val o = x * 3; row[o] = bgr[s + 2]; row[o + 1] = bgr[s + 1]; row[o + 2] = bgr[s]; s += 3 }
        }
        writer.writeRow(row)
        rows++
    }

    override fun skipRows(n: Int) { repeat(n) { writer.writeRow(white); rows++ } }

    fun padTo(total: Int) { if (rows < total) skipRows(total - rows) }
}
