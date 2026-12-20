package com.sharad.grabbit

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
        Notifier.createChannels(this)
        Engine.startInit(this)
    }
}
