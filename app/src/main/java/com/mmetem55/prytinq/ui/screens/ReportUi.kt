package com.mmetem55.prytinq.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.report.ReportFunction
import com.mmetem55.prytinq.report.ReportMark
import com.mmetem55.prytinq.report.ReportResult
import com.mmetem55.prytinq.report.ReportStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Asks, after a print or scan, whether it really came out right (a failed job is offered for the report instead). Put once near the root of the UI; it
 * shows over whatever screen is open.
 */
@Composable
fun ReportPromptHost() {
    val prompt by ReportStore.prompt.collectAsState()
    var showReport by remember { mutableStateOf(false) }
    val p = prompt
    if (p != null) {
        val t = p.target
        if (p.success) {
            AlertDialog(
                onDismissRequest = { ReportStore.dismissPrompt(snooze = true) },
                title = { Text(stringRes(if (p.function == ReportFunction.SCAN) R.string.report_prompt_scan_title else R.string.report_prompt_print_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringRes(R.string.report_prompt_text, t.model, t.driver))
                        TextButton(onClick = { ReportStore.dismissPrompt(snooze = true) }) { Text(stringRes(R.string.report_prompt_later)) }
                    }
                },
                confirmButton = { TextButton(onClick = { ReportStore.record(t, p.function, ReportResult.WORKED); ReportStore.dismissPrompt(false) }) { Text(stringRes(R.string.report_prompt_worked)) } },
                dismissButton = {
                    TextButton(onClick = { ReportStore.record(t, p.function, ReportResult.FAILED); ReportStore.dismissPrompt(false); showReport = true }) { Text(stringRes(R.string.report_prompt_failed)) }
                },
            )
        } else {
            AlertDialog(
                onDismissRequest = { ReportStore.dismissPrompt(false) },
                title = { Text(stringRes(R.string.report_fail_title)) },
                text = { Text(stringRes(R.string.report_fail_text, p.error ?: "-")) },
                confirmButton = { TextButton(onClick = { ReportStore.record(t, p.function, ReportResult.FAILED, p.error); ReportStore.dismissPrompt(false); showReport = true }) { Text(stringRes(R.string.report_fail_add)) } },
                dismissButton = { TextButton(onClick = { ReportStore.dismissPrompt(false) }) { Text(stringRes(R.string.report_fail_skip)) } },
            )
        }
    }
    if (showReport) ReportDialog { showReport = false }
}

/**
 * Shows exactly what would be shared, lets the user drop entries, errors or add a note, and hands it to the share sheet. Nothing is sent by
 * itself.
 */
@Composable
fun ReportDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val version by ReportStore.version.collectAsState()
    val marks = remember(version) { ReportStore.all().sortedByDescending { it.atMillis } }
    val excluded = remember(version) { mutableStateListOf<Int>() }
    var includeErrors by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf("") }
    val chosen = marks.filterIndexed { i, _ -> i !in excluded }
    val report = remember(chosen, includeErrors, note, version) { ReportStore.buildReport(chosen, includeErrors, note) }
    val day = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringRes(R.string.report_report_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringRes(R.string.report_report_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (marks.isEmpty()) Text(stringRes(R.string.report_report_empty), style = MaterialTheme.typography.bodyMedium)
                marks.forEachIndexed { i, m -> MarkRow(m, checked = i !in excluded, day = day) { on -> if (on) excluded.remove(i) else excluded.add(i) } }
                if (marks.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringRes(R.string.report_report_errors), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = includeErrors, onCheckedChange = { includeErrors = it })
                    }
                    OutlinedTextField(value = note, onValueChange = { note = it.take(500) }, label = { Text(stringRes(R.string.report_report_note)) }, modifier = Modifier.fillMaxWidth())
                    SelectionContainer {
                        Text(
                            report.text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
                                .verticalScroll(rememberScrollState()).padding(8.dp),
                        )
                    }
                    Row {
                        TextButton(onClick = { copy(ctx, report.text) }, enabled = chosen.isNotEmpty()) { Text(stringRes(R.string.report_report_copy)) }
                        TextButton(onClick = { ReportStore.clear() }) { Text(stringRes(R.string.report_report_clear)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { share(ctx, report.text) }, enabled = chosen.isNotEmpty()) { Text(stringRes(R.string.report_report_share)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringRes(R.string.report_report_close)) } },
    )
}

@Composable
private fun MarkRow(m: ReportMark, checked: Boolean, day: SimpleDateFormat, onChecked: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChecked)
        Column(Modifier.weight(1f)) {
            Text(m.model, style = MaterialTheme.typography.bodyMedium)
            Text(
                (if (m.result == ReportResult.WORKED) "✓ " else "✗ ") + stringRes(m.function.label) + " · " + m.driver + " · " + m.transport + " · " + day.format(Date(m.atMillis)),
                style = MaterialTheme.typography.bodySmall,
                color = if (m.result == ReportResult.WORKED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }
    }
}

private fun share(ctx: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, ctx.getString(R.string.report_report_subject))
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(send, ctx.getString(R.string.report_report_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(chooser) }
}

private fun copy(ctx: Context, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("Prytinq report", text))
    Toast.makeText(ctx, ctx.getString(R.string.report_report_copied), Toast.LENGTH_SHORT).show()
}
