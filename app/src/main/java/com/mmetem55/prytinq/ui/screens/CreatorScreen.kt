package com.mmetem55.prytinq.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.create.BarcodeType
import com.mmetem55.prytinq.create.Barcodes
import com.mmetem55.prytinq.create.CreatorLayouts
import com.mmetem55.prytinq.create.CreatorPdf
import com.mmetem55.prytinq.create.CreatorPhotos
import com.mmetem55.prytinq.create.Crop
import com.mmetem55.prytinq.create.PageSpec
import com.mmetem55.prytinq.create.QrCode
import com.mmetem55.prytinq.create.QrEcc
import com.mmetem55.prytinq.create.QrPayloads
import com.mmetem55.prytinq.print.Paper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.YearMonth
import java.util.Locale
import java.util.UUID

private enum class CTab { QR, BARCODE, PHOTO, COLLAGE, CALENDAR }
private enum class QrKind { TEXT, URL, WIFI, VCARD, EMAIL, PHONE }

/** Everything the user can set on the Create screen; one immutable value so the page list can be derived from it. */
private data class CParams(
    val tab: CTab = CTab.QR,
    // QR
    val qrKind: QrKind = QrKind.URL,
    val text: String = "", val ssid: String = "", val wifiPass: String = "", val wifiSec: String = "WPA", val wifiHidden: Boolean = false,
    val name: String = "", val phone: String = "", val email: String = "", val org: String = "", val subject: String = "",
    // barcode
    val barType: BarcodeType = BarcodeType.CODE128, val barText: String = "",
    // label sheets
    val labelMm: Int = 40, val labelW: Int = 60, val labelH: Int = 30, val count: Int = 0, val gapMm: Int = 4, val frames: Boolean = true, val caption: Boolean = true,
    // photos
    val photos: List<Uri> = emptyList(), val sizeIdx: Int = 0, val copies: Int = 0, val rotate: Boolean = false, val photoGap: Int = 2, val cutLines: Boolean = true,
    val selPhoto: Int = 0, val photoCrops: Map<Int, Crop> = emptyMap(),
    // collage
    val layoutIdx: Int = 3, val collageGap: Int = 3, val landscape: Boolean = false, val selCell: Int = 0, val cellCrops: Map<Int, Crop> = emptyMap(),
    // calendar
    val ym: YearMonth = YearMonth.now(), val wholeYear: Boolean = false, val mondayFirst: Boolean = true, val calPhoto: Uri? = null, val calCrop: Crop = Crop(),
)

private val COUNTS = listOf(0, 1, 2, 4, 6, 8, 12, 24)
private val COPIES = listOf(0, 1, 2, 4, 6, 8, 12, 20)

private fun qrText(p: CParams): String = when (p.qrKind) {
    QrKind.TEXT -> p.text
    QrKind.URL -> if (p.text.isBlank()) "" else QrPayloads.url(p.text.trim())
    QrKind.WIFI -> if (p.ssid.isBlank()) "" else QrPayloads.wifi(p.ssid, p.wifiPass, p.wifiSec, p.wifiHidden)
    QrKind.VCARD -> if (p.name.isBlank()) "" else QrPayloads.vcard(p.name, p.phone, p.email, p.org, if (p.text.isBlank()) "" else QrPayloads.url(p.text.trim()))
    QrKind.EMAIL -> if (p.email.isBlank()) "" else QrPayloads.email(p.email.trim(), p.subject)
    QrKind.PHONE -> if (p.phone.isBlank()) "" else QrPayloads.phone(p.phone.trim())
}

