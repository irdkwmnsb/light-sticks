package com.lightsticks.remote.settings

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The app's language; [SYSTEM] follows the phone. */
enum class Language(val tag: String?) {
    SYSTEM(null),
    EN("en"),
    RU("ru"),
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    ;

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}

data class AppSettings(
    val language: Language = Language.SYSTEM,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /** Material You colors from the wallpaper, Android 12+. */
    val dynamicColor: Boolean = true,
)

/** App settings in shared preferences. Read once at start, written on each change. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun setLanguage(language: Language) = update(_settings.value.copy(language = language))

    fun setTheme(theme: ThemeMode) = update(_settings.value.copy(theme = theme))

    fun setDynamicColor(on: Boolean) = update(_settings.value.copy(dynamicColor = on))

    private fun update(s: AppSettings) {
        _settings.value = s
        prefs.edit {
            putString(KEY_LANGUAGE, s.language.name)
            putString(KEY_THEME, s.theme.name)
            putBoolean(KEY_DYNAMIC_COLOR, s.dynamicColor)
        }
    }

    private fun load(): AppSettings {
        val default = AppSettings()
        return AppSettings(
            language = enumOrNull<Language>(prefs.getString(KEY_LANGUAGE, null)) ?: default.language,
            theme = enumOrNull<ThemeMode>(prefs.getString(KEY_THEME, null)) ?: default.theme,
            dynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, default.dynamicColor),
        )
    }

    private companion object {
        const val KEY_LANGUAGE = "language"
        const val KEY_THEME = "theme"
        const val KEY_DYNAMIC_COLOR = "dynamic_color"
    }
}

/** A value saved by an older build may be gone: fall back to the default. */
private inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? = enumValues<T>().firstOrNull { it.name == name }
