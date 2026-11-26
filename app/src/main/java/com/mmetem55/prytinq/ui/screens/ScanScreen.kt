package com.mmetem55.prytinq.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.scan.ScanColor
import com.mmetem55.prytinq.scan.ScanLog
import com.mmetem55.prytinq.scan.ScanPaper
import com.mmetem55.prytinq.scan.ScanSource
import com.mmetem55.prytinq.ui.ScanAuto
import com.mmetem55.prytinq.ui.ScanSendSettings
import com.mmetem55.prytinq.ui.ScanFormat
import com.mmetem55.prytinq.ui.ScanMode
import com.mmetem55.prytinq.ui.ScanPage
import com.mmetem55.prytinq.ui.ScanUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanScreen(
    ui: ScanUi,
    printerName: String?,
    connected: Boolean,
    dpiChoices: (List<Int>) -> List<Int>,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onSource: (ScanSource) -> Unit,
    onColor: (ScanColor) -> Unit,
    onDpi: (Int) -> Unit,
    onPaper: (String) -> Unit,
    onFormat: (ScanFormat) -> Unit,
    onScan: () -> Unit,
    onCancel: () -> Unit,
    onRemove: (Long) -> Unit,
    onRotate: (Long) -> Unit,
    onCrop: (Long) -> Unit,
    onOcr: () -> Unit,
    onDismissOcr: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onPrint: () -> Unit,
    onShowLog: (Boolean) -> Unit,
    onDismissError: () -> Unit,
    send: ScanSendSettings = ScanSendSettings(),
    onEmail: () -> Unit = {},
    onAuto: (ScanAuto) -> Unit = {},
    onEmailTo: (String) -> Unit = {},
    onPickFolder: () -> Unit = {},
    onClearFolder: () -> Unit = {},
) {
    val mode = ui.mode ?: return
    if (ui.showLog) LogDialog(onClose = { onShowLog(false) })
    ui.ocrText?.let { OcrDialog(it, onDismissOcr) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringRes(if (mode == ScanMode.DOCUMENT) R.string.action_scan_document else R.string.action_scan_photo), fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringRes(R.string.btn_back)) } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item { StatusCard(ui, printerName, connected, onRetry) }
            if (ui.error != null) item { ErrorCard(ui.error, onDismissError, { onShowLog(true) }) }
            val caps = ui.caps
            if (caps != null) {
                item { SettingsCard(ui, dpiChoices, onSource, onColor, onDpi, onPaper) }
                item { SendCard(send, onAuto, onEmailTo, onPickFolder, onClearFolder) }
            }
            if (ui.pages.isNotEmpty()) item { PagesCard(ui.pages, ui.scanning, onRemove, onRotate, onCrop) }
            if (caps != null) {
                item { ScanButtons(ui, onScan, onCancel) }
                if (ui.pages.isNotEmpty()) item { ResultCard(ui, onFormat, onSave, onShare, onPrint, onEmail, onOcr) }
            }
        }
    }
}

@Composable
private fun StatusCard(ui: ScanUi, printerName: String?, connected: Boolean, onRetry: () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (ui.probing) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
            Column(Modifier.weight(1f)) {
                Text(printerName ?: stringRes(R.string.scan_no_printer_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                val line = when {
                    !connected -> stringRes(R.string.scan_not_connected)
                    ui.probing -> stringRes(R.string.scan_probing)
                    ui.unsupported -> stringRes(R.string.scan_unsupported)
                    ui.caps != null -> stringRes(R.string.scan_ready)
                    else -> stringRes(R.string.scan_probe_failed)
                }
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (connected && !ui.probing && !ui.unsupported && ui.caps == null) TextButton(onClick = onRetry) { Text(stringRes(R.string.scan_retry)) }
        }
    }
}

@Composable
private fun ErrorCard(message: String, onDismiss: () -> Unit, onDetails: () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Filled.Error, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDetails) { Text(stringRes(R.string.scan_details)) }
                TextButton(onClick = onDismiss) { Text(stringRes(R.string.btn_close)) }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    ui: ScanUi,
    dpiChoices: (List<Int>) -> List<Int>,
    onSource: (ScanSource) -> Unit,
    onColor: (ScanColor) -> Unit,
    onDpi: (Int) -> Unit,
    onPaper: (String) -> Unit,
) {
    val caps = ui.caps ?: return
    val src = caps.caps(ui.source) ?: return
    SectionCard(stringRes(R.string.scan_settings)) {
        if (caps.sources.size > 1) {
            DropdownChoice(stringRes(R.string.scan_source), caps.sources.map { it.source }, ui.source, { sourceLabel(it) }, onSelect = onSource)
        }
        DropdownChoice(stringRes(R.string.scan_color), listOf(ScanColor.COLOR, ScanColor.GRAY, ScanColor.MONO).filter { it in src.colors }, ui.color, { colorLabel(it) }, onSelect = onColor)
        DropdownChoice(stringRes(R.string.scan_resolution), dpiChoices(src.resolutions), ui.dpi, { "$it dpi" }, onSelect = onDpi)
        DropdownChoice(
            stringRes(R.string.scan_paper), ScanPaper.all.filter { it === ScanPaper.AUTO || it.width300 <= src.maxWidth + 4 && it.height300 <= src.maxHeight + 4 },
            ScanPaper.byId(ui.paperId), { if (it === ScanPaper.AUTO) stringRes(R.string.scan_paper_auto) else it.label }, onSelect = { onPaper(it.id) },
        )
    }
}

