package com.mmetem55.prytinq

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds the text a user shares from the debug log list: a device header followed by the chosen entries, with personal details masked first (best effort;
 * the share dialog shows the exact text before anything leaves the app).
 */
object LogExport {

    private val rules: List<Pair<Regex, String>> = listOf(
        // E-mail addresses.
        Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""") to "<email>",
        // MAC / Bluetooth addresses.
        Regex("""\b[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}\b""") to "<mac>",
        // Content URIs (they carry file names and provider ids).
        Regex("""content://[^\s)"']+""") to "content://<masked>",
        // This app's private folders and the shared storage: keep only the file kind, drop the folder and name.
        Regex("""/data/(?:user/\d+|data)/[\w.]+/[^\s)"':,]*""") to "<app-file>",
        Regex("""/(?:storage/emulated/\d+|sdcard|storage/[0-9A-Fa-f-]{4,})/[^\s)"':,]*""") to "<storage-path>",
        Regex("""/(?:home|Users)/[^/\s]+""") to "/home/<user>",
        // Serial numbers in IEEE-1284 ids and plain text.
        Regex("""(?i)\b(SN|SERN|SERIAL(?:\s*NUMBER)?)\s*[:=]\s*[^;\s,]+""") to "$1=<serial>",
        // IPv4: keep the first two groups so the network class stays readable.
        Regex("""\b(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}\b""") to "$1.$2.x.x",
        // IPv6: the full 8-group form and link-local fe80:: (looser patterns would also eat clock times and C++ scopes).
        Regex("""\b(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}\b""") to "<ipv6>",
        Regex("""(?i)\bfe80::[0-9a-f:]*(?:%\w+)?""") to "<ipv6>",
        // Host names under .local (mDNS names are often the owner's name).
        Regex("""\b[\w-]+\.local\b""") to "<host>.local",
        // Android id / device name style keys.
        Regex("""(?i)\b(android_id|device_name|bluetooth_name|ssid)\s*[:=]\s*[^\s,;]+""") to "$1=<masked>",
    )

    fun mask(text: String): String {
        var t = text
        for ((re, to) in rules) t = re.replace(t, to)
        return t
    }

    private fun stamp(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    fun header(ctx: Context): String {
        val pi = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        return buildString {
            appendLine("Prytinq debug log")
            appendLine("App: ${pi?.versionName ?: "?"}")
            appendLine("Android: ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
            appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            appendLine("ABI: ${android.os.Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Exported: ${stamp(System.currentTimeMillis())}")
            appendLine("Personal details (paths, addresses, serial numbers) are masked.")
        }
    }

    /** The full text for [entries], masked, with the device header on top. */
    fun build(ctx: Context, entries: List<LogEntry>): String = buildString {
        append(header(ctx))
        for (e in entries) {
            appendLine()
            appendLine("=== ${stamp(e.time)}  ${e.kind}  ${mask(e.device)} ===")
            if (e.where.isNotBlank()) appendLine("where: ${mask(e.where)}")
            appendLine(mask(e.text).trim())
        }
    }

    /** Writes [text] to a shareable file and returns its content URI. */
    fun uri(ctx: Context, text: String): Uri {
        val dir = File(ctx.cacheDir, "log_out").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, "Prytinq-log-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt")
        f.writeText(text)
        return FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    }
}
