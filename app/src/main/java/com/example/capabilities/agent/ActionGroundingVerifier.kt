package com.example.capabilities.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.text.Normalizer

/**
 * Registro verificable de una herramienta ejecutada y su efecto real observado.
 * Implementa el principio causal "sin efecto no hay causa": solo se reconoce
 * una acción cuando existe una invocación real y su salida observable.
 */
@Serializable
data class ActionEffectRecord(
    val toolName: String,
    val argsSummary: String = "",
    val outcomeSummary: String = "",
    val succeeded: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis(),
)

sealed interface GroundingVerdict {
    data object Passed : GroundingVerdict
    data class NeedsReflexion(
        val reason: String,
        val critiquePrompt: String,
        val requireTools: Boolean = true,
        val claimedUnverifiedAction: Boolean = false,
        val failedCriticalTools: Boolean = false,
    ) : GroundingVerdict
}

/**
 * Verificador determinista (0 tokens en pasadas válidas) inspirado en ReAct + Post-Condition Check
 * + Reflexion para evitar que MUR alucine acciones que nunca ejecutó o anuncie éxito cuando
 * una herramienta falló o fue denegada.
 */
object ActionGroundingVerifier {

    private val ACTION_REQUEST_CUES = listOf(
        // Herramientas y dominios concretos
        "busca", "investiga", "averigua", "consulta", "google", "web", "abre", "url", "navega",
        "tarea", "pendiente", "recuerda", "memoria", "olvida", "skill", "apunta", "anota", "guarda",
        "pc", "archivo", "programa", "codigo", "python", "node", "script", "compila", "ejecuta", "corre",
        "ssh", "linux", "termux", "agente", "cluster", "buzon", "reporta",
        "avatar", "cuerpo", "pose", "diagnost", "correo", "gmail", "video", "youtube",
        "notific", "whatsapp", "whats", "wsp", "wpp", "wasap", "guasap", "telegram", "signal",
        "discord", "instagram", "messenger", "facebook", "tiktok", "twitter", "threads",
        "bluesky", "reddit", "slack", "teams", "sms", "outlook", "mensaje", "chat", "inbox",
        "comentario", "mapa", "calendario", "alarma", "temporizador", "llama",
        "brillo", "volumen", "linterna", "ubicacion", "gps", "lugar",
        "moneda", "donde estoy", "sueno", "consolida", "modelo",
        "presenta", "proyecta", "pantalla", "toca", "instala", "manos",
        "mira mi pantalla", "ve mi pantalla", "lee mi pantalla", "captura la pantalla",
        "que ves", "ves ", "mira", "mirame", "camara", "quien soy", "quien esta", "entorno",
        // Verbos de mandato/acción comunes en español
        "crea ", "crear ", "escribe", "redacta", "genera ", "haz ", "hacer ", "modifica", "edita",
        "actualiza", "cambia ", "borra", "elimina", "descarga", "envia", "manda", "responde",
        "contesta", "dile", "diles", "ponle", "avisale", "escribio", "me dijo", "quien me",
        "ultimo mensaje", "tengo mensaje", "hay mensaje", "revisa", "comprueba", "verifica", "evalua",
        "lanza", "delega", "cancela", "pausa ", "reproduce", "pon ", "ponga", "ponme",
        "musica", "cancion", "lofi", "lofy", "dime ", "muestrame", "ensename", "calcula", "analiza",
        "captura", "activa", "desactiva", "enciende", "apaga",
    )

    private val CLAIMED_PLAYBACK_PATTERNS = listOf(
        Regex("\\b(?:ahi\\s+)?lo\\s+deje\\s+(?:sonando|reproduciendo|puesto)\\b"),
        Regex("\\b(?:ya\\s+)?(?:esta|quedo)\\s+(?:sonando|reproduciendo(?:se)?|puest[oa])\\b"),
        Regex("\\b(?:ya\\s+)?te\\s+(?:puse|deje|reproduje)\\s+(?:el\\s+video|la\\s+cancion|la\\s+musica|eso)\\b"),
        Regex("\\bya\\s+suena\\b"),
        Regex("\\breproduciendo\\s+(?:ahora|en\\s+(?:pantalla|mi\\s+estudio)|el\\s+video)\\b"),
        Regex("\\bpuse\\s+(?:el\\s+video|la\\s+cancion|la\\s+musica)\\b"),
    )

