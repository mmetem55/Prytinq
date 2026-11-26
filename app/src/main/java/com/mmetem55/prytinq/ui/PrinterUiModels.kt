package com.mmetem55.prytinq.ui

import android.graphics.Bitmap
import androidx.annotation.StringRes
import com.mmetem55.prytinq.print.JobStage

/** [id] is the creation time in epoch millis, which is also what the list shows. */
data class PrintJobEntry(
    val id: Long, val label: String, val status: JobStatus,
    /** Printed sides of the whole job (copies included) and the estimated average ink per side; 0 / null when it was not estimated. */
    val sides: Int = 0,
    val ink: com.mmetem55.prytinq.print.ink.InkUse? = null,
)

enum class JobStatus { SENDING, COMPLETED, FAILED }

data class PreviewState(
    val bitmap: Bitmap? = null,
    val sheetIndex: Int = 0,
    val sheetCount: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
)

data class ActiveJob(val label: String, val stage: JobStage, val fraction: Float)

data class UiMessage(@StringRes val res: Int, val arg: String? = null, val arg2: String? = null)

/**
 * Maintenance wizard state. [phase]: 0 idle, 1 sending, 2 waiting for the printer to finish (HPLIP polls "idle" the same way), 3 printing the check page.
 * [canClean]/[canAlign]/[epson] say what the active printer's driver offers.
 */
data class CleaningState(
    val open: Boolean = false, val busy: Boolean = false, val doneLevel: Int = 0, val error: String? = null,
    val phase: Int = 0, val waitedSec: Int = 0,
    val canClean: Boolean = false, val canAlign: Boolean = false, val epson: Boolean = false,
    val aligned: Boolean = false, val message: Int = 0,
)
