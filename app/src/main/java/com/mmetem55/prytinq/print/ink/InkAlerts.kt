package com.mmetem55.prytinq.print.ink

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.mmetem55.prytinq.AppPrefs
import com.mmetem55.prytinq.MainActivity
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.driver.hp.AgentType
import com.mmetem55.prytinq.driver.hp.InkAgent
import com.mmetem55.prytinq.printer.PrinterHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Posts one notification per low or empty cartridge, at most once a week for the same printer and cartridge. */
object InkAlerts {
    private const val CHANNEL = "ink_alerts"
    private const val WEEK = 7L * 24 * 3600 * 1000

    fun start(context: Context, hub: PrinterHub, scope: CoroutineScope) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("ink_alerts", Context.MODE_PRIVATE)
        scope.launch { hub.active.collect { p -> if (p != null && p.connected && AppPrefs.inkAlerts.value) check(app, prefs, p.id + "|" + p.name, p.name, p.status?.agents.orEmpty()) } }
    }

    private fun check(ctx: Context, prefs: android.content.SharedPreferences, printerKey: String, printer: String, agents: List<InkAgent>) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val now = System.currentTimeMillis()
        for (a in agents) {
            if (a.isMissing || !a.isLow) { prefs.edit().remove("$printerKey|${a.index}").apply(); continue }
            val key = "$printerKey|${a.index}"
            if (now - prefs.getLong(key, 0L) < WEEK) continue
            prefs.edit().putLong(key, now).apply()
            notify(ctx, key.hashCode(), printer, agentName(ctx, a), a.levelPercent.coerceIn(0, 100))
        }
    }

    private fun agentName(ctx: Context, a: InkAgent): String = ctx.getString(
        if (a.labelRes != 0) a.labelRes else when (a.type) {
            AgentType.BLACK -> R.string.ink_black
            AgentType.CMY -> R.string.ink_tricolor
            AgentType.KCM -> R.string.ink_photo
            AgentType.CYAN -> R.string.ink_cyan
            AgentType.MAGENTA -> R.string.ink_magenta
            AgentType.YELLOW -> R.string.ink_yellow
            AgentType.PHOTO_BLACK -> R.string.ink_photo_black
            else -> R.string.ink_other
        },
    )

    private fun notify(ctx: Context, id: Int, printer: String, ink: String, percent: Int) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.ink_alert_channel), NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(ctx)
        val n = b.setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(ctx.getString(R.string.ink_alert_title, printer))
            .setContentText(ctx.getString(R.string.ink_alert_text, ink, percent))
            .setContentIntent(open).setAutoCancel(true).build()
        runCatching { nm.notify(id, n) }
    }
}
