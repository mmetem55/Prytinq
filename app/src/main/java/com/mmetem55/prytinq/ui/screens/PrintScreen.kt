package com.mmetem55.prytinq.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import com.mmetem55.prytinq.print.PaperGroup
import com.mmetem55.prytinq.printer.Labels
import com.mmetem55.prytinq.printer.PrinterProfile
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.print.ColorMode
import com.mmetem55.prytinq.print.Orientation
import com.mmetem55.prytinq.print.Paper
import com.mmetem55.prytinq.print.PageSelection
import com.mmetem55.prytinq.print.PrintSettings
import com.mmetem55.prytinq.print.Scaling
import com.mmetem55.prytinq.print.DuplexMode
import com.mmetem55.prytinq.print.ImportedDoc
import com.mmetem55.prytinq.ui.ActiveJob
import com.mmetem55.prytinq.ui.PreviewState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PrintScreen(
    docs: List<ImportedDoc>,
    settings: PrintSettings,
    profile: PrinterProfile,
    totalPages: Int,
    preview: PreviewState,
    activeJob: ActiveJob?,
    importing: Boolean,
    connected: Boolean,
    onBack: () -> Unit,
    onAddFiles: () -> Unit,
    onRemoveDoc: (String) -> Unit,
    onSettings: ((PrintSettings) -> PrintSettings) -> Unit,
    onSelectSheet: (Int) -> Unit,
    onPrint: () -> Unit,
    onCancel: () -> Unit,
    ink: com.mmetem55.prytinq.print.ink.InkAssessment? = null,
    /** Signatures placed on the documents; the button opens the signature screen. Null hides the card. */
    signatureCount: Int = 0,
    onOpenSignature: (() -> Unit)? = null,
    /** Shown while no printer is connected: leads to the printer list and back here with the files kept. */
    onChoosePrinter: (() -> Unit)? = null,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringRes(R.string.title_print)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringRes(R.string.btn_back)) } },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (activeJob != null) ActiveJobCard(activeJob, onCancel)
                    run {
                        Button(onClick = onPrint, enabled = docs.isNotEmpty() && preview.sheetCount > 0 && !importing, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Filled.Print, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            val copies = if (settings.copies > 1) " × ${settings.copies}" else ""
                            Text(stringRes(R.string.btn_print) + copies)
                        }
                        if (!connected) Text(stringRes(R.string.status_not_connected), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!connected && onChoosePrinter != null) OutlinedButton(onClick = onChoosePrinter, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.doc_pick_printer)) }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PreviewCard(preview, onSelectSheet)
            if (ink != null) InkEstimateCard(ink)

            SectionCard(stringRes(R.string.section_files)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    docs.forEach { d ->
                        InputChip(
                            selected = false, onClick = {},
                            label = { Text(d.name, maxLines = 1) },
                            trailingIcon = { Icon(Icons.Filled.Close, stringRes(R.string.btn_cancel), Modifier.size(18.dp).clickableNoRipple { onRemoveDoc(d.id) }) },
                        )
                    }
                }
                if (importing) ProgressLine(stringRes(R.string.importing), null)
                OutlinedButton(onClick = onAddFiles) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringRes(R.string.btn_add_files))
                }
            }

            if (onOpenSignature != null) {
                SectionCard(stringRes(R.string.doc_section_signature)) {
                    Text(stringRes(R.string.doc_signature_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = onOpenSignature, enabled = docs.isNotEmpty() && !importing) {
                        Text(if (signatureCount > 0) stringRes(R.string.doc_btn_edit_signature, signatureCount) else stringRes(R.string.doc_btn_add_signature))
                    }
                }
            }

            SectionCard(stringRes(R.string.section_layout)) {
                PaperPicker(settings.paper, profile) { p -> onSettings { it.copy(paper = p) } }
                DropdownChoice(stringRes(R.string.set_orientation), Orientation.entries, settings.orientation,
                    { stringRes(when (it) { Orientation.AUTO -> R.string.orient_auto; Orientation.PORTRAIT -> R.string.orient_portrait; Orientation.LANDSCAPE -> R.string.orient_landscape }) },
                    hint = stringRes(R.string.orient_hint),
                ) { o -> onSettings { it.copy(orientation = o) } }
                DropdownChoice(stringRes(R.string.set_scaling), Scaling.entries, settings.scaling,
                    { stringRes(when (it) { Scaling.FIT -> R.string.scale_fit; Scaling.FILL -> R.string.scale_fill; Scaling.ACTUAL -> R.string.scale_actual }) },
                ) { s -> onSettings { it.copy(scaling = s) } }
                DropdownChoice(stringRes(R.string.set_nup), (1..10).toList(), settings.pagesPerSheet, { it.toString() }) { n -> onSettings { it.copy(pagesPerSheet = n) } }
                DropdownChoice(stringRes(R.string.set_margin), listOf(0f, 9f, 18f, 36f, 54f), settings.extraMarginPt,
                    { if (it == 0f) stringRes(R.string.margin_none) else stringRes(R.string.margin_mm, (it / 72f * 25.4f).roundToInt()) },
                    hint = stringRes(R.string.set_margin_hint),
                ) { m -> onSettings { it.copy(extraMarginPt = m) } }
                // Only models whose driver offers them (Epson ESC/P-R, Gutenprint) show these; a combination the model's own rules forbid (paper type / size) greys the
                // control out and says why.
                if (profile.hasDuplex) {
                    val duplexOk = profile.canDuplex(settings.paper, settings.mediaId, settings.qualityId)
                    DropdownChoice(stringRes(R.string.printopt_set_duplex), DuplexMode.entries, settings.duplex,
                        { stringRes(when (it) { DuplexMode.NONE -> R.string.printopt_duplex_none; DuplexMode.LONG_EDGE -> R.string.printopt_duplex_long; DuplexMode.SHORT_EDGE -> R.string.printopt_duplex_short }) },
                        enabled = { it == DuplexMode.NONE || duplexOk },
                        hint = stringRes(if (duplexOk) R.string.printopt_duplex_hint else R.string.printopt_duplex_unavailable),
                    ) { d -> onSettings { it.copy(duplex = d, borderless = if (d != DuplexMode.NONE) false else it.borderless) } }
                }
                if (profile.hasBorderless) {
                    val borderlessOk = settings.duplex == DuplexMode.NONE && profile.canBorderless(settings.paper, settings.mediaId, settings.qualityId)
                    SwitchRow(stringRes(R.string.printopt_set_borderless),
                        stringRes(if (borderlessOk || settings.borderless) R.string.printopt_borderless_hint else R.string.printopt_borderless_unavailable),
                        settings.borderless, enabled = borderlessOk || settings.borderless) { r -> onSettings { it.copy(borderless = r) } }
                }
            }

            SectionCard(stringRes(R.string.section_color)) {
                DropdownChoice(stringRes(R.string.set_color), profile.colorModes, settings.color,
                    { stringRes(when (it) { ColorMode.COLOR -> R.string.color_color; ColorMode.GRAY -> R.string.color_gray; ColorMode.BLACK_ONLY -> R.string.color_black }) },
                ) { c -> onSettings { it.copy(color = c) } }
                val ctx = LocalContext.current
                DropdownChoice(stringRes(R.string.set_quality), profile.modes, profile.mode(settings.qualityId),
                    { Labels.quality(ctx, it) },
                ) { q -> onSettings { it.copy(qualityId = q.id) } }
                DropdownChoice(stringRes(R.string.set_media), profile.media, profile.media(settings.mediaId),
                    { Labels.media(ctx, it) },
                ) { m -> onSettings { it.copy(mediaId = m.id) } }
            }

            SectionCard(stringRes(R.string.section_tone)) {
                Text(stringRes(R.string.set_brightness, settings.brightness), style = MaterialTheme.typography.bodyLarge)
                Slider(value = settings.brightness.toFloat(), onValueChange = { v -> onSettings { it.copy(brightness = v.toInt()) } }, valueRange = -50f..50f)
                Text(stringRes(R.string.set_contrast, settings.contrast), style = MaterialTheme.typography.bodyLarge)
                Slider(value = settings.contrast.toFloat(), onValueChange = { v -> onSettings { it.copy(contrast = v.toInt()) } }, valueRange = -50f..50f)
                OutlinedButton(onClick = { onSettings { it.copy(brightness = 0, contrast = 0) } }) { Text(stringRes(R.string.tone_reset)) }
            }

            SectionCard(stringRes(R.string.section_pages)) {
                CopiesPicker(settings.copies) { n -> onSettings { it.copy(copies = n) } }
                if (totalPages > 1) PageRangePicker(settings, totalPages, onSettings)
            }

            SectionCard(stringRes(R.string.section_order)) {
                SwitchRow(stringRes(R.string.set_reverse), stringRes(R.string.set_reverse_hint), settings.reverse) { r -> onSettings { it.copy(reverse = r) } }
                SwitchRow(stringRes(R.string.set_mirror), stringRes(R.string.set_mirror_hint), settings.mirror) { r -> onSettings { it.copy(mirror = r) } }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Copies: type any number from 1 to 100, or step with the buttons. */
@Composable
private fun CopiesPicker(copies: Int, onChange: (Int) -> Unit) {
    var text by remember(copies) { mutableStateOf(copies.toString()) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringRes(R.string.set_copies), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalIconButton(onClick = { onChange((copies - 1).coerceAtLeast(1)) }, enabled = copies > 1) { Icon(Icons.Filled.Remove, null) }
            OutlinedTextField(
                value = text,
                onValueChange = { v ->
                    val digits = v.filter { it.isDigit() }.take(3)
                    text = digits
                    digits.toIntOrNull()?.let { n -> val c = n.coerceIn(1, 100); if (c != copies) onChange(c) else text = c.toString() }
                },
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                textStyle = MaterialTheme.typography.titleMedium.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                modifier = Modifier.width(96.dp),
            )
            FilledTonalIconButton(onClick = { onChange((copies + 1).coerceAtMost(100)) }, enabled = copies < 100) { Icon(Icons.Filled.Add, null) }
            Text("1–100", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private enum class RangeChoice { ALL, ODD, EVEN, CUSTOM }

/** Which pages to print, scaled to the real page count of the selected documents (or number of images). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageRangePicker(settings: PrintSettings, total: Int, onSettings: ((PrintSettings) -> PrintSettings) -> Unit) {
    val customActive = settings.pageRange.isNotBlank()
    val choice = when {
        customActive -> RangeChoice.CUSTOM
        settings.pageSelection == PageSelection.ODD -> RangeChoice.ODD
        settings.pageSelection == PageSelection.EVEN -> RangeChoice.EVEN
        else -> RangeChoice.ALL
    }
    var customPicked by remember(total) { mutableStateOf(customActive) }
    val shown = if (customPicked && choice == RangeChoice.ALL) RangeChoice.CUSTOM else choice
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DropdownChoice(stringRes(R.string.set_range), RangeChoice.entries, shown,
            { stringRes(when (it) { RangeChoice.ALL -> R.string.range_all; RangeChoice.ODD -> R.string.range_odd; RangeChoice.EVEN -> R.string.range_even; RangeChoice.CUSTOM -> R.string.range_custom }) },
        ) { c ->
            customPicked = c == RangeChoice.CUSTOM
            onSettings {
                when (c) {
                    RangeChoice.ALL -> it.copy(pageRange = "", pageSelection = PageSelection.ALL)
                    RangeChoice.ODD -> it.copy(pageRange = "", pageSelection = PageSelection.ODD)
                    RangeChoice.EVEN -> it.copy(pageRange = "", pageSelection = PageSelection.EVEN)
                    RangeChoice.CUSTOM -> it.copy(pageRange = it.pageRange.ifBlank { "1-$total" }, pageSelection = PageSelection.ALL)
                }
            }
        }
        if (shown == RangeChoice.CUSTOM) {
            val parsed = com.mmetem55.prytinq.print.render.SheetPlanner.parseRange(settings.pageRange, total)
            val from = (parsed.minOrNull() ?: 0) + 1
            val to = (parsed.maxOrNull() ?: (total - 1)) + 1
            Text(stringRes(R.string.range_info, from, to, total), style = MaterialTheme.typography.bodyMedium)
            RangeSlider(
                value = from.toFloat()..to.toFloat(),
                onValueChange = { r ->
                    val a = r.start.roundToInt().coerceIn(1, total); val b = r.endInclusive.roundToInt().coerceIn(a, total)
                    onSettings { it.copy(pageRange = if (a == b) "$a" else "$a-$b") }
                },
                valueRange = 1f..total.toFloat(),
                steps = (total - 2).coerceAtLeast(0),
            )
            OutlinedTextField(
                value = settings.pageRange,
                onValueChange = { v -> onSettings { it.copy(pageRange = v.filter { c -> c.isDigit() || c in ",-; " }) } },
                placeholder = { Text(stringRes(R.string.range_text_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Shows the chosen sheet size; tapping opens a round-option list of every standard size (unsupported ones greyed). */
@Composable
private fun PaperPicker(selected: Paper, profile: PrinterProfile, onPick: (Paper) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringRes(R.string.set_paper), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(selected.label, modifier = Modifier.weight(1f))
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringRes(R.string.set_paper)) },
            text = {
                LazyColumn {
                    PaperGroup.entries.forEach { g ->
                        val items = Paper.all.filter { it.group == g }
                        if (items.isNotEmpty()) {
                            item(key = "h$g") {
                                Text(
                                    stringRes(when (g) { PaperGroup.STANDARD -> R.string.paper_group_standard; PaperGroup.PHOTO -> R.string.paper_group_photo; PaperGroup.ENVELOPE -> R.string.paper_group_envelope; PaperGroup.OTHER -> R.string.paper_group_other }),
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                                )
                            }
                            items(items, key = { it.id }) { p ->
                                val ok = profile.supports(p)
                                Row(
                                    Modifier.fillMaxWidth()
                                        .selectable(selected = p.id == selected.id, enabled = ok, role = Role.RadioButton, onClick = { onPick(p); open = false })
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = p.id == selected.id, onClick = null, enabled = ok)
                                    Spacer(Modifier.width(8.dp))
                                    Column {
                                        Text(p.label, style = MaterialTheme.typography.bodyLarge,
                                            color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                                        if (!ok) Text(stringRes(R.string.paper_unsupported), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringRes(R.string.btn_close)) } },
        )
    }
}

@Composable
private fun PreviewCard(preview: PreviewState, onSelectSheet: (Int) -> Unit) {
    var zoom by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 420.dp), contentAlignment = Alignment.Center) {
                val bmp = preview.bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(), contentDescription = null,
                        modifier = Modifier.aspectRatio(bmp.width.toFloat() / bmp.height.toFloat()).heightIn(max = 420.dp).clickable { zoom = true },
                    )
                }
                if (preview.loading) CircularProgressIndicator(Modifier.size(32.dp))
                if (preview.error != null && bmp == null) Text(preview.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (preview.sheetCount > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onSelectSheet(preview.sheetIndex - 1) }, enabled = preview.sheetIndex > 0) { Icon(Icons.Filled.ChevronLeft, null) }
                    Text(stringRes(R.string.sheet_of, preview.sheetIndex + 1, preview.sheetCount), style = MaterialTheme.typography.labelLarge)
                    IconButton(onClick = { onSelectSheet(preview.sheetIndex + 1) }, enabled = preview.sheetIndex < preview.sheetCount - 1) { Icon(Icons.Filled.ChevronRight, null) }
                }
            }
            Text(stringRes(R.string.preview_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val big = preview.bitmap
    if (zoom && big != null) ZoomImageDialog(big) { zoom = false }
}

private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.then(Modifier.clickable(interactionSource = null, indication = null, onClick = onClick))