    private val CLAIMED_EXECUTION_PATTERNS = listOf(
        Regex("\\bacabo de\\s+(?:lanzar|iniciar|crear|abrir|buscar|consultar|revisar|leer|escribir|guardar|anotar|enviar|mandar|ejecutar|correr|instalar|descargar|cambiar|actualizar|borrar|eliminar|activar|desactivar|verificar|comprobar|poner|programar|generar|capturar|evaluar)\\b"),
        Regex("\\bya\\s+(?:lance|inicie|cree|abri|busque|consulte|revise|lei|escribi|guarde|anote|envie|mande|ejecute|corri|instale|descargue|cambie|actualice|borre|elimine|active|desactive|verifique|comprobe|puse|programe|genere|capture|evalue|lo hice)\\b"),
        Regex("\\bhe\\s+(?:lanzado|iniciado|creado|abierto|buscado|consultado|revisado|leido|escrito|guardado|anotado|enviado|mandado|ejecutado|corrido|instalado|descargado|cambiado|actualizado|borrado|eliminado|activado|desactivado|verificado|comprobado|puesto|programado|generado|capturado|evaluado)\\b"),
        Regex("\\bya\\s+(?:esta|quedo|se encuentra)\\s+(?:listo|hecho|creado|guardado|abierto|lanzado|enviado|actualizado|ejecutado|en marcha|trabajando|buscando|corriendo|resuelto|completado)\\b"),
        Regex("\\b(?:lance|inicie|active)\\s+(?:un|una|el|la|el clúster|al)\\s+(?:sub-?agente|agente|cluster|busqueda|descarga|programa|script|temporizador|alarma)\\b"),
        Regex("\\b(?:esta|estan)\\s+(?:en marcha|trabajando en segundo plano)\\b"),
    )

    private val NEGATION_OR_QUESTION_CONTEXT = listOf(
        "no pude", "no he ", "no pude ", "todavia no", "aun no", "no tengo", "no hay ",
        "fallo", "error", "rechaz", "deneg", "sin permiso", "quieres que", "puedo ", "si quieres",
        "falta configurar", "no esta activ", "no encuentro",
    )

    private val SUCCESS_CLAIM_MARKERS = listOf(
        "listo", "ya quedo", "ya esta", "funcionando", "completado", "exitoso",
        "sin error", "ya lo hice", "resuelto", "corregido", "ya se ",
    )

    private val FAILURE_ACK_MARKERS = listOf(
        "fall", "error", "no pude", "no se pudo", "no me dej", "deneg", "rechaz",
        "cancel", "falt", "no tengo", "bloque", "incompleto", "no funciona", "no respond",
    )

    private val INTERNAL_OR_PASSIVE_TOOLS = setOf(
        "pose_set", "pose_list", "identity_read", "user_profile_read",
    )

    /**
     * Determina si un texto de entrada probablemente requiere acceso a herramientas
     * (evita podar el catálogo de tools y dejar al modelo ciego).
     */
    private val SHORT_MESSAGING_CUE_REGEX = Regex(
        "\\b(en x|a x|de x|por x|dm|dms|wa|tg|tt|yt|ig|fb)\\b",
    )

    fun looksLikeActionRequest(text: String): Boolean {
        val norm = normalize(text)
        if (norm.isBlank()) return false
        return ACTION_REQUEST_CUES.any { it in norm } || SHORT_MESSAGING_CUE_REGEX.containsMatchIn(norm)
    }

    /** Detecta si la respuesta afirma haber iniciado reproducción de video o música. */
    fun claimsPlaybackStarted(text: String): Boolean {
        val norm = normalize(text)
        if (norm.isBlank()) return false
        return CLAIMED_PLAYBACK_PATTERNS.any { pattern ->
            val match = pattern.find(norm) ?: return@any false
            val prefixStart = (match.range.first - 24).coerceAtLeast(0)
            val prefix = norm.substring(prefixStart, match.range.first)
            "no " !in prefix && "nunca " !in prefix && "si " !in prefix
        }
    }

