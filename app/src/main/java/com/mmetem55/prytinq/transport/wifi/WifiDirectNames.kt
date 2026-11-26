package com.mmetem55.prytinq.transport.wifi

import com.mmetem55.prytinq.printer.Brand

/** Recognises printers from the names they broadcast over Wi-Fi Direct / as an access point. */
object WifiDirectNames {
    private val direct = Regex("^DIRECT-[0-9A-Za-z]{2,4}-(.*)$", RegexOption.IGNORE_CASE)
    private val hpPrefix = Regex("^HP-(Print|Setup)-[0-9A-Za-z]{2}-(.*)$", RegexOption.IGNORE_CASE)

    fun isDirectSsid(name: String) = direct.matches(name)

    /** Printer in its "set me up on your Wi-Fi" access-point mode (HP-Setup, Canon cableless setup). */
    fun isSetupSsid(name: String) = name.startsWith("HP-Setup", true) || name.equals("BJNPSETUP", true)

    /** Model part of the name, without the "DIRECT-xx-" / "HP-Print-xx-" prefix. */
    fun modelPart(name: String): String =
        hpPrefix.matchEntire(name)?.groupValues?.get(2) ?: direct.matchEntire(name)?.groupValues?.get(1) ?: name

    fun brandOf(name: String): Brand {
        val t = name.lowercase()
        return when {
            hpPrefix.matches(name) -> Brand.HP
            t.contains("bjnpsetup") || t.contains("canon") || t.contains("pixma") -> Brand.CANON
            t.contains("epson") -> Brand.EPSON
            else -> Brand.fromText(modelPart(name))
        }
    }

    /** WPS primary device type "3-0050F204-x" = category 3, Imaging (printer, scanner, multifunction). */
    fun isImagingType(primaryDeviceType: String?) = primaryDeviceType?.startsWith("3-0050F204-", true) == true

    fun looksLikePrinter(name: String, primaryDeviceType: String?): Boolean =
        isImagingType(primaryDeviceType) || brandOf(name) != Brand.OTHER || isSetupSsid(name)
}
