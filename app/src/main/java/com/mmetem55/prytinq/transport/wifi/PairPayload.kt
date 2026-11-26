package com.mmetem55.prytinq.transport.wifi

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.io.File

/** What a printer's QR code or NFC tag tells us. */
sealed interface PairPayload {
    /** A Wi-Fi network to join (the printer's own network). */
    data class Wifi(val ssid: String, val password: String, val security: String, val hidden: Boolean) : PairPayload

    /** The printer's network address. */
    data class Address(val host: String) : PairPayload
}

object PairParser {
    /** Reads "WIFI:T:WPA;S:name;P:pass;H:true;;", a web / ipp / socket address, or a bare IP address or host name. */
    fun parse(text: String): PairPayload? {
        val t = text.trim()
        if (t.startsWith("WIFI:", ignoreCase = true)) return wifi(t.substring(5))
        Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://([^/:?#\\s]+)").find(t)?.let { return Address(it.groupValues[1]) }
        if (Regex("^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:\\d{1,5})?$").matches(t) && (t.any { it == '.' } || t.any { it.isLetter() })) return Address(t.substringBefore(':'))
        return null
    }

    private fun Address(host: String) = PairPayload.Address(host)

    private fun wifi(body: String): PairPayload.Wifi? {
        val f = HashMap<String, String>()
        val sb = StringBuilder(); var key: String? = null; var i = 0
        fun flush() { key?.let { f[it] = sb.toString() }; key = null; sb.setLength(0) }
        while (i < body.length) {
            val c = body[i]
            when {
                c == '\\' && i + 1 < body.length -> { sb.append(body[i + 1]); i++ }
                c == ':' && key == null -> { key = sb.toString().uppercase(); sb.setLength(0) }
                c == ';' -> flush()
                else -> sb.append(c)
            }
            i++
        }
        flush()
        val ssid = f["S"]?.takeIf { it.isNotBlank() } ?: return null
        return PairPayload.Wifi(ssid, f["P"].orEmpty(), f["T"].orEmpty(), f["H"].equals("true", true))
    }

    /** The text in the first usable NDEF record (URI, text or MIME text), or null. */
    fun fromNdef(msg: NdefMessage): String? {
        for (r in msg.records) {
            if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals(NdefRecord.RTD_URI)) r.toUri()?.toString()?.let { return it }
            if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals(NdefRecord.RTD_TEXT) && r.payload.isNotEmpty()) {
                val lang = r.payload[0].toInt() and 0x3F
                return String(r.payload, 1 + lang, r.payload.size - 1 - lang, Charsets.UTF_8)
            }
            if (r.tnf == NdefRecord.TNF_MIME_MEDIA && String(r.type).startsWith("text/")) return String(r.payload, Charsets.UTF_8)
        }
        return null
    }

    /** Decodes the QR code in a picture file; null when none is found. */
    fun decodeQr(file: File): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 2200 || bounds.outHeight / sample > 2200) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        decodeQr(bmp).also { bmp.recycle() }
    }.getOrNull()

    fun decodeQr(bmp: Bitmap): String? {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val src = RGBLuminanceSource(bmp.width, bmp.height, px)
        val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)
        for (bin in listOf(HybridBinarizer(src), GlobalHistogramBinarizer(src))) {
            val r = runCatching { MultiFormatReader().decode(BinaryBitmap(bin), hints) }.getOrNull()
            if (r != null) return r.text
        }
        return null
    }
}
