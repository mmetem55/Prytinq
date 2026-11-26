package com.mmetem55.prytinq.print

import android.content.Context

/** SharedPreferences-backed persistence of the last-used [PrintSettings] and the last connected printer profile. */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("print_settings", Context.MODE_PRIVATE)

    /** Forgets every saved print choice, for all printers. */
    fun clearPrinterChoices() { prefs.edit().clear().apply() }

    private inline fun <reified E : Enum<E>> enumOf(key: String, default: E): E =
        runCatching { enumValueOf<E>(prefs.getString(key, default.name)!!) }.getOrDefault(default)

    fun load(): PrintSettings = PrintSettings(
        paper = Paper.fromId(prefs.getString("paper", null)),
        orientation = enumOf("orientation", Orientation.AUTO),
        color = enumOf("color", ColorMode.COLOR),
        qualityId = prefs.getString("quality_id", "Normal") ?: "Normal",
        mediaId = prefs.getString("media_id", "Plain") ?: "Plain",
        scaling = enumOf("scaling", Scaling.FIT),
        pagesPerSheet = prefs.getInt("nup", 1),
        copies = 1,
        extraMarginPt = prefs.getFloat("margin", 0f),
        brightness = prefs.getInt("brightness", 0),
        contrast = prefs.getInt("contrast", 0),
        mirror = prefs.getBoolean("mirror", false),
    )

    /**
     * The settings last used on printer [printerId] (paper, paper type, quality, color, duplex, borderless, …), or null if that printer has none
     * yet.
     */
    fun loadFor(printerId: String?): PrintSettings? {
        if (printerId.isNullOrBlank() || !prefs.getBoolean(pk(printerId, "has"), false)) return null
        fun <E : Enum<E>> e(key: String, default: E, values: Array<E>): E =
            values.firstOrNull { it.name == prefs.getString(pk(printerId, key), null) } ?: default
        return PrintSettings(
            paper = Paper.fromId(prefs.getString(pk(printerId, "paper"), null)),
            orientation = e("orientation", Orientation.AUTO, Orientation.values()),
            color = e("color", ColorMode.COLOR, ColorMode.values()),
            qualityId = prefs.getString(pk(printerId, "quality_id"), null) ?: "Normal",
            mediaId = prefs.getString(pk(printerId, "media_id"), null) ?: "Plain",
            scaling = e("scaling", Scaling.FIT, Scaling.values()),
            pagesPerSheet = prefs.getInt(pk(printerId, "nup"), 1),
            copies = 1,
            extraMarginPt = prefs.getFloat(pk(printerId, "margin"), 0f),
            brightness = prefs.getInt(pk(printerId, "brightness"), 0),
            contrast = prefs.getInt(pk(printerId, "contrast"), 0),
            mirror = prefs.getBoolean(pk(printerId, "mirror"), false),
            duplex = e("duplex", DuplexMode.NONE, DuplexMode.values()),
            borderless = prefs.getBoolean(pk(printerId, "borderless"), false),
        )
    }

    /** Remembers [s] for printer [printerId]; the caller passes settings already fitted to that printer ([PrintSettings.normalized]). */
    fun saveFor(printerId: String?, s: PrintSettings) {
        if (printerId.isNullOrBlank()) return
        prefs.edit()
            .putBoolean(pk(printerId, "has"), true)
            .putString(pk(printerId, "paper"), s.paper.id)
            .putString(pk(printerId, "orientation"), s.orientation.name)
            .putString(pk(printerId, "color"), s.color.name)
            .putString(pk(printerId, "quality_id"), s.qualityId)
            .putString(pk(printerId, "media_id"), s.mediaId)
            .putString(pk(printerId, "scaling"), s.scaling.name)
            .putInt(pk(printerId, "nup"), s.pagesPerSheet)
            .putFloat(pk(printerId, "margin"), s.extraMarginPt)
            .putInt(pk(printerId, "brightness"), s.brightness)
            .putInt(pk(printerId, "contrast"), s.contrast)
            .putBoolean(pk(printerId, "mirror"), s.mirror)
            .putString(pk(printerId, "duplex"), s.duplex.name)
            .putBoolean(pk(printerId, "borderless"), s.borderless)
            .apply()
    }

    private fun pk(printerId: String, key: String) = "p/$printerId/$key"

    fun save(s: PrintSettings) {
        prefs.edit()
            .putString("paper", s.paper.id)
            .putString("orientation", s.orientation.name)
            .putString("color", s.color.name)
            .putString("quality_id", s.qualityId)
            .putString("media_id", s.mediaId)
            .putString("scaling", s.scaling.name)
            .putInt("nup", s.pagesPerSheet)
            .putFloat("margin", s.extraMarginPt)
            .putInt("brightness", s.brightness)
            .putInt("contrast", s.contrast)
            .putBoolean("mirror", s.mirror)
            .apply()
    }

    /** Id of the printer the user picked ("usb", "net:host:port"); null = automatic. */
    var selectedPrinter: String?
        get() = prefs.getString("selected_printer", null)
        set(v) { prefs.edit().putString("selected_printer", v).apply() }

    /** Profile id of the last printer that was connected, so the settings screen can show its options offline. */
    var lastProfileId: String?
        get() = prefs.getString("last_profile", null)
        set(v) { prefs.edit().putString("last_profile", v).apply() }
}
