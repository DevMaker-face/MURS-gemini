package com.example.capabilities.background

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * Programa cada rutina como trabajo único de WorkManager con retardo hasta su
 * próxima ocurrencia. Al ejecutarse, se re-programa la siguiente (bucle vivo).
 */
object RoutineScheduler {

    fun schedule(context: Context, routine: Routine) {
        if (!routine.enabled || routine.nextRunMs <= 0) return
        val delayMs = routine.nextRunMs - System.currentTimeMillis()
        val builder = OneTimeWorkRequestBuilder<RoutineWorker>()
            .setInputData(workDataOf(RoutineWorker.KEY_ROUTINE_ID to routine.id))
            .addTag(TAG)
        val request = if (delayMs > 0) {
            builder.setInitialDelay(delayMs, TimeUnit.MILLISECONDS).build()
        } else {
            builder.build()
        }
        WorkManager.getInstance(context).enqueueUniqueWork(uniqueName(routine.id), ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(context: Context, routineId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueName(routineId))
    }

    fun rescheduleAll(context: Context, store: RoutineStore) {
        store.read().filter { it.enabled }.forEach { schedule(context, it) }
    }

    private fun uniqueName(routineId: String) = "mur_routine_$routineId"

    private const val TAG = "mur_routines"
}
