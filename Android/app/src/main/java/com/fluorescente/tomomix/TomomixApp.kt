package com.fluorescente.tomomix

import android.app.Application

class TomomixApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        com.fluorescente.tomomix.ui.Notifier.createChannels(this)
        com.fluorescente.tomomix.core.NativeEngine.nSetVolume(com.fluorescente.tomomix.data.Settings.volume)
        com.fluorescente.tomomix.core.CatchUpWorker.schedule(this)
    }

    companion object {
        lateinit var instance: TomomixApp
            private set
    }
}
