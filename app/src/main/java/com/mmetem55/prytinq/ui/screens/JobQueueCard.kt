package com.mmetem55.prytinq.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.print.JobStage
import com.mmetem55.prytinq.print.queue.QueueStatus
import com.mmetem55.prytinq.print.queue.QueuedJob

/**
 * The print queue: the job that is printing (with progress), the ones waiting, and the ones that just finished. Waiting and running jobs can be
 * cancelled; failed and cancelled ones can be retried; finished ones can be removed.
 */
@Composable
internal fun JobQueueCard(
    jobs: List<QueuedJob<JobStage>>,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDismiss: (Long) -> Unit,
    onClearFinished: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringRes(R.string.queue_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.weight(1f),
                )
                if (jobs.any { it.finished }) TextButton(onClick = onClearFinished) { Text(stringRes(R.string.queue_clear)) }
            }
            jobs.forEach { QueueRow(it, onCancel, onRetry, onDismiss) }
        }
    }
}

@Composable
private fun QueueRow(job: QueuedJob<JobStage>, onCancel: (Long) -> Unit, onRetry: (Long) -> Unit, onDismiss: (Long) -> Unit) {
    val on = MaterialTheme.colorScheme.onSecondaryContainer
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (job.status) {
                QueueStatus.QUEUED -> Icon(Icons.Filled.Schedule, null, tint = on.copy(alpha = 0.7f), modifier = Modifier.size(22.dp))
                QueueStatus.RUNNING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                QueueStatus.DONE -> Icon(Icons.Filled.CheckCircle, null, tint = Color(0xFF2E9E4F), modifier = Modifier.size(22.dp))
                QueueStatus.FAILED -> Icon(Icons.Filled.Error, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(22.dp))
                QueueStatus.CANCELLED -> Icon(Icons.Filled.Close, null, tint = on.copy(alpha = 0.7f), modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(job.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, color = on)
                Text(
                    when (job.status) {
                        QueueStatus.QUEUED -> stringRes(R.string.queue_waiting)
                        QueueStatus.RUNNING -> when (job.stage ?: JobStage.RENDERING) {
                            JobStage.RENDERING -> stringRes(R.string.stage_rendering)
                            JobStage.CONNECTING -> stringRes(R.string.stage_connecting)
                            JobStage.SENDING -> stringRes(R.string.stage_sending)
                        }
                        QueueStatus.DONE -> stringRes(R.string.queue_done)
                        QueueStatus.FAILED -> stringRes(R.string.queue_failed)
                        QueueStatus.CANCELLED -> stringRes(R.string.queue_cancelled)
                    },
                    style = MaterialTheme.typography.bodySmall, color = on.copy(alpha = 0.8f),
                )
            }
            when (job.status) {
                QueueStatus.QUEUED, QueueStatus.RUNNING ->
                    TextButton(onClick = { onCancel(job.id) }) { Text(stringRes(R.string.queue_cancel)) }
                QueueStatus.FAILED, QueueStatus.CANCELLED -> {
                    IconButton(onClick = { onRetry(job.id) }) { Icon(Icons.Filled.Refresh, stringRes(R.string.queue_retry)) }
                    IconButton(onClick = { onDismiss(job.id) }) { Icon(Icons.Filled.Close, stringRes(R.string.queue_dismiss)) }
                }
                QueueStatus.DONE -> IconButton(onClick = { onDismiss(job.id) }) { Icon(Icons.Filled.Close, stringRes(R.string.queue_dismiss)) }
            }
        }
        if (job.status == QueueStatus.RUNNING) {
            Spacer(Modifier.height(6.dp))
            if (job.stage == JobStage.CONNECTING) LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp), strokeCap = StrokeCap.Round)
            else LinearProgressIndicator(progress = { job.fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(6.dp), strokeCap = StrokeCap.Round)
        }
    }
}
