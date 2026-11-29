package com.fluorescente.tomomix

import android.app.Application

class TomomixApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: TomomixApp
            private set
    }
}
