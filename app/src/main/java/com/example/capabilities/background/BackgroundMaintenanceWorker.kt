package com.example.capabilities.background

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.capabilities.agent.AgentMailbox
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.context.ContextAwarenessHub
import com.example.capabilities.memory.CompactionMode
import com.example.capabilities.memory.StorageCompactionEngine
import com.example.data.MurLocalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Modo de segundo plano REALMENTE de bajo consumo (compatible con Doze / App Standby):
 * ejecuta mantenimiento periódico (rutinas vencidas, consolidación de sueño, compactación segura
 * y reactivación de tareas largas pendientes) cada 15 minutos sin mantener WakeLocks,
 * WifiLocks ni una notificación persistente innecesaria 24/7.
 */
class BackgroundMaintenanceWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        runCatching { RoutineEngine.get(ctx).runDueNow() }

        val cfg = runCatching { MurConfigStore(ctx).current() }.getOrNull()
        val dataDir = File(ctx.filesDir, "data")
        val localStore = MurLocalStore(ctx)
        val mailbox = AgentMailbox(dataDir)
        val sleepManager = SleepRoutineManager(dataDir)
        val contextHub = ContextAwarenessHub(ctx)
        val storageEngine = StorageCompactionEngine(
            filesDir = ctx.filesDir,
            cacheDir = ctx.cacheDir,
            store = localStore,
            context = ctx,
        )

        runCatching {
            sleepManager.maybeRunAutoSleep(
                store = localStore,
                contextHub = contextHub,
                quietStartRaw = cfg?.quietHoursStart ?: "22:00",
                quietEndRaw = cfg?.quietHoursEnd ?: "08:00",
                mailbox = mailbox,
                storageCompactor = {
                    storageEngine.compact(
                        mode = CompactionMode.SAFE_PRUNE,
                        mailbox = mailbox,
                    )
                },
            )
        }

        if (SwarmRecoveryWorker.hasPersistedLiveSessions(dataDir)) {
            SwarmRecoveryWorker.enqueue(ctx, delaySeconds = 2L)
        }

        Result.success()
    }

    companion object {
        private const val UNIQUE_PERIODIC_NAME = "mur_low_power_background_maintenance"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<BackgroundMaintenanceWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_PERIODIC_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    req,
                )
            }
        }

        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(UNIQUE_PERIODIC_NAME)
            }
        }
    }
}