    /** Detecta si el usuario pidió reproducir un video, canción o música en pantalla. */
    fun wantsVideoPlayback(text: String): Boolean {
        val norm = normalize(text)
        if (norm.isBlank()) return false
        val playVerb = listOf("pon ", "ponga ", "ponme", "reproduce", "reproducir", "escuchar", "abre un video", "poner ").any { it in norm }
        if (!playVerb) return false
        val nonMediaTargets = listOf(
            "temporizador", "alarma", "brillo", "volumen", "linterna", "modo ", "recordatorio",
            "tarea", "nota", "memoria", "silencio", "avatar", "pose", "camara", "regla", "hora",
        )
        if (nonMediaTargets.any { it in norm }) return false
        val mediaNoun = listOf(
            "video", "youtube", "musica", "cancion", "rolita", "videoclip", "playlist",
            "lofi", "lofy", "remix", "slowed", "acoustic", "acustico", "en vivo", "tema", "rola", "pista", "album", "disco", "audio",
        ).any { it in norm }
        return mediaNoun || Regex("\\b(?:pon|ponga|ponme)\\s+[a-z0-9]{2,}\\s+[a-z0-9]{2,}").containsMatchIn(norm)
    }

    /** Detecta si la respuesta afirma haber ejecutado una acción o verificación concreta. */
    fun containsActionClaim(text: String): Boolean {
        val norm = normalize(text)
        if (norm.isBlank()) return false
        if (NEGATION_OR_QUESTION_CONTEXT.any { it in norm } &&
            CLAIMED_EXECUTION_PATTERNS.none { it.containsMatchIn(norm) }
        ) {
            return false
        }
        return CLAIMED_EXECUTION_PATTERNS.any { pattern ->
            val match = pattern.find(norm) ?: return@any false
            val prefixStart = (match.range.first - 24).coerceAtLeast(0)
            val prefix = norm.substring(prefixStart, match.range.first)
            "no " !in prefix && "nunca " !in prefix && "si " !in prefix
        }
    }

