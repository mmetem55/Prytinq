package com.mmetem55.prytinq.print

import com.mmetem55.prytinq.printer.PrintMode
import com.mmetem55.prytinq.printer.PrinterProfile
import kotlin.math.abs

/** HP color handling (CUPS cupsRowStep): 0 = RGB color, 1 = "high quality grayscale" (CMY), 2 = black-ink-only grayscale. */
enum class ColorMode(val hpCode: Int) {
    COLOR(0),
    GRAY(1),
    BLACK_ONLY(2),
}

enum class Orientation { AUTO, PORTRAIT, LANDSCAPE }

enum class Scaling { FIT, FILL, ACTUAL }

enum class PageSelection { ALL, ODD, EVEN }

/** Printer-side double-sided printing (only for models whose driver offers it): binding on the long or the short edge. */
enum class DuplexMode { NONE, LONG_EDGE, SHORT_EDGE }

/** Which setting the user just changed; it wins when HPLIP's UI constraints force another one to move. */
enum class Pin { QUALITY, MEDIA, COLOR }

/** Everything the user can choose for one print job. Persisted as the defaults for the next job. */
data class PrintSettings(
    val paper: Paper = Paper.A4,
    val orientation: Orientation = Orientation.AUTO,
    val color: ColorMode = ColorMode.COLOR,
    /** [PrintMode.id] from the printer profile ("FastDraft", "Normal", "Best", "Photo", …). */
    val qualityId: String = "Normal",
    /** [com.mmetem55.prytinq.printer.MediaKind.id] ("Plain", "Glossy", …). */
    val mediaId: String = "Plain",
    val scaling: Scaling = Scaling.FIT,
    val pagesPerSheet: Int = 1,
    val copies: Int = 1,
    /** Human page ranges like "1-3,5,8-"; blank = all pages. */
    val pageRange: String = "",
    val pageSelection: PageSelection = PageSelection.ALL,
    val reverse: Boolean = false,
    /** Extra white border inside the printable area, in points. */
    val extraMarginPt: Float = 0f,
    /** -50..50, 0 = unchanged. */
    val brightness: Int = 0,
    /** -50..50, 0 = unchanged. */
    val contrast: Int = 0,
    /** Mirror the page horizontally (iron-on transfers, tracing). */
    val mirror: Boolean = false,
    /** Persisted per printer ([SettingsStore.saveFor]); cleared by [normalized] when the printer / paper / paper type cannot do it. */
    val duplex: DuplexMode = DuplexMode.NONE,
    /** Print to the paper edge (Epson ESC/P-R "T" sizes, Gutenprint FullBleed). Never together with [duplex]. */
    val borderless: Boolean = false,
) {
    /** The resolved quality mode for [profile]. */
    fun mode(profile: PrinterProfile): PrintMode = profile.mode(qualityId)

    /**
     * Fits the settings to [profile]: unsupported paper/quality/type/color fall back to something valid and HPLIP's UIConstraints are resolved — the setting
     * in [pinned] (the one the user just touched) wins.
     */
    fun normalized(profile: PrinterProfile, pinned: Pin? = null): PrintSettings {
        var paper = this.paper
        if (!profile.supports(paper)) {
            paper = listOf(Paper.A4, Paper.LETTER).firstOrNull { profile.supports(it) }
                ?: Paper.all.firstOrNull { profile.supports(it) } ?: paper
        }
        val curMode = profile.mode(qualityId)
        val curMedia = profile.media(mediaId)
        val curColor = if (color in profile.colorModes) color else profile.colorModes.first()

        // Pick the valid (quality, paper type, color) combination closest to the current one. The setting the user just touched is held fixed when any valid
        // combination keeps it; otherwise it gives way too.
        data class Combo(val mode: PrintMode, val media: com.mmetem55.prytinq.printer.MediaKind, val color: ColorMode)
        val all = profile.modes.flatMap { m -> profile.media.flatMap { md -> profile.colorModes.map { c -> Combo(m, md, c) } } }
            .filter { !profile.conflicts(it.mode.id, it.media.id, it.color) }
        fun cost(c: Combo, p: Pin?): Double {
            var x = 0.0
            if (c.mode != curMode) x += (if (p == Pin.MEDIA || p == Pin.COLOR) 1.0 else 6.0) + abs(c.mode.outputType - curMode.outputType) * 0.1
            if (c.media != curMedia) x += if (p == Pin.MEDIA) 6.0 else if (p == Pin.COLOR) 2.0 else 1.0
            if (c.color != curColor) x += if (p == Pin.COLOR) 6.0 else 2.0
            return x
        }
        fun keeps(c: Combo, p: Pin?) = when (p) {
            Pin.QUALITY, null -> c.mode == curMode
            Pin.MEDIA -> c.media == curMedia
            Pin.COLOR -> c.color == curColor
        }
        val best = if (!profile.conflicts(curMode.id, curMedia.id, curColor)) Combo(curMode, curMedia, curColor)
        else (all.filter { keeps(it, pinned) }.ifEmpty { all }).minByOrNull { cost(it, pinned) } ?: Combo(curMode, curMedia, curColor)
        val mode = best.mode; val media = best.media; val color = best.color
        val duplexOk = duplex != DuplexMode.NONE && profile.canDuplex(paper, media.id, mode.id)
        return copy(
            duplex = if (duplexOk) duplex else DuplexMode.NONE,
            borderless = borderless && !duplexOk && profile.canBorderless(paper, media.id, mode.id),
            paper = paper, qualityId = mode.id, mediaId = media.id, color = color,
            copies = copies.coerceIn(1, 100),
            pagesPerSheet = pagesPerSheet.coerceIn(1, 10),
            brightness = brightness.coerceIn(-50, 50), contrast = contrast.coerceIn(-50, 50),
        )
    }
}

