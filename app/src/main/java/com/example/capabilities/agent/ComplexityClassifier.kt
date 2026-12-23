package com.example.capabilities.agent

import kotlinx.serialization.Serializable

/**
 * Nivel de complejidad del turno o tarea para enrutar entre modelos del clúster
 * sin desperdiciar cuota ni latencia en acciones simples.
 */
@Serializable
enum class TaskComplexityTier(val id: String, val level: Int, val labelEs: String) {
    FAST("fast", 0, "Rápido (T0)"),
    STANDARD("standard", 1, "Estándar (T1)"),
    COMPLEX("complex", 2, "Complejo (T2)");
}

data class ComplexityAssessment(
    val tier: TaskComplexityTier,
    val reason: String,
    val suggestedRole: SubAgentRole,
    val needsSwarm: Boolean,
)

/**
 * Clasificador determinista (0 tokens, 0 ms) compartido por el cerebro principal
 * ([com.example.data.MurBrainRepository]) y el orquestador ([MurAgentOrchestrator]).
 */
object ComplexityClassifier {

    private val FAST_KEYWORDS = listOf(
        "hola", "buenas", "hey", "holi", "gracias", "ok", "vale", "listo",
        "hora", "fecha", "día", "dia", "año", "ano", "dónde estoy", "donde estoy",
        "ubicación", "ubicacion", "clima", "temperatura", "volumen", "brillo",
        "linterna", "pausa", "reproduce", "silencia", "estado", "resume corto",
        "qué ves", "que ves", "batería", "bateria", "temporizador",
    )

    private val COMPLEX_KEYWORDS = listOf(
        "programa", "código", "codigo", "debug", "depura", "arquitectura",
        "swarm", "enjambre", "harness", "múltiples", "multiples", "varios agentes",
        "en paralelo", "investiga a fondo", "compara", "diseña", "disena",
        "implementa", "refactoriza", "migra", "corrige", "optimiza", "audita",
        "instala", "servidor", "linux", "ssh", "termux", "python", "node",
        "reporte", "informe", "pdf", "docx", "word", "documento completo",
        "plan de", "paso a paso", "sistema completo", "algoritmo", "error",
    )

    private val CODER_KEYWORDS = listOf(
        "código", "codigo", "script", "programa", "bug", "error", "debug",
        "depura", "python", "javascript", "node", "bash", "shell", "ssh",
        "linux", "termux", "api", "json", "html", "css", "app", "kotlin",
        "harness", "test", "compila",
    )

    private val WRITER_KEYWORDS = listOf(
        "redacta", "escribe un informe", "pdf", "docx", "word", "documento",
        "carta", "contrato", "propuesta", "ensayo", "resumen ejecutivo",
    )

    private val RESEARCH_KEYWORDS = listOf(
        "investiga", "busca", "compara", "fuentes", "noticias", "ayer",
        "último", "ultimo", "precios", "opciones", "alternativas", "estudia",
    )

    fun classify(
        text: String,
        explicitRole: SubAgentRole? = null,
        toolRoundsHint: Int = 0,
    ): ComplexityAssessment {
        val clean = text.trim()
        val lower = clean.lowercase()
        val wordCount = clean.split(Regex("\\s+")).count { it.isNotBlank() }

        val role = explicitRole ?: when {
            CODER_KEYWORDS.any { it in lower } -> SubAgentRole.CODER
            WRITER_KEYWORDS.any { it in lower } -> SubAgentRole.WRITER
            RESEARCH_KEYWORDS.any { it in lower } -> SubAgentRole.RESEARCHER
            else -> SubAgentRole.GENERAL
        }

        val complexHits = COMPLEX_KEYWORDS.count { it in lower }
        val hasMultiStepMarkers = listOf(" y luego ", " además ", " ademas ", " también ", " tambien ", "1.", "2.")
            .count { it in lower } >= 2
        val needsSwarm = complexHits >= 2 && (wordCount >= 18 || hasMultiStepMarkers || "enjambre" in lower || "swarm" in lower || "paralelo" in lower)

        val tier = when {
            toolRoundsHint >= 4 || complexHits >= 1 && (wordCount >= 12 || role == SubAgentRole.CODER || hasMultiStepMarkers) ->
                TaskComplexityTier.COMPLEX
            needsSwarm || "harness" in lower || "arquitectura" in lower || "implementa" in lower || "depura" in lower ->
                TaskComplexityTier.COMPLEX
            wordCount <= 8 && FAST_KEYWORDS.any { lower.startsWith(it) || it in lower } ->
                TaskComplexityTier.FAST
            wordCount <= 5 && complexHits == 0 ->
                TaskComplexityTier.FAST
            else -> TaskComplexityTier.STANDARD
        }

        val reason = when (tier) {
            TaskComplexityTier.FAST -> "Interacción breve o consulta directa"
            TaskComplexityTier.COMPLEX -> if (needsSwarm) {
                "Tarea compleja multi-paso apta para enjambre"
            } else {
                "Tarea técnica o de análisis profundo (${role.labelEs})"
            }
            TaskComplexityTier.STANDARD -> "Tarea cotidiana de dificultad media"
        }

        return ComplexityAssessment(
            tier = tier,
            reason = reason,
            suggestedRole = role,
            needsSwarm = needsSwarm,
        )
    }

