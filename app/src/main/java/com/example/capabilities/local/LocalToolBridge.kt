package com.example.capabilities.local

import com.example.capabilities.agent.ActionEffectRecord
import com.example.capabilities.agent.ActionGroundingVerifier
import com.example.capabilities.agent.AgentDomain
import com.example.capabilities.agent.SpecialistRouter
import com.example.capabilities.agent.TurnRoutingPlan
import com.example.capabilities.memory.LocalHybridRetriever
import com.example.domain.MurToolSchemas
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import org.json.JSONObject

/**
 * Llamada de herramienta emitida o resuelta para el motor local LiteRT-LM.
 */
data class LocalToolCall(
    val toolName: String,
    val args: Map<String, JsonElement>,
    val source: String = "llm",
)

/**
 * Puente de ejecución real de herramientas y tareas para modelos locales compactos (Qwen3 0.6B / Gemma 4 E2B):
 * - Enruta el turno al dominio especialista adecuado con [SpecialistRouter] y entrega al LLM local
 *   un esquema de acción de 1 línea (`ACCION: nombre {"param":"valor"}`) con las 2-5 tools clave.
 * - Parsea llamadas tanto en formato `ACCION: ...`, como `<tool_call>...</tool_call>` (Qwen3) o JSON directo.
 * - Si el modelo local pequeño no emite llamada estructural (solo repite/parafrasea la intención del
 *   usuario), resuelve deterministamente la herramienta y parámetros reales desde [userText] y la ejecuta
 *   igualmente a través de Sentinel/RiskGate (`guardedExecute`).
 * - Construye respuestas honestas y verificadas basadas en los efectos reales observados.
 */
object LocalToolBridge {

    private val ACTION_LINE_REGEX = Regex(
        "(?im)^\\s*(?:ACCI[OÓ]N|ACTION|TOOL|LLAMAR)\\s*:\\s*([a-zA-Z0-9_]+)\\s*(\\{.*\\})?\\s*$",
    )
    private val XML_TOOL_CALL_REGEX = Regex(
        "(?is)<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>",
    )
    private val FENCED_JSON_REGEX = Regex(
        "(?is)```(?:json)?\\s*(\\{.*?\\})\\s*```",
    )

    private val leniencyJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Construye el bloque breve de herramientas permitido para un turno del modelo local.
     */
    fun buildCompactToolPromptBlock(
        plan: TurnRoutingPlan,
        userText: String,
        allowedNames: Set<String> = plan.scopedToolNames,
    ): String {
        val rankedNames = rankTopToolsForTurn(userText, allowedNames, limit = 5)
        if (rankedNames.isEmpty()) return ""
        val specs = MurToolSchemas.compactSpecLines(rankedNames.toSet(), limit = 5)
        if (specs.isEmpty()) return ""
        val exampleLine = buildExampleLine(rankedNames.first())
        return buildString {
            appendLine("HERRAMIENTAS ACTIVAS (NO repitas la intención del usuario; EJECÚTALA):")
            specs.forEach { appendLine(it) }
            appendLine("Si debes hacer algo, responde PRIMERO SOLO con una línea:")
            appendLine("ACCION: <nombre_tool> {\"param\":\"valor\"}")
            if (exampleLine.isNotBlank()) {
                appendLine("Ejemplo: $exampleLine")
            }
            append("Cuando recibas [RESULTADO_REAL], responde al usuario en 1-2 frases directas.")
        }.trim()
    }

    private fun rankTopToolsForTurn(userText: String, allowedNames: Set<String>, limit: Int): List<String> {
        if (allowedNames.isEmpty()) return emptyList()
        if (allowedNames.size <= limit) return allowedNames.toList()
        val prioritized = LocalHybridRetriever.retrieveRelevant(
            query = userText,
            items = allowedNames.toList(),
            textOf = { name -> name.replace('_', ' ') },
            limit = limit,
            minScore = 0.05,
        )
        return prioritized.ifEmpty { allowedNames.take(limit) }
    }

