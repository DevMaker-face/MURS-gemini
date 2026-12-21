package com.example.capabilities.mcp

import kotlinx.serialization.Serializable

/**
 * Servidor MCP configurado por la persona (idea portada de nanoMuse conectores:
 * catálogo de servidores remotos con auth, compartibles entre dispositivos).
 */
@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    /** Token Bearer opcional. Se guarda local, nunca se envía a un tercero. */
    val bearerToken: String = "",
    /** Riesgo por servidor: "moderate" (defecto) o "sensitive". */
    val risk: String = "moderate",
    val enabled: Boolean = true,
)

/**
 * Tool remota descubierta en un servidor MCP. [localName] es el nombre con el que
 * el modelo la invoca (`servidor__tool`, sanitizado y ≤ 64 caracteres).
 */
data class McpToolInfo(
    val serverId: String,
    val serverName: String,
    val remoteName: String,
    val localName: String,
    val description: String,
    /** JSON Schema crudo de entrada (se traduce a Schema de Gemini y a JSON OpenAI). */
    val inputSchemaJson: String,
)

/** Tool remota tal cual la devuelve `tools/list`. */
data class McpRemoteTool(
    val name: String,
    val description: String,
    val inputSchemaJson: String,
)
