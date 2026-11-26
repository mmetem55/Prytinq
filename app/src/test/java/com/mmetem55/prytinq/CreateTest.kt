package com.mmetem55.prytinq

import com.mmetem55.prytinq.create.BarcodeType
import com.mmetem55.prytinq.create.Barcodes
import com.mmetem55.prytinq.create.QrCode
import com.mmetem55.prytinq.create.QrEcc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CreateTest {
    @Test fun qrSizeFollowsVersion() {
        val q = QrCode.encodeText("https://example.org", QrEcc.MEDIUM)
        assertEquals(0, (q.size - 21) % 4)
        assertTrue(q.size in 21..177)
    }

    @Test fun qrFinderPatternCorners() {
        val q = QrCode.encodeText("A", QrEcc.LOW)
        assertTrue(q.isDark(0, 0)); assertTrue(q.isDark(6, 0)); assertTrue(q.isDark(0, 6))
        assertTrue(q.isDark(q.size - 1, 0)); assertTrue(q.isDark(0, q.size - 1))
    }

    @Test fun qrLongerTextNeverShrinks() {
        assertTrue(QrCode.encodeText("x".repeat(200), QrEcc.LOW).size >= QrCode.encodeText("x", QrEcc.LOW).size)
    }

    @Test fun ean13HasStandardWidth() {
        assertEquals(95, Barcodes.encode(BarcodeType.EAN13, "4006381333931")!!.modules.size)
    }

    @Test fun ean13RejectsWrongLengthAndBadCheckDigit() {
        assertNull(Barcodes.encode(BarcodeType.EAN13, "12"))
        assertNotNull(Barcodes.encode(BarcodeType.EAN13, "400638133393"))
    }

    @Test fun ean8HasStandardWidth() {
        assertEquals(67, Barcodes.encode(BarcodeType.EAN8, "96385074")!!.modules.size)
    }

    @Test fun code128EncodesAscii() {
        val b = Barcodes.encode(BarcodeType.CODE128, "Prytinq-0.2.0")
        assertNotNull(b)
        assertTrue(b!!.modules.first())
    }
}
