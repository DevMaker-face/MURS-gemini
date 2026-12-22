package com.example.capabilities.memory

import android.content.Context
import android.os.StatFs
import android.os.storage.StorageManager
import com.example.capabilities.agent.AgentMailbox
import com.example.capabilities.agent.AgentMessage
import com.example.capabilities.agent.AgentMessageStatus
import com.example.capabilities.agent.SubAgentSession
import com.example.capabilities.agent.SubAgentStatus
import com.example.capabilities.documents.AnalyzedDocumentRecord
import com.example.data.MurLocalStore
import com.example.data.MurProgram
import com.example.domain.MurTask
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@Serializable
enum class StoragePressureLevel(val labelEs: String) {
    HEALTHY("Óptimo"),
    MODERATE("Moderado"),
    HIGH("Alto"),
    CRITICAL("Crítico"),
}

@Serializable
enum class CompactionMode(val id: String, val labelEs: String) {
    SAFE_PRUNE("safe", "Poda segura"),
    COMPACT_SUMMARIZE("summarize", "Compactar y resumir"),
    AGGRESSIVE("aggressive", "Limpieza profunda");

    companion object {
        fun fromId(raw: String): CompactionMode = when (raw.trim().lowercase()) {
            "safe", "segura", "poda", "prune" -> SAFE_PRUNE
            "aggressive", "profunda", "agresiva", "deep", "max" -> AGGRESSIVE
            else -> COMPACT_SUMMARIZE
        }
    }
}

@Serializable
enum class StorageCategory(val labelEs: String, val protected: Boolean = false) {
    CACHE("Caché temporal"),
    WORKSPACE("Disco PC"),
    DATA("Datos y tareas"),
    MEMORY("Memoria viva"),
    SKILLS("Skills"),
    SWARM("Enjambre", protected = true),
    AVATARS("Avatares 3D", protected = true),
}

@Serializable
data class StorageCategoryUsage(
    val category: StorageCategory,
    val bytes: Long,
    val fileCount: Int,
)

