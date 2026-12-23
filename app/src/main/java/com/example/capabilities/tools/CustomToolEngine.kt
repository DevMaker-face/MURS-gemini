package com.example.capabilities.tools

import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import com.example.capabilities.pc.PcWorkspace
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.Schema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.Undefined
import java.io.File
import java.text.Normalizer
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

@Serializable
enum class CustomToolKind {
    PIPELINE,
    JS_SCRIPT,
    WEB_EXTRACT,
}

@Serializable
data class CustomToolParam(
    val name: String,
    val type: String = "string",
    val description: String = "",
    val required: Boolean = false,
)

@Serializable
data class CustomToolStep(
    val tool: String,
    val argsJson: String = "{}",
)

@Serializable
data class CustomToolSpec(
    val name: String,
    val title: String = "",
    val description: String,
    val kind: CustomToolKind = CustomToolKind.PIPELINE,
    val params: List<CustomToolParam> = emptyList(),
    val pipelineSteps: List<CustomToolStep> = emptyList(),
    val scriptCode: String = "",
    val extractUrlTemplate: String = "",
    val autoCreated: Boolean = false,
    val sourcePattern: String = "",
    val usageCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastUsedAtMs: Long = 0L,
    val riskTier: String = RiskLevel.MODERATE.name,
) {
    fun resolvedRiskLevel(): RiskLevel = runCatching {
        RiskLevel.valueOf(riskTier.uppercase())
    }.getOrDefault(RiskLevel.MODERATE)
}

@Serializable
data class WorkflowPatternRecord(
    val intentKey: String,
    val sampleGoal: String,
    val toolsSequence: List<String>,
    val count: Int = 1,
    val lastSeenAtMs: Long = System.currentTimeMillis(),
    val toolCreatedName: String? = null,
)

data class RepetitionOpportunity(
    val intentKey: String,
    val suggestedName: String,
    val sampleGoal: String,
    val toolsSequence: List<String>,
    val count: Int,
)

private const val MAX_CUSTOM_TOOLS = 40
private const val MAX_PATTERNS = 60
private const val JS_TIMEOUT_MS = 10_000L
private const val MAX_OUTPUT_CHARS = 6_000

private val META_CUSTOM_TOOLS = setOf(
    "custom_tool_create",
    "custom_tool_list",
    "custom_tool_delete",
)

private val NON_WORKFLOW_TOOLS = setOf(
    "mur_reply",
    "system_info",
    "memory_read",
    "tasks_list",
    "pose_list",
    "model_catalog",
    "custom_tool_list",
    "identity_read",
    "browser_status",
)

private val STOPWORDS_ES = setOf(
    "para", "como", "esta", "este", "esto", "unos", "unas", "unos", "unos",
    "sobre", "favor", "puedes", "puedes", "quiero", "hacer", "hazme", "dame",
    "otra", "otro", "todos", "todas", "hola", "mira", "ahora", "luego",
    "siempre", "desde", "hasta", "entre", "pero", "porque", "cuando", "donde",
    "quien", "cual", "tengo", "tiene", "necesito", "ayuda", "porfa",
)