    /** Atajo para determinar si una respuesta indica que ocurrió un error técnico real. */
    fun looksLikeTechnicalError(output: String): Boolean {
        val lower = output.lowercase()
        return "[error]" in lower ||
            "exception" in lower ||
            "traceback" in lower ||
            Regex("\\b(?:syntax|type|reference|range|value|import|module|name|key|index|attribute|runtime)error\\b").containsMatchIn(lower) ||
            Regex("\\[c[oó]digo de salida:\\s*[1-9]\\d*\\]").containsMatchIn(lower) ||
            ("no se pudo" in lower && "archivo" in lower) ||
            "cancelado por tiempo" in lower
    }

    /**
     * Autogenera puntos de aceptación de resultados verificables según el objetivo y el rol del sub-agente,
     * garantizando que las tareas largas tengan hitos claros y no se pierdan ante desconexiones.
     */
    fun generateAcceptanceCheckpoints(goal: String, role: SubAgentRole = SubAgentRole.GENERAL): List<String> {
        val clean = goal.trim()
        val lower = clean.lowercase()
        val checkpoints = mutableListOf<String>()

        // 1. Integridad técnica
        checkpoints += "Ejecución sin errores técnicos críticos, excepciones de red o bloqueos de sintaxis."

        // 2. Criterios según especialidad
        when (role) {
            SubAgentRole.CODER -> {
                checkpoints += "Código o script generado con lógica completa y sintaxis verificada."
                if ("archivo" in lower || "guardar" in lower || "crear" in lower || "script" in lower || "directorio" in lower) {
                    checkpoints += "Archivos creados o modificados en el workspace con contenido íntegro."
                }
            }
            SubAgentRole.RESEARCHER -> {
                checkpoints += "Extracción y verificación de datos o fuentes confiables sobre el tema."
                checkpoints += "Estructuración de hallazgos con detalles precisos y referencias contrastadas."
            }
            SubAgentRole.WRITER -> {
                checkpoints += "Redacción completa y coherente ajustada al formato y tono solicitado."
                checkpoints += "Documento entregado sin omisiones ni marcadores incompletos."
            }
            SubAgentRole.PRESENTER -> {
                checkpoints += "Presentación HTML offline generada con imágenes realmente incrustadas."
                checkpoints += "Integridad verificada sin enlaces rotos externos."
            }
            SubAgentRole.MESSAGING -> {
                checkpoints += "Consulta o respuesta verificada en la aplicación correspondiente sin duplicados."
            }
            SubAgentRole.MEDIA -> {
                checkpoints += "Contenido multimedia o página web cargada y verificada en pantalla."
            }
            SubAgentRole.SWARM -> {
                checkpoints += "Comunicación o verificación completada con atribución clara del par/externo y sin filtrar datos privados."
            }
            SubAgentRole.SYSTEM -> {
                checkpoints += "Estado del dispositivo o ajuste verificado sin comprometer permisos ni Sentinel."
            }
            SubAgentRole.GENERAL -> {
                if ("archivo" in lower || "descarga" in lower || "guarda" in lower) {
                    checkpoints += "Artefactos generados guardados en almacenamiento local persistente."
                }
                if ("busca" in lower || "investiga" in lower || "consulta" in lower) {
                    checkpoints += "Datos o información recopilada verificada contra fuentes."
                }
                checkpoints += "Cumplimiento integral del objetivo solicitado por el usuario."
            }
        }

        // 3. Verificación de resultado final accionable
        checkpoints += "Resumen claro, accionable y verificable de la tarea finalizada."

        return checkpoints.distinct()
    }
}
