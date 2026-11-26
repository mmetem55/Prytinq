package com.mmetem55.prytinq.print.queue

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.mmetem55.prytinq.MainActivity
import com.mmetem55.prytinq.R

/**
 * Foreground service that only exists to keep the process alive (and the user informed) while the print queue has work, so a job keeps going when the app
 * is sent to the background. It does no printing itself.
 */
class PrintQueueService : Service() {
    override fun attachBaseContext(base: android.content.Context) { super.attachBaseContext(com.mmetem55.prytinq.LocaleHelper.wrap(base)) }


    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
        val n = build(this, text)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTIFICATION_ID, n)
        } catch (_: Throwable) {
            // Not allowed to run in the foreground right now: the queue still runs while the app is in front.
            stopSelf()
        }
        return START_NOT_STICKY   // the queue is not persisted, so there is nothing to resume after a kill
    }

    companion object {
        private const val CHANNEL = "print_queue"
        private const val NOTIFICATION_ID = 4001
        private const val EXTRA_TEXT = "text"

        /** Starts the service, or just refreshes the notification text if it already runs. Never throws. */
        fun show(context: Context, text: String) {
            val app = context.applicationContext
            runCatching { app.startForegroundService(Intent(app, PrintQueueService::class.java).putExtra(EXTRA_TEXT, text)) }
        }

        fun hide(context: Context) {
            val app = context.applicationContext
            runCatching { app.stopService(Intent(app, PrintQueueService::class.java)) }
        }

        private fun build(context: Context, text: String): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.queue_notification_channel), NotificationManager.IMPORTANCE_LOW))
            }
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(context)
            return b.setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(context.getString(R.string.queue_notification_title))
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
        }
    }
}
