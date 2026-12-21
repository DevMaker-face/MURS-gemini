package com.example.capabilities.mcp

import android.content.res.AssetManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException

/**
 * Conector del catálogo (idea portada de nanoMuse): una entrada lista para
 * configurar que apunta a un servidor MCP conocido. [auth] indica cómo se
 * autentica: "key" (token propio), "oauth" (flujo OAuth, aún no disponible) o
 * "none".
 */
@Serializable
data class ConnectorDef(
    val id: String,
    val name: String,
    val description: String = "",
    val url: String = "",
    val auth: String = "key",
    val risk: String = "moderate",
    val docsUrl: String = "",
)

/** Carga `assets/connectors.json`; es solo material de catálogo, editable por la persona. */
class ConnectorCatalogue(private val assets: AssetManager) {

    private val json = Json { ignoreUnknownKeys = true }

    @Throws(IOException::class)
    fun load(): List<ConnectorDef> {
        val raw = assets.open(ASSET_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return json.decodeFromString<List<ConnectorDef>>(raw)
    }

    companion object {
        const val ASSET_NAME = "connectors.json"
    }
}
