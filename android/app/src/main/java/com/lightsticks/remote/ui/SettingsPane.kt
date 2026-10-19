package com.lightsticks.remote.ui

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.lightsticks.remote.R
import com.lightsticks.remote.settings.AppSettings
import com.lightsticks.remote.settings.Language
import com.lightsticks.remote.settings.ThemeMode

class SettingsActions(
    val setLanguage: (Language) -> Unit,
    val setTheme: (ThemeMode) -> Unit,
    val setDynamicColor: (Boolean) -> Unit,
)

@StringRes
private fun Language.label(): Int = when (this) {
    Language.SYSTEM -> R.string.settings_language_system
    Language.EN -> R.string.settings_language_en
    Language.RU -> R.string.settings_language_ru
}

@StringRes
private fun ThemeMode.label(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.settings_theme_system
    ThemeMode.LIGHT -> R.string.settings_theme_light
    ThemeMode.DARK -> R.string.settings_theme_dark
}

@Composable
fun SettingsPane(settings: AppSettings, actions: SettingsActions, modifier: Modifier = Modifier) {
    Column(
        modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Choice(R.string.settings_language, Language.entries, settings.language, { it.label() }, actions.setLanguage)
        Choice(R.string.settings_theme, ThemeMode.entries, settings.theme, { it.label() }, actions.setTheme)
        // Wallpaper colors exist on Android 12+ only.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            DynamicColorRow(settings.dynamicColor, actions.setDynamicColor)
        }
    }
}

@Composable
private fun <T> Choice(@StringRes title: Int, options: List<T>, selected: T, label: (T) -> Int, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, option ->
                SegmentedButton(
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                ) { Text(stringResource(label(option)), maxLines = 1) }
            }
        }
    }
}

@Composable
private fun DynamicColorRow(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = on, onValueChange = onChange, role = Role.Switch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_dynamic_color), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.settings_dynamic_color_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // The row handles the click, so the switch reads as one control.
        Switch(checked = on, onCheckedChange = null)
    }
}
