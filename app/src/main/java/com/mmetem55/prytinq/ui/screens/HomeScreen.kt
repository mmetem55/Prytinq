package com.mmetem55.prytinq.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.vector.ImageVector
import com.mmetem55.prytinq.printer.ActivePrinter
import com.mmetem55.prytinq.driver.hp.AgentType
import com.mmetem55.prytinq.printer.Brand
import com.mmetem55.prytinq.transport.net.NetworkPrinter
import com.mmetem55.prytinq.printer.Transport
import com.mmetem55.prytinq.driver.hp.InkAgent
import com.mmetem55.prytinq.driver.hp.PrinterCondition
import com.mmetem55.prytinq.driver.hp.PrinterIdentity
import com.mmetem55.prytinq.driver.hp.PrinterStatus
import com.mmetem55.prytinq.ui.CleaningState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.print.JobStage
import com.mmetem55.prytinq.ui.ActiveJob
import com.mmetem55.prytinq.ui.JobStatus
import com.mmetem55.prytinq.ui.PrintJobEntry
import com.mmetem55.prytinq.transport.usb.UsbPrinterManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: UsbPrinterManager.State,
    attached: Boolean,
    jobs: List<PrintJobEntry>,
    activeJob: ActiveJob?,
    importing: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onTestPrint: () -> Unit,
    onPickDocuments: () -> Unit,
    onPickPhotos: () -> Unit,
    scanSupported: Boolean,
    onScanDocument: () -> Unit,
    onScanPhoto: () -> Unit,
    onCancelJob: () -> Unit,
    onOpenPrintSettings: () -> Unit,
    printerStatus: PrinterStatus?,
    cleaning: CleaningState,
    onRefreshStatus: () -> Unit,
    onOpenCleaning: () -> Unit,
    onCloseCleaning: () -> Unit,
    onRunCleaning: (Int) -> Unit,
    onPrintCheck: () -> Unit,
    onRunAlign: () -> Unit = {},
    serviceEnabled: Boolean,
    onClearHistory: () -> Unit,
    active: ActivePrinter?,
    networkPrinters: List<NetworkPrinter>,
    selectedPrinter: String?,
    searching: Boolean,
    onSelectPrinter: (String?) -> Unit,
    onForgetPrinter: (String) -> Unit,
    onAddPrinter: (String, (Boolean) -> Unit) -> Unit,
    onRescan: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCreator: () -> Unit = {},
    btPrinters: List<com.mmetem55.prytinq.transport.bluetooth.BtPrinter>,
    btAllPaired: () -> List<com.mmetem55.prytinq.transport.bluetooth.BtPrinter>,
    btPermitted: () -> Boolean,
    onBtRequestPermission: () -> Unit,
    onBtOpenSettings: () -> Unit,
    onBtPick: (com.mmetem55.prytinq.transport.bluetooth.BtPrinter) -> Unit,
    onBtForget: (String) -> Unit,
    onBtCheckStatus: (String) -> Unit = {},
    onOpenConnectTools: () -> Unit = {},
    inkPagesLeft: com.mmetem55.prytinq.print.ink.InkPagesLeft? = null,
    queue: List<com.mmetem55.prytinq.print.queue.QueuedJob<JobStage>> = emptyList(),
    onQueueCancel: (Long) -> Unit = {},
    onQueueRetry: (Long) -> Unit = {},
    onQueueDismiss: (Long) -> Unit = {},
    onQueueClear: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (cleaning.open) MaintenanceWizard(cleaning, activeJob != null, onRunCleaning, onRunAlign, onPrintCheck, onCloseCleaning)
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringRes(R.string.app_name), fontWeight = FontWeight.Bold) },
                actions = {
                    androidx.compose.material3.IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = stringRes(R.string.s_title), modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
        LazyColumn(
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item { HeroCard(state, attached, active, onConnect, onDisconnect) }
            item {
                Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActionTile(Icons.Filled.Article, stringRes(R.string.action_print_document), stringRes(R.string.action_print_document_desc), onPickDocuments, Modifier.weight(1f).fillMaxHeight())
                    ActionTile(Icons.Filled.Image, stringRes(R.string.action_print_photo), stringRes(R.string.action_print_photo_desc), onPickPhotos, Modifier.weight(1f).fillMaxHeight())
                }
            }
            item {
                Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val sub = stringRes(R.string.scan_unsupported_short)
                    ActionTile(ScanDocumentIcon, stringRes(R.string.action_scan_document), if (scanSupported) stringRes(R.string.action_scan_document_desc) else sub, onScanDocument, Modifier.weight(1f).fillMaxHeight(), enabled = scanSupported)
                    ActionTile(ScanPhotoIcon, stringRes(R.string.action_scan_photo), if (scanSupported) stringRes(R.string.action_scan_photo_desc) else sub, onScanPhoto, Modifier.weight(1f).fillMaxHeight(), enabled = scanSupported)
                }
            }
            if (importing) item { ProgressLine(stringRes(R.string.importing), null) }
            if (queue.isNotEmpty()) item { JobQueueCard(queue, onQueueCancel, onQueueRetry, onQueueDismiss, onQueueClear) }
            else if (activeJob != null) item { ActiveJobCard(activeJob, onCancelJob) }
            if (!serviceEnabled) item { ServiceCard(onOpenPrintSettings) }
            item { PrintersCard(state, attached, active, networkPrinters, searching, onSelectPrinter, onForgetPrinter, onAddPrinter, onConnect, onRescan, btPrinters, btAllPaired, btPermitted, onBtRequestPermission, onBtOpenSettings, onBtPick, onBtForget, onBtCheckStatus) }
            if (active != null && active.connected) {
                item { InkCard(printerStatus, onRefreshStatus, inkPagesLeft) }
                if (active.isHpUsb && state is UsbPrinterManager.State.Connected) {
                    item { MaintenanceCard(state.info.identity, onOpenCleaning, onPrintCheck, onTestPrint, activeJob != null) }
                } else {
                    item { OutlinedButton(onClick = onTestPrint, enabled = activeJob == null, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.btn_test_print)) } }
                    if (active.transport == com.mmetem55.prytinq.printer.Transport.USB &&
                        (active.escprUsb || (active.gp != null && active.brand == com.mmetem55.prytinq.printer.Brand.EPSON))) {
                        item { OutlinedButton(onClick = onOpenCleaning, enabled = activeJob == null, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.btn_clean_heads)) } }
                    }
                }
            }
            item { OutlinedButton(onClick = onOpenCreator, modifier = Modifier.fillMaxWidth()) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringRes(R.string.studio_title), fontWeight = FontWeight.SemiBold)
                    Text(
                        listOf(R.string.studio_tab_qr, R.string.studio_tab_barcode, R.string.studio_tab_photo, R.string.studio_tab_collage, R.string.studio_tab_calendar).map { stringRes(it) }.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            } }
            item { OutlinedButton(onClick = onOpenConnectTools, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.tools_tools_entry)) } }
            item { JobsCard(jobs, onClearHistory) }
        }
        }
    }
}

