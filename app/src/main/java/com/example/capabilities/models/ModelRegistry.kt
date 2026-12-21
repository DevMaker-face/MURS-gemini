package com.example.capabilities.models

import android.content.Context
import com.example.capabilities.config.MurConfigStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Capacidades clasificadas de un modelo. La clasificación es persistente: se
 * hace UNA vez cuando el modelo aparece y solo se repite si la persona o MUR
 * lo piden. `codingScore` sale de pruebas REALES ejecutadas en la PC de MUR.
 */
@Serializable
data class ModelCapabilities(
    val text: Boolean = false,
    val coding: Boolean = false,
    val codingScore: Int = 0,
    /** Detección por nombre (heurística): generadores de imagen. */
    val image: Boolean = false,
)

/** Un modelo del registro persistente de MUR. */
@Serializable
data class RegisteredModel(
    val id: String,
    val provider: String,
    val baseUrl: String,
    val model: String,
    val capabilities: ModelCapabilities = ModelCapabilities(),
    val classified: Boolean = false,
    val addedAt: Long = 0L,
    val lastUsedAt: Long = 0L,
    val uses: Int = 0,
)

object ModelRegistryJson {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun idFor(provider: String, model: String): String = "$provider::$model"

    fun encode(models: List<RegisteredModel>): String = json.encodeToString<List<RegisteredModel>>(models)

    fun decode(raw: String): List<RegisteredModel> =
        runCatching { json.decodeFromString<List<RegisteredModel>>(raw) }.getOrDefault(emptyList())
}

/**
 * Registro persistente de modelos (MUR agencia multi-modelo): vive en el store
 * unificado ([MurConfigStore.modelRegistry], JSON). Los modelos que dan 404 se
 * eliminan de la lista; los nuevos entran sin clasificar hasta probarlos.
 */
class ModelRegistry(context: Context) {

    private val config = MurConfigStore(context)

    suspend fun list(): List<RegisteredModel> = ModelRegistryJson.decode(config.current().modelRegistry)

    suspend fun upsert(model: RegisteredModel) {
        config.update { current ->
            val models = ModelRegistryJson.decode(current.modelRegistry)
                .filterNot { it.id == model.id } + model
            current.copy(modelRegistry = ModelRegistryJson.encode(models))
        }
    }

    suspend fun bumpUse(id: String) {
        config.update { current ->
            val models = ModelRegistryJson.decode(current.modelRegistry).map { model ->
                if (model.id == id) {
                    model.copy(lastUsedAt = System.currentTimeMillis(), uses = model.uses + 1)
                } else {
                    model
                }
            }
            current.copy(modelRegistry = ModelRegistryJson.encode(models))
        }
    }

    /** Un modelo que da 404 desaparece de la lista (regla de MUR). */
    suspend fun remove(id: String) {
        config.update { current ->
            current.copy(
                modelRegistry = ModelRegistryJson.encode(
                    ModelRegistryJson.decode(current.modelRegistry).filterNot { it.id == id },
                ),
            )
        }
    }

    suspend fun find(idOrModel: String): RegisteredModel? {
        val query = idOrModel.trim()
        if (query.isEmpty()) return null
        return list().firstOrNull { model ->
            model.id.equals(query, ignoreCase = true) ||
                model.model.equals(query, ignoreCase = true) ||
                model.id.endsWith("::$query", ignoreCase = true) ||
                model.model.endsWith("/$query", ignoreCase = true)
        }
    }
}