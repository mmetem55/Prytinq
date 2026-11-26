package com.mmetem55.prytinq

import android.app.Application
import com.mmetem55.prytinq.print.PrintEngine
import com.mmetem55.prytinq.print.SettingsStore
import com.mmetem55.prytinq.driver.hp.HpCatalog
import com.mmetem55.prytinq.transport.usb.UsbPrinterManager

/** Holds the process-wide singletons. */
class HpPrintApplication : Application() {

    lateinit var usbPrinterManager: UsbPrinterManager
        private set
    lateinit var printEngine: PrintEngine
        private set
    lateinit var printerHub: com.mmetem55.prytinq.printer.PrinterHub
        private set
    lateinit var settingsStore: SettingsStore
        private set

    /**
     * The one print queue of the process: jobs from the app screens and from the Android print service line up here, so the native drivers (HP filter, USB
     * pipe) never see two jobs at once. It lives as long as the process, not as long as an activity.
     */
    lateinit var printQueue: com.mmetem55.prytinq.print.queue.JobQueue<com.mmetem55.prytinq.print.JobStage>
        private set

    /** Called on the queue's worker thread when a job reaches DONE / FAILED / CANCELLED. Add and remove with [addQueueListener]. */
    private val queueListeners = java.util.concurrent.CopyOnWriteArrayList<(com.mmetem55.prytinq.print.queue.QueuedJob<com.mmetem55.prytinq.print.JobStage>, Throwable?) -> Unit>()

    fun addQueueListener(l: (com.mmetem55.prytinq.print.queue.QueuedJob<com.mmetem55.prytinq.print.JobStage>, Throwable?) -> Unit) { queueListeners += l }
    fun removeQueueListener(l: (com.mmetem55.prytinq.print.queue.QueuedJob<com.mmetem55.prytinq.print.JobStage>, Throwable?) -> Unit) { queueListeners -= l }

    override fun attachBaseContext(base: android.content.Context) { super.attachBaseContext(LocaleHelper.wrap(base)) }

    override fun onCreate() {
        super.onCreate()
        AppPrefs.init(this)
        installCrashLog()
        com.mmetem55.prytinq.driver.epson.EscprCatalog.load(this)
        com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog.load(this)
        HpCatalog.load(this) // must precede anything that reads Paper.all or identifies a USB device
        usbPrinterManager = UsbPrinterManager(this)
        usbPrinterManager.registerReceivers()
        settingsStore = SettingsStore(this)
        com.mmetem55.prytinq.report.ReportStore.init(this)
        printerHub = com.mmetem55.prytinq.printer.PrinterHub(
            this, usbPrinterManager, settingsStore,
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default +
                kotlinx.coroutines.CoroutineExceptionHandler { _, t -> writeCrash(t, "hub") }),
        )
        printEngine = PrintEngine(this, usbPrinterManager, printerHub)
        printQueue = com.mmetem55.prytinq.print.queue.JobQueue(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default +
                kotlinx.coroutines.CoroutineExceptionHandler { _, t -> writeCrash(t, "queue") }),
            kotlinx.coroutines.Dispatchers.IO,
        ) { job, error -> queueListeners.forEach { runCatching { it(job, error) } } }
        // Home-screen widgets / tiles / dynamic shortcut follow the printer while the process is alive.
        runCatching { com.mmetem55.prytinq.widget.WidgetUpdater.start(this) }
        com.mmetem55.prytinq.print.ink.InkAlerts.start(this, printerHub, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default))
    }

    /** Writes every uncaught exception to a file so the next launch can show what went wrong. */
    private fun installCrashLog() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, t ->
            writeCrash(t, thread.name)
            previous?.uncaughtException(thread, t)
        }
    }

    private fun writeCrash(t: Throwable, where: String) {
        runCatching {
            val sw = java.io.StringWriter()
            t.printStackTrace(java.io.PrintWriter(sw))
            val dir = java.io.File(filesDir, CRASH_DIR).apply { mkdirs() }
            val now = System.currentTimeMillis()
            val pi = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
            val header = listOf(where, android.os.Build.VERSION.SDK_INT, android.os.Build.MANUFACTURER, android.os.Build.MODEL, pi?.versionName ?: "?")
                .joinToString("|")
            java.io.File(dir, "$now.txt").writeText("$header\n$sw")
            dir.listFiles()?.sortedBy { it.name }?.dropLast(MAX_LOGS)?.forEach { it.delete() }
        }
    }

    /** Recorded crashes (newest first) followed by this session's scanner log, if any. */
    fun logEntries(): List<LogEntry> {
        val crashes = runCatching {
            java.io.File(filesDir, CRASH_DIR).listFiles().orEmpty().sortedByDescending { it.name }.mapNotNull { f ->
                val text = f.readText()
                val head = text.substringBefore('\n').split('|')
                if (head.size < 5) return@mapNotNull null
                LogEntry(f.nameWithoutExtension.toLongOrNull() ?: f.lastModified(), LogKind.CRASH, head[0],
                    "${head[2]} ${head[3]} · Android ${head[1]} · v${head[4]}", text.substringAfter('\n'))
            }
        }.getOrDefault(emptyList())
        val scan = com.mmetem55.prytinq.scan.ScanLog.text()
        val live = if (scan.isBlank()) emptyList() else listOf(
            LogEntry(System.currentTimeMillis(), LogKind.SCAN, "scan", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.SDK_INT}", scan)
        )
        return live + crashes
    }

    fun clearLogs() {
        runCatching { java.io.File(filesDir, CRASH_DIR).listFiles()?.forEach { it.delete() } }
        com.mmetem55.prytinq.scan.ScanLog.clear()
    }

    companion object {
        private const val CRASH_DIR = "crashes"
        private const val MAX_LOGS = 30
    }
}

enum class LogKind { CRASH, SCAN }

/** One row of the debug log list: when, what kind, which device, and the full text. */
data class LogEntry(val time: Long, val kind: LogKind, val where: String, val device: String, val text: String)
