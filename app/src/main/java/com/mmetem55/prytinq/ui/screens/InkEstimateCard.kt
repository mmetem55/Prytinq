package com.mmetem55.prytinq.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.print.ink.InkAssessment
import com.mmetem55.prytinq.print.ink.InkVerdict
import java.util.Locale

/** "12.3" / "<0.1": percentages of a cartridge are small numbers, one decimal is enough. */
internal fun inkPercentText(v: Float): String = if (v < 0.1f) "<0.1" else String.format(Locale.getDefault(), "%.1f", v)

/** What the job on the print screen is expected to cost in ink, and whether the reported levels cover it. All of it is an estimate. */
@Composable
internal fun InkEstimateCard(a: InkAssessment) {
    SectionCard(stringRes(R.string.inkest_ink_title) + " · " + stringRes(R.string.inkest_ink_tag)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringRes(R.string.inkest_ink_job, a.job.totalSides, a.job.papers),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (a.channels.isEmpty()) {
                Text(stringRes(R.string.inkest_ink_no_levels), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            a.channels.forEach { c ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(agentName(c.agent), style = MaterialTheme.typography.bodyMedium)
                        val left = c.levelPercent?.let { " · $it%" }.orEmpty()
                        Text(
                            stringRes(R.string.inkest_ink_used, inkPercentText(c.usedPercent)) + left,
                            style = MaterialTheme.typography.bodyMedium,
                            color = when (c.verdict) {
                                InkVerdict.SHORT -> MaterialTheme.colorScheme.error
                                InkVerdict.TIGHT -> Color(0xFFB8860B)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    LinearProgressIndicator(
                        progress = { (c.usedPercent / 100f).coerceIn(0.01f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                        color = inkColor(c.agent.type),
                    )
                }
            }
            val worst = a.worst
            when {
                a.verdict == InkVerdict.SHORT && worst != null ->
                    Text(stringRes(R.string.inkest_ink_short, agentName(worst.agent)), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                a.verdict == InkVerdict.TIGHT && worst != null ->
                    Text(stringRes(R.string.inkest_ink_tight, agentName(worst.agent)), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = Color(0xFFB8860B))
                a.verdict == InkVerdict.OK ->
                    Text(stringRes(R.string.inkest_ink_ok), style = MaterialTheme.typography.bodyMedium, color = Color(0xFF2E9E4F))
                !a.hasLevels && a.channels.isNotEmpty() ->
                    Text(stringRes(R.string.inkest_ink_no_levels), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringRes(R.string.inkest_ink_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        }
    }
}
