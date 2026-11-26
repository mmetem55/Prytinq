package com.mmetem55.prytinq

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.mmetem55.prytinq.widget.InkRow
import com.mmetem55.prytinq.widget.LastJob
import com.mmetem55.prytinq.widget.WidgetSnapshot
import com.mmetem55.prytinq.widget.WidgetStore

/** Debug-only: hosts both widgets at several sizes with sample printer data, to check how they look. */
class WidgetHostActivity : Activity() {
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) { recreate() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val connected = intent.getBooleanExtra("connected", true)
        fun seed() = WidgetStore.save(
            this,
            WidgetSnapshot(
                hasPrinter = true, name = "HP Deskjet 1050 J410 series", connected = connected, condition = "IDLE", scan = true,
                ink = listOf(InkRow("Black", 1, 82, false), InkRow("Tri-color", 5, 33, false), InkRow("Cyan", 3, 57, false), InkRow("Yellow", 4, 11, true)),
            ),
        )
        seed()
        WidgetStore.saveLast(this, LastJob("Test page", true, System.currentTimeMillis() - 5 * 60_000))
        android.os.Handler(mainLooper).postDelayed({
            seed()
            val m = AppWidgetManager.getInstance(this)
            for (cls in listOf("PrinterStatusWidget", "QuickActionsWidget")) {
                val cn = android.content.ComponentName(packageName, "com.mmetem55.prytinq.widget.$cls")
                sendBroadcast(android.content.Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(cn).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, m.getAppWidgetIds(cn)))
            }
        }, 3000)
        val mgr = AppWidgetManager.getInstance(this)
        val host = AppWidgetHost(this, 4242)
        host.startListening()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(40), dp(12), dp(12)); setBackgroundColor(Color.parseColor("#FF7A8FA8")) }
        val sizes = listOf(
            "Status" to listOf(110 to 40, 180 to 100, 250 to 110, 250 to 240, 330 to 330),
            "QuickActionsWidget" to listOf(40 to 40, 110 to 40, 180 to 40, 110 to 110, 250 to 80, 330 to 110),
        )
        for ((kind, list) in sizes) {
            val cls = if (kind == "Status") "PrinterStatusWidget" else "QuickActionsWidget"
            val info = mgr.installedProviders.first { it.provider.packageName == packageName && it.provider.className.endsWith(cls) }
            for ((w, h) in list) {
                val id = host.allocateAppWidgetId()
                if (!mgr.bindAppWidgetIdIfAllowed(id, info.provider)) {
                    startActivityForResult(
                        android.content.Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider), 1,
                    )
                    return
                }
                val view = host.createView(this, id, info)
                view.updateAppWidgetSize(null, w, h, w, h)
                col.addView(TextView(this).apply { text = "$cls ${w}x${h} dp"; setTextColor(Color.WHITE); textSize = 11f })
                col.addView(FrameLayout(this).apply { addView(view, FrameLayout.LayoutParams(dp(w), dp(h))) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
            }
        }
        setContentView(ScrollView(this).apply { addView(col) })
    }
}
