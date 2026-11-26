package com.mmetem55.prytinq.widget

import android.content.Context
import com.mmetem55.prytinq.HpPrintApplication
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.print.queue.QueueStatus
import com.mmetem55.prytinq.driver.hp.AgentType
import com.mmetem55.prytinq.driver.hp.InkAgent
import org.json.JSONArray
import org.json.JSONObject

/** One ink / toner supply as shown on a widget. */
data class InkRow(val name: String, val type: Int, val percent: Int, val low: Boolean)

/** The most recent print job that ended (ok or failed). */
data class LastJob(val label: String, val ok: Boolean, val time: Long)

/** Everything a widget, tile or shortcut needs to know about the printer, as plain data. */
data class WidgetSnapshot(
    val hasPrinter: Boolean = false,
    val name: String = "",
    val connected: Boolean = false,
    /** [com.mmetem55.prytinq.driver.hp.PrinterCondition] name, or "NONE" when the printer reports no status. */
    val condition: String = "NONE",
    val ink: List<InkRow> = emptyList(),
    val scan: Boolean = true,
    val running: String? = null,
    val last: LastJob? = null,
)

object WidgetData {

    /** Live snapshot from the running app, or the cached one (stale = true) while the hub has not found the printer yet. */
    fun current(ctx: Context): Pair<WidgetSnapshot, Boolean> {
        val app = ctx.applicationContext as? HpPrintApplication
        val ready = app != null && runCatching { app.printerHub.active.value != null }.getOrDefault(false)
        if (app != null && ready) {
            val live = runCatching { capture(app, WidgetStore.loadLast(app)) }.getOrNull()
            if (live != null) return live to false
        }
        val cached = WidgetStore.load(ctx)
        if (cached != null) return cached to true
        val running = app?.let { runCatching { it.printQueue.running()?.label }.getOrNull() }
        return WidgetSnapshot(running = running, last = WidgetStore.loadLast(ctx)) to false
    }

    fun capture(app: HpPrintApplication, last: LastJob?): WidgetSnapshot {
        val a = app.printerHub.active.value
        val running = app.printQueue.jobs.value.firstOrNull { it.status == QueueStatus.RUNNING }?.label
        if (a == null) return WidgetSnapshot(running = running, last = last)
        val ink = a.status?.agents.orEmpty().filter { !it.isMissing }.take(6)
            .map { InkRow(inkName(app, it), it.type, it.levelPercent.coerceIn(0, 100), it.isLow) }
        return WidgetSnapshot(
            hasPrinter = true,
            name = a.name,
            connected = a.connected,
            condition = a.status?.condition?.name ?: "NONE",
            ink = ink,
            scan = runCatching { app.printerHub.scanSupported(a) }.getOrDefault(false),
            running = running,
            last = last,
        )
    }

    private fun inkName(ctx: Context, a: InkAgent): String = ctx.getString(
        if (a.labelRes != 0) a.labelRes else when (a.type) {
            AgentType.BLACK -> R.string.ink_black
            AgentType.CMY -> R.string.ink_tricolor
            AgentType.KCM -> R.string.ink_photo
            AgentType.CYAN -> R.string.ink_cyan
            AgentType.MAGENTA -> R.string.ink_magenta
            AgentType.YELLOW -> R.string.ink_yellow
            AgentType.PHOTO_BLACK -> R.string.ink_photo_black
            else -> R.string.ink_other
        }
    )
}

/** Small SharedPreferences cache of the last snapshot and last job. */
object WidgetStore {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("prytinq_widget", Context.MODE_PRIVATE)

    fun save(c: Context, s: WidgetSnapshot) {
        runCatching {
            val o = JSONObject().put("has", s.hasPrinter).put("name", s.name).put("conn", s.connected).put("cond", s.condition).put("scan", s.scan)
            val arr = JSONArray()
            s.ink.forEach { arr.put(JSONObject().put("n", it.name).put("t", it.type).put("p", it.percent).put("l", it.low)) }
            o.put("ink", arr)
            prefs(c).edit().putString("snap", o.toString()).apply()
        }
    }

    fun load(c: Context): WidgetSnapshot? = runCatching {
        val o = JSONObject(prefs(c).getString("snap", null) ?: return null)
        val arr = o.optJSONArray("ink") ?: JSONArray()
        WidgetSnapshot(
            hasPrinter = o.optBoolean("has"), name = o.optString("name"), connected = o.optBoolean("conn"),
            condition = o.optString("cond", "NONE"), scan = o.optBoolean("scan", true),
            ink = (0 until arr.length()).map { i -> arr.getJSONObject(i).let { InkRow(it.optString("n"), it.optInt("t"), it.optInt("p"), it.optBoolean("l")) } },
            last = loadLast(c),
        )
    }.getOrNull()

    fun saveLast(c: Context, l: LastJob) {
        runCatching { prefs(c).edit().putString("last", JSONObject().put("l", l.label).put("ok", l.ok).put("t", l.time).toString()).apply() }
    }

    fun loadLast(c: Context): LastJob? = runCatching {
        val o = JSONObject(prefs(c).getString("last", null) ?: return null)
        LastJob(o.optString("l"), o.optBoolean("ok"), o.optLong("t"))
    }.getOrNull()

    fun lastShortcutName(c: Context): String? = prefs(c).getString("sc_name", null)
    fun setLastShortcutName(c: Context, n: String) { prefs(c).edit().putString("sc_name", n).apply() }
}
