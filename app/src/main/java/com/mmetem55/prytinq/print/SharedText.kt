package com.mmetem55.prytinq.print

import android.content.Context
import android.net.Uri
import com.mmetem55.prytinq.R
import java.io.File

/**
 * "Share → Prytinq" from an app that sends plain text (a browser's page title and link, a note, a message) without a file: the text is written to a small
 * .txt in the cache so it goes through the normal import path.
 */
object SharedText {
    private const val MAX_CHARS = 2_000_000
    private const val KEEP_MS = 24L * 60 * 60 * 1000

    /** Blocking (IO). Returns a file:// URI of the saved text; the importer copies it again, so it is only a hand-over. */
    fun toUri(context: Context, text: String, subject: String?): Uri {
        val dir = File(context.cacheDir, "shared_in").apply { mkdirs() }
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { if (now - it.lastModified() > KEEP_MS) it.delete() }   // never grows without bound
        val base = subject?.let { sanitize(it) }?.takeIf { it.isNotBlank() } ?: context.getString(R.string.doc_shared_text_name)
        var f = File(dir, "$base.txt")
        var n = 2
        while (f.exists()) f = File(dir, "$base ($n).txt").also { n++ }
        f.writeText(text.take(MAX_CHARS), Charsets.UTF_8)
        return Uri.fromFile(f)
    }

    private fun sanitize(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(40)
}