/** "After each scan" choice, the folder to save into (any provider the system file picker shows, cloud ones included) and the mail recipient. */
@Composable
private fun SendCard(send: ScanSendSettings, onAuto: (ScanAuto) -> Unit, onEmailTo: (String) -> Unit, onPickFolder: () -> Unit, onClearFolder: () -> Unit) {
    var to by remember { mutableStateOf(send.emailTo) }
    SectionCard(stringRes(R.string.scansend_send_title)) {
        RadioChoice(
            stringRes(R.string.scansend_auto_label), ScanAuto.values().toList(), send.auto,
            { stringRes(when (it) { ScanAuto.OFF -> R.string.scansend_auto_off; ScanAuto.SAVE -> R.string.scansend_auto_save; ScanAuto.EMAIL -> R.string.scansend_auto_email }) },
            enabled = { it != ScanAuto.SAVE || send.folder != null },
            hint = stringRes(when (send.auto) { ScanAuto.OFF -> R.string.scansend_auto_hint_off; ScanAuto.SAVE -> R.string.scansend_auto_hint_save; ScanAuto.EMAIL -> R.string.scansend_auto_hint_email }),
            onSelect = onAuto,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringRes(R.string.scansend_folder), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(send.folderName ?: stringRes(R.string.scansend_folder_none), style = MaterialTheme.typography.bodyMedium)
            }
            FilledTonalButton(onClick = onPickFolder) { Icon(Icons.Filled.Folder, null); Spacer(Modifier.width(6.dp)); Text(stringRes(R.string.scansend_folder_pick)) }
            if (send.folder != null) TextButton(onClick = onClearFolder) { Text(stringRes(R.string.scansend_folder_clear)) }
        }
        OutlinedTextField(
            value = to, onValueChange = { to = it; onEmailTo(it) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringRes(R.string.scansend_email_to)) },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email),
        )
    }
}

@Composable
private fun sourceLabel(s: ScanSource) = stringRes(when (s) {
    ScanSource.PLATEN -> R.string.scan_src_platen
    ScanSource.ADF -> R.string.scan_src_adf
    ScanSource.ADF_DUPLEX -> R.string.scan_src_duplex
})

@Composable
private fun colorLabel(c: ScanColor) = stringRes(when (c) {
    ScanColor.COLOR -> R.string.scan_color_color
    ScanColor.GRAY -> R.string.scan_color_gray
    ScanColor.MONO -> R.string.scan_color_mono
})

