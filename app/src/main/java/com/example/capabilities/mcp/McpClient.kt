package com.example.capabilities.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cliente MCP mínimo en Kotlin (Fase 3.3), reescrito desde cero siguiendo el
 * protocolo JSON-RPC 2.0 sobre **streamable HTTP** (el transporte viable en
 * Android; stdio no aplica). Acepta respuestas JSON puras o SSE (`data: {...}`).
 *
 * Handshake: `initialize` → `notifications/initialized` → `tools/list` / `tools/call`.
 * Si el servidor devuelve `Mcp-Session-Id`, se reenvía en las llamadas siguientes.
 */
class McpClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
) {

    class McpException(message: String) : IOException(message)

    /** Resultado del handshake: id de sesión del servidor (puede ser vacío) y su nombre. */
    data class Session(val id: String, val serverName: String = "")

    suspend fun initialize(url: String, token: String): Result<Session> = withContext(Dispatchers.IO) {
        val params = JSONObject()
            .put("protocolVersion", PROTOCOL_VERSION)
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "mur").put("version", "1.0"))
        val request = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", "initialize")
            .put("params", params)

        runCatching {
            val (json, sessionId) = post(url, token, request.toString(), sessionId = null, expectedId = 1)
            val result = json.optJSONObject("result")
                ?: throw McpException(json.optString("error", "respuesta inesperada").ifBlank { "initialize falló" })
            val info = result.optJSONObject("serverInfo")
            Session(
                id = sessionId.orEmpty(),
                serverName = info?.optString("name").orEmpty(),
            )
        }
    }

    /** Envía `notifications/initialized` (sin id: es notificación). Falla en silencio. */
    suspend fun markInitialized(url: String, token: String, session: Session) {
        val notification = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", "notifications/initialized")
        runCatching { post(url, token, notification.toString(), session.id, expectedId = null) }
    }

    suspend fun listTools(url: String, token: String, session: Session): Result<List<McpRemoteTool>> =
        withContext(Dispatchers.IO) {
            val request = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 2)
                .put("method", "tools/list")
            runCatching {
                val (json, _) = post(url, token, request.toString(), session.id, expectedId = 2)
                val tools = json.optJSONObject("result")?.optJSONArray("tools") ?: JSONArray()
                (0 until tools.length()).mapNotNull { i ->
                    val tool = tools.optJSONObject(i) ?: return@mapNotNull null
                    val name = tool.optString("name").trim()
                    if (name.isBlank()) return@mapNotNull null
                    McpRemoteTool(
                        name = name,
                        description = tool.optString("description").trim(),
                        inputSchemaJson = tool.optJSONObject("inputSchema")?.toString().orEmpty(),
                    )
                }
            }
        }

    /**
     * Ejecuta una tool remota y devuelve el texto concatenado de su contenido.
     * Si el servidor marca `isError`, el texto se antepone con "Error MCP:".
     */
    suspend fun callTool(
        url: String,
        token: String,
        session: Session,
        toolName: String,
        arguments: JSONObject,
    ): Result<String> = withContext(Dispatchers.IO) {
        val request = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 3)
            .put("method", "tools/call")
            .put("params", JSONObject().put("name", toolName).put("arguments", arguments))
        runCatching {
            val (json, _) = post(url, token, request.toString(), session.id, expectedId = 3)
            val result = json.optJSONObject("result")
                ?: throw McpException(json.optString("error").ifBlank { "tools/call falló" })
            val content = result.optJSONArray("content")
            val text = if (content == null) {
                result.optString("text").orEmpty()
            } else {
                (0 until content.length()).joinToString("\n") { i ->
                    content.optJSONObject(i)?.optString("text").orEmpty()
                }
            }.trim()
            val prefix = if (result.optBoolean("isError", false)) "Error MCP: " else ""
            if (text.isBlank()) "${prefix}La tool remota no devolvió texto." else prefix + text
        }
    }

    /** POST JSON-RPC; devuelve el objeto JSON de respuesta y el `Mcp-Session-Id`. */
    private fun post(
        url: String,
        token: String,
        body: String,
        sessionId: String?,
        expectedId: Int?,
    ): Pair<JSONObject, String?> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json, text/event-stream")
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer ${token.trim()}")
            if (!sessionId.isNullOrBlank()) setRequestProperty("Mcp-Session-Id", sessionId)
            setFixedLengthStreamingMode(body.toByteArray(Charsets.UTF_8).size)
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw McpException(httpError(code, raw))
            }
            val json = parseJsonRpc(raw, expectedId)
                ?: throw McpException("Respuesta MCP no entendida (HTTP $code).")
            return json to conn.getHeaderField("Mcp-Session-Id")
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val PROTOCOL_VERSION = "2025-06-18"

        /**
         * Parsea la respuesta: JSON puro o stream SSE. Para SSE se recogen las
         * líneas `data:` y se queda la que trae el id esperado (o la primera con
         * result/error).
         */
        internal fun parseJsonRpc(raw: String, expectedId: Int?): JSONObject? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("{")) {
                return runCatching { JSONObject(trimmed) }.getOrNull()
            }
            val payloads = trimmed.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("data:") }
                .map { it.substringAfter("data:").trim() }
                .filter { it.startsWith("{") }
                .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
                .toList()
            if (payloads.isEmpty()) return null
            if (expectedId != null) {
                payloads.firstOrNull { it.opt("id")?.toString() == expectedId.toString() }?.let { return it }
            }
            return payloads.firstOrNull { it.has("result") || it.has("error") } ?: payloads.last()
        }

        internal fun httpError(code: Int, body: String): String {
            val detail = runCatching {
                JSONObject(body).optJSONObject("error")?.optString("message")
                    ?: JSONObject(body).optString("message")
            }.getOrNull().orEmpty().take(140)
            return when (code) {
                401, 403 -> "Servidor MCP rechazó la autenticación ($code)${if (detail.isNotBlank()) ": $detail" else "."}"
                404 -> "Endpoint MCP no encontrado (404). Revisa la URL."
                429 -> "Límite de peticiones del servidor MCP (429)."
                else -> "Error HTTP $code del servidor MCP${if (detail.isNotBlank()) ": $detail" else "."}"
            }
        }
    }
}