/** Maker logo shown for the active printer: HP circle, Epson and Canon wordmarks, or a plain printer icon. */
@Composable
internal fun BrandLogo(brand: Brand?, modifier: Modifier = Modifier) {
    when (brand) {
        Brand.HP -> Image(painterResource(R.drawable.hp_logo), contentDescription = "HP", modifier = modifier.size(38.dp))
        Brand.EPSON -> Image(painterResource(R.drawable.epson_logo), contentDescription = "Epson", modifier = modifier.width(46.dp))
        Brand.CANON -> Image(painterResource(R.drawable.canon_logo), contentDescription = "Canon", modifier = modifier.width(52.dp))
        else -> Icon(Icons.Filled.Print, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier.size(30.dp))
    }
}

/** Big card at the top: which printer, is it ready, and the one button that makes sense right now. */
@Composable
private fun HeroCard(
    state: UsbPrinterManager.State,
    attached: Boolean,
    active: ActivePrinter?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val status = active?.status
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.surface, CircleShape), contentAlignment = Alignment.Center) {
                    BrandLogo(if (active?.connected == true) active.brand else null)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        active?.name ?: stringRes(R.string.hero_no_printer),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val ok = active?.connected == true && (status == null || status.condition == PrinterCondition.IDLE || status.condition == PrinterCondition.LOW_INK)
                        Box(Modifier.size(9.dp).background(
                            when {
                                state is UsbPrinterManager.State.Error && active == null || state is UsbPrinterManager.State.PermissionDenied -> MaterialTheme.colorScheme.error
                                ok -> Color(0xFF2E9E4F)
                                active != null && active.connected -> Color(0xFFE6A100)
                                else -> MaterialTheme.colorScheme.outline
                            }, CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                active != null && active.connected && status != null -> conditionLabel(status.condition)
                                active != null && active.transport == Transport.WIFI -> stringRes(if (active.connected) R.string.wifi_ready else R.string.wifi_unreachable)
                                active != null && active.transport == Transport.BLUETOOTH -> stringRes(if (active.connected) R.string.bt_ready else R.string.bt_off)
                                else -> statusLabel(state, attached)
                            },
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                    }
                }
            }
            if (active != null && active.connected) {
                Text(
                    when {
                        active.isHpUsb && active.family.isNotBlank() -> stringRes(R.string.badge_family, active.family)
                        else -> (active.gp?.brandName ?: active.brand.displayName).ifBlank { "IPP" } + " · " + stringRes(when (active.transport) { Transport.WIFI -> R.string.transport_wifi; Transport.BLUETOOTH -> R.string.transport_bluetooth; else -> R.string.transport_usb })
                    },
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    active.usbIdentity?.let { id ->
                        (state as? UsbPrinterManager.State.Connected)?.info?.let { info ->
                            InfoRow(stringRes(R.string.device_usb_id), "%04X:%04X".format(info.device.vendorId, info.device.productId))
                            runCatching { info.device.serialNumber }.getOrNull()?.let { InfoRow(stringRes(R.string.device_serial), it) }
                            if (active.isHpUsb) info.deviceId?.let { InfoRow(stringRes(R.string.device_ieee), it.trim().trimEnd(';').split(';').joinToString("\n")) }
                        }
                    }
                    active.network?.let { InfoRow(stringRes(R.string.device_address), "${it.host}:${it.port}") }
                }
                if (active.transport == Transport.USB) OutlinedButton(onClick = onDisconnect) { Text(stringRes(R.string.btn_disconnect)) }
            } else if (state is UsbPrinterManager.State.AwaitingPermission) {
                ProgressLine(stringRes(R.string.status_waiting_permission), null)
            } else {
                Text(
                    stringRes(if (attached) R.string.hero_attached_hint else R.string.hero_plug_hint),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                )
                if (attached) Button(onClick = onConnect, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Usb, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringRes(R.string.btn_connect))
                }
            }
        }
    }
}

