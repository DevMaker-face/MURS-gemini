package com.example.capabilities.models

import android.content.Context
import com.example.capabilities.pc.PcEngine
import com.example.capabilities.pc.PcRunner
import com.example.data.MurLocalStore
import com.example.data.OpenAiCompatibleClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray

/**
 * Agencia de modelos de MUR: sincroniza el catálogo del proveedor configurado,
 * clasifica UNA vez cada modelo nuevo por capacidades (texto + código probado
 * de verdad ejecutando el código generado en la PC de MUR) y delega subtareas
 * al modelo adecuado. Los modelos que dan 404 se eliminan del registro.
 */
class ModelAgent(
    private val context: Context,
    private val store: MurLocalStore,
) {

    val registry = ModelRegistry(context)
    private val client = OpenAiCompatibleClient()
    private val pcEngine by lazy { PcEngine(context) }

    // --- Catálogo ---

    suspend fun catalog(): String {
        val models = registry.list()
        if (models.isEmpty()) {
            return "Mi registro de modelos está vacío. Configura un proveedor OpenAI-compatible en el panel " +
                "(URL base + API key) y usa model_resync para traer sus modelos."
        }
        return buildString {
            appendLine("Mi registro de modelos (${models.size}):")
            models.forEach { model ->
                val capabilities = if (model.classified) {
                    val cap = model.capabilities
                    "texto: ${if (cap.text) "sí" else "no"}; código: ${cap.codingScore}/10; " +
                        "imagen: ${if (cap.image) "sí (heurística)" else "no"}"
                } else {
                    "SIN CLASIFICAR (usa model_classify)"
                }
                appendLine("- ${model.model} (${model.provider}) — $capabilities; usos: ${model.uses}.")
            }
            append("Clasifica solo los nuevos, sincroniza con model_resync cuando aparezcan modelos y delega con model_delegate.")
        }.trim()
    }

    // --- Sincronización ---

    /** Trae los modelos del proveedor configurado y agrega solo los nuevos. */
    suspend fun sync(): String {
        val config = store.userPrefsFlow.first().openAiConfig
        if (config.baseUrl.isBlank() || config.apiKey.isBlank()) {
            return "No hay proveedor OpenAI-compatible configurado (URL base y API key) en el panel. " +
                "Configúralo primero para poder sincronizar modelos."
        }
        val fetched = client.fetchModels(config.baseUrl, config.apiKey)
            .getOrElse { return "No pude listar modelos del proveedor: ${it.message}" }
        val provider = providerLabel(config.baseUrl)
        val normalizedBase = client.normalizeBaseUrl(config.baseUrl)
        val known = registry.list().map { it.id }.toSet()
        val fresh = fetched.filter { ModelRegistryJson.idFor(provider, it) !in known }
        fresh.forEach { model ->
            registry.upsert(
                RegisteredModel(
                    id = ModelRegistryJson.idFor(provider, model),
                    provider = provider,
                    baseUrl = normalizedBase,
                    model = model,
                    addedAt = System.currentTimeMillis(),
                ),
            )
        }
        val total = registry.list()
        return buildString {
            appendLine("Sincronización con el proveedor: ofrece ${fetched.size} modelos.")
            if (fresh.isEmpty()) {
                appendLine("No hay modelos nuevos; mi registro ya está al día.")
            } else {
                appendLine("${fresh.size} nuevos agregados (sin clasificar):")
                fresh.take(15).forEach { appendLine("- $it") }
                if (fresh.size > 15) appendLine("… y ${fresh.size - 15} más.")
                appendLine("Clasifícalos con model_classify para conocer sus capacidades (una sola vez cada uno).")
            }
            append("Total en mi registro: ${total.size} (${total.count { !it.classified }} sin clasificar).")
        }.trim()
    }

    // --- Clasificación por capacidades ---

    /**
     * Clasifica un modelo nuevo (o el siguiente sin clasificar si [idOrModel]
     * viene vacío): prueba texto con un prompt mínimo y código generando una
     * función JavaScript que se EJECUTA de verdad en la PC de MUR (3 pruebas).
     * El resultado queda persistido; no se repite salvo petición explícita.
     */
    suspend fun classify(idOrModel: String): String {
        val query = idOrModel.trim()
        val model = if (query.isEmpty()) {
            registry.list().firstOrNull { !it.classified }
        } else {
            registry.find(query)
        }
        if (model == null) {
            return if (query.isEmpty()) {
                "Todos los modelos de mi registro ya están clasificados."
            } else {
                "No tengo ese modelo en mi registro. Usa model_resync primero (model_catalog lo lista)."
            }
        }

        val config = store.userPrefsFlow.first().openAiConfig
        if (config.apiKey.isBlank()) {
            return "No hay API key del proveedor en el panel: sin ella no puedo probar modelos."
        }
        if (!sameProvider(model.baseUrl, config.baseUrl)) {
            return "El modelo ${model.model} es del proveedor ${model.provider}, pero tu proveedor configurado es otro. " +
                "Cámbialo en el panel y sincroniza de nuevo."
        }

        // Prueba de texto: responde algo coherente.
        val textProbe = runCatching {
            client.completeChatWithTools(
                baseUrl = model.baseUrl,
                apiKey = config.apiKey,
                modelId = model.model,
                systemPrompt = "Respondes corto y exacto.",
                history = emptyList(),
                userText = "Responde exactamente: OK",
                toolsJson = JSONArray(),
                onToolExecuted = { _, _ -> "" },
            )
        }
        val textOk = textProbe.getOrNull()?.rawResponse?.isNotBlank() == true

        // Prueba de código: genera la función y la ejecuta en la PC de MUR.
        var codingScore = 0
        val codeProbe = runCatching {
            client.completeChatWithTools(
                baseUrl = model.baseUrl,
                apiKey = config.apiKey,
                modelId = model.model,
                systemPrompt = "Escribes código JavaScript funcional y respondes solo con código.",
                history = emptyList(),
                userText = CODING_PROBE_PROMPT,
                toolsJson = JSONArray(),
                onToolExecuted = { _, _ -> "" },
            )
        }
        val generatedCode = codeProbe.getOrNull()?.rawResponse?.let { extractCodeBlock(it) }
        if (generatedCode != null) {
            codingScore = scoreCodingOnPc(generatedCode)
        }

        registry.upsert(
            model.copy(
                capabilities = ModelCapabilities(
                    text = textOk,
                    coding = codingScore > 0,
                    codingScore = codingScore,
                    image = imageHeuristic(model.model),
                ),
                classified = true,
            ),
        )

        return buildString {
            appendLine("Modelo ${model.model} clasificado (queda persistente):")
            appendLine("- Texto: ${if (textOk) "responde" else "FALLÓ la prueba básica"}.")
            textProbe.exceptionOrNull()?.let { appendLine("  (error: ${it.message})") }
            appendLine("- Código: $codingScore/10 (${if (codingScore > 0) "superó" else "no superó"} las pruebas ejecutadas en mi PC).")
            codeProbe.exceptionOrNull()?.let { appendLine("  (error: ${it.message})") }
            appendLine("- Imagen: ${if (imageHeuristic(model.model)) "probable por su nombre (heurística, sin verificar)" else "no detectada"}.")
            append("Ya no lo volveré a clasificar salvo que me lo pidas.")
        }.trim()
    }

    private suspend fun scoreCodingOnPc(code: String): Int {
        val harness = buildCodingHarness(code)
        val name = "probe_${System.currentTimeMillis()}.js"
        val file = withContext(Dispatchers.IO) {
            pcEngine.workspace.writeText(name, harness).getOrNull()
        } ?: return 0
        val result = runCatching { PcRunner.run(file, pcEngine.workspace, 15_000L) }.getOrNull()
        withContext(Dispatchers.IO) { runCatching { pcEngine.workspace.delete(name) } }
        return result?.let { parseProbeScore(it.output) } ?: 0
    }

    // --- Delegación ---

    /** Ejecuta una subtarea con un modelo específico del registro. */
    suspend fun delegate(idOrModel: String, task: String): String {
        val query = idOrModel.trim()
        if (query.isEmpty()) return "Indica el modelo (nombre o id de mi registro; model_catalog los lista)."
        if (task.isBlank()) return "Indica la tarea concreta que quiero delegar."
        val model = registry.find(query)
            ?: return "No tengo ese modelo en mi registro. Usa model_resync para traer los modelos del proveedor."
        val config = store.userPrefsFlow.first().openAiConfig
        if (config.apiKey.isBlank()) return "No hay API key del proveedor en el panel."
        if (!sameProvider(model.baseUrl, config.baseUrl)) {
            return "Ese modelo es de ${model.provider}, pero tu proveedor configurado es otro. Cámbialo en el panel."
        }
        val outcome = runCatching {
            client.completeChatWithTools(
                baseUrl = model.baseUrl,
                apiKey = config.apiKey,
                modelId = model.model,
                systemPrompt = "Eres el colaborador experto de MUR para una subtarea concreta. " +
                    "Responde con precisión, sin rodeos y en español; si la tarea pide código, entrégalo completo y funcional.",
                history = emptyList(),
                userText = task,
                toolsJson = JSONArray(),
                onToolExecuted = { _, _ -> "" },
            )
        }
        return outcome.fold(
            onSuccess = { result ->
                registry.bumpUse(model.id)
                "Resultado de ${model.model}:\n${result.rawResponse.take(6000)}"
            },
            onFailure = { err ->
                val message = err.message.orEmpty()
                if (isModelGone(message)) {
                    registry.remove(model.id)
                    "El modelo ${model.model} dio 404 (ya no existe en el proveedor): lo quité de mi registro."
                } else {
                    "No pude usar ${model.model}: $message"
                }
            },
        )
    }

    private fun sameProvider(a: String, b: String): Boolean =
        client.normalizeBaseUrl(a) == client.normalizeBaseUrl(b)
}

