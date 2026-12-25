package com.wiflyly

import android.app.Application

class WiFlylyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Core.init(this)
    }
}
