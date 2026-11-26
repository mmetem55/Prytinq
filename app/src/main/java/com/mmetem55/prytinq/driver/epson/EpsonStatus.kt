package com.mmetem55.prytinq.driver.epson

import com.mmetem55.prytinq.driver.hp.AgentKind
import com.mmetem55.prytinq.driver.hp.AgentType
import com.mmetem55.prytinq.driver.hp.InkAgent
import com.mmetem55.prytinq.driver.hp.PrinterCondition
import com.mmetem55.prytinq.driver.hp.PrinterStatus
import com.mmetem55.prytinq.R

/**
 * Epson's printer status block ("@BDC ST2"): what the printer answers to the remote-mode `ST` command. The layout and the
 * code tables follow `serAnalyzeStatus()` of Epson's ESC/P-R library (lib/epson-escpr-services.c, GPL-2.0-or-later); the
 * ink entry is {cartridge, colour code, remaining %} where a value above 100 is a status letter (that library's
 * 'w'/'r' failed, 'n' not present, 'i' unreadable, 'g' n/a). Pure Kotlin, host-testable.
 *
 * Not checked against a real printer: the request below is built from the library's remote-command framing, and whether a
 * given model answers it on its USB interface is unknown.
 */
object EpsonStatus {

    /** `ESC ( R` remote mode, command `ST` (status), then leave remote mode. */
    val REQUEST: ByteArray = byteArrayOf(0x1B, 0x28, 0x52, 0x08, 0x00, 0x00) + "REMOTE1".toByteArray(Charsets.ISO_8859_1) +
        byteArrayOf('S'.code.toByte(), 'T'.code.toByte(), 0x01, 0x00, 0x01, 0x1B, 0x00, 0x00, 0x00)

    private val MARK = "ST2".toByteArray(Charsets.ISO_8859_1)

    private fun find(b: ByteArray): Int {
        outer@ for (i in 0..b.size - MARK.size) { for (k in MARK.indices) if (b[i + k] != MARK[k]) continue@outer; return i }
        return -1
    }

    /** True once [b] holds a whole status block (header, 2-byte length, all of the entries). */
    fun isComplete(b: ByteArray): Boolean {
        val i = find(b); if (i < 0 || b.size < i + 7) return false
        val len = (b[i + 5].toInt() and 0xFF) or ((b[i + 6].toInt() and 0xFF) shl 8)
        return b.size >= i + 7 + len
    }

    /** Light / special colours that have no [AgentType] of their own: shown with their own name. */
    private fun colour(code: Int): Pair<Int, Int> = when (code) {            // type, labelRes (0 = by type)
        0x00 -> AgentType.BLACK to 0
        0x01 -> AgentType.CYAN to 0
        0x02 -> AgentType.MAGENTA to 0
        0x03 -> AgentType.YELLOW to 0
        0x04 -> AgentType.CYAN to R.string.printopt_ink_light_cyan
        0x05 -> AgentType.MAGENTA to R.string.printopt_ink_light_magenta
        0x06 -> AgentType.YELLOW to R.string.printopt_ink_light_yellow
        0x07 -> AgentType.YELLOW to R.string.printopt_ink_dark_yellow
        0x08, 0x0C -> AgentType.PHOTO_BLACK to R.string.printopt_ink_light_black
        0x09 -> 0x3E to R.string.printopt_ink_red
        0x0A -> 0x3E to R.string.printopt_ink_violet
        0x0B -> 0x3E to R.string.printopt_ink_clear
        0x0D -> 0x3E to R.string.printopt_ink_orange
        0x0E -> 0x3E to R.string.printopt_ink_green
        0x0F -> 0x3E to R.string.printopt_ink_white
        0x40 -> AgentType.CMY to 0
        else -> 0x3E to 0
    }

    /** Decodes a reply; null when [raw] has no complete `ST2` block. */
    fun parse(raw: ByteArray): PrinterStatus? {
        if (!isComplete(raw)) return null
        val at = find(raw)
        var pos = at + 7
        val end = pos + ((raw[at + 5].toInt() and 0xFF) or ((raw[at + 6].toInt() and 0xFF) shl 8))
        var state = 4            // idle
        var error = -1
        var inkLowWarning = false
        val agents = ArrayList<InkAgent>()
        while (pos + 2 <= end) {
            val header = raw[pos].toInt() and 0xFF
            val n = raw[pos + 1].toInt() and 0xFF
            if (pos + 2 + n > raw.size) break
            val p = IntArray(n) { raw[pos + 2 + it].toInt() and 0xFF }
            pos += 2 + n
            if (n == 0) continue
            when (header) {
                0x01 -> state = p[0]
                0x02 -> error = p[0]
                0x04 -> if (p.any { it in 0x10..0x1A }) inkLowWarning = true
                0x0F -> {
                    val block = p[0]
                    if (block >= 3) for (i in 0 until (n - 1) / block) {
                        val o = 1 + i * block
                        val (type, label) = colour(p[o + 1])
                        val q = p[o + 2]
                        val status = when {
                            q <= 100 -> null
                            q == 'n'.code -> 'n'
                            q == 'w'.code || q == 'r'.code -> 'w'
                            else -> 'i'
                        }
                        when (status) {
                            'n' -> agents += InkAgent(i, AgentKind.SUPPLY, AgentType.NONE, 0, 0, 0)
                            'w' -> agents += InkAgent(i, AgentKind.SUPPLY, type, 0, 7, 3, label)
                            'i' -> agents += InkAgent(i, AgentKind.SUPPLY, type, 0, 0, 1, label)   // level unknown: shown as 0 %, not low
                            else -> agents += InkAgent(i, AgentKind.SUPPLY, type, q, if (q == 0) 7 else if (q <= 10) 5 else 0, 0, label)
                        }
                    }
                }
            }
        }
        val condition = when {
            error == 0x04 -> PrinterCondition.PAPER_JAM
            error == 0x05 || error == 0x47 -> PrinterCondition.OUT_OF_INK
            error == 0x06 || error == 0x4C || error == 0x57 -> PrinterCondition.OUT_OF_PAPER
            error == 0x02 || error == 0x1A -> PrinterCondition.COVER_OPEN
            error >= 0 -> PrinterCondition.ERROR
            state == 0x00 -> PrinterCondition.ERROR
            state == 0x07 -> PrinterCondition.CLEANING
            state == 0x01 || state == 0x02 || state == 0x0D -> PrinterCondition.PRINTING
            state == 0x03 -> PrinterCondition.BUSY
            state == 0x0A -> PrinterCondition.POWER_SAVE
            inkLowWarning || agents.any { it.isLow && !it.isMissing } -> PrinterCondition.LOW_INK
            else -> PrinterCondition.IDLE
        }
        return PrinterStatus(0, agents, state, condition)
    }
}
