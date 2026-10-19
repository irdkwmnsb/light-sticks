package com.lightsticks.remote

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lightsticks.remote.color.PaletteColor
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Rgb
import com.lightsticks.remote.preset.Preset
import com.lightsticks.remote.preset.PresetStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Palette changes go out at most this often: the first at once, the last always. */
const val SEND_THROTTLE_MS = 100L

/** Who gets the palette's color: every stick (one broadcast record), or the chosen ones. */
data class Selection(val all: Boolean = false, val macs: Set<Mac> = emptySet()) {
    val isEmpty: Boolean get() = !all && macs.isEmpty()

    fun contains(mac: Mac): Boolean = all || mac in macs
}

enum class PaletteMode(@StringRes val title: Int) {
    PRESETS(R.string.palette_colors),
    CCT(R.string.palette_cct),
    WHEEL(R.string.palette_wheel),
    RGB(R.string.palette_rgb),
    HSV(R.string.palette_hsv),
}

data class PaletteState(
    val color: PaletteColor = PaletteColor(),
    val mode: PaletteMode = PaletteMode.PRESETS,
    val kelvin: Int = 4_000,
)

/** The selection, the command palette and the presets, on top of [FleetController]. */
class RemoteViewModel(private val controller: FleetController, private val store: PresetStore) : ViewModel() {
    val fleet = controller.state
    val presets = store.presets

    private val _selection = MutableStateFlow(Selection())
    val selection: StateFlow<Selection> = _selection.asStateFlow()

    private val _palette = MutableStateFlow(PaletteState())
    val palette: StateFlow<PaletteState> = _palette.asStateFlow()

    private val throttler = Throttler(viewModelScope, SEND_THROTTLE_MS)

    fun toggle(mac: Mac) {
        val s = _selection.value
        val macs = when {
            // Unticking one stick out of "all" keeps the rest ticked.
            s.all -> fleet.value.sticks.map { it.mac }.toSet() - mac
            mac in s.macs -> s.macs - mac
            else -> s.macs + mac
        }
        _selection.value = Selection(macs = macs)
        // One stick chosen: the palette shows its color, nothing is sent.
        macs.singleOrNull()?.let { only ->
            val stick = fleet.value.sticks.firstOrNull { it.mac == only } ?: return@let
            val rgb = stick.desired ?: stick.color
            _palette.value = _palette.value.copy(color = _palette.value.color.withRgb(rgb))
        }
    }

    fun toggleAll() {
        _selection.value = if (_selection.value.all) Selection() else Selection(all = true)
    }

    fun setMode(mode: PaletteMode) {
        _palette.value = _palette.value.copy(mode = mode)
    }

    /** A change in the palette: shown at once, sent at most every [SEND_THROTTLE_MS]. */
    fun change(color: PaletteColor, kelvin: Int? = null) {
        val p = _palette.value
        _palette.value = p.copy(color = color, kelvin = kelvin ?: p.kelvin)
        send(color.rgb, _selection.value)
    }

    fun remove(mac: Mac) {
        controller.remove(mac)
        _selection.value = _selection.value.let { it.copy(macs = it.macs - mac) }
    }

    /** Saves what every stick of the roster shows or is getting now; [name] words "Preset N". */
    fun savePreset(name: (Int) -> String) {
        store.save(fleet.value.sticks, name)
    }

    /** Sends the preset at once; a palette change still waiting to go out is dropped. */
    fun recall(preset: Preset) {
        throttler.cancel()
        controller.setColors(preset.colors)
    }

    fun renamePreset(id: Long, name: String) = store.rename(id, name)

    fun deletePreset(id: Long) = store.delete(id)

    private fun send(color: Rgb, target: Selection) {
        if (target.isEmpty) return
        throttler.submit {
            if (target.all) controller.setAllColor(color) else controller.setColors(target.macs, color)
        }
    }
}
