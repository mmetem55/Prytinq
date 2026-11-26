package com.mmetem55.prytinq.report

import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.printer.ActivePrinter

/** What a user can mark as working / not working on a real printer. */
enum class ReportFunction(val id: String, val label: Int) {
    PRINT("print", R.string.report_fn_print),
    SCAN("scan", R.string.report_fn_scan),
    INK("ink", R.string.report_fn_ink),
    DUPLEX("duplex", R.string.report_fn_duplex),
    BORDERLESS("borderless", R.string.report_fn_borderless),
    MAINTENANCE("maintenance", R.string.report_fn_maint);

    companion object { fun byId(id: String) = entries.firstOrNull { it.id == id } }
}

enum class ReportResult { WORKED, FAILED }

/** The printer a job ran on, as the report names it. [driver] is the driver label ("hpcups", "escpr", ...). */
data class ReportTarget(val driver: String, val brand: String, val model: String, val transport: String) {
    companion object {
                fun of(a: ActivePrinter?): ReportTarget? {
            if (a == null) return null
            val driver = when {
                a.gp != null -> "gutenprint"
                a.escpr != null || a.escprUsb -> "escpr"
                a.isHpUsb || a.hpRaw -> if (a.profile.ps != null) "hpps" else "hpcups"
                a.bluetooth != null -> "escpos"
                else -> "ipp"
            }
            val brand = a.gp?.brandName?.takeIf { it.isNotBlank() } ?: a.brand.displayName.ifBlank { "Other" }
            return ReportTarget(driver, brand, a.name, a.transport.name.lowercase())
        }
    }
}

/** One answer the user gave: [function] worked or failed on [model] with [driver]. */
data class ReportMark(
    val driver: String, val brand: String, val model: String,
    val function: ReportFunction, val result: ReportResult,
    val transport: String, val atMillis: Long, val appVersion: String, val error: String?,
) {
    val key get() = ReportStore.keyOf(driver, model)
}

/** Asked of the user after a job: [success] = the job went through (did it really come out right?), else it failed with [error]. */
data class ReportPrompt(val target: ReportTarget, val function: ReportFunction, val success: Boolean, val error: String?)
