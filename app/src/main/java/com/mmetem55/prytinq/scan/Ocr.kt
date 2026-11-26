package com.mmetem55.prytinq.scan

import com.mmetem55.prytinq.scan.export.bmp
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/** Offline text recognition with Tesseract; the English and Turkish language data ship in assets/tessdata. */
object Ocr {
    /** Language data bundled with the app. */
    val languages = listOf("eng", "tur")

    /** The bundled language that fits the app language (Turkish for tr, English otherwise). */
    fun languageFor(appLanguage: String): String = if (appLanguage.startsWith("tr")) "tur" else "eng"

    /** Recognises the text on every page file and returns it page by page. Blocking; run off the main thread. */
    fun recognize(context: Context, pages: List<File>, language: String, onPage: (Int) -> Unit = {}): String {
        val root = File(context.filesDir, "ocr")
        val tessdata = File(root, "tessdata").apply { mkdirs() }
        for (lang in languages) {
            val out = File(tessdata, "$lang.traineddata")
            if (!out.exists() || out.length() == 0L) context.assets.open("tessdata/$lang.traineddata").use { i -> out.outputStream().use { i.copyTo(it) } }
        }
        val api = TessBaseAPI()
        try {
            check(api.init(root.absolutePath, language)) { "ocr_init" }
            val sb = StringBuilder()
            pages.forEachIndexed { i, f ->
                onPage(i + 1)
                val bmp = decode(f) ?: return@forEachIndexed
                api.setImage(bmp)
                val text = api.getUTF8Text().orEmpty().trim()
                bmp.recycle()
                if (text.isNotEmpty()) { if (sb.isNotEmpty()) sb.append("\n\n"); sb.append(text) }
            }
            return sb.toString()
        } finally {
            api.recycle()
        }
    }

    /** Decodes a page, halving large scans so recognition stays within memory. */
    private fun decode(f: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 3000 || bounds.outHeight / sample > 3000) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
