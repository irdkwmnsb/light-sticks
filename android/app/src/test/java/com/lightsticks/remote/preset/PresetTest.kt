package com.lightsticks.remote.preset

import com.lightsticks.remote.fleet.Stick
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Rgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

private val RED = Rgb(255, 0, 0)
private val BLUE = Rgb(0, 0, 255)
private val WHITE = Rgb(255, 255, 255)

class PresetTest {
    private fun stick(n: Int, color: Rgb, desired: Rgb? = null) =
        Stick(mac = Mac(0x24_0A_C4_00_00_00L + n), id = n, model = 1, fw = 1, color = color, battery = null, desired = desired)

    @Test
    fun `capture takes the target color, or the shown one for an unmanaged stick`() {
        val p = Preset.capture(1, "a", listOf(stick(1, RED, desired = BLUE), stick(2, WHITE)))
        assertEquals(mapOf(stick(1, RED).mac to BLUE, stick(2, RED).mac to WHITE), p.colors)
    }

    @Test
    fun `swatches are distinct, the most common first`() {
        val p = Preset.capture(1, "a", listOf(stick(1, RED), stick(2, BLUE), stick(3, BLUE), stick(4, WHITE), stick(5, BLUE)))
        assertEquals(listOf(BLUE, RED, WHITE), p.swatches)
    }

    @Test
    fun `codec round trip`() {
        val presets = listOf(
            Preset.capture(1, "Сцена", listOf(stick(1, RED), stick(2, BLUE))),
            Preset(7, "пустой", emptyMap()),
        )
        assertEquals(presets, PresetCodec.decode(PresetCodec.encode(presets)))
    }

    @Test
    fun `a broken preset is skipped, a foreign file throws`() {
        val text = """{"format":1,"presets":[{"id":1,"name":"ok","colors":{}},{"id":2,"colors":{}}]}"""
        assertEquals(listOf(Preset(1, "ok", emptyMap())), PresetCodec.decode(text))
        assertThrows(IllegalArgumentException::class.java) { PresetCodec.decode("""{"format":2,"presets":[]}""") }
    }

    @Test
    fun `new names take the first free number`() {
        val name = { n: Int -> "Preset $n" }
        assertEquals("Preset 1", nextPresetName(emptyList(), name))
        val taken = listOf(Preset(1, "Preset 1", emptyMap()), Preset(2, "Preset 3", emptyMap()))
        assertEquals("Preset 2", nextPresetName(taken, name))
    }
}
