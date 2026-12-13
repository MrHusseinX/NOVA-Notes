package cc.loc.hussein.notes

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** In-app language selection without AppCompat: wraps each Activity's context. */
object LocaleHelper {

    const val LANG_SYSTEM = "system"
    const val LANG_EN = "en"
    const val LANG_FA = "fa"
    const val LANG_AR = "ar"

    private const val PREFS = "settings"
    private const val KEY_LANGUAGE = "language"

    fun language(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LANGUAGE, LANG_SYSTEM) ?: LANG_SYSTEM

    fun setLanguage(context: Context, language: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LANGUAGE, language).apply()
    }

    fun wrap(context: Context): Context {
        val lang = language(context)
        if (lang == LANG_SYSTEM) return context
        val locale = Locale(lang)
        Locale.setDefault(locale)
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return context.createConfigurationContext(config)
    }
}
