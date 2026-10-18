package com.lightsticks.remote

import android.app.Application

class App : Application() {
    val controller: FleetController by lazy { FleetController(this) }
}
