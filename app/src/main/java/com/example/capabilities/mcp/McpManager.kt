package com.example.capabilities.mcp

import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.guard.RiskLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Gestor de servidores MCP (Fase 3.3): persiste la configuración en el store
 * unificado, hace el handshake con cada servidor, descubre sus tools y las
 * expone al cerebro con nombres locales `servidor__tool`.
 *
 * Ideas portadas de nanoMuse: riesgo configurable **por servidor**, nombres
 * `server__tool`, y catálogo editable desde la app (nunca ficheros a mano).
 */
class McpManager(private val config: MurConfigStore) {

    private val client = McpClient()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _servers = MutableStateFlow<List<McpServerConfig>>(emptyList())
    val servers: StateFlow<List<McpServerConfig>> = _servers.asStateFlow()

    private val _tools = MutableStateFlow<List<McpToolInfo>>(emptyList())
    val tools: StateFlow<List<McpToolInfo>> = _tools.asStateFlow()

    /** serverId → último mensaje de estado/error (para la UI). */
    private val _status = MutableStateFlow<Map<String, String>>(emptyMap())
    val status: StateFlow<Map<String, String>> = _status.asStateFlow()

    private val sessions = ConcurrentHashMap<String, McpClient.Session>()
    private val localIndex = ConcurrentHashMap<String, McpToolInfo>()

    /** Tools descubiertas por servidor, aún sin nombre local. */
    private val pendingTools = ConcurrentHashMap<String, List<McpToolInfo>>()

    // --- Persistencia ---

    suspend fun load() {
        val raw = config.getString(KEY_SERVERS)
        val list = runCatching {
            if (raw.isBlank()) emptyList() else json.decodeFromString<List<McpServerConfig>>(raw)
        }.getOrDefault(emptyList())
        _servers.value = list
        refreshAll()
    }

    private suspend fun save(list: List<McpServerConfig>) {
        _servers.value = list
        config.putString(KEY_SERVERS, json.encodeToString(list))
    }

    // --- Alta / baja / activación ---