class CustomToolRegistry(
    storageDir: File,
) {
    private val file = File(storageDir, "custom_tools.json")
    private val lock = ReentrantReadWriteLock()
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
        encodeDefaults = true
    }

    @Volatile
    private var cache: MutableList<CustomToolSpec>? = null

    private fun ensureLoaded(): MutableList<CustomToolSpec> {
        cache?.let { return it }
        val loaded = if (file.isFile) {
            runCatching {
                json.decodeFromString<List<CustomToolSpec>>(file.readText())
            }.getOrDefault(emptyList()).toMutableList()
        } else {
            mutableListOf()
        }
        cache = loaded
        loaded.forEach { RiskGate.registerCustomToolRisk(it.name, it.resolvedRiskLevel()) }
        return loaded
    }

    private fun persistLocked(items: List<CustomToolSpec>) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(items))
            if (!tmp.renameTo(file)) {
                file.writeText(json.encodeToString(items))
                tmp.delete()
            }
        }
    }

    fun list(): List<CustomToolSpec> = lock.read {
        ensureLoaded().sortedByDescending { it.lastUsedAtMs.coerceAtLeast(it.createdAtMs) }
    }

    fun find(name: String): CustomToolSpec? = lock.read {
        val clean = name.trim().lowercase()
        ensureLoaded().firstOrNull { it.name == clean || it.name == normalizeToolName(clean) }
    }

    fun syncRiskGate() = lock.read {
        ensureLoaded().forEach { RiskGate.registerCustomToolRisk(it.name, it.resolvedRiskLevel()) }
    }

    fun createOrUpdate(rawSpec: CustomToolSpec): Result<CustomToolSpec> = lock.write {
        val normalizedName = normalizeToolName(rawSpec.name)
        if (normalizedName in META_CUSTOM_TOOLS || normalizedName.length < 8) {
            return Result.failure(IllegalArgumentException("Nombre de herramienta inválido: $normalizedName"))
        }
        if (rawSpec.description.isBlank()) {
            return Result.failure(IllegalArgumentException("Falta la descripción de la herramienta."))
        }
        when (rawSpec.kind) {
            CustomToolKind.PIPELINE -> {
                if (rawSpec.pipelineSteps.isEmpty()) {
                    return Result.failure(IllegalArgumentException("Una herramienta PIPELINE requiere al menos un paso."))
                }
                if (rawSpec.pipelineSteps.any { it.tool in META_CUSTOM_TOOLS || it.tool == normalizedName }) {
                    return Result.failure(IllegalArgumentException("No se permiten llamadas recursivas ni creación anidada dentro de una herramienta."))
                }
            }
            CustomToolKind.JS_SCRIPT -> {
                if (rawSpec.scriptCode.isBlank()) {
                    return Result.failure(IllegalArgumentException("Una herramienta JS_SCRIPT requiere script_code."))
                }
            }
            CustomToolKind.WEB_EXTRACT -> {
                val u = rawSpec.extractUrlTemplate.trim().lowercase()
                if (!u.startsWith("http://") && !u.startsWith("https://")) {
                    return Result.failure(IllegalArgumentException("WEB_EXTRACT requiere url_template con http:// o https://."))
                }
            }
        }

        val computedRisk = computeRiskLevel(rawSpec)
        val items = ensureLoaded()
        val existingIdx = items.indexOfFirst { it.name == normalizedName }
        if (existingIdx < 0 && items.size >= MAX_CUSTOM_TOOLS) {
            return Result.failure(IllegalArgumentException("Límite alcanzado ($MAX_CUSTOM_TOOLS herramientas personalizadas). Borra alguna en desuso."))
        }

        val sanitizedParams = rawSpec.params.mapNotNull { p ->
            val pName = p.name.trim().replace(Regex("[^a-zA-Z0-9_]"), "_")
            if (pName.isBlank()) null else p.copy(name = pName)
        }.distinctBy { it.name }

        val finalSpec = rawSpec.copy(
            name = normalizedName,
            title = rawSpec.title.ifBlank { normalizedName.removePrefix("custom_").replace('_', ' ') },
            params = sanitizedParams,
            riskTier = computedRisk.name,
            usageCount = if (existingIdx >= 0) items[existingIdx].usageCount else rawSpec.usageCount,
            createdAtMs = if (existingIdx >= 0) items[existingIdx].createdAtMs else System.currentTimeMillis(),
        )
        if (existingIdx >= 0) {
            items[existingIdx] = finalSpec
        } else {
            items.add(0, finalSpec)
        }
        persistLocked(items)
        RiskGate.registerCustomToolRisk(finalSpec.name, computedRisk)
        Result.success(finalSpec)
    }

    fun delete(name: String): Boolean = lock.write {
        val items = ensureLoaded()
        val clean = name.trim().lowercase()
        val removed = items.removeAll { it.name == clean || it.name == normalizeToolName(clean) }
        if (removed) {
            persistLocked(items)
            RiskGate.unregisterCustomToolRisk(clean)
            RiskGate.unregisterCustomToolRisk(normalizeToolName(clean))
        }
        removed
    }

    fun recordUsage(name: String) = lock.write {
        val items = ensureLoaded()
        val clean = name.trim().lowercase()
        val idx = items.indexOfFirst { it.name == clean }
        if (idx >= 0) {
            val cur = items[idx]
            items[idx] = cur.copy(
                usageCount = cur.usageCount + 1,
                lastUsedAtMs = System.currentTimeMillis(),
            )
            persistLocked(items)
        }
    }

    fun toFunctionDeclarations(): List<FunctionDeclaration> = list().map { spec ->
        val schemaMap = mutableMapOf<String, Schema>()
        val optional = mutableListOf<String>()
        spec.params.forEach { p ->
            val desc = p.description.ifBlank { p.name }
            schemaMap[p.name] = when (p.type.lowercase()) {
                "integer", "int" -> Schema.integer(description = desc)
                "number", "double", "float" -> Schema.double(description = desc)
                "boolean", "bool" -> Schema.boolean(description = desc)
                else -> Schema.string(description = desc)
            }
            if (!p.required) optional += p.name
        }
        val tag = if (spec.autoCreated) "[Auto-creada]" else "[Herramienta]"
        FunctionDeclaration(
            name = spec.name,
            description = "$tag ${spec.description}".take(480),
            parameters = schemaMap,
            optionalParameters = optional,
        )
    }

    fun toOpenAiToolsJson(): JSONArray {
        val array = JSONArray()
        for (spec in list()) {
            val props = JSONObject()
            val required = JSONArray()
            for (p in spec.params) {
                val jsonType = when (p.type.lowercase()) {
                    "integer", "int" -> "integer"
                    "number", "double", "float" -> "number"
                    "boolean", "bool" -> "boolean"
                    else -> "string"
                }
                props.put(
                    p.name,
                    JSONObject()
                        .put("type", jsonType)
                        .put("description", p.description.ifBlank { p.name }),
                )
                if (p.required) required.put(p.name)
            }
            val tag = if (spec.autoCreated) "[Auto-creada]" else "[Herramienta]"
            val fn = JSONObject()
                .put("name", spec.name)
                .put("description", "$tag ${spec.description}".take(480))
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "object")
                        .put("properties", props)
                        .put("required", required),
                )
            array.put(JSONObject().put("type", "function").put("function", fn))
        }
        return array
    }

    fun promptDigest(limit: Int = 8): String {
        val items = list().take(limit)
        if (items.isEmpty()) return ""
        return items.joinToString("\n") { spec ->
            val origin = if (spec.autoCreated) "autocreada" else "a pedido"
            "- ${spec.name} ($origin, ${spec.usageCount}x): ${spec.description.take(110)}"
        }
    }

    companion object {
        fun normalizeToolName(raw: String): String {
            val normalized = Normalizer.normalize(raw.trim(), Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifBlank { "accion" }
            val prefixed = if (normalized.startsWith("custom_")) normalized else "custom_$normalized"
            return prefixed.take(48).trimEnd('_')
        }

        fun computeRiskLevel(spec: CustomToolSpec): RiskLevel {
            if (spec.kind == CustomToolKind.JS_SCRIPT) return RiskLevel.SENSITIVE
            if (spec.autoCreated) return RiskLevel.SENSITIVE
            if (spec.kind == CustomToolKind.WEB_EXTRACT) return RiskLevel.SAFE

            var maxRisk = RiskLevel.SAFE
            for (step in spec.pipelineSteps) {
                val parsedArgs = runCatching {
                    Json.parseToJsonElement(step.argsJson).jsonObject
                }.getOrDefault(emptyMap())
                val stepRisk = RiskGate.assess(step.tool, parsedArgs)
                if (stepRisk.ordinal > maxRisk.ordinal) {
                    maxRisk = stepRisk
                }
            }
            return maxRisk
        }
    }
}

