package com.mmetem55.prytinq.print

import com.mmetem55.prytinq.print.queue.QueueStatus
import com.mmetem55.prytinq.print.queue.QueuedJob
import com.mmetem55.prytinq.print.render.JobCancelledException
import com.mmetem55.prytinq.print.render.PageSource
import com.mmetem55.prytinq.print.render.PdfPageSource
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import com.mmetem55.prytinq.HpPrintApplication
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.printer.Labels
import com.mmetem55.prytinq.driver.hp.HpCatalog
import com.mmetem55.prytinq.printer.PrinterProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/** Registers the printer with Android's system Print Framework — the same "Print" sheet every app (Chrome, Drive, Docs, Gallery…) already has. */
class PrytinqPrintService : PrintService() {

    private val app get() = application as HpPrintApplication
    private val usb get() = app.usbPrinterManager
    private val queue get() = app.printQueue
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Queue id of each framework job (key = PrintJobId string) and the other way round; both guarded by [lock]. PrintJob objects are only used on the main
     * thread.
     */
    private val lock = Any()
    private val queueIds = HashMap<String, Long>()
    private val printJobs = HashMap<Long, PrintJob>()
    private val fds = HashMap<Long, android.os.ParcelFileDescriptor>()

    /** Reports the end of a queue job back to the framework (runs on the queue's worker thread). */
    private val queueListener: (QueuedJob<JobStage>, Throwable?) -> Unit = { job, error ->
        val pj: PrintJob?
        val fd: android.os.ParcelFileDescriptor?
        synchronized(lock) { pj = printJobs.remove(job.id); fd = fds.remove(job.id); queueIds.values.remove(job.id) }
        runCatching { fd?.close() }   // a job cancelled while it waited never ran its task
        if (pj != null) mainHandler.post {
            when (job.status) {
                QueueStatus.DONE -> pj.complete()
                QueueStatus.CANCELLED -> pj.cancel()
                QueueStatus.FAILED -> pj.fail(describe(error ?: IllegalStateException()))
                else -> {}
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        app.addQueueListener(queueListener)
    }

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession = DeskjetDiscoverySession()

    override fun onDestroy() {
        val mine = synchronized(lock) { printJobs.keys.toList() }
        mine.forEach { queue.cancel(it) }
        app.removeQueueListener(queueListener)
        scope.cancel()
        super.onDestroy()
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        val id = synchronized(lock) { queueIds[printJob.id.toString()] }
        if (id != null) queue.cancel(id) else printJob.cancel()   // the queue listener then cancels the framework job
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        // PrintJob may only be touched on the main thread, so everything it exposes is read here and every later state change is posted back through
        // [mainHandler].
        val key = printJob.id.toString()
        val fd = printJob.document?.data
        if (fd == null) {
            printJob.fail(getString(R.string.job_fail_no_data))
            return
        }
        val info = printJob.info
        val attrs = info.attributes
        val copies = info.copies
        printJob.start()
        var blocked = false

        synchronized(lock) {   // the listener must find the maps filled even when the job fails at once
            val id = queue.enqueue(info.label ?: getString(R.string.printer_service_label)) { ctl ->
                val pdf = File(cacheDir, "svc-${UUID.randomUUID()}.pdf")
                try {
                    java.io.FileInputStream(fd.fileDescriptor).use { input -> pdf.outputStream().use { input.copyTo(it) } }
                    if (ctl.isCancelled()) throw JobCancelledException()
                    ctl.report(JobStage.RENDERING, 0f)
                    PdfPageSource(pdf).use { source ->
                        val settings = buildSettings(attrs, copies, source)
                        app.printEngine.print(
                            source, settings,
                            cancelled = { ctl.isCancelled() },
                            onStage = { stage, f ->
                                ctl.report(stage, f)
                                if (stage == JobStage.SENDING && blocked) {
                                    blocked = false
                                    mainHandler.post { printJob.start() }
                                }
                            },
                            onNeedsAttention = {
                                blocked = true
                                mainHandler.post { printJob.block(getString(R.string.job_status_blocked)) }
                            },
                        )
                    }
                } finally {
                    runCatching { fd.close() }
                    pdf.delete()
                }
            }
            queueIds[key] = id
            printJobs[id] = printJob
            fds[id] = fd
        }
    }

    private fun describe(t: Throwable): String = when (t.message) {
        "printer_unavailable" -> getString(R.string.job_status_blocked)
        "printer_not_responding" -> getString(R.string.job_fail_not_responding)
        else -> t.message ?: getString(R.string.job_fail_generic)
    }

    /** Merges what the framework asked for with the user's saved defaults (paper type etc.). */
    private fun buildSettings(attrs: PrintAttributes, copies: Int, source: PageSource): PrintSettings {
        val activeId = app.printerHub.active.value?.id
        val base = app.settingsStore.loadFor(activeId) ?: app.settingsStore.load()
        val media = attrs.mediaSize
        val firstPage = if (source.pageCount > 0) source.sizePt(0) else null
        val profile = app.printEngine.currentProfile()
        val usable = Paper.all.filter { profile.supports(it) }.ifEmpty { Paper.all }
        val paper = media?.let { Paper.matching(it.widthMils * 72f / 1000f, it.heightMils * 72f / 1000f, among = usable) }
            ?: firstPage?.let { Paper.matching(it.first, it.second, among = usable) }
            ?: nearestPaper(firstPage, usable)
        val modeId = attrs.resolution?.id?.takeIf { id -> profile.modes.any { it.id == id } } ?: profile.defaultMode().id
        val wantsGray = attrs.colorMode == PrintAttributes.COLOR_MODE_MONOCHROME
        val duplex = when (attrs.duplexMode) {
            PrintAttributes.DUPLEX_MODE_LONG_EDGE -> DuplexMode.LONG_EDGE
            PrintAttributes.DUPLEX_MODE_SHORT_EDGE -> DuplexMode.SHORT_EDGE
            else -> DuplexMode.NONE
        }
        val borderless = media?.id?.endsWith(BORDERLESS_SUFFIX) == true
        return base.copy(
            paper = paper,
            orientation = Orientation.AUTO,
            color = if (wantsGray) ColorMode.GRAY else ColorMode.COLOR,
            qualityId = modeId,
            scaling = Scaling.ACTUAL,   // pages already match the sheet and our advertised margins
            pagesPerSheet = 1,
            copies = copies.coerceAtLeast(1),
            pageRange = "",
            pageSelection = PageSelection.ALL,
            reverse = false,
            extraMarginPt = 0f,
            // What the framework asked for; normalized() drops either one if this paper / paper type / quality cannot do it.
            duplex = duplex,
            borderless = borderless,
        ).normalized(profile, Pin.QUALITY)
    }

    private fun nearestPaper(size: Pair<Float, Float>?, among: List<Paper>): Paper {
        if (size == null) return among.firstOrNull { it.id == "A4" } ?: among.first()
        val s = minOf(size.first, size.second); val l = maxOf(size.first, size.second)
        return among.minBy { kotlin.math.abs(it.widthPt - s) + kotlin.math.abs(it.heightPt - l) }
    }

    private inner class DeskjetDiscoverySession : PrinterDiscoverySession() {

        private val printerId: PrinterId by lazy { generatePrinterId(PRINTER_LOCAL_ID) }
        private val main = Handler(Looper.getMainLooper())
        private var tracking: Job? = null

        override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
            publishPrinter()
            tracking?.cancel()
            tracking = scope.launch {
                kotlinx.coroutines.flow.merge(usb.state, app.printerHub.active).collect { publishPrinter() }
            }
        }

        override fun onStopPrinterDiscovery() { /* tracking continues while the system tracks state */ }
        override fun onValidatePrinters(printerIds: MutableList<PrinterId>) = publishPrinter()
        override fun onStartPrinterStateTracking(printerId: PrinterId) = publishPrinter()
        override fun onStopPrinterStateTracking(printerId: PrinterId) {}
        override fun onDestroy() { tracking?.cancel() }

        private fun publishPrinter() { main.post {
            val active = app.printerHub.active.value
            // "Attached" counts as available: the first job simply triggers the one-time USB dialog.
            val available = active?.connected == true || usb.attached.value || (active?.transport == com.mmetem55.prytinq.printer.Transport.WIFI)
            val status = if (available) PrinterInfo.STATUS_IDLE else PrinterInfo.STATUS_UNAVAILABLE
            val profile: PrinterProfile = active?.profile
                ?: HpCatalog.profile(app.settingsStore.lastProfileId) ?: HpCatalog.defaultProfile
            val name = active?.name ?: getString(R.string.printer_service_label)

            val capabilities = PrinterCapabilitiesInfo.Builder(printerId).apply {
                val papers = Paper.all.filter { profile.supports(it) }.ifEmpty { listOf(Paper.A4) }
                papers.forEach { p ->
                    val ms = PrintAttributes.MediaSize(
                        "hp-${p.id}", p.label,
                        (p.widthPt / 72f * 1000f).toInt(), (p.heightPt / 72f * 1000f).toInt(),
                    )
                    addMediaSize(ms, p.id == "A4" || (papers.none { it.id == "A4" } && p == papers.first()))
                }
                // Borderless is offered as extra sheet entries, and only for sheets this model can print borderless on some paper type.
                if (profile.hasBorderless) papers.filter { p -> profile.media.any { md -> profile.modes.any { m -> profile.canBorderless(p, md.id, m.id) } } }.forEach { p ->
                    addMediaSize(
                        PrintAttributes.MediaSize(
                            "hp-${p.id}$BORDERLESS_SUFFIX", "${p.label} · ${getString(R.string.printopt_set_borderless)}",
                            (p.widthPt / 72f * 1000f).toInt(), (p.heightPt / 72f * 1000f).toInt(),
                        ), false,
                    )
                }
                if (profile.hasDuplex) setDuplexModes(
                    PrintAttributes.DUPLEX_MODE_NONE or PrintAttributes.DUPLEX_MODE_LONG_EDGE or PrintAttributes.DUPLEX_MODE_SHORT_EDGE,
                    PrintAttributes.DUPLEX_MODE_NONE,
                )
                val defMode = profile.defaultMode()
                profile.modes.forEach { m ->
                    addResolution(PrintAttributes.Resolution(m.id, Labels.quality(this@PrytinqPrintService, m), m.hres, m.vres), m.id == defMode.id)
                }
                val gray = profile.colorModes.any { it != ColorMode.COLOR }
                val color = ColorMode.COLOR in profile.colorModes
                setColorModes(
                    (if (color) PrintAttributes.COLOR_MODE_COLOR else 0) or (if (gray) PrintAttributes.COLOR_MODE_MONOCHROME else 0),
                    if (color) PrintAttributes.COLOR_MODE_COLOR else PrintAttributes.COLOR_MODE_MONOCHROME,
                )
                // Exactly the strip the print head cannot reach; apps then keep content out of it.
                setMinMargins(
                    PrintAttributes.Margins(
                        (profile.marginLeft / 72f * 1000f).toInt(), (profile.marginTop / 72f * 1000f).toInt(),
                        (profile.marginRight / 72f * 1000f).toInt(), (profile.marginBottom / 72f * 1000f).toInt(),
                    )
                )
            }.build()

            val info = PrinterInfo.Builder(printerId, name, status).setCapabilities(capabilities).build()
            addPrinters(listOf(info))
        } }
    }

    private companion object {
        const val PRINTER_LOCAL_ID = "hp-inkjet-usb"
        const val BORDERLESS_SUFFIX = "-bl"
    }
}
