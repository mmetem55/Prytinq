package com.mmetem55.prytinq.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.mmetem55.prytinq.HpPrintApplication
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.print.queue.QueueStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pushes printer changes to the widgets. It runs only while the app process is alive (no alarms, no WorkManager): it watches the hub and the print queue,
 * waits for things to settle, and redraws only when the snapshot changed.
 */
object WidgetUpdater {
    private val started = AtomicBoolean(false)
    private val lastJob = MutableStateFlow<LastJob?>(null)

    @OptIn(FlowPreview::class)
    fun start(app: HpPrintApplication) {
        if (!started.compareAndSet(false, true)) return
        lastJob.value = WidgetStore.loadLast(app)
        app.addQueueListener { job, _ ->
            if (job.status == QueueStatus.DONE || job.status == QueueStatus.FAILED) {
                val l = LastJob(job.label, job.status == QueueStatus.DONE, System.currentTimeMillis())
                WidgetStore.saveLast(app, l)
                lastJob.value = l
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch {
            combine(app.printerHub.active, app.printQueue.jobs, lastJob) { _, _, l -> runCatching { WidgetData.capture(app, l) }.getOrNull() }
                .distinctUntilChanged()
                .debounce(1200)
                .collect { snap -> if (snap != null) runCatching { onSnapshot(app, snap) } }
        }
    }

    private fun onSnapshot(app: Context, snap: WidgetSnapshot) {
        WidgetStore.save(app, snap)
        if (snap.hasPrinter) Shortcuts.publishDynamic(app, snap.name)
        val mgr = AppWidgetManager.getInstance(app)
        val status = mgr.getAppWidgetIds(ComponentName(app, PrinterStatusWidget::class.java))
        val actions = mgr.getAppWidgetIds(ComponentName(app, QuickActionsWidget::class.java))
        status.forEach { mgr.updateAppWidget(it, WidgetRender.status(app, snap, false, mgr.getAppWidgetOptions(it))) }
        actions.forEach { mgr.updateAppWidget(it, WidgetRender.actions(app, snap, mgr.getAppWidgetOptions(it))) }
    }

    fun renderStatus(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle? = null) {
        val (s, stale) = WidgetData.current(ctx)
        mgr.updateAppWidget(id, WidgetRender.status(ctx, s, stale, options ?: mgr.getAppWidgetOptions(id)))
    }

    fun renderActions(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle? = null) {
        val (s, _) = WidgetData.current(ctx)
        mgr.updateAppWidget(id, WidgetRender.actions(ctx, s, options ?: mgr.getAppWidgetOptions(id)))
    }
}

class PrinterStatusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) { ids.forEach { WidgetUpdater.renderStatus(context, mgr, it) } }
    override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle) { WidgetUpdater.renderStatus(context, mgr, id, newOptions) }
}

class QuickActionsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) { ids.forEach { WidgetUpdater.renderActions(context, mgr, it) } }
    override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle) { WidgetUpdater.renderActions(context, mgr, id, newOptions) }
}

/** Quick Settings tile: printer state; tapping opens the app (and connects when the printer is not connected yet). */
class PrinterTileService : TileService() {
    override fun onStartListening() {
        val t = qsTile ?: return
        val (s, _) = WidgetData.current(this)
        t.label = getString(R.string.widget_tile_printer_label)
        t.state = if (s.hasPrinter && s.connected) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (android.os.Build.VERSION.SDK_INT >= 29) t.subtitle = if (s.hasPrinter) s.name else getString(R.string.widget_no_printer)
        t.updateTile()
    }

    override fun onClick() {
        val (s, _) = WidgetData.current(this)
        openApp(if (s.hasPrinter && !s.connected) WidgetActions.CONNECT else WidgetActions.OPEN)
    }
}

/** Quick Settings tile that opens the scan screen. */
class ScanTileService : TileService() {
    override fun onStartListening() {
        val t = qsTile ?: return
        val (s, _) = WidgetData.current(this)
        t.label = getString(R.string.widget_tile_scan_label)
        t.state = if (s.hasPrinter && s.connected && s.scan) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (android.os.Build.VERSION.SDK_INT >= 29) t.subtitle = if (s.hasPrinter) s.name else getString(R.string.widget_no_printer)
        t.updateTile()
    }

    override fun onClick() { openApp(WidgetActions.SCAN) }
}

private fun TileService.openApp(action: String) {
    val run = {
        val intent = WidgetActions.intent(this, action)
        if (android.os.Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(WidgetActions.pending(this, action))
        else @Suppress("DEPRECATION") startActivityAndCollapse(intent)
    }
    if (isLocked) unlockAndRun { run() } else run()
}
