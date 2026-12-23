package com.example.capabilities.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class PlanStage(val labelEs: String) {
    ANALYSIS("Análisis"),
    PREPARATION("Preparación"),
    EXECUTION("Ejecución"),
    VERIFICATION("Verificación"),
    DELIVERY("Entrega"),
}

@Serializable
enum class SubtaskStatus(val labelEs: String) {
    PENDING("Pendiente"),
    IN_PROGRESS("En progreso"),
    DONE("Completada"),
    BLOCKED("Bloqueada"),
    SKIPPED("Omitida"),
}

@Serializable
data class PlanSubtask(
    val id: String,
    val title: String,
    val stage: PlanStage,
    val status: SubtaskStatus = SubtaskStatus.PENDING,
    val essential: Boolean = true,
    val dependsOn: List<String> = emptyList(),
    val requiredTool: String = "",
    val suggestedTier: TaskComplexityTier = TaskComplexityTier.STANDARD,
    val acceptanceCriteria: String = "",
    val evidence: String = "",
    val resultSummary: String = "",
    val blockerReason: String = "",
    val attempts: Int = 0,
    val maxAttempts: Int = 3,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class PlanRevision(
    val version: Int,
    val atMs: Long = System.currentTimeMillis(),
    val reason: String,
    val changeSummary: String,
)

@Serializable
data class TaskPlan(
    val planId: String,
    val originalGoal: String,
    val expectedOutcome: String,
    val requirements: List<String> = emptyList(),
    val subtasks: List<PlanSubtask> = emptyList(),
    val acceptanceCriteria: List<String> = emptyList(),
    val version: Int = 1,
    val revisions: List<PlanRevision> = emptyList(),
    val verified: Boolean = false,
    val blockerSummary: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    fun progressRatio(): Float {
        val essential = subtasks.filter { it.essential }
        if (essential.isEmpty()) return 0f
        val done = essential.count { it.status == SubtaskStatus.DONE }
        return done.toFloat() / essential.size.toFloat()
    }

    fun isBlocked(): Boolean = subtasks.any { it.essential && it.status == SubtaskStatus.BLOCKED }
}

data class PlanVerificationReport(
    val verified: Boolean,
    val completedEssential: Int,
    val totalEssential: Int,
    val pendingSubtasks: List<String>,
    val missingEvidence: List<String>,
    val blockers: List<String>,
    val summary: String,
)

/**
 * Planificador autónomo y verificador estricto de tareas (V2.0):
 * - Genera automáticamente un plan estructurado por etapas y dependencias para toda tarea nueva.
 * - Permite adaptar, ampliar o reorganizar el plan en ejecución conservando el objetivo original
 *   e impidiendo eliminar u omitir subtareas indispensables (`essential = true`).
 * - Impide declarar una tarea como completada sin evidencia verificable en cada hito esencial.
 */
object AutonomousTaskPlanner {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun generatePlan(
        goal: String,
        description: String = "",
        explicitAcceptance: String = "",
        roleHint: SubAgentRole? = null,
    ): TaskPlan {
        val cleanGoal = goal.trim()
        val combined = "$cleanGoal ${description.trim()}".trim()
        val lower = combined.lowercase()
        val assessment = ComplexityClassifier.classify(combined, explicitRole = roleHint)
        val role = roleHint ?: assessment.suggestedRole
        val planId = "plan_${java.lang.Long.toString(System.currentTimeMillis(), 36)}"

        val isPresentation = listOf("presentación", "presentacion", "diapositiva", "slides", "deck", "powerpoint", "ppt").any { it in lower }
        val isResearch = role == SubAgentRole.RESEARCHER || listOf("investiga", "busca", "compara", "fuente", "análisis", "analisis").any { it in lower }
        val isCode = role == SubAgentRole.CODER || listOf("código", "codigo", "script", "programa", "app", "bug", "error", "api").any { it in lower }
        val isDoc = role == SubAgentRole.WRITER || listOf("documento", "informe", "pdf", "docx", "word", "redacta", "carta").any { it in lower }

        val requirements = buildList {
            add("Objetivo principal: ${cleanGoal.take(180)}")
            if (description.isNotBlank()) add("Contexto/detalle: ${description.trim().take(200)}")
            if (explicitAcceptance.isNotBlank()) add("Criterio solicitado: ${explicitAcceptance.trim().take(180)}")
            if (isPresentation) add("Incluir imágenes reales incrustadas (sin depender de enlaces externos)")
            if (isResearch) add("Contrastar datos con fuentes verificables")
            if (isCode) add("Validar sintaxis y ejecución sin errores técnicos")
            if (isDoc) add("Entregar archivo persistido y completo")
        }

        val subtasks = mutableListOf<PlanSubtask>()

        // Etapa 1: Análisis
        subtasks += PlanSubtask(
            id = "st_1",
            title = "Analizar objetivo, alcance y requisitos",
            stage = PlanStage.ANALYSIS,
            essential = true,
            dependsOn = emptyList(),
            requiredTool = "",
            suggestedTier = TaskComplexityTier.FAST,
            acceptanceCriteria = "Alcance, restricciones y entregable esperado definidos claramente.",
        )

        // Etapas 2 y 3: según dominio
        when {
            isPresentation -> {
                subtasks += PlanSubtask(
                    id = "st_2",
                    title = "Estructurar diapositivas y requerimientos visuales",
                    stage = PlanStage.PREPARATION,
                    dependsOn = listOf("st_1"),
                    requiredTool = "web_search",
                    suggestedTier = TaskComplexityTier.STANDARD,
                    acceptanceCriteria = "Guion de diapositivas con títulos, puntos clave y referencias visuales definidos.",
                )
                subtasks += PlanSubtask(
                    id = "st_3",
                    title = "Obtener e incrustar imágenes reales en la presentación",
                    stage = PlanStage.EXECUTION,
                    dependsOn = listOf("st_2"),
                    requiredTool = "presentation_generate",
                    suggestedTier = TaskComplexityTier.STANDARD,
                    acceptanceCriteria = "Archivo HTML autónomo exportado con imágenes Base64 incrustadas (0 enlaces externos rotos).",
                )
                subtasks += PlanSubtask(
                    id = "st_4",
                    title = "Verificar archivo, integridad de imágenes y apertura offline",
                    stage = PlanStage.VERIFICATION,
                    dependsOn = listOf("st_3"),
                    requiredTool = "presentation_generate",
                    suggestedTier = TaskComplexityTier.FAST,
                    acceptanceCriteria = "Reporte de verificación confirma conteo de diapositivas e imágenes decodificables.",
                )
            }
            isCode -> {
                subtasks += PlanSubtask(
                    id = "st_2",
                    title = "Inspeccionar archivos/entorno y diseñar cambios",
                    stage = PlanStage.PREPARATION,
                    dependsOn = listOf("st_1"),
                    requiredTool = "pc_file",
                    suggestedTier = TaskComplexityTier.STANDARD,
                    acceptanceCriteria = "Archivos objetivo y estrategia técnica confirmados.",
                )
                subtasks += PlanSubtask(
                    id = "st_3",
                    title = "Implementar solución técnica completa",
                    stage = PlanStage.EXECUTION,
                    dependsOn = listOf("st_2"),
                    requiredTool = "pc_shell",
                    suggestedTier = TaskComplexityTier.COMPLEX,
                    acceptanceCriteria = "Cambios escritos sin marcadores pendientes ni errores de sintaxis.",
                )
                subtasks += PlanSubtask(
                    id = "st_4",
                    title = "Ejecutar pruebas y verificar funcionamiento real",
                    stage = PlanStage.VERIFICATION,
                    dependsOn = listOf("st_3"),
                    requiredTool = "pc_shell",
                    suggestedTier = TaskComplexityTier.STANDARD,
                    acceptanceCriteria = "Código de salida 0 y salida verificada sin excepciones.",
                )
            }
            isResearch -> {
                subtasks += PlanSubtask(
                    id = "st_2",
                    title = "Recopilar información de fuentes confiables",
                    stage = PlanStage.PREPARATION,
                    dependsOn = listOf("st_1"),
                    requiredTool = "web_search",
                    suggestedTier = TaskComplexityTier.STANDARD,
                    acceptanceCriteria = "Múltiples fuentes consultadas con datos concretos.",
                )
                subtasks += PlanSubtask(
                    id = "st_3",
                    title = "Sintetizar y contrastar hallazgos clave",
                    stage = PlanStage.EXECUTION,
                    dependsOn = listOf("st_2"),
                    requiredTool = "web_fetch",
                    suggestedTier = TaskComplexityTier.STANDARD,
                    acceptanceCriteria = "Conclusiones sustentadas con referencias verificables.",
                )
                subtasks += PlanSubtask(
                    id = "st_4",
                    title = "Verificar exactitud y ausencia de omisiones",
                    stage = PlanStage.VERIFICATION,
                    dependsOn = listOf("st_3"),
                    requiredTool = "",
                    suggestedTier = TaskComplexityTier.FAST,
                    acceptanceCriteria = "Todos los puntos de la consulta quedan respondidos con respaldo.",
                )
            }
            isDoc -> {
                subtasks += PlanSubtask(
                    id = "st_2",
                    title = "Reunir contenido y definir estructura del documento",
                    stage = PlanStage.PREPARATION,
                    dependsOn = listOf("st_1"),
                    requiredTool = "web_search",
                    suggestedTier = TaskComplexityTier.STANDARD,
                    acceptanceCriteria = "Secciones y datos principales organizados.",
                )
                subtasks += PlanSubtask(
                    id = "st_3",
                    title = "Redactar y guardar documento completo",
                    stage = PlanStage.EXECUTION,
                    dependsOn = listOf("st_2"),
                    requiredTool = "pc_doc",
                    suggestedTier = TaskComplexityTier.STANDARD,
                    acceptanceCriteria = "Archivo creado y guardado en almacenamiento persistente.",
                )
                subtasks += PlanSubtask(
                    id = "st_4",
                    title = "Verificar integridad y formato del entregable",
                    stage = PlanStage.VERIFICATION,
                    dependsOn = listOf("st_3"),
                    requiredTool = "pc_file",
                    suggestedTier = TaskComplexityTier.FAST,
                    acceptanceCriteria = "Archivo legible, no vacío y sin secciones incompletas.",
                )
            }
            else -> {
                subtasks += PlanSubtask(
                    id = "st_2",
                    title = "Ejecutar acciones necesarias con las herramientas adecuadas",
                    stage = PlanStage.EXECUTION,
                    dependsOn = listOf("st_1"),
                    requiredTool = "",
                    suggestedTier = assessment.tier,
                    acceptanceCriteria = "Acciones ejecutadas con resultado real comprobable.",
                )
                subtasks += PlanSubtask(
                    id = "st_3",
                    title = "Verificar cumplimiento del objetivo solicitado",
                    stage = PlanStage.VERIFICATION,
                    dependsOn = listOf("st_2"),
                    requiredTool = "",
                    suggestedTier = TaskComplexityTier.FAST,
                    acceptanceCriteria = "Evidencia real confirma que el resultado satisface el pedido.",
                )
            }
        }

        // Etapa final: Entrega
        val lastPrevId = subtasks.last().id
        subtasks += PlanSubtask(
            id = "st_${subtasks.size + 1}",
            title = "Entregar resultado final verificado al usuario",
            stage = PlanStage.DELIVERY,
            essential = true,
            dependsOn = listOf(lastPrevId),
            requiredTool = "",
            suggestedTier = TaskComplexityTier.FAST,
            acceptanceCriteria = "Resumen claro con artefactos/evidencia y sin falsos completados.",
        )

        val autoCriteria = buildList {
            if (explicitAcceptance.isNotBlank()) add(explicitAcceptance.trim())
            addAll(ComplexityClassifier.generateAcceptanceCheckpoints(cleanGoal, role))
        }.distinct()

        return TaskPlan(
            planId = planId,
            originalGoal = cleanGoal,
            expectedOutcome = explicitAcceptance.trim().ifBlank { "Entrega verificada de: ${cleanGoal.take(140)}" },
            requirements = requirements,
            subtasks = subtasks,
            acceptanceCriteria = autoCriteria,
            version = 1,
            revisions = listOf(
                PlanRevision(
                    version = 1,
                    reason = "Planificación inicial automática",
                    changeSummary = "${subtasks.size} subtareas en ${subtasks.map { it.stage }.distinct().size} etapas",
                ),
            ),
        )
    }

    /**
     * Modifica dinámicamente un plan existente durante la ejecución:
     * - Conserva SIEMPRE `originalGoal` intacto.
     * - Impide omitir o eliminar subtareas marcadas `essential = true`.
     * - Registra la revisión en el historial auditado (`revisions`).
     */
    fun revisePlan(
        plan: TaskPlan,
        reason: String,
        addSubtasks: List<PlanSubtask> = emptyList(),
        markSkippedIds: Set<String> = emptySet(),
    ): Result<TaskPlan> {
        val cleanReason = reason.trim().ifBlank { "Ajuste adaptativo durante la ejecución" }
        val forbiddenSkips = plan.subtasks.filter { it.id in markSkippedIds && it.essential }
        if (forbiddenSkips.isNotEmpty()) {
            return Result.failure(
                IllegalArgumentException(
                    "No se pueden omitir subtareas indispensables: ${forbiddenSkips.joinToString { it.title }}",
                ),
            )
        }

        val updatedExisting = plan.subtasks.map { st ->
            if (st.id in markSkippedIds) st.copy(status = SubtaskStatus.SKIPPED, updatedAtMs = System.currentTimeMillis())
            else st
        }
        val existingIds = updatedExisting.map { it.id }.toSet()
        val safeAdded = addSubtasks.filter { it.id !in existingIds }
        val nextVersion = plan.version + 1
        val summary = buildString {
            if (safeAdded.isNotEmpty()) append("Añadidas ${safeAdded.size} subtarea(s)")
            if (markSkippedIds.isNotEmpty()) {
                if (isNotEmpty()) append("; ")
                append("Omitidas ${markSkippedIds.size} no esenciales")
            }
            if (isEmpty()) append("Revisión registrada")
        }

        return Result.success(
            plan.copy(
                originalGoal = plan.originalGoal, // Inmutable
                subtasks = updatedExisting + safeAdded,
                version = nextVersion,
                revisions = plan.revisions + PlanRevision(version = nextVersion, reason = cleanReason, changeSummary = summary),
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    /** Actualiza el estado y evidencia de una subtarea sin repetir las ya completadas. */
    fun updateSubtask(
        plan: TaskPlan,
        subtaskId: String,
        status: SubtaskStatus,
        evidence: String = "",
        summary: String = "",
        blockerReason: String = "",
    ): TaskPlan {
        val now = System.currentTimeMillis()
        val nextSubtasks = plan.subtasks.map { st ->
            if (!st.id.equals(subtaskId.trim(), ignoreCase = true)) {
                st
            } else {
                // Evita retroceder una subtarea completada con evidencia si se intenta marcar pendiente por accidente
                val keepDone = st.status == SubtaskStatus.DONE && st.evidence.isNotBlank() && status == SubtaskStatus.PENDING
                val finalStatus = if (keepDone) SubtaskStatus.DONE else status
                st.copy(
                    status = finalStatus,
                    evidence = evidence.trim().ifBlank { st.evidence },
                    resultSummary = summary.trim().ifBlank { st.resultSummary },
                    blockerReason = if (finalStatus == SubtaskStatus.BLOCKED) blockerReason.trim().ifBlank { st.blockerReason } else "",
                    attempts = if (finalStatus == SubtaskStatus.IN_PROGRESS) st.attempts + 1 else st.attempts,
                    updatedAtMs = now,
                )
            }
        }
        val blockerAgg = nextSubtasks
            .filter { it.status == SubtaskStatus.BLOCKED }
            .joinToString("; ") { "${it.id}: ${it.blockerReason.ifBlank { "sin detalle" }}" }
        return plan.copy(
            subtasks = nextSubtasks,
            blockerSummary = blockerAgg,
            updatedAtMs = now,
        )
    }

    /** Devuelve las subtareas listas para ejecutarse ahora mismo (dependencias satisfechas y no terminadas). */
    fun nextRunnableSubtasks(plan: TaskPlan): List<PlanSubtask> {
        val doneIds = plan.subtasks
            .filter { it.status == SubtaskStatus.DONE || it.status == SubtaskStatus.SKIPPED }
            .map { it.id }
            .toSet()
        return plan.subtasks.filter { st ->
            (st.status == SubtaskStatus.PENDING || st.status == SubtaskStatus.IN_PROGRESS) &&
                st.dependsOn.all { dep -> dep in doneIds }
        }
    }

    /**
     * Gate estricto de finalización:
     * prohíbe declarar una tarea como terminada si falta alguna subtarea esencial,
     * si existe algún bloqueo activo o si no hay evidencia verificable.
     */
    fun verifyCompletion(plan: TaskPlan): PlanVerificationReport {
        val essential = plan.subtasks.filter { it.essential }
        val completed = essential.filter { it.status == SubtaskStatus.DONE }
        val pending = essential.filter { it.status != SubtaskStatus.DONE && it.status != SubtaskStatus.BLOCKED }
            .map { "${it.id} (${it.status.labelEs}): ${it.title}" }
        val blockers = essential.filter { it.status == SubtaskStatus.BLOCKED }
            .map { "${it.id}: ${it.blockerReason.ifBlank { "bloqueo técnico/externo" }}" }
        val missingEvidence = completed.filter { it.evidence.isBlank() }
            .map { "${it.id}: ${it.title}" }

        val verified = essential.isNotEmpty() &&
            pending.isEmpty() &&
            blockers.isEmpty() &&
            missingEvidence.isEmpty()

        val summary = when {
            verified -> "VERIFICADO: ${completed.size}/${essential.size} hitos esenciales completados con evidencia real."
            blockers.isNotEmpty() -> "BLOQUEADO: ${blockers.size} bloqueo(s) impiden finalizar (${blockers.joinToString("; ")})."
            else -> "NO VERIFICADO: ${completed.size}/${essential.size} hitos listos. Pendientes: ${pending.size}, sin evidencia: ${missingEvidence.size}."
        }

        return PlanVerificationReport(
            verified = verified,
            completedEssential = completed.size,
            totalEssential = essential.size,
            pendingSubtasks = pending,
            missingEvidence = missingEvidence,
            blockers = blockers,
            summary = summary,
        )
    }

    /** Genera contexto conciso de recuperación para continuar tras pausa o fallo sin repetir pasos ya hechos. */
    fun buildRecoveryContext(plan: TaskPlan): String = buildString {
        appendLine("PLAN ACTIVO (${plan.planId} v${plan.version}) — Objetivo: ${plan.originalGoal}")
        val done = plan.subtasks.filter { it.status == SubtaskStatus.DONE }
        if (done.isNotEmpty()) {
            appendLine("SUBTAREAS YA COMPLETADAS (NO repetir):")
            done.forEach { appendLine("  ✓ ${it.id}: ${it.title} — evidencia: ${it.evidence.take(100)}") }
        }
        val blocked = plan.subtasks.filter { it.status == SubtaskStatus.BLOCKED }
        if (blocked.isNotEmpty()) {
            appendLine("BLOQUEOS DETECTADOS:")
            blocked.forEach { appendLine("  ⛔ ${it.id}: ${it.title} — ${it.blockerReason.take(120)}") }
        }
        val runnable = nextRunnableSubtasks(plan)
        if (runnable.isNotEmpty()) {
            appendLine("SIGUIENTES SUBTAREAS EJECUTABLES:")
            runnable.forEach {
                val toolHint = if (it.requiredTool.isNotBlank()) " [tool: ${it.requiredTool}]" else ""
                appendLine("  → ${it.id} (${it.stage.labelEs}, ${it.suggestedTier.labelEs})$toolHint: ${it.title}")
            }
        }
    }.trim()

    fun formatCompact(plan: TaskPlan): String = buildString {
        val report = verifyCompletion(plan)
        appendLine("Plan ${plan.planId} (v${plan.version}) · ${report.completedEssential}/${report.totalEssential} esenciales · ${if (report.verified) "VERIFICADO" else if (plan.isBlocked()) "BLOQUEADO" else "EN CURSO"}")
        plan.subtasks.forEach { st ->
            val icon = when (st.status) {
                SubtaskStatus.DONE -> "✓"
                SubtaskStatus.IN_PROGRESS -> "◐"
                SubtaskStatus.BLOCKED -> "⛔"
                SubtaskStatus.SKIPPED -> "↷"
                SubtaskStatus.PENDING -> "○"
            }
            val ev = if (st.evidence.isNotBlank()) " [ev: ${st.evidence.take(60)}]" else if (st.blockerReason.isNotBlank()) " [bloq: ${st.blockerReason.take(60)}]" else ""
            appendLine("$icon ${st.id} [${st.stage.labelEs}] ${st.title}$ev")
        }
    }.trim()

    fun encode(plan: TaskPlan): String = runCatching { json.encodeToString(plan) }.getOrDefault("")
    fun decode(raw: String): TaskPlan? = if (raw.isBlank()) null else runCatching { json.decodeFromString<TaskPlan>(raw) }.getOrNull()
}
