package com.lightsticks.remote.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.lightsticks.remote.fleet.LinkStatus
import com.lightsticks.remote.lsbp.Rgb
import com.lightsticks.remote.settings.Language
import com.lightsticks.remote.settings.ThemeMode
import java.util.Locale

@Composable
fun LightSticksTheme(
    theme: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val dark = theme.isDark(isSystemInDarkTheme())
    val context = LocalContext.current
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private val LocalLanguage = staticCompositionLocalOf { Language.SYSTEM }

/**
 * Resources in [language] for everything inside, without recreating the
 * activity. The context stays the activity underneath, so starting
 * activities and permission requests work as before. Dialogs and sheets
 * do not inherit it: see [Relocalized].
 */
@Composable
fun Localized(language: Language, content: @Composable () -> Unit) {
    val base = LocalContext.current
    val baseConfig = LocalConfiguration.current
    // Provided even for SYSTEM: the composition keeps its shape, and its state, across a switch.
    val config = remember(baseConfig, language) {
        val tag = language.tag ?: return@remember baseConfig
        Configuration(baseConfig).apply { setLocale(Locale.forLanguageTag(tag)) }
    }
    val context = remember(base, config) {
        if (config === baseConfig) base else LocalizedContext(base, base.createConfigurationContext(config).resources)
    }
    CompositionLocalProvider(
        LocalLanguage provides language,
        LocalContext provides context,
        LocalConfiguration provides config,
        content = content,
    )
}

/**
 * The content of a dialog or a sheet: their window provides its own context
 * and configuration, in the system language. This brings the app's back.
 */
@Composable
fun Relocalized(content: @Composable () -> Unit) = Localized(LocalLanguage.current, content)

private class LocalizedContext(base: Context, private val res: Resources) : ContextWrapper(base) {
    override fun getResources(): Resources = res
}

fun Rgb.toColor(): Color = Color(r, g, b)

val StatusGreen = Color(0xFF2E9E4F)
val StatusAmber = Color(0xFFE0A100)
val StatusGray = Color(0xFF8A8A8A)

fun LinkStatus.color(): Color = when (this) {
    LinkStatus.RESPONSIVE -> StatusGreen
    LinkStatus.LAGGING -> StatusAmber
    LinkStatus.BAILED -> StatusGray
}
