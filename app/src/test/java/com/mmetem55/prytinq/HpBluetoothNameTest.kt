package com.mmetem55.prytinq

import com.mmetem55.prytinq.driver.hp.HpMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HpBluetoothNameTest {
    @Test fun officejetSerialNameMapsToModelCode() {
        val prefixes = HpMatch.bluetoothPrefixes("HP Officejet 100 Mobile L411")
        assertTrue("OJL411" in prefixes)
        assertEquals("OJL411", HpMatch.bestBluetoothPrefix("OJL411MY24S810R8", prefixes))
    }

    @Test fun deskjetNumberGetsFamilyPrefix() {
        val prefixes = HpMatch.bluetoothPrefixes("HP Deskjet 2130")
        assertTrue("DJ2130" in prefixes)
        assertEquals("DJ2130", HpMatch.bestBluetoothPrefix("DJ2130ABCD", prefixes))
    }

    @Test fun officejetProKeepsProInPrefix() {
        val prefixes = HpMatch.bluetoothPrefixes("HP Officejet Pro 8500 A909")
        assertTrue("OJPA909" in prefixes)
        assertEquals("OJPA909", HpMatch.bestBluetoothPrefix("OJPA909XYZ", prefixes))
    }

    @Test fun serialTailAloneDoesNotMatch() {
        val prefixes = HpMatch.bluetoothPrefixes("HP Officejet 100 Mobile L411")
        assertNull(HpMatch.bestBluetoothPrefix("SN123456789", prefixes))
    }

    @Test fun bareCodeNeedsHpOrFamily() {
        val prefixes = HpMatch.bluetoothPrefixes("HP Officejet 100 Mobile L411")
        assertTrue("L411" !in prefixes)
        assertEquals("HPL411", HpMatch.bestBluetoothPrefix("HPL411XYZ", prefixes))
    }

    @Test fun nonHpLabelPrinterDoesNotMatch() {
        val prefixes = HpMatch.bluetoothPrefixes("HP Photosmart D110 Series Printer")
        assertNull(HpMatch.bestBluetoothPrefix("D110F1234567", prefixes))
        assertNull(HpMatch.findBluetooth("D110-F1234567"))
    }
}
