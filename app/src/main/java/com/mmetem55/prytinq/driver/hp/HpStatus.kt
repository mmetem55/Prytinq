package com.mmetem55.prytinq.driver.hp

/**
 * Port of HPLIP's "status type 2" (the `S:` field of the IEEE-1284 device id) decoder — `base/status.py: parseSStatus()` plus the agent/status constants
 * from `base/codes.py`.
 */

/** Splits an IEEE-1284 device id ("MFG:HP;MDL:Deskjet 1050;S:0380..;") into its fields. Keys are upper-cased. */
fun parseDeviceId(id: String?): Map<String, String> {
    if (id.isNullOrBlank()) return emptyMap()
    val out = LinkedHashMap<String, String>()
    for (part in id.split(';')) {
        val i = part.indexOf(':')
        if (i <= 0) continue
        out[part.substring(0, i).trim().uppercase()] = part.substring(i + 1).trim()
    }
    // Long names (MANUFACTURER, MODEL, COMMAND SET, STATUS) are legal aliases.
    out["MFG"] = out["MFG"] ?: out["MANUFACTURER"] ?: ""
    out["MDL"] = out["MDL"] ?: out["MODEL"] ?: ""
    return out.filterValues { it.isNotEmpty() }
}

object AgentType {
    const val NONE = 0; const val BLACK = 1; const val CMY = 2; const val KCM = 3
    const val CYAN = 4; const val MAGENTA = 5; const val YELLOW = 6
    const val GGK = 10; const val PHOTO_BLACK = 20
}

object AgentKind {
    const val NONE = 0; const val HEAD = 1; const val SUPPLY = 2; const val HEAD_AND_SUPPLY = 3
}

/** One cartridge / printhead / ink supply as reported by the printer. */
data class InkAgent(
    val index: Int,
    val kind: Int,
    val type: Int,
    /** Remaining ink, 0..100. */
    val levelPercent: Int,
    /** HPLIP level trigger 0..7: 0-4 sufficient, 5 may be low, 6 probably out, 7 almost definitely out. */
    val levelTrigger: Int,
    /** 0 OK, 1 misinstalled / fair, 2 incorrect, 3 failed. */
    val health: Int,
    /** String resource naming the supply when [type] alone cannot (light cyan, orange ...); 0 = name it from [type]. */
    val labelRes: Int = 0,
) {
    val isMissing get() = type == AgentType.NONE
    val isLow get() = levelTrigger >= 5
}

enum class PrinterCondition {
    IDLE, BUSY, PRINTING, WARMING_UP, POWER_SAVE, CLEANING,
    OUT_OF_PAPER, PAPER_JAM, COVER_OPEN, CARRIAGE_STALL,
    CARTRIDGE_MISSING, CARTRIDGE_PROBLEM, OUT_OF_INK, LOW_INK, ERROR, UNKNOWN,
}

data class PrinterStatus(
    val revision: Int,
    val agents: List<InkAgent>,
    /** HPLIP STATUS_PRINTER_* code minus 1000. */
    val statusCode: Int,
    val condition: PrinterCondition,
) {
    val hasInkData get() = agents.any { !it.isMissing }
}

object HpStatusParser {
    private val NUM_PEN_POS = intArrayOf(16, 16, 16, 18, 22)
    private val PEN_DATA_SIZE = intArrayOf(8, 8, 4, 8, 8)
    private val STATUS_POS = intArrayOf(14, 14, 14, 16, 20)
    private val REVISION_2_TYPE = intArrayOf(
        AgentType.NONE, AgentType.BLACK, AgentType.CYAN, AgentType.MAGENTA, AgentType.YELLOW,
        AgentType.BLACK, AgentType.CYAN, AgentType.MAGENTA, AgentType.YELLOW,
    )

    /** Decodes the `S:` string; null if it is not a revision 0..4 status block. */
    fun parseS(s: String?): PrinterStatus? {
        if (s.isNullOrEmpty()) return null
        return try {
            val d = IntArray(s.length) { Character.digit(s[it], 16).also { v -> require(v >= 0) } }
            val revision = d[1]
            require(revision in 0..4)

            val statusPos = STATUS_POS[revision]
            var statusByte = d[statusPos] shl 4
            if (statusByte != 48) statusByte = (d[statusPos] shl 4) + d[statusPos + 1]

            val numPens = d[NUM_PEN_POS[revision]]
            var c = NUM_PEN_POS[revision] + 1
            val size = PEN_DATA_SIZE[revision]
            val pens = ArrayList<InkAgent>()
            for (index in 0 until numPens) {
                val info = s.substring(c, c + size).toLong(16)
                val agent = if (size == 4) {
                    InkAgent(
                        index = index,
                        kind = if (index < numPens / 2.0) AgentKind.HEAD else AgentKind.SUPPLY,
                        type = REVISION_2_TYPE.getOrElse(((info and 0xF000) shr 12).toInt()) { 0 },
                        levelPercent = (info and 0x007F).toInt(),
                        levelTrigger = ((info and 0x0E00) shr 9).toInt(),
                        health = ((info and 0x0180) shr 7).toInt(),
                    )
                } else {
                    InkAgent(
                        index = index,
                        kind = (if (info and 0x80000000L != 0L) 1 else 0) + ((if (info and 0x40000000L != 0L) 1 else 0) shl 1),
                        type = ((info and 0x3F000000L) shr 24).toInt(),
                        levelPercent = (info and 0xFF).toInt(),
                        levelTrigger = ((info and 0x70000L) shr 16).toInt(),
                        health = ((info and 0xC000L) shr 14).toInt(),
                    )
                }
                pens += agent
                c += size
            }
            PrinterStatus(
                revision = revision,
                agents = pens,
                statusCode = statusByte,
                condition = conditionOf(statusByte, pens),
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Maps HPLIP's STATUS_PRINTER_* numbers (minus 1000) to the few states the UI distinguishes. */
    fun conditionOf(code: Int, agents: List<InkAgent> = emptyList()): PrinterCondition = when (code) {
        0 -> if (agents.any { it.isLow && !it.isMissing }) PrinterCondition.LOW_INK else PrinterCondition.IDLE
        1 -> PrinterCondition.BUSY
        2, 4 -> PrinterCondition.PRINTING
        46 -> PrinterCondition.POWER_SAVE
        44, 45 -> PrinterCondition.CLEANING
        9 -> PrinterCondition.OUT_OF_PAPER
        14, 16, 37, 36 -> PrinterCondition.PAPER_JAM
        15 -> PrinterCondition.CARRIAGE_STALL
        32 -> PrinterCondition.COVER_OPEN
        48, 49 -> PrinterCondition.CARTRIDGE_MISSING
        8, 17, 47, 63, 64, 59 -> PrinterCondition.CARTRIDGE_PROBLEM
        26, 53 -> PrinterCondition.OUT_OF_INK
        54, in 501..511 -> PrinterCondition.LOW_INK
        18, 19, 25, 27, 28 -> PrinterCondition.ERROR
        800 -> PrinterCondition.WARMING_UP
        else -> PrinterCondition.UNKNOWN
    }

    /** Convenience: status straight from a full IEEE-1284 device id. */
    fun fromDeviceId(id: String?): PrinterStatus? = parseS(parseDeviceId(id)["S"])
}
