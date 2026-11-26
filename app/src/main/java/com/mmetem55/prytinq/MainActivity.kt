package com.mmetem55.prytinq

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import android.content.Context
import androidx.activity.result.contract.ActivityResultContract
import com.mmetem55.prytinq.ui.ScanMode
import com.mmetem55.prytinq.ui.ScanOutput
import com.mmetem55.prytinq.ui.ScanViewModel
import com.mmetem55.prytinq.ui.screens.ScanScreen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import com.mmetem55.prytinq.ui.PrinterViewModel
import com.mmetem55.prytinq.ui.screens.HomeScreen
import com.mmetem55.prytinq.ui.screens.PrintScreen
import com.mmetem55.prytinq.ui.theme.PrytinqTheme
import com.mmetem55.prytinq.transport.usb.UsbPrinterManager
import kotlinx.coroutines.launch

/**
 * Single-Activity Compose UI: home (printer status, pick document/photo, test page, history) and the print screen (preview + every setting). Also the
 * target of the "Share" / "Open with" menus so files from any app can be printed directly.
 */
class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(LocaleHelper.wrap(newBase)) }

    private val viewModel: PrinterViewModel by viewModels()
    private val scanVm: ScanViewModel by viewModels()
    private val toolsVm: com.mmetem55.prytinq.ui.ConnectToolsViewModel by viewModels()

    /** Runs the widget / shortcut / tile / Assistant actions; owns the photo-permission and picker launchers. */
    private val shortcuts = com.mmetem55.prytinq.widget.ShortcutActions(this)

    /** "Save as…" document picker whose file type is chosen per call (the stock contract fixes it at construction). */
    private class CreateAnyDocument : ActivityResultContract<Pair<String, String>, Uri?>() {
        override fun createIntent(context: Context, input: Pair<String, String>) =
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(input.second).putExtra(Intent.EXTRA_TITLE, input.first)
        override fun parseResult(resultCode: Int, intent: Intent?): Uri? = if (resultCode == RESULT_OK) intent?.data else null
    }

    /** Opens the mail app with the scan attached; only mail apps are offered. Nothing is sent without the user pressing send there. */
    private fun composeEmail(outs: List<ScanOutput>) {
        if (outs.isEmpty()) return
        val uris = ArrayList(outs.map { scanVm.uriFor(it) })
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        send.setType(outs[0].mime)
            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.scansend_mail_subject, outs[0].name))
            .putExtra(Intent.EXTRA_TEXT, getString(R.string.scansend_mail_body))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val to = scanVm.send.value.emailTo
        if (to.isNotBlank()) send.putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
        val clip = android.content.ClipData.newUri(contentResolver, "scan", uris[0])
        uris.drop(1).forEach { clip.addItem(android.content.ClipData.Item(it)) }
        send.clipData = clip
        send.selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        runCatching { startActivity(send) }.onFailure { Toast.makeText(this, getString(R.string.scansend_no_mail_app), Toast.LENGTH_LONG).show() }
    }

    /** Shares the (already masked and confirmed) log text as a .txt attachment. */
    private fun shareLogText(text: String) {
        val uri = LogExport.uri(this, text)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Prytinq debug log").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newUri(contentResolver, "log", uri)
        runCatching { startActivity(Intent.createChooser(send, null)) }
    }

    /** True while this app's system print service is switched on in Android's print settings. */
    private val serviceEnabled = mutableStateOf(true)

    override fun onPause() {
        super.onPause()
        viewModel.stopDiscovery()
    }

    private fun isPrintServiceEnabled(): Boolean {
        val enabled = runCatching { Settings.Secure.getString(contentResolver, "enabled_print_services") }.getOrNull()
        // Unreadable setting: do not nag.
        if (enabled == null) return true
        return enabled.split(':').any { it.startsWith("$packageName/") }
    }

    override fun onResume() {
        super.onResume()
        if (AppPrefs.autoDiscovery.value) viewModel.startDiscovery()
        viewModel.btRefresh()
        serviceEnabled.value = isPrintServiceEnabled()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        lifecycleScope.launch {
            viewModel.messages.collect { m ->
                val text = if (m.arg2 != null) getString(m.res, m.arg, m.arg2) else if (m.arg != null) getString(m.res, m.arg) else getString(m.res)
                Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show()
            }
        }

        lifecycleScope.launch {
            scanVm.toasts.collect { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show() }
        }
        lifecycleScope.launch {
            scanVm.emailRequests.collect { outs -> composeEmail(outs) }
        }

        setContent {
            val themeMode by AppPrefs.theme.collectAsState()
            val dynamicColor by AppPrefs.dynamicColor.collectAsState()
            PrytinqTheme(
                darkTheme = when (themeMode) { ThemeMode.DARK -> true; ThemeMode.LIGHT -> false; ThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme() },
                dynamicColor = dynamicColor,
            ) {
                val scan by scanVm.ui.collectAsState()
                val state by viewModel.connectionState.collectAsState()
                val attached by viewModel.attached.collectAsState()
                val docs by viewModel.docs.collectAsState()
                val settings by viewModel.settings.collectAsState()
                val preview by viewModel.preview.collectAsState()
                val activeJob by viewModel.activeJob.collectAsState()
                val importing by viewModel.importing.collectAsState()
                val history by viewModel.history.collectAsState()
                val queueJobs by viewModel.queueJobs.collectAsState()
                val keepAwake by AppPrefs.keepAwake.collectAsState()
                LaunchedEffect(keepAwake, queueJobs.any { !it.finished }) {
                    val on = keepAwake && queueJobs.any { !it.finished }
                    if (on) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                val profile by viewModel.profile.collectAsState()
                val active by viewModel.active.collectAsState()
                val netPrinters by viewModel.networkPrinters.collectAsState()
                val selectedPrinter by viewModel.selectedPrinter.collectAsState()
                val searching by viewModel.searching.collectAsState()
                val btPrinters by viewModel.btPrinters.collectAsState()
                val btPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { viewModel.btRefresh() }
                // Android 13+: ask for notification permission once, the first time a print job is queued. Printing never depends on it.
                val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
                var askNotif by rememberSaveable { mutableStateOf(false) }
                val hasPendingJob = queueJobs.any { !it.finished }
                LaunchedEffect(hasPendingJob) {
                    if (hasPendingJob && Build.VERSION.SDK_INT >= 33) {
                        val prefs = getSharedPreferences("prytinq_ui", Context.MODE_PRIVATE)
                        val granted = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        if (!granted && !prefs.getBoolean("notif_asked", false)) { prefs.edit().putBoolean("notif_asked", true).apply(); askNotif = true }
                    }
                }
                if (askNotif) AlertDialog(
                    onDismissRequest = { askNotif = false },
                    title = { Text(getString(R.string.notif_notif_title)) },
                    text = { Text(getString(R.string.notif_notif_text)) },
                    confirmButton = { TextButton(onClick = { askNotif = false; if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) { Text(getString(R.string.notif_notif_allow)) } },
                    dismissButton = { TextButton(onClick = { askNotif = false }) { Text(getString(R.string.notif_notif_later)) } },
                )
                com.mmetem55.prytinq.ui.screens.ReportPromptHost()
                val serviceOn by serviceEnabled
                var showReminder by rememberSaveable { mutableStateOf(true) }
                val printerStatus by viewModel.printerStatus.collectAsState()
                val inkAssessment by viewModel.inkAssessment.collectAsState()
                val inkPagesLeft by viewModel.inkPagesLeft.collectAsState()
                val cleaning by viewModel.cleaning.collectAsState()

                val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { viewModel.importUris(it) }
                val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { viewModel.importUris(it) }

                val pickDocs = { docPicker.launch(arrayOf("application/pdf", "application/*", "text/*")) }
                val pickPhotos = { photoPicker.launch(arrayOf("image/*")) }

                var pendingSave by androidx.compose.runtime.remember { mutableStateOf<List<ScanOutput>>(emptyList()) }
                val saveFile = rememberLauncherForActivityResult(CreateAnyDocument()) { uri -> if (uri != null) scanVm.saveTo(pendingSave, uri, false) }
                val saveFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) scanVm.saveTo(pendingSave, uri, true) }
                val autoFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) scanVm.setAutoFolder(uri) }
                val sendSettings by scanVm.send.collectAsState()

                val appRef = application as HpPrintApplication
                var showLogs by rememberSaveable { mutableStateOf(false) }
                var showSettings by rememberSaveable { mutableStateOf(false) }
                var showCatalog by rememberSaveable { mutableStateOf(false) }
                var showLicenses by rememberSaveable { mutableStateOf(false) }
                var showReport by rememberSaveable { mutableStateOf(false) }
                var showTools by rememberSaveable { mutableStateOf(false) }
                var showCreator by rememberSaveable { mutableStateOf(false) }
                var showSign by rememberSaveable { mutableStateOf(false) }
                var pickPrinter by rememberSaveable { mutableStateOf(false) }
                val savedSignatures by viewModel.savedSignatures.collectAsState()
                val signatures by viewModel.signatures.collectAsState()
                // Files arrived through "Share" while a sub-screen was open: show the print screen. No files: leave the sub-screens.
                LaunchedEffect(docs.isEmpty()) {
                    if (docs.isNotEmpty()) { showSettings = false; showCatalog = false; showLicenses = false; showLogs = false; showCreator = false; showTools = false } else { showSign = false; pickPrinter = false }
                }
                // Back from the printer list with a printer connected: carry on printing.
                LaunchedEffect(active?.connected) { if (pickPrinter && active?.connected == true) pickPrinter = false }
                var logs by androidx.compose.runtime.remember { mutableStateOf(emptyList<LogEntry>()) }
                if (showCreator) {
                    BackHandler { showCreator = false }
                    com.mmetem55.prytinq.ui.screens.CreatorScreen(
                        paper = settings.paper,
                        margins = profile.marginsFor(settings.paper),
                        onBack = { showCreator = false },
                        onAdd = { name, file, pages -> viewModel.addCreatedDoc(name, file, pages); showCreator = false },
                    )
                } else if (showTools) {
                    BackHandler { showTools = false }
                    com.mmetem55.prytinq.ui.screens.ConnectToolsScreen(
                        vm = toolsVm, onBack = { showTools = false },
                        onAddPrinter = { addr, cb -> viewModel.addPrinterByAddress(addr, cb) },
                    )
                } else if (showCatalog) {
                    BackHandler { showCatalog = false }
                    com.mmetem55.prytinq.ui.screens.CatalogScreen(onBack = { showCatalog = false })
                } else if (showLicenses) {
                    BackHandler { showLicenses = false }
                    com.mmetem55.prytinq.ui.screens.LicensesScreen(onBack = { showLicenses = false })
                } else if (showLogs) {
                    BackHandler { showLogs = false }
                    com.mmetem55.prytinq.ui.screens.LogsScreen(
                        entries = logs, onBack = { showLogs = false },
                        onClear = { appRef.clearLogs(); logs = appRef.logEntries() },
                        onCopy = { text ->
                            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                .setPrimaryClip(android.content.ClipData.newPlainText("prytinq-log", text))
                            Toast.makeText(this@MainActivity, getString(R.string.logs_copied), Toast.LENGTH_SHORT).show()
                        },
                        onShare = { text -> shareLogText(text) },
                    )
                } else if (showSettings) {
                    BackHandler { showSettings = false }
                    com.mmetem55.prytinq.ui.screens.SettingsScreen(
                        onBack = { showSettings = false },
                        onOpenCatalog = { showCatalog = true },
                        onOpenTools = { showTools = true },
                        onOpenLogs = { logs = appRef.logEntries(); showLogs = true },
                        onOpenLicenses = { showLicenses = true },
                        onOpenReport = { showReport = true },
                        onOpenPrintService = ::openPrintSettings,
                        onOpenNotifications = ::openNotificationSettings,
                        onResetPrintSettings = { viewModel.resetPrintSettings(); Toast.makeText(this@MainActivity, getString(R.string.s_reset_done), Toast.LENGTH_SHORT).show() },
                        onLanguageChanged = { if (Build.VERSION.SDK_INT < 33) recreate() },
                    )
                } else

                if (scan.mode != null && docs.isEmpty()) {
                    BackHandler(enabled = !scan.scanning) { scanVm.close() }
                    ScanScreen(
                        ui = scan, printerName = active?.name, connected = active?.connected == true,
                        dpiChoices = scanVm::dpiChoices,
                        onBack = { if (!scan.scanning) scanVm.close() },
                        onRetry = scanVm::probe,
                        onSource = scanVm::setSource, onColor = scanVm::setColor, onDpi = scanVm::setDpi,
                        onPaper = scanVm::setPaper, onFormat = scanVm::setFormat,
                        onScan = scanVm::scan, onCancel = scanVm::cancelScan,
                        onRemove = scanVm::removePage, onRotate = scanVm::rotatePage, onCrop = scanVm::cropPage, onOcr = scanVm::recognizeText, onDismissOcr = scanVm::dismissOcr,
                        onSave = {
                            scanVm.prepare { outs ->
                                pendingSave = outs
                                if (outs.size == 1) saveFile.launch(outs[0].name to outs[0].mime) else saveFolder.launch(null)
                            }
                        },
                        onShare = {
                            scanVm.prepare { outs ->
                                val uris = ArrayList(outs.map { scanVm.uriFor(it) })
                                val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                                send.setType(outs[0].mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                startActivity(Intent.createChooser(send, null))
                            }
                        },
                        onPrint = {
                            // Print the scan as a PDF through the normal print screen.
                            scanVm.prepare(com.mmetem55.prytinq.ui.ScanFormat.PDF) { outs ->
                                scanVm.close()
                                viewModel.importUris(outs.map { scanVm.uriFor(it) })
                            }
                        },
                        onShowLog = scanVm::showLog, onDismissError = scanVm::dismissError,
                        send = sendSettings,
                        onEmail = { scanVm.prepare { outs -> composeEmail(outs) } },
                        onAuto = scanVm::setAuto, onEmailTo = scanVm::setEmailTo,
                        onPickFolder = { autoFolder.launch(null) }, onClearFolder = scanVm::clearAutoFolder,
                    )
                } else if (showSign && docs.isNotEmpty()) {
                    BackHandler { showSign = false }
                    com.mmetem55.prytinq.ui.screens.SignatureScreen(
                        docs = docs, initial = signatures, saved = savedSignatures,
                        loadSignature = viewModel::loadSignature,
                        onSaveSignature = viewModel::saveSignature,
                        onDeleteSignature = viewModel::deleteSignature,
                        onApply = { viewModel.applySignatures(it); showSign = false },
                        onBack = { showSign = false },
                    )
                } else if (docs.isNotEmpty() && !pickPrinter) {
                    BackHandler(enabled = activeJob == null) { viewModel.clearDocs() }
                    PrintScreen(
                        docs = docs, settings = settings, profile = profile, totalPages = docs.sumOf { it.pageCount }, preview = preview, activeJob = activeJob, importing = importing,
                        connected = active?.connected == true,
                        onBack = { if (activeJob == null) viewModel.clearDocs() },
                        onAddFiles = { pickDocs() },
                        onRemoveDoc = viewModel::removeDoc,
                        onSettings = viewModel::updateSettings,
                        onSelectSheet = viewModel::selectSheet,
                        onPrint = viewModel::printDocuments,
                        onCancel = viewModel::cancelJob,
                        ink = inkAssessment,
                        signatureCount = signatures.size,
                        onOpenSignature = { showSign = true },
                        onChoosePrinter = {
                            pickPrinter = true
                            Toast.makeText(this@MainActivity, getString(R.string.doc_pick_printer_hint), Toast.LENGTH_LONG).show()
                        },
                    )
                } else {
                    // Picking a printer in the middle of a share: Back returns to the print screen with the files still there.
                    if (pickPrinter) BackHandler { pickPrinter = false }
                    HomeScreen(
                        state = state, attached = attached, jobs = history, activeJob = activeJob, importing = importing,
                        onConnect = viewModel::connect,
                        onDisconnect = viewModel::disconnect,
                        onTestPrint = viewModel::printTestPage,
                        onPickDocuments = { pickDocs() },
                        onPickPhotos = { pickPhotos() },
                        scanSupported = active?.let { viewModel.scanSupported(it) } ?: true,
                        onScanDocument = { scanVm.open(ScanMode.DOCUMENT) },
                        onScanPhoto = { scanVm.open(ScanMode.PHOTO) },
                        onCancelJob = viewModel::cancelJob,
                        onOpenPrintSettings = ::openPrintSettings,
                        printerStatus = printerStatus,
                        cleaning = cleaning,
                        onRefreshStatus = viewModel::refreshStatus,
                        onOpenCleaning = viewModel::openCleaning,
                        onCloseCleaning = viewModel::closeCleaning,
                        onRunCleaning = viewModel::runCleaning,
                        onPrintCheck = viewModel::printCleaningCheck,
                        onRunAlign = viewModel::runAlignment,
                        serviceEnabled = serviceOn,
                        onClearHistory = viewModel::clearHistory,
                        active = active,
                        networkPrinters = netPrinters,
                        selectedPrinter = selectedPrinter,
                        searching = searching,
                        onSelectPrinter = viewModel::selectPrinter,
                        onForgetPrinter = viewModel::forgetPrinter,
                        onRescan = viewModel::rescan,
                        onAddPrinter = { addr, cb -> viewModel.addPrinterByAddress(addr, cb) },
                        btPrinters = btPrinters, btAllPaired = viewModel::btAllPaired, btPermitted = viewModel::btPermitted,
                        onBtRequestPermission = { if (Build.VERSION.SDK_INT >= 31) btPermission.launch(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT)) },
                        onBtOpenSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                        onBtPick = viewModel::btPick, onBtForget = viewModel::btForget, onBtCheckStatus = viewModel::btCheckStatus,
                        inkPagesLeft = inkPagesLeft,
                        queue = queueJobs, onQueueCancel = viewModel::cancelQueued, onQueueRetry = viewModel::retryQueued,
                        onQueueDismiss = viewModel::dismissQueued, onQueueClear = viewModel::clearFinishedQueue,
                        onOpenConnectTools = { showTools = true },
                        onOpenCreator = { showCreator = true },
                        onOpenSettings = { showSettings = true },
                    )
                    if (!serviceOn && showReminder) {
                        AlertDialog(
                            onDismissRequest = { showReminder = false },
                            title = { Text(getString(R.string.reminder_title)) },
                            text = { Text(getString(R.string.reminder_text)) },
                            confirmButton = { TextButton(onClick = { showReminder = false; openPrintSettings() }) { Text(getString(R.string.btn_open_print_settings)) } },
                            dismissButton = { TextButton(onClick = { showReminder = false }) { Text(getString(R.string.reminder_later)) } },
                        )
                    }
                }

                if (showReport) com.mmetem55.prytinq.ui.screens.ReportDialog { showReport = false }

                LaunchedEffect(Unit) {
                    handleIntent(intent)
                    if (attached && state is UsbPrinterManager.State.Idle) viewModel.connect()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // Widget buttons, launcher shortcuts, Quick Settings tiles and Assistant ("Prytinq ile tara").
        if (shortcuts.dispatch(intent, viewModel, scanVm)) return
        when (intent.action) {
            "android.hardware.usb.action.USB_DEVICE_ATTACHED" -> viewModel.connect()
            Intent.ACTION_SEND -> {
                val uri = intent.parcelableExtraCompat(Intent.EXTRA_STREAM) ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                if (uri != null) viewModel.importUris(listOf(uri))
                else {
                    // Text-only share (a page title and link, a note): print it as a small text document.
                    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                    if (!text.isNullOrBlank()) viewModel.importSharedText(text, intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: intent.getStringExtra(Intent.EXTRA_TITLE))
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = intent.parcelableListExtraCompat(Intent.EXTRA_STREAM)
                    ?: intent.clipData?.let { cd -> (0 until cd.itemCount).mapNotNull { cd.getItemAt(it).uri } }
                list?.let { viewModel.importUris(it) }
            }
            Intent.ACTION_VIEW -> intent.data?.let { viewModel.importUris(listOf(it)) }
        }
        // Consume so rotation / recreation does not re-import the same file.
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE || intent.action == Intent.ACTION_VIEW) {
            intent.action = Intent.ACTION_MAIN
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.parcelableExtraCompat(key: String): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) getParcelableExtra(key, Uri::class.java) else getParcelableExtra(key)

    @Suppress("DEPRECATION")
    private fun Intent.parcelableListExtraCompat(key: String): List<Uri>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) getParcelableArrayListExtra(key, Uri::class.java) else getParcelableArrayListExtra(key)

    private fun openNotificationSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
    }

    private fun openPrintSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_PRINT_SETTINGS)) }
            .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }
}
