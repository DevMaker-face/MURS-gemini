package com.example.data

import com.example.domain.ChatMessage
import com.example.domain.DirectorParser
import kotlinx.coroutines.CancellationException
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
import java.net.URL
import java.util.Base64

/**
 * Direct REST client for Google Gemini API using the END USER's own API key
 * (free tier or billing plan from Google AI Studio). Never uses any hardcoded
 * developer key or Firebase App Check quota.
 */
class GeminiRestClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 45_000,
    private val turnTimeoutMs: Long = 50_000L,
) {
    private val kotlinxJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    data class HttpResult(val code: Int, val body: String)

    data class ChatOutcome(
        val rawResponse: String,
        val toolsUsed: List<String>,
        val modelUsed: String,
    )

    data class AudioOutcome(
        val bytes: ByteArray,
        val mimeType: String,
    )

    data class SearchSourceItem(
        val title: String,
        val uri: String,
        val domain: String,
    )

    data class GroundedSearchOutcome(
        val answer: String,
        val queries: List<String>,
        val searchEntryPointHtml: String?,
        val sources: List<SearchSourceItem>,
    )

    data class PingOutcome(
        val healthy: Boolean,
        val httpCode: Int,
        val latencyMs: Long,
        val message: String = "",
    )

    internal fun normalizeApiKey(rawKey: String): String {
        val trimmed = rawKey.trim()
        return if (trimmed.startsWith("Bearer ", ignoreCase = true)) {
            trimmed.substring(7).trim()
        } else {
            trimmed
        }
    }

    internal fun cleanModelId(rawModel: String): String =
        rawModel.trim().removePrefix("models/")

    suspend fun fetchModels(apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        val key = normalizeApiKey(apiKey)
        if (key.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("Ingresa tu API Key de Google AI Studio para cargar tus modelos."),
            )
        }
        runCatching {
            val resp = withTimeout(20_000L) {
                executeGet(url = "$GEMINI_API_BASE/models?pageSize=100", apiKey = key)
            }
            if (resp.code !in 200..299) {
                throw IOException(formatHttpError(resp.code, resp.body, "listar modelos"))
            }
            parseModelsList(resp.body)
        }
    }

    internal fun parseModelsList(body: String): List<String> {
        val root = JSONObject(body)
        val arr = root.optJSONArray("models") ?: JSONArray()
        val ids = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name").removePrefix("models/").trim()
            if (name.isBlank() || !name.startsWith("gemini-")) continue
            val lower = name.lowercase()
            if ("embedding" in lower || "tts" in lower || "imagen" in lower || "aqa" in lower ||
                "veo" in lower || "robotics" in lower || "computer-use" in lower || "native-audio" in lower
            ) {
                continue
            }
            val methods = obj.optJSONArray("supportedGenerationMethods")
            var supportsGenerate = methods == null
            if (methods != null) {
                for (m in 0 until methods.length()) {
                    if (methods.optString(m) == "generateContent") {
                        supportsGenerate = true
                        break
                    }
                }
            }
            if (supportsGenerate) ids += name
        }
        val distinct = ids.distinct().sortedWith(
            compareByDescending<String> { "-exp" !in it.lowercase() && "preview" !in it.lowercase() }
                .thenByDescending { "flash" in it.lowercase() }
                .thenByDescending { it },
        )
        if (distinct.isEmpty()) {
            throw IllegalStateException("Tu API Key no devolvió modelos Gemini de chat disponibles.")
        }
        return distinct
    }

    /**
     * Sondeo ligero ("ping-pong") de 1 token para verificar en ~1s si un modelo Gemini
     * sigue activo y responde con la API Key del usuario.
     */
    suspend fun pingModel(
        apiKey: String,
        modelId: String,
        timeoutMs: Long = 5_000L,
    ): PingOutcome = withContext(Dispatchers.IO) {
        val key = normalizeApiKey(apiKey)
        val model = cleanModelId(modelId)
        if (key.isBlank() || model.isBlank()) {
            return@withContext PingOutcome(
                healthy = false,
                httpCode = 400,
                latencyMs = 0L,
                message = "Falta API Key o modelo Gemini.",
            )
        }
        val started = System.currentTimeMillis()
        try {
            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", "ping"))),
                    ),
                )
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.0)
                        .put("maxOutputTokens", 1),
                )
            }
            val resp = withTimeout(timeoutMs) {
                executePost("$GEMINI_API_BASE/models/$model:generateContent", key, payload.toString())
            }
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            if (resp.code in 200..299) {
                PingOutcome(healthy = true, httpCode = resp.code, latencyMs = elapsed)
            } else {
                PingOutcome(
                    healthy = false,
                    httpCode = resp.code,
                    latencyMs = elapsed,
                    message = formatHttpError(resp.code, resp.body, "verificar $model"),
                )
            }
        } catch (e: CancellationException) {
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

    /**
     * Timeout del turno como error NORMAL (no cancelación): `withTimeout` lanza
     * [TimeoutCancellationException] (subclase de CancellationException) que las cadenas de
     * catch rellanaban y mataba el turno en silencio. Lo volvemos [IOException] recuperable.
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
        apiKey: String,
        modelId: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userText: String,
        openAiToolsJson: JSONArray,
        maxRounds: Int = 12,
        onToolsUnsupported: (() -> Unit)? = null,
        onToolExecuted: suspend (name: String, args: Map<String, JsonElement>) -> String,
        /** Añade la herramienta de cierre explícito mur_reply (turno cerrado sólo por tool call). */
        replyToolEnabled: Boolean = false,
        /** Permite rotar a otra API key válida en mitad del turno ante 429/cuota/401/5xx sin perder las rondas previas. */
        onRetryableKeyRotate: ((failedKey: String, httpCode: Int, errorBody: String) -> String?)? = null,
    ): ChatOutcome = withContext(Dispatchers.IO) {
        var activeKey = normalizeApiKey(apiKey)
        if (activeKey.isBlank()) {
            throw IllegalArgumentException(
                "Configura tu API Key gratuita de Gemini en el panel → Modelo (o cambia a otro proveedor / Local).",
            )
        }
        val model = cleanModelId(modelId).ifBlank { DEFAULT_CHAT_MODEL }
        val endpoint = "$GEMINI_API_BASE/models/$model:generateContent"

        val contents = JSONArray().apply {
            history.takeLast(12)
                .filter { it.content.isNotBlank() }
                .forEach { msg ->
                    val role = if (msg.role == "assistant") "model" else "user"
                    put(
                        JSONObject()
                            .put("role", role)
                            .put("parts", JSONArray().put(JSONObject().put("text", msg.content.trim().take(1200)))),
                    )
                }
            put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", userText))),
            )
        }

        val geminiTools = convertOpenAiToolsToGemini(
            if (replyToolEnabled) {
                JSONArray().apply {
                    for (i in 0 until openAiToolsJson.length()) put(openAiToolsJson.get(i))
                    put(MurReplyTool.openAiSpec())
                }
            } else {
                openAiToolsJson
            },
        )
        var allowTools = geminiTools.length() > 0
        val toolsUsed = mutableListOf<String>()
        val lastToolSummaries = mutableListOf<String>()
        var finalText = ""
        var nudgedForFinal = false
        var forcedAction = false
        var turnRetries = 0
        var replyRejects = 0
        var replyNudges = 0

        for (round in 0 until maxRounds) {
            currentCoroutineContext().ensureActive()
            val payload = JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))),
                )
                put("contents", contents)
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.7)
                        .put("maxOutputTokens", 4096),
                )
                if (allowTools && geminiTools.length() > 0) {
                    put("tools", JSONArray().put(JSONObject().put("functionDeclarations", geminiTools)))
                    if (forcedAction) {
                        // ANY = obliga a invocar una función. Último recurso si sólo narra.
                        put(
                            "toolConfig",
                            JSONObject().put(
                                "functionCallingConfig",
                                JSONObject().put("mode", "ANY"),
                            ),
                        )
                    }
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
                // Sin soporte de mode=ANY: reintenta en AUTO.
                forcedAction = false
                payload.remove("toolConfig")
                resp = withTurnTimeout {
                    executePost(endpoint, activeKey, payload.toString())
                }
            }
            if (allowTools && resp.code == 400 && looksLikeToolsUnsupported(resp.body)) {
                allowTools = false
                onToolsUnsupported?.invoke()
                payload.remove("tools")
                resp = withTurnTimeout {
                    executePost(endpoint, activeKey, payload.toString())
                }
            }
            if (resp.code !in 200..299) {
                throw IOException(formatHttpError(resp.code, resp.body, "generar respuesta"))
            }

            val root = JSONObject(resp.body)
            val candidates = root.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                throw IllegalStateException("El modelo $model devolvió una respuesta vacía.")
            }
            val candidate = candidates.optJSONObject(0)
            val contentObj = candidate?.optJSONObject("content")
            val parts = contentObj?.optJSONArray("parts") ?: JSONArray()
            val finishReason = candidate?.optString("finishReason", "").orEmpty()

            val textBuilder = StringBuilder()
            val functionCalls = mutableListOf<JSONObject>()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.optBoolean("thought", false)) continue
                val txt = part.optString("text", "")
                if (txt.isNotEmpty()) textBuilder.append(txt)
                part.optJSONObject("functionCall")?.let { functionCalls += it }
            }

            if (functionCalls.isEmpty()) {
                val cleaned = DirectorParser.stripReasoningTags(textBuilder.toString()).trim()

                // Turno vacío (sin texto visible ni herramienta): continuación explícita.
                if (cleaned.isBlank()) {
                    if (ChatHarnessPolicy.canRetry(turnRetries)) {
                        turnRetries++
                        contents.put(
                            JSONObject().put("role", "user").put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", ChatHarnessPolicy.CONTINUE_AFTER_EMPTY)),
                            ),
                        )
                        continue
                    }
                    break
                }

                // Corte por longitud (MAX_TOKENS): no es un final, se pide continuar.
                if (ChatHarnessPolicy.isTruncated(finishReason)) {
                    contents.put(
                        JSONObject().put("role", "model")
                            .put("parts", JSONArray().put(JSONObject().put("text", cleaned))),
                    )
                    if (ChatHarnessPolicy.canRetry(turnRetries)) {
                        turnRetries++
                        contents.put(
                            JSONObject().put("role", "user").put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", ChatHarnessPolicy.CONTINUE_AFTER_LENGTH)),
                            ),
                        )
                        continue
                    }
                    break
                }

                val pendingAction = PendingActionDetector.looksLikePendingAction(cleaned)
                val looksLikeFinalJson = cleaned.trimStart().startsWith("{") &&
                    ("\"reply\"" in cleaned || "\"emotion\"" in cleaned)
                // Con mur_reply activo, el único cierre válido es su llamada (functionCall).
                val strictReply = replyToolEnabled && allowTools && geminiTools.length() > 0
                val narrationAfterTools = toolsUsed.isNotEmpty() && (strictReply || !looksLikeFinalJson)

                // Anuncio de acción ("voy a…") o narración intermedia tras herramientas:
                // una oportunidad de continuar antes de aceptarlo como cierre.
                if (!nudgedForFinal && (pendingAction || narrationAfterTools)) {
                    nudgedForFinal = true
                    contents.put(
                        JSONObject().put("role", "model")
                            .put("parts", JSONArray().put(JSONObject().put("text", cleaned))),
                    )
                    contents.put(
                        JSONObject().put("role", "user")
                            .put(
                                "parts",
                                JSONArray().put(
                                    JSONObject().put(
                                        "text",
                                        if (pendingAction) FORCE_ACTION_NUDGE else FINAL_ROUND_NUDGE,
                                    ),
                                ),
                            ),
                    )
                    continue
                }

                // Insistió en narrar: fuerza la ejecución de una función.
                if (pendingAction && allowTools && geminiTools.length() > 0 && !forcedAction) {
                    forcedAction = true
                    contents.put(
                        JSONObject().put("role", "model")
                            .put("parts", JSONArray().put(JSONObject().put("text", cleaned))),
                    )
                    contents.put(
                        JSONObject().put("role", "user")
                            .put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", FORCE_ACTION_NUDGE)),
                            ),
                    )
                    continue
                }

                if (strictReply) {
                    // Texto/JSON suelto sin llamar a mur_reply: empellón y, si insiste,
                    // cierre honesto (finalText queda vacío y se salta el resumen).
                    if (replyNudges < ChatHarnessPolicy.MAX_REPLY_NUDGES) {
                        replyNudges++
                        contents.put(
                            JSONObject().put("role", "model")
                                .put("parts", JSONArray().put(JSONObject().put("text", cleaned))),
                        )
                        contents.put(
                            JSONObject().put("role", "user")
                                .put(
                                    "parts",
                                    JSONArray().put(JSONObject().put("text", ChatHarnessPolicy.REQUIRE_REPLY_TOOL)),
                                ),
                        )
                        continue
                    }
                    break
                }

                finalText = cleaned
                break
            } else {
                // Append model content with its function calls verbatim (preserves thoughtSignature if present)
                contents.put(
                    JSONObject()
                        .put("role", "model")
                        .put("parts", parts),
                )
                val responseParts = JSONArray()
                var replyFinal: String? = null
                for (call in functionCalls) {
                    currentCoroutineContext().ensureActive()
                    val fnName = call.optString("name", "").trim()
                    if (fnName.isBlank()) continue
                    val argsObj = call.optJSONObject("args") ?: JSONObject()

                    // CIERRE EXPLÍCITO: mur_reply no ejecuta acciones, entrega la respuesta final.
                    if (MurReplyTool.NAME.equals(fnName, ignoreCase = true)) {
                        val finalJson = MurReplyTool.buildFinalJson(argsObj.toString())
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
                            responseParts.put(
                                JSONObject().put(
                                    "functionResponse",
                                    JSONObject()
                                        .put("name", fnName)
                                        .put("response", JSONObject().put("result", toolError)),
                                ),
                            )
                        } else {
                            replyFinal = finalJson.toString()
                        }
                        continue
                    }

                    val argsMap = parseToolArgs(argsObj.toString())
                    toolsUsed += fnName
                    val result = runCatching { onToolExecuted(fnName, argsMap) }
                        .getOrElse { err -> "La acción falló: ${err.message ?: "error inesperado"}" }
                    lastToolSummaries += result.lineSequence().firstOrNull().orEmpty().take(180)

                    responseParts.put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject()
                                .put("name", fnName)
                                .put("response", JSONObject().put("result", result.take(5500))),
                        ),
                    )
                }
                contents.put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", responseParts),
                )
                // Si el modelo cerró con mur_reply, ese es el resultado final del turno.
                val reply = replyFinal
                if (reply != null) {
                    finalText = reply
                    break
                }
                // Tras ejecutar de verdad, se permite volver a escalar si vuelve a narrar.
                forcedAction = false
            }
        }

        // Agotó las rondas sin cierre: una última ronda SIN herramientas para un resumen real.
        // Con mur_reply activo NO se acepta texto plano como cierre: se va al fallback honesto.
        if (finalText.isBlank() && !(replyToolEnabled && allowTools)) {
            val summaryPayload = JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))),
                )
                put("contents", contents)
                put(
                    "generationConfig",
                    JSONObject().put("temperature", 0.4).put("maxOutputTokens", 1500),
                )
            }
            val summaryResp = runCatching {
                withTurnTimeout { executePost(endpoint, activeKey, summaryPayload.toString()) }
            }.getOrNull()
            if (summaryResp != null && summaryResp.code in 200..299) {
                val parts = JSONObject(summaryResp.body).optJSONArray("candidates")
                    ?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                val sb = StringBuilder()
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val p = parts.optJSONObject(i) ?: continue
                        if (p.optBoolean("thought", false)) continue
                        p.optString("text", "").let { if (it.isNotEmpty()) sb.append(it) }
                    }
                }
                val summaryText = DirectorParser.stripReasoningTags(sb.toString()).trim()
                if (summaryText.isNotBlank()) finalText = summaryText
            }
        }

        // Último recurso honesto: nunca finge que la tarea terminó si quedó a medias.
        if (finalText.isBlank()) {
            val summaryHint = lastToolSummaries.filter { it.isNotBlank() }.takeLast(3).joinToString(" ")
            val honest = if (summaryHint.isNotBlank()) {
                "Iba a entregarte el resultado pero me quedé sin rondas para terminarlo. Lo que alcancé: ${summaryHint.take(300)}. ¿Reintento o lo divido?"
            } else {
                "No pude completar la tarea en este intento. Dime y lo reintento."
            }
            finalText = JSONObject()
                .put("reply", honest)
                .put("emotion", "neutral")
                .put("gestures", JSONArray())
                .put("body", JSONObject().put("head", "asentir").put("gaze", "persona").put("posture", "erguida"))
                .toString()
        }

        // Red de seguridad: si la "respuesta" sigue siendo un anuncio de acción y no se
        // ejecutó NADA, no se entrega la promesa como resultado.
        if (finalText.isNotBlank() &&
            allowTools && toolsUsed.isEmpty() &&
            PendingActionDetector.looksLikePendingAction(finalText)
        ) {
            finalText = JSONObject()
                .put("reply", "No llegué a ejecutarlo: sólo te dije que lo haría y no quiero dejarte esperando. ¿Lo hago ahora?")
                .put("emotion", "neutral")
                .put("gestures", JSONArray())
                .put("body", JSONObject().put("head", "asentir").put("gaze", "persona").put("posture", "erguida"))
                .toString()
        }

        ChatOutcome(
            rawResponse = finalText,
            toolsUsed = toolsUsed.distinct(),
            modelUsed = model,
        )
    }

    suspend fun generateSimpleText(
        apiKey: String,
        modelId: String,
        systemPrompt: String,
        prompt: String,
        temperature: Double = 0.0,
        maxOutputTokens: Int = 256,
    ): String = withContext(Dispatchers.IO) {
        val key = normalizeApiKey(apiKey)
        if (key.isBlank()) return@withContext ""
        val model = cleanModelId(modelId).ifBlank { DEFAULT_FALLBACK_MODEL }
        val payload = JSONObject().apply {
            if (systemPrompt.isNotBlank()) {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))),
                )
            }
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt))),
                ),
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", temperature)
                    .put("maxOutputTokens", maxOutputTokens),
            )
        }
        val resp = executePost("$GEMINI_API_BASE/models/$model:generateContent", key, payload.toString())
        if (resp.code !in 200..299) {
            throw IOException(formatHttpError(resp.code, resp.body, "generar texto"))
        }
        extractPlainText(resp.body)
    }

    suspend fun analyzeDocumentParts(
        apiKey: String,
        modelId: String,
        systemPrompt: String,
        promptText: String,
        inlineParts: List<Pair<String, ByteArray>> = emptyList(),
        responseMimeType: String = "application/json",
        maxOutputTokens: Int = 2048,
        temperature: Double = 0.2,
        timeoutMs: Long = 28_000L,
    ): String = withContext(Dispatchers.IO) {
        val key = normalizeApiKey(apiKey)
        if (key.isBlank()) {
            throw IllegalArgumentException("Falta API Key de Gemini para analizar el documento.")
        }
        val model = cleanModelId(modelId).ifBlank { DEFAULT_CHAT_MODEL }
        val partsArr = JSONArray().put(JSONObject().put("text", promptText))
        for ((mime, bytes) in inlineParts) {
            currentCoroutineContext().ensureActive()
            val encoded = Base64.getEncoder().encodeToString(bytes)
            partsArr.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", mime)
                        .put("data", encoded),
                ),
            )
        }
        val genConfig = JSONObject()
            .put("temperature", temperature)
            .put("maxOutputTokens", maxOutputTokens)
        if (responseMimeType.isNotBlank()) {
            genConfig.put("responseMimeType", responseMimeType)
        }
        val payload = JSONObject().apply {
            if (systemPrompt.isNotBlank()) {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))),
                )
            }
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", partsArr),
                ),
            )
            put("generationConfig", genConfig)
        }
        val resp = try {
            withTimeout(timeoutMs) {
                executePost("$GEMINI_API_BASE/models/$model:generateContent", key, payload.toString())
            }
        } catch (_: TimeoutCancellationException) {
            throw IOException("Gemini tardó más de ${timeoutMs / 1000}s al analizar el documento.")
        }
        if (resp.code !in 200..299) {
            throw IOException(formatHttpError(resp.code, resp.body, "analizar documento"))
        }
        extractPlainText(resp.body)
    }

    suspend fun transcribeAudio(
        apiKey: String,
        wavBytes: ByteArray,
        prompt: String,
        modelId: String = DEFAULT_FALLBACK_MODEL,
    ): String = withContext(Dispatchers.IO) {
        val key = normalizeApiKey(apiKey)
        if (key.isBlank()) return@withContext ""
        val model = cleanModelId(modelId).ifBlank { DEFAULT_FALLBACK_MODEL }
        val encoded = Base64.getEncoder().encodeToString(wavBytes)
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "parts",
                            JSONArray()
                                .put(
                                    JSONObject().put(
                                        "inlineData",
                                        JSONObject()
                                            .put("mimeType", "audio/wav")
                                            .put("data", encoded),
                                    ),
                                )
                                .put(JSONObject().put("text", prompt)),
                        ),
                ),
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.1)
                    .put("maxOutputTokens", 512),
            )
        }
        val resp = executePost("$GEMINI_API_BASE/models/$model:generateContent", key, payload.toString())
        if (resp.code !in 200..299) {
            throw IOException(formatHttpError(resp.code, resp.body, "transcribir audio"))
        }
        extractPlainText(resp.body)
    }

    suspend fun analyzeImage(
        apiKey: String,
        imageBytes: ByteArray,
        prompt: String,
        mimeType: String = "image/jpeg",
        modelId: String = DEFAULT_CHAT_MODEL,
        temperature: Double = 0.2,
        maxOutputTokens: Int = 512,
        timeoutMs: Long = 22_000L,
    ): String = withContext(Dispatchers.IO) {
        val key = normalizeApiKey(apiKey)
        if (key.isBlank()) {
            throw IllegalArgumentException("Falta API Key de Gemini para análisis visual.")
        }
        val model = cleanModelId(modelId).ifBlank { DEFAULT_CHAT_MODEL }
        val encoded = Base64.getEncoder().encodeToString(imageBytes)
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "parts",
                            JSONArray()
                                .put(
                                    JSONObject().put(
                                        "inlineData",
                                        JSONObject()
                                            .put("mimeType", mimeType)
                                            .put("data", encoded),
                                    ),
                                )
                                .put(JSONObject().put("text", prompt)),
                        ),
                ),
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", temperature)
                    .put("maxOutputTokens", maxOutputTokens),
            )
        }
        val resp = withTimeout(timeoutMs) {
            executePost("$GEMINI_API_BASE/models/$model:generateContent", key, payload.toString())
        }
        if (resp.code !in 200..299) {
            throw IOException(formatHttpError(resp.code, resp.body, "analizar imagen"))
        }
        extractPlainText(resp.body)
    }

    suspend fun groundedSearch(
        apiKey: String,
        query: String,
        modelId: String = DEFAULT_CHAT_MODEL,
        includeUrlContext: Boolean = false,
    ): GroundedSearchOutcome = withContext(Dispatchers.IO) {
        val key = normalizeApiKey(apiKey)
        if (key.isBlank()) {
            throw IllegalArgumentException("Falta API Key de Gemini para búsqueda integrada.")
        }
        val model = cleanModelId(modelId).ifBlank { DEFAULT_CHAT_MODEL }
        val toolsArr = JSONArray().put(JSONObject().put("googleSearch", JSONObject()))
        if (includeUrlContext) {
            toolsArr.put(JSONObject().put("urlContext", JSONObject()))
        }
        val payload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "text",
                            "Responde con precisión usando los resultados reales de búsqueda web y URLs. " +
                                "Resume los datos clave, cifras, fechas y fuentes encontradas en español claro y directo.",
                        ),
                    ),
                ),
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", query))),
                ),
            )
            put("tools", toolsArr)
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.25)
                    .put("maxOutputTokens", 2048),
            )
        }
        val resp = executePost("$GEMINI_API_BASE/models/$model:generateContent", key, payload.toString())
        if (resp.code !in 200..299) {
            throw IOException(formatHttpError(resp.code, resp.body, "buscar en la web"))
        }
        val root = JSONObject(resp.body)
        val cand = root.optJSONArray("candidates")?.optJSONObject(0)
        val answer = extractPlainText(resp.body)
        val grounding = cand?.optJSONObject("groundingMetadata")
        val queries = mutableListOf<String>()
        grounding?.optJSONArray("webSearchQueries")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { queries += it }
            }
        }
        val html = grounding?.optJSONObject("searchEntryPoint")?.optString("renderedContent")?.takeIf { it.isNotBlank() }
        val sources = mutableListOf<SearchSourceItem>()
        grounding?.optJSONArray("groundingChunks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val web = arr.optJSONObject(i)?.optJSONObject("web") ?: continue
                val uri = web.optString("uri").takeIf { it.isNotBlank() } ?: continue
                val domain = web.optString("domain")
                val title = web.optString("title").takeIf { it.isNotBlank() } ?: domain.ifBlank { uri }
                sources += SearchSourceItem(title = title, uri = uri, domain = domain)
            }
        }
        GroundedSearchOutcome(
            answer = answer,
            queries = queries,
            searchEntryPointHtml = html,
            sources = sources.distinctBy { it.uri },
        )
    }

    /**
     * Synthesizes speech using Gemini native studio TTS directly via the user's API key.
     * Note: Gemini TTS models reject temperature/topK/topP/maxOutputTokens (HTTP 400).
     */
    suspend fun synthesizeAudio(
        apiKey: String,
        modelName: String,
        text: String,
        voiceName: String,
        stylePrompt: String? = null,
        languageCode: String? = null,
        timeoutMs: Long = 18_000L,
    ): AudioOutcome = withContext(Dispatchers.IO) {
        val key = normalizeApiKey(apiKey)
        if (key.isBlank()) {
            throw IllegalArgumentException("Configura tu API Key de Gemini para usar voces naturales.")
        }
        val model = cleanModelId(modelName)
        val payload = buildTtsPayload(
            text = text,
            voiceName = voiceName,
            stylePrompt = stylePrompt,
            languageCode = languageCode,
        )
        val resp = withTimeout(timeoutMs) {
            executePost("$GEMINI_API_BASE/models/$model:generateContent", key, payload.toString())
        }
        if (resp.code !in 200..299) {
            throw IOException(formatHttpError(resp.code, resp.body, "sintetizar voz Gemini"))
        }
        val root = JSONObject(resp.body)
        val parts = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: throw IllegalStateException("Gemini TTS devolvió una respuesta sin audio.")
        for (i in 0 until parts.length()) {
            val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
            val b64 = inline.optString("data", "")
            if (b64.isNotBlank()) {
                val mime = inline.optString("mimeType", "audio/L16;codec=pcm;rate=24000")
                val bytes = Base64.getDecoder().decode(b64)
                if (bytes.isNotEmpty()) return@withContext AudioOutcome(bytes = bytes, mimeType = mime)
            }
        }
        throw IllegalStateException("Gemini TTS no incluyó datos de audio en la respuesta.")
    }

    internal fun buildTtsPayload(
        text: String,
        voiceName: String,
        stylePrompt: String? = null,
        languageCode: String? = null,
    ): JSONObject {
        val part = JSONObject().put("text", text)
        if (!stylePrompt.isNullOrBlank()) {
            part.put("speechMetadata", JSONObject().put("style", stylePrompt.trim()))
        }
        val speechConfig = JSONObject().put(
            "voiceConfig",
            JSONObject().put(
                "prebuiltVoiceConfig",
                JSONObject().put("voiceName", voiceName),
            ),
        )
        if (!languageCode.isNullOrBlank()) {
            speechConfig.put("languageCode", languageCode)
        }
        return JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(part)),
                ),
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put("speechConfig", speechConfig),
            )
        }
    }

    internal fun convertOpenAiToolsToGemini(openAiToolsJson: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until openAiToolsJson.length()) {
            val fn = openAiToolsJson.optJSONObject(i)?.optJSONObject("function") ?: continue
            val name = fn.optString("name", "").trim()
            if (name.isBlank()) continue
            val desc = fn.optString("description", "")
            val decl = JSONObject()
                .put("name", name)
                .put("description", desc)
            val params = fn.optJSONObject("parameters")
            if (params != null && params.optJSONObject("properties")?.length() ?: 0 > 0) {
                decl.put("parameters", sanitizeSchemaForGemini(params))
            }
            out.put(decl)
        }
        return out
    }

    private fun sanitizeSchemaForGemini(src: JSONObject): JSONObject {
        val out = JSONObject()
        val keys = src.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "additionalProperties" || k == "\$schema" || k == "default") continue
            val v = src.get(k)
            when {
                k == "type" && v is String -> out.put(k, v.uppercase())
                v is JSONObject -> out.put(k, sanitizeSchemaForGemini(v))
                v is JSONArray -> {
                    val arr = JSONArray()
                    for (idx in 0 until v.length()) {
                        val item = v.get(idx)
                        arr.put(if (item is JSONObject) sanitizeSchemaForGemini(item) else item)
                    }
                    out.put(k, arr)
                }
                else -> out.put(k, v)
            }
        }
        return out
    }

    private fun extractPlainText(body: String): String {
        val root = JSONObject(body)
        val parts = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue
            if (p.optBoolean("thought", false)) continue
            val t = p.optString("text", "")
            if (t.isNotEmpty()) sb.append(t)
        }
        return sb.toString().trim()
    }

    private fun parseToolArgs(rawArgs: String): Map<String, JsonElement> {
        val clean = rawArgs.trim()
        if (clean.isBlank()) return emptyMap()
        return runCatching {
            val elem = kotlinxJson.parseToJsonElement(clean)
            (elem as? JsonObject)?.toMap() ?: emptyMap()
        }.getOrDefault(emptyMap())
    }

    private fun looksLikeToolsUnsupported(body: String): Boolean {
        val lower = body.lowercase()
        return ("function" in lower || "tool" in lower) &&
            ("not support" in lower || "unsupported" in lower || "invalid" in lower)
    }

    private fun formatHttpError(code: Int, body: String, action: String): String {
        val serverMsg = runCatching {
            val obj = JSONObject(body)
            obj.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
        }.getOrNull().orEmpty().take(160)

        return when (code) {
            400 -> "Petición inválida (400)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            401, 403 -> "API Key de Gemini inválida o sin permiso ($code)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            404 -> "Modelo no encontrado (404)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            410 -> "Modelo obsoleto o retirado (410)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            429 -> "Cuota o límite alcanzado en tu plan (429)${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
            else -> "Error HTTP $code al $action${if (serverMsg.isNotBlank()) ": $serverMsg" else "."}"
        }
    }

    private fun executeGet(url: String, apiKey: String): HttpResult {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        return readHttpResult(conn)
    }

    private fun executePost(url: String, apiKey: String, jsonBody: String): HttpResult {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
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

    companion object {
        const val GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta"
        const val DEFAULT_CHAT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_FALLBACK_MODEL = "gemini-2.5-flash-lite"
        const val GOOGLE_AI_STUDIO_KEY_URL = "https://aistudio.google.com/apikey"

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

        fun isTransientError(e: Exception): Boolean {
            val msg = e.message.orEmpty().lowercase()
            if ("401" in msg || "403" in msg) return false
            return "404" in msg || "410" in msg || "429" in msg || "503" in msg || "504" in msg ||
                "unavailable" in msg || "overloaded" in msg || "quota" in msg ||
                "rate limit" in msg || "not found" in msg || "deprecated" in msg || "retired" in msg
        }

        /**
         * Indica si conviene rotar a otro modelo o proveedor ante este fallo:
         * cubre timeouts, caídas de red, 404/410, 429, 5xx, restricciones de plan/tier (403 model/billing)
         * y errores 400 de formato/capacidad del modelo; solo detiene reintento en misma clave cuando es 401.
         */
        fun isFallbackEligibleError(e: Exception): Boolean {
            if (e is kotlinx.coroutines.TimeoutCancellationException || e is java.net.SocketTimeoutException || e is IOException) {
                val m = e.message.orEmpty().lowercase()
                if ("401" in m || "api key inválida" in m) return false
                return true
            }
            val msg = e.message.orEmpty().lowercase()
            if ("401" in msg || "api key inválida" in msg || "falta configurar" in msg) return false
            if (isTransientError(e)) return true
            return "400" in msg || "403" in msg || "500" in msg || "502" in msg ||
                "timeout" in msg || "timed out" in msg || "respuesta vacía" in msg || "free_tier" in msg || "billing" in msg
        }
    }
}
