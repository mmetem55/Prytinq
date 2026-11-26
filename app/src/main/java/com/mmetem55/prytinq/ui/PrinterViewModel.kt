package com.mmetem55.prytinq.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mmetem55.prytinq.HpPrintApplication
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.print.render.CompositePageSource
import com.mmetem55.prytinq.print.DocumentImporter
import com.mmetem55.prytinq.print.ImportedDoc
import com.mmetem55.prytinq.print.render.JobCancelledException
import com.mmetem55.prytinq.print.render.JobRenderer
import com.mmetem55.prytinq.print.JobStage
import com.mmetem55.prytinq.print.queue.PrintQueueService
import com.mmetem55.prytinq.print.queue.QueueStatus
import com.mmetem55.prytinq.print.queue.QueuedJob
import com.mmetem55.prytinq.print.render.PageSource
import com.mmetem55.prytinq.print.render.PdfPageSource
import com.mmetem55.prytinq.print.PrintSettings
import com.mmetem55.prytinq.print.render.TestPage
import com.mmetem55.prytinq.print.Pin
import com.mmetem55.prytinq.driver.hp.HpMaintenance
import com.mmetem55.prytinq.driver.hp.HpCatalog
import com.mmetem55.prytinq.printer.PrinterProfile
import com.mmetem55.prytinq.driver.hp.PrinterStatus
import com.mmetem55.prytinq.transport.usb.UsbPrinterManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import com.mmetem55.prytinq.print.ink.estimateInk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Most files taken from one "Share" / "Open with" at once. */
private const val MAX_SHARED_FILES = 30

class PrinterViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as HpPrintApplication
    private val usb: UsbPrinterManager = app.usbPrinterManager
    private val engine = app.printEngine
    private val store = app.settingsStore

    private val hub = app.printerHub

    val connectionState: StateFlow<UsbPrinterManager.State> = usb.state
    val attached: StateFlow<Boolean> = usb.attached

    /** The printer in use (HP over USB, IPP over USB or a Wi-Fi printer), whatever its brand. */
    val active: StateFlow<com.mmetem55.prytinq.printer.ActivePrinter?> = hub.active
    val selectedPrinter: StateFlow<String?> = hub.selected
    val networkPrinters: StateFlow<List<com.mmetem55.prytinq.transport.net.NetworkPrinter>> = hub.network.printers
    val searching: StateFlow<Boolean> = hub.network.searching

    /** Ink levels / printer condition: HP device-id status over USB, or IPP marker levels. */
    val printerStatus: StateFlow<PrinterStatus?> = hub.active
        .map { it?.status }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun profileOf(a: com.mmetem55.prytinq.printer.ActivePrinter?): PrinterProfile =
        a?.profile ?: HpCatalog.profile(store.lastProfileId) ?: HpCatalog.defaultProfile

    /** Options (papers, qualities, paper types, colors) of the active printer, else the last HP one used. */
    val profile: StateFlow<PrinterProfile> = hub.active
        .map { profileOf(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, profileOf(hub.active.value))

    val btPrinters: StateFlow<List<com.mmetem55.prytinq.transport.bluetooth.BtPrinter>> = hub.bluetooth.printers
    fun btRefresh() = hub.bluetooth.refresh()
    fun btAllPaired() = hub.bluetooth.allPaired()
    fun btPermitted() = hub.bluetooth.hasPermission()
    fun btPick(p: com.mmetem55.prytinq.transport.bluetooth.BtPrinter) { hub.bluetooth.pick(p); hub.select(p.id); btCheckStatus(p.address) }
    /** Asks a Bluetooth printer for its ESC/POS status in the background; the result shows on its row (BtStatusBoard). */
    fun btCheckStatus(address: String) { Thread { hub.bluetooth.probe(address) }.apply { isDaemon = true }.start() }
    fun btForget(address: String) { hub.bluetooth.forget(address); if (hub.selected.value == "bt:$address") hub.select(null) }

    fun scanSupported(a: com.mmetem55.prytinq.printer.ActivePrinter) = hub.scanSupported(a)
    fun selectPrinter(id: String?) = hub.select(id)
    fun startDiscovery() = hub.network.startDiscovery()
    /** Tap on the search indicator: search again for another 20 s. */
    fun rescan() { hub.network.stopDiscovery(); hub.network.startDiscovery() }
    fun stopDiscovery() = hub.network.stopDiscovery()
    fun forgetPrinter(id: String) { hub.network.forget(id); if (hub.selected.value == id) hub.select(null) }

    /** Looks for an IPP printer at [address] ("192.168.1.20" or "host:631"), saves and selects it. */
    fun addPrinterByAddress(address: String, onResult: (Boolean) -> Unit = {}) {
        val host = address.trim().substringBefore(':').trim()
        val port = address.trim().substringAfter(':', "").toIntOrNull()
        if (host.isBlank()) { onResult(false); return }
        viewModelScope.launch {
            val p = withContext(Dispatchers.IO) { runCatching { hub.network.probe(host, port) }.getOrNull() }
            if (p != null) { hub.network.save(p); hub.select(p.id); _messages.tryEmit(UiMessage(R.string.toast_printer_added, p.name)) }
            else _messages.tryEmit(UiMessage(R.string.toast_printer_not_found, host))
            onResult(p != null)
        }
    }

    private val _cleaning = MutableStateFlow(CleaningState())
    val cleaning: StateFlow<CleaningState> = _cleaning.asStateFlow()

    private val refreshing = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Ink refresh button: extra taps while a refresh is running are ignored instead of queueing up USB requests. */
    fun refreshStatus() {
        if (!refreshing.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val a = hub.active.value
                    runCatching { if (a?.isHpUsb == true) usb.refreshStatus() else if (a != null && hub.refreshInk()) null else if (a != null) hub.refreshCaps(a.id) else null }
                }
            } finally { refreshing.set(false) }
        }
    }

    private fun isEpsonUsbMaintenance(a: com.mmetem55.prytinq.printer.ActivePrinter?): Boolean =
        a != null && a.connected && a.transport == com.mmetem55.prytinq.printer.Transport.USB &&
            (a.escprUsb || (a.gp != null && a.brand == com.mmetem55.prytinq.printer.Brand.EPSON))

    fun openCleaning() {
        val a = hub.active.value
        val hp = a != null && a.isHpUsb && a.connected
        val epson = isEpsonUsbMaintenance(a)
        _cleaning.value = CleaningState(
            open = true,
            canClean = (hp && HpMaintenance.cleanChunks(a!!.cleanType, 1) != null) || epson,
            canAlign = hp && a!!.alignType == 1,
            epson = epson,
        )
    }
    fun closeCleaning() { if (!_cleaning.value.busy) _cleaning.value = CleaningState() }

    /**
     * HPLIP's cleaning sequence for the active printer: level [level] (HP: 1 clean, 2 prime, 3 wipe & spit; Epson: head clean, may be repeated), then, like
     * `hp-clean`'s `CleanUIx`.
     */
    fun runCleaning(level: Int) {
        if (_cleaning.value.busy) return
        if (queue.hasUnfinished()) { _cleaning.value = _cleaning.value.copy(error = readable(IllegalStateException("maintenance_job_running"))); return }
        val a = hub.active.value
        val chunks: List<ByteArray>? =
            if (isEpsonUsbMaintenance(a)) listOf(com.mmetem55.prytinq.driver.hp.EpsonMaintenance.cleanPayload())
            else if (a != null && a.isHpUsb) HpMaintenance.cleanChunks(a.cleanType, level) else null
        if (chunks == null) { _cleaning.value = _cleaning.value.copy(error = readable(IllegalStateException("maintenance_unsupported"))); return }
        _cleaning.value = _cleaning.value.copy(busy = true, error = null, phase = 1, waitedSec = 0, message = 0)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    check(usb.awaitConnected(10_000)) { "printer_unavailable" }
                    chunks.forEach { usb.write(it) }
                    _cleaning.value = _cleaning.value.copy(phase = 2)
                    waitPrinterIdle(maxMs = 120_000)
                }
            }
            if (result.isFailure) {
                _cleaning.value = _cleaning.value.copy(busy = false, phase = 0, error = readable(result.exceptionOrNull()!!))
                return@launch
            }
            val idleSeen = result.getOrDefault(false)
            _cleaning.value = _cleaning.value.copy(busy = false, phase = 0, doneLevel = level, message = if (idleSeen) 0 else R.string.maint_status_unknown)
            // HPLIP prints the check page after every level (state 3 of maint.cleaning); the user judges it before the next level.
            printCleaningCheck()
        }
    }

    /** True once the printer reported idle; false if its status could not be read (the wizard then carries on, it never blocks). */
    private suspend fun waitPrinterIdle(maxMs: Long): Boolean {
        delay(5_000)
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < maxMs) {
            _cleaning.value = _cleaning.value.copy(waitedSec = ((System.currentTimeMillis() - start) / 1000).toInt() + 5)
            val st = runCatching { usb.refreshStatus() }.getOrNull()
            if (st != null && st.condition == com.mmetem55.prytinq.driver.hp.PrinterCondition.IDLE) return true
            delay(1_500)
        }
        return false
    }

    /** HP "auto" printhead alignment (align-type 1): load plain paper, the printer prints and scans its own pattern. */
    fun runAlignment() {
        if (_cleaning.value.busy) return
        if (queue.hasUnfinished()) { _cleaning.value = _cleaning.value.copy(error = readable(IllegalStateException("maintenance_job_running"))); return }
        _cleaning.value = _cleaning.value.copy(busy = true, error = null, phase = 1, aligned = false)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    check(usb.awaitConnected(10_000)) { "printer_unavailable" }
                    usb.write(HpMaintenance.autoAlignPayload())
                    _cleaning.value = _cleaning.value.copy(phase = 2)
                    waitPrinterIdle(maxMs = 150_000)
                }
            }
            _cleaning.value = result.fold(
                onSuccess = { _cleaning.value.copy(busy = false, phase = 0, aligned = true, message = if (it) 0 else R.string.maint_status_unknown) },
                onFailure = { e -> _cleaning.value.copy(busy = false, phase = 0, error = readable(e)) },
            )
        }
    }

    fun printCleaningCheck() {
        if (isEpsonUsbMaintenance(hub.active.value)) {
            viewModelScope.launch {
                _cleaning.value = _cleaning.value.copy(phase = 3)
                val r = withContext(Dispatchers.IO) {
                    runCatching { usb.write(com.mmetem55.prytinq.driver.hp.EpsonMaintenance.nozzleCheckPayload()) }
                }
                _cleaning.value = _cleaning.value.copy(phase = 0, error = r.exceptionOrNull()?.let { readable(it) })
            }
            return
        }
        val settings = _settings.value
        val app = getApplication<Application>()
        runJob(app.getString(R.string.job_cleaning_check)) {
            val f = File(app.cacheDir, "cleaning_check.pdf")
            TestPage.createCleaningCheck(f, settings.paper, app.getString(R.string.cleaning_check_title))
            PdfPageSource(f)
        }
    }

    private val _docs = MutableStateFlow<List<ImportedDoc>>(emptyList())
    val docs: StateFlow<List<ImportedDoc>> = _docs.asStateFlow()

    private val _settings = MutableStateFlow(store.load())
    val settings: StateFlow<PrintSettings> = _settings.asStateFlow()

    private val _preview = MutableStateFlow(PreviewState())
    val preview: StateFlow<PreviewState> = _preview.asStateFlow()

    private val _activeJob = MutableStateFlow<ActiveJob?>(null)
    val activeJob: StateFlow<ActiveJob?> = _activeJob.asStateFlow()

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    private val historyStore = JobHistoryStore(application)
    private val _history = MutableStateFlow(historyStore.load())
    val history: StateFlow<List<PrintJobEntry>> = _history.asStateFlow()

    // Ink estimate of the job on the print screen, compared with the levels the printer reports (declared before the flows that read it).
    private val _inkJob = MutableStateFlow<com.mmetem55.prytinq.print.ink.InkJob?>(null)
    private var inkRun: Job? = null
    private fun thermal(a: com.mmetem55.prytinq.printer.ActivePrinter?) = a?.bluetooth != null && a.status == null

    /** Null while there is nothing to estimate, and for Bluetooth receipt printers (no ink). */
    val inkAssessment: StateFlow<com.mmetem55.prytinq.print.ink.InkAssessment?> =
        kotlinx.coroutines.flow.combine(_inkJob, hub.active) { job, a ->
            if (job == null || thermal(a)) null
            else com.mmetem55.prytinq.print.ink.InkModel.assess(job, a?.status?.agents.orEmpty(), com.mmetem55.prytinq.print.ink.InkModel.isTankModel(a?.name.orEmpty()))
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** "About N pages left" for the home ink card, from the user's recent jobs (or a plain 5 % page); null without a reported level. */
    val inkPagesLeft: StateFlow<com.mmetem55.prytinq.print.ink.InkPagesLeft?> =
        kotlinx.coroutines.flow.combine(hub.active, _history) { a, h ->
            val agents = a?.status?.agents.orEmpty()
            if (a == null || thermal(a) || agents.isEmpty()) null
            else {
                val samples = h.filter { it.status == JobStatus.COMPLETED && it.ink != null && it.sides > 0 }.take(30).map { it.sides to it.ink!! }
                val (typical, fromHistory) = com.mmetem55.prytinq.print.ink.InkModel.typicalUse(samples)
                com.mmetem55.prytinq.print.ink.InkModel.pagesLeft(agents, com.mmetem55.prytinq.print.ink.InkModel.isTankModel(a.name), typical, fromHistory)
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 8)
    val messages: SharedFlow<UiMessage> = _messages.asSharedFlow()

    private val previewLock = Mutex()
    private var previewSource: PageSource? = null
    private var previewJob: Job? = null
    @Volatile private var sourceDirty = false
    private var sheetIndex = 0
    /**
     * The process-wide serial print queue (shared with the Android print service): jobs run one after the other, so the native drivers never see two jobs at
     * once.
     */
    private val queue = app.printQueue
    /** Ids of the jobs this screen added; only those get history entries, and only those are cancelled when the screen goes away. */
    private val ownJobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val ownLock = Any()
    private val queueListener: (QueuedJob<JobStage>, Throwable?) -> Unit = { job, error ->
        val mine = synchronized(ownLock) { job.id in ownJobs }
        if (mine) onQueueJobFinished(job, error)
    }
    val queueJobs: StateFlow<List<QueuedJob<JobStage>>> = queue.jobs
    private var queueServiceUp = false
    /** The printer each of our jobs was sent to (for the compatibility question after the job). */
    private val jobTargets = java.util.concurrent.ConcurrentHashMap<Long, com.mmetem55.prytinq.report.ReportTarget>()

    fun connect() = usb.connect()
    fun disconnect() = usb.disconnect()

    // ---- documents -------------------------------------------------------------------------

    fun importUris(all: List<Uri>) {
        if (all.isEmpty()) return
        // A share of hundreds of files would fill the cache and the print screen: take the first ones and say so.
        val uris = if (all.size > MAX_SHARED_FILES) {
            _messages.tryEmit(UiMessage(R.string.doc_too_many_files, MAX_SHARED_FILES.toString()))
            all.take(MAX_SHARED_FILES)
        } else all
        viewModelScope.launch {
            _importing.value = true
            var added = false
            for (uri in uris) {
                try {
                    val doc = withContext(Dispatchers.IO) { DocumentImporter.import(getApplication(), uri, _settings.value.paper) }
                    _docs.update { it + doc }
                    added = true
                } catch (t: Throwable) {
                    val name = runCatching { com.mmetem55.prytinq.print.convert.DocumentConverter.displayName(getApplication(), uri) }.getOrDefault("file")
                    _messages.tryEmit(UiMessage(R.string.toast_import_failed, name, t.message ?: t.javaClass.simpleName))
                }
            }
            _importing.value = false
            if (added) {
                sheetIndex = 0
                rebuildPreviewSource()
            }
        }
    }

    /**
     * Adds a PDF made by the Create screen (QR/barcode labels, photo sheets, collage, calendar). Pages are exactly one sheet, so print at actual
     * size.
     */
    fun addCreatedDoc(name: String, file: File, pages: Int) {
        _docs.update { it + ImportedDoc(java.util.UUID.randomUUID().toString(), name, file, false, pages) }
        updateSettings { it.copy(scaling = com.mmetem55.prytinq.print.Scaling.ACTUAL) }
        sheetIndex = 0
        rebuildPreviewSource()
    }

    fun removeDoc(id: String) {
        val doc = _docs.value.firstOrNull { it.id == id } ?: return
        _docs.update { list -> list.filterNot { it.id == id } }
        if (!queue.hasUnfinished()) doc.file.delete()   // a queued or running job may still read it
        _signatures.update { l -> l.filterNot { it.docId == id } }
        sheetIndex = 0
        if (_docs.value.isEmpty()) closePreview() else rebuildPreviewSource()
    }

    fun clearDocs() {
        if (!queue.hasUnfinished()) _docs.value.forEach { it.file.delete() }
        _docs.value = emptyList()
        _signatures.value = emptyList()
        closePreview()
    }

    /** "Share" with plain text and no file (a page title and link, a note): printed as a small text document. */
    fun importSharedText(text: String, subject: String?) {
        viewModelScope.launch {
            val uri = withContext(Dispatchers.IO) { runCatching { com.mmetem55.prytinq.print.SharedText.toUri(getApplication(), text, subject) }.getOrNull() }
            if (uri != null) importUris(listOf(uri))
            else _messages.tryEmit(UiMessage(R.string.toast_import_failed, subject ?: "text", "write failed"))
        }
    }

    // ---- signatures ------------------------------------------------------------------------

    private val signatureStore = com.mmetem55.prytinq.print.SignatureStore(application)
    private val _signatures = MutableStateFlow<List<com.mmetem55.prytinq.print.SignaturePlacement>>(emptyList())
    /** Signatures placed on the pages of the current documents (drawn into every page they sit on, in preview and print). */
    val signatures: StateFlow<List<com.mmetem55.prytinq.print.SignaturePlacement>> = _signatures.asStateFlow()
    private val _savedSignatures = MutableStateFlow(runCatching { signatureStore.list() }.getOrDefault(emptyList()))
    val savedSignatures: StateFlow<List<com.mmetem55.prytinq.print.SavedSignature>> = _savedSignatures.asStateFlow()

    /** Blocking (disk): call from a background dispatcher. */
    fun loadSignature(id: String): Bitmap? = signatureStore.load(id)

    /** Saves a drawn signature (trimmed to its ink); [onDone] gets the new id on the main thread, or null if nothing was drawn. */
    fun saveSignature(bmp: Bitmap, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) {
                val saved = runCatching { signatureStore.save(bmp) }.getOrNull()
                _savedSignatures.value = runCatching { signatureStore.list() }.getOrDefault(emptyList())
                saved
            }
            bmp.recycle()
            onDone(id)
        }
    }

    fun deleteSignature(id: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                signatureStore.delete(id)
                _savedSignatures.value = runCatching { signatureStore.list() }.getOrDefault(emptyList())
            }
            val had = _signatures.value.any { it.signatureId == id }
            _signatures.update { l -> l.filterNot { it.signatureId == id } }
            if (had) rebuildPreviewSource()
        }
    }

    /** Replaces every placed signature with [list] (the signature screen's "Done") and redraws the preview. */
    fun applySignatures(list: List<com.mmetem55.prytinq.print.SignaturePlacement>) {
        _signatures.value = list
        sheetIndex = 0
        if (_docs.value.isNotEmpty()) rebuildPreviewSource()
    }

    /** A document opened as a page source with its signatures drawn on top (the plain source when it has none). */
    private fun openDoc(doc: ImportedDoc, placements: List<com.mmetem55.prytinq.print.SignaturePlacement>): PageSource =
        signatureStore.wrap(DocumentImporter.open(doc), doc.id, placements)

    // ---- settings & preview ----------------------------------------------------------------

    /** Applies [transform], then fits the result to the current printer; the setting that changed wins any conflict. */
    fun updateSettings(transform: (PrintSettings) -> PrintSettings) {
        _settings.update { old ->
            val new = transform(old)
            val pin = when {
                new.qualityId != old.qualityId -> Pin.QUALITY
                new.mediaId != old.mediaId -> Pin.MEDIA
                new.color != old.color -> Pin.COLOR
                else -> null
            }
            new.normalized(profile.value, pin)
        }
        store.save(_settings.value)
        store.saveFor(hub.active.value?.id, _settings.value)
        refreshPreview()
    }

    fun selectSheet(index: Int) {
        sheetIndex = index
        refreshPreview()
    }

    /** Samples the sheets at low resolution to estimate the job's ink (after the preview, so the preview is never delayed). */
    private fun scheduleInk() {
        inkRun?.cancel()
        inkRun = viewModelScope.launch {
            delay(200)
            val settings = _settings.value
            val job = try {
                previewLock.withLock {
                    withContext(Dispatchers.Default) {
                        val scope = this
                        val src = previewSource ?: return@withContext null
                        val profile = engine.currentProfile()
                        val renderer = JobRenderer(src, settings, profile)
                        val factor = com.mmetem55.prytinq.print.ink.InkModel.qualityFactor(profile.modes.map { it.outputType }, profile.mode(renderer.settings.qualityId).outputType)
                        renderer.estimateInk(renderer.settings.copies, factor, cancelled = { !scope.isActive })
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                null   // an estimate that fails is simply not shown
            }
            _inkJob.value = job
        }
    }

    private fun closePreview() {
        previewJob?.cancel()
        inkRun?.cancel()
        _inkJob.value = null
        sourceDirty = false
        viewModelScope.launch {
            previewLock.withLock { closePreviewSourceLocked() }
            _preview.value = PreviewState()
        }
    }

    private fun closePreviewSourceLocked() {
        val old = previewSource
        previewSource = null
        runCatching { old?.close() }
    }

    /** Re-opens every document into a fresh composite source. Caller holds [previewLock]. */
    private fun replacePreviewSource() {
        closePreviewSourceLocked()
        val opened = mutableListOf<PageSource>()
        try {
            val sigs = _signatures.value
            _docs.value.forEach { opened += openDoc(it, sigs) }
        } catch (t: Throwable) {
            opened.forEach { runCatching { it.close() } }
            throw t
        }
        previewSource = CompositePageSource(opened)
    }

    /** Docs changed: the next preview run rebuilds the source first (a later cancel cannot lose this). */
    private fun rebuildPreviewSource() {
        sourceDirty = true
        schedulePreview(debounce = false)
    }

    private fun refreshPreview() {
        if (!sourceDirty && previewSource == null) return
        schedulePreview(debounce = true)
    }

    private fun schedulePreview(debounce: Boolean) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            if (debounce) delay(120)   // coalesce rapid chip taps
            _preview.update { it.copy(loading = true, error = null) }
            try {
                renderPreview()
                scheduleInk()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _preview.value = PreviewState(error = t.message ?: "preview failed")
            }
        }
    }

    private suspend fun renderPreview() {
        val result = previewLock.withLock {
            withContext(Dispatchers.Default) {
                if (sourceDirty) { replacePreviewSource(); sourceDirty = false }
                val src = previewSource ?: return@withContext null
                val renderer = JobRenderer(src, _settings.value, engine.currentProfile())
                val idx = sheetIndex.coerceIn(0, renderer.sheetCount - 1)
                Triple(renderer.renderPreview(idx, 720), idx, renderer.sheetCount)
            }
        } ?: return
        // The previous bitmap is left to the GC: Compose may still be drawing it for a frame.
        _preview.value = PreviewState(result.first, result.second, result.third, false)
        sheetIndex = result.second
    }

    // ---- printing --------------------------------------------------------------------------

    fun printDocuments() {
        val docs = _docs.value
        if (docs.isEmpty()) return
        val label = if (docs.size == 1) docs[0].name else "${docs[0].name} +${docs.size - 1}"
        store.save(_settings.value)
        store.saveFor(hub.active.value?.id, _settings.value)
        val sigs = _signatures.value   // the signatures at the moment of the tap, like the settings
        runJob(label, _inkJob.value) {
            if (docs.any { !it.file.exists() }) throw IllegalStateException("queue_file_missing")
            CompositePageSource(docs.map { openDoc(it, sigs) })
        }
    }

    fun printTestPage() {
        val settings = _settings.value
        val title = getApplication<Application>().getString(R.string.test_page_title)
        runJob(getApplication<Application>().getString(R.string.job_test_page)) {
            val f = File(getApplication<Application>().cacheDir, "testpage.pdf")
            TestPage.create(f, settings.paper, title)
            PdfPageSource(f)
        }
    }

    /** Cancels the job that is printing now (the queued ones stay). */
    fun cancelJob() {
        queue.running()?.let { queue.cancel(it.id) }
    }

    fun cancelQueued(id: Long) = queue.cancel(id)
    fun dismissQueued(id: Long) = queue.dismiss(id)
    fun clearFinishedQueue() = queue.clearFinished()

    fun retryQueued(id: Long) {
        synchronized(ownLock) {
            val newId = queue.retry(id) ?: return
            val label = queue.jobs.value.firstOrNull { it.id == newId }?.label ?: return
            ownJobs += newId
            val old = _history.value.firstOrNull { it.id == id }   // a retry costs the same ink as the first try
            addHistory(newId, label, JobStatus.SENDING)
            if (old?.ink != null) _history.update { list -> list.map { if (it.id == newId) it.copy(sides = old.sides, ink = old.ink) else it } }
        }
    }

    private fun runJob(label: String, inkJob: com.mmetem55.prytinq.print.ink.InkJob? = null, openSource: () -> PageSource) {
        val settings = _settings.value   // the settings at the moment of the tap, not whatever they are when the job's turn comes
        val queued = queue.hasUnfinished()
        synchronized(ownLock) {   // a job that fails at once must still find its history entry
            val id = queue.enqueue(label) { ctl ->
                ctl.report(JobStage.RENDERING, 0f)
                openSource().use { source ->
                    engine.print(
                        source, settings,
                        cancelled = { ctl.isCancelled() },
                        onStage = { stage, f -> ctl.report(stage, f) },
                    )
                }
            }
            ownJobs += id
            addHistory(id, label, JobStatus.SENDING, inkJob)
        }
        if (queued) _messages.tryEmit(UiMessage(R.string.queue_added))
    }

    private fun onQueueJobFinished(job: QueuedJob<JobStage>, error: Throwable?) {
        when (job.status) {
            QueueStatus.DONE -> {
                updateHistory(job.id, JobStatus.COMPLETED)
                com.mmetem55.prytinq.report.ReportStore.offer(jobTargets.remove(job.id), com.mmetem55.prytinq.report.ReportFunction.PRINT, true)
                _messages.tryEmit(UiMessage(R.string.toast_sent))
                viewModelScope.launch { delay(4_000); queue.dismiss(job.id) }   // finished jobs fade out; failed ones stay for a retry
            }
            QueueStatus.CANCELLED -> { updateHistory(job.id, JobStatus.FAILED); jobTargets.remove(job.id) }
            QueueStatus.FAILED -> {
                updateHistory(job.id, JobStatus.FAILED)
                val failedTarget = jobTargets.remove(job.id)
                if (error != null && error !is JobCancelledException)
                    com.mmetem55.prytinq.report.ReportStore.offer(failedTarget, com.mmetem55.prytinq.report.ReportFunction.PRINT, false, readable(error))
                if (error != null && error !is JobCancelledException) _messages.tryEmit(UiMessage(R.string.toast_failed, readable(error)))
            }
            else -> {}
        }
    }

    /** Mirrors the queue into [activeJob] and keeps the foreground service (and its notification) in step with it. */
    private fun syncQueue(jobs: List<QueuedJob<JobStage>>) {
        val running = jobs.firstOrNull { it.status == QueueStatus.RUNNING }
        _activeJob.value = running?.let { ActiveJob(it.label, it.stage ?: JobStage.RENDERING, it.fraction) }
        val pending = jobs.count { !it.finished }
        val app = getApplication<Application>()
        if (pending > 0) {
            if (!queueServiceUp || running?.id != lastNotifiedId || pending != lastNotifiedPending) {
                lastNotifiedId = running?.id; lastNotifiedPending = pending
                PrintQueueService.show(app, app.getString(R.string.queue_notification_text, running?.label ?: jobs.first { !it.finished }.label, pending))
                queueServiceUp = true
            }
        } else if (queueServiceUp) {
            queueServiceUp = false; lastNotifiedId = null; lastNotifiedPending = 0
            PrintQueueService.hide(app)
        }
    }
    private var lastNotifiedId: Long? = null
    private var lastNotifiedPending = 0

    private fun readable(t: Throwable): String {
        val app = getApplication<Application>()
        if (t.message == "queue_file_missing") return app.getString(R.string.queue_file_missing)
        if (t.message?.startsWith("gutenprint_") == true) return app.getString(R.string.err_gutenprint)
        return when (t.message) {
            "maintenance_job_running" -> app.getString(R.string.maint_err_job_running)
            "maintenance_unsupported" -> app.getString(R.string.clean_unsupported)
            "printer_unavailable", "not_connected" -> app.getString(R.string.toast_no_printer)
            "printer_not_responding" -> app.getString(R.string.job_fail_not_responding)
            "scanner_busy" -> app.getString(R.string.scan_err_busy)
            "no_raster_support" -> app.getString(R.string.err_no_raster)
            "bluetooth_off" -> app.getString(R.string.bt_off)
            "bluetooth_permission" -> app.getString(R.string.bt_permission_hint)
            "bt_cover_open" -> app.getString(R.string.bt_err_cover_open)
            "bt_paper_end" -> app.getString(R.string.bt_err_paper_end)
            "bt_printer_error" -> app.getString(R.string.bt_err_printer)
            "bt_offline" -> app.getString(R.string.bt_err_offline)
            "hp_driver_unsupported" -> app.getString(R.string.err_hp_driver)
            "hp_filter_busy" -> app.getString(R.string.err_hp_busy)
            "bjnp_no_answer", "bjnp_bad_answer", "bjnp_closed" -> app.getString(R.string.toast_no_printer)
            "epson_model_unsupported" -> app.getString(R.string.err_epson_model)
            "paper_not_supported" -> app.getString(R.string.err_paper_unsupported)
            else -> t.message ?: t.javaClass.simpleName
        }
    }

    private fun addHistory(id: Long, label: String, status: JobStatus, inkJob: com.mmetem55.prytinq.print.ink.InkJob? = null) {
        _history.update { listOf(PrintJobEntry(id, label, status, inkJob?.totalSides ?: 0, inkJob?.perSide)) + it.take(49) }
        persistHistory()
    }

    private fun updateHistory(id: Long, status: JobStatus) {
        _history.update { list -> list.map { if (it.id == id) it.copy(status = status) else it } }
        persistHistory()
    }

    private fun persistHistory() {
        val snapshot = _history.value
        viewModelScope.launch(Dispatchers.IO) { historyStore.save(snapshot) }
    }

    fun resetPrintSettings() { store.clearPrinterChoices() }

    fun clearHistory() {
        _history.value = _history.value.filter { it.status == JobStatus.SENDING }
        persistHistory()
    }

    private fun timestampNow(): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

    override fun onCleared() {
        app.removeQueueListener(queueListener)
        ownJobs.toList().forEach { queue.cancel(it) }   // jobs of the print service keep going
        if (queueServiceUp) PrintQueueService.hide(getApplication())
        previewJob?.cancel()
        Thread {
            kotlinx.coroutines.runBlocking { previewLock.withLock { closePreviewSourceLocked() } }
        }.start()
        super.onCleared()
    }

    // Last on purpose: these coroutines start immediately and read properties declared above (a property declared after an init block is still null while the
    // block runs).
    init {
        app.addQueueListener(queueListener)
        viewModelScope.launch { queue.jobs.collect { syncQueue(it) } }
        // Each printer remembers its own paper / paper type / quality / duplex / borderless choices. Whatever the stored choices no longer allow (another
        // firmware, a rule that changed) is cleared by normalized().
        viewModelScope.launch {
            hub.active.distinctUntilChangedBy { it?.id }.collect { a ->
                val saved = a?.let { store.loadFor(it.id) }
                if (saved == null) {
                    // First time with this printer: start from the default paper size, when the user set one.
                    val def = com.mmetem55.prytinq.AppPrefs.defaultPaper.value
                    if (a != null && def.isNotBlank()) { _settings.update { it.copy(paper = com.mmetem55.prytinq.print.Paper.fromId(def)).normalized(profileOf(a)) }; refreshPreview() }
                    return@collect
                }
                _settings.update { cur -> saved.copy(copies = cur.copies).normalized(profileOf(a)) }
                refreshPreview()
            }
        }
        viewModelScope.launch {
            profile.collect { p ->
                if (hub.active.value?.isHpUsb == true) store.lastProfileId = p.id
                _settings.update { it.normalized(p) }
                refreshPreview()
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(6_000)
                if (hub.active.value?.isHpUsb == true && !queue.hasUnfinished() && !_cleaning.value.busy && !refreshing.get()) {
                    withContext(Dispatchers.IO) { runCatching { usb.refreshStatus() } }
                }
            }
        }
    }
}