/** Every printer the app can use right now: the USB one and the ones found on Wi-Fi; tap to switch. */
@Composable
private fun PrintersCard(
    state: UsbPrinterManager.State,
    attached: Boolean,
    active: ActivePrinter?,
    nets: List<NetworkPrinter>,
    searching: Boolean,
    onSelect: (String?) -> Unit,
    onForget: (String) -> Unit,
    onAdd: (String, (Boolean) -> Unit) -> Unit,
    onConnectUsb: () -> Unit,
    onRescan: () -> Unit,
    bts: List<com.mmetem55.prytinq.transport.bluetooth.BtPrinter>,
    btAll: () -> List<com.mmetem55.prytinq.transport.bluetooth.BtPrinter>,
    btPermitted: () -> Boolean,
    onBtRequestPermission: () -> Unit,
    onBtOpenSettings: () -> Unit,
    onBtPick: (com.mmetem55.prytinq.transport.bluetooth.BtPrinter) -> Unit,
    onBtForget: (String) -> Unit,
    onBtCheckStatus: (String) -> Unit = {},
) {
    var addingBt by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var adding by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringRes(R.string.section_printers), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(6.dp))
                    // Spinner while searching (about 20 s); tap it, or the refresh icon afterwards, to search again.
                    androidx.compose.material3.IconButton(onClick = onRescan) {
                        if (searching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Filled.Refresh, contentDescription = stringRes(R.string.btn_refresh), modifier = Modifier.size(20.dp))
                    }
                }
                Row {
                    TextButton(onClick = { addingBt = true }) { Text(stringRes(R.string.btn_add_bluetooth)) }
                    TextButton(onClick = { adding = true }) { Text(stringRes(R.string.btn_add_printer)) }
                }
            }
            val usbConnected = state is UsbPrinterManager.State.Connected
            if (usbConnected || attached) {
                val sel = active?.transport == Transport.USB
                PrinterRow(
                    title = if (usbConnected) (state as UsbPrinterManager.State.Connected).info.identity.name else stringRes(R.string.printer_usb),
                    subtitle = stringRes(R.string.transport_usb), brand = (state as? UsbPrinterManager.State.Connected)?.info?.identity?.brand,
                    selected = sel, onClick = { if (usbConnected) onSelect(null) else onConnectUsb() }, onForget = null,
                )
            }
            nets.forEach { n ->
                PrinterRow(
                    title = n.name, subtitle = stringRes(R.string.transport_wifi) + " · " + n.host, brand = n.brand,
                    selected = active?.id == n.id, onClick = { onSelect(n.id) }, onForget = if (n.saved) ({ onForget(n.id) }) else null,
                )
            }
            val btStatuses by com.mmetem55.prytinq.transport.bluetooth.BtStatusBoard.all.collectAsState()
            bts.forEach { p ->
                val st = btStatuses[p.address]?.state
                val stText = when (st) {
                    com.mmetem55.prytinq.transport.bluetooth.BtState.READY -> R.string.bt_status_ready
                    com.mmetem55.prytinq.transport.bluetooth.BtState.PAPER_LOW -> R.string.bt_status_paper_low
                    com.mmetem55.prytinq.transport.bluetooth.BtState.COVER_OPEN -> R.string.bt_status_cover_open
                    com.mmetem55.prytinq.transport.bluetooth.BtState.PAPER_END -> R.string.bt_status_paper_end
                    com.mmetem55.prytinq.transport.bluetooth.BtState.ERROR -> R.string.bt_status_error
                    com.mmetem55.prytinq.transport.bluetooth.BtState.OFFLINE -> R.string.bt_status_offline
                    com.mmetem55.prytinq.transport.bluetooth.BtState.UNREACHABLE -> R.string.bt_status_unreachable
                    else -> null // unknown / status not supported: show nothing
                }
                PrinterRow(
                    title = p.name, subtitle = stringRes(R.string.transport_bluetooth) + (stText?.let { " · " + stringRes(it) } ?: ""), brand = p.brand,
                    selected = active?.id == p.id, onClick = { onSelect(p.id); onBtCheckStatus(p.address) }, onForget = { onBtForget(p.address) },
                )
            }
            if (nets.isEmpty() && bts.isEmpty() && !usbConnected && !attached) {
                Text(stringRes(R.string.no_printers_found), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            }
        }
    }
    if (adding) AddPrinterDialog(onAdd = onAdd, onClose = { adding = false })
    if (addingBt) BluetoothPickerDialog(btAll, btPermitted, onBtRequestPermission, onBtOpenSettings, { onBtPick(it); addingBt = false }, { addingBt = false })
}

