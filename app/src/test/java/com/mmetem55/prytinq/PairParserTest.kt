package com.mmetem55.prytinq

import com.mmetem55.prytinq.transport.wifi.PairParser
import com.mmetem55.prytinq.transport.wifi.PairPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairParserTest {
    @Test fun wifiCode() {
        val p = PairParser.parse("WIFI:T:WPA;S:DIRECT-12-Printer;P:pass\\;word;H:true;;") as PairPayload.Wifi
        assertEquals("DIRECT-12-Printer", p.ssid); assertEquals("pass;word", p.password); assertTrue(p.hidden)
    }

    @Test fun openWifiWithoutPassword() {
        val p = PairParser.parse("WIFI:T:nopass;S:Setup;;") as PairPayload.Wifi
        assertEquals("", p.password)
    }

    @Test fun urlsGiveTheirHost() {
        assertEquals("192.168.1.20", (PairParser.parse("http://192.168.1.20/ipp/print") as PairPayload.Address).host)
        assertEquals("printer.local", (PairParser.parse("ipp://printer.local:631/ipp") as PairPayload.Address).host)
    }

    @Test fun bareAddress() {
        assertEquals("10.0.0.5", (PairParser.parse("10.0.0.5:9100") as PairPayload.Address).host)
    }

    @Test fun garbageIsRejected() {
        assertNull(PairParser.parse("hello world!")); assertNull(PairParser.parse("WIFI:T:WPA;P:x;;"))
    }
}
