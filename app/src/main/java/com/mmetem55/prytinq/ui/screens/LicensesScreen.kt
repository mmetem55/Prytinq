package com.mmetem55.prytinq.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmetem55.prytinq.R

/** One bundled component: [files] are the license texts under assets/licenses/. */
private class Component(val name: String, val license: String, val copyright: String, val url: String, val files: List<String>)

private val components = listOf(
    Component("Prytinq", "GPL-2.0-or-later", "© 2026 mmetem55", "", listOf("GPL-2.0.txt")),
    Component("HPLIP (hpcups print driver, HP scan protocols)", "BSD-3-Clause (HP) / GPL-2.0-or-later", "© HP Development Company, L.P. and contributors", "https://developers.hp.com/hp-linux-imaging-and-printing", listOf("HP-BSD-3-Clause.txt", "GPL-2.0.txt")),
    Component("Gutenprint 5.3.5", "GPL-2.0-or-later", "© Robert Krawitz, Michael Sweet and the Gutenprint project", "https://gimp-print.sourceforge.io", listOf("GPL-2.0.txt")),
    Component("Epson ESC/P-R driver (epson-inkjet-printer-escpr)", "GPL-2.0-or-later", "© Seiko Epson Corporation", "https://support.epson.net/linux/Printer/LSB_distribution_pages/en/escpr.php", listOf("GPL-2.0.txt")),
    Component("libjpeg-turbo 2.1.5.1", "IJG, BSD-3-Clause, zlib", "© Thomas G. Lane, Guido Vollbeding, D. R. Commander and others", "https://libjpeg-turbo.org", listOf("libjpeg-turbo.txt")),
    Component("SANE backends (scanner protocol knowledge)", "GPL-2.0-or-later", "© the SANE project and backend authors", "https://www.sane-project.org", listOf("GPL-2.0.txt")),
    Component("Jetpack Compose, AndroidX, Material icons", "Apache-2.0", "© The Android Open Source Project", "https://developer.android.com/jetpack", listOf("Apache-2.0.txt")),
    Component("Tesseract OCR, Tesseract4Android, Leptonica, tessdata_fast language data", "Apache-2.0 (Leptonica: BSD-2-Clause)", "© Google, the Tesseract authors, Leptonica authors and Adaptech s.r.o.", "https://github.com/tesseract-ocr/tesseract", listOf("Apache-2.0.txt")),
    Component("ZXing core (QR code reading)", "Apache-2.0", "© ZXing authors", "https://github.com/zxing/zxing", listOf("Apache-2.0.txt")),
    Component("Kotlin, kotlinx.coroutines", "Apache-2.0", "© JetBrains s.r.o. and contributors", "https://kotlinlang.org", listOf("Apache-2.0.txt")),
)

/** Open-source licenses: the components the app is built from and the full license texts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    var shown by remember { mutableStateOf<Component?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringRes(R.string.l_title), fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringRes(R.string.s_back)) } },
            )
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            item { Text(stringRes(R.string.l_intro), style = MaterialTheme.typography.bodyMedium) }
            items(components, key = { it.name }) { c ->
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(c.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(c.license, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        Text(c.copyright, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (c.url.isNotBlank()) Text(c.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { shown = c }) { Text(stringRes(R.string.l_read)) }
                    }
                }
            }
            item { Text(stringRes(R.string.l_trademarks), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { Text(stringRes(R.string.l_source), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { Text(stringRes(R.string.l_warranty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    shown?.let { c ->
        val context = LocalContext.current
        val text = remember(c) {
            c.files.joinToString("\n\n————————————————\n\n") { f ->
                runCatching { context.assets.open("licenses/$f").bufferedReader().use { it.readText() } }.getOrDefault("")
            }
        }
        AlertDialog(
            onDismissRequest = { shown = null },
            title = { Text(c.name) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp) } },
            confirmButton = { TextButton(onClick = { shown = null }) { Text(stringRes(R.string.report_report_close)) } },
        )
    }
}