class TaskRepetitionTracker(
    storageDir: File,
) {
    private val file = File(storageDir, "repetition_patterns.json")
    private val lock = ReentrantReadWriteLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cache: MutableList<WorkflowPatternRecord>? = null

    private fun ensureLoaded(): MutableList<WorkflowPatternRecord> {
        cache?.let { return it }
        val loaded = if (file.isFile) {
            runCatching {
                json.decodeFromString<List<WorkflowPatternRecord>>(file.readText())
            }.getOrDefault(emptyList()).toMutableList()
        } else {
            mutableListOf()
        }
        cache = loaded
        return loaded
    }

    private fun persistLocked(items: List<WorkflowPatternRecord>) {
        runCatching {
            file.parentFile?.mkdirs()
            val trimmed = items.sortedByDescending { it.lastSeenAtMs }.take(MAX_PATTERNS)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(trimmed))
            if (!tmp.renameTo(file)) {
                file.writeText(json.encodeToString(trimmed))
                tmp.delete()
            }
        }
    }

    fun recordUserWorkflow(
        userText: String,
        toolsUsed: List<String>,
        existingCustomTools: List<CustomToolSpec>,
    ): RepetitionOpportunity? = lock.write {
        val meaningfulTools = toolsUsed
            .map { it.trim() }
            .filter { it.isNotBlank() && it !in NON_WORKFLOW_TOOLS && !it.startsWith("custom_") }
            .distinct()
        if (meaningfulTools.isEmpty()) return null

        val key = buildIntentKey(userText, meaningfulTools)
        val items = ensureLoaded()
        val idx = items.indexOfFirst { it.intentKey == key }
        val updated = if (idx >= 0) {
            val prev = items[idx]
            prev.copy(
                count = prev.count + 1,
                lastSeenAtMs = System.currentTimeMillis(),
                sampleGoal = userText.trim().take(160).ifBlank { prev.sampleGoal },
            ).also { items[idx] = it }
        } else {
            WorkflowPatternRecord(
                intentKey = key,
                sampleGoal = userText.trim().take(160),
                toolsSequence = meaningfulTools,
                count = 1,
                lastSeenAtMs = System.currentTimeMillis(),
            ).also { items.add(0, it) }
        }
        persistLocked(items)

        if (updated.count >= 3 && updated.toolCreatedName == null &&
            existingCustomTools.none { it.sourcePattern == key }
        ) {
            RepetitionOpportunity(
                intentKey = key,
                suggestedName = suggestNameFromIntent(userText, meaningfulTools),
                sampleGoal = updated.sampleGoal,
                toolsSequence = updated.toolsSequence,
                count = updated.count,
            )
        } else {
            null
        }
    }

    fun markToolCreated(intentKey: String, customToolName: String) = lock.write {
        if (intentKey.isBlank()) return@write
        val items = ensureLoaded()
        val idx = items.indexOfFirst { it.intentKey == intentKey }
        if (idx >= 0) {
            items[idx] = items[idx].copy(toolCreatedName = customToolName)
            persistLocked(items)
        }
    }

    fun pendingOpportunity(existingCustomTools: List<CustomToolSpec>): RepetitionOpportunity? = lock.read {
        ensureLoaded()
            .filter { rec ->
                rec.count >= 3 &&
                    rec.toolCreatedName == null &&
                    existingCustomTools.none { it.sourcePattern == rec.intentKey }
            }
            .maxByOrNull { it.count }
            ?.let { rec ->
                RepetitionOpportunity(
                    intentKey = rec.intentKey,
                    suggestedName = suggestNameFromIntent(rec.sampleGoal, rec.toolsSequence),
                    sampleGoal = rec.sampleGoal,
                    toolsSequence = rec.toolsSequence,
                    count = rec.count,
                )
            }
    }

    companion object {
        fun buildIntentKey(userText: String, meaningfulTools: List<String>): String {
            val tokens = Normalizer.normalize(userText.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length >= 4 && !it.all(Char::isDigit) && it !in STOPWORDS_ES }
                .distinct()
                .take(4)
                .sorted()
            val toolSig = meaningfulTools.joinToString(",")
            return "tools:[$toolSig]|kw:[${tokens.joinToString(",")}]"
        }

        fun suggestNameFromIntent(userText: String, toolsSequence: List<String>): String {
            val words = Normalizer.normalize(userText.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length >= 4 && !it.all(Char::isDigit) && it !in STOPWORDS_ES }
                .take(3)
            val base = if (words.isNotEmpty()) {
                words.joinToString("_")
            } else {
                toolsSequence.take(2).joinToString("_")
            }
            return CustomToolRegistry.normalizeToolName(base)
        }
    }
}

