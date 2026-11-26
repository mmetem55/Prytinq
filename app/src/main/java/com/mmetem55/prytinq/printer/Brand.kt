package com.mmetem55.prytinq.printer

/** Printer maker, detected from the USB vendor id or the IPP make-and-model string; drives the logo shown. */
enum class Brand(val displayName: String) {
    HP("HP"), EPSON("Epson"), CANON("Canon"), OTHER("");

    companion object {
        const val VID_HP = 0x03F0
        const val VID_EPSON = 0x04B8
        const val VID_CANON = 0x04A9

        fun fromVendorId(vid: Int): Brand = when (vid) { VID_HP -> HP; VID_EPSON -> EPSON; VID_CANON -> CANON; else -> OTHER }

        fun fromText(text: String?): Brand {
            val t = text?.lowercase() ?: return OTHER
            return when {
                t.startsWith("hp") || t.contains("hewlett") || t.contains("deskjet") || t.contains("officejet") || t.contains("laserjet") || t.contains("envy") -> HP
                t.contains("epson") || Regex("\\bl\\d{4}\\b").containsMatchIn(t) || t.contains("ecotank") -> EPSON
                t.contains("canon") || t.contains("pixma") || t.contains("imageclass") || t.contains("selphy") -> CANON
                else -> OTHER
            }
        }
    }
}
