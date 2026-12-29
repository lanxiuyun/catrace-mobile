package com.catrace.mobile

import android.app.Application
import com.catrace.mobile.core.ActivityStore
import com.catrace.mobile.core.PairingStore
import com.catrace.mobile.service.Notifications

class CatraceApp : Application() {
    lateinit var store: PairingStore
        private set
    lateinit var activityStore: ActivityStore
        private set

    override fun onCreate() {
        super.onCreate()
        store = PairingStore(this)
        activityStore = ActivityStore(this, store.deviceId)
        Notifications.ensureChannels(this)
    }
}
