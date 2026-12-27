package com.catrace.mobile.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.catrace.mobile.CatraceApp

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val store = (context.applicationContext as CatraceApp).store
        if (store.config != null && store.serviceEnabled) {
            runCatching { CompanionService.start(context) }
        }
    }
}
