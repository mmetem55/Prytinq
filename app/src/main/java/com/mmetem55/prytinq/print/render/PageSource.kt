package com.mmetem55.prytinq.print.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File

/** One logical page of a document, renderable at any scale into a bitmap band. */
interface PageSource : Closeable {
    val pageCount: Int

    /** Natural size of page [index] in PostScript points (1/72 in). */
    fun sizePt(index: Int): Pair<Float, Float>

    /**
     * Draws page [index] into [bitmap] (already filled white). [matrix] maps page points (origin top-left) to bitmap pixels; it may contain scale, rotation
     * and translation.
     */
    fun render(index: Int, bitmap: Bitmap, matrix: Matrix)
}

/** A PDF file, rendered through the platform [PdfRenderer] (PDFium). */
class PdfPageSource(file: File) : PageSource {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer
    private val sizes: List<Pair<Float, Float>>

    init {
        try {
            renderer = PdfRenderer(fd)
            sizes = (0 until renderer.pageCount).map { i ->
                renderer.openPage(i).use { it.width.toFloat() to it.height.toFloat() }
            }
        } catch (t: Throwable) {
            runCatching { fd.close() }   // corrupt / encrypted PDF: do not leak the descriptor
            throw t
        }
    }

    override val pageCount: Int get() = sizes.size
    override fun sizePt(index: Int) = sizes[index]

    @Synchronized
    override fun render(index: Int, bitmap: Bitmap, matrix: Matrix) {
        renderer.openPage(index).use { page ->
            page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
        }
    }

    @Synchronized
    override fun close() {
        runCatching { renderer.close() }
        runCatching { fd.close() }
    }
}

/** A single raster image (JPEG/PNG/WebP/HEIC/GIF/BMP), EXIF-rotated, one page. */
class ImagePageSource(private val file: File) : PageSource {

    private val bitmap: Bitmap = decode(file)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    override val pageCount = 1

    override fun sizePt(index: Int): Pair<Float, Float> =
        bitmap.width * 72f / ASSUMED_DPI to bitmap.height * 72f / ASSUMED_DPI

    @Synchronized
    override fun render(index: Int, bitmap: Bitmap, matrix: Matrix) {
        if (this.bitmap.isRecycled) return
        val m = Matrix().apply { setScale(72f / ASSUMED_DPI.toFloat(), 72f / ASSUMED_DPI.toFloat()) }
        // image px -> page pt -> destination px
        val full = Matrix(m).apply { postConcat(matrix) }
        Canvas(bitmap).drawBitmap(this.bitmap, full, paint)
    }

    @Synchronized
    override fun close() {
        if (!bitmap.isRecycled) bitmap.recycle()
    }

    companion object {
        /** Images carry no reliable physical size; treat 1 px as 1/200 in for "actual size". */
        const val ASSUMED_DPI = 200
        private const val MAX_PIXELS = 24_000_000L

        fun decode(file: File): Bitmap {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unreadable image: ${file.name}" }
            var sample = 1
            while ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > MAX_PIXELS) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = BitmapFactory.decodeFile(file.path, opts) ?: error("Cannot decode image: ${file.name}")
            val orientation = runCatching {
                ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val m = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
                else -> return raw
            }
            val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            if (rotated !== raw) raw.recycle()
            return rotated
        }
    }
}

/** Concatenates several sources into one flat page list (multi-file jobs). */
class CompositePageSource(private val parts: List<PageSource>) : PageSource {
    private val starts = IntArray(parts.size).also { a ->
        var acc = 0
        parts.forEachIndexed { i, p -> a[i] = acc; acc += p.pageCount }
    }
    override val pageCount = parts.sumOf { it.pageCount }

    private fun locate(index: Int): Pair<PageSource, Int> {
        var i = parts.size - 1
        while (starts[i] > index) i--
        return parts[i] to (index - starts[i])
    }

    override fun sizePt(index: Int): Pair<Float, Float> = locate(index).let { (p, i) -> p.sizePt(i) }
    override fun render(index: Int, bitmap: Bitmap, matrix: Matrix) = locate(index).let { (p, i) -> p.render(i, bitmap, matrix) }
    override fun close() = parts.forEach { runCatching { it.close() } }
}
