package com.lightsticks.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lightsticks.remote.PaletteMode
import com.lightsticks.remote.PaletteState
import com.lightsticks.remote.R
import com.lightsticks.remote.Selection
import com.lightsticks.remote.color.KELVIN_MAX
import com.lightsticks.remote.color.KELVIN_MIN
import com.lightsticks.remote.color.PaletteColor
import com.lightsticks.remote.color.brightnessToSlider
import com.lightsticks.remote.color.hsvToRgb
import com.lightsticks.remote.color.kelvinToRgb
import com.lightsticks.remote.color.sliderToBrightness
import com.lightsticks.remote.lsbp.Rgb
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Tints for the presets tab; brightness comes from the slider. */
val PRESETS = listOf(
    Rgb(255, 255, 255),
    Rgb(255, 180, 107), // warm white
    Rgb(255, 0, 0),
    Rgb(255, 96, 0),
    Rgb(255, 200, 0),
    Rgb(120, 255, 0),
    Rgb(0, 255, 0),
    Rgb(0, 255, 200),
    Rgb(0, 160, 255),
    Rgb(0, 0, 255),
    Rgb(140, 0, 255),
    Rgb(255, 0, 140),
)

private val CCT_MARKS = listOf(1_800, 2_700, 4_000, 5_000, 6_500)

/**
 * Bottom half of the screen. Every change goes to the selected sticks,
 * throttled (see RemoteViewModel); the brightness slider is
 * always there, the tabs pick hue and saturation.
 */
