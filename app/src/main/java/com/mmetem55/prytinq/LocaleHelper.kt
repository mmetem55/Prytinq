package com.mmetem55.prytinq

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/** In-app language choice. Android 13+ uses the system per-app language; older versions wrap the context with the saved tag. */
object LocaleHelper {
    /** Language tag and its name in that language; keep in sync with res/xml/locales_config.xml. */
    val languages: List<Pair<String, String>> = listOf(
        "en" to "English", "tr" to "Türkçe", "es" to "Español", "de" to "Deutsch", "fr" to "Français", "pt" to "Português",
        "nl" to "Nederlands", "pl" to "Polski", "uk" to "Українська", "ru" to "Русский", "ar" to "العربية", "hi" to "हिन्दी",
        "id" to "Bahasa Indonesia", "vi" to "Tiếng Việt", "zh-CN" to "简体中文", "ja" to "日本語", "ko" to "한국어",
    )

    private const val FILE = "prytinq_locale"

    /** The chosen tag, or "" for "follow the system". */
    fun saved(context: Context): String =
        if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java)?.applicationLocales?.toLanguageTags().orEmpty().split(',').firstOrNull().orEmpty()
        else context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("tag", "").orEmpty()

    /** Applies [tag] ("" = system). On Android 12 and older the caller must recreate its activity. */
    fun set(context: Context, tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java)?.applicationLocales = if (tag.isBlank()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        } else {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("tag", tag).apply()
        }
    }

    /** Context with the saved language applied; a no-op on Android 13+ where the system does it. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = base.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("tag", "").orEmpty()
        if (tag.isBlank()) return base
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(locale))
        return base.createConfigurationContext(config)
    }
}
