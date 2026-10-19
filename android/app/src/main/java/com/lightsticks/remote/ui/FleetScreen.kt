package com.lightsticks.remote.ui

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lightsticks.remote.FleetController
import com.lightsticks.remote.FleetState
import com.lightsticks.remote.PaletteMode
import com.lightsticks.remote.PaletteState
import com.lightsticks.remote.R
import com.lightsticks.remote.RADIO_PERMISSIONS
import com.lightsticks.remote.RadioFailure
import com.lightsticks.remote.RadioState
import com.lightsticks.remote.RemoteViewModel
import com.lightsticks.remote.Selection
import com.lightsticks.remote.color.PaletteColor
import com.lightsticks.remote.fleet.LagReason
import com.lightsticks.remote.fleet.LinkStatus
import com.lightsticks.remote.fleet.Stick
import com.lightsticks.remote.hasRadioPermissions
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Model
import com.lightsticks.remote.preset.Preset
import com.lightsticks.remote.preset.PresetStore
import com.lightsticks.remote.settings.AppSettings
import com.lightsticks.remote.settings.SettingsStore

@Composable
fun LightSticksApp(controller: FleetController, presets: PresetStore, settings: SettingsStore) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasRadioPermissions(context)) }
    var locationOff by remember { mutableStateOf(scanNeedsLocation(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { granted = hasRadioPermissions(context) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { locationOff = scanNeedsLocation(context) }
    LaunchedEffect(granted) { controller.setPermitted(granted) }

    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasRadioPermissions(context)
    }

    if (!granted) {
        PermissionScreen { request.launch(RADIO_PERMISSIONS) }
    } else {
        RemoteScreen(viewModel { RemoteViewModel(controller, presets) }, controller, settings, locationOff)
    }
}

/** Android 8–11 returns no BLE scan results while location is off. */
private fun scanNeedsLocation(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return false
    val lm = context.getSystemService(LocationManager::class.java) ?: return false
    return !LocationManagerCompat.isLocationEnabled(lm)
}

@Composable
private fun PermissionScreen(onRequest: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.permission_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.permission_text),
            Modifier.padding(vertical = 16.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = onRequest) { Text(stringResource(R.string.permission_grant)) }
    }
}

@Composable
private fun RemoteScreen(vm: RemoteViewModel, controller: FleetController, settingsStore: SettingsStore, locationOff: Boolean) {
    val fleet by vm.fleet.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val palette by vm.palette.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    var details by rememberSaveable { mutableStateOf<Long?>(null) }
    val actions = remember(vm, controller) {
        RemoteActions(
            toggle = vm::toggle,
            toggleAll = vm::toggleAll,
            resolveConflicts = controller::resolveConflicts,
            change = vm::change,
            setMode = vm::setMode,
            details = { details = it.value },
            locate = controller::locate,
        )
    }
    // Keyed on the resources: a new preset is named in the language picked now.
    val resources = LocalResources.current
    val presetActions = remember(vm, resources) {
        PresetActions(
            save = { vm.savePreset { n -> resources.getString(R.string.preset_default_name, n) } },
            recall = vm::recall,
            rename = vm::renamePreset,
            delete = vm::deletePreset,
        )
    }
    val settingsActions = remember(settingsStore) {
        SettingsActions(settingsStore::setLanguage, settingsStore::setTheme, settingsStore::setDynamicColor)
    }
    RemoteContent(fleet, selection, palette, locationOff, actions, presets, presetActions, settings, settingsActions)

    val stick = details?.let { mac -> fleet.sticks.firstOrNull { it.mac == Mac(mac) } }
    if (stick != null) {
        StickSheet(stick, fleet.now, controller, onRemove = vm::remove, onDismiss = { details = null })
    }
}

class RemoteActions(
    val toggle: (Mac) -> Unit,
    val toggleAll: () -> Unit,
    val resolveConflicts: () -> Unit,
    val change: (PaletteColor, Int?) -> Unit,
    val setMode: (PaletteMode) -> Unit,
    val details: (Mac) -> Unit,
    /** Hold to locate: true on press, false on release. */
    val locate: (Mac, Boolean) -> Unit,
)