    suspend fun addServer(name: String, url: String, token: String, risk: String): Result<McpServerConfig> {
        val cleanName = name.trim()
        val cleanUrl = url.trim()
        if (cleanName.isBlank()) return Result.failure(IllegalArgumentException("El servidor necesita un nombre."))
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return Result.failure(IllegalArgumentException("La URL debe empezar por http:// o https://."))
        }
        val server = McpServerConfig(
            id = UUID.randomUUID().toString().take(8),
            name = cleanName,
            url = cleanUrl,
            bearerToken = token.trim(),
            risk = if (risk == "sensitive") "sensitive" else "moderate",
        )
        save(_servers.value + server)
        refreshServer(server.id)
        return Result.success(server)
    }

    suspend fun removeServer(id: String) {
        sessions.remove(id)
        save(_servers.value.filterNot { it.id == id })
        rebuildTools()
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        save(_servers.value.map { if (it.id == id) it.copy(enabled = enabled) else it })
        if (!enabled) sessions.remove(id)
        refreshServer(id)
        rebuildTools()
    }

    // --- Descubrimiento ---

    suspend fun refreshAll() {
        _servers.value.filter { it.enabled }.forEach { refreshServer(it.id) }
        rebuildTools()
    }

    suspend fun refreshServer(id: String): Result<Int> {
        val server = _servers.value.firstOrNull { it.id == id }
            ?: return Result.failure(IllegalArgumentException("Servidor MCP no encontrado."))
        if (!server.enabled) return Result.success(0)
        setStatus(id, "Conectando…")
        return runCatching {
            val session = client.initialize(server.url, server.bearerToken).getOrThrow()
            client.markInitialized(server.url, server.bearerToken, session)
            sessions[id] = session
            val remote = client.listTools(server.url, server.bearerToken, session).getOrThrow()
            pendingTools[id] = remote.map { tool ->
                McpToolInfo(
                    serverId = server.id,
                    serverName = server.name,
                    remoteName = tool.name,
                    localName = "",
                    description = tool.description,
                    inputSchemaJson = tool.inputSchemaJson,
                )
            }
            setStatus(id, "${remote.size} tools · ${session.serverName.ifBlank { "listo" }}")
            rebuildTools()
            remote.size
        }.recover { err ->
            sessions.remove(id)
            pendingTools.remove(id)
            setStatus(id, err.message ?: "No se pudo conectar.")
            throw err
        }
    }

    /** Recalcula la lista visible de tools con nombres locales únicos. */
    private fun rebuildTools() {
        val all = mutableListOf<McpToolInfo>()
        val used = mutableSetOf<String>()
        _servers.value.filter { it.enabled }.forEach { server ->
            pendingTools[server.id].orEmpty().forEach { tool ->
                val base = localName(server.name, tool.remoteName)
                var candidate = base
                var suffix = 2
                while (candidate in used && suffix <= 9) {
                    candidate = "${base}_$suffix"
                    suffix++
                }
                used += candidate
                all += tool.copy(localName = candidate)
            }
        }
        localIndex.clear()
        all.forEach { localIndex[it.localName] = it }
        _tools.value = all
    }

    // --- Ejecución ---

    fun hasTool(localName: String): Boolean = localIndex.containsKey(localName)

    fun toolInfo(localName: String): McpToolInfo? = localIndex[localName]

    /** Riesgo configurado para la tool (por servidor). */
    fun riskFor(localName: String): RiskLevel {
        val info = localIndex[localName] ?: return RiskLevel.MODERATE
        val server = _servers.value.firstOrNull { it.id == info.serverId }
        return if (server?.risk == "sensitive") RiskLevel.SENSITIVE else RiskLevel.MODERATE
    }

    suspend fun callTool(localName: String, args: Map<String, JsonElement>): String {
        val info = localIndex[localName]
            ?: return "No conozco la tool MCP \"$localName\"."
        val server = _servers.value.firstOrNull { it.id == info.serverId }
            ?: return "El servidor \"${info.serverName}\" ya no está configurado."
        if (!server.enabled) return "El servidor \"${server.name}\" está desactivado."

        var session = sessions[server.id]
        if (session == null) {
            client.initialize(server.url, server.bearerToken).onSuccess { s ->
                client.markInitialized(server.url, server.bearerToken, s)
                session = s
                sessions[server.id] = s
            }.onFailure { err ->
                setStatus(server.id, err.message ?: "Sin conexión.")
                return "No pude conectar con ${server.name}: ${err.message}"
            }
        }

        return client.callTool(
            url = server.url,
            token = server.bearerToken,
            session = session!!,
            toolName = info.remoteName,
            arguments = toJsonObject(args),
        ).getOrElse { err ->
            "La tool MCP falló: ${err.message ?: "error inesperado"}"
        }
    }

    private fun setStatus(id: String, message: String) {
        _status.value = _status.value + (id to message)
    }

    // --- Nombres y argumentos ---

    companion object {
        private const val KEY_SERVERS = "mcp_servers"

        /** Nombre local `servidor__tool`, sanitizado y ≤ 64 caracteres (límite de Gemini). */
        fun localName(serverName: String, remoteName: String): String {
            val slug = sanitize(serverName).trim('_').take(20).ifBlank { "mcp" }
            val tool = sanitize(remoteName).trim('_').take(28).ifBlank { "tool" }
            return "${slug}__$tool".take(64)
        }

        fun sanitize(value: String): String =
            value.map { ch -> if (ch.isLetterOrDigit() || ch == '_' || ch == '-') ch else '_' }.joinToString("")

        /** Convierte los argumentos del modelo (JsonElement) a JSONObject de org.json. */
        fun toJsonObject(args: Map<String, JsonElement>): JSONObject {
            val out = JSONObject()
            args.forEach { (key, value) ->
                val converted = convert(value) ?: return@forEach
                out.put(key, converted)
            }
            return out
        }

        private fun convert(element: JsonElement): Any? = when (element) {
            is JsonPrimitive -> when {
                element.isString -> element.content
                else -> element.booleanOrNull
                    ?: element.intOrNull
                    ?: element.doubleOrNull
                    ?: element.content
            }

            is JsonArray -> element.mapNotNull { convert(it) }
            is JsonObject -> {
                val obj = JSONObject()
                element.forEach { (k, v) -> convert(v)?.let { obj.put(k, it) } }
                obj
            }

            else -> null
        }
    }
}
