package com.mmetem55.prytinq.scan

/** Where the page comes from. */
enum class ScanSource { PLATEN, ADF, ADF_DUPLEX }

enum class ScanColor { COLOR, GRAY, MONO }

enum class ScanProtocol { ESCL, LEDM, ESCI, SCL }

/** What one input (glass, feeder, duplex feeder) can do. Sizes are in 1/300 inch, the unit both eSCL and HP LEDM use for scan regions. */
data class ScanSourceCaps(
    val source: ScanSource,
    val minWidth: Int,
    val minHeight: Int,
    val maxWidth: Int,
    val maxHeight: Int,
    val resolutions: List<Int>,
    val colors: Set<ScanColor>,
)

data class ScanCaps(val protocol: ScanProtocol, val model: String, val sources: List<ScanSourceCaps>) {
    fun caps(source: ScanSource): ScanSourceCaps? = sources.firstOrNull { it.source == source }
}

/** One scan request. The region is in 1/300 inch from the top-left corner of the glass. */
data class ScanRequest(
    val source: ScanSource,
    val color: ScanColor,
    val dpi: Int,
    val width: Int,
    val height: Int,
    val xOffset: Int = 0,
    val yOffset: Int = 0,
)

/** A scan region the user can pick; null size = the whole scannable area. */
data class ScanPaper(val id: String, val label: String, val widthMm: Float, val heightMm: Float) {
    val width300: Int get() = Math.round(widthMm / 25.4f * 300f)
    val height300: Int get() = Math.round(heightMm / 25.4f * 300f)

    companion object {
        val AUTO = ScanPaper("auto", "Auto", 0f, 0f)
        val all = listOf(
            AUTO,
            ScanPaper("a4", "A4", 210f, 297f),
            ScanPaper("letter", "Letter", 215.9f, 279.4f),
            ScanPaper("legal", "Legal", 215.9f, 355.6f),
            ScanPaper("a5", "A5", 148f, 210f),
            ScanPaper("a6", "A6", 105f, 148f),
            ScanPaper("b5", "B5", 176f, 250f),
            ScanPaper("p4x6", "10x15 cm (4x6 in)", 101.6f, 152.4f),
            ScanPaper("p5x7", "13x18 cm (5x7 in)", 127f, 177.8f),
        )
        fun byId(id: String?) = all.firstOrNull { it.id == id } ?: AUTO
    }
}

/** Error with a short, user-presentable cause; [code] is also used to pick the translated message. */
class ScanException(val code: Code, message: String) : java.io.IOException(message) {
    enum class Code { BUSY, NO_DOCS, UNSUPPORTED, CANCELLED, FAILED, JAM, COVER_OPEN }
}

interface ScannerBackend {
    val protocol: ScanProtocol
    fun capabilities(): ScanCaps

    /** Scans and calls [onPage] with the encoded image (JPEG) of every page as soon as it arrives. Blocking; throws [ScanException]. */
    fun scan(req: ScanRequest, cancelled: () -> Boolean, onStatus: (String) -> Unit, onPage: (ByteArray) -> Unit)
}

/** Small thread-safe text log for scanner traffic, shown to the user when something fails. */
object ScanLog {
    private val lines = ArrayDeque<String>()
    @Synchronized fun add(line: String) {
        lines.addLast(line.take(400)); while (lines.size > 300) lines.removeFirst()
        runCatching { android.util.Log.d("Scan", line.take(400)) }
    }
    @Synchronized fun text(): String = lines.joinToString("\n")
    @Synchronized fun clear() = lines.clear()
}
