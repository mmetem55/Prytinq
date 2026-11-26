package com.mmetem55.prytinq.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mmetem55.prytinq.HpPrintApplication
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.scan.ScanCaps
import com.mmetem55.prytinq.scan.ScanColor
import com.mmetem55.prytinq.scan.ScanException
import com.mmetem55.prytinq.scan.export.ScanExport
import com.mmetem55.prytinq.scan.export.bmp
import com.mmetem55.prytinq.scan.ScanLog
import com.mmetem55.prytinq.scan.ScanPaper
import com.mmetem55.prytinq.scan.ScanRequest
import com.mmetem55.prytinq.scan.ScanSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class ScanViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as HpPrintApplication
    private val hub = app.printerHub
    private val dir = File(application.cacheDir, "scans").apply { mkdirs() }
    private val outDir = File(application.cacheDir, "scan_out").apply { mkdirs() }

    private val _ui = MutableStateFlow(ScanUi())
    val ui: StateFlow<ScanUi> = _ui.asStateFlow()

    private val sendPrefs = application.getSharedPreferences("prytinq_scan_send", android.content.Context.MODE_PRIVATE)
    private val _send = MutableStateFlow(loadSend())
    val send: StateFlow<ScanSendSettings> = _send.asStateFlow()

    /** Finished scans the user wants as a mail draft; the activity turns each into an e-mail intent. */
    private val _emailRequests = MutableSharedFlow<List<ScanOutput>>(extraBufferCapacity = 2)
    val emailRequests: SharedFlow<List<ScanOutput>> = _emailRequests.asSharedFlow()

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toasts: SharedFlow<String> = _toasts.asSharedFlow()

    private val cancelFlag = AtomicBoolean(false)

    init {
        // The printer may be plugged in (or found on Wi-Fi) after the screen was opened: look for its scanner then.
        viewModelScope.launch {
            hub.active.map { it?.connected == true }.distinctUntilChanged().collect { ok ->
                val u = _ui.value
                if (ok && u.mode != null && u.caps == null && !u.probing && !u.scanning) probe()
            }
        }
    }

    private fun str(id: Int, vararg a: Any) = getApplication<Application>().getString(id, *a)

    fun open(mode: ScanMode) {
        clearFiles()
        val fmt = ScanFormat.forMode(mode).first()
        _ui.value = ScanUi(mode = mode, format = fmt, dpi = if (mode == ScanMode.PHOTO) 300 else 200)
        probe()
    }

    fun close() {
        cancelFlag.set(true)
        clearFiles()
        _ui.value = ScanUi()
    }

    private fun clearFiles() {
        dir.listFiles()?.forEach { it.delete() }
        outDir.listFiles()?.forEach { it.delete() }
    }

    /** Finds the scanner of the active printer and its abilities. */
    fun probe() {
        val mode = _ui.value.mode ?: return
        if (hub.active.value?.connected != true) {
            _ui.update { it.copy(probing = false, caps = null, error = null, unsupported = false) }
            return
        }
        if (!hub.scanSupported()) {
            _ui.update { it.copy(probing = false, caps = null, unsupported = true, error = null) }
            return
        }
        _ui.update { it.copy(probing = true, error = null, unsupported = false) }
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { hub.scanner() } }
            if (_ui.value.mode != mode) return@launch
            r.fold(
                onSuccess = { (_, caps) -> _ui.update { applyCaps(it.copy(probing = false, caps = caps, unsupported = false, error = null), caps) } },
                onFailure = { e ->
                    val unsupported = (e as? ScanException)?.code == ScanException.Code.UNSUPPORTED
                    _ui.update { it.copy(probing = false, caps = null, unsupported = unsupported, error = if (unsupported) null else message(e)) }
                },
            )
        }
    }

    /** Snaps the chosen options to what the scanner really offers. */
    private fun dpiChoicesFor(caps: ScanCaps, all: List<Int>): List<Int> {
        val top = if (caps.sources.any { it.source != ScanSource.PLATEN }) 1200 else 600
        return all.filter { it in 75..top }.ifEmpty { listOf(all.filter { it <= top }.maxOrNull() ?: 300) }
    }

    private fun applyCaps(u: ScanUi, caps: ScanCaps): ScanUi {
        val source = if (caps.caps(u.source) != null) u.source else caps.sources.first().source
        val c = caps.caps(source)!!
        val dpis = dpiChoicesFor(caps, c.resolutions)
        val dpi = if (u.dpi in dpis) u.dpi else dpis.minByOrNull { Math.abs(it - u.dpi) } ?: 300
        val color = if (u.color in c.colors) u.color else c.colors.first()
        return u.copy(source = source, dpi = dpi, color = color)
    }

    /**
     * Resolutions offered: up to 600 dpi, and up to 1200 dpi only on office-class scanners (the ones with a document feeder); a small flatbed such as a
     * Deskjet cannot deliver 1200 dpi reliably.
     */
    fun dpiChoices(all: List<Int>): List<Int> {
        val caps = _ui.value.caps
        val top = if (caps != null && caps.sources.any { it.source != ScanSource.PLATEN }) 1200 else 600
        return all.filter { it in 75..top }.ifEmpty { listOf(all.filter { it <= top }.maxOrNull() ?: 300) }
    }

    fun setSource(s: ScanSource) = _ui.update { u -> u.caps?.let { applyCaps(u.copy(source = s), it) } ?: u.copy(source = s) }
    fun setColor(c: ScanColor) = _ui.update { it.copy(color = c) }
    fun setDpi(d: Int) = _ui.update { it.copy(dpi = d) }
    fun setPaper(id: String) = _ui.update { it.copy(paperId = id) }
    fun setFormat(f: ScanFormat) = _ui.update { it.copy(format = f) }
    fun showLog(v: Boolean) = _ui.update { it.copy(showLog = v) }
    fun dismissError() = _ui.update { it.copy(error = null) }

    fun dismissOcr() = _ui.update { it.copy(ocrText = null) }

    /** Reads the text off the scanned pages (offline) and shows it. */
    fun recognizeText() {
        val u = _ui.value
        if (u.pages.isEmpty() || u.ocrBusy) return
        _ui.update { it.copy(ocrBusy = true) }
        viewModelScope.launch {
            val lang = com.mmetem55.prytinq.scan.Ocr.languageFor(com.mmetem55.prytinq.LocaleHelper.saved(app).ifBlank { java.util.Locale.getDefault().language })
            val text = withContext(Dispatchers.IO) {
                runCatching { com.mmetem55.prytinq.scan.Ocr.recognize(app, u.pages.map { it.file }, lang) }.getOrNull()
            }
            if (text == null) _toasts.tryEmit(str(R.string.scan_ocr_failed))
            else if (text.isBlank()) _toasts.tryEmit(str(R.string.scan_ocr_empty))
            _ui.update { it.copy(ocrBusy = false, ocrText = text?.takeIf { t -> t.isNotBlank() }) }
        }
    }

    fun cancelScan() { cancelFlag.set(true) }

    fun scan() {
        val u = _ui.value
        val caps = u.caps ?: return
        if (u.scanning) return
        val src = caps.caps(u.source) ?: return
        val paper = ScanPaper.byId(u.paperId)
        val w = if (paper === ScanPaper.AUTO) src.maxWidth else minOf(paper.width300, src.maxWidth)
        val h = if (paper === ScanPaper.AUTO) src.maxHeight else minOf(paper.height300, src.maxHeight)
        val req = ScanRequest(u.source, u.color, u.dpi, w, h)
        cancelFlag.set(false)
        ScanLog.add("--- scan: $req")
        _ui.update { it.copy(scanning = true, error = null, status = str(R.string.scan_status_scanning)) }
        viewModelScope.launch {
            val batch = ArrayList<ScanPage>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val (backend, _) = hub.scanner()
                    var count = 0
                    batch.clear()
                    backend.scan(req, { cancelFlag.get() }, { st -> _ui.update { it.copy(status = if (st == "scanning") str(R.string.scan_status_scanning) else st) } }) { jpeg ->
                        val info = ScanExport.inspect(jpeg, u.dpi) ?: throw ScanException(ScanException.Code.FAILED, "the scanner did not send a JPEG image")
                        val id = System.nanoTime()
                        val f = File(dir, "p$id.jpg")
                        f.writeBytes(jpeg)
                        count++
                        val page = ScanPage(id, f, info.width, info.height, u.dpi)
                        batch.add(page)
                        _ui.update { it.copy(pages = it.pages + page, status = str(R.string.scan_status_pages, count)) }
                    }
                }
            }
            val compatTarget = com.mmetem55.prytinq.report.ReportTarget.of(hub.active.value)
            result.onSuccess { com.mmetem55.prytinq.report.ReportStore.offer(compatTarget, com.mmetem55.prytinq.report.ReportFunction.SCAN, true) }
            result.onFailure { e ->
                if ((e as? ScanException)?.code != ScanException.Code.CANCELLED)
                    com.mmetem55.prytinq.report.ReportStore.offer(compatTarget, com.mmetem55.prytinq.report.ReportFunction.SCAN, false, message(e))
                ScanLog.add("scan failed: $e")
                if ((e as? ScanException)?.code == ScanException.Code.UNSUPPORTED || (e as? ScanException)?.code == ScanException.Code.FAILED) hub.forgetScanner()
                if ((e as? ScanException)?.code != ScanException.Code.CANCELLED) _ui.update { it.copy(error = message(e)) }
            }
            _ui.update { it.copy(scanning = false, status = null) }
            if (result.isSuccess && batch.isNotEmpty() && !cancelFlag.get()) autoDeliver(u, batch.toList())
        }
    }

    private fun message(e: Throwable): String = when ((e as? ScanException)?.code) {
        ScanException.Code.BUSY -> str(R.string.scan_err_busy)
        ScanException.Code.NO_DOCS -> str(R.string.scan_err_no_docs)
        ScanException.Code.UNSUPPORTED -> str(R.string.scan_err_unsupported)
        ScanException.Code.JAM -> str(R.string.scan_err_jam)
        ScanException.Code.COVER_OPEN -> str(R.string.scan_err_cover)
        else -> str(R.string.scan_err_failed, e.message ?: e.javaClass.simpleName)
    }

    fun removePage(id: Long) {
        _ui.value.pages.firstOrNull { it.id == id }?.file?.delete()
        _ui.update { u -> u.copy(pages = u.pages.filterNot { it.id == id }) }
    }

    fun rotatePage(id: Long) {
        val page = _ui.value.pages.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    if (page.width.toLong() * page.height > 60_000_000L) error("too large")
                    val src = BitmapFactory.decodeFile(page.file.path) ?: error("decode")
                    val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(90f) }, true)
                    if (rotated !== src) src.recycle()
                    page.file.outputStream().use { rotated.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    val w = rotated.width; val h = rotated.height
                    rotated.recycle()
                    w to h
                }.getOrNull()
            }
            if (ok == null) { _toasts.tryEmit(str(R.string.scan_err_rotate)); return@launch }
            _ui.update { u -> u.copy(pages = u.pages.map { if (it.id == id) it.copy(width = ok.first, height = ok.second) else it }) }
        }
    }

    /** Trims the near-white margin around the page (pixels darker than the paper decide the new edges). */
    fun cropPage(id: Long) {
        val page = _ui.value.pages.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            val size = withContext(Dispatchers.IO) {
                runCatching {
                    if (page.width.toLong() * page.height > 60_000_000L) error("too large")
                    val src = BitmapFactory.decodeFile(page.file.path) ?: error("decode")
                    val box = contentBounds(src)
                    if (box == null) { src.recycle(); return@runCatching null }
                    val out = Bitmap.createBitmap(src, box.left, box.top, box.width(), box.height())
                    if (out !== src) src.recycle()
                    page.file.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    val w = out.width; val h = out.height
                    out.recycle()
                    w to h
                }.getOrNull()
            }
            if (size == null) { _toasts.tryEmit(str(R.string.scan_crop_none)); return@launch }
            _ui.update { u -> u.copy(pages = u.pages.map { if (it.id == id) it.copy(width = size.first, height = size.second) else it }) }
        }
    }

    /** Bounding box of everything darker than the paper, with a small margin; null when the page is blank or already full. */
    private fun contentBounds(b: Bitmap): android.graphics.Rect? {
        val step = maxOf(1, minOf(b.width, b.height) / 400)
        val px = IntArray(b.width)
        var l = b.width; var t = b.height; var r = -1; var bt = -1
        var y = 0
        while (y < b.height) {
            b.getPixels(px, 0, b.width, 0, y, b.width, 1)
            var x = 0
            while (x < b.width) {
                val c = px[x]
                val lum = ((c shr 16 and 0xFF) * 3 + (c shr 8 and 0xFF) * 6 + (c and 0xFF)) / 10
                if (lum < 225) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > bt) bt = y }
                x += step
            }
            y += step
        }
        if (r < 0) return null
        val pad = 12 * step
        val rect = android.graphics.Rect(maxOf(0, l - pad), maxOf(0, t - pad), minOf(b.width, r + pad), minOf(b.height, bt + pad))
        val gained = 1.0 - rect.width().toDouble() * rect.height() / (b.width.toDouble() * b.height)
        return if (gained < 0.03 || rect.width() < 40 || rect.height() < 40) null else rect
    }

    // ---- results ----------------------------------------------------------------------------

    private fun stamp() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    /** Builds the files for the chosen format (one file, or one per page for images). Blocking. */
    private fun build(u: ScanUi, format: ScanFormat = u.format): List<ScanOutput> {
        val base = "Prytinq-" + (if (u.mode == ScanMode.PHOTO) "Photo" else "Scan") + "-" + stamp()
        val pages = u.pages
        val out = ArrayList<ScanOutput>()
        when (format) {
            ScanFormat.PDF -> {
                val f = File(outDir, "$base.pdf")
                f.outputStream().buffered().use { ScanExport.pdf(pages.map { it.file.readBytes() }, pages.map { it.dpi }, it) }
                out += ScanOutput(f.name, format.mime, f)
            }
            ScanFormat.DOCX -> {
                val f = File(outDir, "$base.docx")
                f.outputStream().buffered().use { ScanExport.docx(pages.map { it.file.readBytes() }, pages.map { it.dpi }, it) }
                out += ScanOutput(f.name, format.mime, f)
            }
            ScanFormat.ODT -> {
                val f = File(outDir, "$base.odt")
                f.outputStream().buffered().use { ScanExport.odt(pages.map { it.file.readBytes() }, pages.map { it.dpi }, it) }
                out += ScanOutput(f.name, format.mime, f)
            }
            ScanFormat.RTF -> {
                val f = File(outDir, "$base.rtf")
                f.outputStream().buffered().use { ScanExport.rtf(pages.map { it.file.readBytes() }, pages.map { it.dpi }, it) }
                out += ScanOutput(f.name, format.mime, f)
            }
            ScanFormat.JPG, ScanFormat.PNG, ScanFormat.WEBP, ScanFormat.BMP -> pages.forEachIndexed { i, p ->
                val suffix = if (pages.size > 1) "-${i + 1}" else ""
                val f = File(outDir, "$base$suffix.${format.ext}")
                if (format == ScanFormat.JPG) p.file.copyTo(f, overwrite = true)
                else {
                    val bmp = BitmapFactory.decodeFile(p.file.path) ?: error("decode")
                    f.outputStream().buffered().use {
                        when (format) {
                            ScanFormat.PNG -> bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                            ScanFormat.WEBP ->
                                if (android.os.Build.VERSION.SDK_INT >= 30) bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, 92, it)
                                else @Suppress("DEPRECATION") bmp.compress(Bitmap.CompressFormat.WEBP, 92, it)
                            else -> ScanExport.bmp(bmp, it)
                        }
                    }
                    bmp.recycle()
                }
                out += ScanOutput(f.name, format.mime, f)
            }
        }
        return out
    }

    /** Builds the output files, then hands them to [then] on the main thread. */
    fun prepare(format: ScanFormat? = null, then: (List<ScanOutput>) -> Unit) {
        val u = _ui.value
        if (u.pages.isEmpty() || u.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                outDir.listFiles()?.forEach { it.delete() }
                runCatching { build(u, format ?: u.format) }
            }
            _ui.update { it.copy(busy = false) }
            r.fold(onSuccess = then, onFailure = { _toasts.tryEmit(str(R.string.scan_err_export, it.message ?: it.javaClass.simpleName)) })
        }
    }

    fun uriFor(o: ScanOutput): Uri =
        FileProvider.getUriForFile(getApplication(), getApplication<Application>().packageName + ".files", o.file)

    private fun copyToTree(cr: android.content.ContentResolver, tree: Uri, outputs: List<ScanOutput>) {
        val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
        for (o in outputs) {
            val doc = android.provider.DocumentsContract.createDocument(cr, parent, o.mime, o.name) ?: error("create")
            cr.openOutputStream(doc, "w")!!.use { s -> o.file.inputStream().use { it.copyTo(s) } }
        }
    }

    // ---- send / auto-save --------------------------------------------------------------------

    private fun loadSend(): ScanSendSettings = ScanSendSettings(
        auto = runCatching { ScanAuto.valueOf(sendPrefs.getString("auto", "OFF")!!) }.getOrDefault(ScanAuto.OFF),
        folder = sendPrefs.getString("folder", null),
        folderName = sendPrefs.getString("folderName", null),
        emailTo = sendPrefs.getString("emailTo", "") ?: "",
    )

    private fun saveSend(s: ScanSendSettings) {
        _send.value = s
        sendPrefs.edit().putString("auto", s.auto.name).putString("folder", s.folder).putString("folderName", s.folderName).putString("emailTo", s.emailTo).apply()
    }

    fun setAuto(a: ScanAuto) = saveSend(_send.value.copy(auto = a))
    fun setEmailTo(v: String) = saveSend(_send.value.copy(emailTo = v.trim()))

    /** Remembers the picked folder and keeps read/write access to it across restarts. */
    fun setAutoFolder(tree: Uri) {
        val cr = getApplication<Application>().contentResolver
        runCatching { cr.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        _send.value.folder?.let { old -> if (old != tree.toString()) runCatching { cr.releasePersistableUriPermission(Uri.parse(old), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching {
                    val doc = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
                    cr.query(doc, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull()
            }
            saveSend(_send.value.copy(folder = tree.toString(), folderName = name ?: tree.lastPathSegment))
        }
    }

    fun clearAutoFolder() {
        val cr = getApplication<Application>().contentResolver
        _send.value.folder?.let { runCatching { cr.releasePersistableUriPermission(Uri.parse(it), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        val s = _send.value
        saveSend(s.copy(folder = null, folderName = null, auto = if (s.auto == ScanAuto.SAVE) ScanAuto.OFF else s.auto))
    }

    /** After a scan job: save its pages to the chosen folder or hand them to a mail draft, as set by the user. */
    private suspend fun autoDeliver(u: ScanUi, batch: List<ScanPage>) {
        val s = _send.value
        if (s.auto == ScanAuto.OFF) return
        val folder = s.folder?.let { Uri.parse(it) }
        if (s.auto == ScanAuto.SAVE && folder == null) return
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val outs = build(u.copy(pages = batch), u.format)
                if (s.auto == ScanAuto.SAVE) copyToTree(getApplication<Application>().contentResolver, folder!!, outs)
                outs
            }
        }
        r.fold(
            onSuccess = { outs ->
                if (s.auto == ScanAuto.SAVE) _toasts.tryEmit(str(R.string.scansend_auto_saved, s.folderName ?: "")) else _emailRequests.tryEmit(outs)
            },
            onFailure = { _toasts.tryEmit(str(R.string.scansend_auto_failed)) },
        )
    }

    /** Copies [outputs] to the SAF document [target] (one file) or into the picked folder [target] (several). */
    fun saveTo(outputs: List<ScanOutput>, target: Uri, isFolder: Boolean) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val cr = getApplication<Application>().contentResolver
                    if (!isFolder) {
                        cr.openOutputStream(target, "w")!!.use { o -> outputs.first().file.inputStream().use { it.copyTo(o) } }
                    } else {
                        copyToTree(cr, target, outputs)
                    }
                }.isSuccess
            }
            _toasts.tryEmit(if (ok) str(R.string.scan_saved) else str(R.string.scan_err_save))
        }
    }
}
