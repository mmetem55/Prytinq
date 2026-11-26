package com.mmetem55.prytinq.report

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Local-only record of what the user found working on their printers. Nothing here leaves the phone by itself: the report is built from these marks and
 * handed to the Android share sheet only when the user presses share.
 */
object ReportStore {
    enum class Verdict { WORKED, FAILED }

    private const val MAX_MARKS = 500
    private const val SNOOZE_MS = 14L * 24 * 3600 * 1000

    @Volatile private var file: File? = null
    @Volatile private var prefs: android.content.SharedPreferences? = null
    @Volatile var appVersion: String = "?"; private set
    @Volatile var appVersionCode: Long = 0; private set
    private val lock = Any()
    private var marks: MutableList<ReportMark> = ArrayList()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "compat-store").apply { isDaemon = true } }

    private val _version = MutableStateFlow(0)
    /** Bumps whenever a mark is added or removed, so lists can refresh their labels. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private val _prompt = MutableStateFlow<ReportPrompt?>(null)
    val prompt: StateFlow<ReportPrompt?> = _prompt.asStateFlow()

    fun init(context: Context) {
        val app = context.applicationContext
        file = File(app.filesDir, "compat_marks.json")
        prefs = app.getSharedPreferences("prytinq_compat", Context.MODE_PRIVATE)
        runCatching {
            val pi = app.packageManager.getPackageInfo(app.packageName, 0)
            appVersion = pi.versionName ?: "?"
            appVersionCode = if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
        }
        synchronized(lock) { marks = load(file!!).toMutableList() }
        _version.value++
    }

    fun keyOf(driver: String, model: String) = driver.lowercase() + "|" + model.lowercase().filter { it.isLetterOrDigit() }

    fun all(): List<ReportMark> = synchronized(lock) { marks.toList() }

    /** The newest mark for each function of one model. */
    fun latest(driver: String, model: String): Map<ReportFunction, ReportMark> {
        val key = keyOf(driver, model)
        return synchronized(lock) { marks.filter { it.key == key }.groupBy { it.function }.mapValues { (_, l) -> l.maxBy { it.atMillis } } }
    }

    /** Overall answer for a model: FAILED if any function's newest mark failed, WORKED if some worked and none failed, null if never marked. */
    fun verdict(driver: String, model: String): Verdict? {
        val l = latest(driver, model).values
        return when {
            l.isEmpty() -> null
            l.any { it.result == ReportResult.FAILED } -> Verdict.FAILED
            else -> Verdict.WORKED
        }
    }

    fun record(t: ReportTarget, fn: ReportFunction, result: ReportResult, error: String? = null) {
        val mark = ReportMark(t.driver, t.brand, clean(t.model), fn, result, t.transport, System.currentTimeMillis(), appVersion, error?.let { clean(it) })
        synchronized(lock) {
            marks.add(mark)
            if (marks.size > MAX_MARKS) marks = marks.takeLast(MAX_MARKS).toMutableList()
        }
        _version.value++
        persist()
    }

    fun clear() {
        synchronized(lock) { marks.clear() }
        _version.value++
        persist()
    }

    /** After a job. Success asks once per model and function (then stays quiet for 14 days if put off); a failure is always offered for the report. */
    fun offer(t: ReportTarget?, fn: ReportFunction, success: Boolean, error: String? = null) {
        if (t == null || _prompt.value != null) return
        // Only failures are offered for a report; successful jobs are not questioned.
        if (success) return
        val last = latest(t.driver, t.model)[fn]
        val msg = error?.let { clean(it) }
        if (last != null && last.result == ReportResult.FAILED && last.error == msg && System.currentTimeMillis() - last.atMillis < 3_600_000L) return
        _prompt.value = ReportPrompt(t, fn, success, error?.let { clean(it) })
    }

    fun dismissPrompt(snooze: Boolean) {
        val p = _prompt.value ?: return
        if (snooze && p.success) prefs?.edit()?.putLong("snooze|${keyOf(p.target.driver, p.target.model)}|${p.function.id}", System.currentTimeMillis() + SNOOZE_MS)?.apply()
        _prompt.value = null
    }

    // ---- report ------------------------------------------------------------------------------

    class Report(val text: String, val json: String)

    /** The text the user sees and shares: only the model, function, result, connection kind, date and (optionally) a cleaned error. */
    fun buildReport(marks: List<ReportMark>, includeErrors: Boolean, note: String): Report {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val root = JSONObject()
        root.put("schema", 1)
        root.put("app", JSONObject().put("name", "Prytinq").put("version", appVersion).put("versionCode", appVersionCode))
        root.put("device", JSONObject().put("manufacturer", android.os.Build.MANUFACTURER).put("model", android.os.Build.MODEL)
            .put("android", android.os.Build.VERSION.RELEASE).put("sdk", android.os.Build.VERSION.SDK_INT))
        val arr = JSONArray()
        marks.forEach { m ->
            arr.put(JSONObject().put("driver", m.driver).put("brand", m.brand).put("model", m.model).put("function", m.function.id)
                .put("result", if (m.result == ReportResult.WORKED) "worked" else "failed").put("connection", m.transport)
                .put("date", day.format(Date(m.atMillis))).put("appVersion", m.appVersion)
                .also { o -> if (includeErrors && m.error != null) o.put("error", m.error) })
        }
        root.put("results", arr)
        val n = clean(note).take(500)
        if (n.isNotBlank()) root.put("note", n)
        val json = root.toString(2)
        val sb = StringBuilder()
        sb.append("Prytinq compatibility report\n")
        sb.append("App ").append(appVersion).append(" · ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL)
            .append(" · Android ").append(android.os.Build.VERSION.RELEASE).append(" (SDK ").append(android.os.Build.VERSION.SDK_INT).append(")\n\n")
        marks.forEach { m ->
            sb.append(if (m.result == ReportResult.WORKED) "[OK]   " else "[FAIL] ").append(m.brand).append(' ').append(m.model)
                .append(" · ").append(m.driver).append(" · ").append(m.function.id).append(" · ").append(m.transport).append(" · ").append(day.format(Date(m.atMillis))).append('\n')
            if (includeErrors && m.error != null) sb.append("       error: ").append(m.error).append('\n')
        }
        if (n.isNotBlank()) sb.append("\nNote: ").append(n).append('\n')
        sb.append("\n```json\n").append(json).append("\n```\n")
        return Report(sb.toString(), json)
    }

    /**
     * Strips what could identify a person or their network: IP and MAC addresses, host names, URLs, e-mail addresses, serial numbers, long identifier-like
     * tokens and file paths. Used on every free text that goes into a report.
     */
    fun clean(s: String): String {
        var t = s
        t = Regex("https?://\\S+").replace(t, "<url>")
        t = Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+").replace(t, "<email>")
        t = Regex("\\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\\b").replace(t, "<mac>")
        t = Regex("\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?\\b").replace(t, "<ip>")
        t = Regex("\\b(?:[0-9A-Fa-f]{1,4}:){3,7}[0-9A-Fa-f]{1,4}\\b|::[0-9A-Fa-f:]{2,}").replace(t, "<ip>")
        t = Regex("(?i)\\b[\\w-]+\\.(?:local|lan|home|internal)\\b").replace(t, "<host>")
        t = Regex("(?i)\\b(sern|serial(?:\\s*(?:number|no\\.?))?|sn|uuid|mac)\\s*[:=]\\s*[^;,\\s]+").replace(t) { "${it.groupValues[1]}=<id>" }
        t = Regex("\\[[0-9A-Fa-f:]{4,}\\]|\\([0-9A-Fa-f:]{6,}\\)").replace(t, "")
        t = Regex("/(?:data|storage|sdcard|mnt|proc|sys)/[^\\s:;,)]*").replace(t, "<path>")
        t = Regex("\\b(?=[A-Za-z0-9-]*\\d)(?=[A-Za-z0-9-]*[A-Za-z])[A-Za-z0-9-]{16,}\\b").replace(t, "<id>")
        return t.replace(Regex("\\s{2,}"), " ").trim().take(300)
    }

    // ---- storage -----------------------------------------------------------------------------

    private fun persist() {
        val f = file ?: return
        val snapshot = all()
        io.execute {
            runCatching {
                val arr = JSONArray()
                snapshot.forEach { m ->
                    arr.put(JSONObject().put("driver", m.driver).put("brand", m.brand).put("model", m.model).put("fn", m.function.id)
                        .put("res", m.result.name).put("tr", m.transport).put("at", m.atMillis).put("app", m.appVersion)
                        .also { if (m.error != null) it.put("err", m.error) })
                }
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(arr.toString())
                if (!tmp.renameTo(f)) { f.writeText(arr.toString()); tmp.delete() }
            }
        }
    }

    private fun load(f: File): List<ReportMark> = runCatching {
        val arr = JSONArray(f.readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val fn = ReportFunction.byId(o.optString("fn")) ?: return@mapNotNull null
            val res = runCatching { ReportResult.valueOf(o.optString("res")) }.getOrNull() ?: return@mapNotNull null
            ReportMark(o.optString("driver"), o.optString("brand"), o.optString("model"), fn, res, o.optString("tr"), o.optLong("at"), o.optString("app"), o.optString("err").ifBlank { null })
        }
    }.getOrDefault(emptyList())
}
