package com.fluorescente.tomomix

import android.app.Application

class TomomixApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        com.fluorescente.tomomix.data.GlobalClock.migrate()
        com.fluorescente.tomomix.core.OnlineLink.init(this)
        com.fluorescente.tomomix.core.Friends.load()
        com.fluorescente.tomomix.ui.Notifier.createChannels(this)
        com.fluorescente.tomomix.core.SoundPolicy.install(this)
        com.fluorescente.tomomix.core.CatchUpWorker.schedule(this)
        com.fluorescente.tomomix.core.AppIcons.repair(this)
    }

    companion object {
        lateinit var instance: TomomixApp
            private set
    }
}
