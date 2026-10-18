package com.lightsticks.remote

import android.app.Application
import com.lightsticks.remote.preset.PresetStore
import java.io.File

class App : Application() {
    val controller: FleetController by lazy { FleetController(this) }
    val presets: PresetStore by lazy { PresetStore(File(filesDir, "presets.json")) }
}
