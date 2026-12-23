package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import com.example.capabilities.background.BackgroundMaintenanceWorker
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.config.MurMemoryManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MurApplication : Application(), ComponentCallbacks2 {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        System.setProperty("java.net.preferIPv4Stack", "true")
        System.setProperty("java.net.preferIPv4Addresses", "true")
        appScope.launch {
            val cfg = runCatching { MurConfigStore(this@MurApplication).current() }.getOrNull()
            if (cfg?.backgroundPresenceEnabled == true) {
                BackgroundMaintenanceWorker.schedule(this@MurApplication)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        MurMemoryManager.dispatchTrimMemory(level)
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        MurMemoryManager.dispatchTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }
}
