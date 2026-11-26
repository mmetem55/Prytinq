package com.mmetem55.prytinq.print

import com.mmetem55.prytinq.print.render.JobCancelledException
import com.mmetem55.prytinq.print.render.JobRenderer
import com.mmetem55.prytinq.print.render.PageSource
import android.content.Context
import android.os.PowerManager
import com.mmetem55.prytinq.driver.hp.HpCatalog
import com.mmetem55.prytinq.printer.PrinterProfile
import com.mmetem55.prytinq.transport.usb.UsbPrinterManager
import java.io.File
import java.util.UUID

/** Coarse stages of one job, reported with a 0..1 fraction. */
enum class JobStage { RENDERING, CONNECTING, SENDING }

/**
 * The one place that turns "pages + settings" into a physical print: render to a temp file (flat memory, and the printer receives one uninterrupted
 * stream), make sure the USB link is up, stream it [PrintSettings.copies] times, clean up.
 */
class PrintEngine(private val context: Context, val usb: UsbPrinterManager, val hub: com.mmetem55.prytinq.printer.PrinterHub) {

    private val jobDir = File(context.cacheDir, "jobs").apply { mkdirs() }

    /** Connected printer's profile; else the attached (not yet permitted) one; else the common Pyramid default. */
    fun currentProfile(): PrinterProfile =
        hub.active.value?.profile
            ?: (usb.state.value as? UsbPrinterManager.State.Connected)?.info?.identity?.profile
            ?: runCatching { usb.findPrinter()?.let { HpCatalog.identify(it).profile } }.getOrNull()
            ?: HpCatalog.defaultProfile

    /**
     * Blocking; call from a worker thread. Throws [JobCancelledException] when [cancelled] fires, otherwise any rendering / USB failure as an exception with
     * a readable message.
     */
    fun print(
        source: PageSource,
        settings: PrintSettings,
        cancelled: () -> Boolean = { false },
        onStage: (JobStage, Float) -> Unit = { _, _ -> },
        onNeedsAttention: (String) -> Unit = {},
    ) {
        val target = hub.currentTarget()
        when (target) {
            is com.mmetem55.prytinq.printer.PrintTarget.Ipp -> printIpp(target, source, settings, cancelled, onStage)
            is com.mmetem55.prytinq.printer.PrintTarget.EscprUsb ->
                printHp(source, settings, cancelled, onStage, onNeedsAttention, escpr = target.model ?: throw java.io.IOException("epson_model_unsupported"))
            is com.mmetem55.prytinq.printer.PrintTarget.EscprNet ->
                printHp(source, settings, cancelled, onStage, onNeedsAttention, escpr = target.model ?: throw java.io.IOException("epson_model_unsupported"), netDest = target.host to target.port)
            is com.mmetem55.prytinq.printer.PrintTarget.Bluetooth ->
                printHp(source, settings, cancelled, onStage, onNeedsAttention, escpr = target.model, btAddress = target.address, hpStream = target.hp)
            is com.mmetem55.prytinq.printer.PrintTarget.HpNet ->
                printHp(source, settings, cancelled, onStage, onNeedsAttention, netDest = target.host to target.port, hpStream = true)
            is com.mmetem55.prytinq.printer.PrintTarget.Gutenprint ->
                printHp(source, settings, cancelled, onStage, onNeedsAttention, gp = target.model,
                    netDest = target.host?.let { it to target.port }, bjnp = target.bjnp, btAddress = target.bt)
            else -> printHp(source, settings, cancelled, onStage, onNeedsAttention)
        }
    }

