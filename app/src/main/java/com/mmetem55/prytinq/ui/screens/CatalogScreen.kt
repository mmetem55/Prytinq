package com.mmetem55.prytinq.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.catalog.SupportedPrinters
import com.mmetem55.prytinq.catalog.CatalogDriver
import com.mmetem55.prytinq.catalog.CatalogModel
import com.mmetem55.prytinq.printer.Brand
import com.mmetem55.prytinq.printer.Transport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Supported printers: every model the built-in drivers know, by brand, with the connections each supports. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(onBack: () -> Unit) {
    val models by produceState<List<CatalogModel>?>(null) { value = withContext(Dispatchers.Default) { SupportedPrinters.all } }
    var query by remember { mutableStateOf("") }
    var driver by remember { mutableStateOf<CatalogDriver?>(null) }
    var brand by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<CatalogModel?>(null) }

    val visible = remember(models, query, driver) {
        val q = query.trim().lowercase()
        models.orEmpty().filter { (driver == null || it.driver == driver) && (q.isEmpty() || it.name.lowercase().contains(q) || it.brand.lowercase().contains(q)) }
    }
    val searching = query.isNotBlank()

    androidx.activity.compose.BackHandler(enabled = brand != null) { brand = null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(brand ?: stringRes(R.string.cat_title), fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = { if (brand != null) brand = null else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true, placeholder = { Text(stringRes(R.string.cat_search)) },
                leadingIcon = { Icon(Icons.Filled.Search, null) }, shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = driver == null, onClick = { driver = null }, label = { Text(stringRes(R.string.cat_all) + " (${models?.size ?: 0})") })
                CatalogDriver.entries.forEach { d ->
                    FilterChip(selected = driver == d, onClick = { driver = if (driver == d) null else d },
                        label = { Text(d.label + " (${models.orEmpty().count { it.driver == d }})") })
                }
            }
            when {
                models == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                brand == null && !searching -> BrandList(visible) { brand = it }
                else -> ModelList(if (searching) visible else visible.filter { it.brand == brand }) { selected = it }
            }
        }
    }

    selected?.let { m ->
        ModalBottomSheet(onDismissRequest = { selected = null }) { ModelSheet(m) }
    }
}

@Composable
private fun BrandList(models: List<CatalogModel>, onPick: (String) -> Unit) {
    val groups = remember(models) { models.groupBy { it.brand }.toList().sortedBy { it.first.lowercase() } }
    LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
        items(groups, key = { it.first }) { (name, list) ->
            Card(
                Modifier.fillMaxWidth().clickable { onPick(name) }, shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrandBadge(name)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("${list.size} " + stringRes(R.string.cat_models), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { list.map { it.driver }.distinct().forEach { DriverTag(it) } }
                }
            }
        }
    }
}

@Composable
private fun BrandBadge(name: String) {
    val brand = Brand.fromText(name)
    val res = BrandLogos.resFor(name)
    when {
        // Logos are wide wordmarks: a white rounded tile keeps dark ones readable in dark theme too.
        brand != Brand.OTHER || res != null -> Box(
            Modifier.size(width = 72.dp, height = 46.dp).background(androidx.compose.ui.graphics.Color.White, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(7.dp),
            contentAlignment = Alignment.Center,
        ) {
            val id = when (brand) { Brand.HP -> R.drawable.hp_logo; Brand.EPSON -> R.drawable.epson_logo; Brand.CANON -> R.drawable.canon_logo; else -> res!! }
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(id), name, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
        }
        else -> Box(Modifier.size(width = 72.dp, height = 46.dp).background(MaterialTheme.colorScheme.surface, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Text(name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun DriverTag(d: CatalogDriver) {
    val c = when (d) { CatalogDriver.HPCUPS -> MaterialTheme.colorScheme.primary; CatalogDriver.HPPS -> MaterialTheme.colorScheme.outline; CatalogDriver.ESCPR -> MaterialTheme.colorScheme.tertiary; CatalogDriver.GUTENPRINT -> MaterialTheme.colorScheme.secondary }
    Text(d.label, style = MaterialTheme.typography.labelSmall, color = c, modifier = Modifier.background(c.copy(alpha = 0.12f), MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 3.dp))
}

@Composable
private fun TransportIcons(m: CatalogModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        @Composable fun one(on: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector) {
            if (on) Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
        one(m.usb, Icons.Filled.Usb); one(m.wifi, Icons.Filled.Wifi); one(m.bt, Icons.Filled.Bluetooth)
    }
}

@Composable
private fun ModelList(models: List<CatalogModel>, onPick: (CatalogModel) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        items(models, key = { it.key }) { m ->
            Card(
                Modifier.fillMaxWidth().clickable { onPick(m) }, shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DriverTag(m.driver)
                            if (m.unavailable) Text(stringRes(R.string.cat_unavailable), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    TransportIcons(m)
                }
            }
        }
    }
}

@Composable
private fun ModelSheet(m: CatalogModel) {
    val options = m.transports()
    Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandBadge(m.brand)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(m.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Text(m.brand, color = MaterialTheme.colorScheme.onSurfaceVariant); DriverTag(m.driver) }
            }
        }
        Text(m.infoText(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringRes(R.string.cat_connections), style = MaterialTheme.typography.labelLarge)
        if (options.isEmpty()) Text(stringRes(R.string.cat_no_connection_info), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { t ->
                val (icon, label) = when (t) { Transport.USB -> Icons.Filled.Usb to "USB"; Transport.WIFI -> Icons.Filled.Wifi to "Wi-Fi"; else -> Icons.Filled.Bluetooth to "Bluetooth" }
                AssistChip(onClick = {}, label = { Text(label) }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) })
            }
        }
        if (m.radioUnknown && options.isNotEmpty()) Text(stringRes(R.string.cat_radio_unknown), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (m.unavailable) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
            Text(stringRes(R.string.cat_unavailable_long), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun CatalogModel.infoText(): String {
    val parts = ArrayList<String>()
    parts += stringRes(R.string.cat_info_sizes, sizes)
    parts += stringRes(R.string.cat_info_media, media)
    if (maxDpi > 0) parts += stringRes(R.string.cat_info_dpi, maxDpi)
    parts += stringRes(if (color) R.string.cat_info_color else R.string.cat_info_mono)
    if (extra.isNotBlank()) parts += extra
    return parts.joinToString(" · ")
}