/** Builds the pages for [p]; throws IllegalArgumentException (message = reason) when the input is not printable yet. */
private fun buildPages(p: CParams, paper: Paper, margins: FloatArray, locale: Locale): List<PageSpec> {
    val w = paper.widthPt; val h = paper.heightPt
    return when (p.tab) {
        CTab.QR -> {
            val text = qrText(p)
            require(text.isNotBlank()) { "empty" }
            val code = QrCode.encodeText(text, QrEcc.MEDIUM)
            CreatorLayouts.labelSheets(w, h, margins, CreatorLayouts.LabelContent.Qr(code, if (p.caption && p.qrKind != QrKind.WIFI) text else null), p.labelMm.toFloat(), p.labelMm.toFloat(), p.gapMm.toFloat(), p.count, p.frames)
        }
        CTab.BARCODE -> {
            require(p.barText.isNotBlank()) { "empty" }
            val bars = Barcodes.encode(p.barType, p.barText) ?: throw IllegalArgumentException("barcode")
            CreatorLayouts.labelSheets(w, h, margins, CreatorLayouts.LabelContent.Bar(bars), p.labelW.toFloat(), p.labelH.toFloat(), p.gapMm.toFloat(), p.count, p.frames)
        }
        CTab.PHOTO -> {
            require(p.photos.isNotEmpty()) { "nophoto" }
            val size = CreatorLayouts.PHOTO_SIZES[p.sizeIdx]
            p.photos.indices.flatMap { i ->
                val crop = p.photoCrops[i] ?: Crop()
                val n = if (p.copies <= 0) 1000 else p.copies
                val pages = CreatorLayouts.photoSheets(w, h, margins, size, List(n) { CreatorLayouts.PhotoItem(i, crop) }, p.photoGap.toFloat(), p.cutLines, p.rotate)
                if (p.copies <= 0) pages.take(1) else pages
            }
        }
        CTab.COLLAGE -> {
            val layout = CreatorLayouts.COLLAGES[p.layoutIdx]
            val cellPhotos = layout.cells.indices.map { if (p.photos.isEmpty()) null else it % p.photos.size }
            val crops = layout.cells.indices.map { p.cellCrops[it] ?: Crop() }
            listOf(CreatorLayouts.collage(w, h, margins, layout, cellPhotos, crops, p.collageGap.toFloat(), p.landscape))
        }
        CTab.CALENDAR -> {
            val months = if (p.wholeYear) (1..12).map { YearMonth.of(p.ym.year, it) } else listOf(p.ym)
            months.map { CreatorLayouts.calendarMonth(w, h, margins, it, p.mondayFirst, if (p.calPhoto != null) 0 else null, p.calCrop, locale) }
        }
    }
}

