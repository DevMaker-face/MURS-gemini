package com.example.capabilities.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Reprograma las rutinas al arrancar el teléfono o actualizarse la app, para
 * que el scheduling de WorkManager sobreviva al reinicio.
 */
class RoutineBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                RoutineEngine.get(context).start()
            } finally {
                pendingResult.finish()
            }
        }
    }
}