/** Sticks, presets or settings on top, the command palette below (side by side in landscape). No app bar. */
@Composable
fun RemoteContent(
    fleet: FleetState,
    selection: Selection,
    palette: PaletteState,
    locationOff: Boolean,
    actions: RemoteActions,
    presets: List<Preset>,
    presetActions: PresetActions,
    settings: AppSettings,
    settingsActions: SettingsActions,
    initialTab: TopTab = TopTab.STICKS,
) {
    val selectedCount = if (selection.all) fleet.sticks.size else fleet.sticks.count { it.mac in selection.macs }
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                // Edge to edge: keep clear of the system bars, cutouts and the keyboard.
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            val sticks = @Composable { m: Modifier ->
                TopPane(
                    initialTab,
                    sticks = { StickPane(fleet, selection, locationOff, actions, it) },
                    presets = { PresetPane(presets, fleet.sticks, presetActions, it) },
                    settings = { SettingsPane(settings, settingsActions, it) },
                    modifier = m,
                )
            }
            val commands = @Composable { m: Modifier ->
                Surface(m, tonalElevation = 2.dp) {
                    CommandPalette(palette, selection, selectedCount, actions.change, actions.setMode)
                }
            }
            if (maxWidth > maxHeight) {
                Row {
                    sticks(Modifier.weight(1f))
                    VerticalDivider()
                    commands(Modifier.weight(1f))
                }
            } else {
                Column {
                    sticks(Modifier.weight(1f))
                    HorizontalDivider()
                    commands(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun StickPane(
    fleet: FleetState,
    selection: Selection,
    locationOff: Boolean,
    actions: RemoteActions,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Summary(fleet.sticks, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (hasRadioProblem(fleet.radio)) {
                item { RadioBanner(fleet.radio) }
            }
            if (locationOff) {
                item { LocationBanner() }
            }
            val conflicts = fleet.sticks.count { it.conflict }
            if (conflicts > 0) {
                item { ConflictBanner(conflicts, actions.resolveConflicts) }
            }
            item(key = "all") { AllSticksRow(fleet.sticks, selection, actions.toggleAll) }
            if (fleet.sticks.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.sticks_empty),
                        Modifier.padding(vertical = 24.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(fleet.sticks, key = { it.mac.value }) { stick ->
                StickRow(
                    stick,
                    fleet.now,
                    selected = selection.contains(stick.mac),
                    onToggle = { actions.toggle(stick.mac) },
                    onDetails = { actions.details(stick.mac) },
                    onLocate = { actions.locate(stick.mac, it) },
                )
            }
        }
    }
}

/** Select-all row on top of the list: checked means every stick, including ones found later. */
@Composable
private fun AllSticksRow(sticks: List<Stick>, selection: Selection, onToggle: () -> Unit) {
    val state = when {
        selection.all -> ToggleableState.On
        sticks.any { it.mac in selection.macs } -> ToggleableState.Indeterminate
        else -> ToggleableState.Off
    }
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TriStateCheckbox(state = state, onClick = onToggle)
            Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(stringResource(R.string.all_sticks), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.all_sticks_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider()
    }
}

/** Radio trouble worth a banner. */
private fun hasRadioProblem(radio: RadioState): Boolean = when (radio) {
    RadioState.BluetoothOff, is RadioState.Failed -> true
    is RadioState.Running -> radio.slots == 0
    RadioState.Idle, RadioState.Starting -> false
}

@Composable
private fun radioProblemText(radio: RadioState): String = when (radio) {
    RadioState.BluetoothOff -> stringResource(R.string.radio_bluetooth_off)
    is RadioState.Failed -> when (radio.failure) {
        RadioFailure.NO_BLE -> stringResource(R.string.radio_no_ble)
        RadioFailure.SCANNER_UNAVAILABLE -> stringResource(R.string.radio_scanner_unavailable)
        RadioFailure.SCAN_FAILED -> stringResource(R.string.radio_scan_failed, radio.detail.orEmpty())
        RadioFailure.ERROR -> stringResource(R.string.radio_error, radio.detail.orEmpty())
    }
    else -> stringResource(R.string.radio_no_advertising)
}

@Composable
private fun RadioBanner(radio: RadioState) {
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    Banner(radioProblemText(radio)) {
        if (radio is RadioState.BluetoothOff) {
            TextButton(onClick = { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }) {
                Text(stringResource(R.string.action_turn_on))
            }
        }
    }
}

@Composable
private fun LocationBanner() {
    val context = LocalContext.current
    Banner(stringResource(R.string.location_off)) {
        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) {
            Text(stringResource(R.string.action_turn_on))
        }
    }
}

@Composable
private fun ConflictBanner(count: Int, onResolve: () -> Unit) {
    Banner(pluralStringResource(R.plurals.conflict_banner, count, count)) {
        TextButton(onClick = onResolve) { Text(stringResource(R.string.conflict_resolve)) }
    }
}

@Composable
private fun Banner(text: String, action: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            action()
        }
    }
}

@Composable
private fun Summary(sticks: List<Stick>, modifier: Modifier = Modifier) {
    val online = sticks.count { it.link.status == LinkStatus.RESPONSIVE }
    val lagging = sticks.count { it.link.status == LinkStatus.LAGGING }
    val bailed = sticks.count { it.bailed }
    val pending = sticks.count { it.pending }
    Text(
        stringResource(R.string.summary, sticks.size, online, lagging, bailed, pending),
        modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Tap selects, long press opens the stick's card. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickRow(
    stick: Stick,
    now: Long,
    selected: Boolean,
    onToggle: () -> Unit,
    onDetails: () -> Unit,
    onLocate: (Boolean) -> Unit,
) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onToggle, onLongClick = onDetails),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = selected, onCheckedChange = { onToggle() })
            StickSwatch(stick, size = 32)
            Column(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(stickTitle(stick), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        stringResource(R.string.stick_id, stick.id).takeIf { stick.label != null },
                        if (stick.conflict) stringResource(R.string.stick_id_conflict) else null,
                        deliveryText(stick) ?: statusText(stick, now),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        stick.conflict -> MaterialTheme.colorScheme.error
                        stick.unconfirmed -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            LocateButton(enabled = !stick.bailed, onLocate = onLocate, modifier = Modifier.padding(end = 12.dp))
            // Fixed width keeps the locate buttons in one column whatever the battery text.
            Column(Modifier.widthIn(min = 40.dp), horizontalAlignment = Alignment.End) {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(stick.link.status.color(), CircleShape),
                )
                Spacer(Modifier.size(4.dp))
                Text(
                    batteryText(stick),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (stick.lowBattery) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider()
    }
}

/**
 * Hold to find the stick: it shows a random color until released. Takes
 * the whole gesture, so the row under it neither toggles nor scrolls.
 */
@Composable
fun LocateButton(enabled: Boolean, onLocate: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    var held by remember { mutableStateOf(false) }
    // The lambda is new on every recomposition; restarting the gesture would end the hold.
    val locate by rememberUpdatedState(onLocate)
    val gesture = if (!enabled) Modifier else Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown().consume()
            held = true
            locate(true)
            try {
                do {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            } finally {
                held = false
                locate(false)
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.then(gesture),
        shape = RoundedCornerShape(50),
        color = if (held) colors.primary else colors.surface,
        contentColor = when {
            held -> colors.onPrimary
            enabled -> colors.primary
            else -> colors.onSurface.copy(alpha = 0.38f)
        },
        border = BorderStroke(1.dp, if (enabled) colors.outline else colors.outlineVariant),
    ) {
        Text(stringResource(R.string.locate), Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** Current color inside, target color as a ring while it is not confirmed. */
@Composable
fun StickSwatch(stick: Stick, size: Int = 40) {
    val ring = stick.desired?.takeIf { stick.colorPending }
    Box(
        Modifier
            .size(size.dp)
            .border(
                width = if (ring != null) 4.dp else 1.dp,
                color = ring?.toColor() ?: MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape,
            )
            .padding(if (ring != null) 6.dp else 1.dp)
            .background(stick.color.toColor(), CircleShape),
    )
}

@Composable
fun stickTitle(stick: Stick): String = stick.label ?: stringResource(R.string.stick_title, stick.id)

@Composable
fun modelName(model: Int): String = when (model) {
    Model.METER -> stringResource(R.string.model_meter)
    Model.HALF -> stringResource(R.string.model_half)
    else -> stringResource(R.string.model_other, model)
}

@Composable
fun statusText(stick: Stick, now: Long): String {
    val seen = stick.lastSeen
    return when (stick.link.status) {
        LinkStatus.RESPONSIVE -> stringResource(R.string.status_online)
        LinkStatus.LAGGING -> when (stick.link.reason) {
            LagReason.NOT_APPLYING -> stringResource(R.string.status_not_applying)
            else -> stringResource(R.string.status_losing_pings)
        }
        LinkStatus.BAILED ->
            if (seen == null) {
                stringResource(R.string.status_never_seen)
            } else {
                stringResource(R.string.status_lost, ((now - seen).coerceAtLeast(0) / 1000).toInt())
            }
    }
}

@Composable
fun deliveryText(stick: Stick): String? = when {
    stick.idPending -> stringResource(R.string.delivery_id)
    stick.colorPending && stick.bailed -> stringResource(R.string.delivery_queued)
    stick.colorPending -> stringResource(R.string.delivery_sending)
    else -> null
}

@Composable
fun batteryText(stick: Stick): String =
    stick.battery?.let { stringResource(R.string.battery_percent, it) } ?: stringResource(R.string.battery_unknown)

@Composable
fun Mono(text: String) = Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
