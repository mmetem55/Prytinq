package com.mmetem55.prytinq.print.render

import com.mmetem55.prytinq.print.ColorMode
import com.mmetem55.prytinq.print.DuplexMode
import com.mmetem55.prytinq.print.PrintSettings
import com.mmetem55.prytinq.driver.hp.CupsPageSink
import com.mmetem55.prytinq.driver.hp.CupsRowEncoder
import com.mmetem55.prytinq.driver.hp.HpFilterJob
import com.mmetem55.prytinq.driver.hp.PostScriptWriter
import com.mmetem55.prytinq.driver.hp.PsJobSpec
import com.mmetem55.prytinq.driver.hp.PsPage
import com.mmetem55.prytinq.driver.hp.PsRowSink
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import com.mmetem55.prytinq.driver.hp.HpcupsNative
import com.mmetem55.prytinq.driver.common.CupsHeaders
import com.mmetem55.prytinq.driver.common.HpDriverData
import com.mmetem55.prytinq.printer.PrinterProfile
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

class JobCancelledException : RuntimeException("cancelled")

/** Renders a [PageSource] into a printer-ready PCL3GUI2 byte stream. */
class JobRenderer(
    private val source: PageSource,
    settings: PrintSettings,
    private val profile: PrinterProfile,
) {
    val settings: PrintSettings = settings.normalized(profile)
    /** Hardware margins of the job: none when printing borderless, else the paper's. */
    private val jobMargins: FloatArray = if (this.settings.borderless) floatArrayOf(0f, 0f, 0f, 0f) else profile.marginsFor(this.settings.paper)
    private val planner = SheetPlanner(this.settings, jobMargins) { source.sizePt(it) }
    val sheets: List<Sheet> = planner.plan(source.pageCount)

    val sheetCount: Int get() = sheets.size

    /** Renders the whole job to [out] as printer-ready bytes; returns the number of sheets. */
    fun renderToFile(
        out: File,
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): Int {
        // HP PostScript-only models (hpps) take PostScript, not the hpcups raster languages.
        if (profile.ps != null) return renderToPostScript(out, cancelled, progress)
        check(HpcupsNative.isAvailable) { "Native raster engine (libhpcups_bridge) is not available on this device (needs arm64-v8a)." }
        require(sheets.isNotEmpty()) { "No pages selected" }
        val hp = profile.hp
        if (hp == null || hp.language !in HpDriverData.SUPPORTED) throw java.io.IOException("hp_driver_unsupported")
        val q = settings.mode(profile)
        val selection = HashMap<String, String>()
        selection["PageSize"] = profile.sizeFor(settings.paper)?.id ?: settings.paper.id
        selection["MediaType"] = profile.media(settings.mediaId).id
        selection["OutputMode"] = q.id
        profile.colorChoiceFor(settings.color)?.let { selection["ColorModel"] = it }
        val header = CupsHeaders.build(hp.cups, selection)
        if (!USE_KRGB) header.rgbInsteadOfRgbw()
        val encoder = CupsRowEncoder(header.colorSpace, header.bitsPerColor, header.cupsWidth, header.bytesPerLine)
        val dir = out.parentFile ?: File(".")

        var finished = false
        FileOutputStream(out).buffered(256 * 1024).use { os ->
            val job = HpFilterJob(os, hp.ppdText(), "", dir)
            try {
                progress(0, sheets.size)
                sheets.forEachIndexed { sheetIdx, sheet ->
                    if (cancelled()) throw JobCancelledException()
                    job.startPage(header)
                    val sink = CupsPageSink(job, encoder, header.cupsHeight)
                    rasterizeSheet(sheet, header.cupsWidth, header.cupsHeight, header.hres / 72f, header.vres / 72f, sink, cancelled) { job.drain() }
                    sink.finishPage()
                    progress(sheetIdx + 1, sheets.size)
                }
                finished = true
                if (!job.finish()) throw java.io.IOException("hp_filter_failed")
            } finally {
                if (!finished) job.abort()
            }
        }
        return sheets.size
    }

    /**
     * Renders the whole job as PWG raster (for IPP printers: Wi-Fi or IPP-over-USB) to [out]. The raster covers the full sheet; the printable area is placed
     * inside it, the rest stays white.
     */
    fun renderToPwg(
        out: File,
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): Int {
        require(sheets.isNotEmpty()) { "No pages selected" }
        val q = settings.mode(profile)
        val margins = profile.marginsFor(settings.paper)
        val fullW = (planner.paperW * q.hres / 72f).roundToInt()
        val fullH = (planner.paperH * q.vres / 72f).roundToInt()
        val offX = (margins[0] * q.hres / 72f).roundToInt().coerceAtLeast(0)
        val offY = (margins[3] * q.vres / 72f).roundToInt().coerceAtLeast(0)
        val imgW = minOf((planner.imagingWidth * q.hres / 72f).roundToInt(), fullW - offX)
        val imgH = minOf((planner.imagingHeight * q.vres / 72f).roundToInt(), fullH - offY)
        val quality = when (q.id) { "FastDraft", "Draft" -> 3; "Best", "Photo" -> 5; else -> 4 }
        FileOutputStream(out).buffered(256 * 1024).use { os ->
            val writer = com.mmetem55.prytinq.driver.ipp.PwgRasterWriter(os)
            progress(0, sheets.size)
            sheets.forEachIndexed { i, sheet ->
                if (cancelled()) throw JobCancelledException()
                writer.startPage(fullW, fullH, q.hres, q.vres, planner.paperW.roundToInt(), planner.paperH.roundToInt(), gray = false, quality = quality, totalPages = sheets.size)
                writer.writeWhite(offY)
                rasterizeSheet(sheet, imgW, imgH, q.hres / 72f, q.vres / 72f, PwgSink(writer, fullW, offX, imgW), cancelled) {}
                writer.endPage()
                progress(i + 1, sheets.size)
            }
        }
        return sheets.size
    }

    /**
     * Renders the whole job as an Epson ESC/P-R stream (Epson's open-source driver, through JNI) to [out]. Like the PWG path the raster covers the full sheet
     * at the model's dpi, with the printable area placed inside it.
     */
    fun renderToEscpr(
        out: File,
        model: com.mmetem55.prytinq.driver.epson.EscprModel,
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): Int {
        require(sheets.isNotEmpty()) { "No pages selected" }
        val q = settings.mode(profile)
        val size = model.sizeFor(settings.paper.widthPt, settings.paper.heightPt) ?: throw java.io.IOException("paper_not_supported")
        val margins = jobMargins
        val fullW = (planner.paperW * q.hres / 72f).roundToInt()
        val fullH = (planner.paperH * q.vres / 72f).roundToInt()
        val offX = (margins[0] * q.hres / 72f).roundToInt().coerceAtLeast(0)
        val offY = (margins[3] * q.vres / 72f).roundToInt().coerceAtLeast(0)
        val imgW = minOf((planner.imagingWidth * q.hres / 72f).roundToInt(), fullW - offX)
        val imgH = minOf((planner.imagingHeight * q.vres / 72f).roundToInt(), fullH - offY)
        val color = settings.color == ColorMode.COLOR && model.color
        // Borderless uses the PPD's "T" twin of the size; the raster stays the full sheet (margins are 0 then).
        val pageKey = if (settings.borderless && model.borderlessSize(size.key) != null) "T" + size.key else size.key
        val duplexName = when (settings.duplex) { DuplexMode.NONE -> "None"; DuplexMode.LONG_EDGE -> "DuplexNoTumble"; DuplexMode.SHORT_EDGE -> "DuplexTumble" }
        val mediaKey = com.mmetem55.prytinq.driver.epson.EscprProfiles.mediaKey(model, settings.mediaId, q.id)
        FileOutputStream(out).buffered(256 * 1024).use { os ->
            val sink = object : com.mmetem55.prytinq.driver.epson.EscprSink {
                override fun write(data: ByteArray, len: Int): Boolean { os.write(data, 0, len); return true }
            }
            val h = com.mmetem55.prytinq.driver.epson.EscprNative.open(
                model.ppdName, fullW, fullH, q.hres, color, pageKey, mediaKey, duplexName, "Unknown", 0, 0, 0, false, sink,
            )
            check(h != 0L) { "ESC/P-R driver rejected the job parameters" }
            try {
                progress(0, sheets.size)
                sheets.forEachIndexed { i, sheet ->
                    if (cancelled()) throw JobCancelledException()
                    check(com.mmetem55.prytinq.driver.epson.EscprNative.startPageN(h, minOf(sheets.lastIndex - i, 2)) == 0) { "ESC/P-R StartPage failed" }
                    // Long-edge duplex: the original Epson filter turns every back side by 180 degrees. The sheet is drawn upside down here instead (its margins swap sides),
                    // so no page buffer is needed.
                    val turn = settings.duplex == DuplexMode.LONG_EDGE && i % 2 == 1
                    val rows = EscprRowSink(h, fullW, if (turn) fullW - imgW - offX else offX, imgW, color)
                    rows.skipRows(if (turn) fullH - imgH - offY else offY)
                    rasterizeSheet(sheet, imgW, imgH, q.hres / 72f, q.vres / 72f, rows, cancelled, rotate180 = turn) {}
                    rows.padTo(fullH)
                    check(com.mmetem55.prytinq.driver.epson.EscprNative.endPage(h, i == sheets.lastIndex) == 0) { "ESC/P-R EndPage failed" }
                    progress(i + 1, sheets.size)
                }
                check(com.mmetem55.prytinq.driver.epson.EscprNative.endJob(h) == 0) { "ESC/P-R EndJob failed" }
            } finally {
                com.mmetem55.prytinq.driver.epson.EscprNative.close(h)
            }
        }
        return sheets.size
    }

    /** Renders the job as ESC/POS raster for a generic Bluetooth receipt printer (203 dpi, 1 bit). */
    fun renderToEscpos(out: File, cancelled: () -> Boolean = { false }, progress: (Int, Int) -> Unit = { _, _ -> }): Int {
        require(sheets.isNotEmpty()) { "No pages selected" }
        val q = settings.mode(profile)
        val widthPx = ((planner.imagingWidth * q.hres / 72f).roundToInt() + 7) / 8 * 8
        val heightPx = (planner.imagingHeight * q.vres / 72f).roundToInt()
        FileOutputStream(out).buffered(64 * 1024).use { os ->
            os.write(byteArrayOf(0x1B, 0x40)) // ESC @: initialise
            progress(0, sheets.size)
            sheets.forEachIndexed { i, sheet ->
                if (cancelled()) throw JobCancelledException()
                val sink = EscposSink(os, widthPx)
                rasterizeSheet(sheet, widthPx, heightPx, q.hres / 72f, q.vres / 72f, sink, cancelled) {}
                sink.endPage(i == sheets.lastIndex)
                progress(i + 1, sheets.size)
            }
        }
        return sheets.size
    }

    /**
     * Renders the whole job as PostScript for an HP PostScript printer (HPLIP's hpps models): every sheet is one page of the document with a single image of
     * the imaging area at [PrintMode.hres] dpi, wrapped as the model's PPD asks ([PostScriptWriter]).
     */
    fun renderToPostScript(
        out: File,
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): Int {
        require(sheets.isNotEmpty()) { "No pages selected" }
        val ps = profile.ps ?: throw java.io.IOException("hp_driver_unsupported")
        val q = settings.mode(profile)
        val dpi = q.hres
        val size = profile.sizeFor(settings.paper)
        val pageW = size?.widthPt ?: planner.paperW
        val pageH = size?.heightPt ?: planner.paperH
        val imgW = (planner.imagingWidth * dpi / 72f).roundToInt().coerceAtLeast(1)
        val imgH = (planner.imagingHeight * dpi / 72f).roundToInt().coerceAtLeast(1)
        val gray = settings.color != ColorMode.COLOR || !ps.color
        val duplex = when (settings.duplex) { DuplexMode.NONE -> 0; DuplexMode.LONG_EDGE -> 1; DuplexMode.SHORT_EDGE -> 2 }
        val hwRes = if (q.id == "Best") ps.bestResolution else 0
        val spec = PsJobSpec(ps.level, ps.mode, ps.pjl, ps.jclBegin, ps.jclInterpreter, ps.jclEnd, sheets.size)
        FileOutputStream(out).buffered(256 * 1024).use { os ->
            val writer = PostScriptWriter(os, spec)
            writer.begin()
            progress(0, sheets.size)
            sheets.forEachIndexed { i, sheet ->
                if (cancelled()) throw JobCancelledException()
                writer.startPage(PsPage(
                    pageW, pageH, planner.imagingLeft, pageH - planner.imagingTop - planner.imagingHeight,
                    planner.imagingWidth, planner.imagingHeight, imgW, imgH, gray, duplex, hwRes,
                ))
                val sink = PsRowSink(writer, imgW, gray)
                rasterizeSheet(sheet, imgW, imgH, dpi / 72f, dpi / 72f, sink, cancelled) {}
                sink.padTo(imgH)
                writer.endPage()
                progress(i + 1, sheets.size)
            }
            writer.finish()
        }
        return sheets.size
    }

    /**
     * Renders the whole job through Gutenprint (any of its families: Canon, Epson, PCL/HP, Lexmark, dye-sub ...) into the printer's own byte stream in
     * [out].
     */
    fun renderToGutenprint(
        out: File,
        model: com.mmetem55.prytinq.driver.gutenprint.GpModel,
        ppdPath: String,
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): Int {
        require(sheets.isNotEmpty()) { "No pages selected" }
        val q = settings.mode(profile)
        val size = model.sizeFor(settings.paper.widthPt, settings.paper.heightPt) ?: throw java.io.IOException("paper_not_supported")
        val dpi = q.hres
        val margins = jobMargins
        val fullW = (planner.paperW * dpi / 72f).roundToInt()
        val fullH = (planner.paperH * dpi / 72f).roundToInt()
        val offX = (margins[0] * dpi / 72f).roundToInt().coerceAtLeast(0)
        val offY = (margins[3] * dpi / 72f).roundToInt().coerceAtLeast(0)
        val imgW = minOf((planner.imagingWidth * dpi / 72f).roundToInt(), fullW - offX)
        val imgH = minOf((planner.imagingHeight * dpi / 72f).roundToInt(), fullH - offY)
        val color = settings.color == ColorMode.COLOR && model.color
        val media = model.media.firstOrNull { it.name == settings.mediaId }?.name ?: model.defaultMedia
        // "Draft (fastest)": an explicit coarse resolution with manual quality control, so the quality preset does not override it
        val draftRes = if (q.id == com.mmetem55.prytinq.driver.gutenprint.GutenprintProfiles.DRAFT_ID) model.draftResolutionIndex else null
        val resolutionIdx = draftRes ?: -1
        val qualityIdx = if (draftRes != null) model.manualQualityIndex else model.qualityIndex(q.id)
        // The Gutenprint engines do the duplex work themselves (back-side order and flip); the filter just needs the keyword.
        val duplexCode = when (settings.duplex) { DuplexMode.NONE -> 0; DuplexMode.LONG_EDGE -> 1; DuplexMode.SHORT_EDGE -> 2 }
        val options = "PageSize=" + size.name + if (settings.borderless && model.borderless) " StpFullBleed=True" else ""
        FileOutputStream(out).buffered(256 * 1024).use { os ->
            val sink = com.mmetem55.prytinq.driver.gutenprint.GutenprintSink { data, len -> os.write(data, 0, len); true }
            val h = com.mmetem55.prytinq.driver.gutenprint.GutenprintNative.open(
                model.driver, size.name, size.w.roundToInt(), size.h.roundToInt(), fullW, fullH, dpi, color, resolutionIdx, qualityIdx,
                media, model.defaultSlot, duplexCode, options, ppdPath, sink,
            )
            check(h != 0L) { "gutenprint_open_failed:" + com.mmetem55.prytinq.driver.gutenprint.GutenprintNative.lastError() }
            var rc = -1
            try {
                progress(0, sheets.size)
                sheets.forEachIndexed { i, sheet ->
                    if (cancelled()) { com.mmetem55.prytinq.driver.gutenprint.GutenprintNative.cancel(h); throw JobCancelledException() }
                    check(com.mmetem55.prytinq.driver.gutenprint.GutenprintNative.startPage(h) == 0) { "gutenprint_start_page_failed" }
                    val rows = com.mmetem55.prytinq.driver.gutenprint.GutenprintRowSink(h, fullW, offX, imgW, color)
                    rows.skipRows(offY)
                    rasterizeSheet(sheet, imgW, imgH, dpi / 72f, dpi / 72f, rows, cancelled) {}
                    rows.padTo(fullH)
                    progress(i + 1, sheets.size)
                }
                rc = com.mmetem55.prytinq.driver.gutenprint.GutenprintNative.finish(h)
            } finally {
                com.mmetem55.prytinq.driver.gutenprint.GutenprintNative.close(h)
            }
            check(rc == 0) { "gutenprint_failed:$rc" }
        }
        return sheets.size
    }

    private fun rasterizeSheet(
        sheet: Sheet, widthPx: Int, heightPx: Int, sx: Float, sy: Float, sink: RasterSink, cancelled: () -> Boolean,
        /** Emit the sheet turned by 180 degrees (rows bottom-to-top, each row right-to-left), band by band. */
        rotate180: Boolean = false,
        afterBand: () -> Unit,
    ) {
        val bandRows = (BAND_PIXELS / widthPx).coerceIn(32, 1024)
        val bgr = ByteArray(widthPx * 3)
        val lut = tonalLut()
        val mirror = settings.mirror != rotate180   // a 180-degree turn also reverses every row
        var band: Bitmap? = null
        val pixels = IntArray(widthPx * bandRows)
        try {
            var y0 = 0
            while (y0 < heightPx) {
                if (cancelled()) throw JobCancelledException()
                val rows = minOf(bandRows, heightPx - y0)
                if (band == null || band.height != rows) {
                    band?.recycle()
                    band = Bitmap.createBitmap(widthPx, rows, Bitmap.Config.ARGB_8888)
                }
                drawBand(sheet, band, if (rotate180) heightPx - y0 - rows else y0, sx, sy)
                band.getPixels(pixels, 0, widthPx, 0, 0, widthPx, rows)
                val gray = settings.color != ColorMode.COLOR
                for (ri in 0 until rows) {
                    val r = if (rotate180) rows - 1 - ri else ri
                    val base = r * widthPx
                    // Blank (pure white) rows are skipped instead of compressed and sent, like HPLIP does: far less data and a much faster job for ordinary text
                    // pages.
                    var blank = true
                    for (x in 0 until widthPx) {
                        if (pixels[base + x] != WHITE_ARGB) { blank = false; break }
                    }
                    if (blank && lut[255] == 255) { sink.skipRows(1); continue }
                    var o = 0
                    for (xi in 0 until widthPx) {
                        val x = if (mirror) widthPx - 1 - xi else xi
                        val p = pixels[base + x]
                        var rr = lut[(p shr 16) and 0xFF]
                        var gg = lut[(p shr 8) and 0xFF]
                        var bb = lut[p and 0xFF]
                        if (gray) {
                            val l = (rr * 77 + gg * 151 + bb * 28) shr 8
                            rr = l; gg = l; bb = l
                        }
                        bgr[o++] = bb.toByte()
                        bgr[o++] = gg.toByte()
                        bgr[o++] = rr.toByte()
                    }
                    sink.writeRow(bgr)
                }
                y0 += rows
                afterBand()
            }
        } finally {
            band?.recycle()
        }
    }

    /** Draws rows [y0, y0+bitmap.height) of the imaging area of [sheet] into [bitmap]. */
    private fun drawBand(sheet: Sheet, bitmap: Bitmap, y0: Int, sx: Float, sy: Float) {
        bitmap.eraseColor(Color.WHITE)
        for (placement in sheet.placements) {
            val m = Matrix(placement.toSheet)
            m.postTranslate(-planner.imagingLeft, -planner.imagingTop)
            m.postScale(sx, sy)
            m.postTranslate(0f, -y0.toFloat())
            source.render(placement.pageIndex, bitmap, m)
        }
    }

    /**
     * Preview of one physical sheet, [targetWidthPx] wide: white paper, the non-printable border shaded, content as it will be printed (including grayscale
     * conversion).
     */
    fun renderPreview(sheetIndex: Int, targetWidthPx: Int): Bitmap {
        val sheet = sheets[sheetIndex]
        val scale = targetWidthPx / planner.paperW
        val full = Bitmap.createBitmap(targetWidthPx, (planner.paperH * scale).roundToInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(full)
        canvas.drawColor(Color.rgb(236, 236, 236))
        val iw = (planner.imagingWidth * scale).roundToInt().coerceAtLeast(1)
        val ih = (planner.imagingHeight * scale).roundToInt().coerceAtLeast(1)
        val inner = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888)
        drawBand(sheet, inner, 0, scale, scale)
        if (settings.color != ColorMode.COLOR || settings.contrast != 0 || settings.brightness != 0) toGray(inner)
        canvas.save()
        if (settings.mirror) canvas.scale(-1f, 1f, (planner.imagingLeft + planner.imagingWidth / 2f) * scale, 0f)
        canvas.drawBitmap(inner, planner.imagingLeft * scale, planner.imagingTop * scale, null)
        canvas.restore()
        inner.recycle()
        val edge = Paint().apply { color = Color.argb(70, 0, 0, 0); style = Paint.Style.STROKE; strokeWidth = 1f }
        canvas.drawRect(RectF(0.5f, 0.5f, full.width - 0.5f, full.height - 0.5f), edge)
        return full
    }

    /**
     * The printable area of one sheet as it will be printed (grayscale and tone applied), for the ink estimate; [targetWidthPx] is the width of the whole
     * paper.
     */
    fun renderInkSample(sheetIndex: Int, targetWidthPx: Int): Bitmap {
        val sheet = sheets[sheetIndex]
        val scale = targetWidthPx / planner.paperW
        val iw = (planner.imagingWidth * scale).roundToInt().coerceAtLeast(1)
        val ih = (planner.imagingHeight * scale).roundToInt().coerceAtLeast(1)
        val inner = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888)
        drawBand(sheet, inner, 0, scale, scale)
        if (settings.color != ColorMode.COLOR || settings.contrast != 0 || settings.brightness != 0) toGray(inner)
        return inner
    }

    /** Brightness/contrast curve shared by print and preview (index = input channel value). */
    private fun tonalLut(): IntArray {
        val c = 1f + settings.contrast / 50f            // 0.0 .. 2.0
        val b = settings.brightness * 255f / 100f        // -127 .. +127
        return IntArray(256) { v -> (((v - 128f) * c + 128f + b).roundToInt()).coerceIn(0, 255) }
    }

    private fun toGray(bmp: Bitmap) {
        val m = android.graphics.ColorMatrix()
        if (settings.color != ColorMode.COLOR) m.setSaturation(0f)
        val c = 1f + settings.contrast / 50f
        val t = 128f * (1f - c) + settings.brightness * 255f / 100f
        m.postConcat(android.graphics.ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, t,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t,
            0f, 0f, 0f, 1f, 0f,
        )))
        val p = Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(m) }
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
        Canvas(bmp).drawBitmap(copy, 0f, 0f, p)
        copy.recycle()
    }

    private companion object {
        /** true = follow the PPD's RGBW (separate black plane) on printers that ask for it; false = the RGB-only pipeline verified on hardware. */
        const val USE_KRGB = false
        /** Band size target in pixels (≈16 MB of ARGB per band). */
        const val BAND_PIXELS = 4_000_000
        private const val WHITE_ARGB = -1 // 0xFFFFFFFF
    }
}