    private fun buildExampleLine(toolName: String): String = when (toolName) {
        "video_play" -> "ACCION: video_play {\"url_or_query\":\"lofi beats\"}"
        "tasks_create" -> "ACCION: tasks_create {\"title\":\"comprar café\"}"
        "tasks_list" -> "ACCION: tasks_list {}"
        "memory_write" -> "ACCION: memory_write {\"note\":\"le gusta el café sin azúcar\"}"
        "notifications_list" -> "ACCION: notifications_list {\"filter\":\"all\"}"
        "notifications_reply" -> "ACCION: notifications_reply {\"target\":\"Ana\",\"message\":\"Ya voy\"}"
        "device_action" -> "ACCION: device_action {\"action\":\"volume\",\"target\":\"70\"}"
        "web_search" -> "ACCION: web_search {\"query\":\"clima en Santiago\"}"
        "presentation_generate" -> "ACCION: presentation_generate {\"title\":\"IA\",\"content\":\"# Portada\\n[IMAGEN: tecnologia]\\n---\\n# Puntos\"}"
        "pc_doc" -> "ACCION: pc_doc {\"format\":\"pdf\",\"filename\":\"nota.pdf\",\"content\":\"# Nota\"}"
        "avatar_set" -> "ACCION: avatar_set {\"avatar\":\"avaturn\"}"
        "pose_set" -> "ACCION: pose_set {\"pose\":\"saludando\"}"
        "system_info" -> "ACCION: system_info {\"include\":\"todo\"}"
        else -> "ACCION: $toolName {}"
    }

    /**
     * Parsea llamadas de herramientas desde la salida de texto cruda del modelo local.
     */
    fun parseToolCalls(
        rawOutput: String,
        allowedNames: Set<String>? = null,
    ): List<LocalToolCall> {
        val text = rawOutput.trim()
        if (text.isBlank()) return emptyList()
        val parsed = mutableListOf<LocalToolCall>()

        // 1) Formato explícito ACCION: nombre {json}
        ACTION_LINE_REGEX.findAll(text).forEach { m ->
            val toolName = m.groupValues[1].trim()
            val rawArgs = m.groupValues[2].trim().ifBlank { "{}" }
            if (isAllowed(toolName, allowedNames)) {
                parsed += LocalToolCall(
                    toolName = toolName,
                    args = jsonObjectToElementMap(rawArgs),
                    source = "llm_accion",
                )
            }
        }
        if (parsed.isNotEmpty()) return parsed.distinctBy { it.toolName to it.args.toString() }

        // 2) Formato Qwen <tool_call>{...}</tool_call> o bloque JSON cercado
        val jsonBlocks = mutableListOf<String>()
        XML_TOOL_CALL_REGEX.findAll(text).forEach { jsonBlocks += it.groupValues[1] }
        FENCED_JSON_REGEX.findAll(text).forEach { jsonBlocks += it.groupValues[1] }
        if (jsonBlocks.isEmpty() && text.startsWith("{") && text.endsWith("}")) {
            jsonBlocks += text
        }

        for (block in jsonBlocks) {
            extractToolFromJsonBlock(block, allowedNames)?.let { parsed += it }
        }
        return parsed.distinctBy { it.toolName to it.args.toString() }
    }

    private fun extractToolFromJsonBlock(rawJson: String, allowedNames: Set<String>?): LocalToolCall? {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val name = obj.optString("name").ifBlank { obj.optString("tool") }.trim()
        if (name.isBlank() || !isAllowed(name, allowedNames)) return null

        val argsAny = obj.opt("arguments") ?: obj.opt("args") ?: obj.opt("params")
        val argsJsonStr = when (argsAny) {
            is JSONObject -> argsAny.toString()
            is String -> argsAny.trim().ifBlank { "{}" }
            else -> {
                // Caso plano {"tool":"tasks_list","status":"todo"}
                val clone = JSONObject(obj.toString())
                clone.remove("name")
                clone.remove("tool")
                clone.toString()
            }
        }
        return LocalToolCall(
            toolName = name,
            args = jsonObjectToElementMap(argsJsonStr),
            source = "llm_json",
        )
    }

    private fun isAllowed(name: String, allowedNames: Set<String>?): Boolean {
        if (name.isBlank() || name == "mur_reply") return false
        if (allowedNames.isNullOrEmpty()) return true
        return name in allowedNames || name.startsWith("custom_") || name.startsWith("mcp_")
    }

    fun jsonObjectToElementMap(rawJson: String): Map<String, JsonElement> {
        val clean = rawJson.trim().ifBlank { "{}" }
        val element = runCatching { leniencyJson.parseToJsonElement(clean) }.getOrNull() as? JsonObject
            ?: return emptyMap()
        return element.toMap()
    }

