package com.mmetem55.prytinq.driver.ipp

import com.mmetem55.prytinq.driver.hp.AgentKind
import com.mmetem55.prytinq.driver.hp.AgentType
import com.mmetem55.prytinq.driver.hp.InkAgent
import com.mmetem55.prytinq.driver.hp.PrinterCondition
import com.mmetem55.prytinq.driver.hp.PrinterStatus
import com.mmetem55.prytinq.printer.MediaKind
import com.mmetem55.prytinq.printer.PrintMode
import com.mmetem55.prytinq.printer.PrinterProfile
import com.mmetem55.prytinq.printer.ProfileSize
import com.mmetem55.prytinq.print.ColorMode
import com.mmetem55.prytinq.print.Paper
import com.mmetem55.prytinq.print.PrintSettings

/** Builds the app's [PrinterProfile] (what the settings screen offers) from what an IPP printer reports it can do. */
object IppProfiles {

    private const val DEFAULT_MARGIN_PT = 8.5f   // 3 mm: typical for inkjets that do not publish margins

    fun profileFor(caps: IppPrinterCaps): PrinterProfile {
        val sizes = caps.mediaSizes.mapNotNull { s ->
            val label = s.keyword?.let { prettyKeyword(it) }
            val paper = Paper.ensure(s.widthPt, s.heightPt, label) ?: return@mapNotNull null
            ProfileSize(paper.id, paper.label, paper.widthPt, paper.heightPt, paper.pclId, s.margins)
        }.distinctBy { it.id }.ifEmpty {
            listOf(Paper.A4, Paper.LETTER).map { ProfileSize(it.id, it.label, it.widthPt, it.heightPt, it.pclId, null) }
        }
        val margins = sizes.firstNotNullOfOrNull { it.margins } ?: floatArrayOf(DEFAULT_MARGIN_PT, DEFAULT_MARGIN_PT, DEFAULT_MARGIN_PT, DEFAULT_MARGIN_PT)

        val res = caps.pwgResolutions.filter { it.units == 3 }.map { it.x to it.y }.distinct().sortedBy { it.first }.ifEmpty { listOf(300 to 300) }
        val low = res.first()
        val mid = res.firstOrNull { it.first >= 300 } ?: res.last()
        val high = res.last()
        val modes = caps.qualities.ifEmpty { listOf(4) }.sorted().mapNotNull {
            when (it) {
                3 -> PrintMode("Draft", "Draft", -2, low.first, low.second)
                4 -> PrintMode("Normal", "Normal", 0, mid.first, mid.second)
                5 -> PrintMode("Best", "Best", 1, high.first, high.second)
                else -> null
            }
        }.ifEmpty { listOf(PrintMode("Normal", "Normal", 0, mid.first, mid.second)) }

        val media = caps.mediaTypes.map { MediaKind(it, prettyKeyword(it), 0, 0) }
            .ifEmpty { listOf(MediaKind("auto", "Automatic", 0, 0)) }

        val colors = ArrayList<ColorMode>()
        val ids = LinkedHashMap<ColorMode, String>()
        if (caps.colorModes.isEmpty() || "color" in caps.colorModes || "auto" in caps.colorModes) { colors += ColorMode.COLOR; ids[ColorMode.COLOR] = "color" }
        if ("monochrome" in caps.colorModes) { colors += ColorMode.GRAY; ids[ColorMode.GRAY] = "monochrome" }
        if (colors.isEmpty()) { colors += ColorMode.COLOR; ids[ColorMode.COLOR] = "color" }

        return PrinterProfile(
            id = "ipp-" + (caps.makeAndModel.ifBlank { caps.name }).hashCode().toUInt().toString(16),
            margins = margins, mechOffset = 0, mechOffsetBSize = null,
            sizes = sizes, media = media, modes = modes, colorModes = colors, colorIds = ids, constraints = emptyList(),
        )
    }

    /** IPP job attributes for [settings] against [caps]. */
    fun jobOptions(settings: PrintSettings, profile: PrinterProfile, caps: IppPrinterCaps): IppJobOptions {
        val mode = profile.mode(settings.qualityId)
        val quality = when (mode.id) { "Draft", "FastDraft" -> 3; "Best", "Photo" -> 5; else -> 4 }
        val media = profile.media(settings.mediaId)
        val kw = caps.mediaKeywordFor(settings.paper.widthPt, settings.paper.heightPt)
        return IppJobOptions(
            copies = if (caps.copiesMax > 1) settings.copies else 1,
            quality = if (caps.qualities.isEmpty()) null else quality,
            colorMode = if (caps.colorModes.isEmpty()) null else if (settings.color == ColorMode.COLOR) "color" else "monochrome",
            mediaKeyword = kw,
            widthPt = settings.paper.widthPt, heightPt = settings.paper.heightPt,
            mediaType = media.id.takeIf { it != "auto" },
            scalingNone = caps.supportsScalingNone,
        )
    }

    /** Ink levels and condition in the same shape the HP status decoder produces, so the UI shows both alike. */
    fun statusFor(caps: IppPrinterCaps): PrinterStatus {
        val agents = caps.markers.filter { it.type.contains("ink") || it.type.contains("toner") || it.type.isBlank() }.mapIndexed { i, m ->
            InkAgent(i, AgentKind.SUPPLY, agentType(m), m.levelPercent, if (m.levelPercent <= m.lowLevel) 5 else 0, 0)
        }
        val r = caps.stateReasons
        val cond = when {
            r.any { it.startsWith("media-jam") } -> PrinterCondition.PAPER_JAM
            r.any { it.startsWith("media-empty") || it.startsWith("media-needed") } -> PrinterCondition.OUT_OF_PAPER
            r.any { it.startsWith("marker-supply-empty") } -> PrinterCondition.OUT_OF_INK
            r.any { it.startsWith("cover-open") || it.startsWith("door-open") } -> PrinterCondition.COVER_OPEN
            caps.state == 5 -> PrinterCondition.ERROR
            caps.state == 4 -> PrinterCondition.PRINTING
            r.any { it.startsWith("marker-supply-low") } || agents.any { it.isLow } -> PrinterCondition.LOW_INK
            else -> PrinterCondition.IDLE
        }
        return PrinterStatus(0, agents, 0, cond)
    }

    private fun agentType(m: IppMarker): Int {
        val c = m.colorHex.lowercase(); val n = m.name.lowercase()
        return when {
            c == "#000000" || n.contains("black") -> AgentType.BLACK
            c == "#00ffff" || n.contains("cyan") -> AgentType.CYAN
            c == "#ff00ff" || n.contains("magenta") -> AgentType.MAGENTA
            c == "#ffff00" || n.contains("yellow") -> AgentType.YELLOW
            n.contains("tri") || n.contains("color") -> AgentType.CMY
            else -> 0x3E
        }
    }

    fun prettyKeyword(k: String): String {
        // iso_a4_210x297mm -> "A4 210x297mm"; photographic-glossy -> "Photographic glossy"
        val m = Regex("^(?:iso|na|jis|om|jpn|prc|roc)_([a-z0-9.\\-]+)_(\\d+(?:\\.\\d+)?x\\d+(?:\\.\\d+)?(?:mm|in))$").find(k)
        if (m != null) return m.groupValues[1].replace('-', ' ').replaceFirstChar { it.uppercase() } + " " + m.groupValues[2]
        return k.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}
