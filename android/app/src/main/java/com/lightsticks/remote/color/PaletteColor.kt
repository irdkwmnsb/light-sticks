// Color model of the command palette. Pure functions, no Android APIs.
package com.lightsticks.remote.color

import com.lightsticks.remote.lsbp.Rgb
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

const val KELVIN_MIN = 1_000
const val KELVIN_MAX = 10_000

/**
 * The palette's color as HSV: `hue` in degrees `0..360`, `sat` and
 * `value` in `0..1`. `value` is the brightness slider; the pickers set
 * `hue` and `sat`. Hue and saturation survive black and white, so turning
 * the brightness back up restores the color.
 */
data class PaletteColor(val hue: Float = 0f, val sat: Float = 0f, val value: Float = 1f) {
    init {
        require(hue in 0f..360f && sat in 0f..1f && value in 0f..1f) { "out of range: $hue, $sat, $value" }
    }

    /** What goes to the sticks. */
    val rgb: Rgb get() = hsvToRgb(hue, sat, value)

    /**
     * A new hue and saturation from a picker. With the brightness at zero
     * the stick would stay dark, so it comes back to full.
     */
    fun withTint(hue: Float, sat: Float): PaletteColor =
        PaletteColor(hue.mod(360f), sat.coerceIn(0f, 1f), if (value == 0f) 1f else value)

    /** Tint of `color` (presets, color temperature), keeping the brightness. */
    fun withTintOf(color: Rgb): PaletteColor {
        val (h, s, v) = rgbToHsv(color)
        return if (v == 0f) this else withTint(if (s == 0f) hue else h, s)
    }

    fun withValue(value: Float): PaletteColor = copy(value = value.coerceIn(0f, 1f))

    /** Exact raw values: `of(c).rgb == c`. */
    fun withRgb(color: Rgb): PaletteColor {
        val (h, s, v) = rgbToHsv(color)
        return PaletteColor(
            hue = if (s == 0f || v == 0f) hue else h,
            sat = if (v == 0f) sat else s,
            value = v,
        )
    }

    companion object {
        fun of(color: Rgb): PaletteColor = PaletteColor().withRgb(color)
    }
}

/**
 * Brightness slider position ↔ value. The slider is perceptual: LED light
 * output is linear in the channel value, the eye is not.
 */
fun brightnessToSlider(value: Float): Float = sqrt(value.coerceIn(0f, 1f))

fun sliderToBrightness(position: Float): Float = position.coerceIn(0f, 1f).pow(2)

fun hsvToRgb(hue: Float, sat: Float, value: Float): Rgb {
    val c = value * sat
    val h = hue.mod(360f) / 60f
    val x = c * (1 - abs(h.mod(2f) - 1))
    val (r, g, b) = when (h.toInt()) {
        0 -> Triple(c, x, 0f)
        1 -> Triple(x, c, 0f)
        2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c)
        4 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val m = value - c
    return Rgb(channel(r + m), channel(g + m), channel(b + m))
}

/** Hue in degrees `0..360`, saturation and value in `0..1`. */
fun rgbToHsv(color: Rgb): Triple<Float, Float, Float> {
    val r = color.r / 255f
    val g = color.g / 255f
    val b = color.b / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val d = max - min
    val hue = when {
        d == 0f -> 0f
        max == r -> 60f * ((g - b) / d).mod(6f)
        max == g -> 60f * ((b - r) / d + 2)
        else -> 60f * ((r - g) / d + 4)
    }
    return Triple(hue.mod(360f), if (max == 0f) 0f else d / max, max)
}

/**
 * Color of a black body at `kelvin`, scaled so the brightest channel is
 * 255 (Tanner Helland's fit, good from 1000 K to 40000 K).
 */
fun kelvinToRgb(kelvin: Int): Rgb {
    val t = kelvin.coerceIn(KELVIN_MIN, KELVIN_MAX) / 100.0
    val r = if (t <= 66) 255.0 else 329.698727446 * (t - 60).pow(-0.1332047592)
    val g = if (t <= 66) 99.4708025861 * ln(t) - 161.1195681661 else 288.1221695283 * (t - 60).pow(-0.0755148492)
    val b = when {
        t >= 66 -> 255.0
        t <= 19 -> 0.0
        else -> 138.5177312231 * ln(t - 10) - 305.0447927307
    }
    fun ch(v: Double) = v.coerceIn(0.0, 255.0)
    val max = maxOf(ch(r), ch(g), ch(b))
    fun norm(v: Double) = (ch(v) / max * 255).roundToInt()
    return Rgb(norm(r), norm(g), norm(b))
}

private fun channel(v: Float): Int = (v * 255).roundToInt().coerceIn(0, 255)
