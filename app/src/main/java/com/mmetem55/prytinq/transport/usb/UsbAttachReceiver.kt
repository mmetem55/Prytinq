package com.mmetem55.prytinq.transport.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Manifest-registered receiver so the printer being plugged in can be noticed even while the app process isn't running (the app-wide [UsbPrinterManager]
 * receivers in [registerReceivers] only cover the foreground/alive-process case).
 */
class UsbAttachReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Intentionally empty: see class doc. MainActivity's own intent filter is what handles the attach event today.
    }
}