@Serializable
data class StorageReport(
    val generatedAtMs: Long = System.currentTimeMillis(),
    val appTotalBytes: Long = 0L,
    val categories: List<StorageCategoryUsage> = emptyList(),
    val deviceFreeBytes: Long = 0L,
    val deviceAllocatableBytes: Long = 0L,
    val deviceTotalBytes: Long = 0L,
    val pressure: StoragePressureLevel = StoragePressureLevel.HEALTHY,
    val doneTasksCount: Int = 0,
    val openTasksCount: Int = 0,
    val programsCount: Int = 0,
    val analyzedDocsCount: Int = 0,
    val traitsCount: Int = 0,
    val mailboxCount: Int = 0,
    val processedMailboxCount: Int = 0,
    val finishedSessionsCount: Int = 0,
    val orphanTempFilesCount: Int = 0,
    val memoryBytes: Long = 0L,
    val estimatedReclaimableBytes: Long = 0L,
    val lastCompactionAtMs: Long = 0L,
    val lastFreedBytes: Long = 0L,
    val lastCompactionSummary: String = "",
) {
    val effectiveFreeBytes: Long
        get() = maxOf(deviceFreeBytes, deviceAllocatableBytes)

    fun bytesOf(category: StorageCategory): Long =
        categories.firstOrNull { it.category == category }?.bytes ?: 0L

    fun formatForPrompt(): String = buildString {
        append("- Almacenamiento de MUR: ${formatBytes(appTotalBytes)} en uso ")
        if (effectiveFreeBytes > 0L) {
            append("(libre/asignable en el móvil: ${formatBytes(effectiveFreeBytes)}) · ")
        }
        append("Presión: ${pressure.labelEs}.")
        val hints = mutableListOf<String>()
        if (estimatedReclaimableBytes >= 64 * 1024L) {
            hints += "~${formatBytes(estimatedReclaimableBytes)} liberables"
        }
        if (doneTasksCount > 15) hints += "$doneTasksCount tareas cerradas"
        if (processedMailboxCount > 30) hints += "$processedMailboxCount msgs procesados en buzón"
        if (programsCount > 25) hints += "$programsCount programas"
        if (orphanTempFilesCount > 0) hints += "$orphanTempFilesCount archivos .tmp huérfanos"
        if (hints.isNotEmpty()) {
            append(" Compactable: ${hints.joinToString(", ")}.")
        }
        if (pressure == StoragePressureLevel.HIGH || pressure == StoragePressureLevel.CRITICAL) {
            append(" Si vas a crear programas o archivos grandes, usa storage_compact primero.")
        }
    }

    fun formatDetailedText(): String = buildString {
        appendLine("Estado de almacenamiento de MUR (${pressure.labelEs}):")
        appendLine("- Total de MUR: ${formatBytes(appTotalBytes)}")
        if (deviceTotalBytes > 0L) {
            appendLine("- Libre físico en dispositivo: ${formatBytes(deviceFreeBytes)} de ${formatBytes(deviceTotalBytes)}")
        }
        if (deviceAllocatableBytes > 0L) {
            appendLine("- Asignable por Android (incluye caché purgable del sistema): ${formatBytes(deviceAllocatableBytes)}")
        }
        appendLine()
        appendLine("Desglose por área:")
        categories.forEach { c ->
            val tag = if (c.category.protected) " [protegido]" else ""
            appendLine("• ${c.category.labelEs}: ${formatBytes(c.bytes)} (${c.fileCount} archivos)$tag")
        }
        appendLine()
        appendLine("Registros:")
        appendLine("• Tareas: $openTasksCount abiertas, $doneTasksCount cerradas")
        appendLine("• Programas: $programsCount · Resúmenes de docs: $analyzedDocsCount · Rasgos: $traitsCount")
        appendLine("• Buzón agentes: $mailboxCount (${processedMailboxCount} procesados) · Sub-agentes cerrados: $finishedSessionsCount")
        if (orphanTempFilesCount > 0) {
            appendLine("• Temporales huérfanos (.tmp): $orphanTempFilesCount")
        }
        appendLine("• Recuperable estimado: ~${formatBytes(estimatedReclaimableBytes)}")
        if (lastCompactionSummary.isNotBlank()) {
            appendLine("• Última compactación: $lastCompactionSummary")
        }
    }.trim()

    companion object {
        fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe < 1024L -> "$safe B"
                safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
                safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
                else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
            }
        }
    }
}

