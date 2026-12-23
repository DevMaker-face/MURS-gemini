package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.capabilities.documents.AnalyzedDocumentRecord
import com.example.capabilities.documents.DocumentAccessPolicy
import com.example.capabilities.documents.DocumentAccessRule
import com.example.capabilities.memory.MemoryDocKind
import com.example.capabilities.memory.MurMemoryDocs
import com.example.domain.AvatarPersona
import com.example.domain.BrainMode
import com.example.domain.CameraView
import com.example.domain.Emotion
import com.example.domain.GeminiApiConfig
import com.example.domain.LearnedPose
import com.example.domain.LearnedUserTrait
import com.example.domain.LearningCategory
import com.example.domain.MoodState
import com.example.domain.MurSkill
import com.example.domain.MurTask
import com.example.domain.MurTaskNote
import com.example.domain.NotificationBridgeSettings
import com.example.domain.NotificationRulePolicy
import com.example.domain.NotificationSenderRule
import com.example.domain.OpenAiApiConfig
import com.example.domain.UserLearningEngine
import com.example.domain.VoiceOption
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.Normalizer
import java.time.Instant

@Serializable
private data class TasksWrapper(val tasks: List<MurTask> = emptyList())

@Serializable
private data class LearnedTraitsWrapper(val traits: List<LearnedUserTrait> = emptyList())

@Serializable
private data class NotificationRulesWrapper(val rules: List<NotificationSenderRule> = emptyList())

@Serializable
private data class DocumentRulesWrapper(val rules: List<DocumentAccessRule> = emptyList())

@Serializable
private data class AnalyzedDocumentsWrapper(val records: List<AnalyzedDocumentRecord> = emptyList())

