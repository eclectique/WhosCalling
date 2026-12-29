package ua.antispam.whocalls

import android.content.Context
import android.content.res.Configuration

/**
 * Applies the language (Ukrainian / English) and the theme (system / light / dark) chosen in the app.
 * With both on "system" the context is returned untouched, so the phone's own settings (or Android 13+
 * per-app language) decide. Screens and the on-call card are built from a context wrapped here; the theme
 * works by overriding the night-mode bit of the configuration, which picks the matching `values-night` resources.
 */
object AppConfig {
    fun wrap(base: Context): Context {
        val locale = AppPrefs.appLocale(base)
        val theme = AppPrefs.themeMode(base)
        if (locale == null && theme == AppPrefs.THEME_SYSTEM) return base

        val config = Configuration(base.resources.configuration)
        if (locale != null) config.setLocale(locale)
        val night = when (theme) {
            AppPrefs.THEME_DARK -> Configuration.UI_MODE_NIGHT_YES
            AppPrefs.THEME_LIGHT -> Configuration.UI_MODE_NIGHT_NO
            else -> config.uiMode and Configuration.UI_MODE_NIGHT_MASK
        }
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        return base.createConfigurationContext(config)
    }
}
