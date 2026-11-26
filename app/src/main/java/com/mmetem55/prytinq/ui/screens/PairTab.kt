package com.mmetem55.prytinq.ui.screens

import android.app.Activity
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.tech.Ndef
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.mmetem55.prytinq.R
import com.mmetem55.prytinq.ui.ConnectToolsViewModel
import com.mmetem55.prytinq.transport.wifi.PairParser
import com.mmetem55.prytinq.transport.wifi.PairPayload
import java.io.File

/** Pair by the printer's QR code (photo or picture) or an NFC tag: joins the printer's network or adds its address. */
@Composable
internal fun PairTab(vm: ConnectToolsViewModel, onAddPrinter: (String, (Boolean) -> Unit) -> Unit) {
    val ctx = LocalContext.current
    var payload by remember { mutableStateOf<PairPayload?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    var added by remember { mutableStateOf<Int?>(null) }
    val photo = remember { File(ctx.cacheDir, "pair").apply { mkdirs() }.let { File(it, "qr.jpg") } }

    fun handle(text: String?) {
        added = null
        val p = text?.let { PairParser.parse(it) }
        payload = p
        message = if (text == null) R.string.tools_pair_none else if (p == null) R.string.tools_pair_unknown else null
    }
    fun fromFile(f: File) { handle(PairParser.decodeQr(f)) }

    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) fromFile(photo) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val tmp = File(photo.parentFile, "picked.jpg")
            runCatching { ctx.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }; fromFile(tmp) }.onFailure { handle(null) }
        }
    }

    val nfc = remember { NfcAdapter.getDefaultAdapter(ctx) }
    DisposableEffect(nfc) {
        val activity = ctx as? Activity
        if (nfc != null && activity != null && nfc.isEnabled) {
            nfc.enableReaderMode(activity, { tag ->
                val text = runCatching { Ndef.get(tag)?.use { n -> n.connect(); n.ndefMessage?.let { PairParser.fromNdef(it) } } }.getOrNull()
                activity.runOnUiThread { handle(text) }
            }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS, null)
        }
        onDispose { if (activity != null && nfc != null && nfc.isEnabled) runCatching { nfc.disableReaderMode(activity) } }
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text(stringRes(R.string.tools_pair_intro), style = MaterialTheme.typography.bodyMedium) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { take.launch(FileProvider.getUriForFile(ctx, ctx.packageName + ".files", photo)) }, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.tools_pair_photo)) }
                OutlinedButton(onClick = { pick.launch("image/*") }, modifier = Modifier.fillMaxWidth()) { Text(stringRes(R.string.tools_pair_gallery)) }
                Text(
                    stringRes(when { nfc == null -> R.string.tools_pair_nfc_none; !nfc.isEnabled -> R.string.tools_pair_nfc_off; else -> R.string.tools_pair_nfc_ready }),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        message?.let { item { Text(stringRes(it), color = MaterialTheme.colorScheme.error) } }
        when (val p = payload) {
            is PairPayload.Wifi -> item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringRes(R.string.tools_pair_wifi, p.ssid), fontWeight = FontWeight.SemiBold)
                    Button(onClick = { vm.direct.joinAccessPoint(p.ssid, p.password.ifBlank { null }) }) { Text(stringRes(R.string.tools_ap_join)) }
                    Text(stringRes(R.string.tools_pair_wifi_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            is PairPayload.Address -> item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringRes(R.string.tools_pair_address, p.host), fontWeight = FontWeight.SemiBold)
                    Button(onClick = { onAddPrinter(p.host) { ok -> added = if (ok) R.string.tools_added else R.string.tools_not_found } }) { Text(stringRes(R.string.tools_add_printer)) }
                    added?.let { Text(stringRes(it)) }
                }
            }
            null -> {}
        }
    }
}
