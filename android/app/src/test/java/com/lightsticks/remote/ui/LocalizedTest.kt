package com.lightsticks.remote.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.lightsticks.remote.FleetController
import com.lightsticks.remote.fleet.Stick
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Model
import com.lightsticks.remote.lsbp.Rgb
import com.lightsticks.remote.preset.Preset
import com.lightsticks.remote.settings.Language
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The language picked in the app over an English system, in windows of their own too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalizedTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `stick sheet follows the app language`() {
        val stick = Stick(Mac(0x24_0A_C4_00_00_01L), id = 7, model = Model.METER, fw = 1, color = Rgb(255, 0, 0), battery = 50, desired = Rgb(0, 0, 255))
        val controller = FleetController(RuntimeEnvironment.getApplication())
        compose.setContent {
            Localized(Language.RU) {
                StickSheet(stick, now = 0, controller = controller, onRemove = {}, onDismiss = {})
            }
        }
        compose.onNodeWithText("Не управлять цветом").assertExists()
        compose.onNodeWithText("Назначить ID").assertExists()
    }

    @Test
    fun `preset dialog follows the app language`() {
        val preset = Preset(1, "a", emptyMap())
        compose.setContent {
            Localized(Language.RU) {
                PresetDialog(preset, onRename = {}, onDelete = {}, onDismiss = {})
            }
        }
        compose.onNodeWithText("Пресет").assertExists()
        compose.onNodeWithText("Отмена").assertExists()
    }
}
