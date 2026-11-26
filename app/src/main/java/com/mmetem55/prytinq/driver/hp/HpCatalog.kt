package com.mmetem55.prytinq.driver.hp

import com.mmetem55.prytinq.printer.Brand
import com.mmetem55.prytinq.printer.PrinterProfile
import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import com.mmetem55.prytinq.print.Paper
import org.json.JSONObject

/** One HP model: its USB product id (or -1 for a network/Bluetooth-only model), with HPLIP's model-database codes for it. */
data class PrinterModel(
    val productId: Int,
    val name: String,
    val profile: PrinterProfile,
    /** HPLIP tech-class (Pyramid, Copperhead, …). */
    val techClass: String,
    /** models.dat clean-type: 1 = PML cleaning (ported), 4 = LEDM (not ported). */
    val cleanType: Int,
    /** models.dat align-type: -1 = HP provides none, 15/16/17 = LEDM (not ported). */
    val alignType: Int,
    /** models.dat status-type: 2 = `S:` device-id status (ported). */
    val statusType: Int,
    /** models.dat scan-type: 7 = HP LEDM (ported), 0 = no scanner, others (SCL, SOAP …) not ported. */
    val scanType: Int = 0,
    /** hpcups driver class (pcl3gui2, ljmono, lidil, ...); blank for entries from older catalogs. */
    val driver: String = "",
    /** True when this model's driver class is shipped enabled (byte-identical to HPLIP's hpcups on the host test). */
    val driverOk: Boolean = true,
    /** Normalised alternative names (HP's marketing names for the same engine, PPD names, IEEE-1284 model), for [HpCatalog.findByName]. */
    val aliases: List<String> = emptyList(),
    /** HPLIP models.dat io-support bits: 1 parallel, 2 USB, 4 network, 8 wireless, 16 Bluetooth; -1 = HPLIP has no entry. */
    val io: Int = -1,
    /**
     * models.dat io-mfp-mode of the scanner transport: 3 = IEEE 1284.4 ("dot4"), 6 = MLC gusher, 7 = MLC miser; 0 = not recorded (only SCL scanners carry
     * it).
     */
    val mfpMode: Int = 0,
    /** models.dat scan-src bits: 1 flatbed, 2 document feeder, 4 camera; 0 = not recorded. */
    val scanSrc: Int = 0,
)

/** What the app knows about a connected (or connectable) printer. */
data class PrinterIdentity(
    val name: String,
    val profile: PrinterProfile,
    /** True when the VID/PID is in HPLIP's table; false for the generic fallback. */
    val known: Boolean,
    /** HPLIP tech-class of the model ("Pyramid", "Copperhead", …) = the printer family; blank when unknown. */
    val family: String = "",
    val cleanType: Int = 0,
    val alignType: Int = 0,
    val statusType: Int = 0,
    val scanType: Int = 0,
    /** Scanner transport of an old HP multifunction (see [PrinterModel.mfpMode]) and its inputs (see [PrinterModel.scanSrc]). */
    val mfpMode: Int = 0,
    val scanSrc: Int = 0,
    val brand: Brand = Brand.HP,
    /** True for printers driven through IPP-over-USB (class 7 / subclass 1 / protocol 4) instead of HP PCL. */
    val ippUsb: Boolean = false,
    /** hpcups driver class of the model, blank when unknown. */
    val driver: String = "",
    /** False when the model's driver class is not shipped (needs HP's closed-source plugin): printing is refused with a clear error. */
    val driverOk: Boolean = true,
    /** True for Epson printers without IPP-over-USB: driven with Epson's open-source ESC/P-R driver (JNI). */
    val escpr: Boolean = false,
    /** True for any other printer-class USB device: matched against the Gutenprint model list by its IEEE-1284 id. */
    val gutenprint: Boolean = false,
)

/**
 * HP USB printers this app can drive: every HPLIP `pcl3gui2` model with an HP USB id, loaded from `assets/printers.json` (generated from HPLIP's PPDs and
 * models.dat). Call [load] once at startup.
 */
object HpCatalog {

    const val VENDOR_ID_HP = 0x03F0

    private const val DEFAULT_PID = 0x8911 // Deskjet 1050 J410: the most common Pyramid profile

    @Volatile private var loaded = false
    private var modelList: List<PrinterModel> = emptyList()
    private var byProductId: Map<Int, PrinterModel> = emptyMap()
    private var byAlias: Map<String, PrinterModel> = emptyMap()
    private var profiles: Map<String, PrinterProfile> = emptyMap()

    val models: List<PrinterModel> get() = modelList

    /** Profile used before any printer is connected, and for unknown HP printers. */
    val defaultProfile: PrinterProfile
        get() = byProductId[DEFAULT_PID]?.profile ?: modelList.firstOrNull()?.profile ?: fallbackProfile

