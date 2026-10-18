package com.lightsticks.remote.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.lightsticks.remote.fleet.LinkStatus
import com.lightsticks.remote.lsbp.Rgb

@Composable
fun LightSticksTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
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
