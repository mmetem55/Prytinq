package com.mmetem55.prytinq.print

import com.mmetem55.prytinq.print.render.ImagePageSource
import com.mmetem55.prytinq.print.render.PageSource
import com.mmetem55.prytinq.print.render.PdfPageSource
import android.content.Context
import android.net.Uri
import com.mmetem55.prytinq.print.convert.DocumentConverter
import java.io.File
import java.util.UUID

/** A user-selected file, normalized to something [PageSource] can render (a PDF or a raster image). */
data class ImportedDoc(
    val id: String,
    val name: String,
    val file: File,
    val isImage: Boolean,
    val pageCount: Int,
)

object DocumentImporter {

    private fun dir(context: Context) = File(context.cacheDir, "imports").apply { mkdirs() }

    /** Blocking (IO). Copies/converts [uri]; throws with a user-presentable message on failure. */
    fun import(context: Context, uri: Uri, paper: Paper): ImportedDoc {
        val name = DocumentConverter.displayName(context, uri)
        val kind = DocumentConverter.detect(context, uri)
        val id = UUID.randomUUID().toString()
        return when (kind) {
            DocumentConverter.Kind.PDF -> {
                val f = copyToCache(context, uri, "$id.pdf")
                val pages = runCatching { PdfPageSource(f).use { it.pageCount } }
                    .getOrElse { f.delete(); throw IllegalArgumentException("Cannot open PDF: ${it.message}") }
                require(pages > 0) { "The PDF has no pages" }
                ImportedDoc(id, name, f, false, pages)
            }
            DocumentConverter.Kind.IMAGE -> {
                val f = copyToCache(context, uri, "$id.img")
                runCatching { ImagePageSource(f).close() }.onFailure { f.delete(); throw IllegalArgumentException("Cannot decode image: ${it.message}") }
                ImportedDoc(id, name, f, true, 1)
            }
            else -> {
                val out = File(dir(context), "$id.pdf")
                try {
                    DocumentConverter.convertToPdf(context, uri, kind, paper.widthPt.toInt(), paper.heightPt.toInt(), 54f, out)
                } catch (t: Throwable) {
                    out.delete(); throw t
                }
                val pages = PdfPageSource(out).use { it.pageCount }
                ImportedDoc(id, name, out, false, pages)
            }
        }
    }

    private fun copyToCache(context: Context, uri: Uri, fileName: String): File {
        val out = File(dir(context), fileName)
        val input = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Cannot open $uri")
        try {
            input.use { i ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_BYTES) {
                            throw IllegalArgumentException(context.getString(com.mmetem55.prytinq.R.string.doc_file_too_large, (MAX_IMPORT_BYTES / (1024 * 1024)).toInt()))
                        }
                        o.write(buf, 0, n)
                    }
                }
            }
        } catch (t: Throwable) {
            out.delete()   // no half-copied file is left in the cache
            throw t
        }
        return out
    }

    /** Largest file taken from "Share" / "Open with"; a bigger one is refused instead of filling the phone's storage. */
    const val MAX_IMPORT_BYTES = 200L * 1024 * 1024

    fun open(doc: ImportedDoc): PageSource = if (doc.isImage) ImagePageSource(doc.file) else PdfPageSource(doc.file)

    fun clearCache(context: Context) {
        dir(context).listFiles()?.forEach { it.delete() }
    }
}
