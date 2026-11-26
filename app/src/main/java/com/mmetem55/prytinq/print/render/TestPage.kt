package com.mmetem55.prytinq.print.render

import com.mmetem55.prytinq.print.Paper
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File

/** A diagnostic page (alignment frame, color bars, gray ramp, resolution lines, text sizes) as a PDF. */
object TestPage {

    fun create(file: File, paper: Paper, title: String) {
        val w = paper.widthPt; val h = paper.heightPt
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(w.toInt(), h.toInt(), 1).create())
            val c = page.canvas
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            c.drawColor(Color.WHITE)

            // Alignment frame hugging the nominal sheet edge + corner marks.
            p.style = Paint.Style.STROKE; p.strokeWidth = 0.5f; p.color = Color.BLACK
            c.drawRect(10f, 10f, w - 10f, h - 10f, p)
            p.strokeWidth = 1.5f
            for ((cx, cy) in listOf(30f to 30f, w - 30f to 30f, 30f to h - 60f, w - 30f to h - 60f)) {
                c.drawLine(cx - 12, cy, cx + 12, cy, p); c.drawLine(cx, cy - 12, cx, cy + 12, p)
            }

            p.style = Paint.Style.FILL
            p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 20f
            c.drawText(title, 50f, 70f, p)
            p.typeface = Typeface.DEFAULT; p.textSize = 10f
            c.drawText("${paper.label}  •  ${(w / 72f * 25.4f).toInt()} × ${(h / 72f * 25.4f).toInt()} mm", 50f, 88f, p)

            // CMYK + RGB bars.
            val bars = listOf(Color.CYAN, Color.MAGENTA, Color.YELLOW, Color.BLACK, Color.RED, Color.GREEN, Color.BLUE)
            val bw = (w - 100f) / bars.size
            bars.forEachIndexed { i, col -> p.color = col; c.drawRect(50f + i * bw, 110f, 50f + (i + 1) * bw, 170f, p) }

            // Gray ramp (16 steps) and smooth gradient.
            for (i in 0 until 16) {
                val g = (255 - i * 17); p.color = Color.rgb(g, g, g)
                c.drawRect(50f + i * (w - 100f) / 16, 185f, 50f + (i + 1) * (w - 100f) / 16, 225f, p)
            }
            p.shader = LinearGradient(50f, 0f, w - 50f, 0f, intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA), null, Shader.TileMode.CLAMP)
            c.drawRect(50f, 235f, w - 50f, 275f, p)
            p.shader = null

            // Fine line patterns for resolution / banding checks.
            p.color = Color.BLACK; p.style = Paint.Style.STROKE
            for ((row, pitch) in listOf(4f, 3f, 2f, 1.5f, 1f, 0.75f).withIndex()) {
                p.strokeWidth = pitch / 2f
                var x = 50f
                while (x < w - 50f) { c.drawLine(x, 295f + row * 22, x, 313f + row * 22, p); x += pitch }
            }

            // Text at several sizes.
            p.style = Paint.Style.FILL; p.typeface = Typeface.SERIF
            var y = 450f
            for (size in listOf(6f, 8f, 10f, 12f, 16f, 24f)) {
                p.textSize = size
                var line = "${size.toInt()} pt — The quick brown fox jumps over the lazy dog 0123456789 ğüşıöç"
                // keep every line inside the frame: drop trailing words until it fits
                while (p.measureText(line) > w - 100f && line.contains(' ')) line = line.substringBeforeLast(' ')
                c.drawText(line, 50f, y, p)
                y += size + 8f
            }
            doc.finishPage(page)
            file.outputStream().use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    /**
     * Nozzle check page used after printhead cleaning: for every ink a solid block plus fine horizontal and vertical line groups, so missing nozzles show up
     * as gaps (like HPLIP's clean_page).
     */
    fun createCleaningCheck(file: File, paper: Paper, title: String) {
        val w = paper.widthPt; val h = paper.heightPt
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(w.toInt(), h.toInt(), 1).create())
            val c = page.canvas
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            c.drawColor(Color.WHITE)
            p.color = Color.BLACK; p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 16f
            c.drawText(title, 50f, 60f, p)

            val inks = listOf("Black" to Color.BLACK, "Cyan" to Color.CYAN, "Magenta" to Color.MAGENTA, "Yellow" to Color.YELLOW)
            var y = 90f
            val blockH = ((h - y - 60f) / inks.size).coerceAtMost(150f)
            for ((name, color) in inks) {
                p.style = Paint.Style.FILL; p.color = Color.BLACK; p.typeface = Typeface.DEFAULT; p.textSize = 9f
                c.drawText(name, 50f, y + 8f, p)
                p.color = color
                c.drawRect(50f, y + 14f, 130f, y + blockH - 10f, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 0.6f
                // horizontal hairlines (every nozzle row), then vertical hairlines
                var ly = y + 14f
                while (ly < y + blockH - 10f) { c.drawLine(150f, ly, w / 2f, ly, p); ly += 2f }
                var lx = w / 2f + 20f
                while (lx < w - 50f) { c.drawLine(lx, y + 14f, lx, y + blockH - 10f, p); lx += 2.5f }
                y += blockH
            }
            doc.finishPage(page)
            file.outputStream().use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }
}
