package com.mmetem55.prytinq

import com.mmetem55.prytinq.catalog.CatalogDriver
import com.mmetem55.prytinq.catalog.CatalogModel
import com.mmetem55.prytinq.catalog.SupportedPrinters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogKeyTest {
    private fun model(name: String, usb: Boolean = false, wifi: Boolean = false) =
        CatalogModel(CatalogDriver.HPPS, "HP", name, usb, wifi, bt = false, radioUnknown = false, unavailable = false,
            sizes = 1, media = 1, maxDpi = 600, color = true)

    @Test fun duplicateRowsMergeIntoOne() {
        val rows = SupportedPrinters.merge(listOf(
            model("HP Color LaserJet Pro M452", usb = true),
            model("HP Color LaserJet Pro M452", wifi = true),
            model("HP LaserJet 1020", usb = true),
        ))
        assertEquals(2, rows.size)
        val m = rows.first { it.name.endsWith("M452") }
        assertTrue(m.usb && m.wifi)
    }

    @Test fun everyCatalogKeyIsUnique() {
        // Crashed the model list on a real device: "Key HPPS|HP|HP Color LaserJet Pro M452 was already used".
        val keys = SupportedPrinters.all.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }
}
