package com.mmetem55.prytinq.print.ink

import com.mmetem55.prytinq.driver.hp.AgentType
import com.mmetem55.prytinq.driver.hp.InkAgent
import kotlin.math.ceil
import kotlin.math.max

/** Turns page images into coverage numbers. Pure Kotlin so the host tests can run it. */
object InkSampling {

    /**
     * Average ink of [count] ARGB pixels (opaque, white paper = no ink). RGB is separated the plain way: K = 1 - max(r,g,b), C = max - r, M = max - g, Y =
     * max - b; so a saturated red costs magenta and yellow, black costs only K.
     */
    fun coverageOf(argb: IntArray, count: Int = argb.size): InkUse {
        if (count <= 0) return InkUse.ZERO
        var sk = 0L; var sc = 0L; var sm = 0L; var sy = 0L; var sg = 0L
        for (i in 0 until count) {
            val p = argb[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val mx = max(r, max(g, b))
            sk += 255 - mx
            sc += mx - r
            sm += mx - g
            sy += mx - b
            sg += 255_000 - (299 * r + 587 * g + 114 * b)   // lum * 1000
        }
        val d = count * 255.0
        return InkUse((sk / d).toFloat(), (sc / d).toFloat(), (sm / d).toFloat(), (sy / d).toFloat(), (sg / (d * 1000.0)).toFloat())
    }

    /** At most [max] sheet indexes, evenly spread, always including the first and the last. */
    fun pickSheets(sheetCount: Int, max: Int): List<Int> {
        if (sheetCount <= 0) return emptyList()
        if (sheetCount <= max) return (0 until sheetCount).toList()
        if (max <= 1) return listOf(0)
        return (0 until max).map { i -> (i.toLong() * (sheetCount - 1) / (max - 1)).toInt() }.distinct()
    }
}

/** The rough model behind the estimate. */
object InkModel {
    /** ISO/IEC 24711 reference coverage per colour. */
    const val ISO_COVERAGE = 0.05f

    /** Capacity of a typical cartridge, in full-coverage pages: 360 pages × 5 %, 200 × 5 %, photo ~160 × 5 %. */
    private const val CAP_BLACK = 18f
    private const val CAP_COLOR = 10f
    private const val CAP_PHOTO = 8f
    /** Refillable tank printers: 4500 and 7500 page yields at 5 %. */
    private const val CAP_TANK_BLACK = 225f
    private const val CAP_TANK_COLOR = 375f

    private val TANK_NAME = Regex(
        """(?i)\b(eco\s?tank|smart\s?tank|mega\s?tank|ink\s?tank|et-?\d{4}|l\d{3,4}|gt\s?\d{4}|g\d{4}|dcp-?t\d{3}|mfc-?t\d{4})\b"""
    )

    /** Name heuristic for printers with big refillable tanks (Epson L/ET, HP Smart/Ink Tank, Canon G, Brother DCP-T). */
    fun isTankModel(name: String): Boolean = TANK_NAME.containsMatchIn(name)

    /**
     * Ink factor of the chosen quality mode: 0.65 for the lowest, 1.25 for the highest of the printer's modes ([modeOutputTypes] is every mode's quality
     * code, [selected] the chosen one's). A single mode counts as 1.0.
     */
    fun qualityFactor(modeOutputTypes: List<Int>, selected: Int): Float {
        val d = modeOutputTypes.distinct().sorted()
        if (d.size < 2) return 1f
        val i = d.indexOf(selected).coerceAtLeast(0)
        return 0.65f + 0.6f * i / (d.size - 1)
    }

    fun papersFor(sides: Int, copies: Int, duplex: Boolean): Int =
        (if (duplex) ceil(sides / 2.0).toInt() else sides) * copies

    /** Full-coverage-page capacity of one supply of [type], null for types the estimate does not track. */
    fun capacity(type: Int, tank: Boolean): Float? = when (type) {
        AgentType.BLACK -> if (tank) CAP_TANK_BLACK else CAP_BLACK
        AgentType.CYAN, AgentType.MAGENTA, AgentType.YELLOW, AgentType.CMY -> if (tank) CAP_TANK_COLOR else CAP_COLOR
        AgentType.KCM -> if (tank) CAP_TANK_COLOR else CAP_PHOTO
        else -> null
    }

    /** True when the printer reports a level (a 0 % with no "low" flag is how an unknown level is encoded). */
    fun levelKnown(a: InkAgent): Boolean = !(a.levelPercent == 0 && a.levelTrigger < 5)