    fun profile(id: String?): PrinterProfile? = profiles[id]

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        val text = context.assets.open("printers.json").bufferedReader().use { it.readText() }
        val root = JSONObject(text)
        val dicts = root.optJSONArray("dicts")?.let { PrinterProfile.decodeDicts(it) } ?: emptyList()
        val profs = HashMap<String, PrinterProfile>()
        val pa = root.getJSONArray("profiles")
        for (i in 0 until pa.length()) {
            val p = PrinterProfile.fromJson(pa.getJSONObject(i), dicts)
            profs[p.id] = p
        }
        val list = ArrayList<PrinterModel>()
        val ma = root.getJSONArray("models")
        for (i in 0 until ma.length()) {
            val m = ma.getJSONObject(i)
            val profile = profs[m.getString("profile")] ?: continue
            val aliases = m.optJSONArray("n")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            list += PrinterModel(
                m.optInt("pid", -1), m.getString("name"), profile, m.optString("tech"), m.optInt("clean"), m.optInt("align"), m.optInt("status"), m.optInt("scan"),
                driver = m.optString("drv", profile.hp?.language.orEmpty()), driverOk = m.optInt("ok", 1) == 1, aliases = aliases, io = m.optInt("io", -1),
                mfpMode = m.optInt("mfp", 0), scanSrc = m.optInt("ssrc", 0),
            )
        }
        profiles = profs
        modelList = list
        byProductId = list.filter { it.productId >= 0 }.associateBy { it.productId }
        val alias = LinkedHashMap<String, PrinterModel>()
        // Models with a working driver win a shared name; the first model listed wins among equals.
        for (m in list.sortedByDescending { it.driverOk }) for (n in listOf(normalizeName(m.name)) + m.aliases) if (n.length >= 3) alias.putIfAbsent(n, m)
        byAlias = alias
        Paper.install(profs.values.flatMap { it.sizes })
        loaded = true
    }

    /** Lowercase alphanumerics with the filler words HP puts in names removed: "HP Deskjet 1050 J410 series" -> "deskjet1050j410". */
    fun normalizeName(s: String): String {
        var t = s.lowercase()
        for (w in listOf("hewlett-packard", "hewlett packard", "all-in-one", "multifunction", "printer", "series", "hp ", "(tm)", "\u00ae", "\u2122")) t = t.replace(w, " ")
        return t.filter { it.isLetterOrDigit() }
    }

    /**
     * The model for a make-and-model string with no USB id to go by: an mDNS `ty`, an SNMP hrDeviceDescr, an IPP printer-make-and-model or a Bluetooth name.
     * Exact on the normalised name or one of its aliases, otherwise null.
     */
    fun findByName(text: String?): PrinterModel? = text?.takeIf { it.isNotBlank() }?.let { byAlias[normalizeName(it)] }

    private fun hasPrinterInterface(device: UsbDevice): Boolean =
        (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_PRINTER }

    /** IPP-over-USB: printer class, subclass 1, protocol 4. Used by AirPrint/Mopria printers of every brand. */
    fun hasIppUsbInterface(device: UsbDevice): Boolean =
        (0 until device.interfaceCount).any {
            val i = device.getInterface(it)
            i.interfaceClass == UsbConstants.USB_CLASS_PRINTER && i.interfaceSubclass == 1 && i.interfaceProtocol == 4
        }

    /** A known HP model, an HP printer-class device (experimental), or any printer that speaks IPP over USB. */
    fun isSupported(device: UsbDevice): Boolean =
        (device.vendorId == VENDOR_ID_HP && (byProductId.containsKey(device.productId) || hasPrinterInterface(device))) ||
            hasIppUsbInterface(device) ||
            hasPrinterInterface(device)

    /** Reading the product name throws SecurityException on Android 10+ when this app has no permission for the device. */
    private fun safeProductName(d: UsbDevice): String? = runCatching { d.productName }.getOrNull()

    fun identify(device: UsbDevice): PrinterIdentity {
        val known = if (device.vendorId == VENDOR_ID_HP) byProductId[device.productId] else null
        if (known == null && !(device.vendorId == VENDOR_ID_HP) && hasIppUsbInterface(device)) {
            return PrinterIdentity(safeProductName(device) ?: "USB printer", defaultProfile, known = false,
                brand = Brand.fromVendorId(device.vendorId), ippUsb = true)
        }
        if (known == null && device.vendorId == Brand.VID_EPSON) {
            return PrinterIdentity(safeProductName(device) ?: "Epson USB printer", defaultProfile, known = false, brand = Brand.EPSON, escpr = true)
        }
        if (known == null && device.vendorId != VENDOR_ID_HP) {
            return PrinterIdentity(safeProductName(device) ?: "USB printer", defaultProfile, known = false,
                brand = Brand.fromVendorId(device.vendorId), gutenprint = true)
        }
        return if (known != null) {
            PrinterIdentity(known.name, known.profile, known = true, family = known.techClass,
                cleanType = known.cleanType, alignType = known.alignType, statusType = known.statusType, scanType = known.scanType,
                mfpMode = known.mfpMode, scanSrc = known.scanSrc,
                driver = known.driver, driverOk = known.driverOk)
        } else {
            PrinterIdentity(safeProductName(device) ?: "HP USB printer", defaultProfile, known = false)
        }
    }

    /** Used only if the asset is missing: a minimal Pyramid-like profile so the app never crashes. */
    private val fallbackProfile: PrinterProfile by lazy {
        PrinterProfile.fromJson(JSONObject("""{"id":"fallback","margins":[9,41.04,9,4.32],"mech":60,
            "sizes":[["A4","A4",595.44,841.68,26,null],["Letter","Letter",612,792,2,null]],
            "media":[["Plain","Plain Paper",0,0]],
            "modes":[["Normal","Normal",0,600,300]],
            "colors":[["RGB","Color",0]],"cons":[]}"""))
    }
}
