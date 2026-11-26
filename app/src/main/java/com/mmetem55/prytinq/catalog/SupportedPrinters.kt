package com.mmetem55.prytinq.catalog

import com.mmetem55.prytinq.driver.gutenprint.GutenprintCatalog
import com.mmetem55.prytinq.printer.Brand
import com.mmetem55.prytinq.driver.epson.EscprCatalog
import com.mmetem55.prytinq.driver.hp.HpCatalog
import com.mmetem55.prytinq.printer.Transport

/** The driver stacks the app ships. */
enum class CatalogDriver(val label: String) { HPCUPS("hpcups"), HPPS("hpps"), ESCPR("escpr"), GUTENPRINT("gutenprint") }

/** One row of the supported-printer list. */
class CatalogModel(
    val driver: CatalogDriver,
    val brand: String,
    val name: String,
    val usb: Boolean, val wifi: Boolean, val bt: Boolean,
    /** True when the driver data does not say whether the printer has Wi-Fi / Bluetooth. */
    val radioUnknown: Boolean,
    /** True for models that need a closed-source plugin and cannot print. */
    val unavailable: Boolean,
    val sizes: Int, val media: Int, val maxDpi: Int, val color: Boolean,
    /** Short extra tag such as the Gutenprint family or "BJNP". */
    val extra: String = "",
) {
    val key get() = "$driver|$brand|$name"

    fun transports(): List<Transport> = buildList { if (usb) add(Transport.USB); if (wifi) add(Transport.WIFI); if (bt) add(Transport.BLUETOOTH) }
}

object SupportedPrinters {
    private fun clean(brand: String): String = brand.trim().ifBlank { "Other" }.let { b ->
        when {
            b.equals("hp", true) || b.startsWith("Hewlett", true) -> "HP"
            b.equals("epson", true) || b.equals("seiko epson", true) -> "Epson"
            else -> b.replaceFirstChar { it.uppercase() }
        }
    }

    val all: List<CatalogModel> by lazy {
        val out = ArrayList<CatalogModel>(5000)
        for (m in HpCatalog.models) {
            // HPLIP's io-support bits say what each model really has; without an entry only the USB id is known.
            val known = m.io >= 0
            out += CatalogModel(if (m.driver == "hpps") CatalogDriver.HPPS else CatalogDriver.HPCUPS, "HP", m.name,
                usb = m.productId >= 0 && (!known || m.io and 0x2 != 0),
                wifi = known && m.io and (0x4 or 0x8) != 0, bt = known && m.io and 0x10 != 0, radioUnknown = !known, unavailable = !m.driverOk,
                sizes = m.profile.sizes.size, media = m.profile.media.size, maxDpi = m.profile.modes.maxOfOrNull { it.hres } ?: 0,
                color = m.profile.colorModes.size > 1 || m.profile.colorModes.any { it.name.contains("COLOR", true) })
        }
        for (m in EscprCatalog.all) {
            out += CatalogModel(CatalogDriver.ESCPR, "Epson", m.ppdName, usb = m.mdl.isNotBlank(), wifi = false, bt = false, radioUnknown = true, unavailable = false,
                sizes = m.sizes.size, media = m.media.size, maxDpi = m.dpi, color = m.color)
        }
        for (m in GutenprintCatalog.models) {
            val canon = m.brand == Brand.CANON
            out += CatalogModel(CatalogDriver.GUTENPRINT, clean(m.brandName), m.name, usb = m.mdl.isNotBlank(), wifi = false, bt = false, radioUnknown = true, unavailable = false,
                sizes = m.sizes.size, media = m.media.size, maxDpi = 0, color = true, extra = m.family + if (canon) " · BJNP" else "")
        }
        // The driver data lists some models more than once (one row per USB id or variant). The list is keyed by
        // driver, brand and name, so duplicates crashed the lazy list; merge them into one row instead.
        merge(out).sortedWith(compareBy({ it.brand.lowercase() }, { it.name.lowercase() }))
    }

    /** One row per [CatalogModel.key]; the rows that share a key are combined, keeping every transport any of them has. */
    internal fun merge(models: List<CatalogModel>): List<CatalogModel> =
        models.groupBy { it.key }.values.map { rows ->
            if (rows.size == 1) rows[0] else rows.reduce { a, b ->
                CatalogModel(
                    a.driver, a.brand, a.name,
                    usb = a.usb || b.usb, wifi = a.wifi || b.wifi, bt = a.bt || b.bt,
                    radioUnknown = a.radioUnknown && b.radioUnknown,
                    unavailable = a.unavailable && b.unavailable,
                    sizes = maxOf(a.sizes, b.sizes), media = maxOf(a.media, b.media), maxDpi = maxOf(a.maxDpi, b.maxDpi),
                    color = a.color || b.color, extra = a.extra.ifBlank { b.extra },
                )
            }
        }
}