    private fun hasColorSupply(agents: List<InkAgent>) = agents.any {
        it.type == AgentType.CYAN || it.type == AgentType.MAGENTA || it.type == AgentType.YELLOW || it.type == AgentType.CMY || it.type == AgentType.KCM
    }

    /** Coverage (full pages) one side puts on the supply of [type]; null if the supply is not tracked. */
    private fun demandPerSide(use: InkUse, type: Int, colorSupply: Boolean): Float? = when (type) {
        AgentType.BLACK -> if (colorSupply) use.k else use.g
        AgentType.CYAN -> use.c
        AgentType.MAGENTA -> use.m
        AgentType.YELLOW -> use.y
        AgentType.CMY, AgentType.KCM -> max(use.c, max(use.m, use.y))
        else -> null
    }

    private val GENERIC = listOf(AgentType.BLACK, AgentType.CYAN, AgentType.MAGENTA, AgentType.YELLOW)
        .mapIndexed { i, t -> InkAgent(i, 2, t, 0, 0, 0) }

    private fun severity(v: InkVerdict) = when (v) { InkVerdict.SHORT -> 3; InkVerdict.TIGHT -> 2; InkVerdict.OK -> 1; InkVerdict.UNKNOWN -> 0 }
    private fun worse(a: InkVerdict, b: InkVerdict): InkVerdict = if (severity(b) > severity(a)) b else a

    /**
     * Compares [job] with the supplies [agents] the printer reported. With no agent list (or none the model tracks) the four process colours are shown
     * against an assumed full cartridge and the verdict is UNKNOWN.
     */
    fun assess(job: InkJob, agents: List<InkAgent>, tank: Boolean): InkAssessment {
        val real = agents.filter { !it.isMissing && capacity(it.type, tank) != null }
        val list = real.ifEmpty { GENERIC }
        val colorSupply = hasColorSupply(list)
        val total = job.total
        val channels = ArrayList<InkChannel>()
        for (a in list) {
            val cap = capacity(a.type, tank) ?: continue
            val demand = demandPerSide(total, a.type, colorSupply) ?: continue
            if (demand < 0.0005f) continue
            val used = demand / cap * 100f
            val known = real.isNotEmpty() && levelKnown(a)
            val verdict = if (!known) InkVerdict.UNKNOWN else {
                val remaining = a.levelPercent / 100f * cap
                when {
                    demand > remaining -> InkVerdict.SHORT
                    demand > remaining * 0.7f || remaining - demand < cap * 0.10f -> InkVerdict.TIGHT
                    else -> InkVerdict.OK
                }
            }
            channels += InkChannel(a, used, if (known) a.levelPercent else null, verdict)
        }
        var overall = InkVerdict.UNKNOWN
        for (c in channels) overall = worse(overall, c.verdict)
        return InkAssessment(job, channels, overall, hasLevels = channels.any { it.levelPercent != null })
    }

    /** Average coverage per side of the user's recent jobs ([samples] = sides to coverage), or a plain 5 % black page. */
    fun typicalUse(samples: List<Pair<Int, InkUse>>): Pair<InkUse, Boolean> {
        val sides = samples.sumOf { it.first.toLong() }
        if (sides <= 0L) return InkUse(ISO_COVERAGE, 0f, 0f, 0f, ISO_COVERAGE) to false
        var sum = InkUse.ZERO
        for ((n, u) in samples) if (n > 0) sum += u * n.toFloat()
        return sum * (1f / sides) to true
    }

    /**
     * "About N pages left": the smallest of (level × capacity ÷ typical use per side) over the supplies with a known level. Null when no supply reports a
     * level, or none of them is used by the typical page.
     */
    fun pagesLeft(agents: List<InkAgent>, tank: Boolean, typical: InkUse, fromHistory: Boolean): InkPagesLeft? {
        val list = agents.filter { !it.isMissing && capacity(it.type, tank) != null }
        val colorSupply = hasColorSupply(list)
        var best: Pair<Double, InkAgent>? = null
        for (a in list) {
            if (!levelKnown(a)) continue
            val cap = capacity(a.type, tank) ?: continue
            val d = demandPerSide(typical, a.type, colorSupply) ?: continue
            if (d < 0.0005f) continue
            val pages = a.levelPercent / 100.0 * cap / d
            if (best == null || pages < best.first) best = pages to a
        }
        val b = best ?: return null
        return InkPagesLeft(b.first.toInt(), b.second, fromHistory)
    }
}