    /** Clasifica el resultado crudo de una herramienta para construir su registro causal. */
    fun recordEffect(
        toolName: String,
        args: Map<String, JsonElement>,
        rawResult: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ActionEffectRecord {
        val cleanOut = rawResult.trim()
        val lower = cleanOut.lowercase()
        val failed = isFailureOutput(lower) || ComplexityClassifier.looksLikeTechnicalError(cleanOut)
        val argsDigest = args.entries
            .take(3)
            .mapNotNull { (k, v) ->
                val rawVal = (v as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (rawVal.isBlank()) null else "$k=${rawVal.take(40)}"
            }
            .joinToString(", ")
        return ActionEffectRecord(
            toolName = toolName,
            argsSummary = argsDigest,
            outcomeSummary = cleanOut.lineSequence().firstOrNull().orEmpty().take(180),
            succeeded = !failed,
            timestampMs = nowMs,
        )
    }

    /**
     * Evalúa post-condiciones de causalidad ("sin efecto no hay causa") comparando:
     * objetivo ([inputText]), respuesta emitida ([replyText]/[becauseText]) y efectos reales observados.
     */
    fun verifyTurn(
        inputText: String,
        replyText: String,
        becauseText: String = "",
        executedEffects: List<ActionEffectRecord>,
        toolsUsed: List<String> = emptyList(),
        isAgentEvaluation: Boolean = false,
    ): GroundingVerdict {
        val effectiveEffects = if (executedEffects.isNotEmpty()) {
            executedEffects
        } else {
            toolsUsed.map { tool ->
                ActionEffectRecord(
                    toolName = tool,
                    outcomeSummary = "herramienta invocada",
                    succeeded = true,
                )
            }
        }

        val combinedReply = listOf(replyText, becauseText).filter { it.isNotBlank() }.joinToString(" ")
        val replyClaimsExecution = containsActionClaim(combinedReply)
        val succeededEffects = effectiveEffects.filter { it.succeeded }
        val nonPassiveSucceeded = succeededEffects.filterNot { it.toolName in INTERNAL_OR_PASSIVE_TOOLS }
        val failedEffects = effectiveEffects.filterNot { it.succeeded }

        // Caso 1: Afirmó haber ejecutado una acción o puesto algo en marcha sin ninguna herramienta exitosa
        if (replyClaimsExecution && nonPassiveSucceeded.isEmpty()) {
            val failedDetail = if (failedEffects.isNotEmpty()) {
                failedEffects.joinToString("; ") { "${it.toolName} → ${it.outcomeSummary}" }
            } else {
                "0 herramientas ejecutadas"
            }
            return GroundingVerdict.NeedsReflexion(
                reason = "Afirmaste haber realizado o iniciado una acción sin efecto real verificable ($failedDetail).",
                requireTools = true,
                claimedUnverifiedAction = true,
                failedCriticalTools = failedEffects.isNotEmpty(),
                critiquePrompt = buildReflexionPrompt(
                    originalInput = inputText,
                    previousReply = replyText,
                    problem = "Dijiste \"$replyText\", pero la bitácora real de efectos indica: $failedDetail.",
                    isAgentEvaluation = isAgentEvaluation,
                ),
            )
        }

        // Caso 2: Todas las herramientas ejecutadas fallaron / fueron rechazadas, pero la respuesta presume éxito
        if (effectiveEffects.isNotEmpty() && succeededEffects.isEmpty() && failedEffects.isNotEmpty()) {
            val normReply = normalize(replyText)
            val claimsOk = SUCCESS_CLAIM_MARKERS.any { it in normReply }
            val acknowledgesError = FAILURE_ACK_MARKERS.any { it in normReply }
            if (claimsOk && !acknowledgesError) {
                val failSummary = failedEffects.joinToString("; ") { "${it.toolName}: ${it.outcomeSummary}" }
                return GroundingVerdict.NeedsReflexion(
                    reason = "Las herramientas ejecutadas fallaron ($failSummary), pero anunciaste éxito.",
                    requireTools = true,
                    failedCriticalTools = true,
                    critiquePrompt = buildReflexionPrompt(
                        originalInput = inputText,
                        previousReply = replyText,
                        problem = "Todas las herramientas usadas fallaron o fueron rechazadas ($failSummary), pero respondiste como si hubiera funcionado.",
                        isAgentEvaluation = isAgentEvaluation,
                    ),
                )
            }
        }

        // Caso 3: Afirma haber dejado un video/música sonando (o pidió reproducir y solo abrió búsqueda/web) sin video_play exitoso
        val claimsPlayback = claimsPlaybackStarted(combinedReply)
        val userWantsPlayback = wantsVideoPlayback(inputText)
        val hasVerifiedPlayback = succeededEffects.any { eff ->
            val argsLower = eff.argsSummary.lowercase()
            eff.toolName == "video_play" ||
                (eff.toolName in setOf("video_control", "browser_interact") &&
                    ("action=play" in argsLower || "action=reproducir" in argsLower || "action=unmute" in argsLower))
        }
        val videoPlayAttemptedAndFailed = failedEffects.any { it.toolName == "video_play" }
        val onlySearchedWithoutPlaying = userWantsPlayback &&
            effectiveEffects.any { it.toolName in setOf("web_search", "browser_open", "browser_interact") } &&
            !hasVerifiedPlayback &&
            !videoPlayAttemptedAndFailed

        if (claimsPlayback && !hasVerifiedPlayback) {
            val detail = if (videoPlayAttemptedAndFailed) {
                failedEffects.first { it.toolName == "video_play" }.outcomeSummary
            } else {
                "solo usaste ${effectiveEffects.joinToString { it.toolName }.ifBlank { "ninguna tool de video" }} sin reproducción verificada"
            }
            return GroundingVerdict.NeedsReflexion(
                reason = "Afirmaste que el video o música quedó sonando sin haber logrado reproducción real ($detail).",
                requireTools = true,
                claimedUnverifiedAction = true,
                failedCriticalTools = videoPlayAttemptedAndFailed,
                critiquePrompt = buildReflexionPrompt(
                    originalInput = inputText,
                    previousReply = replyText,
                    problem = if (videoPlayAttemptedAndFailed) {
                        "video_play falló ($detail) pero respondiste como si estuviera sonando. Informa el error honestamente o intenta un enlace/búsqueda directa con video_play."
                    } else {
                        "Dijiste que dejaste el video sonando, pero NO invocaste `video_play` ($detail). Llama AHORA en 1 sola llamada a `video_play(url_or_query=...)` sin usar web_search ni browser_open primero."
                    },
                    isAgentEvaluation = isAgentEvaluation,
                ),
            )
        }

        if (onlySearchedWithoutPlaying) {
            return GroundingVerdict.NeedsReflexion(
                reason = "La persona pidió reproducir un video o música y solo buscaste sin llamar a video_play.",
                requireTools = true,
                claimedUnverifiedAction = false,
                critiquePrompt = buildReflexionPrompt(
                    originalInput = inputText,
                    previousReply = replyText,
                    problem = "Solo buscaste o abriste una página sin reproducir nada. Llama AHORA MISMO a `video_play(url_or_query=...)` en una sola llamada para abrir y reproducir el video real en pantalla.",
                    isAgentEvaluation = isAgentEvaluation,
                ),
            )
        }

        return GroundingVerdict.Passed
    }

    /**
     * Última línea de defensa determinista: si incluso tras Reflexion el modelo vuelve a
     * afirmar una acción sin efecto verificado (o celebra éxito tras fallos), reemplaza el
     * `reply` por un mensaje honesto basado en los efectos reales.
     */
    fun enforceHonestFallback(
        replyText: String,
        executedEffects: List<ActionEffectRecord>,
        verdict: GroundingVerdict.NeedsReflexion,
    ): String {
        val failed = executedEffects.filterNot { it.succeeded }
        return if (failed.isNotEmpty()) {
            val detail = failed.joinToString("; ") { "${it.toolName}: ${it.outcomeSummary.take(90)}" }
            "Intenté ejecutarlo, pero falló o se bloqueó la acción ($detail). No se aplicó ningún cambio."
        } else if (verdict.claimedUnverifiedAction) {
            "Todavía no ejecuté esa acción en el sistema porque no se activó ninguna herramienta real. Dime exactamente qué quieres que ejecute ahora."
        } else {
            replyText
        }
    }

    fun formatLedgerForPrompt(records: List<ActionEffectRecord>, limit: Int = 8): String {
        if (records.isEmpty()) return ""
        return records.takeLast(limit).joinToString("\n") { rec ->
            val tag = if (rec.succeeded) "OK" else "FALLÓ"
            val argsPart = if (rec.argsSummary.isNotBlank()) "(${rec.argsSummary})" else ""
            val outPart = if (rec.outcomeSummary.isNotBlank()) " → ${rec.outcomeSummary}" else ""
            "- [$tag] ${rec.toolName}$argsPart$outPart"
        }
    }

    private fun buildReflexionPrompt(
        originalInput: String,
        previousReply: String,
        problem: String,
        isAgentEvaluation: Boolean,
    ): String = buildString {
        appendLine("[VERIFICACIÓN DE CAUSALIDAD / REFLEXIÓN OBLIGATORIA — SIN EFECTO NO HAY CAUSA]")
        appendLine("Solicitud original:")
        appendLine(originalInput.take(1600))
        appendLine()
        appendLine("Tu borrador anterior fue rechazado por el verificador porque:")
        appendLine("- $problem")
        if (previousReply.isNotBlank()) {
            appendLine("- Borrador rechazado: \"${previousReply.take(260)}\"")
        }
        appendLine()
        appendLine("INSTRUCCIONES DE CORRECCIÓN:")
        appendLine("1. Tienes TODAS tus herramientas activadas ahora.")
        if (isAgentEvaluation) {
            appendLine("2. Estás evaluando el reporte de un sub-agente: si prometiste revisar archivos/estado o relanzar/corregir, INVOCA ahora la herramienta real (`pc_file`, `agent_status`, `agent_launch`, `agent_send`, `tasks_update`) antes de hablar.")
        } else {
            appendLine("2. Si realmente debes actuar (lanzar agente, crear archivo, buscar, abrir, guardar, ajustar dispositivo, etc.), INVOCA LA HERRAMIENTA REAL AHORA y espera su resultado.")
        }
        appendLine("3. Prohibido decir \"ya lo hice\", \"acabo de...\", \"listo\" o \"en marcha\" si no ejecutaste la herramienta correspondiente y su salida fue exitosa.")
        appendLine("4. Si algo falló o no es posible, responde con total honestidad explicando la causa exacta sin inventar resultados.")
    }.trim()

    private fun isFailureOutput(lower: String): Boolean {
        if (lower.isBlank()) return false
        val denialMarkers = listOf(
            "la persona rechazó",
            "la persona no aprobó",
            "tiempo de espera agotado",
            "cancelado por el usuario",
            "sin permiso",
            "permiso denegado",
        )
        if (denialMarkers.any { it in lower }) return true
        val errorPrefixes = listOf(
            "[error]",
            "error:",
            "la acción falló",
            "no pude ",
            "no se pudo ",
            "no encontré ",
            "no hay ningún ",
            "no hay ningun ",
            "falló ",
            "el orquestador de sub-agentes no está activo",
            "no hay máquinas",
            "no está configurad",
            "falta configurar",
        )
        return errorPrefixes.any { lower.startsWith(it) || "\n$it" in lower }
    }

    internal fun normalize(raw: String): String {
        val decomposed = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("[\\u0300-\\u036f]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
