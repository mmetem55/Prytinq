package com.mmetem55.prytinq.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.printer.Brand
import com.mmetem55.prytinq.printer.Transport
import com.mmetem55.prytinq.ui.ConnectToolsViewModel
import com.mmetem55.prytinq.transport.wifi.DiagItem
import com.mmetem55.prytinq.transport.wifi.DiagLevel
import com.mmetem55.prytinq.transport.wifi.HpWifiSetup
import com.mmetem55.prytinq.transport.wifi.WifiDirect

/**
 * Connection tools: (1) Wi-Fi Direct / the printer's own access point, (2) sending the home Wi-Fi to a printer (HP over LEDM; web page guide for the
 * rest), (3) the "printer not found?" checklist.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectToolsScreen(vm: ConnectToolsViewModel, onBack: () -> Unit, onAddPrinter: (String, (Boolean) -> Unit) -> Unit) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var web by rememberSaveable { mutableStateOf<String?>(null) }
    val webHost = web
    if (webHost != null) {
        PrinterWebPage(webHost, onClose = { web = null })
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringRes(R.string.tools_tools_title), fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringRes(R.string.tools_back)) } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                listOf(R.string.tools_tab_direct, R.string.tools_tab_setup, R.string.tools_tab_printer, R.string.tools_tab_diag, R.string.tools_tab_pair).forEachIndexed { i, r ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(stringRes(r), maxLines = 1) })
                }
            }
            when (tab) {
                0 -> DirectTab(vm, onAddPrinter, onOpenWeb = { web = it })
                1 -> SetupTab(vm, onAddPrinter, onOpenWeb = { web = it })
                2 -> PrinterTab(vm, onOpenWeb = { web = it })
                3 -> DiagTab(vm)
                else -> PairTab(vm, onAddPrinter)
            }
        }
    }
}

private val tabPadding = PaddingValues(16.dp)

// ------------------------------------------------------------------------------------------------ Wi-Fi Direct

@Composable
private fun DirectTab(vm: ConnectToolsViewModel, onAddPrinter: (String, (Boolean) -> Unit) -> Unit, onOpenWeb: (String) -> Unit) {
    val d = vm.direct
    val peers by d.peers.collectAsState()
    val phase by d.phase.collectAsState()
    val ap by d.ap.collectAsState()
    var ssid by rememberSaveable { mutableStateOf("") }
    var pass by rememberSaveable { mutableStateOf("") }
    var addMsg by remember { mutableStateOf<Int?>(null) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { d.start() }
    DisposableEffect(Unit) { onDispose { d.stop() } }

    LazyColumn(contentPadding = tabPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Note(R.string.tools_direct_intro) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { if (d.hasPermission()) d.start() else perm.launch(d.permissions()) }) { Text(stringRes(R.string.tools_direct_search)) }
                if (phase is WifiDirect.Phase.Connected || phase is WifiDirect.Phase.Connecting) OutlinedButton(onClick = { d.disconnect() }) { Text(stringRes(R.string.tools_direct_disconnect)) }
                if (phase is WifiDirect.Phase.Discovering || phase is WifiDirect.Phase.Connecting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
        item {
            when (val p = phase) {
                is WifiDirect.Phase.Failed -> Text(
                    stringRes(when (p.code) { -1 -> R.string.tools_direct_err_perm; -2 -> R.string.tools_direct_err_unavailable; 2 -> R.string.tools_direct_err_busy; else -> R.string.tools_direct_err_generic }),
                    color = MaterialTheme.colorScheme.error,
                )
                is WifiDirect.Phase.Connecting -> Text(stringRes(R.string.tools_direct_connecting, p.name) + "\n" + stringRes(R.string.tools_direct_pbc_hint))
                is WifiDirect.Phase.Connected -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringRes(R.string.tools_direct_connected, p.name), fontWeight = FontWeight.SemiBold)
                        if (p.host != null) {
                            Text(stringRes(R.string.tools_direct_host, p.host))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { onAddPrinter(p.host) { ok -> addMsg = if (ok) R.string.tools_added else R.string.tools_not_found } }) { Text(stringRes(R.string.tools_add_printer)) }
                                OutlinedButton(onClick = { onOpenWeb(p.host) }) { Text(stringRes(R.string.tools_open_web)) }
                            }
                        } else Text(stringRes(R.string.tools_direct_owner))
                    }
                }
                else -> {}
            }
        }
        addMsg?.let { m -> item { Text(stringRes(m)) } }
        if (peers.isNotEmpty()) item { Text(stringRes(R.string.tools_direct_nearby), style = MaterialTheme.typography.titleSmall) }
        items(peers.distinctBy { it.address }, key = { it.address }) { p ->
            Card(onClick = { d.connect(p) }, Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.padding(14.dp)) {
                    Text(p.name.ifBlank { p.address }, fontWeight = FontWeight.SemiBold)
                    val tag = buildList {
                        if (p.brand != Brand.OTHER) add(p.brand.displayName)
                        add(stringRes(if (p.printerLike) R.string.tools_direct_looks_printer else R.string.tools_direct_other_device))
                    }.joinToString(" · ")
                    Text(tag, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)); Text(stringRes(R.string.tools_ap_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
        item { Note(if (d.apSupported()) R.string.tools_ap_intro else R.string.tools_ap_needs_10) }
        if (d.apSupported()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(ssid, { ssid = it }, Modifier.fillMaxWidth(), label = { Text(stringRes(R.string.tools_ap_ssid)) }, singleLine = true)
                    OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text(stringRes(R.string.tools_ap_pass)) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    Text(stringRes(R.string.tools_ap_pass_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = ssid.isNotBlank(), onClick = { d.joinAccessPoint(ssid.trim(), pass) }) { Text(stringRes(R.string.tools_ap_join)) }
                        if (ap !is WifiDirect.ApPhase.Idle) OutlinedButton(onClick = { d.leaveAccessPoint() }) { Text(stringRes(R.string.tools_ap_leave)) }
                        if (ap is WifiDirect.ApPhase.Joining) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                    when (val a = ap) {
                        is WifiDirect.ApPhase.Failed -> Text(stringRes(R.string.tools_ap_failed), color = MaterialTheme.colorScheme.error)
                        is WifiDirect.ApPhase.Joined -> {
                            Text(stringRes(R.string.tools_ap_joined, a.ssid, a.host ?: "?"), fontWeight = FontWeight.SemiBold)
                            if (a.host != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { onAddPrinter(a.host) { ok -> addMsg = if (ok) R.string.tools_added else R.string.tools_not_found } }) { Text(stringRes(R.string.tools_add_printer)) }
                                OutlinedButton(onClick = { onOpenWeb(a.host) }) { Text(stringRes(R.string.tools_open_web)) }
                            }
                            Text(stringRes(R.string.tools_ap_bound_note), style = MaterialTheme.typography.bodySmall)
                        }
                        else -> {}
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ Wi-Fi setup

@Composable
private fun SetupTab(vm: ConnectToolsViewModel, onAddPrinter: (String, (Boolean) -> Unit) -> Unit, onOpenWeb: (String) -> Unit) {
    val ui by vm.setup.collectAsState()
    val printer by vm.active.collectAsState()
    var host by rememberSaveable { mutableStateOf(printer?.network?.host.orEmpty()) }
    val hpTools = printer == null || printer?.brand == Brand.HP
    var selected by remember { mutableStateOf<HpWifiSetup.Network?>(null) }
    var pass by rememberSaveable { mutableStateOf("") }
    var addMsg by remember { mutableStateOf<Int?>(null) }

    LazyColumn(contentPadding = tabPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Note(R.string.tools_setup_intro) }
        item { Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(printer?.let { stringRes(R.string.tools_setup_detected, it.name) } ?: stringRes(R.string.tools_setup_not_detected), fontWeight = FontWeight.SemiBold)
                Text(stringRes(when (printer?.brand) {
                    null -> R.string.tools_guide_none
                    Brand.HP -> R.string.tools_guide_hp
                    Brand.EPSON -> R.string.tools_guide_epson
                    Brand.CANON -> R.string.tools_guide_canon
                    Brand.OTHER -> R.string.tools_guide_generic
                }))
            }
        } }
        if (ui.stage == 0 && !hpTools) {
            item { Text(stringRes(R.string.tools_setup_web_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text(stringRes(R.string.tools_setup_host)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedButton(enabled = host.isNotBlank(), onClick = { onOpenWeb(host.trim()) }) { Text(stringRes(R.string.tools_open_web)) }
                }
            }
        }
        if (ui.stage == 0 && hpTools) {
            item { Text(stringRes(R.string.tools_setup_hp_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            item { Note(R.string.tools_setup_hp_intro) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !ui.busy && vm.usbConnected(), onClick = { vm.startSetup(null) }) { Text(stringRes(R.string.tools_setup_via_usb)) }
                    if (!vm.usbConnected()) Text(stringRes(R.string.tools_setup_usb_hint), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text(stringRes(R.string.tools_setup_host)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = !ui.busy && host.isNotBlank(), onClick = { vm.startSetup(host.trim()) }) { Text(stringRes(R.string.tools_setup_via_net)) }
                        OutlinedButton(enabled = host.isNotBlank(), onClick = { onOpenWeb(host.trim()) }) { Text(stringRes(R.string.tools_open_web)) }
                        if (ui.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                    ui.error?.let { Text(stringRes(it) + (ui.errorDetail?.let { d -> "\n($d)" } ?: ""), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        if (ui.stage == 1) {
            item { Text(stringRes(R.string.tools_setup_pick), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            if (ui.networks.isEmpty()) item { Text(stringRes(R.string.tools_setup_none)) }
            items(ui.networks.distinctBy { it.ssid }, key = { it.ssid }) { n ->
                Card(onClick = { selected = n; pass = "" }, Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = if (selected?.ssid == n.ssid) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.padding(14.dp)) {
                        Text(n.ssid, fontWeight = FontWeight.SemiBold)
                        Text("${n.encryption} · ${n.mode} · ${n.signal}/5", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            selected?.let { sel ->
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!sel.encryption.equals("none", true)) OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text(stringRes(R.string.tools_setup_pass, sel.ssid)) },
                            singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(enabled = !ui.busy, onClick = { vm.sendNetwork(sel, pass) }) { Text(stringRes(R.string.tools_setup_send)) }
                            OutlinedButton(enabled = !ui.busy, onClick = { vm.resetSetup(); selected = null }) { Text(stringRes(R.string.tools_cancel)) }
                            if (ui.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                        if (ui.busy) Text(stringRes(R.string.tools_setup_waiting), style = MaterialTheme.typography.bodySmall)
                        ui.error?.let { Text(stringRes(it) + (ui.errorDetail?.let { d -> "\n($d)" } ?: ""), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
        if (ui.stage == 2) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringRes(R.string.tools_setup_sent, ui.ssid ?: ""), fontWeight = FontWeight.SemiBold)
                    val ip = ui.printerIp
                    if (ip != null) {
                        Text(stringRes(R.string.tools_setup_ip, ip))
                        Button(onClick = { onAddPrinter(ip) { ok -> addMsg = if (ok) R.string.tools_added else R.string.tools_not_found } }) { Text(stringRes(R.string.tools_add_printer)) }
                    } else Text(stringRes(R.string.tools_setup_no_ip))
                    addMsg?.let { Text(stringRes(it)) }
                    OutlinedButton(onClick = { vm.resetSetup(); selected = null }) { Text(stringRes(R.string.tools_setup_again)) }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ my printer

@Composable
private fun PrinterTab(vm: ConnectToolsViewModel, onOpenWeb: (String) -> Unit) {
    val p by vm.active.collectAsState()
    val ctx = LocalContext.current
    val a = p
    val lName = stringRes(R.string.tools_pr_name); val lMaker = stringRes(R.string.tools_pr_maker); val lConn = stringRes(R.string.tools_pr_conn)
    val lAddr = stringRes(R.string.tools_pr_addr); val lState = stringRes(R.string.tools_pr_state)
    val vConn = stringRes(when (a?.transport) { Transport.WIFI -> R.string.transport_wifi; Transport.BLUETOOTH -> R.string.transport_bluetooth; else -> R.string.transport_usb })
    val vState = stringRes(if (a?.connected == true) R.string.widget_connected else R.string.widget_not_connected)
    val rows = if (a == null) emptyList() else buildList {
        add(lName to a.name)
        if (a.brand != Brand.OTHER) add(lMaker to a.brand.displayName)
        add(lConn to vConn)
        a.network?.let { add(lAddr to "${it.host}:${it.port}") }
        a.bluetooth?.let { add(lAddr to it.address) }
        add(lState to vState)
    }
    LazyColumn(contentPadding = tabPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (a == null) {
            item { Note(R.string.tools_pr_none) }
            return@LazyColumn
        }
        item {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { rows.forEach { (k, v) -> InfoRow(k, v) } }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                a.network?.host?.let { h -> OutlinedButton(onClick = { onOpenWeb(h) }) { Text(stringRes(R.string.tools_open_web)) } }
                OutlinedButton(onClick = {
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("prytinq-printer", rows.joinToString("\n") { "${it.first}: ${it.second}" }))
                }) { Text(stringRes(R.string.tools_pr_copy)) }
            }
        }
        item { Note(R.string.tools_pr_hint) }
    }
}

// ------------------------------------------------------------------------------------------------ diagnostics

@Composable
private fun DiagTab(vm: ConnectToolsViewModel) {
    val ctx = LocalContext.current
    val items by vm.diag.collectAsState()
    val running by vm.diagRunning.collectAsState()
    var target by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = tabPadding, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Note(R.string.tools_diag_intro) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(target, { target = it }, Modifier.fillMaxWidth(), label = { Text(stringRes(R.string.tools_diag_target)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(enabled = !running, onClick = { vm.runDiagnostics(target) }) { Text(stringRes(R.string.tools_diag_run)) }
                    if (running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    if (items.isNotEmpty() && !running) {
                        IconButton(onClick = {
                            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("prytinq-diagnostics", vm.diagnosticsReport()))
                        }) { Icon(Icons.Filled.ContentCopy, contentDescription = stringRes(R.string.tools_diag_copy)) }
                        IconButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, vm.diagnosticsReport())
                            ctx.startActivity(Intent.createChooser(send, null))
                        }) { Icon(Icons.Filled.Share, contentDescription = stringRes(R.string.tools_diag_share)) }
                    }
                }
            }
        }
        items(items) { DiagCard(it) }
    }
}

@Composable
private fun DiagCard(it: DiagItem) {
    val (icon, tint) = when (it.level) {
        DiagLevel.OK -> Icons.Filled.CheckCircle to MaterialTheme.colorScheme.primary
        DiagLevel.WARN -> Icons.Filled.Warning to MaterialTheme.colorScheme.tertiary
        DiagLevel.FAIL -> Icons.Filled.Error to MaterialTheme.colorScheme.error
        DiagLevel.INFO -> Icons.Filled.Info to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f)) {
                Text(stringRes(it.title), fontWeight = FontWeight.SemiBold)
                Text(it.detail, style = MaterialTheme.typography.bodyMedium)
                it.fix?.let { f -> Spacer(Modifier.height(4.dp)); Text("→ " + stringRes(f), style = MaterialTheme.typography.bodySmall, color = tint) }
            }
        }
    }
}

@Composable
private fun Note(res: Int) {
    Text(stringRes(res), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ------------------------------------------------------------------------------------------------ printer web page

/** A printer on a private address is OK to open; anything else (public hosts, hostnames) is refused. */
internal fun isPrivateAddress(host: String): Boolean {
    val p = host.split('.').mapNotNull { it.toIntOrNull() }
    if (p.size != 4 || p.any { it !in 0..255 }) return false
    return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) || (p[0] == 169 && p[1] == 254)
}

