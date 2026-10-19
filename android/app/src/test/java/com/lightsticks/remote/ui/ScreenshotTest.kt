package com.lightsticks.remote.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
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
import com.lightsticks.remote.preset.Preset
import com.lightsticks.remote.settings.AppSettings
import com.lightsticks.remote.settings.Language
import com.lightsticks.remote.settings.ThemeMode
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
            stick(1, 3, Rgb(255, 0, 0)) { copy(label = "Stage left", desired = Rgb(255, 0, 0)) },
            stick(2, 7, Rgb(255, 0, 0)) { copy(desired = Rgb(0, 0, 255), pendingSince = now - 300) },
            stick(3, 12, Rgb(0, 255, 0), Link(LinkStatus.LAGGING, LagReason.LOSING_PINGS)),
            stick(4, 12, Rgb(0, 0, 0)) { copy(conflict = true) },
            stick(5, 31, Rgb(255, 180, 107)) { copy(label = "Bar") },
            stick(6, 40, Rgb(0, 0, 0), Link.BAILED) { copy(lastSeen = now - 42_000) },
            stick(7, 52, Rgb(140, 0, 255)),
            stick(8, 77, Rgb(0, 160, 255)),
        ),
        radio = RadioState.Running(extended = true, slots = 4, advDataMax = 251),
        now = now,
    )

    private val selection = Selection(macs = setOf(fleet.sticks[0].mac, fleet.sticks[4].mac))

    private val actions = RemoteActions({}, {}, {}, { _, _ -> }, {}, {}, { _, _ -> })

    private val presets = listOf(
        Preset.capture(1, "Opening", fleet.sticks),
        Preset(2, "All warm", fleet.sticks.associate { it.mac to Rgb(255, 180, 107) }),
        Preset(3, "Rainbow across the whole hall, a long name that will not fit", (0 until 14).associate {
            Mac(0x24_0A_C4_00_01_00L + it) to Rgb((it * 18) % 256, (255 - it * 18) % 256, (it * 60) % 256)
        }),
    )

    private val presetActions = PresetActions({}, {}, { _, _ -> }, {})

    private val settingsActions = SettingsActions({}, {}, {})

    private fun render(
        name: String,
        mode: PaletteMode,
        selection: Selection = this.selection,
        tab: TopTab = TopTab.STICKS,
        settings: AppSettings = AppSettings(),
    ) {
        compose.setContent {
            Localized(settings.language) {
                LightSticksTheme(settings.theme, settings.dynamicColor) {
                    RemoteContent(
                        fleet,
                        selection,
                        PaletteState(PaletteColor(hue = 28f, sat = 0.58f, value = 0.8f), mode, kelvin = 2_700),
                        locationOff = false,
                        actions = actions,
                        presets = presets,
                        presetActions = presetActions,
                        settings = settings,
                        settingsActions = settingsActions,
                        initialTab = tab,
                    )
                }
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
    fun presetList() = render("7_preset_list", PaletteMode.PRESETS, tab = TopTab.PRESETS)

    @Test
    fun settings() = render("8_settings", PaletteMode.PRESETS, tab = TopTab.SETTINGS)

    @Test
    fun dark() = render("9_dark", PaletteMode.CCT, settings = AppSettings(theme = ThemeMode.DARK))

    /** Picked in the app over an English system. */
    @Test
    fun russian() {
        render("10_russian", PaletteMode.PRESETS, settings = AppSettings(language = Language.RU))
        compose.onNodeWithText("Палки").assertExists()
        compose.onNodeWithText("Яркость").assertExists()
    }

    @Test
    @Config(qualifiers = "+land")
    fun landscape() = render("6_landscape", PaletteMode.WHEEL)
}
