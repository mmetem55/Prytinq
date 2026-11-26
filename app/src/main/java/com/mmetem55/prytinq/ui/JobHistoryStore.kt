package com.mmetem55.prytinq.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Persists the recent-jobs list in the app's private storage (`files/job_history.json`) so it survives restarts. */
class JobHistoryStore(context: Context) {
    private val file = File(context.applicationContext.filesDir, "job_history.json")

    fun load(): List<PrintJobEntry> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val status = runCatching { JobStatus.valueOf(o.getString("status")) }.getOrDefault(JobStatus.FAILED)
            // A job that was still "sending" when the process died never finished.
            val ink = o.optJSONObject("ink")?.let { j ->
                com.mmetem55.prytinq.print.ink.InkUse(j.optDouble("k").toFloat(), j.optDouble("c").toFloat(), j.optDouble("m").toFloat(), j.optDouble("y").toFloat(), j.optDouble("g").toFloat())
            }
            PrintJobEntry(o.getLong("id"), o.getString("label"), if (status == JobStatus.SENDING) JobStatus.FAILED else status, o.optInt("sides", 0), ink)
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun save(list: List<PrintJobEntry>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { e ->
                val o = JSONObject().put("id", e.id).put("label", e.label).put("status", e.status.name)
                e.ink?.let { u ->
                    o.put("sides", e.sides)
                    o.put("ink", JSONObject().put("k", u.k.toDouble()).put("c", u.c.toDouble()).put("m", u.m.toDouble()).put("y", u.y.toDouble()).put("g", u.g.toDouble()))
                }
                arr.put(o)
            }
            file.writeText(arr.toString())
        }
    }
}