object CustomToolExecutor {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun execute(
        spec: CustomToolSpec,
        callArgs: Map<String, JsonElement>,
        workspace: PcWorkspace,
        stepRiskGuard: suspend (String, Map<String, JsonElement>) -> Boolean,
        stepExecutor: suspend (String, Map<String, JsonElement>) -> String,
        webFetch: suspend (String) -> String,
    ): String = when (spec.kind) {
        CustomToolKind.PIPELINE -> executePipeline(spec, callArgs, stepRiskGuard, stepExecutor)
        CustomToolKind.JS_SCRIPT -> executeJs(spec, callArgs, workspace)
        CustomToolKind.WEB_EXTRACT -> executeWebExtract(spec, callArgs, webFetch)
    }

    private suspend fun executePipeline(
        spec: CustomToolSpec,
        callArgs: Map<String, JsonElement>,
        stepRiskGuard: suspend (String, Map<String, JsonElement>) -> Boolean,
        stepExecutor: suspend (String, Map<String, JsonElement>) -> String,
    ): String {
        val reports = mutableListOf<String>()
        for ((idx, step) in spec.pipelineSteps.withIndex()) {
            val resolvedArgs = resolveStepArgs(step.argsJson, callArgs)
            val allowed = stepRiskGuard(step.tool, resolvedArgs)
            if (!allowed) {
                return "[error] La herramienta ${spec.name} fue detenida en el paso ${idx + 1} (${step.tool}) por Sentinel."
            }
            val result = stepExecutor(step.tool, resolvedArgs)
            reports += "Paso ${idx + 1} (${step.tool}): ${result.take(900)}"
            if (result.startsWith("[error]", ignoreCase = true)) {
                break
            }
        }
        return "Herramienta ${spec.name} ejecutada (${reports.size}/${spec.pipelineSteps.size} pasos):\n" +
            reports.joinToString("\n")
    }

