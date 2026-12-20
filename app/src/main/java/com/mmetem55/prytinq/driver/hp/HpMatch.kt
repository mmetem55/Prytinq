package com.mmetem55.prytinq.driver.hp

/** Finds the HP model for a make-and-model string (mDNS `ty`, SNMP hrDeviceDescr, Bluetooth name) that has no USB id to go by. */
object HpMatch {
    private val hpHint = Regex("\\bhp\\b|hewlett|deskjet|officejet|photosmart|envy|laserjet|designjet|smart tank|psc|business inkjet", RegexOption.IGNORE_CASE)

    /** Code tokens in HP model names: L411, J410, CM2320, E709a. */
    private val codeToken = Regex("(?<![A-Z0-9])([A-Z]{1,4}\\d{2,5}[A-Z0-9]{0,2})(?![A-Z0-9])")

    /** Bare model numbers: Deskjet 2130 -> DJ2130. */
    private val numberToken = Regex("(?<![A-Z0-9])(\\d{4})(?!\\d)")

    /** HP family abbreviations used in Bluetooth module names. Longest phrases first. */
    private val families = listOf(
        "officejet pro" to "OJP", "officejet" to "OJ",
        "color laserjet pro" to "CLJP", "color laserjet" to "CLJ",
        "laserjet pro" to "LJP", "laserjet" to "LJ",
        "deskjet" to "DJ", "photosmart" to "PS", "designjet" to "DJ",
        "pagewide" to "PW", "smart tank" to "ST", "business inkjet" to "BI",
        "neverstop" to "NS", "envy" to "ENVY", "psc" to "PSC",
    )

    fun find(text: String?): PrinterModel? =
        if (text.isNullOrBlank() || !hpHint.containsMatchIn(text)) null else HpCatalog.findByName(text)

    /**
     * Like [find], but also reads HP's serial-style Bluetooth names: `OJL411MY24S810R8` is `OJ` (Officejet) + `L411`.
     * Only a prefix match counts, so a serial's random tail cannot select a model.
     */
    fun findBluetooth(text: String?): PrinterModel? {
        find(text)?.let { return it }
        val compact = text?.uppercase()?.filter { it.isLetterOrDigit() } ?: return null
        if (compact.length < 5) return null
        val withoutVendor = compact.removePrefix("HP")
        return bluetoothIndex().firstOrNull { compact.startsWith(it.first) || withoutVendor.startsWith(it.first) }?.second
    }

    /** Candidate Bluetooth prefixes for a model name and its aliases, longest first. Visible for tests. */
    fun bluetoothPrefixes(name: String, aliases: List<String> = emptyList()): List<String> {
        val codes = LinkedHashSet<String>()
        for (text in listOf(name) + aliases) {
            val upper = text.uppercase()
            codeToken.findAll(upper).forEach { codes += it.groupValues[1] }
            numberToken.findAll(upper).forEach { codes += it.groupValues[1] }
        }
        val abbreviations = familiesFor(name)
        val out = LinkedHashSet<String>()
        for (code in codes) {
            for (abbreviation in abbreviations) out += abbreviation + code
            // A bare code like D110 also names non-HP devices (Niimbot D110), so it needs an explicit HP.
            if (code.any { it.isLetter() }) out += "HP$code"
        }
        return out.filter { it.length >= 4 }.sortedByDescending { it.length }
    }

    /** The longest prefix that [compactName] starts with, or null. Visible for tests. */
    fun bestBluetoothPrefix(compactName: String, prefixes: List<String>): String? =
        prefixes.sortedByDescending { it.length }.firstOrNull { compactName.startsWith(it) }

    private fun familiesFor(name: String): List<String> {
        val text = " " + name.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim() + " "
        return families.filter { text.contains(" " + it.first + " ") }.map { it.second }.distinct()
    }

    private var cachedModels: List<PrinterModel>? = null
    private var cachedIndex: List<Pair<String, PrinterModel>> = emptyList()

    @Synchronized
    private fun bluetoothIndex(): List<Pair<String, PrinterModel>> {
        val models = HpCatalog.models
        if (models !== cachedModels) {
            cachedIndex = models
                .sortedByDescending { it.driverOk }
                .flatMap { model -> bluetoothPrefixes(model.name, model.aliases).map { it to model } }
                .sortedByDescending { it.first.length }
            cachedModels = models
        }
        return cachedIndex
    }
}
