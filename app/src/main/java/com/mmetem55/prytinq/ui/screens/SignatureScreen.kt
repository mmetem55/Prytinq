package com.mmetem55.prytinq.ui.screens

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.print.DocumentImporter
import com.mmetem55.prytinq.print.ImportedDoc
import com.mmetem55.prytinq.print.SavedSignature
import com.mmetem55.prytinq.print.SignaturePlacement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Places saved signatures on the pages of the documents about to be printed: pick a page, tap a saved signature (or draw a new one), then drag it into
 * place and pinch or use the slider to resize.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SignatureScreen(
    docs: List<ImportedDoc>,
    initial: List<SignaturePlacement>,
    saved: List<SavedSignature>,
    loadSignature: (String) -> Bitmap?,
    onSaveSignature: (Bitmap, (String?) -> Unit) -> Unit,
    onDeleteSignature: (String) -> Unit,
    onApply: (List<SignaturePlacement>) -> Unit,
    onBack: () -> Unit,
) {
    val pages = remember(docs) { docs.flatMap { d -> (0 until d.pageCount).map { d to it } } }
    var pageIdx by rememberSaveable { mutableIntStateOf(0) }
    if (pages.isNotEmpty() && pageIdx !in pages.indices) pageIdx = pageIdx.coerceIn(0, pages.size - 1)
    val current = pages.getOrNull(pageIdx)

    val draft = remember { mutableStateListOf<SignaturePlacement>().apply { addAll(initial) } }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var padOpen by remember { mutableStateOf(false) }
    var pendingPlaceId by remember { mutableStateOf<String?>(null) }

    // The page under the signatures, drawn once per page at screen resolution.
    var pageBmp by remember { mutableStateOf<Bitmap?>(null) }
    var pageSizePt by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var pageLoading by remember { mutableStateOf(false) }
    var pageFailed by remember { mutableStateOf(false) }
    LaunchedEffect(pageIdx, pages) {
        val (doc, p) = pages.getOrNull(pageIdx) ?: return@LaunchedEffect
        pageLoading = true; pageFailed = false; pageBmp = null
        val r = withContext(Dispatchers.IO) {
            runCatching {
                DocumentImporter.open(doc).use { src ->
                    val (w, h) = src.sizePt(p)
                    val wpx = 900
                    val scale = wpx / w
                    val bmp = Bitmap.createBitmap(wpx, (h * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    src.render(p, bmp, Matrix().apply { setScale(scale, scale) })
                    bmp to (w to h)
                }
            }.getOrNull()
        }
        pageLoading = false
        if (r == null) { pageFailed = true } else { pageBmp = r.first; pageSizePt = r.second }
    }

    // Thumbnails / overlay bitmaps of the saved signatures.
    val sigBitmaps = remember { mutableStateMapOf<String, Bitmap>() }
    LaunchedEffect(saved) {
        withContext(Dispatchers.IO) {
            saved.forEach { s -> if (s.id !in sigBitmaps) loadSignature(s.id)?.let { sigBitmaps[s.id] = it } }
        }
    }

    fun place(s: SavedSignature) {
        val (doc, p) = current ?: return
        val w = 0.32f
        val (pw, ph) = pageSizePt ?: (1f to 1.4f)
        val hFrac = w * pw * s.aspect / ph
        val np = SignaturePlacement(
            id = UUID.randomUUID().toString(), docId = doc.id, page = p, signatureId = s.id,
            x = (1f - w) / 2f, y = (0.8f - hFrac).coerceIn(0f, (1f - hFrac).coerceAtLeast(0f)), w = w,
        )
        draft.add(np)
        selectedId = np.id
    }
    // A signature that was just drawn lands on the current page as soon as the saved list has it.
    LaunchedEffect(saved, pendingPlaceId) {
        val id = pendingPlaceId ?: return@LaunchedEffect
        saved.firstOrNull { it.id == id }?.let { place(it); pendingPlaceId = null }
    }

    val aspectOf = { sigId: String -> saved.firstOrNull { it.id == sigId }?.aspect ?: sigBitmaps[sigId]?.let { it.height.toFloat() / it.width } ?: 0.4f }
    val selected = draft.firstOrNull { it.id == selectedId }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringRes(R.string.doc_sig_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringRes(R.string.btn_back)) } },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Button(onClick = { onApply(draft.toList()) }, modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text(stringRes(R.string.doc_sig_done)) }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Page switcher
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = { pageIdx -= 1; selectedId = null }, enabled = pageIdx > 0) { Icon(Icons.Filled.ChevronLeft, stringRes(R.string.doc_sig_prev)) }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringRes(R.string.doc_sig_page, pageIdx + 1, pages.size.coerceAtLeast(1)), style = MaterialTheme.typography.labelLarge)
                    current?.first?.name?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                }
                IconButton(onClick = { pageIdx += 1; selectedId = null }, enabled = pageIdx < pages.size - 1) { Icon(Icons.Filled.ChevronRight, stringRes(R.string.doc_sig_next)) }
            }

            // The page with draggable signatures
            val bmp = pageBmp
            var boxSize by remember { mutableStateOf(IntSize.Zero) }
            val density = LocalDensity.current
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                    if (bmp != null) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height.toFloat())
                                .onSizeChanged { boxSize = it }
                                .background(Color.White)
                                .pointerInput(Unit) { detectTapGestures { selectedId = null } },
                        ) {
                            Image(bmp.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                            if (boxSize.width > 0 && boxSize.height > 0) {
                                val bw = boxSize.width.toFloat()
                                val bh = boxSize.height.toFloat()
                                draft.filter { it.docId == current?.first?.id && it.page == current?.second }.forEach { p ->
                                    val sb = sigBitmaps[p.signatureId] ?: return@forEach
                                    val aspect = sb.height.toFloat() / sb.width
                                    val wPx = p.w * bw
                                    val hPx = wPx * aspect
                                    Image(
                                        sb.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds,
                                        modifier = Modifier
                                            .offset { IntOffset((p.x * bw).roundToInt(), (p.y * bh).roundToInt()) }
                                            .size(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
                                            .border(if (p.id == selectedId) 2.dp else 0.dp, MaterialTheme.colorScheme.primary)
                                            .pointerInput(p.id) { detectTapGestures { selectedId = p.id } }
                                            .pointerInput(p.id, boxSize) {
                                                detectTransformGestures { _, pan, zoom, _ ->
                                                    val i = draft.indexOfFirst { it.id == p.id }
                                                    if (i < 0) return@detectTransformGestures
                                                    val cur = draft[i]
                                                    selectedId = cur.id
                                                    val nw = (cur.w * zoom).coerceIn(0.06f, 0.9f)
                                                    val curH = cur.w * bw * aspect / bh
                                                    val newH = nw * bw * aspect / bh
                                                    // Zoom around the centre of the signature, pan on top.
                                                    val nx = (cur.x + (cur.w - nw) / 2f + pan.x / bw).coerceIn(0f, (1f - nw).coerceAtLeast(0f))
                                                    val ny = (cur.y + (curH - newH) / 2f + pan.y / bh).coerceIn(0f, (1f - newH).coerceAtLeast(0f))
                                                    draft[i] = cur.copy(x = nx, y = ny, w = nw)
                                                }
                                            },
                                    )
                                }
                            }
                        }
                    }
                    if (pageLoading) CircularProgressIndicator(Modifier.size(32.dp))
                    if (pageFailed) Text(stringRes(R.string.doc_sig_page_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (bmp == null && !pageLoading && !pageFailed) Spacer(Modifier.height(160.dp))
                }
            }

            // Controls of the selected signature
            if (selected != null) {
                val aspect = aspectOf(selected.signatureId)
                SectionCard(stringRes(R.string.doc_sig_size)) {
                    Slider(
                        value = selected.w, valueRange = 0.06f..0.9f,
                        onValueChange = { v ->
                            val i = draft.indexOfFirst { it.id == selected.id }
                            if (i >= 0) {
                                val (pw, ph) = pageSizePt ?: (1f to 1.4f)
                                val hFrac = v * pw * aspect / ph
                                val c = draft[i]
                                draft[i] = c.copy(w = v, x = c.x.coerceIn(0f, (1f - v).coerceAtLeast(0f)), y = c.y.coerceIn(0f, (1f - hFrac).coerceAtLeast(0f)))
                            }
                        },
                    )
                    OutlinedButton(onClick = { draft.removeAll { it.id == selected.id }; selectedId = null }) {
                        Icon(Icons.Filled.Delete, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringRes(R.string.doc_sig_remove))
                    }
                }
            }

            // Saved signatures
            SectionCard(stringRes(R.string.doc_sig_saved_title)) {
                Text(stringRes(R.string.doc_sig_tap_to_place), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    saved.forEach { s ->
                        Box(
                            Modifier.size(width = 120.dp, height = 72.dp).clip(RoundedCornerShape(12.dp)).background(Color.White)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                                .clickable { place(s) },
                            contentAlignment = Alignment.Center,
                        ) {
                            sigBitmaps[s.id]?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit) }
                            Icon(
                                Icons.Filled.Close, stringRes(R.string.doc_sig_delete_saved),
                                Modifier.align(Alignment.TopEnd).padding(4.dp).size(18.dp).clickable {
                                    draft.removeAll { it.signatureId == s.id }
                                    sigBitmaps.remove(s.id)
                                    onDeleteSignature(s.id)
                                },
                                tint = Color.DarkGray,
                            )
                        }
                    }
                    OutlinedButton(onClick = { padOpen = true }, modifier = Modifier.height(72.dp)) {
                        Icon(Icons.Filled.Add, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringRes(R.string.doc_sig_new))
                    }
                }
            }
        }
    }

    if (padOpen) {
        SignaturePadDialog(
            onDismiss = { padOpen = false },
            onSave = { bmp ->
                onSaveSignature(bmp) { id ->
                    padOpen = false
                    if (id != null) pendingPlaceId = id
                }
            },
        )
    }
}