/** Photos used by the pages of [p], in the order of the photo indices the primitives refer to. */
private fun photoUris(p: CParams): List<Uri> = when (p.tab) {
    CTab.PHOTO, CTab.COLLAGE -> p.photos
    CTab.CALENDAR -> listOfNotNull(p.calPhoto)
    else -> emptyList()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatorScreen(
    paper: Paper,
    /** Hardware margins of [paper] on the selected printer: left, bottom, right, top (points). */
    margins: FloatArray,
    onBack: () -> Unit,
    /** Called with the finished PDF (name, file, page count); the PDF is exactly one sheet per page. */
    onAdd: (String, File, Int) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val locale = remember { Locale.getDefault() }
    var p by remember { mutableStateOf(CParams()) }
    var previewPage by remember { mutableStateOf(0) }
    var zoomOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    val result = remember(p, paper) { runCatching { buildPages(p, paper, margins, locale) } }
    val pages = result.getOrNull()
    val problem = result.exceptionOrNull()?.message
    val pageIdx = if (pages == null) 0 else previewPage.coerceIn(0, pages.size - 1)

    val previewPhotos = remember { CreatorPhotos(ctx, 1200) }
    val uris = photoUris(p)
    val preview by produceState<Bitmap?>(null, pages, pageIdx, uris) {
        value = if (pages == null) null else withContext(Dispatchers.Default) {
            runCatching { CreatorPdf.preview(pages[pageIdx], 720) { i -> uris.getOrNull(i)?.let { previewPhotos.get(it) } } }.getOrNull()
        }
    }

    val zoomBmp by produceState<Bitmap?>(null, zoomOpen, pages, pageIdx, uris) {
        value = if (!zoomOpen || pages == null) null else withContext(Dispatchers.Default) {
            runCatching { CreatorPdf.preview(pages[pageIdx], 2000) { i -> uris.getOrNull(i)?.let { previewPhotos.get(it) } } }.getOrNull()
        }
    }
    if (zoomOpen) (zoomBmp ?: preview)?.let { ZoomImageDialog(it) { zoomOpen = false } }

    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { list ->
        if (list.isNotEmpty()) p = p.copy(photos = list, selPhoto = 0, selCell = 0, photoCrops = emptyMap(), cellCrops = emptyMap())
    }
    val pickOne = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u -> if (u != null) p = p.copy(calPhoto = u, calCrop = Crop()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringRes(R.string.studio_title), fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            )
        },
    ) { inner ->
        Column(
            Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ChipChoice(
                label = stringRes(R.string.studio_title), options = CTab.values().toList(), selected = p.tab,
                optionLabel = { stringRes(when (it) { CTab.QR -> R.string.studio_tab_qr; CTab.BARCODE -> R.string.studio_tab_barcode; CTab.PHOTO -> R.string.studio_tab_photo; CTab.COLLAGE -> R.string.studio_tab_collage; CTab.CALENDAR -> R.string.studio_tab_calendar }) },
                onSelect = { p = p.copy(tab = it); previewPage = 0 },
            )

            when (p.tab) {
                CTab.QR -> SectionCard(stringRes(R.string.studio_tab_qr)) {
                    ChipChoice(
                        label = stringRes(R.string.studio_qr_type), options = QrKind.values().toList(), selected = p.qrKind,
                        optionLabel = { stringRes(when (it) { QrKind.TEXT -> R.string.studio_qt_text; QrKind.URL -> R.string.studio_qt_url; QrKind.WIFI -> R.string.studio_qt_wifi; QrKind.VCARD -> R.string.studio_qt_vcard; QrKind.EMAIL -> R.string.studio_qt_email; QrKind.PHONE -> R.string.studio_qt_phone }) },
                        onSelect = { p = p.copy(qrKind = it) },
                    )
                    when (p.qrKind) {
                        QrKind.TEXT -> Field(R.string.studio_f_text, p.text, singleLine = false) { p = p.copy(text = it) }
                        QrKind.URL -> Field(R.string.studio_f_url, p.text) { p = p.copy(text = it) }
                        QrKind.WIFI -> {
                            Field(R.string.studio_f_ssid, p.ssid) { p = p.copy(ssid = it) }
                            ChipChoice(
                                label = stringRes(R.string.studio_f_security), options = listOf("WPA", "WEP", "nopass"), selected = p.wifiSec,
                                optionLabel = { stringRes(when (it) { "WPA" -> R.string.studio_sec_wpa; "WEP" -> R.string.studio_sec_wep; else -> R.string.studio_sec_none }) },
                                onSelect = { p = p.copy(wifiSec = it) },
                            )
                            if (p.wifiSec != "nopass") Field(R.string.studio_f_password, p.wifiPass) { p = p.copy(wifiPass = it) }
                            SwitchRow(stringRes(R.string.studio_f_hidden), p.wifiHidden) { p = p.copy(wifiHidden = it) }
                        }
                        QrKind.VCARD -> {
                            Field(R.string.studio_f_name, p.name) { p = p.copy(name = it) }
                            Field(R.string.studio_f_phone, p.phone) { p = p.copy(phone = it) }
                            Field(R.string.studio_f_email, p.email) { p = p.copy(email = it) }
                            Field(R.string.studio_f_org, p.org) { p = p.copy(org = it) }
                            Field(R.string.studio_f_url, p.text) { p = p.copy(text = it) }
                        }
                        QrKind.EMAIL -> {
                            Field(R.string.studio_f_email, p.email) { p = p.copy(email = it) }
                            Field(R.string.studio_f_subject, p.subject) { p = p.copy(subject = it) }
                        }
                        QrKind.PHONE -> Field(R.string.studio_f_phone, p.phone) { p = p.copy(phone = it) }
                    }
                    if (problem != null && problem != "empty") Text(stringRes(R.string.studio_qr_toolong), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    LabeledSlider(stringRes(R.string.studio_label_size, p.labelMm), p.labelMm.toFloat(), 20f..120f) { p = p.copy(labelMm = it.toInt()) }
                    LabelSheetOptions(p) { p = it }
                    SwitchRow(stringRes(R.string.studio_caption), p.caption) { p = p.copy(caption = it) }
                }

                CTab.BARCODE -> SectionCard(stringRes(R.string.studio_tab_barcode)) {
                    ChipChoice(
                        label = stringRes(R.string.studio_bar_type), options = BarcodeType.values().toList(), selected = p.barType,
                        optionLabel = { when (it) { BarcodeType.CODE128 -> "Code 128"; BarcodeType.EAN13 -> "EAN-13"; BarcodeType.EAN8 -> "EAN-8" } },
                        onSelect = { p = p.copy(barType = it) },
                    )
                    Field(R.string.studio_f_text, p.barText) { p = p.copy(barText = it) }
                    Text(
                        stringRes(when (p.barType) { BarcodeType.CODE128 -> R.string.studio_bar_hint_128; BarcodeType.EAN13 -> R.string.studio_bar_hint_ean13; BarcodeType.EAN8 -> R.string.studio_bar_hint_ean8 }),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (problem == "barcode") Text(stringRes(R.string.studio_bar_invalid), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    LabeledSlider(stringRes(R.string.studio_label_w, p.labelW), p.labelW.toFloat(), 30f..150f) { p = p.copy(labelW = it.toInt()) }
                    LabeledSlider(stringRes(R.string.studio_label_h, p.labelH), p.labelH.toFloat(), 15f..80f) { p = p.copy(labelH = it.toInt()) }
                    LabelSheetOptions(p) { p = it }
                }

                CTab.PHOTO -> SectionCard(stringRes(R.string.studio_tab_photo)) {
                    PhotoPickRow(p.photos.size) { pickPhotos.launch("image/*") }
                    ChipChoice(
                        label = stringRes(R.string.studio_size), options = CreatorLayouts.PHOTO_SIZES.indices.toList(), selected = p.sizeIdx,
                        optionLabel = { val s = CreatorLayouts.PHOTO_SIZES[it]; "${s.wMm.toInt()}×${s.hMm.toInt()}" },
                        onSelect = { p = p.copy(sizeIdx = it) },
                    )
                    ChipChoice(
                        label = stringRes(R.string.studio_copies), options = COPIES, selected = p.copies,
                        optionLabel = { if (it == 0) stringRes(R.string.studio_count_fill) else it.toString() },
                        onSelect = { p = p.copy(copies = it) },
                    )
                    SwitchRow(stringRes(R.string.studio_rotate), p.rotate) { p = p.copy(rotate = it) }
                    LabeledSlider(stringRes(R.string.studio_gap, p.photoGap), p.photoGap.toFloat(), 0f..10f) { p = p.copy(photoGap = it.toInt()) }
                    SwitchRow(stringRes(R.string.studio_cut), p.cutLines) { p = p.copy(cutLines = it) }
                    if (p.photos.isEmpty()) Text(stringRes(R.string.studio_photo_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else {
                        if (p.photos.size > 1) ChipChoice(
                            label = stringRes(R.string.studio_crop_photo), options = p.photos.indices.toList(), selected = p.selPhoto,
                            optionLabel = { (it + 1).toString() }, onSelect = { p = p.copy(selPhoto = it) },
                        )
                        val c = p.photoCrops[p.selPhoto] ?: Crop()
                        CropSliders(c) { p = p.copy(photoCrops = p.photoCrops + (p.selPhoto to it)) }
                    }
                }

                CTab.COLLAGE -> SectionCard(stringRes(R.string.studio_tab_collage)) {
                    PhotoPickRow(p.photos.size) { pickPhotos.launch("image/*") }
                    val glyphs = listOf("2 ↕", "2 ↔", "3", "4", "1+5", "6", "9")
                    ChipChoice(
                        label = stringRes(R.string.studio_layout), options = CreatorLayouts.COLLAGES.indices.toList(), selected = p.layoutIdx,
                        optionLabel = { glyphs[it] }, onSelect = { p = p.copy(layoutIdx = it, selCell = 0, cellCrops = emptyMap()) },
                    )
                    LabeledSlider(stringRes(R.string.studio_gap, p.collageGap), p.collageGap.toFloat(), 0f..12f) { p = p.copy(collageGap = it.toInt()) }
                    SwitchRow(stringRes(R.string.studio_landscape), p.landscape) { p = p.copy(landscape = it) }
                    if (p.photos.isNotEmpty()) {
                        val cells = CreatorLayouts.COLLAGES[p.layoutIdx].cells.indices.toList()
                        ChipChoice(
                            label = stringRes(R.string.studio_cell), options = cells, selected = p.selCell.coerceIn(0, cells.size - 1),
                            optionLabel = { (it + 1).toString() }, onSelect = { p = p.copy(selCell = it) },
                        )
                        val c = p.cellCrops[p.selCell] ?: Crop()
                        CropSliders(c) { p = p.copy(cellCrops = p.cellCrops + (p.selCell to it)) }
                    }
                }

                CTab.CALENDAR -> SectionCard(stringRes(R.string.studio_tab_calendar)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { p = p.copy(ym = p.ym.minusMonths(if (p.wholeYear) 12 else 1)) }) { Text("‹") }
                        Text(if (p.wholeYear) p.ym.year.toString() else "${p.ym.month.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, locale)} ${p.ym.year}", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { p = p.copy(ym = p.ym.plusMonths(if (p.wholeYear) 12 else 1)) }) { Text("›") }
                    }
                    SwitchRow(stringRes(R.string.studio_whole_year), p.wholeYear) { p = p.copy(wholeYear = it) }
                    SwitchRow(stringRes(R.string.studio_monday_first), p.mondayFirst) { p = p.copy(mondayFirst = it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickOne.launch("image/*") }) { Text(stringRes(R.string.studio_header_photo)) }
                        if (p.calPhoto != null) TextButton(onClick = { p = p.copy(calPhoto = null) }) { Text(stringRes(R.string.studio_remove_photo)) }
                    }
                    if (p.calPhoto != null) CropSliders(p.calCrop) { p = p.copy(calCrop = it) }
                }
            }

            // preview
            SectionCard(stringRes(R.string.studio_preview)) {
                Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(8.dp), contentAlignment = Alignment.Center) {
                    val bmp = preview
                    if (bmp != null) Image(bmp.asImageBitmap(), stringRes(R.string.studio_zoom_open), Modifier.fillMaxWidth().clickable { zoomOpen = true }, contentScale = ContentScale.FillWidth)
                    else Text(if (pages == null) "—" else stringRes(R.string.studio_working), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (pages != null && pages.size > 1) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = pageIdx > 0, onClick = { previewPage = pageIdx - 1 }) { Text("‹") }
                    Text(stringRes(R.string.studio_page_of, pageIdx + 1, pages.size))
                    TextButton(enabled = pageIdx < pages.size - 1, onClick = { previewPage = pageIdx + 1 }) { Text("›") }
                }
                if (preview != null) Text(stringRes(R.string.studio_zoom_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringRes(R.string.studio_exact_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                failure?.let { Text(stringRes(R.string.studio_failed, it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Button(
                    enabled = pages != null && !busy, modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val list = pages ?: return@Button
                        val snapshot = p
                        busy = true; failure = null
                        scope.launch {
                            try {
                                val full = CreatorPhotos(ctx, 3000)
                                val file = withContext(Dispatchers.IO) {
                                    val dir = File(ctx.cacheDir, "imports").apply { mkdirs() }
                                    File(dir, UUID.randomUUID().toString() + ".pdf").also { f ->
                                        val u = photoUris(snapshot)
                                        CreatorPdf.writePdf(f, list) { i -> u.getOrNull(i)?.let { full.get(it) } }
                                    }
                                }
                                onAdd(ctx.getString(when (snapshot.tab) { CTab.QR -> R.string.studio_tab_qr; CTab.BARCODE -> R.string.studio_tab_barcode; CTab.PHOTO -> R.string.studio_tab_photo; CTab.COLLAGE -> R.string.studio_tab_collage; CTab.CALENDAR -> R.string.studio_tab_calendar }), file, list.size)
                            } catch (t: Throwable) {
                                failure = t.message ?: t.javaClass.simpleName
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text(if (busy) stringRes(R.string.studio_working) else stringRes(R.string.studio_add)) }
            }
        }
    }
}

@Composable
private fun Field(label: Int, value: String, singleLine: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = onChange, label = { Text(stringRes(label)) }, singleLine = singleLine, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun LabelSheetOptions(p: CParams, set: (CParams) -> Unit) {
    ChipChoice(
        label = stringRes(R.string.studio_count), options = COUNTS, selected = p.count,
        optionLabel = { if (it == 0) stringRes(R.string.studio_count_fill) else it.toString() },
        onSelect = { set(p.copy(count = it)) },
    )
    LabeledSlider(stringRes(R.string.studio_gap, p.gapMm), p.gapMm.toFloat(), 0f..12f) { set(p.copy(gapMm = it.toInt())) }
    SwitchRow(stringRes(R.string.studio_cut), p.frames) { set(p.copy(frames = it)) }
}

@Composable
private fun PhotoPickRow(count: Int, onPick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = onPick) { Text(stringRes(R.string.studio_photos_pick)) }
        if (count > 0) Text(stringRes(R.string.studio_photos_count, count), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CropSliders(c: Crop, onChange: (Crop) -> Unit) {
    LabeledSlider(stringRes(R.string.studio_zoom), c.zoom, 1f..3f) { onChange(c.copy(zoom = it)) }
    LabeledSlider(stringRes(R.string.studio_pan_x), c.panX, -1f..1f) { onChange(c.copy(panX = it)) }
    LabeledSlider(stringRes(R.string.studio_pan_y), c.panY, -1f..1f) { onChange(c.copy(panY = it)) }
}
