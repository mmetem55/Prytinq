package com.mmetem55.prytinq.print.ink

import com.mmetem55.prytinq.driver.hp.InkAgent

/**
 * Ink coverage in "full pages": 1.0 means every pixel of the page is solid ink of that channel. An ordinary text page is around 0.05 black (the ISO/IEC
 * 24711 yield figure assumes 5 % per colour).
 */
data class InkUse(val k: Float, val c: Float, val m: Float, val y: Float, val g: Float) {
    operator fun plus(o: InkUse) = InkUse(k + o.k, c + o.c, m + o.m, y + o.y, g + o.g)
    operator fun times(f: Float) = InkUse(k * f, c * f, m * f, y * f, g * f)
    /** Sum of the four channels: the "how much ink does one page take" number shown in the history. */
    val total: Float get() = k + c + m + y

    companion object {
        val ZERO = InkUse(0f, 0f, 0f, 0f, 0f)
    }
}

/** What one job is expected to use. */
data class InkJob(val sides: Int, val papers: Int, val copies: Int, val perSide: InkUse) {
    val totalSides: Int get() = sides * copies
    val total: InkUse get() = perSide * totalSides.toFloat()
}

enum class InkVerdict { OK, TIGHT, SHORT, UNKNOWN }

/** One line of the estimate: how much of one cartridge / tank the job is expected to use, and how that compares to what is left. */
data class InkChannel(
    val agent: InkAgent,
    /** Share of a full cartridge or tank this job is expected to use, in percent. */
    val usedPercent: Float,
    /** Remaining level in percent, null when the printer did not report one. */
    val levelPercent: Int?,
    val verdict: InkVerdict,
)

data class InkAssessment(val job: InkJob, val channels: List<InkChannel>, val verdict: InkVerdict, val hasLevels: Boolean) {
    /** The channel that decides a TIGHT / SHORT verdict (the worst one), if any. */
    val worst: InkChannel? get() = channels.filter { it.verdict == verdict }.maxByOrNull { it.usedPercent }
}

/** "About N pages left", limited by [limiting]. [fromHistory] says whether N was worked out from the user's own recent jobs. */
data class InkPagesLeft(val pages: Int, val limiting: InkAgent, val fromHistory: Boolean)
