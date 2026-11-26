package com.mmetem55.prytinq.create

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.DashPathEffect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import java.io.File

/** Decoded, EXIF-rotated, size-limited copies of the photos the user picked (index = position in the list). */
class CreatorPhotos(private val context: Context, private val maxSide: Int) {
    private val cache = HashMap<Uri, Bitmap?>()

    @Synchronized
    fun get(uri: Uri): Bitmap? = cache.getOrPut(uri) { runCatching { decode(uri) }.getOrNull() }

    private fun decode(uri: Uri): Bitmap? {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val orientation = runCatching {
            cr.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
    }
}

object CreatorPdf {

    /** Draws [page] on [canvas]; [scale] converts points to canvas pixels. [photos] maps a photo index to its bitmap. */
    fun draw(canvas: Canvas, page: PageSpec, scale: Float, photos: (Int) -> Bitmap?) {
        val fill = Paint().apply { style = Paint.Style.FILL; isAntiAlias = false }
        val stroke = Paint().apply { style = Paint.Style.STROKE; isAntiAlias = true }
        val text = Paint(Paint.ANTI_ALIAS_FLAG)
        val img = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        for (p in page.prims) when (p) {
            is FillRect -> { fill.color = p.color; canvas.drawRect(p.x * scale, p.y * scale, (p.x + p.w) * scale, (p.y + p.h) * scale, fill) }
            is StrokeRect -> { stroke.color = p.color; stroke.strokeWidth = p.widthPt * scale; stroke.pathEffect = null; canvas.drawRect(p.x * scale, p.y * scale, (p.x + p.w) * scale, (p.y + p.h) * scale, stroke) }
            is LineP -> {
                stroke.color = p.color; stroke.strokeWidth = p.widthPt * scale
                stroke.pathEffect = if (p.dashed) DashPathEffect(floatArrayOf(4f * scale, 3f * scale), 0f) else null
                canvas.drawLine(p.x1 * scale, p.y1 * scale, p.x2 * scale, p.y2 * scale, stroke)
            }
            is TextP -> {
                text.color = p.color; text.textSize = p.sizePt * scale
                text.typeface = if (p.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                text.textAlign = when (p.align) { 1 -> Paint.Align.CENTER; 2 -> Paint.Align.RIGHT; else -> Paint.Align.LEFT }
                canvas.drawText(p.text, p.x * scale, p.y * scale, text)
            }
            is PhotoP -> {
                val dst = RectF(p.x * scale, p.y * scale, (p.x + p.w) * scale, (p.y + p.h) * scale)
                val bmp = photos(p.photo)
                if (bmp == null) {
                    stroke.color = LIGHT; stroke.strokeWidth = 1f; stroke.pathEffect = null
                    canvas.drawRect(dst, stroke)
                } else {
                    val s = p.crop.srcRect(bmp.width.toFloat(), bmp.height.toFloat(), p.w, p.h)
                    canvas.drawBitmap(bmp, android.graphics.Rect(s[0].toInt(), s[1].toInt(), s[2].toInt(), s[3].toInt()), dst, img)
                }
            }
        }
    }

    /** Low-resolution preview of [page] as a bitmap [widthPx] wide. */
    fun preview(page: PageSpec, widthPx: Int, photos: (Int) -> Bitmap?): Bitmap {
        val scale = widthPx / page.widthPt
        val bmp = Bitmap.createBitmap(widthPx, (page.heightPt * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        draw(c, page, scale, photos)
        return bmp
    }

    /** Writes the pages to [out] as a vector PDF (photos embedded as bitmaps). */
    fun writePdf(out: File, pages: List<PageSpec>, photos: (Int) -> Bitmap?) {
        val doc = PdfDocument()
        try {
            pages.forEachIndexed { i, p ->
                val page = doc.startPage(PdfDocument.PageInfo.Builder(p.widthPt.toInt(), p.heightPt.toInt(), i + 1).create())
                page.canvas.drawColor(Color.WHITE)
                draw(page.canvas, p, 1f, photos)
                doc.finishPage(page)
            }
            out.outputStream().use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }
}
