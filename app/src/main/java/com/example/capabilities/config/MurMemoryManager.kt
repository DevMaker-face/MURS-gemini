package com.example.capabilities.config

import android.content.ComponentCallbacks2
import com.example.ui.hologram.HologramBus
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinador central de memoria RAM en ejecución:
 * responde a `onTrimMemory`, `onLowMemory` y transición a segundo plano
 * liberando caches transitorias, buffers y pestañas inactivas sin bloquear el hilo principal.
 */
object MurMemoryManager {

    private val trimListeners = ConcurrentHashMap<String, (Int) -> Unit>()

    fun register(key: String, listener: (Int) -> Unit) {
        trimListeners[key] = listener
    }

    fun unregister(key: String) {
        trimListeners.remove(key)
    }

    fun dispatchTrimMemory(level: Int) {
        val maxHoloLines = when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> 8
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> 16
            else -> 24
        }
        runCatching { HologramBus.trimTo(maxHoloLines) }
        trimListeners.values.forEach { listener ->
            runCatching { listener(level) }
        }
    }

    fun trimOnBackground() {
        dispatchTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
    }
}
