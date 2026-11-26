package com.mmetem55.prytinq

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mmetem55.prytinq.ui.screens.InfoRow
import com.mmetem55.prytinq.ui.theme.PrytinqTheme

/** Debug-only: shows the device info rows with the values an HP Deskjet 1050A reports. */
class InfoPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PrytinqTheme {
                Card(Modifier.padding(16.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        InfoRow("USB ID", "03F0:C511")
                        InfoRow("Serial", "CN1AB2C3D4E5")
                        InfoRow("Printer ID", "MFG:HP;MDL:Deskjet 1050 J410 series;CLS:PRINTER;CMD:LDL,MLC,PML,DYN;DES:Deskjet 1050 J410 series;".trimEnd(';').split(';').joinToString("\n"))
                        InfoRow("Address", "192.168.1.20:9100")
                    }
                }
            }
        }
    }
}
