package com.mmetem55.prytinq.print

import com.mmetem55.prytinq.print.render.PageSource
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import java.io.File
import java.util.UUID

/** One signature placed on one page of an imported document. */
data class SignaturePlacement(
    val id: String,
    val docId: String,
    /** Page index inside the document (0-based). */
    val page: Int,
    val signatureId: String,
    /** Left / top edge, 0..1 of the page width / height. */
    val x: Float,
    val y: Float,
    /** Width, 0..1 of the page width. The height follows the signature's own aspect ratio. */
    val w: Float,
)

/** A signature the user drew once and saved on this phone (a trimmed PNG with a transparent background). */
data class SavedSignature(val id: String, val width: Int, val height: Int) {
    /** Height / width. */
    val aspect: Float get() = height.toFloat() / width.toFloat()
}

/** Saves drawn signatures as small PNGs in the app's private storage so they can be reused. Blocking; call off the main thread. */
class SignatureStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "signatures").apply { mkdirs() }

    private fun fileFor(id: String): File? = if (ID_RE.matches(id)) File(dir, "$id.png") else null

    /** Newest first. */
    fun list(): List<SavedSignature> =
        (dir.listFiles { f -> f.isFile && f.name.endsWith(".png") } ?: emptyArray())
            .sortedByDescending { it.lastModified() }
            .mapNotNull { f ->
                val id = f.name.removeSuffix(".png")
                if (!ID_RE.matches(id)) return@mapNotNull null
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                if (o.outWidth > 0 && o.outHeight > 0) SavedSignature(id, o.outWidth, o.outHeight) else null
            }

    /** Trims [src] to its ink and stores it; returns the new id, or null when nothing was drawn. */
    fun save(src: Bitmap): String? {
        val trimmed = trimToInk(src) ?: return null
        val id = UUID.randomUUID().toString()
        val f = fileFor(id) ?: return null
        val ok = runCatching { f.outputStream().use { trimmed.compress(Bitmap.CompressFormat.PNG, 100, it) } }.getOrDefault(false)
        if (trimmed !== src) trimmed.recycle()
        if (!ok) { f.delete(); return null }
        // Keep the folder small: the oldest signatures go first.
        (dir.listFiles { x -> x.isFile && x.name.endsWith(".png") } ?: emptyArray())
            .sortedByDescending { it.lastModified() }
            .drop(MAX_SAVED)
            .forEach { it.delete() }
        return id
    }

    fun load(id: String): Bitmap? {
        val f = fileFor(id) ?: return null
        if (!f.isFile) return null
        return runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull()
    }

    fun delete(id: String) {
        fileFor(id)?.delete()
    }

    /**
     * Draws the [placements] that belong to [docId] on top of [inner]'s pages. Returns [inner] itself when there is nothing to draw (or the signature files
     * are gone), so documents without signatures take the old path.
     */
    fun wrap(inner: PageSource, docId: String, placements: List<SignaturePlacement>): PageSource {
        val mine = placements.filter { it.docId == docId && it.page in 0 until inner.pageCount }
        if (mine.isEmpty()) return inner
        val loaded = HashMap<String, Bitmap?>()
        val pairs = mine.mapNotNull { p ->
            val bmp = loaded.getOrPut(p.signatureId) { load(p.signatureId) } ?: return@mapNotNull null
            p to bmp
        }
        if (pairs.isEmpty()) return inner
        return OverlayPageSource(inner, pairs)
    }

    companion object {
        const val MAX_SAVED = 12
        const val MAX_WIDTH_PX = 1200
        private val ID_RE = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        /** Crops a transparent-background drawing to the box around its ink (plus a small margin); null when it is blank. */
        fun trimToInk(src: Bitmap): Bitmap? {
            val w = src.width
            val h = src.height
            if (w <= 0 || h <= 0) return null
            val px = IntArray(w * h)
            src.getPixels(px, 0, w, 0, 0, w, h)
            var minX = w; var minY = h; var maxX = -1; var maxY = -1
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    if ((px[row + x] ushr 24) > 8) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < 0) return null
            val pad = maxOf(4, (maxOf(maxX - minX, maxY - minY) * 0.02f).toInt())
            val l = (minX - pad).coerceAtLeast(0)
            val t = (minY - pad).coerceAtLeast(0)
            val r = (maxX + pad + 1).coerceAtMost(w)
            val b = (maxY + pad + 1).coerceAtMost(h)
            var out = Bitmap.createBitmap(src, l, t, r - l, b - t)
            if (out.width > MAX_WIDTH_PX) {
                val scaled = Bitmap.createScaledBitmap(out, MAX_WIDTH_PX, (out.height * MAX_WIDTH_PX.toFloat() / out.width).toInt().coerceAtLeast(1), true)
                if (out !== src) out.recycle()
                out = scaled
            }
            return out
        }
    }
}

/**
 * Draws signatures over the pages of [inner]. It uses the very same page-point → pixel matrix the job renderer hands to the page, so the signature
 * scales, rotates and tiles (n-up) together with the page content.
 */
class OverlayPageSource(
    private val inner: PageSource,
    overlays: List<Pair<SignaturePlacement, Bitmap>>,
) : PageSource {

    private class Placed(val bmp: Bitmap, val x: Float, val y: Float, val w: Float)

    private val byPage: Map<Int, List<Placed>> =
        overlays.groupBy({ it.first.page }, { Placed(it.second, it.first.x, it.first.y, it.first.w) })
    private val owned: Set<Bitmap> = overlays.map { it.second }.toSet()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    override val pageCount: Int get() = inner.pageCount
    override fun sizePt(index: Int) = inner.sizePt(index)

    override fun render(index: Int, bitmap: Bitmap, matrix: Matrix) {
        inner.render(index, bitmap, matrix)
        val list = byPage[index] ?: return
        val (pw, ph) = inner.sizePt(index)
        val canvas = Canvas(bitmap)
        for (p in list) {
            if (p.bmp.isRecycled) continue
            val wPt = p.w * pw
            val hPt = wPt * p.bmp.height / p.bmp.width
            val m = Matrix()
            m.setScale(wPt / p.bmp.width, hPt / p.bmp.height)
            m.postTranslate(p.x * pw, p.y * ph)
            m.postConcat(matrix)
            canvas.drawBitmap(p.bmp, m, paint)
        }
    }

    override fun close() {
        runCatching { inner.close() }
        owned.forEach { if (!it.isRecycled) it.recycle() }
    }
}
