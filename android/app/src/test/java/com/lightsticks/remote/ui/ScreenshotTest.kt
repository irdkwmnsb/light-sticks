package com.lightsticks.remote.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.lightsticks.remote.FleetState
import com.lightsticks.remote.PaletteMode
import com.lightsticks.remote.PaletteState
import com.lightsticks.remote.RadioState
import com.lightsticks.remote.Selection
import com.lightsticks.remote.color.PaletteColor
import com.lightsticks.remote.fleet.LagReason
import com.lightsticks.remote.fleet.Link
import com.lightsticks.remote.fleet.LinkStatus
import com.lightsticks.remote.fleet.Stick
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Model
import com.lightsticks.remote.lsbp.Rgb
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the main screen with a made-up fleet. Composition runs with the
 * unit tests; `./gradlew recordRoborazziDebug` also writes the PNGs to
 * app/build/screenshots/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = 100_000L

    private fun stick(n: Int, id: Int, color: Rgb, link: Link = Link.RESPONSIVE, block: Stick.() -> Stick = { this }) =
        Stick(
            mac = Mac(0x24_0A_C4_00_00_00L + n),
            id = id,
            model = if (n % 3 == 0) Model.METER else Model.HALF,
            fw = 1,
            color = color,
            battery = listOf(87, 64, 15, null)[n % 4],
            lastSeen = now - 400,
            link = link,
        ).block()

    private val fleet = FleetState(
        sticks = listOf(
            stick(1, 3, Rgb(255, 0, 0)) { copy(label = "Сцена левая", desired = Rgb(255, 0, 0)) },
            stick(2, 7, Rgb(255, 0, 0)) { copy(desired = Rgb(0, 0, 255), pendingSince = now - 300) },
            stick(3, 12, Rgb(0, 255, 0), Link(LinkStatus.LAGGING, LagReason.LOSING_PINGS)),
            stick(4, 12, Rgb(0, 0, 0)) { copy(conflict = true) },
            stick(5, 31, Rgb(255, 180, 107)) { copy(label = "Бар") },
            stick(6, 40, Rgb(0, 0, 0), Link.BAILED) { copy(lastSeen = now - 42_000) },
            stick(7, 52, Rgb(140, 0, 255)),
            stick(8, 77, Rgb(0, 160, 255)),
        ),
        radio = RadioState.Running(extended = true, slots = 4, advDataMax = 251),
        now = now,
    )

    private val selection = Selection(macs = setOf(fleet.sticks[0].mac, fleet.sticks[4].mac))

    private val actions = RemoteActions({}, {}, {}, {}, { _, _ -> }, {}, {})

    private fun render(name: String, mode: PaletteMode, selection: Selection = this.selection) {
        compose.setContent {
            LightSticksTheme {
                RemoteContent(
                    fleet,
                    selection,
                    PaletteState(PaletteColor(hue = 28f, sat = 0.58f, value = 0.8f), mode, kelvin = 2_700),
                    locationOff = false,
                    actions = actions,
                )
            }
        }
        compose.onRoot().captureRoboImage("build/screenshots/$name.png")
    }

    @Test
    fun presets() = render("1_presets", PaletteMode.PRESETS)

    @Test
    fun cct() = render("2_cct", PaletteMode.CCT)

    @Test
    fun wheel() = render("3_wheel", PaletteMode.WHEEL, Selection(all = true))

    @Test
    fun rgb() = render("4_rgb", PaletteMode.RGB)

    @Test
    fun hsv() = render("5_hsv", PaletteMode.HSV, Selection())

    @Test
    @Config(qualifiers = "+land")
    fun landscape() = render("6_landscape", PaletteMode.WHEEL)
}