@Serializable
data class CompactionResult(
    val mode: CompactionMode,
    val bytesBefore: Long,
    val bytesAfter: Long,
    val bytesFreed: Long,
    val cacheFilesDeleted: Int = 0,
    val tempFilesDeleted: Int = 0,
    val workspaceTempDeleted: Int = 0,
    val tasksArchivedCount: Int = 0,
    val programsArchivedCount: Int = 0,
    val analyzedDocsTrimmed: Int = 0,
    val traitsTrimmed: Int = 0,
    val mailboxMessagesPruned: Int = 0,
    val sessionsPruned: Int = 0,
    val memoryDuplicatesRemoved: Int = 0,
    val legacyMemoryMigrated: Boolean = false,
    val summaryText: String = "",
    val completedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
private data class MaintenanceState(
    val lastCompactionAtMs: Long = 0L,
    val lastFreedBytes: Long = 0L,
    val lastCompactionSummary: String = "",
)

data class CompactionPolicy(
    val maxCacheAgeMs: Long,
    val cacheBudgetBytes: Long,
    val maxDoneTasksKept: Int,
    val maxTaskNoteChars: Int,
    val maxProgramsKept: Int,
    val maxAnalyzedDocsKept: Int,
    val maxTraitsKept: Int,
    val maxMailboxMessagesKept: Int,
    val maxProcessedMailboxAgeMs: Long,
    val maxFinishedSessionsKept: Int,
    val memoryTargetBytes: Int,
    val pruneWorkspaceTempFiles: Boolean,
)

/**
 * Motor de conciencia de espacio y compactación por niveles para MUR.
 * Inspirado en pipelines deterministas tipo Hermes/Letta/OpenClaw:
 *  1. Auditoría física real (`StatFs` + `StorageManager.getAllocatableBytes` API 26+).
 *  2. Poda determinista barata (caché vencida, `.tmp` huérfanos, buzón procesado).
 *  3. Protección estricta de límites: JAMÁS toca `SOUL.md`, `USER.md`, reglas de
 *     privacidad/notificaciones, identidad/pares del enjambre, avatares 3D, ni tareas abiertas.
 *  4. Resumen iterativo (compactación): agrupa tareas cerradas y programas excedentes en
 *     bullets concisos en `MEMORY.md` antes de descartar los registros JSON completos.
 */
class StorageCompactionEngine(
    private val filesDir: File,
    private val cacheDir: File,
    private val store: MurLocalStore? = null,
    private val context: Context? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val dataDir: File get() = File(filesDir, "data")
    private val memoryDir: File get() = File(filesDir, "memory")
    private val workspaceDir: File get() = File(filesDir, "workspace")
    private val skillsDir: File get() = File(filesDir, "skills")
    private val swarmDir: File get() = File(filesDir, "swarm")
    private val avatarsDir: File get() = File(filesDir, "avatars")
    private val maintenanceFile: File get() = File(dataDir, "storage_maintenance.json")

    fun inspect(
        mailbox: AgentMailbox? = null,
        sessions: List<SubAgentSession> = emptyList(),
    ): StorageReport {
        val now = clockMs()
        val cacheStats = scanDir(cacheDir)
        val workspaceStats = scanDir(workspaceDir)
        val dataStats = scanDir(dataDir)
        val memoryStats = scanDir(memoryDir)
        val skillsStats = scanDir(skillsDir)
        val swarmStats = scanDir(swarmDir)
        val avatarsStats = scanDir(avatarsDir)

        val categories = listOf(
            StorageCategoryUsage(StorageCategory.CACHE, cacheStats.bytes, cacheStats.files),
            StorageCategoryUsage(StorageCategory.WORKSPACE, workspaceStats.bytes, workspaceStats.files),
            StorageCategoryUsage(StorageCategory.DATA, dataStats.bytes, dataStats.files),
            StorageCategoryUsage(StorageCategory.MEMORY, memoryStats.bytes, memoryStats.files),
            StorageCategoryUsage(StorageCategory.SKILLS, skillsStats.bytes, skillsStats.files),
            StorageCategoryUsage(StorageCategory.SWARM, swarmStats.bytes, swarmStats.files),
            StorageCategoryUsage(StorageCategory.AVATARS, avatarsStats.bytes, avatarsStats.files),
        )
        val appTotal = categories.sumOf { it.bytes }
        val (freeBytes, totalBytes, allocatableBytes) = queryDeviceSpace()

        val tasks = store?.let { runCatching { it.readTasks() }.getOrDefault(emptyList()) }.orEmpty()
        val doneTasks = tasks.count { it.status == "done" }
        val openTasks = tasks.size - doneTasks
        val programsCount = store?.let { runCatching { it.readPrograms().size }.getOrDefault(0) } ?: 0
        val docsCount = store?.let { runCatching { it.readAnalyzedDocuments().size }.getOrDefault(0) } ?: 0
        val traitsCount = store?.let { runCatching { it.readLearnedTraits().size }.getOrDefault(0) } ?: 0

        val mailboxMsgs = mailbox?.messages?.value.orEmpty()
        val processedMailbox = mailboxMsgs.count {
            it.status == AgentMessageStatus.PROCESSED || it.status == AgentMessageStatus.DEAD_LETTER
        }
        val finishedSessions = sessions.count { !it.status.isLive }
        val orphanTmps = findOrphanTempFiles(now)

        val staleCacheBytes = estimateStaleCacheBytes(now)
        val tmpBytes = orphanTmps.sumOf { it.length() }
        val workspaceTempBytes = findWorkspaceTempFiles(now).sumOf { it.length() }
        val estBloatBytes = (doneTasks - 12).coerceAtLeast(0) * 650L +
            (processedMailbox - 25).coerceAtLeast(0) * 450L +
            (docsCount - 15).coerceAtLeast(0) * 1400L +
            (programsCount - 30).coerceAtLeast(0) * 700L

        val effectiveFree = maxOf(freeBytes, allocatableBytes)
        val pressure = classifyPressure(
            appTotalBytes = appTotal,
            workspaceBytes = workspaceStats.bytes,
            cacheBytes = cacheStats.bytes,
            effectiveFreeBytes = effectiveFree,
            doneTasksCount = doneTasks,
            processedMailboxCount = processedMailbox,
            analyzedDocsCount = docsCount,
        )
        val maint = loadMaintenanceState()

        return StorageReport(
            generatedAtMs = now,
            appTotalBytes = appTotal,
            categories = categories,
            deviceFreeBytes = freeBytes,
            deviceAllocatableBytes = allocatableBytes,
            deviceTotalBytes = totalBytes,
            pressure = pressure,
            doneTasksCount = doneTasks,
            openTasksCount = openTasks,
            programsCount = programsCount,
            analyzedDocsCount = docsCount,
            traitsCount = traitsCount,
            mailboxCount = mailboxMsgs.size,
            processedMailboxCount = processedMailbox,
            finishedSessionsCount = finishedSessions,
            orphanTempFilesCount = orphanTmps.size,
            memoryBytes = memoryStats.bytes,
            estimatedReclaimableBytes = staleCacheBytes + tmpBytes + workspaceTempBytes + estBloatBytes,
            lastCompactionAtMs = maint.lastCompactionAtMs,
            lastFreedBytes = maint.lastFreedBytes,
            lastCompactionSummary = maint.lastCompactionSummary,
        )
    }

    fun compact(
        mode: CompactionMode = CompactionMode.COMPACT_SUMMARIZE,
        mailbox: AgentMailbox? = null,
        pruneSessionsCallback: ((maxFinishedKept: Int) -> Int)? = null,
        memoryDocs: MurMemoryDocs? = store?.memoryDocs,
    ): CompactionResult {
        val now = clockMs()
        val policy = policyFor(mode)
        val beforeBytes = totalTrackedBytes()

        var cacheDeleted = 0
        var tmpDeleted = 0
        var wsTempDeleted = 0
        var tasksArchived = 0
        var programsArchived = 0
        var docsTrimmed = 0
        var traitsTrimmed = 0
        var mailboxPruned = 0
        var sessionsPruned = 0
        var memDupesRemoved = 0
        var legacyMigrated = false

        // 1. Limpieza de archivos .tmp huérfanos en data/ y swarm/
        findOrphanTempFiles(now).forEach { file ->
            if (runCatching { file.delete() }.getOrDefault(false)) tmpDeleted++
        }

        // 2. Poda de caché temporal (TTS, descargas efímeras) por edad y presupuesto LRU
        cacheDeleted = sweepCache(now, policy.maxCacheAgeMs, policy.cacheBudgetBytes)

        // 3. Migración segura de legacy data/memory.md si existe
        val legacyMem = File(dataDir, "memory.md")
        if (legacyMem.exists() && memoryDocs != null) {
            val lines = runCatching {
                legacyMem.readLines().map { it.trim() }.filter { it.isNotBlank() }
            }.getOrDefault(emptyList())
            if (lines.isNotEmpty()) {
                lines.takeLast(20).forEach { line ->
                    runCatching { memoryDocs.appendBullet(MemoryDocKind.MEMORY, line) }
                }
            }
            if (runCatching { legacyMem.delete() }.getOrDefault(false)) {
                legacyMigrated = true
            }
        }

        // 4. Limpieza de buzón de sub-agentes (preserva PENDING y DELIVERED)
        if (mailbox != null) {
            mailboxPruned = mailbox.pruneProcessed(
                maxKept = policy.maxMailboxMessagesKept,
                maxProcessedAgeMs = policy.maxProcessedMailboxAgeMs,
            )
        }

        // 5. Compactación con resumen determinista (COMPACT_SUMMARIZE y AGGRESSIVE)
        if (mode != CompactionMode.SAFE_PRUNE) {
            val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()).toString()
            val localStore = store
            if (localStore != null) {
                // Tareas: protege TODAS las abiertas (todo/doing); resume y archiva las done antiguas
                val tasks = runCatching { localStore.readTasks() }.getOrDefault(emptyList())
                val open = tasks.filter { it.status != "done" }
                val done = tasks.filter { it.status == "done" }
                val keptDone = done.takeLast(policy.maxDoneTasksKept).map { task ->
                    if (task.notes.any { it.note.length > policy.maxTaskNoteChars }) {
                        task.copy(
                            notes = task.notes.takeLast(4).map { n ->
                                n.copy(note = n.note.take(policy.maxTaskNoteChars))
                            },
                        )
                    } else task
                }
                val archivedDone = if (done.size > policy.maxDoneTasksKept) {
                    done.dropLast(policy.maxDoneTasksKept)
                } else emptyList()

                if (archivedDone.isNotEmpty() || keptDone != done) {
                    if (archivedDone.isNotEmpty()) {
                        val rollup = buildTaskArchiveBullet(today, archivedDone)
                        runCatching { memoryDocs?.appendBullet(MemoryDocKind.MEMORY, rollup) }
                        appendArchiveLog(rollup)
                        tasksArchived = archivedDone.size
                    }
                    runCatching { localStore.replaceTasks(open + keptDone) }
                }

                // Programas: deduplica y resume excedentes antiguos
                val programs = runCatching { localStore.readPrograms() }.getOrDefault(emptyList())
                val dedupedPrograms = programs
                    .sortedByDescending { it.createdAtMs }
                    .distinctBy { it.id.lowercase() }
                if (dedupedPrograms.size > policy.maxProgramsKept || dedupedPrograms.size < programs.size) {
                    val keep = dedupedPrograms.take(policy.maxProgramsKept)
                    val archived = dedupedPrograms.drop(policy.maxProgramsKept)
                    if (archived.isNotEmpty()) {
                        val rollup = buildProgramArchiveBullet(today, archived)
                        runCatching { memoryDocs?.appendBullet(MemoryDocKind.MEMORY, rollup) }
                        appendArchiveLog(rollup)
                        programsArchived = archived.size
                    }
                    runCatching { localStore.replacePrograms(keep.sortedBy { it.createdAtMs }) }
                }

                // Resúmenes de documentos analizados (no borra archivos reales del usuario)
                val analyzed = runCatching { localStore.readAnalyzedDocuments() }.getOrDefault(emptyList())
                if (analyzed.size > policy.maxAnalyzedDocsKept) {
                    docsTrimmed = analyzed.size - policy.maxAnalyzedDocsKept
                    runCatching { localStore.replaceAnalyzedDocuments(analyzed.take(policy.maxAnalyzedDocsKept)) }
                }

                // Rasgos aprendidos: conserva los de mayor confianza/uso reciente
                val traits = runCatching { localStore.readLearnedTraits() }.getOrDefault(emptyList())
                if (traits.size > policy.maxTraitsKept) {
                    val keptTraits = traits
                        .sortedWith(
                            compareByDescending<com.example.domain.LearnedUserTrait> { it.confidence >= 0.80f }
                                .thenByDescending { it.updatedAtMs }
                                .thenByDescending { it.uses },
                        )
                        .take(policy.maxTraitsKept)
                    traitsTrimmed = traits.size - keptTraits.size
                    runCatching { localStore.replaceLearnedTraits(keptTraits) }
                }
            }

            // Sesiones finalizadas de sub-agentes
            if (pruneSessionsCallback != null) {
                sessionsPruned = runCatching {
                    pruneSessionsCallback(policy.maxFinishedSessionsKept)
                }.getOrDefault(0)
            }

            // Deduplicación y acotado de MEMORY.md (SOUL.md y USER.md quedan intactos)
            if (memoryDocs != null) {
                memDupesRemoved = memoryDocs.deduplicateAndCompact(
                    kind = MemoryDocKind.MEMORY,
                    maxBytes = policy.memoryTargetBytes,
                )
            }
        }

        // 6. En modo AGGRESSIVE limpia además temporales antiguos del workspace (*.tmp, *.log, *.bak, *.old)
        if (policy.pruneWorkspaceTempFiles) {
            findWorkspaceTempFiles(now).forEach { file ->
                if (runCatching { file.delete() }.getOrDefault(false)) wsTempDeleted++
            }
        }

        val afterBytes = totalTrackedBytes()
        val freed = (beforeBytes - afterBytes).coerceAtLeast(0L)
        val summary = buildSummaryText(
            mode = mode,
            freedBytes = freed,
            cacheDeleted = cacheDeleted,
            tmpDeleted = tmpDeleted,
            wsTempDeleted = wsTempDeleted,
            tasksArchived = tasksArchived,
            programsArchived = programsArchived,
            docsTrimmed = docsTrimmed,
            traitsTrimmed = traitsTrimmed,
            mailboxPruned = mailboxPruned,
            sessionsPruned = sessionsPruned,
            memDupesRemoved = memDupesRemoved,
            legacyMigrated = legacyMigrated,
        )
        persistMaintenanceState(
            MaintenanceState(
                lastCompactionAtMs = now,
                lastFreedBytes = freed,
                lastCompactionSummary = summary,
            ),
        )

        return CompactionResult(
            mode = mode,
            bytesBefore = beforeBytes,
            bytesAfter = afterBytes,
            bytesFreed = freed,
            cacheFilesDeleted = cacheDeleted,
            tempFilesDeleted = tmpDeleted,
            workspaceTempDeleted = wsTempDeleted,
            tasksArchivedCount = tasksArchived,
            programsArchivedCount = programsArchived,
            analyzedDocsTrimmed = docsTrimmed,
            traitsTrimmed = traitsTrimmed,
            mailboxMessagesPruned = mailboxPruned,
            sessionsPruned = sessionsPruned,
            memoryDuplicatesRemoved = memDupesRemoved,
            legacyMemoryMigrated = legacyMigrated,
            summaryText = summary,
            completedAtMs = now,
        )
    }

    private fun policyFor(mode: CompactionMode): CompactionPolicy = when (mode) {
        CompactionMode.SAFE_PRUNE -> CompactionPolicy(
            maxCacheAgeMs = 24 * 60 * 60_000L,
            cacheBudgetBytes = 10 * 1024 * 1024L,
            maxDoneTasksKept = Int.MAX_VALUE,
            maxTaskNoteChars = Int.MAX_VALUE,
            maxProgramsKept = Int.MAX_VALUE,
            maxAnalyzedDocsKept = Int.MAX_VALUE,
            maxTraitsKept = Int.MAX_VALUE,
            maxMailboxMessagesKept = 60,
            maxProcessedMailboxAgeMs = 3 * 24 * 60 * 60_000L,
            maxFinishedSessionsKept = Int.MAX_VALUE,
            memoryTargetBytes = MurMemoryDocs.MAX_DOC_BYTES,
            pruneWorkspaceTempFiles = false,
        )
        CompactionMode.COMPACT_SUMMARIZE -> CompactionPolicy(
            maxCacheAgeMs = 12 * 60 * 60_000L,
            cacheBudgetBytes = 6 * 1024 * 1024L,
            maxDoneTasksKept = 12,
            maxTaskNoteChars = 240,
            maxProgramsKept = 30,
            maxAnalyzedDocsKept = 15,
            maxTraitsKept = 50,
            maxMailboxMessagesKept = 40,
            maxProcessedMailboxAgeMs = 24 * 60 * 60_000L,
            maxFinishedSessionsKept = 10,
            memoryTargetBytes = 12 * 1024,
            pruneWorkspaceTempFiles = false,
        )
        CompactionMode.AGGRESSIVE -> CompactionPolicy(
            maxCacheAgeMs = 0L,
            cacheBudgetBytes = 0L,
            maxDoneTasksKept = 5,
            maxTaskNoteChars = 160,
            maxProgramsKept = 15,
            maxAnalyzedDocsKept = 8,
            maxTraitsKept = 35,
            maxMailboxMessagesKept = 20,
            maxProcessedMailboxAgeMs = 0L,
            maxFinishedSessionsKept = 5,
            memoryTargetBytes = 8 * 1024,
            pruneWorkspaceTempFiles = true,
        )
    }

    private fun buildTaskArchiveBullet(dateIso: String, archived: List<MurTask>): String {
        val titles = archived.takeLast(6).joinToString(", ") { it.title.take(40) }
        val extra = if (archived.size > 6) " (+${archived.size - 6} más)" else ""
        return "Archivo $dateIso: ${archived.size} tarea(s) completadas compactadas ($titles$extra)."
    }

    private fun buildProgramArchiveBullet(dateIso: String, archived: List<MurProgram>): String {
        val names = archived.take(5).joinToString(", ") { it.name.take(32) }
        val extra = if (archived.size > 5) " (+${archived.size - 5} más)" else ""
        return "Archivo $dateIso: ${archived.size} programa(s) antiguos resumidos ($names$extra)."
    }

    private fun appendArchiveLog(line: String) {
        runCatching {
            dataDir.mkdirs()
            val file = File(dataDir, "archive_digest.md")
            val next = buildString {
                if (file.exists()) {
                    append(file.readText().trimEnd())
                    append('\n')
                } else {
                    append("# Archivo compacto de MUR\n")
                }
                append("- ").append(line)
            }
            val capped = if (next.length > 16_000) {
                "# Archivo compacto de MUR\n" + next.takeLast(15_500).substringAfter('\n', next.takeLast(15_500))
            } else next
            file.writeText(capped)
        }
    }

    private fun sweepCache(now: Long, maxAgeMs: Long, budgetBytes: Long): Int {
        if (!cacheDir.exists()) return 0
        var deleted = 0
        val files = collectFiles(cacheDir, maxDepth = 5)
            .filterNot { it.name.endsWith(".lock") }
        val remaining = mutableListOf<File>()
        for (f in files) {
            val age = (now - f.lastModified()).coerceAtLeast(0L)
            if (maxAgeMs == 0L || age >= maxAgeMs) {
                if (runCatching { f.delete() }.getOrDefault(false)) deleted++
            } else {
                remaining += f
            }
        }
        var totalRemaining = remaining.sumOf { it.length() }
        if (totalRemaining > budgetBytes) {
            val oldestFirst = remaining.sortedBy { it.lastModified() }
            for (f in oldestFirst) {
                if (totalRemaining <= budgetBytes) break
                val size = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    deleted++
                    totalRemaining -= size
                }
            }
        }
        cleanupEmptySubdirs(cacheDir)
        return deleted
    }

    private fun findOrphanTempFiles(now: Long): List<File> {
        val thresholdMs = 10 * 60_000L
        return listOf(dataDir, swarmDir).flatMap { dir ->
            collectFiles(dir, maxDepth = 2).filter { file ->
                file.name.endsWith(".tmp") && (now - file.lastModified()) >= thresholdMs
            }
        }
    }

    private fun findWorkspaceTempFiles(now: Long): List<File> {
        val ageMs = 24 * 60 * 60_000L
        val tempExts = setOf("tmp", "bak", "old", "log")
        return collectFiles(workspaceDir, maxDepth = 6).filter { file ->
            val ext = file.extension.lowercase()
            ext in tempExts && (now - file.lastModified()) >= ageMs
        }
    }

    private fun estimateStaleCacheBytes(now: Long): Long {
        val twelveHours = 12 * 60 * 60_000L
        return collectFiles(cacheDir, maxDepth = 5)
            .filter { (now - it.lastModified()) >= twelveHours }
            .sumOf { it.length() }
    }

    private fun totalTrackedBytes(): Long = listOf(
        cacheDir,
        workspaceDir,
        dataDir,
        memoryDir,
        skillsDir,
        swarmDir,
        avatarsDir,
    ).sumOf { scanDir(it).bytes }

    private data class DirStats(val bytes: Long, val files: Int)

    private fun scanDir(dir: File): DirStats {
        val all = collectFiles(dir, maxDepth = 6)
        return DirStats(bytes = all.sumOf { it.length() }, files = all.size)
    }

    private fun collectFiles(root: File, maxDepth: Int): List<File> {
        if (!root.exists() || !root.isDirectory) return emptyList()
        val out = mutableListOf<File>()
        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth || out.size >= 1500) return
            val children = runCatching { dir.listFiles() }.getOrNull() ?: return
            for (child in children) {
                if (child.isFile) out += child
                else if (child.isDirectory) walk(child, depth + 1)
            }
        }
        walk(root, 0)
        return out
    }

    private fun cleanupEmptySubdirs(root: File) {
        if (!root.exists() || !root.isDirectory) return
        val children = runCatching { root.listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (child.isDirectory) {
                cleanupEmptySubdirs(child)
                if (child.listFiles().isNullOrEmpty()) {
                    runCatching { child.delete() }
                }
            }
        }
    }

    private fun queryDeviceSpace(): Triple<Long, Long, Long> {
        var free = 0L
        var total = 0L
        var allocatable = 0L
        runCatching {
            val stat = StatFs(filesDir.absolutePath)
            free = stat.availableBytes
            total = stat.totalBytes
        }
        val ctx = context
        if (ctx != null) {
            runCatching {
                val sm = ctx.getSystemService(StorageManager::class.java)
                val uuid = sm.getUuidForPath(filesDir)
                allocatable = sm.getAllocatableBytes(uuid)
            }
        }
        return Triple(free, total, allocatable)
    }

    private fun classifyPressure(
        appTotalBytes: Long,
        workspaceBytes: Long,
        cacheBytes: Long,
        effectiveFreeBytes: Long,
        doneTasksCount: Int,
        processedMailboxCount: Int,
        analyzedDocsCount: Int,
    ): StoragePressureLevel {
        val mb = 1024L * 1024L
        if (appTotalBytes >= 140 * mb || (effectiveFreeBytes in 1L until 350 * mb)) {
            return StoragePressureLevel.CRITICAL
        }
        if (appTotalBytes >= 80 * mb || (effectiveFreeBytes in 1L until 750 * mb)) {
            return StoragePressureLevel.HIGH
        }
        if (
            appTotalBytes >= 40 * mb ||
            workspaceBytes >= 15 * mb ||
            cacheBytes >= 12 * mb ||
            (effectiveFreeBytes in 1L until 1500 * mb) ||
            doneTasksCount > 20 ||
            processedMailboxCount > 50 ||
            analyzedDocsCount > 18
        ) {
            return StoragePressureLevel.MODERATE
        }
        return StoragePressureLevel.HEALTHY
    }

    private fun buildSummaryText(
        mode: CompactionMode,
        freedBytes: Long,
        cacheDeleted: Int,
        tmpDeleted: Int,
        wsTempDeleted: Int,
        tasksArchived: Int,
        programsArchived: Int,
        docsTrimmed: Int,
        traitsTrimmed: Int,
        mailboxPruned: Int,
        sessionsPruned: Int,
        memDupesRemoved: Int,
        legacyMigrated: Boolean,
    ): String {
        val parts = mutableListOf<String>()
        if (cacheDeleted > 0) parts += "$cacheDeleted archivo(s) de caché"
        if (tmpDeleted > 0) parts += "$tmpDeleted temporal(es) huérfano(s)"
        if (wsTempDeleted > 0) parts += "$wsTempDeleted temporal(es) del PC"
        if (tasksArchived > 0) parts += "$tasksArchived tarea(s) resumidas"
        if (programsArchived > 0) parts += "$programsArchived programa(s) archivados"
        if (docsTrimmed > 0) parts += "$docsTrimmed resumen(es) antiguos"
        if (traitsTrimmed > 0) parts += "$traitsTrimmed rasgo(s) de baja prioridad"
        if (mailboxPruned > 0) parts += "$mailboxPruned msg(s) del buzón"
        if (sessionsPruned > 0) parts += "$sessionsPruned sesión(es) de sub-agentes"
        if (memDupesRemoved > 0) parts += "$memDupesRemoved duplicado(s) en MEMORY.md"
        if (legacyMigrated) parts += "memoria antigua migrada"
        return if (parts.isEmpty()) {
            "${mode.labelEs}: todo ya estaba limpio y compacto."
        } else {
            "${mode.labelEs}: liberados ${StorageReport.formatBytes(freedBytes)} (${parts.joinToString(", ")})."
        }
    }

    private fun loadMaintenanceState(): MaintenanceState {
        if (!maintenanceFile.exists()) return MaintenanceState()
        return runCatching {
            json.decodeFromString<MaintenanceState>(maintenanceFile.readText())
        }.getOrDefault(MaintenanceState())
    }

    private fun persistMaintenanceState(state: MaintenanceState) {
        runCatching {
            dataDir.mkdirs()
            val tmp = File(dataDir, "${maintenanceFile.name}.tmp")
            val payload = json.encodeToString(state)
            tmp.writeText(payload)
            if (!tmp.renameTo(maintenanceFile)) {
                maintenanceFile.writeText(payload)
                tmp.delete()
            }
        }
    }
}