@Composable
private fun PrinterRow(title: String, subtitle: String, brand: Brand?, selected: Boolean, onClick: () -> Unit, onForget: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.RadioButton(selected = selected, onClick = onClick)
        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.surface, CircleShape), contentAlignment = Alignment.Center) { BrandLogo(brand, Modifier.size(24.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        if (onForget != null) TextButton(onClick = onForget) { Text(stringRes(R.string.btn_forget)) }
    }
}

@Composable
private fun BluetoothPickerDialog(
    all: () -> List<com.mmetem55.prytinq.transport.bluetooth.BtPrinter>, permitted: () -> Boolean, onRequestPermission: () -> Unit,
    onSettings: () -> Unit, onPick: (com.mmetem55.prytinq.transport.bluetooth.BtPrinter) -> Unit, onClose: () -> Unit,
) {
    var list by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(if (permitted()) all() else emptyList()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringRes(R.string.btn_add_bluetooth)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringRes(if (permitted()) R.string.bt_picker_hint else R.string.bt_permission_hint))
                if (!permitted()) Button(onClick = onRequestPermission) { Text(stringRes(R.string.bt_grant)) }
                list.forEach { p ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(p) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                            Text(p.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (permitted() && list.isEmpty()) Text(stringRes(R.string.bt_none_paired), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { list = if (permitted()) all() else emptyList() }) { Text(stringRes(R.string.btn_refresh)) } },
        dismissButton = { Row { TextButton(onClick = onSettings) { Text(stringRes(R.string.bt_open_settings)) }; TextButton(onClick = onClose) { Text(stringRes(R.string.btn_cancel)) } } },
    )
}

@Composable
private fun AddPrinterDialog(onAdd: (String, (Boolean) -> Unit) -> Unit, onClose: () -> Unit) {
    var text by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    var busy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringRes(R.string.btn_add_printer)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringRes(R.string.add_printer_hint))
                androidx.compose.material3.OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true, enabled = !busy,
                    placeholder = { Text("192.168.1.20") }, modifier = Modifier.fillMaxWidth(),
                )
                if (busy) ProgressLine(stringRes(R.string.add_printer_checking), null)
            }
        },
        confirmButton = {
            Button(enabled = text.isNotBlank() && !busy, onClick = { busy = true; onAdd(text) { ok -> busy = false; if (ok) onClose() } }) { Text(stringRes(R.string.btn_add)) }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text(stringRes(R.string.btn_cancel)) } },
    )
}

