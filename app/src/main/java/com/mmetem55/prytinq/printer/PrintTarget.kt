package com.mmetem55.prytinq.printer

import com.mmetem55.prytinq.driver.epson.EscprModel
import com.mmetem55.prytinq.driver.ipp.IppChannelFactory

/** How a job reaches the active printer. */
sealed interface PrintTarget {
    /** HP PCL3GUI2 over a claimed USB printer interface (the original path). */
    data object HpUsb : PrintTarget

    /** Epson ESC/P-R (the open-source Epson driver through JNI) over the USB printer interface. */
    class EscprUsb(val model: EscprModel?) : PrintTarget

    /** Epson ESC/P-R sent as a raw stream (TCP 9100, LPR fallback) to a Wi-Fi printer. */
    class Bluetooth(val address: String, val model: EscprModel?, val hp: Boolean = false) : PrintTarget

    /** HP PCL (the ported hpcups engine) as a raw stream (TCP 9100, LPR fallback) to a Wi-Fi printer. */

    class HpNet(val host: String, val port: Int) : PrintTarget

    /** Gutenprint (any maker it supports) through JNI; the stream goes over USB, a raw socket, Canon BJNP or Bluetooth. */
    class Gutenprint(val model: com.mmetem55.prytinq.driver.gutenprint.GpModel, val host: String? = null, val port: Int = 0, val bjnp: Boolean = false, val bt: String? = null) : PrintTarget

    /** Epson ESC/P-R sent as a raw stream (TCP 9100, LPR fallback) to a Wi-Fi printer. */
    class EscprNet(val host: String, val port: Int, val model: EscprModel?) : PrintTarget

    /** IPP with PWG raster: a network printer, or IPP-over-USB. */
    class Ipp(val id: String, val factory: IppChannelFactory, val uri: String, val path: String, val hostHeader: String) : PrintTarget
}