    private fun argsOf(vararg pairs: Pair<String, Any?>): Map<String, JsonElement> =
        buildMap {
            for ((k, v) in pairs) {
                when (v) {
                    null -> Unit
                    is JsonElement -> put(k, v)
                    is Boolean -> put(k, JsonPrimitive(v))
                    is Number -> put(k, JsonPrimitive(v))
                    else -> {
                        val s = v.toString().trim()
                        if (s.isNotEmpty()) put(k, JsonPrimitive(s))
                    }
                }
            }
        }

    /**
     * Determina si el texto del usuario exige una acción real ejecutando herramientas,
     * combinando [SpecialistRouter], [ActionGroundingVerifier] y detección de intención local.
     */
    fun requiresActionExecution(
        userText: String,
        plan: TurnRoutingPlan,
        activeSenders: List<String> = emptyList(),
    ): Boolean {
        if (ActionGroundingVerifier.looksLikeActionRequest(userText)) return true
        if (!plan.isCasualFastChat && plan.requireTools) return true
        return resolveDeterministicTool(userText, plan, activeSenders) != null
    }

    /**
     * Resolvedor determinista de respaldo para modelos locales pequeños (0.5B-2B):
     * cuando el modelo falla en emitir `ACCION:` (o se limita a repetir la intención del usuario),
     * deduce de forma segura la herramienta real y sus parámetros para ejecutarla de verdad.
     */
    fun resolveDeterministicTool(
        userText: String,
        plan: TurnRoutingPlan = SpecialistRouter.routeOnce(userText),
        activeSenders: List<String> = emptyList(),
    ): LocalToolCall? {
        val clean = userText.trim()
        if (clean.isBlank()) return null
        val norm = LocalLlmPromptGuard.normalize(clean)

        // 1. Temporizador / alarma rápida -> android_action(timer)
        Regex("(?:pon|crea|activa|programa|inicia)?\\s*(?:un|una)?\\s*(?:temporizador|timer|alarma|cuenta regresiva)\\s*(?:de|en|para)?\\s*(\\d+)\\s*(seg|segundo|segundos|min|minuto|minutos|hora|horas)?")
            .find(norm)?.let { m ->
                val amount = m.groupValues[1].toIntOrNull()?.coerceAtLeast(1) ?: return@let
                val unit = m.groupValues[2]
                val seconds = when {
                    unit.startsWith("hora") -> amount * 3600
                    unit.startsWith("min") || unit.isBlank() -> amount * 60
                    else -> amount
                }
                return LocalToolCall(
                    toolName = "android_action",
                    args = argsOf("action" to "timer", "target" to seconds.toString(), "title" to "Temporizador MUR"),
                    source = "deterministic_timer",
                )
            }

        // 2. Reproducción y control de video / música
        if (ActionGroundingVerifier.wantsVideoPlayback(clean)) {
            val query = clean
                .replace(Regex("^(?i)(?:por\\s+favor\\s+)?(?:ponme|pon|ponga|reproduce|reproducir|quiero\\s+escuchar|escuchar|busca\\s+y\\s+pon|abre\\s+un\\s+video\\s+de)\\s+"), "")
                .replace(Regex("(?i)\\ben\\s+youtube\\b"), "")
                .trim()
                .ifBlank { clean }
            return LocalToolCall(
                toolName = "video_play",
                args = argsOf("url_or_query" to query, "auto_skip_ads" to true),
                source = "deterministic_video",
            )
        }
        if (listOf("pausa el video", "pausa la musica", "deten el video").any { it in norm }) {
            return LocalToolCall("video_control", argsOf("action" to "pause"), "deterministic_video_ctrl")
        }
        if (listOf("reanuda el video", "continua el video", "sigue el video").any { it in norm }) {
            return LocalToolCall("video_control", argsOf("action" to "play"), "deterministic_video_ctrl")
        }
        if ("salta" in norm && "anuncio" in norm) {
            return LocalToolCall("video_control", argsOf("action" to "skip_ad"), "deterministic_video_ctrl")
        }
        if ("silencia" in norm && ("video" in norm || "musica" in norm || "youtube" in norm)) {
            return LocalToolCall("video_control", argsOf("action" to "mute"), "deterministic_video_ctrl")
        }

        // 3. Control directo del hardware del teléfono (volumen, brillo, linterna, notas, abrir app)
        if ("linterna" in norm || "flash" in norm) {
            val state = if (listOf("apaga", "desactiva", "quita", "off").any { it in norm }) "off" else "on"
            return LocalToolCall("device_action", argsOf("action" to "torch", "target" to state), "deterministic_device")
        }
        if ("volumen" in norm) {
            val num = Regex("\\b(\\d{1,3})\\b").find(norm)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
            val target = when {
                num != null -> num.toString()
                "silencio" in norm || "cero" in norm -> "0"
                "baja" in norm || "menos" in norm -> "30"
                "max" in norm || "tope" in norm -> "100"
                else -> "75"
            }
            return LocalToolCall("device_action", argsOf("action" to "volume", "target" to target), "deterministic_device")
        }
        if ("brillo" in norm) {
            val num = Regex("\\b(\\d{1,3})\\b").find(norm)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(5, 100)
            val target = when {
                num != null -> num.toString()
                "baja" in norm || "menos" in norm -> "25"
                "max" in norm || "tope" in norm -> "100"
                else -> "75"
            }
            return LocalToolCall("device_action", argsOf("action" to "brightness", "target" to target), "deterministic_device")
        }
        Regex("(?i)^(?:abre|inicia|lanza)\\s+(?:la\\s+app\\s+(?:de\\s+)?|la\\s+aplicaci[oó]n\\s+(?:de\\s+)?)([a-z0-9\\s._-]{2,32})$")
            .find(clean)?.let { m ->
                val appTarget = m.groupValues[1].trim()
                if (!appTarget.startsWith("http", ignoreCase = true) && "." !in appTarget && "navegador" !in appTarget.lowercase()) {
                    return LocalToolCall("device_action", argsOf("action" to "launch_app", "target" to appTarget), "deterministic_device")
                }
            }

        // 4. Notificaciones y mensajería
        if (plan.primaryDomain == AgentDomain.MESSAGING || activeSenders.any { it.length >= 3 && LocalLlmPromptGuard.normalize(it) in norm }) {
            val replyMatch = Regex("(?i)(?:responde(?:le)?|contesta(?:le)?|dile|escr[ií]bele|m[aá]ndale|env[ií]ale)\\s+(?:a\\s+)?([^:,]+?)\\s+(?:por\\s+\\w+\\s+)?(?:que|diciendo|:)\\s+(.+)$")
                .find(clean)
            if (replyMatch != null) {
                val target = replyMatch.groupValues[1].trim()
                val msg = replyMatch.groupValues[2].trim()
                if (target.isNotBlank() && msg.isNotBlank()) {
                    return LocalToolCall(
                        toolName = "notifications_reply",
                        args = argsOf("target" to target, "message" to msg),
                        source = "deterministic_notif_reply",
                    )
                }
            }
            if ("whatsapp" in norm || "notific" in norm || "mensaje" in norm || "avis" in norm) {
                val filter = if ("whatsapp" in norm) "whatsapp" else "all"
                return LocalToolCall(
                    toolName = "notifications_list",
                    args = argsOf("filter" to filter, "limit" to 6),
                    source = "deterministic_notif_list",
                )
            }
        }

        // 5. Tareas y memoria persistente
        if (listOf("que tareas", "qué tareas", "lista mis tareas", "ver tareas", "mis pendientes", "tengo pendientes", "tareas pendientes")
                .any { it in norm }
        ) {
            return LocalToolCall("tasks_list", argsOf("status" to "todo"), "deterministic_tasks")
        }
        Regex("(?i)^(?:por\\s+favor\\s+)?(?:crea|agrega|a[nñ]ade|anota|apunta|guarda|registra)\\s+(?:una\\s+)?(?:nueva\\s+)?(?:tarea|pendiente|recordatorio)(?:\\s+(?:llamada|sobre|de|para|:))?\\s+(.+)$")
            .find(clean)?.let { m ->
                val title = m.groupValues[1].trim().trim('"', '\'', '.')
                if (title.length >= 2) {
                    return LocalToolCall(
                        toolName = "tasks_create",
                        args = argsOf("title" to title, "description" to clean),
                        source = "deterministic_task_create",
                    )
                }
            }
        if (listOf("que recuerdas", "qué recuerdas", "lee tu memoria", "que sabes de mi", "qué sabes de mí").any { it in norm }) {
            return LocalToolCall("memory_read", argsOf("limit" to 12), "deterministic_memory_read")
        }
        Regex("(?i)^(?:por\\s+favor\\s+)?(?:recuerda|memoriza|anota\\s+en\\s+(?:tu\\s+)?memoria|guarda\\s+en\\s+(?:tu\\s+)?memoria|no\\s+olvides)(?:\\s+que)?\\s+(.+)$")
            .find(clean)?.let { m ->
                val note = m.groupValues[1].trim().trim('"', '\'')
                if (note.length >= 3) {
                    return LocalToolCall("memory_write", argsOf("note" to note), "deterministic_memory_write")
                }
            }

        // 6. Presentaciones con imágenes incrustadas (funciona online y offline editorial!)
        if (plan.primaryDomain == AgentDomain.PRESENTATIONS ||
            listOf("presentacion", "diapositivas", "slides", "ppt").any { it in norm }
        ) {
            val topic = clean
                .replace(Regex("(?i)^(?:crea|haz|hazme|genera|prepara|arma|muestra)\\s+(?:una\\s+)?(?:presentaci[oó]n|diapositivas|slides|ppt)\\s*(?:sobre|de|acerca\\s+de)?\\s*"), "")
                .trim()
                .ifBlank { "Presentación MUR" }
                .take(80)
            val slidesContent = buildString {
                appendLine("# $topic")
                appendLine("Resumen ejecutivo generado en modo local")
                appendLine("[IMAGEN: $topic concepto principal]")
                appendLine("---")
                appendLine("## Puntos clave")
                appendLine("- Objetivo y contexto de $topic")
                appendLine("- Factores importantes y aplicaciones prácticas")
                appendLine("- Próximos pasos recomendados")
                appendLine("[IMAGEN: $topic esquema visual]")
                appendLine("---")
                appendLine("## Conclusiones")
                appendLine("- Síntesis accionable sobre $topic")
                appendLine("- Listo para revisar sin conexión")
            }
            return LocalToolCall(
                toolName = "presentation_generate",
                args = argsOf("title" to topic, "content" to slidesContent, "fetch_remote_images" to true),
                source = "deterministic_presentation",
            )
        }

        // 7. Documentos Word / PDF en PC
        if (plan.primaryDomain == AgentDomain.DOCUMENTS &&
            listOf("crea", "haz", "genera", "redacta", "escribe").any { it in norm }
        ) {
            val format = if ("word" in norm || "docx" in norm) "docx" else "pdf"
            val topic = clean
                .replace(Regex("(?i)^(?:crea|haz|genera|redacta|escribe)\\s+(?:un\\s+|una\\s+)?(?:documento|informe|reporte|archivo|pdf|word|docx|carta)\\s*(?:en\\s+(?:pdf|word|docx)\\s*)?(?:sobre|de|para)?\\s*"), "")
                .trim()
                .ifBlank { "documento" }
                .take(60)
            val slug = LocalLlmPromptGuard.normalize(topic).replace(Regex("[^a-z0-9]+"), "_").trim('_').take(24).ifBlank { "nota" }
            val md = "# $topic\n\nDocumento generado para: $clean\n\n- Estado: preparado localmente en la PC de MUR."
            return LocalToolCall(
                toolName = "pc_doc",
                args = argsOf("format" to format, "filename" to "$slug.$format", "title" to topic, "content" to md),
                source = "deterministic_pc_doc",
            )
        }

        // 8. Archivos de la PC
        if ("archivos" in norm && ("pc" in norm || "tienes" in norm || "lista" in norm || "muestra" in norm)) {
            return LocalToolCall("pc_file", argsOf("action" to "list"), "deterministic_pc_list")
        }

        // 9. Avatar / Poses / Sistema / Almacenamiento / Ubicación / Ajustes
        if ("avatar" in norm) {
            if ("lista" in norm || "cuales" in norm || "cuáles" in norm || "tienes" in norm) {
                return LocalToolCall("avatar_list", emptyMap(), "deterministic_avatar")
            }
            Regex("(?i)(?:cambia|pon|usa|ponte)\\s+(?:el\\s+|de\\s+)?avatar\\s+(?:a\\s+)?([a-z0-9_-]{2,30})")
                .find(clean)?.let { m ->
                    return LocalToolCall("avatar_set", argsOf("avatar" to m.groupValues[1].trim()), "deterministic_avatar")
                }
        }
        if ("pose" in norm && ("lista" in norm || "tienes" in norm || "cuales" in norm)) {
            return LocalToolCall("pose_list", emptyMap(), "deterministic_pose")
        }
        if (listOf("info del sistema", "estado del telefono", "estado del equipo", "cuanta ram", "sistema operativo", "datos del equipo").any { it in norm }) {
            return LocalToolCall("system_info", argsOf("include" to "todo"), "deterministic_sysinfo")
        }
        if (listOf("espacio", "almacenamiento", "cuanto ocupa").any { it in norm }) {
            return LocalToolCall("storage_status", emptyMap(), "deterministic_storage")
        }
        if (listOf("donde estoy", "dónde estoy", "mi ubicacion", "mi ubicación", "gps").any { it in norm }) {
            return LocalToolCall("location_now", argsOf("refresh" to true), "deterministic_location")
        }
        if ("lectura facil" in norm || "ahorro" in norm || "bateria baja" in norm || "va lento" in norm) {
            return LocalToolCall("mur_settings", argsOf("action" to "optimize_resources"), "deterministic_settings")
        }

        // 10. Enjambre / Visión / Pantalla / Búsqueda web / Navegador
        if (listOf("mira", "que ves", "qué ves", "camara", "cámara").any { it in norm } && "pantalla" !in norm) {
            return LocalToolCall("vision_look", argsOf("lens" to "auto", "focus" to "todo"), "deterministic_vision")
        }
        if ("pantalla" in norm && listOf("mira", "lee", "que ves", "qué ves", "que hay", "qué hay").any { it in norm }) {
            return LocalToolCall("screen_look", argsOf("question" to clean), "deterministic_screen")
        }
        if ("enjambre" in norm && ("quien" in norm || "quién" in norm || "lista" in norm || "pares" in norm || "cercano" in norm)) {
            return LocalToolCall("swarm_peers", argsOf("filter" to "all"), "deterministic_swarm")
        }
        if (plan.primaryDomain == AgentDomain.RESEARCH ||
            Regex("^(?i)(?:busca|investiga|averigua|consulta)\\b").containsMatchIn(clean)
        ) {
            val q = clean
                .replace(Regex("(?i)^(?:busca|investiga|averigua|consulta)\\s+(?:en\\s+(?:google|internet|la\\s+web)\\s+)?"), "")
                .trim()
                .ifBlank { clean }
            return LocalToolCall("web_search", argsOf("query" to q), "deterministic_search")
        }
        Regex("(?i)^(?:abre|ve\\s+a|entra\\s+a)\\s+((?:https?://)?[a-z0-9.-]+\\.[a-z]{2,}(?:/\\S*)?)$")
            .find(clean)?.let { m ->
                return LocalToolCall("browser_open", argsOf("url_or_query" to m.groupValues[1]), "deterministic_browser")
            }

        return null
    }