@Composable
fun CommandPalette(
    palette: PaletteState,
    selection: Selection,
    selectedCount: Int,
    onChange: (color: PaletteColor, kelvin: Int?) -> Unit,
    onMode: (PaletteMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val color = palette.color
    Column(modifier) {
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(width = 40.dp, height = 24.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                    .background(color.rgb.toColor(), RoundedCornerShape(6.dp)),
            )
            Text(
                color.rgb.toString(),
                Modifier.padding(start = 8.dp),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                when {
                    selection.all -> stringResource(R.string.target_all)
                    selectedCount > 0 -> stringResource(R.string.target_selected, selectedCount)
                    else -> stringResource(R.string.target_none)
                },
                Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
                style = MaterialTheme.typography.labelLarge,
                color = if (selection.isEmpty) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
        BrightnessRow(color) { onChange(it, null) }
        PrimaryTabRow(selectedTabIndex = palette.mode.ordinal) {
            for (mode in PaletteMode.entries) {
                Tab(
                    selected = mode == palette.mode,
                    onClick = { onMode(mode) },
                    text = { Text(stringResource(mode.title), maxLines = 1) },
                )
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            when (palette.mode) {
                PaletteMode.PRESETS -> Presets(color) { onChange(it, null) }
                PaletteMode.CCT -> Cct(color, palette.kelvin, onChange)
                PaletteMode.WHEEL -> Wheel(color) { onChange(it, null) }
                PaletteMode.RGB -> RawRgb(color) { onChange(it, null) }
                PaletteMode.HSV -> RawHsv(color) { onChange(it, null) }
            }
        }
    }
}

@Composable
private fun BrightnessRow(color: PaletteColor, onChange: (PaletteColor) -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.brightness), style = MaterialTheme.typography.labelLarge)
        Slider(
            value = brightnessToSlider(color.value),
            onValueChange = { onChange(color.withValue(sliderToBrightness(it))) },
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
        )
        Text(
            "${(color.value * 100).roundToInt()}%",
            Modifier.width(40.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = { onChange(color.withValue(0f)) }) { Text(stringResource(R.string.brightness_off)) }
    }
}

@Composable
fun Swatch(color: Rgb, modifier: Modifier = Modifier, size: Int = 40, selected: Boolean = false, onClick: (() -> Unit)? = null) {
    val outline = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier
            .size(size.dp)
            .clip(CircleShape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .border(if (selected) 3.dp else 1.dp, outline, CircleShape)
            .padding(if (selected) 4.dp else 1.dp)
            .background(color.toColor(), CircleShape),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Presets(color: PaletteColor, onChange: (PaletteColor) -> Unit) {
    FlowRow(
        Modifier.verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for (preset in PRESETS) {
            val tinted = color.withTintOf(preset)
            Swatch(preset, size = 44, selected = tinted == color) { onChange(tinted) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Cct(color: PaletteColor, kelvin: Int, onChange: (PaletteColor, Int) -> Unit) {
    fun pick(k: Int) = onChange(color.withTintOf(kelvinToRgb(k)), k)
    val gradient = remember {
        Brush.horizontalGradient((KELVIN_MIN..KELVIN_MAX step 500).map { kelvinToRgb(it).toColor() })
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.kelvin, kelvin), style = MaterialTheme.typography.titleMedium)
        Box(
            Modifier
                .fillMaxWidth()
                .height(12.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(gradient),
        )
        Slider(
            value = kelvin.toFloat(),
            onValueChange = { pick((it / 50).roundToInt() * 50) },
            valueRange = KELVIN_MIN.toFloat()..KELVIN_MAX.toFloat(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (k in CCT_MARKS) SuggestionChip(onClick = { pick(k) }, label = { Text(stringResource(R.string.kelvin, k)) })
        }
    }
}

/** Hue around, saturation outwards, at full brightness. */
@Composable
private fun Wheel(color: PaletteColor, onChange: (PaletteColor) -> Unit) {
    val current by rememberUpdatedState(color)
    val emit by rememberUpdatedState(onChange)
    val hues = remember { (0..360 step 60).map { hsvToRgb(it.toFloat(), 1f, 1f).toColor() } }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val side = min(maxWidth.value, maxHeight.value).dp
        Canvas(
            Modifier
                .size(side)
                .pointerInput(Unit) { detectTapGestures { emit(wheelPick(current, it, size.width / 2f)) } }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ -> emit(wheelPick(current, change.position, size.width / 2f)) }
                },
        ) {
            val r = size.minDimension / 2
            drawCircle(Brush.sweepGradient(hues, center), r)
            drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent), center, r), r)
            val a = Math.toRadians(color.hue.toDouble())
            val p = center + Offset((cos(a) * color.sat * r).toFloat(), (sin(a) * color.sat * r).toFloat())
            drawCircle(hsvToRgb(color.hue, color.sat, 1f).toColor(), 10.dp.toPx(), p)
            drawCircle(Color.White, 10.dp.toPx(), p, style = Stroke(3.dp.toPx()))
            drawCircle(Color.Black, 12.dp.toPx(), p, style = Stroke(1.dp.toPx()))
        }
    }
}

/** Screen angle is clockwise from 3 o'clock, like the sweep gradient. */
private fun wheelPick(color: PaletteColor, p: Offset, radius: Float): PaletteColor {
    val dx = p.x - radius
    val dy = p.y - radius
    val hue = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
    return color.withTint(hue, (hypot(dx, dy) / radius).coerceAtMost(1f))
}

@Composable
private fun RawRgb(color: PaletteColor, onChange: (PaletteColor) -> Unit) {
    val rgb = color.rgb
    Column(Modifier.verticalScroll(rememberScrollState())) {
        RawChannel("R", rgb.r, 0..255, Color.Red) { onChange(color.withRgb(rgb.copy(r = it))) }
        RawChannel("G", rgb.g, 0..255, Color(0xFF00B000)) { onChange(color.withRgb(rgb.copy(g = it))) }
        RawChannel("B", rgb.b, 0..255, Color.Blue) { onChange(color.withRgb(rgb.copy(b = it))) }
    }
}

@Composable
private fun RawHsv(color: PaletteColor, onChange: (PaletteColor) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        RawChannel("H", color.hue.roundToInt(), 0..360, MaterialTheme.colorScheme.onSurface) {
            onChange(color.copy(hue = it.toFloat()))
        }
        RawChannel("S", (color.sat * 100).roundToInt(), 0..100, MaterialTheme.colorScheme.onSurface) {
            onChange(color.copy(sat = it / 100f))
        }
        RawChannel("V", (color.value * 100).roundToInt(), 0..100, MaterialTheme.colorScheme.onSurface) {
            onChange(color.copy(value = it / 100f))
        }
    }
}

/** A slider plus a field for typing the exact value. */
@Composable
private fun RawChannel(name: String, value: Int, range: IntRange, tint: Color, onValue: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(20.dp), color = tint, style = MaterialTheme.typography.labelLarge)
        Slider(
            value = value.toFloat(),
            onValueChange = { onValue(it.roundToInt().coerceIn(range)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
        )
        var text by remember(value) { mutableStateOf(value.toString()) }
        OutlinedTextField(
            value = text,
            onValueChange = { v ->
                text = v.filter { it.isDigit() }.take(3)
                text.toIntOrNull()?.let { onValue(it.coerceIn(range)) }
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(76.dp),
        )
    }
}
