package com.mmetem55.prytinq.transport.net

import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.driver.hp.AgentKind
import com.mmetem55.prytinq.driver.hp.AgentType
import com.mmetem55.prytinq.driver.hp.InkAgent
import com.mmetem55.prytinq.driver.hp.PrinterCondition
import com.mmetem55.prytinq.driver.hp.PrinterStatus

/**
 * Ink levels of a network printer from the standard Printer-MIB (RFC 3805, `prtMarkerSupplies*`), over SNMPv1 "public". Works for any printer with SNMP
 * switched on, so it covers Epson / Gutenprint-driven printers that have no IPP.
 */
object SnmpInk {
    private const val DESCRIPTION = "1.3.6.1.2.1.43.11.1.1.6.1."   // + supply index
    private const val MAX_CAPACITY = "1.3.6.1.2.1.43.11.1.1.8.1."
    private const val LEVEL = "1.3.6.1.2.1.43.11.1.1.9.1."

    fun read(host: String): PrinterStatus? {
        val agents = ArrayList<InkAgent>()
        for (n in 1..12) {
            val name = Snmp.getString(host, DESCRIPTION + n, 1_200)
            if (name == null) { if (n == 1) return null else break }
            val max = Snmp.getInt(host, MAX_CAPACITY + n, 1_200) ?: continue
            val level = Snmp.getInt(host, LEVEL + n, 1_200) ?: continue
            val pct = percent(level, max) ?: continue
            val (type, label) = classify(name)
            agents += InkAgent(agents.size, AgentKind.SUPPLY, type, pct, if (pct == 0) 7 else if (pct <= 10) 5 else 0, 0, label)
        }
        if (agents.isEmpty()) return null
        val cond = when {
            agents.any { it.levelPercent == 0 } -> PrinterCondition.OUT_OF_INK
            agents.any { it.isLow } -> PrinterCondition.LOW_INK
            else -> PrinterCondition.IDLE
        }
        return PrinterStatus(0, agents, 0, cond)
    }

    /** level / capacity as 0..100; the MIB's negative codes (-1 other, -2 unknown, -3 "some remaining") give null. */
    internal fun percent(level: Long, max: Long): Int? {
        if (level < 0 || max <= 0) return null
        return (level * 100 / max).toInt().coerceIn(0, 100)
    }

    internal fun classify(desc: String): Pair<Int, Int> {
        val d = desc.lowercase()
        return when {
            d.contains("cyan") -> AgentType.CYAN to (if (d.contains("light")) R.string.printopt_ink_light_cyan else 0)
            d.contains("magenta") -> AgentType.MAGENTA to (if (d.contains("light")) R.string.printopt_ink_light_magenta else 0)
            d.contains("yellow") -> AgentType.YELLOW to 0
            d.contains("black") -> if (d.contains("photo") || d.contains("light")) AgentType.PHOTO_BLACK to 0 else AgentType.BLACK to 0
            d.contains("tri") || d.contains("colour") || d.contains("color") -> AgentType.CMY to 0
            else -> 0x3E to 0
        }
    }
}
