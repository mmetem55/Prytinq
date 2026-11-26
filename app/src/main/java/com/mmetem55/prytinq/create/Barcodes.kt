package com.mmetem55.prytinq.create

/** A linear barcode as a run of modules (true = bar), plus the text printed under it. */
class BarcodeModules(val modules: BooleanArray, val caption: String)

enum class BarcodeType { CODE128, EAN13, EAN8 }

object Barcodes {

    /** Returns null when [text] cannot be encoded in [type] (message via [validate]). */
    fun encode(type: BarcodeType, text: String): BarcodeModules? = when (type) {
        BarcodeType.CODE128 -> code128(text)
        BarcodeType.EAN13 -> ean(text, 13)
        BarcodeType.EAN8 -> ean(text, 8)
    }

    fun validate(type: BarcodeType, text: String): Boolean = text.isNotEmpty() && encode(type, text) != null

    // ---- Code 128 --------------------------------------------------------------------------

    // Bar/space widths (b s b s b s) of symbol values 0..105 and the stop pattern (value 106).
    private val C128 = arrayOf(
        "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312", "132212", "221213",
        "221312", "231212", "112232", "122132", "122231", "113222", "123122", "123221", "223211", "221132",
        "221231", "213212", "223112", "312131", "311222", "321122", "321221", "312212", "322112", "322211",
        "212123", "212321", "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
        "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121", "313121", "211331",
        "231131", "213113", "213311", "213131", "311123", "311321", "331121", "312113", "312311", "332111",
        "314111", "221411", "431111", "111224", "111422", "121124", "121421", "141122", "141221", "112214",
        "112412", "122114", "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
        "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112", "421211", "212141",
        "214121", "412121", "111143", "111341", "131141", "114113", "114311", "411113", "411311", "113141",
        "114131", "311141", "411131", "211412", "211214", "211232", "2331112",
    )
    private const val START_B = 104
    private const val START_C = 105
    private const val CODE_B = 100
    private const val CODE_C = 99

    /** Symbol values for [text] (ASCII 32..126 only), Start B / Code C switching for digit runs of 4+. */
    fun code128Values(text: String): IntArray? {
        if (text.any { it.code !in 32..126 }) return null
        val v = ArrayList<Int>()
        var i = 0
        var inC = false
        fun digitRun(from: Int): Int { var n = 0; while (from + n < text.length && text[from + n] in '0'..'9') n++; return n }
        // Start in C when the text opens with 4+ digits (or is only digits, even length >= 2).
        val first = digitRun(0)
        if (first >= 4 || (first == text.length && first >= 2)) { v.add(START_C); inC = true } else v.add(START_B)
        while (i < text.length) {
            val run = digitRun(i)
            if (inC) {
                if (run >= 2) { v.add((text[i] - '0') * 10 + (text[i + 1] - '0')); i += 2 }
                else { v.add(CODE_B); inC = false }
            } else {
                // switch to C mid-string for 4+ digits (6+ is not required; end-of-string runs of 4 also pay off)
                if (run >= 4) { v.add(CODE_C); inC = true }
                else { v.add(text[i].code - 32); i++ }
            }
        }
        var sum = v[0]
        for (k in 1 until v.size) sum += v[k] * k
        v.add(sum % 103)
        v.add(106)
        return v.toIntArray()
    }

    private fun code128(text: String): BarcodeModules? {
        val values = code128Values(text) ?: return null
        val out = ArrayList<Boolean>()
        for (value in values) {
            var bar = true
            for (c in C128[value]) { repeat(c - '0') { out.add(bar) }; bar = !bar }
        }
        // 10 light modules of quiet zone on each side are added by the renderer
        return BarcodeModules(out.toBooleanArray(), text)
    }

    // ---- EAN-13 / EAN-8 --------------------------------------------------------------------

    private val L = arrayOf("0001101", "0011001", "0010011", "0111101", "0100011", "0110001", "0101111", "0111011", "0110111", "0001011")
    private val R = Array(10) { d -> L[d].map { if (it == '0') '1' else '0' }.joinToString("") }
    private val G = Array(10) { d -> R[d].reversed() }
    private val PARITY = arrayOf("LLLLLL", "LLGLGG", "LLGGLG", "LLGGGL", "LGLLGG", "LGGLLG", "LGGGLL", "LGLGLG", "LGLGGL", "LGGLGL")

    fun eanCheckDigit(digits: String): Int {
        var sum = 0
        // from the right, the first digit (without check) has weight 3
        for ((i, c) in digits.reversed().withIndex()) sum += (c - '0') * (if (i % 2 == 0) 3 else 1)
        return (10 - sum % 10) % 10
    }

    /** Accepts n-1 digits (check digit appended) or n digits with a correct check digit. */
    fun eanNormalize(text: String, n: Int): String? {
        if (text.any { it !in '0'..'9' }) return null
        return when (text.length) {
            n - 1 -> text + eanCheckDigit(text)
            n -> if (eanCheckDigit(text.dropLast(1)) == text.last() - '0') text else null
            else -> null
        }
    }

    private fun ean(text: String, n: Int): BarcodeModules? {
        val d = eanNormalize(text, n) ?: return null
        val sb = StringBuilder("101")
        if (n == 13) {
            val parity = PARITY[d[0] - '0']
            for (i in 1..6) sb.append(if (parity[i - 1] == 'L') L[d[i] - '0'] else G[d[i] - '0'])
            sb.append("01010")
            for (i in 7..12) sb.append(R[d[i] - '0'])
        } else {
            for (i in 0..3) sb.append(L[d[i] - '0'])
            sb.append("01010")
            for (i in 4..7) sb.append(R[d[i] - '0'])
        }
        sb.append("101")
        return BarcodeModules(BooleanArray(sb.length) { sb[it] == '1' }, d)
    }
}

/** Builders for the text a QR code carries. */
object QrPayloads {

    fun wifi(ssid: String, password: String, security: String, hidden: Boolean): String {
        fun esc(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")
        val t = if (security == "nopass") "nopass" else security
        return "WIFI:T:$t;S:${esc(ssid)};" + (if (t != "nopass") "P:${esc(password)};" else "") + (if (hidden) "H:true;" else "") + ";"
    }

    fun vcard(name: String, phone: String, email: String, org: String, url: String): String = buildString {
        append("BEGIN:VCARD\nVERSION:3.0\n")
        append("FN:").append(name).append('\n')
        append("N:").append(name).append(";;;;\n")
        if (org.isNotBlank()) append("ORG:").append(org).append('\n')
        if (phone.isNotBlank()) append("TEL:").append(phone).append('\n')
        if (email.isNotBlank()) append("EMAIL:").append(email).append('\n')
        if (url.isNotBlank()) append("URL:").append(url).append('\n')
        append("END:VCARD")
    }

    fun email(address: String, subject: String = ""): String = "mailto:$address" + if (subject.isNotBlank()) "?subject=" + java.net.URLEncoder.encode(subject, "UTF-8").replace("+", "%20") else ""

    fun phone(number: String): String = "tel:$number"

    fun url(text: String): String = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(text)) text else "https://$text"
}
