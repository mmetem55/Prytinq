package com.mmetem55.prytinq.printer

import com.mmetem55.prytinq.driver.epson.EscprModel
import com.mmetem55.prytinq.driver.hp.PrinterIdentity
import com.mmetem55.prytinq.driver.hp.PrinterStatus
import com.mmetem55.prytinq.transport.net.NetworkPrinter

/** The printer the app is currently working with, whatever its brand or connection. */
data class ActivePrinter(
    val id: String,
    val name: String,
    val brand: Brand,
    val transport: Transport,
    /** USB permission granted and claimed, or the network printer answered. */
    val connected: Boolean,
    val profile: PrinterProfile,
    val status: PrinterStatus?,
    /** HPLIP tech-class for HP models (the "family"); blank otherwise. */
    val family: String = "",
    val isHpUsb: Boolean = false,
    val cleanType: Int = 0,
    val alignType: Int = 0,
    val usbIdentity: PrinterIdentity? = null,
    val network: NetworkPrinter? = null,
    /** Set for Epson USB printers driven by the ESC/P-R driver; null model = Epson printer not in the driver's list. */
    val escprUsb: Boolean = false,
    val escpr: EscprModel? = null,
    /** Set for Bluetooth printers (ESC/P-R when the model is an Epson from the driver list, else ESC/POS raster). */
    val bluetooth: com.mmetem55.prytinq.transport.bluetooth.BtPrinter? = null,
    /** True when an HP printer is driven by the ported HP PCL engine over a raw stream (Wi-Fi 9100 or Bluetooth) instead of USB/IPP. */
    val hpRaw: Boolean = false,
    /** Set when a Gutenprint driver (JNI) prints on this printer. */
    val gp: com.mmetem55.prytinq.driver.gutenprint.GpModel? = null,
)
