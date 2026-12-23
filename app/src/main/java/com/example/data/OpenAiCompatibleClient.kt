package com.example.data

import com.example.domain.ChatMessage
import com.example.domain.DirectorParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

class OpenAiCompatibleClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 45_000,
    private val turnTimeoutMs: Long = 50_000L,
) {
    private val kotlinxJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    data class HttpResult(
        val code: Int,
        val body: String,
    )

    data class ChatCompletionOutcome(
        val rawResponse: String,
        val toolsUsed: List<String>,
        val modelUsed: String,
    )

    data class PingOutcome(
        val healthy: Boolean,
        val httpCode: Int,
        val latencyMs: Long,
        val message: String = "",
    )

    private companion object {
        /** Empellón para que el modelo no corte con texto intermedio tras una herramienta. */
        const val FINAL_ROUND_NUDGE =
            "[SISTEMA] Ejecutaste herramientas pero no has dado el resultado final. " +
                "Si te falta un paso, llama AHORA la herramienta correspondiente; " +
                "si ya terminaste, cierra llamando a mur_reply(reply, emotion, gestures, body) " +
                "(o, si no tienes herramientas, responde SOLO con el objeto JSON final completo). " +
                "No escribas \"voy a…\" sin ejecutarlo."

        /** Segundo empellón cuando el modelo ANUNCIÓ una acción sin ejecutarla. */
        const val FORCE_ACTION_NUDGE =
            "[SISTEMA] Acabas de ANUNCIAR una acción en lugar de ejecutarla. " +
                "Está prohibido terminar el turno con \"voy a…\", \"déjame…\", \"un momento\" o \"ahora lo hago\". " +
                "Llama AHORA la herramienta necesaria para hacerlo de verdad. " +
                "Si ya lo hiciste, cierra con mur_reply usando el resultado concreto (o responde con el JSON final)."
    }

    fun normalizeBaseUrl(rawUrl: String): String {
        var trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            val isLocal = isLocalBaseUrl(trimmed)
            trimmed = (if (isLocal) "http://" else "https://") + trimmed
        }
        val path = runCatching { URI(trimmed).path }.getOrNull().orEmpty()
        if (path.isBlank() || path == "/") {
            trimmed = "$trimmed/v1"
        }
        return trimmed.trimEnd('/')
    }

    internal fun normalizeApiKey(rawKey: String): String {
        val trimmed = rawKey.trim()
        return if (trimmed.startsWith("Bearer ", ignoreCase = true)) {
            trimmed.substring(7).trim()
        } else {
            trimmed
        }
    }

    private fun isLocalBaseUrl(url: String): Boolean {
        val host = runCatching {
            val withScheme = if ("://" in url) url else "http://$url"
            URI(withScheme).host.orEmpty().lowercase()
        }.getOrDefault(url.lowercase())
        return host == "localhost" ||
            host == "127.0.0.1" ||
            host.startsWith("10.") ||
            host.startsWith("192.168.") ||
            host.endsWith(".local")
    }

    suspend fun fetchModels(
        baseUrl: String,
        apiKey: String,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        val normalized = normalizeBaseUrl(baseUrl)
        if (normalized.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Ingresa una URL base válida."))
        }
        val cleanKey = normalizeApiKey(apiKey)
        if (cleanKey.isBlank() && !isLocalBaseUrl(normalized)) {
            return@withContext Result.failure(
                IllegalArgumentException("Falta una API Key válida para este proveedor externo. Agrégala en Ajustes o usa Gemini."),
            )
        }
        runCatching {
            val resp = withTimeout(20_000L) {
                executeGet(url = "$normalized/models", apiKey = cleanKey)
            }
            if (resp.code !in 200..299) {
                throw IOException(formatHttpError(resp.code, resp.body, "listar modelos"))
            }
            parseModelsList(resp.body)
        }
    }

    internal fun parseModelsList(body: String): List<String> {
        val trimmed = body.trim()
        val ids = mutableListOf<String>()

        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                when (item) {
                    is JSONObject -> {
                        if (isExplicitlyDeprecatedEntry(item)) continue
                        item.optString("id", item.optString("name", "")).trim()
                            .takeIf { it.isNotEmpty() }?.let { ids += it }
                    }
                    is String -> item.trim().takeIf { it.isNotEmpty() }?.let { ids += it }
                }
            }
        } else {
            val root = JSONObject(trimmed)
            val dataArr = root.optJSONArray("data") ?: root.optJSONArray("models")
            if (dataArr != null) {
                for (i in 0 until dataArr.length()) {
                    val item = dataArr.opt(i)
                    when (item) {
                        is JSONObject -> {
                            if (isExplicitlyDeprecatedEntry(item)) continue
                            val id = item.optString("id", item.optString("name", "")).trim()
                            if (id.isNotEmpty()) ids += id
                        }
                        is String -> item.trim().takeIf { it.isNotEmpty() }?.let { ids += it }
                    }
                }
            }
        }

        val distinctIds = ids.distinct()
        val chatOnly = distinctIds.filterNot(::isNonChatModelId)
        val sorted = (if (chatOnly.isNotEmpty()) chatOnly else distinctIds).sorted()
        if (sorted.isEmpty()) {
            throw IllegalStateException("El servidor no devolvió ningún modelo disponible.")
        }
        return sorted
    }

    private fun isExplicitlyDeprecatedEntry(obj: JSONObject): Boolean {
        if (obj.optBoolean("deprecated", false)) return true
        val status = obj.optString("status", "").lowercase()
        return status == "deprecated" || status == "retired" || status == "eol" || status == "decommissioned"
    }

    private fun isNonChatModelId(name: String): Boolean {
        val l = name.lowercase()
        return listOf(
            "embed", "rerank", "bge-", "whisper", "nvclip", "e5-",
            "guard", "shield", "reward", "nemoguard", "moderation",
            "flux", "sdxl", "stable-diffusion", "dall-e", "imagen",
            "canary", "parakeet", "riva", "tts", "asr",
            "deplot", "kosmos", "paligemma", "retriever", "correx",
            "neva", "fuyu", "nemotron-parse", "starcoder",
            "native-audio", "magpie-tts", "cosyvoice",
        ).any { it in l }
    }

    /**
     * Sondeo ligero ("ping-pong") para detectar modelos obsoletos (404/410),
     * caídos o saturados en NVIDIA NIM y otros proveedores compatibles con OpenAI.
     * Usa 16 tokens (evita HTTP 400 en modelos de razonamiento/thinking que rechazan max_tokens=1).
     */
    suspend fun pingModel(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        timeoutMs: Long = 12_000L,
    ): PingOutcome = withContext(Dispatchers.IO) {
        val normalized = normalizeBaseUrl(baseUrl)
        val cleanModel = modelId.trim()
        val cleanKey = normalizeApiKey(apiKey)
        if (normalized.isBlank() || cleanModel.isBlank()) {
            return@withContext PingOutcome(
                healthy = false,
                httpCode = 400,
                latencyMs = 0L,
                message = "Falta URL base o modelo.",
            )
        }
        if (cleanKey.isBlank() && !isLocalBaseUrl(normalized)) {
            return@withContext PingOutcome(
                healthy = false,
                httpCode = 401,
                latencyMs = 0L,
                message = "Falta API Key válida.",
            )
        }
        val started = System.currentTimeMillis()
        try {
            val payload = JSONObject().apply {
                put("model", cleanModel)
                put(
                    "messages",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", "Responde OK"),
                    ),
                )
                put("max_tokens", 16)
            }
            var resp = withTimeout(timeoutMs) {
                executePost("$normalized/chat/completions", cleanKey, payload.toString())
            }
            if (resp.code == 400 && isMaxTokensParamError(resp.body)) {
                val altPayload = JSONObject().apply {
                    put("model", cleanModel)
                    put(
                        "messages",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("content", "Responde OK"),
                        ),
                    )
                    put("max_completion_tokens", 32)
                }
                resp = withTimeout(timeoutMs) {
                    executePost("$normalized/chat/completions", cleanKey, altPayload.toString())
                }
            }
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            if (resp.code in 200..299) {
                PingOutcome(healthy = true, httpCode = resp.code, latencyMs = elapsed)
            } else {
                PingOutcome(
                    healthy = false,
                    httpCode = resp.code,
                    latencyMs = elapsed,
                    message = formatHttpError(resp.code, resp.body, "verificar $cleanModel"),
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            PingOutcome(
                healthy = false,
                httpCode = 0,
                latencyMs = elapsed,
                message = e.message ?: "Timeout o error de red",
            )
        }
    }

    private fun isMaxTokensParamError(body: String): Boolean {
        val lower = body.lowercase()
        return "max_tokens" in lower || "max_completion_tokens" in lower
    }

    suspend fun analyzeImage(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        imageBytes: ByteArray,
        prompt: String,
        mimeType: String = "image/jpeg",
        temperature: Double = 0.2,
        maxTokens: Int = 512,
        timeoutMs: Long = 24_000L,
    ): String = withContext(Dispatchers.IO) {
        val normalized = normalizeBaseUrl(baseUrl)
        val cleanModel = modelId.trim()
        val cleanKey = normalizeApiKey(apiKey)
        if (normalized.isBlank() || cleanModel.isBlank()) {
            throw IllegalArgumentException("Falta URL base o modelo para análisis visual.")
        }
        if (cleanKey.isBlank() && !isLocalBaseUrl(normalized)) {
            throw IllegalArgumentException("Falta una API Key válida para este proveedor externo.")
        }
        val b64 = java.util.Base64.getEncoder().encodeToString(imageBytes)
        val contentArr = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(
                JSONObject()
                    .put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:$mimeType;base64,$b64")),
            )
        val payload = JSONObject().apply {
            put("model", cleanModel)
            put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", contentArr),
                ),
            )
            put("temperature", temperature)
            put("max_tokens", maxTokens)
        }
        val resp = try {
            withTimeout(timeoutMs) {
                executePost("$normalized/chat/completions", cleanKey, payload.toString())
            }
        } catch (_: TimeoutCancellationException) {
            throw IOException("El proveedor tardó más de ${timeoutMs / 1000}s al analizar la imagen.")
        }
        if (resp.code !in 200..299) {
            throw IOException(formatHttpError(resp.code, resp.body, "analizar imagen"))
        }
        val root = JSONObject(resp.body)
        val content = root.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content", "")
            .orEmpty()
        DirectorParser.stripReasoningTags(content).trim()
    }

    suspend fun generateSimpleText(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        systemPrompt: String,
        prompt: String,
        temperature: Double = 0.2,
        maxTokens: Int = 1536,
        timeoutMs: Long = 25_000L,
    ): String = withContext(Dispatchers.IO) {
        val normalized = normalizeBaseUrl(baseUrl)
        val cleanModel = modelId.trim()
        val cleanKey = normalizeApiKey(apiKey)
        if (normalized.isBlank() || cleanModel.isBlank()) {
            throw IllegalArgumentException("Falta URL base o modelo externo.")
        }
        if (cleanKey.isBlank() && !isLocalBaseUrl(normalized)) {
            throw IllegalArgumentException("Falta una API Key válida para este proveedor externo.")
        }
        val messagesArr = JSONArray().apply {
            if (systemPrompt.isNotBlank()) {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
            }
            put(JSONObject().put("role", "user").put("content", prompt))
        }
        val payload = JSONObject().apply {
            put("model", cleanModel)
            put("messages", messagesArr)
            put("temperature", temperature)
            put("max_tokens", maxTokens)
        }
        val resp = try {
            withTimeout(timeoutMs) {
                executePost("$normalized/chat/completions", cleanKey, payload.toString())
            }
        } catch (_: TimeoutCancellationException) {
            throw IOException("El proveedor tardó más de ${timeoutMs / 1000}s al responder.")
        }
        if (resp.code !in 200..299) {
            throw IOException(formatHttpError(resp.code, resp.body, "generar respuesta"))
        }
        val root = JSONObject(resp.body)
        val content = root.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content", "")
            .orEmpty()
        DirectorParser.stripReasoningTags(content).trim()
    }

    /**
     * Envuelve una llamada con el timeout del turno. Clave: `withTimeout` lanza
     * [TimeoutCancellationException] (subclase de [kotlinx.coroutines.CancellationException]),
     * que las cadenas de `catch` de arriba trataban como cancelación real y mataban el turno
     * EN SILENCIO. Lo convertimos en [IOException] normal para que el failover multi-modelo
     * sí rote y la persona vea un error en vez de un congelamiento.
     */
    private suspend fun <T> withTurnTimeout(block: suspend () -> T): T =
        try {
            withTimeout(turnTimeoutMs) { block() }
        } catch (e: TimeoutCancellationException) {
            throw IOException(
                "El modelo tardó más de ${turnTimeoutMs / 1000}s y corté la espera. " +
                    "Reintenta o prueba con otro modelo (no es un fallo de tu conexión).",
            )
        }

    suspend fun completeChatWithTools(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userText: String,
        toolsJson: JSONArray,
        maxRounds: Int = 12,
        onToolsUnsupported: (() -> Unit)? = null,
        onToolExecuted: suspend (name: String, args: Map<String, JsonElement>) -> String,
        /** Añade la herramienta de cierre explícito mur_reply (turno cerrado sólo por tool call). */
        replyToolEnabled: Boolean = false,
        /** Permite rotar a otra API key válida en mitad del turno ante 429/cuota/401/5xx sin perder las rondas previas. */
        onRetryableKeyRotate: ((failedKey: String, httpCode: Int, errorBody: String) -> String?)? = null,
    ): ChatCompletionOutcome = withContext(Dispatchers.IO) {
        val normalized = normalizeBaseUrl(baseUrl)
        if (normalized.isBlank()) {
            throw IllegalArgumentException("Falta configurar la URL base de la API.")
        }
        val cleanModel = modelId.trim()
        if (cleanModel.isBlank()) {
            throw IllegalArgumentException("Selecciona un modelo en el menú desplegable primero.")
        }
        var activeKey = normalizeApiKey(apiKey)
        if (activeKey.isBlank() && !isLocalBaseUrl(normalized)) {
            throw IllegalArgumentException("Falta una API Key válida para este proveedor externo. Agrégala en Ajustes o cambia al cerebro Gemini.")
        }

        val endpoint = "$normalized/chat/completions"
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            sanitizeHistory(history).forEach { msg ->
                put(JSONObject().put("role", msg.role).put("content", msg.content))
            }
            put(JSONObject().put("role", "user").put("content", userText))
        }

        val toolsUsed = mutableListOf<String>()
        // La herramienta de cierre explícito viaja siempre al final del catálogo activo.
        val effectiveTools = if (replyToolEnabled) {
            JSONArray().apply {
                for (i in 0 until toolsJson.length()) put(toolsJson.get(i))
                put(MurReplyTool.openAiSpec())
            }
        } else {
            toolsJson
        }
        var allowTools = effectiveTools.length() > 0
        var finalContent = ""
        val lastToolSummaries = mutableListOf<String>()
        var nudgedForFinal = false
        var forcedAction = false
        var turnRetries = 0
        var replyRejects = 0
        var replyNudges = 0

        for (round in 0 until maxRounds) {
            currentCoroutineContext().ensureActive()

            val payload = JSONObject().apply {
                put("model", cleanModel)
                put("messages", messages)
                put("temperature", 0.7)
                put("max_tokens", 4096)
                if (allowTools && effectiveTools.length() > 0) {
                    put("tools", effectiveTools)
                    // "required" obliga a ejecutar una herramienta: sólo se usa como último
                    // recurso cuando el modelo insiste en narrar en vez de actuar.
                    put("tool_choice", if (forcedAction) "required" else "auto")
                }
            }

            var resp = withTurnTimeout {
                executePost(endpoint, activeKey, payload.toString())
            }
            var keyRotations = 0
            while (resp.code !in 200..299 && keyRotations < 4 && onRetryableKeyRotate != null &&
                (resp.code == 429 || resp.code == 401 || resp.code == 403 || resp.code in 500..599)
            ) {
                val nextKey = onRetryableKeyRotate(activeKey, resp.code, resp.body)?.let(::normalizeApiKey)
                if (nextKey.isNullOrBlank() || nextKey == activeKey) break
                activeKey = nextKey
                keyRotations++
                resp = withTurnTimeout {
                    executePost(endpoint, activeKey, payload.toString())
                }
            }

            if (forcedAction && resp.code in 400..422) {
                // El proveedor no soporta tool_choice="required": reintenta con "auto".
                forcedAction = false
                payload.put("tool_choice", "auto")
                resp = withTurnTimeout {
                    executePost(endpoint, activeKey, payload.toString())
                }
            }

            if (allowTools && (resp.code == 400 || resp.code == 422) && looksLikeToolsUnsupported(resp.body)) {
                allowTools = false
                onToolsUnsupported?.invoke()
                val payloadNoTools = JSONObject(payload.toString()).apply {
                    remove("tools")
                    remove("tool_choice")
                }
                resp = withTurnTimeout {
                    executePost(endpoint, activeKey, payloadNoTools.toString())
                }
            }

            if (resp.code !in 200..299) {
                throw IOException(formatHttpError(resp.code, resp.body, "generar respuesta"))
            }

            val root = JSONObject(resp.body)
            val choices = root.optJSONArray("choices")
            if (choices == null || choices.length() == 0) {
                throw IllegalStateException("El modelo $cleanModel devolvió una respuesta vacía.")
            }

            val assistantMsg = choices.getJSONObject(0).optJSONObject("message")
                ?: throw IllegalStateException("Formato inesperado de respuesta del modelo.")
            val finishReason = choices.getJSONObject(0).optString("finish_reason", "")

            val rawToolCalls = assistantMsg.optJSONArray("tool_calls")
            val toolCalls = rawToolCalls?.takeIf { it.length() > 0 }

            // El proveedor dice "tool_calls" pero no llegó ninguna llamada (gateway que la
            // pierde): reintentar en vez de cerrar el turno en silencio.
            if (ChatHarnessPolicy.claimsToolCallsWithoutCalls(toolCalls?.length() ?: 0, finishReason) &&
                allowTools && effectiveTools.length() > 0 && ChatHarnessPolicy.canRetry(turnRetries)
            ) {
                turnRetries++
                val partial = assistantMsg.optString("content", "")
                if (partial.isNotBlank()) {
                    messages.put(JSONObject().put("role", "assistant").put("content", partial))
                }
                messages.put(
                    JSONObject().put("role", "user").put("content", ChatHarnessPolicy.RETRY_DROPPED_TOOL),
                )
                continue
            }

            if (toolCalls != null) {
                val assistantHistoryEntry = JSONObject().apply {
                    put("role", "assistant")
                    val rawContent = assistantMsg.opt("content")
                    if (rawContent == null || rawContent == JSONObject.NULL) {
                        put("content", JSONObject.NULL)
                    } else {
                        put("content", DirectorParser.stripReasoningTags(rawContent.toString()))
                    }
                    put("tool_calls", toolCalls)
                }
                messages.put(assistantHistoryEntry)

                var replyFinal: String? = null
                for (i in 0 until toolCalls.length()) {
                    currentCoroutineContext().ensureActive()
                    val callObj = toolCalls.getJSONObject(i)
                    val callId = callObj.optString("id", "call_${round}_$i")
                    val fnObj = callObj.optJSONObject("function") ?: continue
                    val fnName = fnObj.optString("name", "").trim()
                    if (fnName.isBlank()) continue
                    val rawArgs = fnObj.optString("arguments", "{}")

                    // CIERRE EXPLÍCITO: mur_reply no ejecuta acciones, entrega la respuesta final.
                    if (MurReplyTool.NAME.equals(fnName, ignoreCase = true)) {
                        val finalJson = MurReplyTool.buildFinalJson(rawArgs)
                        val rejectPending = finalJson != null &&
                            PendingActionDetector.looksLikePendingAction(finalJson.toString()) &&
                            replyRejects < 2
                        val toolError = when {
                            finalJson == null -> ChatHarnessPolicy.INVALID_REPLY_TOOL
                            rejectPending -> {
                                replyRejects++
                                ChatHarnessPolicy.REPLY_TOOL_REJECT
                            }
                            else -> null
                        }
                        if (toolError != null) {
                            messages.put(
                                JSONObject().apply {
                                    put("role", "tool")
                                    put("tool_call_id", callId)
                                    put("content", toolError)
                                },
                            )
                        } else {
                            replyFinal = finalJson.toString()
                        }
                        continue
                    }

                    val argsMap = parseToolArgs(rawArgs)
                    toolsUsed += fnName
                    val result = runCatching {
                        onToolExecuted(fnName, argsMap)
                    }.getOrElse { err ->
                        "La acción falló: ${err.message ?: "error inesperado"}"
                    }
                    lastToolSummaries += result.lineSequence().firstOrNull().orEmpty().take(180)

                    messages.put(
                        JSONObject().apply {
                            put("role", "tool")
                            put("tool_call_id", callId)
                            put("content", result.take(5500))
                        },
                    )
                }
                // Si el modelo cerró con mur_reply, ese es el resultado final del turno.
                val reply = replyFinal
                if (reply != null) {
                    finalContent = reply
                    break
                }
                // Tras ejecutar de verdad, se permite volver a escalar si vuelve a narrar.
                forcedAction = false
                continue
            }

            val contentStr = if (assistantMsg.isNull("content")) {
                ""
            } else {
                DirectorParser.stripReasoningTags(assistantMsg.optString("content", ""))
            }

            if (contentStr.isBlank()) {
                // Turno vacío (sin texto visible ni herramienta): pedir una continuación
                // explícita en vez de dejarlo pasar en silencio (patrón OpenCode #55378).
                if (ChatHarnessPolicy.canRetry(turnRetries)) {
                    turnRetries++
                    messages.put(
                        JSONObject().put("role", "user").put("content", ChatHarnessPolicy.CONTINUE_AFTER_EMPTY),
                    )
                    continue
                }
                break
            }

            // Corte por longitud: NO es un final, se pide continuar donde quedó.
            if (ChatHarnessPolicy.isTruncated(finishReason)) {
                messages.put(JSONObject().put("role", "assistant").put("content", contentStr))
                if (ChatHarnessPolicy.canRetry(turnRetries)) {
                    turnRetries++
                    messages.put(
                        JSONObject().put("role", "user").put("content", ChatHarnessPolicy.CONTINUE_AFTER_LENGTH),
                    )
                    continue
                }
                // Sin presupuesto: deja finalContent vacío para que cierre la ronda de resumen.
                break
            }

            // ¿El modelo ANUNCIÓ una acción ("voy a…", "déjame…") en vez de hacerla?
            val pendingAction = PendingActionDetector.looksLikePendingAction(contentStr)
            // Sin tool_calls y con herramientas ya ejecutadas: sospecha de narración
            // intermedia. Si NO parece el JSON final que exige el prompt, tampoco se acepta.
            val looksLikeFinalJson = contentStr.trimStart().startsWith("{") &&
                ("\"reply\"" in contentStr || "\"emotion\"" in contentStr)
            // Con mur_reply activo, el único cierre válido es su llamada (tool call):
            // el texto suelto NUNCA se acepta como final (como FinishAction/exit).
            val strictReply = replyToolEnabled && allowTools && effectiveTools.length() > 0
            val narrationAfterTools = toolsUsed.isNotEmpty() && (strictReply || !looksLikeFinalJson)

            if (!nudgedForFinal && (pendingAction || narrationAfterTools)) {
                nudgedForFinal = true
                messages.put(JSONObject().put("role", "assistant").put("content", contentStr))
                messages.put(
                    JSONObject().put("role", "user")
                        .put("content", if (pendingAction) FORCE_ACTION_NUDGE else FINAL_ROUND_NUDGE),
                )
                continue
            }

            // Insistió en narrar: fuerza la herramienta (si hay alguna disponible).
            if (pendingAction && allowTools && effectiveTools.length() > 0 && !forcedAction) {
                forcedAction = true
                messages.put(JSONObject().put("role", "assistant").put("content", contentStr))
                messages.put(JSONObject().put("role", "user").put("content", FORCE_ACTION_NUDGE))
                continue
            }

            if (strictReply) {
                // Texto/JSON suelto sin llamar a mur_reply: empellón y, si insiste,
                // cierre honesto (finalContent queda vacío y se salta el resumen).
                if (replyNudges < ChatHarnessPolicy.MAX_REPLY_NUDGES) {
                    replyNudges++
                    messages.put(JSONObject().put("role", "assistant").put("content", contentStr))
                    messages.put(
                        JSONObject().put("role", "user").put("content", ChatHarnessPolicy.REQUIRE_REPLY_TOOL),
                    )
                    continue
                }
                break
            }

            finalContent = contentStr
            break
        }

        // Agotó las rondas sin cierre: en vez de fabricar un "Listo" falso, una última ronda
        // SIN herramientas para que resuma el resultado real (y diga la verdad si faltó).
        // Con mur_reply activo NO se acepta texto plano como cierre: se va al fallback honesto.
        if (finalContent.isBlank() && !(replyToolEnabled && allowTools)) {
            val summaryPayload = JSONObject().apply {
                put("model", cleanModel)
                put("messages", messages)
                put("temperature", 0.4)
                put("max_tokens", 1500)
            }
            val summaryResp = runCatching {
                withTurnTimeout { executePost(endpoint, activeKey, summaryPayload.toString()) }
            }.getOrNull()
            if (summaryResp != null && summaryResp.code in 200..299) {
                val summaryMsg = JSONObject(summaryResp.body).optJSONArray("choices")
                    ?.optJSONObject(0)?.optJSONObject("message")
                val summaryText = summaryMsg?.opt("content")?.toString().orEmpty()
                    .takeIf { it.isNotBlank() && it != "null" }
                    ?.let { DirectorParser.stripReasoningTags(it) }.orEmpty()
                if (summaryText.isNotBlank()) finalContent = summaryText
            }
        }

        // Último recurso: honesto, nunca finge que la tarea terminó si quedó a medias.
        if (finalContent.isBlank()) {
            val summaryHint = lastToolSummaries.filter { it.isNotBlank() }.takeLast(3).joinToString(" ")
            val honest = if (summaryHint.isNotBlank()) {
                "Iba a entregarte el resultado pero me quedé sin rondas para terminarlo. Lo que alcancé: ${summaryHint.take(300)}. ¿Reintento o lo divido?"
            } else {
                "No pude completar la tarea en este intento. Dime y lo reintento."
            }
            finalContent = JSONObject().apply {
                put("reply", honest)
                put("emotion", "neutral")
                put("gestures", JSONArray())
                put("body", JSONObject().put("head", "asentir").put("gaze", "persona").put("posture", "erguida"))
            }.toString()
        }

        // Red de seguridad: si tras las escaladas la "respuesta" sigue siendo un anuncio de
        // acción y no se ejecutó NADA, no se entrega la promesa como si fuera un resultado
        // (eso es justo lo que dejaba al usuario esperando para siempre).
        if (finalContent.isNotBlank() &&
            allowTools && toolsUsed.isEmpty() &&
            PendingActionDetector.looksLikePendingAction(finalContent)
        ) {
            finalContent = JSONObject().apply {
                put("reply", "No llegué a ejecutarlo: sólo te dije que lo haría y no quiero dejarte esperando. ¿Lo hago ahora?")
                put("emotion", "neutral")
                put("gestures", JSONArray())
                put("body", JSONObject().put("head", "asentir").put("gaze", "persona").put("posture", "erguida"))
            }.toString()
        }

        ChatCompletionOutcome(
            rawResponse = finalContent,
            toolsUsed = toolsUsed.distinct(),
            modelUsed = cleanModel,
        )
    }

    internal fun parseToolArgs(rawArgs: String): Map<String, JsonElement> {
        val clean = rawArgs.trim()
        if (clean.isBlank()) return emptyMap()
        return runCatching {
            val elem = kotlinxJson.parseToJsonElement(clean)
            (elem as? JsonObject)?.toMap() ?: emptyMap()
        }.getOrDefault(emptyMap())
    }

    private fun sanitizeHistory(history: List<ChatMessage>): List<ChatMessage> {
        return history
            .takeLast(12)
            .filter { it.content.isNotBlank() }
            .map { msg ->
                val role = if (msg.role == "assistant") "assistant" else "user"
                ChatMessage(role = role, content = msg.content.trim().take(1200))
            }
    }

    private fun looksLikeToolsUnsupported(errorBody: String): Boolean {
        val lower = errorBody.lowercase()
        return ("tool" in lower || "function" in lower) &&
            ("not support" in lower || "unsupported" in lower || "invalid" in lower || "unrecognized" in lower || "unknown" in lower)
    }

    private fun formatHttpError(code: Int, body: String, action: String): String {
        val serverMsg = runCatching {
            val obj = JSONObject(body)
            obj.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: obj.optString("detail").takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
        }.getOrNull().orEmpty().take(180)

        return when (code) {
            401 -> "API Key inválida o no autorizada (401)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            403 -> "Acceso denegado (403)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            404 -> "Modelo o endpoint no encontrado (404)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            410 -> "Modelo obsoleto o retirado de servicio (410)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            429 -> "Límite de peticiones excedido (429)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            else -> "Error HTTP $code al $action${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
        }
    }

    private fun executeGet(url: String, apiKey: String): HttpResult {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "MUR-Android/1.0")
            if (apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${normalizeApiKey(apiKey)}")
            }
        }
        return readHttpResult(conn)
    }

    private fun executePost(url: String, apiKey: String, jsonBody: String): HttpResult {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            instanceFollowRedirects = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "MUR-Android/1.0")
            if (apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${normalizeApiKey(apiKey)}")
            }
            setFixedLengthStreamingMode(bytes.size)
        }
        conn.outputStream.use { it.write(bytes) }
        return readHttpResult(conn)
    }

    private fun readHttpResult(conn: HttpURLConnection): HttpResult {
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            HttpResult(code = code, body = body)
        } finally {
            conn.disconnect()
        }
    }
}
