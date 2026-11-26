package com.mmetem55.prytinq.driver.gutenprint

import android.content.Context
import java.io.File

/** Copies the XML data (assets/gutenprint/xml, ~6.6 MB) to the app's files dir once per app version and initialises the library. */
object GutenprintData {
    private const val STAMP = "5.3.5-1"
    @Volatile private var ready = false

    @Synchronized
    fun ensure(context: Context): Boolean {
        if (ready) return true
        val root = File(context.filesDir, "gutenprint")
        val xml = File(root, "xml")
        val stamp = File(root, ".stamp")
        if (!stamp.exists() || stamp.readText() != STAMP) {
            xml.deleteRecursively(); xml.mkdirs()
            copyAssets(context, "gutenprint/xml", xml)
            stamp.writeText(STAMP)
        }
        ready = GutenprintNative.init(xml.absolutePath) == 0
        return ready
    }

    private fun copyAssets(context: Context, path: String, dst: File) {
        val kids = context.assets.list(path).orEmpty()
        if (kids.isEmpty()) {
            dst.parentFile?.mkdirs()
            context.assets.open(path).use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
        } else {
            dst.mkdirs()
            for (k in kids) copyAssets(context, "$path/$k", File(dst, k))
        }
    }

    /** The one-line PPD the in-process filter reads: its driver id, a nickname with the library version, the sheet size. */
    fun writePpd(context: Context, driver: String, pageSize: String): File {
        val f = File(context.cacheDir, "gutenprint.ppd")
        f.writeText("*ModelName: \"$driver\"\n*NickName: \"$driver - CUPS+Gutenprint v5.3.5\"\n*DefaultPageSize: $pageSize\n")
        return f
    }
}