internal const val CODING_PROBE_PROMPT =
    "Escribe SOLO código JavaScript, sin markdown, sin backticks y sin explicación: " +
        "una función llamada suma(a, b) que devuelva la suma de dos números enteros."

private val IMAGE_NAME_HINTS = listOf(
    "imagen", "dall-e", "dall·e", "flux", "stable-diffusion", "sdxl",
    "image", "kandinsky", "playground", "wan2", "cogview", "seedream", "ideogram",
)

/** Extrae código de una respuesta (fences markdown o texto pelado). */
internal fun extractCodeBlock(response: String): String? {
    val fence = Regex("```[a-zA-Z]*\\s*\\n?(.*?)```", RegexOption.DOT_MATCHES_ALL).find(response)
    val code = (fence?.groupValues?.getOrNull(1) ?: response).trim()
    return code.takeIf { it.isNotBlank() && (it.contains("function") || it.contains("=>")) }
}

/** Añade 3 pruebas deterministas alrededor del código generado. */
internal fun buildCodingHarness(code: String): String = code + "\n" + listOf(
    "try { console.log(\"T1\", suma(2, 3)); } catch (e) { console.log(\"T1\", \"ERR\"); }",
    "try { console.log(\"T2\", suma(-1, 1)); } catch (e) { console.log(\"T2\", \"ERR\"); }",
    "try { console.log(\"T3\", suma(0, 0)); } catch (e) { console.log(\"T3\", \"ERR\"); }",
).joinToString("\n")

