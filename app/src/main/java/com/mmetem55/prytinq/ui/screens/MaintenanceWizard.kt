package com.mmetem55.prytinq.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.ui.CleaningState

/**
 * Step-by-step maintenance wizard: cleaning levels 1 -> 2 -> 3 (HPLIP's `hp-clean` order, check page after each level, the next level only after the
 * printer is idle again) and, for HP "auto" models, printhead alignment.
 */
@Composable
internal fun MaintenanceWizard(
    state: CleaningState,
    jobActive: Boolean,
    onRunClean: (Int) -> Unit,
    onRunAlign: () -> Unit,
    onPrintCheck: () -> Unit,
    onClose: () -> Unit,
) {
    val next = (state.doneLevel + 1).coerceAtMost(3)
    val locked = state.busy || jobActive
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringRes(R.string.clean_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!state.canClean && !state.canAlign) Text(stringRes(R.string.clean_unsupported))

                if (state.canClean) {
                    Text(stringRes(if (state.epson) R.string.maint_epson_intro else R.string.maint_clean_intro))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        for (n in 1..3) StepBubble(n, done = state.doneLevel >= n, current = n == state.doneLevel + 1 && state.doneLevel < 3)
                    }
                    if (state.doneLevel < 3) {
                        Text(stringRes(R.string.maint_next_step, next), fontWeight = FontWeight.SemiBold)
                        Text(stringRes(levelText(next, state.epson)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (next == 3) Text(stringRes(R.string.maint_warn_level3), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    } else {
                        Text(stringRes(R.string.clean_last_level))
                    }
                    when (state.phase) {
                        1 -> ProgressLine(stringRes(R.string.clean_sending), null)
                        2 -> ProgressLine(stringRes(R.string.maint_waiting, state.waitedSec), null)
                        3 -> ProgressLine(stringRes(R.string.maint_check_printing), null)
                    }
                    if (state.doneLevel > 0 && state.phase == 0) Text(stringRes(if (state.epson) R.string.maint_epson_check_hint else R.string.clean_next_hint), style = MaterialTheme.typography.bodySmall)
                    if (state.message != 0) Text(stringRes(state.message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.doneLevel < 3) {
                        Button(onClick = { onRunClean(next) }, enabled = !locked, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.clean_run_level, next)) }
                    }
                    if (state.doneLevel > 0) {
                        OutlinedButton(onClick = onPrintCheck, enabled = !locked, modifier = Modifier.fillMaxWidth()) {
                            Text(stringRes(if (state.epson) R.string.maint_btn_nozzle_check else R.string.btn_check_page))
                        }
                    }
                }

                if (state.canClean && state.canAlign) HorizontalDivider()

                if (state.canAlign) {
                    Text(stringRes(R.string.btn_align_heads), fontWeight = FontWeight.SemiBold)
                    Text(stringRes(R.string.maint_align_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.aligned) Text(stringRes(R.string.maint_align_done), color = MaterialTheme.colorScheme.primary)
                    Button(onClick = onRunAlign, enabled = !locked, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.maint_btn_align_run)) }
                }

                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onClose, enabled = !state.busy) { Text(stringRes(R.string.btn_close)) } },
    )
}

private fun levelText(level: Int, epson: Boolean): Int = when {
    epson -> R.string.maint_epson_level
    level == 1 -> R.string.maint_level1
    level == 2 -> R.string.maint_level2
    else -> R.string.maint_level3
}

@Composable
private fun StepBubble(n: Int, done: Boolean, current: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        done -> scheme.primary
        current -> scheme.primaryContainer
        else -> scheme.surfaceVariant
    }
    Box(Modifier.size(36.dp).background(bg, CircleShape), contentAlignment = Alignment.Center) {
        if (done) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.size(22.dp))
        else Text(n.toString(), color = if (current) scheme.onPrimaryContainer else scheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
    }
}
