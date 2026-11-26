package com.mmetem55.prytinq.ui.screens

import com.mmetem55.prytinq.R

/** Brand logos for the supported-printer list (see docs/THIRD-PARTY.md); brands without one use a letter badge. */
object BrandLogos {
    private val map: Map<String, Int> = mapOf(
        "apple" to R.drawable.brand_apple,
        "brother" to R.drawable.brand_brother,
        "citizen" to R.drawable.brand_citizen,
        "compaq" to R.drawable.brand_compaq,
        "dec" to R.drawable.brand_dec,
        "dainipponprinting" to R.drawable.brand_dainipponprinting,
        "dell" to R.drawable.brand_dell,
        "fujifilm" to R.drawable.brand_fujifilm,
        "fujitsu" to R.drawable.brand_fujitsu,
        "honeywell" to R.drawable.brand_honeywell,
        "ibm" to R.drawable.brand_ibm,
        "kodak" to R.drawable.brand_kodak,
        "kyocera" to R.drawable.brand_kyocera,
        "lexmark" to R.drawable.brand_lexmark,
        "minolta" to R.drawable.brand_minolta,
        "mitsubishi" to R.drawable.brand_mitsubishi,
        "nec" to R.drawable.brand_nec,
        "oki" to R.drawable.brand_oki,
        "olivetti" to R.drawable.brand_olivetti,
        "olympus" to R.drawable.brand_olympus,
        "panasonic" to R.drawable.brand_panasonic,
        "ricoh" to R.drawable.brand_ricoh,
        "samsung" to R.drawable.brand_samsung,
        "savin" to R.drawable.brand_savin,
        "seiko" to R.drawable.brand_seiko,
        "sharp" to R.drawable.brand_sharp,
        "sony" to R.drawable.brand_sony,
        "star" to R.drawable.brand_star,
        "stryker" to R.drawable.brand_stryker,
        "tally" to R.drawable.brand_tally,
        "tektronix" to R.drawable.brand_tektronix,
        "toshiba" to R.drawable.brand_toshiba,
        "xerox" to R.drawable.brand_xerox,
    )

    fun resFor(brand: String): Int? = map[brand.lowercase().filter { it.isLetterOrDigit() }]
}
