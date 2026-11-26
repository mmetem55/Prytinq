package com.mmetem55.prytinq.driver.hp

/**
 * Printhead maintenance commands, ported from HPLIP (`base/maint.py: cleanType1/primeType1/wipeAndSpitType1`, `prnt/pcl.py: buildEmbeddedPML2`,
 * `base/pml.py`): a PJL job that enters PCL3GUI and sets the HP "clean" PML object.
 */
object HpMaintenance {
    const val LEVELS = 3

    private val CLEAN_VALUE = intArrayOf(100, 200, 300)

    /** Exact byte stream HPLIP sends for cleaning [level] (1..3). */
    fun cleanPayload(level: Int): ByteArray {
        require(level in 1..LEVELS)
        val value = CLEAN_VALUE[level - 1]
        val esc = "\u001B"
        val head = "${esc}E${esc}%-12345X@PJL JOB NAME=\"unnamed\"\n@PJL ENTER LANGUAGE=PCL3GUI\n${esc}E${esc}&b19W"
        val pml = byteArrayOf(
            'P'.code.toByte(), 'M'.code.toByte(), 'L'.code.toByte(), 0x20,       // "PML "
            0x04, 0x00,                                                          // set request
            0x06, 0x01, 0x04, 0x01, 0x05, 0x01, 0x01,                            // OID 1.4.1.5.1.1
            0x04, 0x04,                                                          // enumeration, 4 bytes
            (value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte(),
        )
        val tail = "${esc}E@PJL EOJ\n${esc}E${esc}%-12345X"
        return head.toByteArray(Charsets.ISO_8859_1) + pml + tail.toByteArray(Charsets.ISO_8859_1)
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** HPLIP `ldl.buildResetPacket()`. */
    private val LIDIL_RESET = bytes(0x24, 0x00, 0x10, 0x00, 0x06, 0x00, 0x00, 0x00, 0x00, 0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0x24)

    /** HPLIP `ldl.buildLIDILPacket(COMMAND, HANDLE_PEN, CLEAN_LEVELn)`, n = 1..3 -> operation 2..4. */
    private fun lidilClean(level: Int) = bytes(0x24, 0x00, 0x10, 0x00, 0x00, 0x08, 0x00, 0x00, 0x00, 0x00, level + 1, 0xFF, 0xFF, 0xFF, 0xFF, 0x24)

    /**
     * What HPLIP writes (in order, one `printData` each) for cleaning [level] on a model with models.dat `clean-type` [cleanType]: 1 and 3 = PCL/PML (3
     * additionally prints a page first), 2 = LIDIL. Other types (LEDM = 4) are not ported -> null.
     */
    fun cleanChunks(cleanType: Int, level: Int): List<ByteArray>? = when (cleanType) {
        1, 3 -> listOf(cleanPayload(level))
        2 -> listOf(LIDIL_RESET, lidilClean(level))
        else -> null
    }

    /** `align-type=1` ("auto"): HPLIP `AlignType1` = embedded PML set of OID 1.1.5.2 = 1100 (`style=0`, no PJL job wrapper). */
    fun autoAlignPayload(): ByteArray {
        val esc = "\u001B"
        val head = "${esc}%-12345X@PJL ENTER LANGUAGE=PCL3GUI\n${esc}E${esc}&b17W"
        val pml = bytes('P'.code, 'M'.code, 'L'.code, 0x20, 0x04, 0x00, 0x04, 0x01, 0x01, 0x05, 0x02, 0x04, 0x04, 0x00, 0x00, 0x04, 0x4C)
        val tail = "${esc}E${esc}%-12345X"
        return head.toByteArray(Charsets.ISO_8859_1) + pml + tail.toByteArray(Charsets.ISO_8859_1)
    }
}

/**
 * Epson remote-mode maintenance, byte-for-byte what Gutenprint's `escputil` (GPL-2+) writes for "new" printers (`escputil -u -c` / `-u -n`). Epson's
 * ESC/P-R models share the remote-mode set; not verified on hardware.
 */
object EpsonMaintenance {
    private val PREFIX = byteArrayOf(0x1B, 0x40, 0x1B, 0x28, 0x52, 0x08, 0x00, 0x00) + "REMOTE1".toByteArray(Charsets.ISO_8859_1)
    private val TAIL = byteArrayOf(0x1B, 0, 0, 0, 0x1B, 0, 0x0C, 0x1B, 0, 0x1B, 0)

    /** Head cleaning (`CH`). */
    fun cleanPayload(): ByteArray = PREFIX + "CH".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(2, 0, 0, 0) + TAIL

    /** Nozzle-check pattern (`VI` + `NC` x2). */
    fun nozzleCheckPayload(): ByteArray = PREFIX + "VI".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(2, 0, 0, 0) +
        "NC".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(2, 0, 0, 0x10) + "NC".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(2, 0, 0, 0) + TAIL
}
