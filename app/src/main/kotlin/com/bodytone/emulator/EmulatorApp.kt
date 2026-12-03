package com.bodytone.emulator

import android.app.Application
import com.bodytone.emulator.engine.EmulatorEngine

class EmulatorApp : Application() {

    override fun onCreate() {
        super.onCreate()
        engine = EmulatorEngine(this)
    }

    companion object {
        lateinit var engine: EmulatorEngine
            private set
    }
}
