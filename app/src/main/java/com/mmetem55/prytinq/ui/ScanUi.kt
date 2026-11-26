package com.mmetem55.prytinq.ui

import com.mmetem55.prytinq.scan.ScanCaps
import com.mmetem55.prytinq.scan.ScanColor
import com.mmetem55.prytinq.scan.export.bmp
import com.mmetem55.prytinq.scan.ScanPaper
import com.mmetem55.prytinq.scan.ScanSource
import java.io.File

enum class ScanMode { DOCUMENT, PHOTO }

enum class ScanFormat(val ext: String, val mime: String, val label: String) {
    PDF("pdf", "application/pdf", "PDF"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Word"),
    ODT("odt", "application/vnd.oasis.opendocument.text", "OpenDocument"),
    RTF("rtf", "application/rtf", "RTF"),
    JPG("jpg", "image/jpeg", "JPG"),
    PNG("png", "image/png", "PNG"),
    WEBP("webp", "image/webp", "WebP"),
    BMP("bmp", "image/bmp", "BMP");

    val isImage get() = this == JPG || this == PNG || this == WEBP || this == BMP

    companion object {
        /** Documents are saved as documents, photos as pictures. */
        fun forMode(m: ScanMode) = if (m == ScanMode.DOCUMENT) listOf(PDF, DOCX, ODT, RTF) else listOf(JPG, PNG, WEBP, BMP)
    }
}

/** One scanned page, kept on disk as the JPEG the scanner sent. */
data class ScanPage(val id: Long, val file: File, val width: Int, val height: Int, val dpi: Int)

/** A file ready to be saved or shared. */
class ScanOutput(val name: String, val mime: String, val file: File)

data class ScanUi(
    val mode: ScanMode? = null,
    val probing: Boolean = false,
    val caps: ScanCaps? = null,
    /** The printer has no scanner this app can drive. */
    val unsupported: Boolean = false,
    val error: String? = null,
    val scanning: Boolean = false,
    val status: String? = null,
    val busy: Boolean = false,
    val pages: List<ScanPage> = emptyList(),
    val source: ScanSource = ScanSource.PLATEN,
    val color: ScanColor = ScanColor.COLOR,
    val dpi: Int = 300,
    val paperId: String = ScanPaper.AUTO.id,
    val format: ScanFormat = ScanFormat.PDF,
    val showLog: Boolean = false,
    /** Recognised text of the scan, shown in a dialog; [ocrBusy] while it runs. */
    val ocrText: String? = null,
    val ocrBusy: Boolean = false,
)

/** What happens to a finished scan without the user pressing anything. */
enum class ScanAuto { OFF, SAVE, EMAIL }

/**
 * "Send / save" preferences, kept on this phone only. [folder] is a folder the user picked (a persisted Storage Access Framework tree, which also reaches
 * cloud providers); [emailTo] only pre-fills the recipient of the mail draft.
 */
data class ScanSendSettings(val auto: ScanAuto = ScanAuto.OFF, val folder: String? = null, val folderName: String? = null, val emailTo: String = "")
