package com.lightsticks.remote.color

import com.lightsticks.remote.lsbp.Rgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PaletteColorTest {
    @Test
    fun rawRgbIsExact() {
        val rnd = Random(7)
        repeat(200_000) {
            val c = Rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))
            assertEquals(c, PaletteColor.of(c).rgb)
        }
        for (v in 0..255) {
            val grey = Rgb(v, v, v)
            assertEquals(grey, PaletteColor.of(grey).rgb)
        }
    }

    @Test
    fun knownHsv() {
        assertEquals(Rgb(255, 0, 0), hsvToRgb(0f, 1f, 1f))
        assertEquals(Rgb(0, 255, 0), hsvToRgb(120f, 1f, 1f))
        assertEquals(Rgb(0, 0, 255), hsvToRgb(240f, 1f, 1f))
        assertEquals(Rgb(255, 255, 255), hsvToRgb(77f, 0f, 1f))
        assertEquals(Rgb(128, 64, 0), hsvToRgb(30f, 1f, 128 / 255f))
    }

    @Test
    fun tintSurvivesBlackAndWhite() {
        val orange = PaletteColor(hue = 30f, sat = 1f, value = 1f)
        val off = orange.withValue(0f)
        assertEquals(Rgb.BLACK, off.rgb)
        assertEquals(orange, off.withValue(1f))

        // Raw black or white keeps the hue for the next edit.
        assertEquals(30f, orange.withRgb(Rgb.BLACK).hue)
        assertEquals(30f, orange.withRgb(Rgb(255, 255, 255)).hue)
    }

    @Test
    fun pickingATintWakesUpADarkPalette() {
        val off = PaletteColor(value = 0f)
        assertEquals(Rgb(0, 0, 255), off.withTint(240f, 1f).rgb)
        assertEquals(Rgb(255, 0, 0), off.withTintOf(Rgb(255, 0, 0)).rgb)
        // A dimmed palette keeps its brightness.
        assertEquals(Rgb(0, 0, 64), PaletteColor(value = 64 / 255f).withTintOf(Rgb(0, 0, 255)).rgb)
    }

    @Test
    fun colorTemperature() {
        assertEquals(Rgb(255, 255, 255), kelvinToRgb(6_600))
        val candle = kelvinToRgb(KELVIN_MIN)
        assertEquals(255, candle.r)
        assertEquals(0, candle.b)
        val sky = kelvinToRgb(KELVIN_MAX)
        assertEquals(255, sky.b)
        assertTrue(sky.r < sky.b)
        // Warmer is redder all the way along the scale.
        val blues = (KELVIN_MIN..KELVIN_MAX step 500).map { kelvinToRgb(it).b }
        assertEquals(blues.sorted(), blues)
    }

    @Test
    fun brightnessSliderRoundTrips() {
        for (i in 0..100) {
            val v = i / 100f
            assertEquals(v, sliderToBrightness(brightnessToSlider(v)), 1e-5f)
        }
        assertTrue("dim end gets more travel", brightnessToSlider(0.1f) > 0.3f)
    }
}