    /** IPP path (network printers and IPP-over-USB): render PWG raster, then one Print-Job per sheet set. */
    private fun printIpp(
        target: com.mmetem55.prytinq.printer.PrintTarget.Ipp,
        source: PageSource,
        settings: PrintSettings,
        cancelled: () -> Boolean,
        onStage: (JobStage, Float) -> Unit,
    ) {
        val wake = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "prytinq:job")
        wake.acquire(30 * 60 * 1000L)
        val file = File(jobDir, UUID.randomUUID().toString() + ".pwg")
        try {
            onStage(JobStage.CONNECTING, 0f)
            val caps = hub.refreshCaps(target.id) ?: throw java.io.IOException("printer_unavailable")
            val format = caps.rasterFormat ?: throw java.io.IOException("no_raster_support")
            val profile = com.mmetem55.prytinq.driver.ipp.IppProfiles.profileFor(caps)
            val renderer = JobRenderer(source, settings, profile)
            onStage(JobStage.RENDERING, 0f)
            renderer.renderToPwg(file, cancelled) { done, total -> onStage(JobStage.RENDERING, done.toFloat() / total) }
            if (cancelled()) throw JobCancelledException()

            val opts = com.mmetem55.prytinq.driver.ipp.IppProfiles.jobOptions(renderer.settings, profile, caps)
            val client = hub.client(hub.ippTarget(target.id) ?: throw java.io.IOException("printer_unavailable"))
            val repeats = if (caps.copiesMax > 1) 1 else renderer.settings.copies
            repeat(repeats) { n ->
                onStage(JobStage.SENDING, n.toFloat() / repeats)
                java.io.FileInputStream(file).use { input ->
                    client.printJob("Prytinq", format, opts, input, file.length(), cancelled) { sent ->
                        onStage(JobStage.SENDING, (n + sent.toFloat() / file.length()) / repeats)
                    }
                }
            }
        } finally {
            file.delete()
            if (wake.isHeld) wake.release()
        }
    }

    private fun printHp(
        source: PageSource,
        settings: PrintSettings,
        cancelled: () -> Boolean,
        onStage: (JobStage, Float) -> Unit,
        onNeedsAttention: (String) -> Unit,
        escpr: com.mmetem55.prytinq.driver.epson.EscprModel? = null,
        netDest: Pair<String, Int>? = null,
        btAddress: String? = null,
        /** HP PCL stream to a non-USB destination (Wi-Fi 9100 or Bluetooth). */
        hpStream: Boolean = false,
        gp: com.mmetem55.prytinq.driver.gutenprint.GpModel? = null,
        bjnp: Boolean = false,
    ) {
        val wake = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "prytinq:job")
        wake.acquire(30 * 60 * 1000L)
        val file = File(jobDir, UUID.randomUUID().toString() + ".prn")
        try {
            val renderer = JobRenderer(source, settings, currentProfile())
            onStage(JobStage.RENDERING, 0f)
            val progress = { done: Int, total: Int -> onStage(JobStage.RENDERING, done.toFloat() / total) }
            when {
                gp != null -> {
                    com.mmetem55.prytinq.driver.gutenprint.GutenprintData.ensure(context)
                    val ppd = com.mmetem55.prytinq.driver.gutenprint.GutenprintData.writePpd(context, gp.driver, gp.defaultSize).absolutePath
                    renderer.renderToGutenprint(file, gp, ppd, cancelled, progress)
                }
                escpr != null -> renderer.renderToEscpr(file, escpr, cancelled, progress)
                btAddress != null && !hpStream -> renderer.renderToEscpos(file, cancelled, progress)
                else -> renderer.renderToFile(file, cancelled, progress)
            }
            if (cancelled()) throw JobCancelledException()

            onStage(JobStage.CONNECTING, 0f)
            if (netDest == null && btAddress == null && usb.state.value !is UsbPrinterManager.State.Connected) {
                onNeedsAttention("printer_offline")
                if (!usb.awaitConnected(90_000, cancelled)) {
                    if (cancelled()) throw JobCancelledException()
                    throw java.io.IOException("printer_unavailable")
                }
            }

            onStage(JobStage.SENDING, 0f)
            try {
                if (netDest != null && bjnp) {
                    com.mmetem55.prytinq.transport.net.Bjnp.send(netDest.first, file, renderer.settings.copies, cancelled) { sent, total ->
                        onStage(JobStage.SENDING, if (total > 0) sent.toFloat() / total else 1f)
                    }
                } else if (netDest != null) {
                    com.mmetem55.prytinq.transport.net.StreamSender.send(netDest.first, netDest.second, file, renderer.settings.copies, cancelled) { sent, total ->
                        onStage(JobStage.SENDING, if (total > 0) sent.toFloat() / total else 1f)
                    }
                } else if (btAddress != null) {
                    hub.bluetooth.send(btAddress, file, renderer.settings.copies, cancelled, { sent, total ->
                        onStage(JobStage.SENDING, if (total > 0) sent.toFloat() / total else 1f)
                    }, escpos = escpr == null && gp == null && !hpStream)
                } else usb.sendFile(file, renderer.settings.copies, cancelled) { sent, total ->
                    onStage(JobStage.SENDING, if (total > 0) sent.toFloat() / total else 1f)
                }
            } catch (t: Throwable) {
                // The stream was cut at an arbitrary byte: flush the printer's parser so the next job is not eaten.
                if (escpr == null && gp == null && btAddress == null && netDest == null) usb.sendAbortSequence()
                throw t
            }
        } finally {
            file.delete()
            if (wake.isHeld) wake.release()
        }
    }
}
