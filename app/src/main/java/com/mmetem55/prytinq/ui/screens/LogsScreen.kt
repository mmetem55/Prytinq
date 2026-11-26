package com.mmetem55.prytinq.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmetem55.prytinq.LogEntry
import com.mmetem55.prytinq.LogKind
import com.mmetem55.prytinq.R

/** Debug log list (crashes, scanner log): a card per entry with date/time, device and the expandable text. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(entries: List<LogEntry>, onBack: () -> Unit, onClear: () -> Unit, onCopy: (String) -> Unit, onShare: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    // The exact text that would leave the app; nothing is sent until the user confirms it in the dialog.
    var sharePreview by remember { mutableStateOf<String?>(null) }
    sharePreview?.let { text ->
        AlertDialog(
            onDismissRequest = { sharePreview = null },
            title = { Text(stringRes(R.string.scansend_share_title)) },
            text = {
                Column {
                    Text(stringRes(R.string.scansend_share_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Gap(8)
                    Box(Modifier.heightIn(max = 300.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.medium).padding(10.dp)) {
                        Text(text, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.verticalScroll(rememberScrollState()))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { sharePreview = null; onShare(text) }) { Text(stringRes(R.string.scansend_share_go)) } },
            dismissButton = { TextButton(onClick = { sharePreview = null }) { Text(stringRes(R.string.btn_cancel)) } },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringRes(R.string.logs_title), fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
                actions = {
                    if (entries.isNotEmpty()) {
                        IconButton(onClick = { sharePreview = com.mmetem55.prytinq.LogExport.build(ctx, entries) }) { Icon(Icons.Filled.Share, stringRes(R.string.scansend_export_all)) }
                        TextButton(onClick = { onCopy(entries.joinToString("\n\n") { header(it) + "\n" + it.text }) }) { Text(stringRes(R.string.logs_copy_all)) }
                        TextButton(onClick = onClear) { Text(stringRes(R.string.logs_clear)) }
                    }
                },
            )
        },
    ) { padding ->
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Text(stringRes(R.string.logs_empty), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                itemsIndexed(entries, key = { i, e -> "${e.kind.name}${e.time}#$i" }) { _, it -> LogCard(it, onCopy, onShareEntry = { e -> sharePreview = com.mmetem55.prytinq.LogExport.build(ctx, listOf(e)) }) }
            }
        }
    }
}

private fun header(e: LogEntry) = "${java.util.Date(e.time)}  ${e.kind}  ${e.device}"

@Composable
private fun LogCard(e: LogEntry, onCopy: (String) -> Unit, onShareEntry: (LogEntry) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val tint = if (e.kind == LogKind.CRASH) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val ctx = LocalContext.current
    val whenText = android.text.format.DateUtils.formatDateTime(
        ctx, e.time,
        android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_MONTH or android.text.format.DateUtils.FORMAT_SHOW_YEAR,
    )
    Card(
        Modifier.fillMaxWidth().clickable { open = !open }, shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).background(tint.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(if (e.kind == LogKind.CRASH) Icons.Filled.BugReport else Icons.Filled.Usb, null, tint = tint, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringRes(if (e.kind == LogKind.CRASH) R.string.logs_crash else R.string.logs_scan), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    Text(whenText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(e.device, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open) {
                Gap(12)
                Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.medium).padding(12.dp)) {
                    Text(e.text.trim(), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.horizontalScroll(rememberScrollState()))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onShareEntry(e) }) {
                        Icon(Icons.Filled.Share, null, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(stringRes(R.string.scansend_share_one))
                    }
                    TextButton(onClick = { onCopy(header(e) + "\n" + e.text) }) {
                        Icon(Icons.Filled.ContentCopy, null, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(stringRes(R.string.logs_copy))
                    }
                }
            }
        }
    }
}
