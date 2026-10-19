package com.lightsticks.remote.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lightsticks.remote.R
import com.lightsticks.remote.fleet.Stick
import com.lightsticks.remote.lsbp.Rgb
import com.lightsticks.remote.preset.Preset

/** Color dots shown per preset; the rest is a "+N". */
private const val MAX_SWATCHES = 10

enum class TopTab(@StringRes val title: Int) {
    STICKS(R.string.tab_sticks),
    PRESETS(R.string.tab_presets),
    SETTINGS(R.string.tab_settings),
}

class PresetActions(
    val save: () -> Unit,
    val recall: (Preset) -> Unit,
    val rename: (id: Long, name: String) -> Unit,
    val delete: (id: Long) -> Unit,
)

/** The top half of the remote: the sticks, the presets or the settings. */
@Composable
fun TopPane(
    initialTab: TopTab,
    sticks: @Composable (Modifier) -> Unit,
    presets: @Composable (Modifier) -> Unit,
    settings: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    Column(modifier) {
        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            for (t in TopTab.entries) {
                Tab(selected = t == tab, onClick = { tab = t }, text = { Text(stringResource(t.title), maxLines = 1) })
            }
        }
        val content = Modifier.weight(1f)
        when (tab) {
            TopTab.STICKS -> sticks(content)
            TopTab.PRESETS -> presets(content)
            TopTab.SETTINGS -> settings(content)
        }
    }
}

/** "Save" captures every stick's color; each preset is recalled by its button, long press edits it. */
@Composable
fun PresetPane(presets: List<Preset>, sticks: List<Stick>, actions: PresetActions, modifier: Modifier = Modifier) {
    var editing by remember { mutableStateOf<Long?>(null) }
    val list = rememberLazyListState()
    // A new preset goes to the end: bring it into view.
    var shown by remember { mutableStateOf(presets.size) }
    LaunchedEffect(presets.size) {
        if (presets.size > shown) list.animateScrollToItem(presets.lastIndex)
        shown = presets.size
    }

    Column(modifier) {
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(if (sticks.isEmpty()) R.string.presets_nothing_to_save else R.string.presets_hint),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = actions.save, enabled = sticks.isNotEmpty()) { Text(stringResource(R.string.action_save)) }
        }
        LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
            if (presets.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.presets_empty),
                        Modifier.padding(vertical = 24.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            val known = sticks.mapTo(HashSet()) { it.mac }
            items(presets, key = { it.id }) { preset ->
                PresetRow(
                    preset,
                    missing = preset.colors.keys.count { it !in known },
                    onRecall = { actions.recall(preset) },
                    onEdit = { editing = preset.id },
                )
            }
        }
    }

    val preset = editing?.let { id -> presets.firstOrNull { it.id == id } }
    if (preset != null) {
        PresetDialog(
            preset,
            onRename = { actions.rename(preset.id, it) },
            onDelete = { actions.delete(preset.id) },
            onDismiss = { editing = null },
        )
    }
}

/** Only the button recalls: a stray tap while scrolling must not repaint the stage. */
@Composable
private fun PresetRow(preset: Preset, missing: Int, onRecall: () -> Unit, onEdit: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .pointerInput(onEdit) {
                    detectTapGestures(onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onEdit()
                    })
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(preset.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Swatches(preset.swatches)
                val n = preset.colors.size
                Text(
                    listOfNotNull(
                        pluralStringResource(R.plurals.preset_sticks, n, n),
                        stringResource(R.string.preset_missing, missing).takeIf { missing > 0 },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = onRecall, modifier = Modifier.padding(start = 12.dp)) { Text(stringResource(R.string.preset_apply)) }
        }
        HorizontalDivider()
    }
}

@Composable
private fun Swatches(colors: List<Rgb>) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        for (c in colors.take(MAX_SWATCHES)) {
            Box(
                Modifier
                    .size(16.dp)
                    // The outline keeps black (off) and white dots visible on any surface.
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .padding(1.dp)
                    .background(c.toColor(), CircleShape),
            )
        }
        if (colors.size > MAX_SWATCHES) {
            Text(
                "+${colors.size - MAX_SWATCHES}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The slots run in the dialog's own window: each one re-applies the app's language. */
@Composable
internal fun PresetDialog(preset: Preset, onRename: (String) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var name by remember(preset.id) { mutableStateOf(preset.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Relocalized { Text(stringResource(R.string.preset_dialog_title)) } },
        text = {
            Relocalized {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Swatches(preset.swatches)
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.field_name)) },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onRename(name)
                    onDismiss()
                },
                enabled = name.isNotBlank() && name.trim() != preset.name,
            ) { Relocalized { Text(stringResource(R.string.action_save)) } }
        },
        dismissButton = {
            Relocalized {
                Row {
                    TextButton(
                        onClick = {
                            onDelete()
                            onDismiss()
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(R.string.action_delete)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                }
            }
        },
    )
}