/**
 * The printer's own web page (its Wi-Fi setup page) inside the app. Restricted on purpose: private IPv4 addresses only, no leaving that host, no file
 * access, no JavaScript bridge, nothing saved.
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrinterWebPage(host: String, onClose: () -> Unit) {
    var https by rememberSaveable { mutableStateOf(false) }
    var sslHandler by remember { mutableStateOf<SslErrorHandler?>(null) }
    val allowed = isPrivateAddress(host.trim())
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(host, maxLines = 1) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringRes(R.string.tools_back)) } },
                actions = { TextButton(onClick = { https = !https }) { Text(if (https) "HTTPS" else "HTTP") } },
            )
        },
    ) { pad ->
        if (!allowed) {
            Text(stringRes(R.string.tools_web_private_only), Modifier.padding(pad).padding(16.dp))
            return@Scaffold
        }
        sslHandler?.let { h ->
            AlertDialog(
                onDismissRequest = { h.cancel(); sslHandler = null },
                title = { Text(stringRes(R.string.tools_web_ssl_title)) },
                text = { Text(stringRes(R.string.tools_web_ssl_text, host)) },
                confirmButton = { TextButton(onClick = { h.proceed(); sslHandler = null }) { Text(stringRes(R.string.tools_web_ssl_continue)) } },
                dismissButton = { TextButton(onClick = { h.cancel(); sslHandler = null }) { Text(stringRes(R.string.tools_cancel)) } },
            )
        }
        AndroidView(
            modifier = Modifier.padding(pad).fillMaxSize(),
            factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true      // printers' setup pages need it
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.domStorageEnabled = false
                    @Suppress("DEPRECATION") run { settings.saveFormData = false; settings.savePassword = false }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.host != host.trim()
                        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) { sslHandler = handler }
                    }
                }
            },
            update = { w ->
                val url = (if (https) "https://" else "http://") + host.trim() + "/"
                if (w.tag != url) { w.tag = url; w.loadUrl(url) }
            },
            onRelease = { w -> w.clearCache(true); w.clearHistory(); w.destroy() },
        )
    }
}