/** Calificación 0..10 según pruebas superadas (3 → 10, 2 → 6, 1 → 3, 0 → 0). */
internal fun parseProbeScore(output: String): Int {
    val expected = mapOf("T1" to "5", "T2" to "0", "T3" to "0")
    val passed = output.lineSequence().count { line ->
        val parts = line.trim().split(Regex("\\s+"))
        parts.size == 2 && expected[parts[0]] == parts[1]
    }
    return when (passed) {
        3 -> 10
        2 -> 6
        1 -> 3
        else -> 0
    }
}

/** Heurística por nombre para generadores de imagen (sin verificación en vivo). */
internal fun imageHeuristic(modelName: String): Boolean {
    val normalized = modelName.lowercase()
    return IMAGE_NAME_HINTS.any { it in normalized }
}

/** ¿El error indica que el modelo ya no existe (404 / not_found / does not exist)? */
internal fun isModelGone(message: String): Boolean {
    val lower = message.lowercase()
    if ("404" in lower || "not_found" in lower) return true
    if ("does not exist" in lower || "not found" in lower) {
        return "model" in lower || "modelo" in lower || "endpoint" in lower
    }
    return false
}

/** Nombre corto del proveedor a partir de su URL base (con o sin esquema). */
internal fun providerLabel(baseUrl: String): String {
    val trimmed = baseUrl.trim()
    val direct = runCatching { java.net.URI(trimmed).host }.getOrNull()
    if (!direct.isNullOrBlank()) return direct
    val withScheme = runCatching { java.net.URI("https://$trimmed").host }.getOrNull()
    return withScheme?.takeIf { it.isNotBlank() } ?: trimmed
}