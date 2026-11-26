package com.mmetem55.prytinq.ui.screens

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mmetem55.prytinq.AppPrefs
import com.mmetem55.prytinq.LocaleHelper
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.ThemeMode

/** Settings with three tabs: appearance, printers, about. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenCatalog: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenReport: () -> Unit,
    onOpenPrintService: () -> Unit,
    onOpenNotifications: () -> Unit,
    onResetPrintSettings: () -> Unit,
    onLanguageChanged: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val titles = listOf(R.string.s_tab_appearance, R.string.s_tab_printing, R.string.s_tab_about)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringRes(R.string.s_title), fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringRes(R.string.s_back)) } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PrimaryTabRow(selectedTabIndex = tab) {
                titles.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(stringRes(t), maxLines = 1) }) }
            }
            when (tab) {
                0 -> AppearanceTab(onLanguageChanged)
                1 -> PrintingTab(onOpenCatalog, onOpenTools, onOpenPrintService, onOpenNotifications, onResetPrintSettings)
                else -> AboutTab(onOpenLicenses, onOpenLogs, onOpenReport)
            }
        }
    }
}

@Composable
private fun TabList(content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(), content = content,
    )
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun LinkRow(title: String, desc: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (desc != null) Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AppearanceTab(onLanguageChanged: () -> Unit) {
    val context = LocalContext.current
    val theme by AppPrefs.theme.collectAsState()
    val dynamic by AppPrefs.dynamicColor.collectAsState()
    var language by remember { mutableStateOf(LocaleHelper.saved(context)) }
    var pickLanguage by remember { mutableStateOf(false) }
    TabList {
        item {
            SectionCard(stringRes(R.string.s_theme)) {
                Column {
                    ChoiceRow(stringRes(R.string.s_theme_system), theme == ThemeMode.SYSTEM) { AppPrefs.setTheme(ThemeMode.SYSTEM) }
                    ChoiceRow(stringRes(R.string.s_theme_light), theme == ThemeMode.LIGHT) { AppPrefs.setTheme(ThemeMode.LIGHT) }
                    ChoiceRow(stringRes(R.string.s_theme_dark), theme == ThemeMode.DARK) { AppPrefs.setTheme(ThemeMode.DARK) }
                }
                SwitchRow(stringRes(R.string.s_dynamic), stringRes(R.string.s_dynamic_desc), dynamic && Build.VERSION.SDK_INT >= 31, enabled = Build.VERSION.SDK_INT >= 31) { AppPrefs.setDynamicColor(it) }
            }
        }
        item {
            SectionCard(stringRes(R.string.s_language)) {
                Text(stringRes(R.string.s_language_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinkRow(LocaleHelper.languages.firstOrNull { it.first.equals(language, true) }?.second ?: stringRes(R.string.s_language_system)) { pickLanguage = true }
            }
        }
        item { TextButton(onClick = { AppPrefs.resetAppearance() }) { Text(stringRes(R.string.s_appearance_reset)) } }
    }
    if (pickLanguage) {
        AlertDialog(
            onDismissRequest = { pickLanguage = false },
            title = { Text(stringRes(R.string.s_language)) },
            text = {
                LazyColumn {
                    item { ChoiceRow(stringRes(R.string.s_language_system), language.isBlank()) { language = ""; pickLanguage = false; LocaleHelper.set(context, ""); onLanguageChanged() } }
                    items(LocaleHelper.languages, key = { it.first }) { (tag, name) ->
                        ChoiceRow(name, tag.equals(language, true)) { language = tag; pickLanguage = false; LocaleHelper.set(context, tag); onLanguageChanged() }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickLanguage = false }) { Text(stringRes(R.string.s_cancel)) } },
        )
    }
}

@Composable
private fun PrintingTab(onCatalog: () -> Unit, onTools: () -> Unit, onService: () -> Unit, onNotifications: () -> Unit, onReset: () -> Unit) {
    val auto by AppPrefs.autoDiscovery.collectAsState()
    val inkAlerts by AppPrefs.inkAlerts.collectAsState()
    var confirmReset by remember { mutableStateOf(false) }
    var pickPaper by remember { mutableStateOf(false) }
    val defaultPaper by AppPrefs.defaultPaper.collectAsState()
    val keepAwake by AppPrefs.keepAwake.collectAsState()
    TabList {
        item {
            SectionCard(stringRes(R.string.s_printers)) {
                SwitchRow(stringRes(R.string.s_auto_discovery), stringRes(R.string.s_auto_discovery_desc), auto) { AppPrefs.setAutoDiscovery(it) }
                SwitchRow(stringRes(R.string.s_ink_alerts), stringRes(R.string.s_ink_alerts_desc), inkAlerts) { AppPrefs.setInkAlerts(it) }
                LinkRow(stringRes(R.string.s_supported), stringRes(R.string.s_supported_desc), onCatalog)
                LinkRow(stringRes(R.string.tools_tools_title), stringRes(R.string.s_tools_desc), onTools)
            }
        }
        item {
            SectionCard(stringRes(R.string.s_defaults)) {
                LinkRow(stringRes(R.string.s_default_paper), if (defaultPaper.isBlank()) stringRes(R.string.s_default_paper_last) else com.mmetem55.prytinq.print.Paper.fromId(defaultPaper).label) { pickPaper = true }
                SwitchRow(stringRes(R.string.s_keep_awake), stringRes(R.string.s_keep_awake_desc), keepAwake) { AppPrefs.setKeepAwake(it) }
            }
        }
        item {
            SectionCard(stringRes(R.string.s_system)) {
                LinkRow(stringRes(R.string.s_print_service), stringRes(R.string.s_print_service_desc), onService)
                LinkRow(stringRes(R.string.s_notifications), stringRes(R.string.s_notifications_desc), onNotifications)
            }
        }
        item {
            SectionCard(stringRes(R.string.s_saved)) {
                Text(stringRes(R.string.s_reset_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { confirmReset = true }) { Text(stringRes(R.string.s_reset)) }
            }
        }
    }
    if (pickPaper) AlertDialog(
        onDismissRequest = { pickPaper = false },
        title = { Text(stringRes(R.string.s_default_paper)) },
        text = {
            LazyColumn {
                item { ChoiceRow(stringRes(R.string.s_default_paper_last), defaultPaper.isBlank()) { AppPrefs.setDefaultPaper(""); pickPaper = false } }
                items(com.mmetem55.prytinq.print.Paper.all.filter { it.group == com.mmetem55.prytinq.print.PaperGroup.STANDARD }, key = { it.id }) { p ->
                    ChoiceRow(p.label, defaultPaper == p.id) { AppPrefs.setDefaultPaper(p.id); pickPaper = false }
                }
            }
        },
        confirmButton = { TextButton(onClick = { pickPaper = false }) { Text(stringRes(R.string.s_cancel)) } },
    )
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text(stringRes(R.string.s_reset)) },
        text = { Text(stringRes(R.string.s_reset_confirm)) },
        confirmButton = { TextButton(onClick = { confirmReset = false; onReset() }) { Text(stringRes(R.string.s_reset_do)) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringRes(R.string.s_cancel)) } },
    )
}

@Composable
private fun AboutTab(onLicenses: () -> Unit, onLogs: () -> Unit, onReport: () -> Unit) {
    val context = LocalContext.current
    var cacheBytes by remember { mutableStateOf(-1L) }
    LaunchedEffect(Unit) { cacheBytes = withContext(Dispatchers.IO) { dirSize(context.cacheDir) } }
    val scope = rememberCoroutineScope()
    TabList {
        item {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringRes(R.string.app_name), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(stringRes(R.string.s_version, LocalContext.current.let { c -> runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull().orEmpty() }), style = MaterialTheme.typography.bodyMedium)
                    Text(stringRes(R.string.s_developer, "mmetem55"), style = MaterialTheme.typography.bodyMedium)
                    Text(stringRes(R.string.s_copyright), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            SectionCard(stringRes(R.string.s_legal)) {
                LinkRow(stringRes(R.string.l_title), stringRes(R.string.s_licenses_desc), onLicenses)
                Text(stringRes(R.string.s_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            SectionCard(stringRes(R.string.s_storage)) {
                Text(
                    if (cacheBytes < 0) stringRes(R.string.s_storage_measuring) else stringRes(R.string.s_storage_used, android.text.format.Formatter.formatShortFileSize(context, cacheBytes)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(stringRes(R.string.s_storage_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { clearDir(context.cacheDir) }; cacheBytes = withContext(Dispatchers.IO) { dirSize(context.cacheDir) } } }) { Text(stringRes(R.string.s_storage_clear)) }
                    TextButton(onClick = {
                        runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + context.packageName))) }
                    }) { Text(stringRes(R.string.s_app_info)) }
                }
            }
        }
        item {
            SectionCard(stringRes(R.string.s_support)) {
                LinkRow(stringRes(R.string.logs_title), stringRes(R.string.s_logs_desc), onLogs)
                LinkRow(stringRes(R.string.report_report_title), stringRes(R.string.s_report_desc), onReport)
            }
        }
    }
}

private fun dirSize(d: java.io.File): Long = d.walkTopDown().filter { it.isFile }.sumOf { it.length() }

private fun clearDir(d: java.io.File) { d.listFiles()?.forEach { runCatching { it.deleteRecursively() } } }
