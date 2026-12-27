package com.catrace.mobile

import android.app.Application
import com.catrace.mobile.core.PairingStore
import com.catrace.mobile.service.Notifications

class CatraceApp : Application() {
    lateinit var store: PairingStore
        private set

    override fun onCreate() {
        super.onCreate()
        store = PairingStore(this)
        Notifications.ensureChannels(this)
    }
}