@Serializable
data class MurProgram(
    val id: String,
    val name: String,
    val description: String,
    val steps: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
private data class ProgramsWrapper(val programs: List<MurProgram> = emptyList())

data class MurUserPrefs(
    val voice: VoiceOption = VoiceOption.GEMINI_AOEDE,
    val avatar: AvatarPersona = AvatarPersona.AVATURN,
    val cameraView: CameraView = CameraView.UPPER,
    val cameraZoom: Float = 1.0f,
    val brainMode: BrainMode = BrainMode.GEMINI,
    val geminiConfig: GeminiApiConfig = GeminiApiConfig(),
    val openAiConfig: OpenAiApiConfig = OpenAiApiConfig(),
    val notificationSettings: NotificationBridgeSettings = NotificationBridgeSettings(),
)

class MurLocalStore(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val keyVoice = stringPreferencesKey("voice")
    private val keyAvatar = stringPreferencesKey("avatar")
    private val keyView = stringPreferencesKey("camera_view")
    private val keyCameraZoom = floatPreferencesKey("camera_zoom")
    private val keyBrain = stringPreferencesKey("brain_mode")
    private val keyMood = stringPreferencesKey("mood_state")
    private val keyGeminiApiKey = stringPreferencesKey("gemini_api_key")
    private val keyGeminiExtraApiKeys = stringPreferencesKey("gemini_extra_api_keys")
    private val keyGeminiModel = stringPreferencesKey("gemini_selected_model")
    private val keyGeminiModels = stringPreferencesKey("gemini_available_models")
    private val keyOpenAiBaseUrl = stringPreferencesKey("openai_base_url")
    private val keyOpenAiApiKey = stringPreferencesKey("openai_api_key")
    private val keyOpenAiExtraApiKeys = stringPreferencesKey("openai_extra_api_keys")
    private val keyOpenAiModel = stringPreferencesKey("openai_selected_model")
    private val keyOpenAiModels = stringPreferencesKey("openai_available_models")
    private val keyNotifSettings = stringPreferencesKey("notif_bridge_settings")

    private val dataDir: File by lazy { File(context.filesDir, "data").apply { mkdirs() } }
    private val skillsDir: File by lazy { File(context.filesDir, "skills").apply { mkdirs() } }
    private val tasksFile: File by lazy { File(dataDir, "tasks.json") }
    private val memoryFile: File by lazy { File(dataDir, "memory.md") }
    private val posesFile: File by lazy { File(dataDir, "body-movimientos.json") }
    private val traitsFile: File by lazy { File(dataDir, "learned-user-traits.json") }
    private val notificationRulesFile: File by lazy { File(dataDir, "notification-rules.json") }
    private val documentRulesFile: File by lazy { File(dataDir, "document-access-rules.json") }
    private val analyzedDocumentsFile: File by lazy { File(dataDir, "analyzed-documents.json") }

    val userPrefsFlow: Flow<MurUserPrefs> = context.murDataStore.data.map { prefs ->
        val rawModels = prefs[keyOpenAiModels].orEmpty()
        val parsedModels = if (rawModels.isNotBlank()) {
            runCatching { json.decodeFromString<List<String>>(rawModels) }.getOrDefault(emptyList())
        } else emptyList()

        val rawNotif = prefs[keyNotifSettings].orEmpty()
        val parsedNotif = if (rawNotif.isNotBlank()) {
            runCatching { json.decodeFromString<NotificationBridgeSettings>(rawNotif) }
                .getOrDefault(NotificationBridgeSettings())
        } else NotificationBridgeSettings()

        val rawGeminiModels = prefs[keyGeminiModels].orEmpty()
        val parsedGeminiModels = if (rawGeminiModels.isNotBlank()) {
            runCatching { json.decodeFromString<List<String>>(rawGeminiModels) }.getOrDefault(emptyList())
        } else emptyList()

        val rawGeminiExtraKeys = prefs[keyGeminiExtraApiKeys].orEmpty()
        val parsedGeminiExtraKeys = if (rawGeminiExtraKeys.isNotBlank()) {
            runCatching { json.decodeFromString<List<String>>(rawGeminiExtraKeys) }.getOrDefault(emptyList())
        } else emptyList()

        val rawOpenAiExtraKeys = prefs[keyOpenAiExtraApiKeys].orEmpty()
        val parsedOpenAiExtraKeys = if (rawOpenAiExtraKeys.isNotBlank()) {
            runCatching { json.decodeFromString<List<String>>(rawOpenAiExtraKeys) }.getOrDefault(emptyList())
        } else emptyList()

        val rawAvatar = AvatarPersona.entries.firstOrNull { it.id == prefs[keyAvatar] } ?: AvatarPersona.AVATURN
        MurUserPrefs(
            voice = VoiceOption.entries.firstOrNull { it.id == prefs[keyVoice] } ?: VoiceOption.GEMINI_AOEDE,
            avatar = com.example.avatar3d.resolveBundledAvatarPersona(context, rawAvatar),
            cameraView = CameraView.entries.firstOrNull { it.id == prefs[keyView] } ?: CameraView.UPPER,
            cameraZoom = (prefs[keyCameraZoom] ?: 1.0f).coerceIn(0.55f, 1.75f),
            brainMode = BrainMode.entries.firstOrNull { it.id == prefs[keyBrain] } ?: BrainMode.GEMINI,
            geminiConfig = GeminiApiConfig(
                apiKey = prefs[keyGeminiApiKey].orEmpty(),
                selectedModel = prefs[keyGeminiModel]?.takeIf { it.isNotBlank() } ?: GeminiApiConfig.DEFAULT_GEMINI_MODEL,
                availableModels = parsedGeminiModels,
                extraApiKeys = parsedGeminiExtraKeys,
            ),
            openAiConfig = OpenAiApiConfig(
                baseUrl = prefs[keyOpenAiBaseUrl]?.takeIf { it.isNotBlank() } ?: OpenAiApiConfig.DEFAULT_NVIDIA_BASE_URL,
                apiKey = prefs[keyOpenAiApiKey].orEmpty(),
                selectedModel = prefs[keyOpenAiModel].orEmpty(),
                availableModels = parsedModels,
                extraApiKeys = parsedOpenAiExtraKeys,
            ),
            notificationSettings = parsedNotif,
        )
    }

    suspend fun saveVoice(voice: VoiceOption) {
        context.murDataStore.edit { it[keyVoice] = voice.id }
    }

    suspend fun saveAvatar(avatar: AvatarPersona) {
        context.murDataStore.edit { it[keyAvatar] = avatar.id }
    }

    suspend fun saveCameraView(view: CameraView) {
        context.murDataStore.edit { it[keyView] = view.id }
    }

    suspend fun saveCameraZoom(zoom: Float) {
        context.murDataStore.edit { it[keyCameraZoom] = zoom.coerceIn(0.55f, 1.75f) }
    }

    suspend fun saveBrainMode(mode: BrainMode) {
        context.murDataStore.edit { it[keyBrain] = mode.id }
    }

    suspend fun saveGeminiApiKey(apiKey: String) {
        context.murDataStore.edit { prefs ->
            prefs[keyGeminiApiKey] = apiKey.trim()
        }
    }

    suspend fun saveGeminiExtraApiKeys(keys: List<String>) {
        val clean = com.example.capabilities.models.ApiKeyPoolManager.normalizeKeyList(keys)
        context.murDataStore.edit { prefs ->
            prefs[keyGeminiExtraApiKeys] = json.encodeToString(clean)
        }
    }

    suspend fun saveGeminiModels(models: List<String>, selectedModel: String) {
        context.murDataStore.edit { prefs ->
            prefs[keyGeminiModels] = json.encodeToString(models)
            prefs[keyGeminiModel] = selectedModel.trim().ifBlank { GeminiApiConfig.DEFAULT_GEMINI_MODEL }
        }
    }

    suspend fun saveGeminiSelectedModel(modelId: String) {
        context.murDataStore.edit {
            it[keyGeminiModel] = modelId.trim().ifBlank { GeminiApiConfig.DEFAULT_GEMINI_MODEL }
        }
    }

    suspend fun saveOpenAiEndpoint(baseUrl: String, apiKey: String) {
        context.murDataStore.edit { prefs ->
            prefs[keyOpenAiBaseUrl] = baseUrl.trim().ifBlank { OpenAiApiConfig.DEFAULT_NVIDIA_BASE_URL }
            prefs[keyOpenAiApiKey] = apiKey.trim()
        }
    }

    suspend fun saveOpenAiExtraApiKeys(keys: List<String>) {
        val clean = com.example.capabilities.models.ApiKeyPoolManager.normalizeKeyList(keys)
        context.murDataStore.edit { prefs ->
            prefs[keyOpenAiExtraApiKeys] = json.encodeToString(clean)
        }
    }

    suspend fun saveOpenAiModels(models: List<String>, selectedModel: String) {
        context.murDataStore.edit { prefs ->
            prefs[keyOpenAiModels] = json.encodeToString(models)
            prefs[keyOpenAiModel] = selectedModel
        }
    }

    suspend fun saveOpenAiSelectedModel(modelId: String) {
        context.murDataStore.edit { it[keyOpenAiModel] = modelId.trim() }
    }

    suspend fun saveNotificationSettings(settings: NotificationBridgeSettings) {
        context.murDataStore.edit { it[keyNotifSettings] = json.encodeToString(settings) }
    }

    suspend fun readMoodState(): MoodState {
        val raw = context.murDataStore.data.first()[keyMood] ?: return MoodState()
        return runCatching { json.decodeFromString<MoodState>(raw) }.getOrDefault(MoodState())
    }

    suspend fun saveMoodState(state: MoodState) {
        context.murDataStore.edit { it[keyMood] = json.encodeToString(state) }
    }

    // --- Tasks ---
    fun readTasks(): List<MurTask> {
        if (!tasksFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<TasksWrapper>(tasksFile.readText()).tasks
        }.getOrDefault(emptyList())
    }

    private fun writeTasks(tasks: List<MurTask>) {
        tasksFile.writeText(json.encodeToString(TasksWrapper(tasks)))
    }

    @Synchronized
    fun replaceTasks(tasks: List<MurTask>) {
        writeTasks(tasks)
    }

    fun createTask(
        title: String,
        description: String = "",
        acceptance: String = "",
        auto: Boolean = false,
        planJson: String = "",
    ): MurTask {
        val list = readTasks().toMutableList()
        val task = MurTask(
            id = "t_${java.lang.Long.toString(System.currentTimeMillis(), 36)}",
            title = title.trim(),
            description = description.trim(),
            acceptance = acceptance.trim(),
            status = "todo",
            auto = auto,
            createdAt = Instant.now().toString(),
            planJson = planJson,
        )
        list += task
        writeTasks(list)
        return task
    }

    fun updateTask(
        id: String,
        status: String? = null,
        note: String? = null,
        auto: Boolean? = null,
        planJson: String? = null,
        blockerReason: String? = null,
        verified: Boolean? = null,
        result: String? = null,
    ): MurTask? {
        val list = readTasks().toMutableList()
        val cleanQuery = id.trim()
        val idx = list.indexOfFirst { it.id.equals(cleanQuery, ignoreCase = true) }
            .takeIf { it >= 0 }
            ?: list.indexOfFirst { it.title.equals(cleanQuery, ignoreCase = true) }
                .takeIf { it >= 0 }
            ?: list.indexOfFirst {
                cleanQuery.length >= 3 && (it.id.contains(cleanQuery, ignoreCase = true) || it.title.contains(cleanQuery, ignoreCase = true))
            }
        if (idx < 0) return null
        val old = list[idx]
        val updatedNotes = if (!note.isNullOrBlank()) {
            old.notes + MurTaskNote(at = Instant.now().toString(), note = note.trim().take(500))
        } else old.notes
        val normalizedStatus = status?.trim()?.lowercase()?.let { raw ->
            when (raw) {
                "pendiente", "abierta", "por hacer", "todo" -> "todo"
                "en progreso", "en_progreso", "haciendo", "doing", "in_progress" -> "doing"
                "bloqueada", "blocked", "pausa", "en pausa" -> "blocked"
                "hecha", "completada", "terminada", "listo", "lista", "done", "completed" -> "done"
                else -> raw.takeIf { it.isNotBlank() }
            }
        }
        val updated = old.copy(
            status = normalizedStatus ?: old.status,
            auto = auto ?: old.auto,
            notes = updatedNotes,
            planJson = planJson ?: old.planJson,
            blockerReason = blockerReason ?: old.blockerReason,
            verified = verified ?: old.verified,
            result = result ?: old.result,
        )
        list[idx] = updated
        writeTasks(list)
        return updated
    }

    fun taskDigest(limit: Int = 8): String {
        val pending = readTasks().filter { it.status != "done" }.takeLast(limit)
        if (pending.isEmpty()) return ""
        return pending.joinToString("\n") { t ->
            val extra = if (t.blockerReason.isNotBlank()) " (bloqueo: ${t.blockerReason.take(60)})" else ""
            "${t.id} [${t.status}] ${t.title}$extra"
        }
    }

    // --- Memory (documentos Markdown vivos, Fase 3.4) ---

    /**
     * Documentos vivos `SOUL.md` / `USER.md` / `MEMORY.md`: texto legible y
     * editable que define el carácter de MUR, lo que sabe de la persona y los
     * hechos que recuerda. Reemplaza al archivo por líneas anterior, del que
     * [readMemoryLines] todavía se sirve como respaldo.
     */
    val memoryDocs = MurMemoryDocs(File(context.filesDir, "memory").apply { mkdirs() })

    fun appendMemory(note: String, topic: String = "") {
        val clean = note.trim()
        if (clean.isEmpty()) return
        val tag = topic.trim().takeIf { it.isNotEmpty() }?.let { " [$it]" } ?: ""
        // Unión determinista: el mismo hecho no se duplica.
        memoryDocs.appendBullet(MemoryDocKind.MEMORY, "$clean$tag")
    }

    fun readMemoryLines(limit: Int = 20): List<String> {
        val fromDocs = memoryDocs.digest(MemoryDocKind.MEMORY, maxLines = limit)
            .lineSequence()
            .filter { it.isNotBlank() }
            .toList()
        if (fromDocs.isNotEmpty()) return fromDocs
        // Respaldo: memoria anterior por líneas (datos existentes antes de la migración).
        if (!memoryFile.exists()) return emptyList()
        return memoryFile.readLines().filter { it.isNotBlank() }.takeLast(limit.coerceIn(1, 150))
    }

    fun memoryDigest(limit: Int = 12): String = readMemoryLines(limit).joinToString("\n")

    // --- Adaptive User Learning ---
    @Synchronized
    fun readLearnedTraits(): List<LearnedUserTrait> {
        if (!traitsFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<LearnedTraitsWrapper>(traitsFile.readText()).traits
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun writeLearnedTraits(traits: List<LearnedUserTrait>) {
        traitsFile.writeText(json.encodeToString(LearnedTraitsWrapper(traits)))
    }

    @Synchronized
    fun upsertLearnedTrait(
        category: LearningCategory,
        subject: String,
        detail: String,
        confidence: Float = 0.78f,
    ): LearnedUserTrait {
        val cleanSubject = subject.trim().take(80).ifBlank { "General" }
        val cleanDetail = detail.trim().take(320)
        val now = System.currentTimeMillis()
        val list = readLearnedTraits().toMutableList()
        val normSubj = slugify(cleanSubject)
        val existingIdx = list.indexOfFirst {
            it.category == category && slugify(it.subject) == normSubj
        }
        val saved = if (existingIdx >= 0) {
            val prev = list[existingIdx]
            val merged = prev.copy(
                subject = cleanSubject,
                detail = cleanDetail.ifBlank { prev.detail },
                confidence = maxOf(prev.confidence, confidence).coerceIn(0.2f, 1.0f),
                uses = prev.uses + 1,
                updatedAtMs = now,
            )
            list[existingIdx] = merged
            merged
        } else {
            val created = LearnedUserTrait(
                id = "tr_${java.lang.Long.toString(now, 36)}_${list.size}",
                category = category,
                subject = cleanSubject,
                detail = cleanDetail,
                confidence = confidence.coerceIn(0.2f, 1.0f),
                uses = 1,
                createdAtMs = now,
                updatedAtMs = now,
            )
            list += created
            created
        }
        writeLearnedTraits(list.takeLast(80))
        return saved
    }

    @Synchronized
    fun deleteLearnedTrait(traitId: String) {
        val filtered = readLearnedTraits().filterNot { it.id == traitId }
        writeLearnedTraits(filtered)
    }

    @Synchronized
    fun replaceLearnedTraits(traits: List<LearnedUserTrait>) {
        writeLearnedTraits(traits)
    }

    fun recordNotificationHabit(senderOrApp: String, appName: String, actionTaken: String) {
        val cleanTarget = senderOrApp.trim().ifBlank { appName.trim() }
        if (cleanTarget.isBlank()) return
        val detail = when (actionTaken) {
            "reply" -> "El usuario suele responder activamente a $cleanTarget en $appName (contacto prioritario)."
            "read" -> "El usuario pide leer en voz alta avisos de $cleanTarget ($appName)."
            "dismiss" -> "El usuario suele descartar notificaciones de $cleanTarget ($appName); mantener prioridad baja."
            "open_background" -> "Al recibir enlaces de $cleanTarget ($appName), prefiere abrirlos en segundo plano."
            else -> return
        }
        val cat = if (senderOrApp.isNotBlank() && senderOrApp != appName) LearningCategory.RELATIONSHIP else LearningCategory.HABIT
        upsertLearnedTrait(
            category = cat,
            subject = cleanTarget,
            detail = detail,
            confidence = 0.70f,
        )
    }

    fun contextualLearningDigest(
        contextText: String,
        activeSendersOrApps: List<String> = emptyList(),
        limit: Int = 10,
    ): String = UserLearningEngine.formatContextualDigest(
        traits = readLearnedTraits(),
        contextText = contextText,
        activeSendersOrApps = activeSendersOrApps,
        limit = limit,
    )

    // --- Learned Notification Decision Rules ---
    @Synchronized
    fun readNotificationRules(): List<NotificationSenderRule> {
        if (!notificationRulesFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<NotificationRulesWrapper>(notificationRulesFile.readText()).rules
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun writeNotificationRules(rules: List<NotificationSenderRule>) {
        notificationRulesFile.writeText(json.encodeToString(NotificationRulesWrapper(rules)))
    }

    fun ruleForNotification(
        sender: String,
        conversationTitle: String,
        appName: String,
        packageName: String,
    ): NotificationSenderRule? {
        val matches = readNotificationRules().filter { rule ->
            UserLearningEngine.matchesRuleTarget(
                ruleTarget = rule.target,
                sender = sender,
                conversationTitle = conversationTitle,
                appName = appName,
                packageName = packageName,
            )
        }
        return matches.firstOrNull { it.policy == NotificationRulePolicy.IGNORE }
            ?: matches.maxByOrNull { it.target.length }
    }

    @Synchronized
    fun upsertNotificationRule(
        target: String,
        policy: NotificationRulePolicy,
        acceptedDelta: Int = 0,
        declinedDelta: Int = 0,
    ): NotificationSenderRule {
        val cleanTarget = target.trim().take(80).ifBlank { "General" }
        val now = System.currentTimeMillis()
        val list = readNotificationRules().toMutableList()
        val normTarget = slugify(cleanTarget)
        val idx = list.indexOfFirst { slugify(it.target) == normTarget }
        val saved = if (idx >= 0) {
            val prev = list[idx]
            val merged = prev.copy(
                target = cleanTarget,
                policy = policy,
                acceptedCount = (prev.acceptedCount + acceptedDelta).coerceAtLeast(0),
                declinedCount = (prev.declinedCount + declinedDelta).coerceAtLeast(0),
                updatedAtMs = now,
            )
            list[idx] = merged
            merged
        } else {
            val created = NotificationSenderRule(
                id = "nr_${java.lang.Long.toString(now, 36)}_${list.size}",
                target = cleanTarget,
                policy = policy,
                acceptedCount = acceptedDelta.coerceAtLeast(0),
                declinedCount = declinedDelta.coerceAtLeast(0),
                updatedAtMs = now,
            )
            list += created
            created
        }
        writeNotificationRules(list.takeLast(100))
        syncTraitForNotificationRule(saved)
        return saved
    }

    @Synchronized
    fun deleteNotificationRule(ruleId: String) {
        val existing = readNotificationRules().firstOrNull { it.id == ruleId }
        val filtered = readNotificationRules().filterNot { it.id == ruleId }
        writeNotificationRules(filtered)
        if (existing != null) {
            val norm = slugify(existing.target)
            val remainingTraits = readLearnedTraits().filterNot {
                it.category == LearningCategory.CONTEXT_RULE && slugify(it.subject) == norm
            }
            writeLearnedTraits(remainingTraits)
        }
    }

    @Synchronized
    fun recordNotificationDecision(
        sender: String,
        appName: String,
        accepted: Boolean,
        always: Boolean = false,
    ): NotificationSenderRule {
        val cleanTarget = sender.trim().ifBlank { appName.trim() }.ifBlank { "Notificación" }
        val normTarget = slugify(cleanTarget)
        val existing = readNotificationRules().firstOrNull { slugify(it.target) == normTarget }
        val nextAccepted = (existing?.acceptedCount ?: 0) + if (accepted) 1 else 0
        val nextDeclined = (existing?.declinedCount ?: 0) + if (!accepted) 1 else 0

        val nextPolicy = when {
            existing?.policy == NotificationRulePolicy.IGNORE -> NotificationRulePolicy.IGNORE
            accepted && (always || (nextAccepted >= 3 && nextDeclined == 0)) -> NotificationRulePolicy.ALWAYS_READ
            else -> NotificationRulePolicy.ASK_FIRST
        }

        return upsertNotificationRule(
            target = cleanTarget,
            policy = nextPolicy,
            acceptedDelta = if (accepted) 1 else 0,
            declinedDelta = if (!accepted) 1 else 0,
        )
    }

    @Synchronized
    fun ignoreNotificationTarget(target: String, reason: String = ""): NotificationSenderRule {
        val cleanTarget = target.trim().take(80).ifBlank { "General" }
        val rule = upsertNotificationRule(
            target = cleanTarget,
            policy = NotificationRulePolicy.IGNORE,
            declinedDelta = 1,
        )
        val detail = if (reason.isNotBlank()) {
            "Ignorar avisos de $cleanTarget ($reason): no avisar, leer ni abrir sus mensajes."
        } else {
            "El usuario pidió no recibir avisos sobre mensajes de $cleanTarget; no anunciar, leer ni abrir."
        }
        upsertLearnedTrait(
            category = LearningCategory.CONTEXT_RULE,
            subject = cleanTarget,
            detail = detail,
            confidence = 0.98f,
        )
        return rule
    }

    @Synchronized
    fun unignoreNotificationTarget(target: String): Boolean {
        val normTarget = slugify(target)
        if (normTarget.isBlank()) return false
        val current = readNotificationRules()
        val matched = current.filter {
            slugify(it.target) == normTarget ||
                (normTarget.length >= 3 && slugify(it.target).contains(normTarget))
        }
        if (matched.isEmpty()) return false
        val updated = current.filterNot { it in matched }
        writeNotificationRules(updated)
        val traits = readLearnedTraits().filterNot {
            it.category == LearningCategory.CONTEXT_RULE && matched.any { r -> slugify(r.target) == slugify(it.subject) }
        }
        writeLearnedTraits(traits)
        return true
    }

    private fun syncTraitForNotificationRule(rule: NotificationSenderRule) {
        val detail = when (rule.policy) {
            NotificationRulePolicy.IGNORE ->
                "El usuario pidió no recibir avisos sobre mensajes de ${rule.target}; no anunciar, leer ni abrir."
            NotificationRulePolicy.ALWAYS_READ ->
                "El usuario suele aceptar leer mensajes de ${rule.target} (${rule.acceptedCount}x); leer directamente al llegar."
            NotificationRulePolicy.ASK_FIRST ->
                "Con mensajes de ${rule.target}: preguntar si quiere leerlos (${rule.acceptedCount} aceptados, ${rule.declinedCount} rechazados)."
        }
        upsertLearnedTrait(
            category = LearningCategory.CONTEXT_RULE,
            subject = rule.target,
            detail = detail,
            confidence = when (rule.policy) {
                NotificationRulePolicy.IGNORE -> 0.98f
                NotificationRulePolicy.ALWAYS_READ -> 0.90f
                NotificationRulePolicy.ASK_FIRST -> 0.76f
            },
        )
    }

    fun notificationRulesDigest(): String {
        val rules = readNotificationRules()
        if (rules.isEmpty()) return ""
        return rules.joinToString("\n") { r ->
            "- ${r.target}: ${r.policy.labelEs} (leídos: ${r.acceptedCount}, rechazados: ${r.declinedCount})"
        }
    }

    // --- Shared Document & Email Attachment Access Rules ---
    @Synchronized
    fun readDocumentRules(): List<DocumentAccessRule> {
        if (!documentRulesFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<DocumentRulesWrapper>(documentRulesFile.readText()).rules
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun writeDocumentRules(rules: List<DocumentAccessRule>) {
        documentRulesFile.writeText(json.encodeToString(DocumentRulesWrapper(rules)))
    }

    @Synchronized
    fun upsertDocumentRule(
        target: String,
        policy: DocumentAccessPolicy,
        acceptedDelta: Int = 0,
        declinedDelta: Int = 0,
        syncNotificationRule: Boolean = true,
    ): DocumentAccessRule {
        val cleanTarget = target.trim().take(80).ifBlank { "General" }
        val now = System.currentTimeMillis()
        val list = readDocumentRules().toMutableList()
        val normTarget = slugify(cleanTarget)
        val idx = list.indexOfFirst { slugify(it.target) == normTarget }
        val saved = if (idx >= 0) {
            val prev = list[idx]
            val merged = prev.copy(
                target = cleanTarget,
                policy = policy,
                acceptedCount = (prev.acceptedCount + acceptedDelta).coerceAtLeast(0),
                declinedCount = (prev.declinedCount + declinedDelta).coerceAtLeast(0),
                updatedAtMs = now,
            )
            list[idx] = merged
            merged
        } else {
            val created = DocumentAccessRule(
                id = "dr_${java.lang.Long.toString(now, 36)}_${list.size}",
                target = cleanTarget,
                policy = policy,
                acceptedCount = acceptedDelta.coerceAtLeast(0),
                declinedCount = declinedDelta.coerceAtLeast(0),
                updatedAtMs = now,
            )
            list += created
            created
        }
        writeDocumentRules(list.takeLast(120))
        if (syncNotificationRule) {
            val notifPolicy = when (policy) {
                DocumentAccessPolicy.ALLOW_ALWAYS -> NotificationRulePolicy.ALWAYS_READ
                DocumentAccessPolicy.DENY_ALWAYS -> NotificationRulePolicy.IGNORE
                DocumentAccessPolicy.ASK_FIRST -> NotificationRulePolicy.ASK_FIRST
            }
            upsertNotificationRule(
                target = cleanTarget,
                policy = notifPolicy,
                acceptedDelta = acceptedDelta,
                declinedDelta = declinedDelta,
            )
        }
        val detail = when (policy) {
            DocumentAccessPolicy.ALLOW_ALWAYS ->
                "Autorizado para leer correos, adjuntos y documentos de $cleanTarget (${saved.acceptedCount}x)."
            DocumentAccessPolicy.DENY_ALWAYS ->
                "PROHIBIDO abrir o leer correos, adjuntos y documentos de $cleanTarget (${saved.declinedCount}x)."
            DocumentAccessPolicy.ASK_FIRST ->
                "Preguntar siempre antes de abrir documentos de $cleanTarget (${saved.acceptedCount} aceptados, ${saved.declinedCount} denegados)."
        }
        upsertLearnedTrait(
            category = LearningCategory.CONTEXT_RULE,
            subject = "Docs · $cleanTarget",
            detail = detail,
            confidence = when (policy) {
                DocumentAccessPolicy.DENY_ALWAYS -> 0.99f
                DocumentAccessPolicy.ALLOW_ALWAYS -> 0.94f
                DocumentAccessPolicy.ASK_FIRST -> 0.78f
            },
        )
        return saved
    }

    @Synchronized
    fun deleteDocumentRule(ruleId: String) {
        val existing = readDocumentRules().firstOrNull { it.id == ruleId }
        val filtered = readDocumentRules().filterNot { it.id == ruleId }
        writeDocumentRules(filtered)
        if (existing != null) {
            val normSubject = slugify("Docs · ${existing.target}")
            val remainingTraits = readLearnedTraits().filterNot {
                it.category == LearningCategory.CONTEXT_RULE && slugify(it.subject) == normSubject
            }
            writeLearnedTraits(remainingTraits)
        }
    }

    @Synchronized
    fun removeDocumentRuleByTarget(target: String): Boolean {
        val normTarget = slugify(target)
        if (normTarget.isBlank()) return false
        val current = readDocumentRules()
        val matched = current.filter {
            slugify(it.target) == normTarget ||
                (normTarget.length >= 3 && slugify(it.target).contains(normTarget))
        }
        if (matched.isEmpty()) return false
        writeDocumentRules(current.filterNot { it in matched })
        matched.forEach { rule ->
            unignoreNotificationTarget(rule.target)
            val normSubject = slugify("Docs · ${rule.target}")
            val remainingTraits = readLearnedTraits().filterNot {
                it.category == LearningCategory.CONTEXT_RULE && slugify(it.subject) == normSubject
            }
            writeLearnedTraits(remainingTraits)
        }
        return true
    }

    @Synchronized
    fun recordDocumentDecision(
        target: String,
        accepted: Boolean,
        rememberAlways: Boolean,
    ): DocumentAccessRule {
        val cleanTarget = target.trim().take(80).ifBlank { "General" }
        val normTarget = slugify(cleanTarget)
        val existing = readDocumentRules().firstOrNull { slugify(it.target) == normTarget }
        val nextPolicy = when {
            rememberAlways && accepted -> DocumentAccessPolicy.ALLOW_ALWAYS
            rememberAlways && !accepted -> DocumentAccessPolicy.DENY_ALWAYS
            existing != null -> existing.policy
            else -> DocumentAccessPolicy.ASK_FIRST
        }
        return upsertDocumentRule(
            target = cleanTarget,
            policy = nextPolicy,
            acceptedDelta = if (accepted) 1 else 0,
            declinedDelta = if (!accepted) 1 else 0,
            syncNotificationRule = rememberAlways,
        )
    }

    fun documentRulesDigest(): String {
        val rules = readDocumentRules()
        if (rules.isEmpty()) return ""
        return rules.joinToString("\n") { r ->
            "- ${r.target}: ${r.policy.labelEs} (permitidos: ${r.acceptedCount}, denegados: ${r.declinedCount})"
        }
    }

    // --- Analyzed Document Summaries (never copies raw user files) ---
    @Synchronized
    fun readAnalyzedDocuments(): List<AnalyzedDocumentRecord> {
        if (!analyzedDocumentsFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<AnalyzedDocumentsWrapper>(analyzedDocumentsFile.readText()).records
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveAnalyzedDocument(record: AnalyzedDocumentRecord) {
        val current = readAnalyzedDocuments().filterNot { it.id == record.id }
        val updated = (listOf(record) + current).take(25)
        analyzedDocumentsFile.writeText(json.encodeToString(AnalyzedDocumentsWrapper(updated)))
    }

    @Synchronized
    fun deleteAnalyzedDocument(recordId: String) {
        val updated = readAnalyzedDocuments().filterNot { it.id == recordId }
        analyzedDocumentsFile.writeText(json.encodeToString(AnalyzedDocumentsWrapper(updated)))
    }

    @Synchronized
    fun replaceAnalyzedDocuments(records: List<AnalyzedDocumentRecord>) {
        analyzedDocumentsFile.writeText(json.encodeToString(AnalyzedDocumentsWrapper(records)))
    }

    // --- Programs & Automation Scripts ---
    private val programsFile: File by lazy { File(dataDir, "programs.json") }

    @Synchronized
    fun readPrograms(): List<MurProgram> {
        if (!programsFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<ProgramsWrapper>(programsFile.readText()).programs
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun upsertProgram(name: String, description: String, steps: String): MurProgram {
        val cleanName = name.trim().take(60).ifBlank { "programa_nuevo" }
        val id = slugify(cleanName)
        val list = readPrograms().toMutableList()
        val now = System.currentTimeMillis()
        val idx = list.indexOfFirst { it.id == id }
        val program = MurProgram(
            id = id,
            name = cleanName,
            description = description.trim().ifBlank { "Programa automatizado: $cleanName" },
            steps = steps.trim().ifBlank { "1. Ejecutar acción en dispositivo." },
            createdAtMs = now,
        )
        if (idx >= 0) {
            list[idx] = program
        } else {
            list.add(program)
        }
        programsFile.writeText(json.encodeToString(ProgramsWrapper(list)))
        return program
    }

    @Synchronized
    fun replacePrograms(programs: List<MurProgram>) {
        programsFile.writeText(json.encodeToString(ProgramsWrapper(programs)))
    }

    fun programsDigest(): String {
        val list = readPrograms()
        if (list.isEmpty()) return ""
        return list.joinToString("\n") { "- ${it.name} (${it.id}): ${it.description.take(120)}" }
    }

    private fun slugify(value: String): String =
        Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("[\\u0300-\\u036f]"), "")
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(60)

    fun listSkills(): List<MurSkill> {
        val dirs = skillsDir.listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            val file = File(dir, "SKILL.md")
            if (!file.exists()) return@mapNotNull null
            parseSkillFile(file.readText(), dir.name)
        }
    }

    fun loadSkill(name: String): MurSkill? {
        val wanted = name.trim().lowercase()
        val wantedSlug = slugify(name)
        return listSkills().firstOrNull {
            it.name.lowercase() == wanted ||
                it.name.lowercase() == wantedSlug ||
                it.name.lowercase().replace("-", "") == wanted.replace("-", "")
        }
    }

    fun createSkill(name: String, description: String, instructions: String): Result<MurSkill> {
        val slug = slugify(name)
        if (slug.isBlank()) return Result.failure(IllegalArgumentException("Nombre de skill inválido."))
        val safeInst = instructions.trim().ifBlank { description.trim() }.ifBlank { "Seguir el flujo de $slug paso a paso." }
        val safeDesc = description.trim().ifBlank { safeInst.lineSequence().firstOrNull().orEmpty().take(120) }.ifBlank { "Habilidad personalizada: $slug" }
        val dir = File(skillsDir, slug)
        val file = File(dir, "SKILL.md")
        dir.mkdirs()
        val content = buildString {
            appendLine("---")
            appendLine("name: $slug")
            appendLine("description: $safeDesc")
            appendLine("channel: mixed")
            appendLine("---")
            appendLine()
            appendLine(safeInst)
        }
        file.writeText(content)
        return Result.success(MurSkill(slug, safeDesc, safeInst))
    }

    fun updateSkill(name: String, instructions: String, description: String? = null): Result<MurSkill> {
        val existing = loadSkill(name) ?: return createSkill(
            name = name,
            description = description.orEmpty(),
            instructions = instructions,
        )
        val dir = File(skillsDir, existing.name)
        val file = File(dir, "SKILL.md")
        val newDesc = description?.trim()?.takeIf { it.isNotEmpty() } ?: existing.description
        val newInst = instructions.trim().ifBlank { existing.instructions }
        val content = buildString {
            appendLine("---")
            appendLine("name: ${existing.name}")
            appendLine("description: $newDesc")
            appendLine("channel: ${existing.channel}")
            appendLine("---")
            appendLine()
            appendLine(newInst)
        }
        file.writeText(content)
        return Result.success(MurSkill(existing.name, newDesc, newInst))
    }

    /** Borra la carpeta completa de una skill (SKILL.md + scripts/references/assets). */
    fun deleteSkill(name: String): Result<Unit> {
        val existing = loadSkill(name) ?: return Result.failure(
            IllegalArgumentException("No existe la skill \"$name\"."),
        )
        val dir = File(skillsDir, existing.name)
        return runCatching {
            if (dir.exists() && !dir.deleteRecursively()) {
                error("No se pudo borrar la carpeta de la skill \"$existing.name\".")
            }
        }
    }

    fun skillCatalogText(): String {
        val skills = listSkills()
        if (skills.isEmpty()) return ""
        return skills.joinToString("\n") { "- ${it.name} [${it.channel}]: ${it.description.take(200)}" }
    }

    private fun parseSkillFile(raw: String, fallbackName: String): MurSkill? {
        val fm = Regex("^---[ \\t]*\\r?\\n([\\s\\S]*?)\\r?\\n---[ \\t]*(?:\\r?\\n|$)").find(raw)
        if (fm == null) {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return null
            return MurSkill(name = fallbackName, description = trimmed.take(100), instructions = trimmed)
        }
        val header = fm.groupValues[1]
        var name = fallbackName
        var desc = ""
        var channel = "mixed"
        var allowedTools = emptyList<String>()
        for (line in header.lines()) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val k = line.substring(0, idx).trim().lowercase()
            val v = line.substring(idx + 1).trim().trim('"', '\'')
            if (k == "name" && v.isNotBlank()) name = v
            if (k == "description") desc = v
            if (k == "channel" && v.isNotBlank()) channel = v.lowercase()
            if (k == "allowed-tools" && v.isNotBlank()) {
                allowedTools = v.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
            }
        }
        val body = raw.substring(fm.value.length).trim()
        val finalDesc = desc.ifBlank { body.lineSequence().firstOrNull().orEmpty().take(100) }.ifBlank { "Skill $name" }
        return MurSkill(
            name = name,
            description = finalDesc,
            instructions = body,
            channel = channel,
            allowedTools = allowedTools,
        )
    }

    // --- Learned Poses & Core Library ---
    fun readLearnedPoses(): Map<String, LearnedPose> {
        val saved = if (posesFile.exists()) {
            runCatching {
                json.decodeFromString<Map<String, LearnedPose>>(posesFile.readText())
            }.getOrDefault(emptyMap())
        } else emptyMap()

        val merged = DEFAULT_POSES.toMutableMap()
        merged.putAll(saved)
        return merged
    }

    fun getPose(name: String): com.example.domain.BodyPose? {
        val clean = name.trim().lowercase().replace(" ", "_")
        val learned = readLearnedPoses()[clean] ?: readLearnedPoses().values.firstOrNull {
            it.nombre.lowercase() == clean || it.nombre.lowercase().contains(clean)
        } ?: return null
        return com.example.domain.BodyPose(
            name = learned.nombre,
            bones = learned.bones,
            morphs = learned.morphs,
        )
    }

    fun saveLearnedPose(pose: com.example.domain.BodyPose) {
        val cleanName = pose.name.trim().lowercase().replace(" ", "_").ifBlank { "pose_aprendida" }
        val map = readLearnedPoses().toMutableMap()
        val existing = map[cleanName]
        val now = System.currentTimeMillis()
        val recent = existing != null && (now - existing.vistoMillis) < 25_000L
        val safeBones = com.example.capabilities.avatars.GlbPoseExtractor.sanitizeBones(pose.bones)
        val safeMorphs = com.example.capabilities.avatars.GlbPoseExtractor.sanitizeMorphs(pose.morphs)
        map[cleanName] = LearnedPose(
            nombre = cleanName,
            bones = safeBones,
            morphs = safeMorphs,
            usos = if (recent) existing!!.usos else (existing?.usos ?: 0) + 1,
            vistoMillis = now,
        )
        posesFile.writeText(json.encodeToString(map))
    }

    fun editLearnedPose(
        name: String,
        boneUpdates: Map<String, com.example.domain.BoneRotation>,
        morphUpdates: Map<String, Float>,
        replaceBones: Boolean = false,
        replaceMorphs: Boolean = false,
    ): com.example.domain.BodyPose? {
        val cleanName = name.trim().lowercase().replace(" ", "_")
        if (cleanName.isBlank()) return null
        val map = readLearnedPoses().toMutableMap()
        val existing = map[cleanName] ?: return null
        val mergedBones = if (replaceBones) {
            com.example.capabilities.avatars.GlbPoseExtractor.sanitizeBones(boneUpdates)
        } else {
            existing.bones + com.example.capabilities.avatars.GlbPoseExtractor.sanitizeBones(boneUpdates)
        }
        val mergedMorphs = if (replaceMorphs) {
            com.example.capabilities.avatars.GlbPoseExtractor.sanitizeMorphs(morphUpdates)
        } else {
            existing.morphs + com.example.capabilities.avatars.GlbPoseExtractor.sanitizeMorphs(morphUpdates)
        }
        val updated = LearnedPose(
            nombre = cleanName,
            bones = mergedBones,
            morphs = mergedMorphs,
            usos = existing.usos,
            vistoMillis = System.currentTimeMillis(),
        )
        map[cleanName] = updated
        posesFile.writeText(json.encodeToString(map))
        return com.example.domain.BodyPose(name = updated.nombre, bones = updated.bones, morphs = updated.morphs)
    }

    /** Borra una pose aprendida. Si era un override de una pose base, restaura la base de fábrica. */
    fun deleteLearnedPose(name: String): String {
        val cleanName = name.trim().lowercase().replace(" ", "_")
        if (cleanName.isBlank()) return "Indica el nombre de la pose a borrar."
        val saved = if (posesFile.exists()) {
            runCatching {
                json.decodeFromString<Map<String, LearnedPose>>(posesFile.readText())
            }.getOrDefault(emptyMap()).toMutableMap()
        } else mutableMapOf()

        val wasDefault = cleanName in DEFAULT_POSES
        if (cleanName !in saved) {
            return if (wasDefault) {
                "\"$cleanName\" es una pose base protegida y no se puede eliminar."
            } else {
                "No encontré la pose personalizada \"$cleanName\"."
            }
        }
        saved.remove(cleanName)
        posesFile.writeText(json.encodeToString(saved))
        return if (wasDefault) {
            "Se revirtió \"$cleanName\" a su pose base original."
        } else {
            "Pose \"$cleanName\" eliminada de mi repertorio."
        }
    }

    fun recordPoseUsage(name: String) {
        val p = getPose(name) ?: return
        saveLearnedPose(p)
    }

    fun learnedPosesDigest(limit: Int = 10): String {
        val sorted = readLearnedPoses().values.sortedByDescending { it.usos }.take(limit)
        if (sorted.isEmpty()) return ""
        return sorted.joinToString("\n") { mov ->
            val bonesText = mov.bones.keys.joinToString(", ").ifBlank { "rostro" }
            "- \"${mov.nombre}\" (${mov.usos}x usos): $bonesText"
        }
    }

    companion object {
        val DEFAULT_POSES: Map<String, LearnedPose> = mapOf(
            "pensando" to LearnedPose(
                nombre = "pensando",
                bones = mapOf(
                    "Head" to com.example.domain.BoneRotation(x = 0.08f, y = 0.22f, z = 0.15f),
                    "Neck" to com.example.domain.BoneRotation(x = 0.05f, y = 0.10f, z = 0.08f),
                    "RightArm" to com.example.domain.BoneRotation(x = -0.55f, y = 0.30f, z = -0.15f),
                    "RightForeArm" to com.example.domain.BoneRotation(x = 0.0f, y = 1.72f, z = 0.0f),
                    "RightHand" to com.example.domain.BoneRotation(x = 0.22f, z = 0.15f),
                    "LeftArm" to com.example.domain.BoneRotation(x = -0.25f, y = -0.32f, z = 0.08f),
                    "LeftForeArm" to com.example.domain.BoneRotation(y = -0.92f),
                ),
                morphs = mapOf(
                    "browInnerUp" to 0.45f,
                    "browDownLeft" to 0.18f,
                    "eyeSquintRight" to 0.22f,
                    "mouthSmile" to 0.12f,
                ),
                usos = 3,
            ),
            "riendo" to LearnedPose(
                nombre = "riendo",
                bones = mapOf(
                    "Head" to com.example.domain.BoneRotation(x = -0.18f, z = 0.08f),
                    "Neck" to com.example.domain.BoneRotation(x = -0.12f, z = 0.05f),
                    "Spine2" to com.example.domain.BoneRotation(x = -0.08f),
                    "LeftShoulder" to com.example.domain.BoneRotation(z = 0.22f),
                    "RightShoulder" to com.example.domain.BoneRotation(z = -0.22f),
                    "LeftArm" to com.example.domain.BoneRotation(x = -0.45f, y = -0.20f, z = 0.35f),
                    "LeftForeArm" to com.example.domain.BoneRotation(y = -1.10f),
                    "RightArm" to com.example.domain.BoneRotation(x = -0.45f, y = 0.20f, z = -0.35f),
                    "RightForeArm" to com.example.domain.BoneRotation(y = 1.10f),
                ),
                morphs = mapOf(
                    "mouthSmile" to 0.85f,
                    "mouthSmileLeft" to 0.60f,
                    "mouthSmileRight" to 0.60f,
                    "jawOpen" to 0.38f,
                    "mouthOpen" to 0.28f,
                    "cheekSquintLeft" to 0.65f,
                    "cheekSquintRight" to 0.65f,
                    "browOuterUpLeft" to 0.35f,
                    "browOuterUpRight" to 0.35f,
                    "eyeSquintLeft" to 0.42f,
                    "eyeSquintRight" to 0.42f,
                ),
                usos = 3,
            ),
            "cantando" to LearnedPose(
                nombre = "cantando",
                bones = mapOf(
                    "Head" to com.example.domain.BoneRotation(x = -0.10f, y = 0.05f, z = 0.06f),
                    "Neck" to com.example.domain.BoneRotation(x = -0.08f, z = 0.04f),
                    "Spine2" to com.example.domain.BoneRotation(x = -0.12f),
                    "RightArm" to com.example.domain.BoneRotation(x = -0.55f, y = 0.20f, z = -0.28f),
                    "RightForeArm" to com.example.domain.BoneRotation(y = 1.25f),
                    "RightHand" to com.example.domain.BoneRotation(x = -0.15f, z = 0.22f),
                    "LeftArm" to com.example.domain.BoneRotation(x = -0.28f, y = -0.16f, z = 0.12f),
                    "LeftForeArm" to com.example.domain.BoneRotation(y = -0.72f),
                ),
                morphs = mapOf(
                    "mouthOpen" to 0.45f,
                    "jawOpen" to 0.38f,
                    "viseme_aa" to 0.50f,
                    "viseme_O" to 0.35f,
                    "mouthFunnel" to 0.32f,
                    "browInnerUp" to 0.35f,
                    "browOuterUpLeft" to 0.25f,
                    "browOuterUpRight" to 0.25f,
                    "cheekSquintLeft" to 0.28f,
                    "cheekSquintRight" to 0.28f,
                ),
                usos = 3,
            ),
            "hablando" to LearnedPose(
                nombre = "hablando",
                bones = mapOf(
                    "Head" to com.example.domain.BoneRotation(x = 0.05f, y = 0.04f),
                    "Neck" to com.example.domain.BoneRotation(x = 0.04f),
                    "Spine1" to com.example.domain.BoneRotation(x = 0.08f),
                    "LeftArm" to com.example.domain.BoneRotation(x = -0.35f, y = -0.18f, z = 0.18f),
                    "LeftForeArm" to com.example.domain.BoneRotation(y = -1.05f),
                    "LeftHand" to com.example.domain.BoneRotation(x = -0.10f),
                    "RightArm" to com.example.domain.BoneRotation(x = -0.35f, y = 0.18f, z = -0.18f),
                    "RightForeArm" to com.example.domain.BoneRotation(y = 1.05f),
                    "RightHand" to com.example.domain.BoneRotation(x = -0.10f),
                ),
                morphs = mapOf(
                    "mouthSmile" to 0.25f,
                    "browInnerUp" to 0.15f,
                    "browOuterUpLeft" to 0.18f,
                    "browOuterUpRight" to 0.18f,
                ),
                usos = 3,
            ),
            "saludando" to LearnedPose(
                nombre = "saludando",
                bones = mapOf(
                    "Head" to com.example.domain.BoneRotation(x = 0.04f, z = 0.06f),
                    "RightArm" to com.example.domain.BoneRotation(x = -0.70f, y = 0.12f, z = -0.78f),
                    "RightForeArm" to com.example.domain.BoneRotation(y = 1.25f),
                    "RightHand" to com.example.domain.BoneRotation(x = -0.15f),
                ),
                morphs = mapOf(
                    "mouthSmile" to 0.65f,
                    "browOuterUpRight" to 0.30f,
                    "browOuterUpLeft" to 0.30f,
                ),
                usos = 3,
            ),
            "agradeciendo" to LearnedPose(
                nombre = "agradeciendo",
                bones = mapOf(
                    "Head" to com.example.domain.BoneRotation(x = 0.12f),
                    "Neck" to com.example.domain.BoneRotation(x = 0.10f),
                    "Spine1" to com.example.domain.BoneRotation(x = 0.06f),
                    "LeftArm" to com.example.domain.BoneRotation(x = -0.55f, y = -0.38f),
                    "LeftForeArm" to com.example.domain.BoneRotation(y = -1.55f),
                    "RightArm" to com.example.domain.BoneRotation(x = -0.55f, y = 0.38f),
                    "RightForeArm" to com.example.domain.BoneRotation(y = 1.55f),
                ),
                morphs = mapOf(
                    "mouthSmile" to 0.38f,
                    "browInnerUp" to 0.25f,
                    "cheekSquintLeft" to 0.28f,
                    "cheekSquintRight" to 0.28f,
                ),
                usos = 2,
            ),
            "brazos_cruzados" to LearnedPose(
                nombre = "brazos_cruzados",
                bones = mapOf(
                    "Head" to com.example.domain.BoneRotation(y = -0.05f, z = 0.08f),
                    "LeftArm" to com.example.domain.BoneRotation(x = -0.42f, y = -0.50f, z = 0.08f),
                    "LeftForeArm" to com.example.domain.BoneRotation(y = -1.50f),
                    "RightArm" to com.example.domain.BoneRotation(x = -0.42f, y = 0.50f, z = -0.08f),
                    "RightForeArm" to com.example.domain.BoneRotation(y = 1.50f),
                ),
                morphs = mapOf(
                    "mouthSmile" to 0.18f,
                ),
                usos = 2,
            ),
        )
    }
}
