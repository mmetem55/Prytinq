package com.mmetem55.prytinq.driver.hp

/** Finds the HP model for a make-and-model string (mDNS `ty`, SNMP hrDeviceDescr, Bluetooth name) that has no USB id to go by. */
object HpMatch {
    private val hpHint = Regex("\\bhp\\b|hewlett|deskjet|officejet|photosmart|envy|laserjet|designjet|smart tank|psc|business inkjet", RegexOption.IGNORE_CASE)

    fun find(text: String?): PrinterModel? =
        if (text.isNullOrBlank() || !hpHint.containsMatchIn(text)) null else HpCatalog.findByName(text)
}
