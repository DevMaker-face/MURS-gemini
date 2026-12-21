package com.example.capabilities.background

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * Trabajo diferido de una rutina: al dispararse, el motor ejecuta las rutinas
 * vencidas (con outbox durable) y las re-programa.
 */
class RoutineWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return runCatching {
            RoutineEngine.get(applicationContext).runDueNow()
            Result.success()
        }.getOrElse { Result.retry() }
    }

    companion object {
        const val KEY_ROUTINE_ID = "routine_id"
    }
}
