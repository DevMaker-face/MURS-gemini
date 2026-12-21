package com.example.capabilities.providers

import android.content.res.AssetManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException

/**
 * Proveedor de modelos compatible con la API de OpenAI (Fase 3.5, idea portada
 * del catálogo canónico de nanoMuse reescrita): nombre, URL base, dónde pedir la
 * clave y qué capacidades tiene su familia de modelos.
 */
@Serializable
data class ProviderDef(
    val id: String,
    val name: String,
    val baseUrl: String = "",
    val keyPage: String = "",
    /** "key" = pide API key, "local" = servidor local sin clave. */
    val auth: String = "key",
    val capabilities: List<String> = listOf("chat"),
) {
    fun supports(capability: String): Boolean = capabilities.any { it.equals(capability, ignoreCase = true) }
}

/**
 * Carga el catálogo desde `assets/providers.json`. Es la única fuente de verdad:
 * la UI y la resolución de slots leen de aquí, nunca de listas hardcodeadas.
 */
class ProviderCatalogue(private val assets: AssetManager) {

    private val json = Json { ignoreUnknownKeys = true }

    @Throws(IOException::class)
    fun load(): List<ProviderDef> {
        val raw = assets.open(ASSET_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val providers = json.decodeFromString<List<ProviderDef>>(raw)
        require(providers.isNotEmpty()) { "El catálogo de proveedores está vacío." }
        return providers
    }

    companion object {
        const val ASSET_NAME = "providers.json"

        /** Proveedor por defecto al abrir la app (el que ya usa MUR). */
        const val DEFAULT_PROVIDER_ID = "nvidia-nim"
    }
}