    /**
     * Genera una respuesta natural y honesta desde los efectos reales ejecutados cuando
     * el LLM local falla en resumirlos o inventa un resultado contrario al efecto observado.
     */
    fun formatGroundedSummary(effects: List<ActionEffectRecord>): String {
        if (effects.isEmpty()) return ""
        val failed = effects.filterNot { it.succeeded }
        val succeeded = effects.filter { it.succeeded }
        return when {
            succeeded.isNotEmpty() && failed.isEmpty() -> {
                val highlights = succeeded.takeLast(2).joinToString(". ") { eff ->
                    val summary = eff.outcomeSummary.trim()
                    if (summary.isNotBlank()) summary else "Hecho (${eff.toolName})"
                }
                highlights.take(360)
            }
            succeeded.isNotEmpty() && failed.isNotEmpty() -> {
                val okText = succeeded.joinToString(", ") { it.outcomeSummary.ifBlank { it.toolName } }
                val failText = failed.joinToString("; ") { "${it.toolName}: ${it.outcomeSummary}" }
                "Completé: ${okText.take(180)}. Sin embargo falló: ${failText.take(160)}."
            }
            else -> {
                val failText = failed.joinToString("; ") { "${it.toolName}: ${it.outcomeSummary}" }
                "No pude completar la acción: ${failText.take(260)}."
            }
        }
    }
}