/** Free-hand drawing pad. Strokes are drawn with the same Android Path/Paint code on screen and into the saved bitmap. */
@Composable
private fun SignaturePadDialog(onDismiss: () -> Unit, onSave: (Bitmap) -> Unit) {
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var currentStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var blue by remember { mutableStateOf(false) }
    var thick by remember { mutableFloatStateOf(1f) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var showEmpty by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val ink = if (blue) 0xFF1A3A8A.toInt() else 0xFF000000.toInt()
    val strokePx = with(density) { (3.dp * thick).toPx() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringRes(R.string.doc_sig_pad_title), style = MaterialTheme.typography.titleMedium)
                Box(
                    Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(16.dp)).background(Color.White)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .onSizeChanged { size = it }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { currentStroke = listOf(it); showEmpty = false },
                                onDrag = { change, _ -> change.consume(); currentStroke = currentStroke + change.position },
                                onDragEnd = { if (currentStroke.isNotEmpty()) strokes.add(currentStroke); currentStroke = emptyList() },
                                onDragCancel = { if (currentStroke.isNotEmpty()) strokes.add(currentStroke); currentStroke = emptyList() },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (strokes.isEmpty() && currentStroke.isEmpty()) {
                        Text(stringRes(R.string.doc_sig_draw_here), color = Color(0xFFB0B0B0), style = MaterialTheme.typography.titleMedium)
                    }
                    Canvas(Modifier.fillMaxSize()) {
                        drawIntoCanvas { c ->
                            val paint = inkPaint(ink, strokePx)
                            strokes.forEach { drawStroke(c.nativeCanvas, it, paint) }
                            drawStroke(c.nativeCanvas, currentStroke, paint)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = !blue, onClick = { blue = false }, label = { Text(stringRes(R.string.doc_sig_ink_black)) })
                    FilterChip(selected = blue, onClick = { blue = true }, label = { Text(stringRes(R.string.doc_sig_ink_blue)) })
                }
                Text(stringRes(R.string.doc_sig_pen), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(value = thick, onValueChange = { thick = it }, valueRange = 0.5f..2.5f)
                if (showEmpty) Text(stringRes(R.string.doc_sig_empty), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.size - 1) }, enabled = strokes.isNotEmpty()) { Text(stringRes(R.string.doc_sig_undo)) }
                    TextButton(onClick = { strokes.clear(); currentStroke = emptyList() }, enabled = strokes.isNotEmpty()) { Text(stringRes(R.string.doc_sig_clear)) }
                    TextButton(onClick = onDismiss) { Text(stringRes(R.string.doc_sig_cancel)) }
                    Button(onClick = {
                        if (strokes.isEmpty() || size.width <= 0 || size.height <= 0) { showEmpty = true; return@Button }
                        val bmp = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                        val canvas = android.graphics.Canvas(bmp)
                        val paint = inkPaint(ink, strokePx)
                        strokes.forEach { drawStroke(canvas, it, paint) }
                        onSave(bmp)
                    }) { Text(stringRes(R.string.doc_sig_save)) }
                }
            }
        }
    }
}

private fun inkPaint(color: Int, width: Float) = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color
    style = android.graphics.Paint.Style.STROKE
    strokeWidth = width
    strokeCap = android.graphics.Paint.Cap.ROUND
    strokeJoin = android.graphics.Paint.Join.ROUND
}

private fun drawStroke(canvas: android.graphics.Canvas, pts: List<Offset>, paint: android.graphics.Paint) {
    if (pts.isEmpty()) return
    if (pts.size == 1) {
        val dot = android.graphics.Paint(paint).apply { style = android.graphics.Paint.Style.FILL }
        canvas.drawCircle(pts[0].x, pts[0].y, paint.strokeWidth / 2f, dot)
        return
    }
    val path = android.graphics.Path()
    path.moveTo(pts[0].x, pts[0].y)
    for (i in 1 until pts.size) {
        val a = pts[i - 1]
        val b = pts[i]
        path.quadTo(a.x, a.y, (a.x + b.x) / 2f, (a.y + b.y) / 2f)
    }
    path.lineTo(pts.last().x, pts.last().y)
    canvas.drawPath(path, paint)
}
