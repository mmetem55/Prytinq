package com.mmetem55.prytinq.transport.bluetooth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What a Bluetooth ESC/POS printer reports through the real-time status commands `DLE EOT 1..4`. */
enum class BtState {
    /** Not asked yet. */ UNKNOWN,
    /** Answered and reports no problem. */ READY,
    /** Answered: paper is nearly gone (printing still works). */ PAPER_LOW,
    /** Printer is offline for no listed reason (or the feed button is held). */ OFFLINE,
    COVER_OPEN, PAPER_END, ERROR,
    /** The printer did not answer, or answered something that is not an ESC/POS status byte. Never blocks printing. */ UNSUPPORTED,
    /** Could not even connect. */ UNREACHABLE,
}

data class BtStatus(val state: BtState, val atMillis: Long = 0L) {
    /** True when printing now would certainly fail or be lost. */
    val blocksPrinting: Boolean get() = state == BtState.COVER_OPEN || state == BtState.PAPER_END || state == BtState.ERROR || state == BtState.OFFLINE
    /** Error code understood by PrinterViewModel.readable(), or null when printing may proceed. */
    val errorCode: String? get() = when (state) {
        BtState.COVER_OPEN -> "bt_cover_open"
        BtState.PAPER_END -> "bt_paper_end"
        BtState.ERROR -> "bt_printer_error"
        BtState.OFFLINE -> "bt_offline"
        else -> null
    }
}

/** Pure parsing of the four ESC/POS status bytes, so it can be tested on the host without a printer. */
object EscposStatus {
    /** `DLE EOT n` for n = 1..4. */
    val REQUEST: ByteArray = byteArrayOf(0x10, 0x04, 0x01, 0x10, 0x04, 0x02, 0x10, 0x04, 0x03, 0x10, 0x04, 0x04)

    /** Each status byte has bit0=0, bit1=1, bit4=1, bit7=0; anything else is not a status answer. */
    fun valid(b: Int) = (b and 0x93) == 0x12

    /**
     * [bytes] = answers to n=1 (printer), 2 (offline cause), 3 (error), 4 (paper sensor), in order. Fewer than 4 valid bytes means the printer does not
     * implement the commands: UNSUPPORTED.
     */
    fun parse(bytes: ByteArray, now: Long = 0L): BtStatus {
        if (bytes.size < 4) return BtStatus(BtState.UNSUPPORTED, now)
        val b = IntArray(4) { bytes[it].toInt() and 0xFF }
        if (!b.all { valid(it) }) return BtStatus(BtState.UNSUPPORTED, now)
        val offline = b[0] and 0x08 != 0
        val state = when {
            b[1] and 0x04 != 0 -> BtState.COVER_OPEN
            b[1] and 0x20 != 0 || b[3] and 0x60 != 0 -> BtState.PAPER_END
            b[1] and 0x40 != 0 || b[2] and 0x6C != 0 -> BtState.ERROR   // error flag / mechanical / cutter / unrecoverable / auto-recoverable
            offline -> BtState.OFFLINE
            b[3] and 0x0C != 0 -> BtState.PAPER_LOW
            else -> BtState.READY
        }
        return BtStatus(state, now)
    }
}

/** Latest known status per Bluetooth address, observed by the UI. */
object BtStatusBoard {
    private val _all = MutableStateFlow<Map<String, BtStatus>>(emptyMap())
    val all: StateFlow<Map<String, BtStatus>> = _all.asStateFlow()
    fun set(address: String, s: BtStatus) { _all.update { it + (address to s) } }
}