@Composable
private fun ScanButtons(ui: ScanUi, onScan: () -> Unit, onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (ui.scanning) {
            Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(ui.status ?: stringRes(R.string.scan_status_scanning), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedButton(onClick = onCancel) { Text(stringRes(R.string.btn_cancel)) }
                }
            }
        } else {
            Button(onClick = onScan, modifier = Modifier.fillMaxWidth().height(54.dp), enabled = !ui.busy) {
                if (ui.pages.isEmpty()) Text(stringRes(R.string.scan_start), style = MaterialTheme.typography.titleMedium)
                else { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text(stringRes(R.string.scan_add_page), style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

@Composable
private fun PagesCard(pages: List<ScanPage>, scanning: Boolean, onRemove: (Long) -> Unit, onRotate: (Long) -> Unit, onCrop: (Long) -> Unit) {
    SectionCard(stringRes(R.string.scan_pages, pages.size)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(pages, key = { it.id }) { p -> PageThumb(p, !scanning, onRemove, onRotate, onCrop) }
        }
    }
}

@Composable
private fun PageThumb(page: ScanPage, editable: Boolean, onRemove: (Long) -> Unit, onRotate: (Long) -> Unit, onCrop: (Long) -> Unit) {
    val bmp: ImageBitmap? by produceState<ImageBitmap?>(null, page.file, page.width, page.height) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(page.file.path, o)
                var s = 1
                while (o.outWidth / (s * 2) >= 480 && o.outHeight / (s * 2) >= 480) s *= 2
                BitmapFactory.decodeFile(page.file.path, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
            }.getOrNull()
        }
    }
    Column(Modifier.width(150.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier.fillMaxWidth().height(200.dp).clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium),
            contentAlignment = Alignment.Center,
        ) {
            val b = bmp
            if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) else CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = { onRotate(page.id) }, enabled = editable) { Icon(Icons.Filled.RotateRight, stringRes(R.string.scan_rotate)) }
            IconButton(onClick = { onCrop(page.id) }, enabled = editable) { Icon(Icons.Filled.Crop, stringRes(R.string.scan_crop)) }
            IconButton(onClick = { onRemove(page.id) }, enabled = editable) { Icon(Icons.Filled.Delete, stringRes(R.string.scan_delete)) }
        }
    }
}

@Composable
private fun ResultCard(ui: ScanUi, onFormat: (ScanFormat) -> Unit, onSave: () -> Unit, onShare: () -> Unit, onPrint: () -> Unit, onEmail: () -> Unit, onOcr: () -> Unit) {
    val mode = ui.mode ?: return
    SectionCard(stringRes(R.string.scan_result)) {
        RadioChoice(stringRes(R.string.scan_format), ScanFormat.forMode(mode), ui.format, { it.label }, onSelect = onFormat)
        if (ui.busy) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(stringRes(R.string.scan_preparing), style = MaterialTheme.typography.bodyMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            FilledTonalButton(onClick = onSave, enabled = !ui.busy && !ui.scanning, modifier = Modifier.weight(1f)) { Icon(Icons.Filled.Save, null); Spacer(Modifier.width(6.dp)); Text(stringRes(R.string.scan_save)) }
            FilledTonalButton(onClick = onShare, enabled = !ui.busy && !ui.scanning, modifier = Modifier.weight(1f)) { Icon(Icons.Filled.Share, null); Spacer(Modifier.width(6.dp)); Text(stringRes(R.string.scan_share)) }
        }
        FilledTonalButton(onClick = onEmail, enabled = !ui.busy && !ui.scanning, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.Email, null); Spacer(Modifier.width(6.dp)); Text(stringRes(R.string.scansend_email)) }
        OutlinedButton(onClick = onPrint, enabled = !ui.busy && !ui.scanning, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.Print, null); Spacer(Modifier.width(6.dp)); Text(stringRes(R.string.scan_print_copy)) }
        OutlinedButton(onClick = onOcr, enabled = !ui.busy && !ui.scanning && !ui.ocrBusy, modifier = Modifier.fillMaxWidth()) {
            if (ui.ocrBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(6.dp)); Text(stringRes(if (ui.ocrBusy) R.string.scan_ocr_busy else R.string.scan_ocr))
        }
    }
}

@Composable
private fun OcrDialog(text: String, onClose: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringRes(R.string.scan_ocr)) },
        text = { Box(Modifier.height(320.dp)) { androidx.compose.foundation.lazy.LazyColumn { item { androidx.compose.foundation.text.selection.SelectionContainer { Text(text, fontSize = 14.sp) } } } } },
        confirmButton = {
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(text)) }) { Text(stringRes(R.string.scan_copy)) }
                TextButton(onClick = {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
                    runCatching { context.startActivity(android.content.Intent.createChooser(send, null)) }
                }) { Text(stringRes(R.string.scan_share)) }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringRes(R.string.btn_close)) } },
    )
}

@Composable
private fun LogDialog(onClose: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val text = ScanLog.text().ifBlank { "-" }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringRes(R.string.scan_details)) },
        text = {
            Box(Modifier.height(320.dp)) {
                androidx.compose.foundation.lazy.LazyColumn { item { Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp) } }
            }
        },
        confirmButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(text)) }) { Text(stringRes(R.string.scan_copy)) } },
        dismissButton = { TextButton(onClick = onClose) { Text(stringRes(R.string.btn_close)) } },
    )
}
