package com.mmetem55.prytinq.driver.escpos

import com.mmetem55.prytinq.printer.MediaKind
import com.mmetem55.prytinq.printer.PrintMode
import com.mmetem55.prytinq.printer.PrinterProfile
import com.mmetem55.prytinq.printer.ProfileSize
import com.mmetem55.prytinq.print.ColorMode
import com.mmetem55.prytinq.print.Paper

/** Profile for generic Bluetooth receipt/label printers (ESC/POS raster): 58 mm and 80 mm rolls at 203 dpi, black and white. */
object EscposProfiles {
    const val DPI = 203
    /** 384 / 576 printable dots at 203 dpi, expressed in points. */
    private const val W58 = 384 * 72f / DPI
    private const val W80 = 576 * 72f / DPI
    private const val LEN = 841.9f   // A4 length: the page is trimmed after its last printed line

    val profile: PrinterProfile by lazy {
        val sizes = listOf(W58 to "58 mm roll", W80 to "80 mm roll").mapNotNull { (w, label) ->
            val p = Paper.ensure(w, LEN, label) ?: return@mapNotNull null
            ProfileSize(p.id, p.label, p.widthPt, p.heightPt, p.pclId, floatArrayOf(0f, 0f, 0f, 0f))
        }
        PrinterProfile(
            id = "escpos-generic", margins = floatArrayOf(0f, 0f, 0f, 0f), mechOffset = 0, mechOffsetBSize = null,
            sizes = sizes, media = listOf(MediaKind("roll", "Roll", 0, 0)),
            modes = listOf(PrintMode("Normal", "Normal", 0, DPI, DPI)),
            colorModes = listOf(ColorMode.GRAY), colorIds = linkedMapOf(ColorMode.GRAY to "MONO"), constraints = emptyList(),
        )
    }
}