@Composable
private fun ActionTile(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Card(
        modifier = modifier.clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else 0.55f),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(26.dp))
            }
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f))
            }
        }
    }
}

@Composable
internal fun ProgressLine(text: String, fraction: Float?) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (fraction == null) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            if (fraction == null) Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
        if (fraction != null) LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun ActiveJobCard(job: ActiveJob, onCancel: () -> Unit) {
    val indeterminate = job.stage == JobStage.CONNECTING
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f), CircleShape), contentAlignment = Alignment.Center) {
                    if (indeterminate) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                    else Text("${(job.fraction * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(job.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    Text(
                        stringRes(
                            when (job.stage) {
                                JobStage.RENDERING -> R.string.stage_rendering
                                JobStage.CONNECTING -> R.string.stage_connecting
                                JobStage.SENDING -> R.string.stage_sending
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                    )
                }
                TextButton(onClick = onCancel) { Text(stringRes(R.string.btn_cancel)) }
            }
            if (indeterminate) LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp), strokeCap = androidx.compose.ui.graphics.StrokeCap.Round)
            else LinearProgressIndicator(progress = { job.fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(8.dp), strokeCap = androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

@Composable
private fun ServiceCard(onOpenPrintSettings: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(20.dp)) {
            Text(stringRes(R.string.section_service), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Gap(8)
            Text(stringRes(R.string.service_hint), style = MaterialTheme.typography.bodyMedium)
            Gap(12)
            OutlinedButton(onClick = onOpenPrintSettings) { Text(stringRes(R.string.btn_open_print_settings)) }
        }
    }
}

@Composable
private fun JobsCard(jobs: List<PrintJobEntry>, onClear: () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringRes(R.string.section_jobs), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (jobs.isNotEmpty()) TextButton(onClick = onClear) { Text(stringRes(R.string.jobs_clear)) }
            }
            if (jobs.isEmpty()) {
                Text(stringRes(R.string.jobs_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            } else {
                jobs.forEachIndexed { i, job ->
                    if (i > 0) HorizontalDivider(Modifier.padding(start = 72.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    JobRow(job)
                }
            }
        }
    }
}

@Composable
private fun JobRow(job: PrintJobEntry) {
    val color = when (job.status) {
        JobStatus.COMPLETED -> Color(0xFF2E9E4F)
        JobStatus.FAILED -> MaterialTheme.colorScheme.error
        JobStatus.SENDING -> MaterialTheme.colorScheme.primary
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(color.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
            when (job.status) {
                JobStatus.SENDING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                JobStatus.COMPLETED -> Icon(Icons.Filled.CheckCircle, null, tint = color, modifier = Modifier.size(22.dp))
                JobStatus.FAILED -> Icon(Icons.Filled.Error, null, tint = color, modifier = Modifier.size(22.dp))
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(job.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(
                android.text.format.DateUtils.formatDateTime(
                    androidx.compose.ui.platform.LocalContext.current, job.id,
                    android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_MONTH,
                ),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            job.ink?.let { u ->
                Text(
                    stringRes(R.string.inkest_job_use, job.sides, inkPercentText(u.total * 100f)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            stringRes(
                when (job.status) {
                    JobStatus.SENDING -> R.string.job_status_sending
                    JobStatus.COMPLETED -> R.string.job_status_completed
                    JobStatus.FAILED -> R.string.job_status_failed
                }
            ),
            style = MaterialTheme.typography.labelLarge, color = color,
        )
    }
}

@Composable
private fun statusLabel(state: UsbPrinterManager.State, attached: Boolean): String = when (state) {
    is UsbPrinterManager.State.Connected -> stringRes(R.string.status_connected, state.info.identity.name)
    is UsbPrinterManager.State.AwaitingPermission -> stringRes(R.string.status_waiting_permission)
    is UsbPrinterManager.State.PermissionDenied -> stringRes(R.string.status_permission_denied)
    is UsbPrinterManager.State.Error ->
        if (state.message == "no_device") stringRes(R.string.status_no_printer) else stringRes(R.string.status_claim_failed)
    UsbPrinterManager.State.Idle -> if (attached) stringRes(R.string.status_attached) else stringRes(R.string.status_not_connected)
}


internal fun inkColor(type: Int): Color = when (type) {
    AgentType.BLACK, AgentType.PHOTO_BLACK -> Color(0xFF333333)
    AgentType.CYAN -> Color(0xFF00A3D9)
    AgentType.MAGENTA -> Color(0xFFD6197F)
    AgentType.YELLOW -> Color(0xFFE6B800)
    AgentType.CMY -> Color(0xFF7A4FD6)
    AgentType.KCM -> Color(0xFF3F7F7F)
    else -> Color(0xFF607D8B)
}

@Composable
internal fun agentName(a: InkAgent): String = stringRes(
    if (a.labelRes != 0) a.labelRes else when (a.type) {
        AgentType.BLACK -> R.string.ink_black
        AgentType.CMY -> R.string.ink_tricolor
        AgentType.KCM -> R.string.ink_photo
        AgentType.CYAN -> R.string.ink_cyan
        AgentType.MAGENTA -> R.string.ink_magenta
        AgentType.YELLOW -> R.string.ink_yellow
        AgentType.PHOTO_BLACK -> R.string.ink_photo_black
        else -> R.string.ink_other
    }
)

@Composable
private fun conditionLabel(c: PrinterCondition): String = stringRes(
    when (c) {
        PrinterCondition.IDLE -> R.string.cond_idle
        PrinterCondition.BUSY -> R.string.cond_busy
        PrinterCondition.PRINTING -> R.string.cond_printing
        PrinterCondition.WARMING_UP -> R.string.cond_warming
        PrinterCondition.POWER_SAVE -> R.string.cond_power_save
        PrinterCondition.CLEANING -> R.string.cond_cleaning
        PrinterCondition.OUT_OF_PAPER -> R.string.cond_no_paper
        PrinterCondition.PAPER_JAM -> R.string.cond_jam
        PrinterCondition.COVER_OPEN -> R.string.cond_cover
        PrinterCondition.CARRIAGE_STALL -> R.string.cond_carriage
        PrinterCondition.CARTRIDGE_MISSING -> R.string.cond_cart_missing
        PrinterCondition.CARTRIDGE_PROBLEM -> R.string.cond_cart_problem
        PrinterCondition.OUT_OF_INK -> R.string.cond_out_of_ink
        PrinterCondition.LOW_INK -> R.string.cond_low_ink
        PrinterCondition.ERROR -> R.string.cond_error
        PrinterCondition.UNKNOWN -> R.string.cond_unknown
    }
)

@Composable
private fun InkCard(status: PrinterStatus?, onRefresh: () -> Unit, pagesLeft: com.mmetem55.prytinq.print.ink.InkPagesLeft? = null) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringRes(R.string.section_ink), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onRefresh) { Text(stringRes(R.string.btn_refresh)) }
            }
            if (status == null || !status.hasInkData) {
                Text(stringRes(R.string.ink_unavailable), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (status != null) Text(conditionLabel(status.condition), style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(
                    conditionLabel(status.condition), style = MaterialTheme.typography.bodyMedium,
                    color = if (status.condition == PrinterCondition.IDLE) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                status.agents.filter { !it.isMissing }.forEach { a ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(agentName(a), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (a.isLow) stringRes(R.string.ink_level_low, a.levelPercent) else "${a.levelPercent}%",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (a.isLow) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { (a.levelPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(8.dp),
                            color = inkColor(a.type),
                        )
                    }
                }
                if (pagesLeft != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringRes(R.string.inkest_pages_left, pagesLeft.pages), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            stringRes(R.string.inkest_pages_left_by, agentName(pagesLeft.limiting)) + " · " +
                                stringRes(if (pagesLeft.fromHistory) R.string.inkest_basis_history else R.string.inkest_basis_iso),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (status.agents.none { it.type == AgentType.CMY || it.type == AgentType.CYAN || it.type == AgentType.KCM }) {
                    Text(stringRes(R.string.ink_no_color), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun MaintenanceCard(
    identity: PrinterIdentity,
    onClean: () -> Unit,
    onCheckPage: () -> Unit,
    onTestPage: () -> Unit,
    jobActive: Boolean,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringRes(R.string.section_maintenance), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            val canClean = com.mmetem55.prytinq.driver.hp.HpMaintenance.cleanChunks(identity.cleanType, 1) != null
            Button(onClick = onClean, enabled = canClean && !jobActive, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.btn_clean_heads)) }
            if (!canClean) Text(stringRes(R.string.clean_unsupported), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onCheckPage, enabled = !jobActive, modifier = Modifier.weight(1f)) { Text(stringRes(R.string.btn_check_page)) }
                OutlinedButton(onClick = onTestPage, enabled = !jobActive, modifier = Modifier.weight(1f)) { Text(stringRes(R.string.btn_test_print)) }
            }
            val canAlign = identity.alignType == 1
            OutlinedButton(onClick = onClean, enabled = canAlign && !jobActive, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.btn_align_heads)) }
            if (!canAlign) Text(
                stringRes(if (identity.alignType == -1 || identity.alignType == 0) R.string.align_unsupported_model else R.string.align_not_ported),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
