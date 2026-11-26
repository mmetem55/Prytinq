package com.mmetem55.prytinq

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** User-facing app preferences (appearance, discovery). */
object AppPrefs {
    private const val FILE = "prytinq_prefs"
    private var prefs: android.content.SharedPreferences? = null

    private val _theme = MutableStateFlow(ThemeMode.SYSTEM)
    private val _dynamic = MutableStateFlow(true)
    private val _autoDiscovery = MutableStateFlow(true)
    private val _inkAlerts = MutableStateFlow(true)
    private val _defaultPaper = MutableStateFlow("")
    private val _keepAwake = MutableStateFlow(true)
    val theme: StateFlow<ThemeMode> get() = _theme
    val dynamicColor: StateFlow<Boolean> get() = _dynamic
    val autoDiscovery: StateFlow<Boolean> get() = _autoDiscovery
    val inkAlerts: StateFlow<Boolean> get() = _inkAlerts

    /** Paper id used for printers that have no saved choice yet; empty = last used. */
    val defaultPaper: StateFlow<String> get() = _defaultPaper
    val keepAwake: StateFlow<Boolean> get() = _keepAwake

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs = p
        _theme.value = runCatching { ThemeMode.valueOf(p.getString("theme", "SYSTEM")!!) }.getOrDefault(ThemeMode.SYSTEM)
        _dynamic.value = p.getBoolean("dynamic", true)
        _autoDiscovery.value = p.getBoolean("auto_discovery", true)
        _inkAlerts.value = p.getBoolean("ink_alerts", true)
        _defaultPaper.value = p.getString("default_paper", "").orEmpty()
        _keepAwake.value = p.getBoolean("keep_awake", true)
    }

    fun setTheme(m: ThemeMode) { _theme.value = m; prefs?.edit()?.putString("theme", m.name)?.apply() }
    fun setDynamicColor(on: Boolean) { _dynamic.value = on; prefs?.edit()?.putBoolean("dynamic", on)?.apply() }
    fun setDefaultPaper(id: String) { _defaultPaper.value = id; prefs?.edit()?.putString("default_paper", id)?.apply() }
    fun setKeepAwake(on: Boolean) { _keepAwake.value = on; prefs?.edit()?.putBoolean("keep_awake", on)?.apply() }
    fun resetAppearance() { setTheme(ThemeMode.SYSTEM); setDynamicColor(true) }
    fun setInkAlerts(on: Boolean) { _inkAlerts.value = on; prefs?.edit()?.putBoolean("ink_alerts", on)?.apply() }
    fun setAutoDiscovery(on: Boolean) { _autoDiscovery.value = on; prefs?.edit()?.putBoolean("auto_discovery", on)?.apply() }
}
