package com.mmetem55.prytinq

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.mmetem55.prytinq.create.QrCode
import com.mmetem55.prytinq.create.QrEcc
import com.mmetem55.prytinq.transport.wifi.PairParser
import com.mmetem55.prytinq.transport.wifi.PairPayload
import org.junit.Assert.assertEquals
import org.junit.Test

/** Encodes with the app's QR encoder and reads back with the library used for pairing. */
class QrRoundTripTest {
    private fun decode(q: QrCode): String {
        val scale = 6; val quiet = 4
        val n = (q.size + 2 * quiet) * scale
        val px = IntArray(n * n) { i ->
            val x = (i % n) / scale - quiet; val y = (i / n) / scale - quiet
            if (q.isDark(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)
        return MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(n, n, px))), hints).text
    }

    @Test fun wifiCodeRoundTrips() {
        val text = "WIFI:T:WPA;S:DIRECT-AB-Printer;P:secret123;;"
        val back = decode(QrCode.encodeText(text, QrEcc.MEDIUM))
        assertEquals(text, back)
        val p = PairParser.parse(back) as PairPayload.Wifi
        assertEquals("DIRECT-AB-Printer", p.ssid); assertEquals("secret123", p.password)
    }

    @Test fun addressCodeRoundTrips() {
        val back = decode(QrCode.encodeText("http://192.168.0.42/", QrEcc.LOW))
        assertEquals("192.168.0.42", (PairParser.parse(back) as PairPayload.Address).host)
    }
}