    private suspend fun executeWebExtract(
        spec: CustomToolSpec,
        callArgs: Map<String, JsonElement>,
        webFetch: suspend (String) -> String,
    ): String {
        val targetUrl = substituteTemplate(spec.extractUrlTemplate, callArgs).trim()
        val lower = targetUrl.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return "[error] URL inválida tras sustituir parámetros: $targetUrl"
        }
        val body = webFetch(targetUrl)
        return "Resultado de ${spec.name} ($targetUrl):\n$body"
    }

    private suspend fun executeJs(
        spec: CustomToolSpec,
        callArgs: Map<String, JsonElement>,
        workspace: PcWorkspace,
    ): String = withContext(Dispatchers.IO) {
        val argsJsonString = JSONObject().apply {
            callArgs.forEach { (k, v) ->
                val p = v as? JsonPrimitive
                when {
                    p == null -> put(k, v.toString())
                    p.isString -> put(k, p.content)
                    p.booleanOrNull != null -> put(k, p.booleanOrNull!!)
                    else -> put(k, p.contentOrNull ?: v.toString())
                }
            }
        }.toString()

        val output = StringBuilder()
        val truncated = AtomicReference(false)
        val failure = AtomicReference<Throwable?>()
        val returnVal = AtomicReference<String?>()

        val worker = Thread {
            val cx = RhinoContext.enter()
            try {
                cx.setOptimizationLevel(-1)
                cx.setClassShutter(SafeCustomJsShutter)
                val scope = cx.initSafeStandardObjects()
                installMiniJsEnv(cx, scope, workspace, argsJsonString, output, truncated)
                val evalResult = cx.evaluateString(scope, spec.scriptCode, spec.name, 1, null)
                if (evalResult != null && !Undefined.isUndefined(evalResult)) {
                    returnVal.set(evalResult.toString())
                }
            } catch (err: Throwable) {
                failure.set(err)
            } finally {
                RhinoContext.exit()
            }
        }
        worker.start()
        worker.join(JS_TIMEOUT_MS)

        if (worker.isAlive) {
            worker.interrupt()
            return@withContext "[error] ${spec.name} excedió ${JS_TIMEOUT_MS / 1000}s y se detuvo."
        }
        val err = failure.get()
        if (err != null) {
            val partial = output.toString().trim()
            return@withContext "[error] Fallo en ${spec.name}: ${err.message ?: err}${if (partial.isNotBlank()) "\n$partial" else ""}"
        }
        val printed = output.toString().trim()
        val finalRet = returnVal.get()?.takeIf { it.isNotBlank() && it != "undefined" }.orEmpty()
        listOf(printed, finalRet).filter { it.isNotBlank() }.joinToString("\n")
            .ifBlank { "(${spec.name} completada sin salida)" }
            .take(MAX_OUTPUT_CHARS)
    }

    private fun installMiniJsEnv(
        cx: RhinoContext,
        scope: Scriptable,
        workspace: PcWorkspace,
        argsJsonString: String,
        output: StringBuilder,
        truncated: AtomicReference<Boolean>,
    ) {
        fun emit(msg: String) {
            if (output.length < MAX_OUTPUT_CHARS) output.append(msg).append('\n') else truncated.set(true)
        }
        val logFn = object : BaseFunction() {
            override fun call(cx: RhinoContext, scope: Scriptable, thisObj: Scriptable, args: Array<Any>): Any? {
                emit(args.joinToString(" ") { arg -> if (Undefined.isUndefined(arg)) "undefined" else arg.toString() })
                return null
            }
        }
        cx.evaluateString(scope, "var console = {}; var args = $argsJsonString;", "custom-init", 1, null)
        val console = scope.get("console", scope) as? Scriptable
        if (console != null) {
            listOf("log", "info", "warn", "error").forEach { console.put(it, console, logFn) }
            scope.put("console", scope, console)
        }
        scope.put("print", scope, logFn)
        scope.put("readFile", scope, object : BaseFunction() {
            override fun call(cx: RhinoContext, scope: Scriptable, thisObj: Scriptable, args: Array<Any>): Any {
                val path = args.getOrNull(0)?.toString().orEmpty()
                return workspace.readText(path).fold(
                    onSuccess = { (txt, _) -> txt },
                    onFailure = { "[error] ${it.message}" },
                )
            }
        })
        scope.put("writeFile", scope, object : BaseFunction() {
            override fun call(cx: RhinoContext, scope: Scriptable, thisObj: Scriptable, args: Array<Any>): Any {
                val path = args.getOrNull(0)?.toString().orEmpty()
                val body = args.getOrNull(1)?.toString().orEmpty()
                return workspace.writeText(path, body).fold(
                    onSuccess = { "ok" },
                    onFailure = { "[error] ${it.message}" },
                )
            }
        })
    }

    private object SafeCustomJsShutter : ClassShutter {
        private val ALLOWED = setOf(
            "java.lang.Math",
            "java.lang.String",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Double",
            "java.lang.Float",
            "java.lang.Boolean",
            "java.lang.Number",
            "java.util.Date",
        )
        override fun visibleToScripts(fullClassName: String): Boolean = fullClassName in ALLOWED
    }

    fun resolveStepArgs(
        argsJsonTemplate: String,
        callArgs: Map<String, JsonElement>,
    ): Map<String, JsonElement> {
        val baseObj = runCatching {
            json.parseToJsonElement(argsJsonTemplate).jsonObject
        }.getOrDefault(JsonObject(emptyMap()))
        return baseObj.mapValues { (_, value) -> substituteElement(value, callArgs) }
    }

    private fun substituteElement(
        element: JsonElement,
        callArgs: Map<String, JsonElement>,
    ): JsonElement = when (element) {
        is JsonPrimitive -> {
            if (!element.isString) {
                element
            } else {
                val raw = element.content
                val exactMatch = Regex("^\\{\\{?([a-zA-Z0-9_]+)\\}?\\}$").matchEntire(raw.trim())
                if (exactMatch != null) {
                    callArgs[exactMatch.groupValues[1]] ?: JsonPrimitive("")
                } else {
                    JsonPrimitive(substituteTemplate(raw, callArgs))
                }
            }
        }
        is JsonObject -> JsonObject(element.mapValues { (_, v) -> substituteElement(v, callArgs) })
        is JsonArray -> JsonArray(element.map { substituteElement(it, callArgs) })
    }

    private fun substituteTemplate(template: String, callArgs: Map<String, JsonElement>): String {
        return Regex("\\{\\{?([a-zA-Z0-9_]+)\\}?\\}").replace(template) { m ->
            val key = m.groupValues[1]
            val arg = callArgs[key]
            when (arg) {
                is JsonPrimitive -> arg.contentOrNull ?: ""
                null -> ""
                else -> arg.toString()
            }
        }
    }
}
