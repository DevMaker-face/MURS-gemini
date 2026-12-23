package com.example.capabilities.background

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.capabilities.agent.HeadlessBrain
import com.example.capabilities.agent.MurAgentOrchestrator
import com.example.capabilities.agent.SubAgentSession
import com.example.capabilities.agent.SubAgentStatus
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
private data class PersistedSessionsProbe(
    val sessions: List<SubAgentSession> = emptyList(),
)

/**
 * Trabajador de recuperación en segundo plano para tareas vivas del clúster / enjambre.
 * Si el proceso se cierra o la app pasa a segundo plano con sub-agentes activos,
 * este worker los reanuda desde su último checkpoint y mantiene vivo el buzón.
 */
class SwarmRecoveryWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val dataDir = File(applicationContext.filesDir, "data")
        if (!hasPersistedLiveSessions(dataDir)) {
            return Result.success()
        }

        val headless = HeadlessBrain.get(applicationContext)
        val orchestrator = MurAgentOrchestrator(
            context = applicationContext,
            store = headless.store,
            toolExecutor = { name, args -> headless.guardedExecute(name, args) },
            toolsJsonProvider = { headless.tools.openAiToolsJson() },
            onMurWakeUp = { msg ->
                runCatching {
                    headless.store.appendMemory(
                        "[Buzón ${msg.type.labelEs}] ${msg.fromId}: ${msg.payload.take(220)}",
                        topic = "enjambre",
                    )
                }
            },
        )
        headless.tools.orchestrator = orchestrator

        return try {
            val resumed = orchestrator.resumeInterruptedSessions()
            if (resumed == 0 && !orchestrator.hasLiveSessions()) {
                return Result.success()
            }
            val deadline = System.currentTimeMillis() + MAX_WORKER_RUNTIME_MS
            while (orchestrator.hasLiveSessions() && System.currentTimeMillis() < deadline) {
                delay(POLL_INTERVAL_MS)
            }
            if (orchestrator.hasLiveSessions()) Result.retry() else Result.success()
        } catch (_: Throwable) {
            Result.retry()
        } finally {
            orchestrator.shutdown()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "mur_swarm_recovery"
        private const val POLL_INTERVAL_MS = 2_000L
        private const val MAX_WORKER_RUNTIME_MS = 4 * 60 * 1000L

        private val json = Json { ignoreUnknownKeys = true }

        fun hasPersistedLiveSessions(dataDir: File): Boolean {
            val sessionsFile = File(dataDir, "sub_agents.json")
            if (!sessionsFile.exists()) return false
            val parsed = runCatching {
                json.decodeFromString<PersistedSessionsProbe>(sessionsFile.readText())
            }.getOrNull() ?: return false
            return parsed.sessions.any {
                it.status.isLive && it.status != SubAgentStatus.WAITING_FOR_REPLY
            }
        }

        fun enqueue(context: Context, delaySeconds: Long = 10L) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<SwarmRecoveryWorker>()
                .setConstraints(constraints)
                .setInitialDelay(delaySeconds.coerceAtLeast(0L), TimeUnit.SECONDS)
                .build()
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, req)
            }
        }

        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(UNIQUE_WORK_NAME)
            }
        }
    }
}
