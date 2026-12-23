package com.example.notifications

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.domain.LearnedUserTrait
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "NotificationBridge"
private const val MAX_STORED_NOTIFICATIONS = 40
private const val DEDUP_WINDOW_MS = 12_000L
private const val SUMMARY_SUPPRESS_WINDOW_MS = 5_000L
private const val DEDUP_RETENTION_MS = 60_000L

internal data class NotificationRuntimeHandles(
    val sbnKey: String,
    val replyAction: NotificationCompat.Action? = null,
    val quickActions: Map<Int, NotificationCompat.Action> = emptyMap(),
    val contentIntent: PendingIntent? = null,
)

/**
 * Thread-safe singleton bridge between [MurNotificationListenerService] and the app UI/AI layer.
 * Holds sanitized notification snapshots plus in-memory PendingIntent/RemoteInput handles for direct actions.
 */
object NotificationBridgeRepository {

    private val URL_REGEX = Regex("https?://[^\\s<>\"'\\)\\]]+", RegexOption.IGNORE_CASE)
    private val OTP_KEYWORD_REGEX = Regex(
        "\\b(c[oó]digo|otp|verificaci[oó]n|pin|clave\\s+din[aá]mica|token|security\\s+code|verification\\s+code|2fa)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val OTP_DIGITS_REGEX = Regex("\\b\\d{4,8}\\b")
    private val SCHEDULE_CUE_REGEX = Regex(
        "\\b(mañana|hoy|reuni[oó]n|cita|cena|almuerzo|llamada|vuelo|recordatorio|agend|calendario|\\d{1,2}:\\d{2})\\b",
        RegexOption.IGNORE_CASE,
    )
    private val TASK_CUE_REGEX = Regex(
        "\\b(pagar|factura|vence|vencimiento|pendiente|enviar|revisar|comprar|entregar|pedido|recoger|confirmar)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val _notifications = MutableStateFlow<List<BridgedNotification>>(emptyList())
    val notifications: StateFlow<List<BridgedNotification>> = _notifications.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    private val _incomingEvents = MutableSharedFlow<BridgedNotification>(extraBufferCapacity = 12)
    val incomingEvents: SharedFlow<BridgedNotification> = _incomingEvents.asSharedFlow()

    private val runtimeHandles = ConcurrentHashMap<String, NotificationRuntimeHandles>()
    private val dedupSignatures = ConcurrentHashMap<String, Long>()
    private val lastChildWhatsAppAtMs = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    private var serviceRef: WeakReference<NotificationListenerService>? = null

    private val WA_COUNT_SUMMARY_REGEX = Regex(
        "\\b\\d+\\s+(nuevos?\\s+|new\\s+)?(mensajes?|messages?)\\b|\\b(from|de)\\s+\\d+\\s+chats?\\b",
        RegexOption.IGNORE_CASE,
    )
    private val WA_SYSTEM_NOISE_PHRASES = listOf(
        "comprobando mensajes",
        "checking for new messages",
        "copia de seguridad",
        "backup in progress",
        "respaldando",
        "uploading backup",
        "restoring",
        "restaurando",
        "whatsapp web is currently active",
        "whatsapp web está activo",
    )

    fun attachService(service: NotificationListenerService) {
        serviceRef = WeakReference(service)
        _listenerConnected.value = true
    }

    fun detachService(service: NotificationListenerService) {
        if (serviceRef?.get() === service) {
            serviceRef = null
        }
        _listenerConnected.value = false
    }

    internal fun isWhatsAppNoiseOrSummary(
        isSummary: Boolean,
        title: String,
        content: String,
        hasMessagingStyle: Boolean,
        hasReplyAction: Boolean,
        isOngoing: Boolean,
    ): Boolean {
        val cleanTitle = title.trim()
        val cleanContent = content.trim()
        val lowerContent = cleanContent.lowercase()
        val lowerTitle = cleanTitle.lowercase()
        if (WA_SYSTEM_NOISE_PHRASES.any { it in lowerContent || it in lowerTitle }) return true
        if (isOngoing && !hasMessagingStyle && !hasReplyAction) return true
        if (isSummary) {
            if (!hasMessagingStyle) return true
            if (cleanTitle.equals("WhatsApp", ignoreCase = true) || cleanTitle.equals("WhatsApp Business", ignoreCase = true)) {
                return true
            }
            if (WA_COUNT_SUMMARY_REGEX.containsMatchIn(cleanContent)) return true
        }
        if (cleanTitle.equals("WhatsApp", ignoreCase = true) || cleanTitle.equals("WhatsApp Business", ignoreCase = true)) {
            if (WA_COUNT_SUMMARY_REGEX.containsMatchIn(cleanContent)) return true
        }
        return false
    }

    internal fun buildDedupKeys(notification: BridgedNotification): List<String> {
        val pkg = notification.packageName.trim().lowercase()
        val cleanContent = normalizeDedupText(notification.content)
        val strippedContent = normalizeDedupText(notification.content.substringAfter(": ", notification.content))
        val origin = normalizeDedupText(
            notification.conversationTitle.ifBlank { notification.sender },
        )
        val sender = normalizeDedupText(notification.sender)
        return buildSet {
            add("$pkg|$origin|$cleanContent")
            add("$pkg|$sender|$cleanContent")
            if (strippedContent != cleanContent && strippedContent.isNotEmpty()) {
                add("$pkg|$origin|$strippedContent")
                add("$pkg|$sender|$strippedContent")
            }
            if (notification.isWhatsApp && cleanContent.isNotEmpty()) {
                // Catches summary/child duplicates where sender vs conversationTitle swaps ("WhatsApp" vs contact)
                add("$pkg|__wa__|$cleanContent")
                if (strippedContent.isNotEmpty() && strippedContent != cleanContent) {
                    add("$pkg|__wa__|$strippedContent")
                }
            }
        }.map { it.take(200) }
    }

    private fun normalizeDedupText(raw: String): String =
        raw.trim()
            .lowercase()
            .replace(Regex("\\s+"), " ")
            .trim('.', ',', '!', '¡', '?', '¿', ':', ';')

    internal fun shouldEmitIncomingEvent(
        notification: BridgedNotification,
        isSummary: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (dedupSignatures.size > 120) {
            dedupSignatures.entries.removeIf { (_, ts) -> nowMs - ts > DEDUP_RETENTION_MS }
        }
        val keys = buildDedupKeys(notification)
        val duplicate = keys.any { key ->
            val prevAt = dedupSignatures[key]
            prevAt != null && (nowMs - prevAt) < DEDUP_WINDOW_MS
        }
        keys.forEach { dedupSignatures[it] = nowMs }

        if (notification.isWhatsApp) {
            if (!isSummary) {
                lastChildWhatsAppAtMs.set(nowMs)
            } else {
                val lastChild = lastChildWhatsAppAtMs.get()
                if (lastChild > 0L && (nowMs - lastChild) < SUMMARY_SUPPRESS_WINDOW_MS) {
                    return false
                }
            }
        }
        return !duplicate
    }

    internal fun resetDedupStateForTests() {
        dedupSignatures.clear()
        lastChildWhatsAppAtMs.set(0L)
        runtimeHandles.clear()
        _notifications.value = emptyList()
    }

    internal fun publishFromListener(
        notification: BridgedNotification,
        handles: NotificationRuntimeHandles,
        isSummary: Boolean = false,
        emitIncomingEvent: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val shouldEmit = if (emitIncomingEvent) {
            shouldEmitIncomingEvent(notification = notification, isSummary = isSummary, nowMs = nowMs)
        } else {
            // Seed dedup cache silently so reconnecting the listener never re-announces existing banners
            buildDedupKeys(notification).forEach { dedupSignatures[it] = nowMs }
            if (notification.isWhatsApp && !isSummary) lastChildWhatsAppAtMs.set(nowMs)
            false
        }

        runtimeHandles[notification.id] = handles
        _notifications.update { current ->
            val filtered = current.filterNot { it.id == notification.id }
            (listOf(notification) + filtered).take(MAX_STORED_NOTIFICATIONS)
        }
        if (shouldEmit) {
            _incomingEvents.tryEmit(notification)
        }
    }

    internal fun removeBySbnKey(sbnKey: String) {
        val ids = _notifications.value.filter { it.sbnKey == sbnKey }.map { it.id }
        ids.forEach { runtimeHandles.remove(it) }
        _notifications.update { list -> list.filterNot { it.sbnKey == sbnKey } }
    }

    fun syncActiveKeys(activeKeys: Set<String>) {
        val stale = _notifications.value.filter { it.sbnKey !in activeKeys }.map { it.id }
        stale.forEach { runtimeHandles.remove(it) }
        _notifications.update { list -> list.filter { it.sbnKey in activeKeys } }
    }

    fun markReadByMur(notificationId: String) {
        _notifications.update { list ->
            list.map { if (it.id == notificationId) it.copy(isReadByMur = true) else it }
        }
    }

    fun markDeclinedByUser(notificationId: String) {
        _notifications.update { list ->
            list.map {
                if (it.id == notificationId) it.copy(isReadByMur = true, declinedByUser = true) else it
            }
        }
    }

    fun findNotification(
        idOrQuery: String,
        preferReplyable: Boolean = false,
    ): BridgedNotification? {
        val list = _notifications.value
        if (list.isEmpty()) return null
        val q = idOrQuery.trim()
        if (q.isNotEmpty()) {
            list.firstOrNull { it.id.equals(q, ignoreCase = true) }?.let { return it }
        }
        val ordered = if (preferReplyable) {
            list.sortedWith(
                compareByDescending<BridgedNotification> { it.canReply }
                    .thenBy { it.declinedByUser }
                    .thenByDescending { it.timestampMs },
            )
        } else {
            list
        }
        if (q.isEmpty()) return ordered.firstOrNull()
        val ql = normalizeQueryText(q)
        if (preferReplyable) {
            val replyableOnly = ordered.filter { it.canReply }
            if (replyableOnly.isNotEmpty()) {
                findBestInPool(replyableOnly, ql, preferReplyable = true)?.let { return it }
            }
        }
        return findBestInPool(ordered, ql, preferReplyable = preferReplyable)
    }

    private fun findBestInPool(
        pool: List<BridgedNotification>,
        ql: String,
        preferReplyable: Boolean,
    ): BridgedNotification? {
        pool.firstOrNull {
            normalizeQueryText(it.sender) == ql || normalizeQueryText(it.conversationTitle) == ql
        }?.let { return it }
        pool.firstOrNull { matchesAppAlias(it, ql) }?.let { return it }

        if (ql.length <= 2) {
            val wordRegex = Regex("\\b${Regex.escape(ql)}\\b", RegexOption.IGNORE_CASE)
            return pool.firstOrNull {
                wordRegex.containsMatchIn(it.appName) ||
                    wordRegex.containsMatchIn(it.sender) ||
                    wordRegex.containsMatchIn(it.conversationTitle)
            }
        }

        pool.firstOrNull {
            val senderN = normalizeQueryText(it.sender)
            val convN = normalizeQueryText(it.conversationTitle)
            val appN = normalizeQueryText(it.appName)
            val contentN = normalizeQueryText(it.content)
            ql in senderN || ql in convN || ql in appN || ql in contentN
        }?.let { return it }

        val tokens = ql
            .split(Regex("[^\\p{L}\\p{N}_@]+"))
            .filter { it.isNotBlank() && it !in QUERY_STOPWORDS }

        if (tokens.isEmpty()) {
            val wantsRecency = RECENCY_QUERY_WORDS.any { it in ql }
            return if (wantsRecency) pool.firstOrNull { !it.declinedByUser } ?: pool.firstOrNull() else null
        }

        var bestItem: BridgedNotification? = null
        var bestScore = 0
        for (item in pool) {
            val senderN = normalizeQueryText(item.sender)
            val convN = normalizeQueryText(item.conversationTitle)
            val appN = normalizeQueryText(item.appName)
            val contentN = normalizeQueryText(item.content)
            var matchedTokens = 0
            var score = 0
            for (tok in tokens) {
                val matched = when {
                    matchesAppAlias(item, tok) -> {
                        score += 6
                        true
                    }
                    tok.length <= 2 -> {
                        val wr = Regex("\\b${Regex.escape(tok)}\\b")
                        if (wr.containsMatchIn(appN) || wr.containsMatchIn(senderN) || wr.containsMatchIn(convN)) {
                            score += 5
                            true
                        } else {
                            false
                        }
                    }
                    tok in senderN || tok in convN -> {
                        score += 8
                        true
                    }
                    tok in appN -> {
                        score += 5
                        true
                    }
                    tok in contentN -> {
                        score += 2
                        true
                    }
                    else -> false
                }
                if (matched) matchedTokens++
            }
            if (matchedTokens == 0) continue
            if (tokens.size >= 2 && matchedTokens == tokens.size) score += 10
            if (preferReplyable && item.canReply) score += 3
            if (!item.declinedByUser) score += 1
            if (score > bestScore) {
                bestScore = score
                bestItem = item
            }
        }
        return bestItem
    }

    private fun normalizeQueryText(raw: String): String =
        java.text.Normalizer.normalize(raw.trim().lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("[\\u0300-\\u036f]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

    internal fun matchesAppAlias(item: BridgedNotification, rawQuery: String): Boolean {
        val q = normalizeQueryText(rawQuery)
        if (q.isEmpty()) return false
        val pkg = item.packageName.lowercase()
        val app = normalizeQueryText(item.appName)
        if (app == q) return true
        val targetPackages = APP_ALIASES[q] ?: return false
        return pkg in targetPackages
    }

    internal fun pickBestReplyAction(
        actions: List<NotificationCompat.Action>,
    ): NotificationCompat.Action? {
        val candidates = actions.filter { act ->
            act.actionIntent != null &&
                act.remoteInputs?.any { !it.resultKey.isNullOrBlank() } == true
        }
        if (candidates.isEmpty()) return null
        return candidates.maxByOrNull { act ->
            val hasFreeForm = act.remoteInputs?.any {
                !it.resultKey.isNullOrBlank() && it.allowFreeFormInput
            } == true
            val title = act.title?.toString()?.lowercase().orEmpty()
            val titleScore = when {
                REPLY_ACTION_KEYWORDS.any { it in title } -> 2
                else -> 0
            }
            (if (hasFreeForm) 10 else 0) + titleScore
        }
    }

    internal fun pickBestFreeFormRemoteInput(
        remoteInputs: Array<androidx.core.app.RemoteInput>,
    ): androidx.core.app.RemoteInput? =
        remoteInputs.firstOrNull { !it.resultKey.isNullOrBlank() && it.allowFreeFormInput }
            ?: remoteInputs.firstOrNull { !it.resultKey.isNullOrBlank() }

    fun sendRemoteInputReply(
        context: Context,
        notificationId: String,
        replyText: String,
    ): Result<String> {
        val cleanReply = replyText.trim()
        if (cleanReply.isEmpty()) {
            return Result.failure(IllegalArgumentException("La respuesta no puede estar vacía."))
        }
        val item = findNotification(notificationId, preferReplyable = true)
            ?: return Result.failure(IllegalStateException("No encontré esa notificación activa."))
        val handles = runtimeHandles[item.id]
            ?: return Result.failure(IllegalStateException("La notificación ya expiró o fue cerrada."))
        val action = handles.replyAction
            ?: return Result.failure(
                IllegalStateException(
                    "${item.appName} no expone respuesta directa (RemoteInput) en esta notificación. " +
                        "Puedes abrirla con notifications_action(action=\"open_app\") para responder dentro de la app."
                )
            )
        val remoteInputs = action.remoteInputs
        if (remoteInputs.isNullOrEmpty()) {
            return Result.failure(IllegalStateException("Esta notificación no tiene campo de respuesta directa."))
        }

        val targetInput = pickBestFreeFormRemoteInput(remoteInputs)
            ?: return Result.failure(IllegalStateException("No se encontró clave de texto en RemoteInput."))

        return runCatching {
            val fillIntent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(targetInput.resultKey, cleanReply)
            }
            androidx.core.app.RemoteInput.addResultsToIntent(remoteInputs, fillIntent, bundle)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                androidx.core.app.RemoteInput.setResultsSource(
                    fillIntent,
                    androidx.core.app.RemoteInput.SOURCE_FREE_FORM_INPUT,
                )
            }
            val actionIntent = action.actionIntent
                ?: throw IllegalStateException("La acción de respuesta ya no tiene PendingIntent.")
            actionIntent.send(context.applicationContext, 0, fillIntent)
            markReadByMur(item.id)
            "Respuesta enviada a ${item.displayOrigin} en ${item.appName}: \"$cleanReply\""
        }.onFailure { err ->
            Log.w(TAG, "RemoteInput reply failed for ${item.id} (${item.packageName})", err)
        }
    }

    fun triggerQuickAction(
        context: Context,
        notificationId: String,
        actionIndex: Int? = null,
        actionTitleQuery: String = "",
    ): Result<String> {
        val item = findNotification(notificationId)
            ?: return Result.failure(IllegalStateException("No encontré esa notificación activa."))
        val handles = runtimeHandles[item.id]
            ?: return Result.failure(IllegalStateException("La notificación ya no está disponible."))

        val chosenMeta = when {
            actionIndex != null -> item.quickActions.firstOrNull { it.actionIndex == actionIndex }
            actionTitleQuery.isNotBlank() -> item.quickActions.firstOrNull {
                it.title.contains(actionTitleQuery.trim(), ignoreCase = true)
            }
            else -> item.quickActions.firstOrNull {
                val lower = it.title.lowercase()
                "leído" in lower || "leido" in lower || "read" in lower || "archivar" in lower || "ok" in lower
            } ?: item.quickActions.firstOrNull()
        } ?: return Result.failure(IllegalStateException("No encontré esa acción rápida en la notificación."))

        val action = handles.quickActions[chosenMeta.actionIndex]
            ?: return Result.failure(IllegalStateException("La acción \"${chosenMeta.title}\" ya no está activa."))

        return runCatching {
            action.actionIntent?.send(context.applicationContext, 0, null)
                ?: throw IllegalStateException("La acción no tiene intent ejecutable.")
            markReadByMur(item.id)
            "Ejecuté \"${chosenMeta.title}\" en la notificación de ${item.appName}."
        }
    }

    fun openContentIntent(context: Context, notificationId: String): Result<String> {
        val item = findNotification(notificationId)
            ?: return Result.failure(IllegalStateException("No encontré esa notificación activa."))
        val handles = runtimeHandles[item.id]
            ?: return Result.failure(IllegalStateException("La notificación ya expiró."))
        val pending = handles.contentIntent
            ?: return Result.failure(IllegalStateException("Esta notificación no tiene pantalla asociada para abrir."))

        return runCatching {
            pending.send(context.applicationContext, 0, null)
            markReadByMur(item.id)
            "Abrí ${item.appName} en la conversación/notificación de ${item.displayOrigin}."
        }
    }

    fun dismissNotification(notificationId: String): Boolean {
        val item = findNotification(notificationId) ?: return false
        val service = serviceRef?.get()
        if (service != null) {
            runCatching { service.cancelNotification(item.sbnKey) }
        }
        removeBySbnKey(item.sbnKey)
        return true
    }

    fun isNotificationAccessEnabled(context: Context): Boolean {
        if (_listenerConnected.value) return true
        val enabled = runCatching {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        }.getOrNull().orEmpty()
        val myComponent = ComponentName(context, MurNotificationListenerService::class.java).flattenToString()
        val shortName = "${context.packageName}/.notifications.MurNotificationListenerService"
        return myComponent in enabled || shortName in enabled
    }

    fun openNotificationAccessSettings(context: Context): Boolean {
        return runCatching {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrElse {
            Log.w(TAG, "Failed to open notification listener settings", it)
            false
        }
    }

    fun buildDigestForBrain(
        limit: Int = 6,
        traits: List<LearnedUserTrait> = emptyList(),
        rules: List<com.example.domain.NotificationSenderRule> = emptyList(),
    ): String {
        val list = _notifications.value
            .filter { item ->
                !item.declinedByUser &&
                    rules.none { rule ->
                        rule.policy == com.example.domain.NotificationRulePolicy.IGNORE &&
                            com.example.domain.UserLearningEngine.matchesRuleTarget(
                                ruleTarget = rule.target,
                                sender = item.sender,
                                conversationTitle = item.conversationTitle,
                                appName = item.appName,
                                packageName = item.packageName,
                            )
                    }
            }
            .take(limit.coerceIn(1, 12))
        if (list.isEmpty()) return ""
        return list.joinToString("\n") { item ->
            val unreadTag = if (item.isReadByMur) "leída" else "NUEVA"
            val waTag = if (item.isWhatsApp) "WhatsApp" else item.appName
            val flags = buildList {
                if (item.canReply) add("responder_directo")
                if (item.extractedUrls.isNotEmpty()) add("tiene_enlace")
                if (item.quickActions.isNotEmpty()) add("acciones:${item.quickActions.joinToString("/") { it.title }}")
                if (item.isSensitiveOtp) add("codigo_privado")
            }.joinToString(", ")
            val matchedTrait = traits.firstOrNull { trait ->
                item.displayOrigin.contains(trait.subject, ignoreCase = true) ||
                    item.appName.contains(trait.subject, ignoreCase = true)
            }?.let { " | Aprendido: ${it.detail}" }.orEmpty()
            val isAlwaysRead = rules.any { rule ->
                rule.policy == com.example.domain.NotificationRulePolicy.ALWAYS_READ &&
                    com.example.domain.UserLearningEngine.matchesRuleTarget(
                        ruleTarget = rule.target,
                        sender = item.sender,
                        conversationTitle = item.conversationTitle,
                        appName = item.appName,
                        packageName = item.packageName,
                    )
            }
            val preview = when {
                item.isSensitiveOtp -> "[Código privado oculto]"
                !item.isReadByMur && !isAlwaysRead -> "[Nuevo mensaje pendiente de permiso para leer]"
                else -> item.content.take(150)
            }
            "- [${item.id}] ($unreadTag · $waTag) ${item.displayOrigin}: \"$preview\" ($flags)$matchedTrait"
        }
    }

    fun extractUrls(text: String): List<String> =
        URL_REGEX.findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ')', ']') }
            .distinct()
            .take(5)
            .toList()

    fun isSensitiveOtpMessage(text: String): Boolean =
        OTP_KEYWORD_REGEX.containsMatchIn(text) && OTP_DIGITS_REGEX.containsMatchIn(text)

    fun buildContextualSuggestions(
        appName: String,
        isWhatsApp: Boolean,
        sender: String,
        content: String,
        urls: List<String>,
        canReply: Boolean,
        quickActions: List<BridgedNotificationAction> = emptyList(),
        learnedTraits: List<LearnedUserTrait> = emptyList(),
        packageName: String = "",
    ): List<SuggestedNotificationAction> {
        val suggestions = mutableListOf<SuggestedNotificationAction>()

        if (canReply) {
            val contactHint = learnedTraits.firstOrNull {
                sender.contains(it.subject, ignoreCase = true)
            }
            val label = if (isWhatsApp) "Responder WhatsApp" else "Responder en $appName"
            val hint = contactHint?.let { " (${it.detail.take(40)})" }.orEmpty()
            suggestions += SuggestedNotificationAction(
                id = "reply",
                label = label,
                kind = NotificationActionKind.REPLY,
                promptInstruction = "Redacta o responde a $sender en $appName$hint.",
            )
        }

        val videoUrl = urls.firstOrNull { u ->
            u.contains("youtube.com", ignoreCase = true) ||
                u.contains("youtu.be", ignoreCase = true) ||
                u.contains("vimeo.com", ignoreCase = true) ||
                u.endsWith(".mp4", ignoreCase = true)
        }
        val isEmailApp = packageName == "com.google.android.gm" || packageName.contains("mail", ignoreCase = true)

        if (videoUrl != null) {
            suggestions += SuggestedNotificationAction(
                id = "play_video",
                label = "Reproducir en estudio",
                kind = NotificationActionKind.PLAY_VIDEO,
                promptInstruction = "Reproduce el video $videoUrl en la pantalla de estudio de MUR con salto de anuncios automático.",
            )
        }

        if (isEmailApp) {
            suggestions += SuggestedNotificationAction(
                id = "email_studio",
                label = "Abrir correo en estudio",
                kind = NotificationActionKind.OPEN_EMAIL_STUDIO,
                promptInstruction = "Abre este correo en tu pantalla de estudio detrás de ti para revisarlo o redactar respuesta.",
            )
        }

        if (com.example.capabilities.documents.DocumentAccessEngine.notificationMentionsAttachment(content)) {
            suggestions += SuggestedNotificationAction(
                id = "share_doc",
                label = "Revisar adjunto",
                kind = NotificationActionKind.SHARE_DOCUMENT,
                promptInstruction = "Abre la bandeja de Documentos para compartir o elegir el adjunto y que MUR te lo explique.",
            )
        }

        if (urls.isNotEmpty() && videoUrl == null) {
            suggestions += SuggestedNotificationAction(
                id = "open_bg_url",
                label = "Abrir enlace en 2º plano",
                kind = NotificationActionKind.OPEN_BACKGROUND,
                promptInstruction = "Abre ${urls.first()} detrás de MUR sin tapar la pantalla y resúmelo.",
            )
        } else if (videoUrl == null && !isEmailApp) {
            suggestions += SuggestedNotificationAction(
                id = "read_aloud",
                label = "Leer a viva voz",
                kind = NotificationActionKind.READ_ALOUD,
                promptInstruction = "Lee en voz alta esta notificación y sugiere qué hacer.",
            )
        }

        quickActions.firstOrNull { !it.isReply }?.let { qa ->
            suggestions += SuggestedNotificationAction(
                id = "qa_${qa.actionIndex}",
                label = qa.title,
                kind = NotificationActionKind.QUICK_ACTION,
                actionIndex = qa.actionIndex,
                promptInstruction = "Ejecuta '${qa.title}' en segundo plano.",
            )
        }

        if (SCHEDULE_CUE_REGEX.containsMatchIn(content)) {
            suggestions += SuggestedNotificationAction(
                id = "calendar",
                label = "Agendar evento",
                kind = NotificationActionKind.ADD_CALENDAR,
                promptInstruction = "Agenda en calendario según el mensaje de $sender.",
            )
        } else if (TASK_CUE_REGEX.containsMatchIn(content)) {
            suggestions += SuggestedNotificationAction(
                id = "task",
                label = "Anotar tarea",
                kind = NotificationActionKind.CREATE_TASK,
                promptInstruction = "Guarda como tarea pendiente lo que pide $sender.",
            )
        }

        return suggestions.take(4)
    }

    private val REPLY_ACTION_KEYWORDS = listOf(
        "responder", "reply", "contestar", "mensaje", "message", "comentar", "comment", "chat", "send", "enviar",
    )

    private val KNOWN_MESSAGING_LABELS: Map<String, String> = mapOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "org.telegram.messenger.web" to "Telegram",
        "org.thunderdog.challegram" to "Telegram X",
        "org.telegram.plus" to "Telegram Plus",
        "com.twitter.android" to "X",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.zhiliaoapp.musically.go" to "TikTok Lite",
        "com.google.android.youtube" to "YouTube",
        "com.google.android.apps.youtube.creator" to "YouTube Studio",
        "com.instagram.android" to "Instagram",
        "com.instagram.barcelona" to "Threads",
        "com.facebook.orca" to "Messenger",
        "com.facebook.mlite" to "Messenger Lite",
        "com.facebook.katana" to "Facebook",
        "com.discord" to "Discord",
        "org.thoughtcrime.securesms" to "Signal",
        "com.snapchat.android" to "Snapchat",
        "com.linkedin.android" to "LinkedIn",
        "com.slack" to "Slack",
        "com.microsoft.teams" to "Teams",
        "com.reddit.frontpage" to "Reddit",
        "xyz.blueskyweb.app" to "Bluesky",
        "com.google.android.apps.messaging" to "Mensajes",
        "com.samsung.android.messaging" to "Mensajes",
        "com.google.android.gm" to "Gmail",
        "com.microsoft.office.outlook" to "Outlook",
    )

    private val QUERY_STOPWORDS = setOf(
        "de", "del", "en", "el", "la", "los", "las", "al", "a", "por", "para", "un", "una", "unos",
        "unas", "mi", "mis", "tu", "tus", "su", "sus", "mensaje", "mensajes", "notificacion",
        "notificaciones", "aviso", "avisos", "chat", "chats", "comentario", "comentarios",
        "respuesta", "ultimo", "ultima", "reciente", "nuevo", "nueva", "app",
    )

    private val RECENCY_QUERY_WORDS = listOf("ultimo", "ultima", "reciente", "mensaje", "notificacion", "aviso", "chat")

    private val APP_ALIASES: Map<String, Set<String>> = mapOf(
        "wa" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "wsp" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "wpp" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "wasap" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "wasapp" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "guasap" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "guasa" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "whatsap" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "whatssap" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "whats" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "whatsapp" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "w4b" to setOf("com.whatsapp.w4b"),
        "whatsapp business" to setOf("com.whatsapp.w4b"),
        "tg" to setOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram", "org.telegram.plus"),
        "telegram" to setOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram", "org.telegram.plus"),
        "x" to setOf("com.twitter.android"),
        "twitter" to setOf("com.twitter.android"),
        "x/twitter" to setOf("com.twitter.android"),
        "tt" to setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go"),
        "tiktok" to setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go"),
        "yt" to setOf("com.google.android.youtube", "com.google.android.apps.youtube.creator"),
        "youtube" to setOf("com.google.android.youtube", "com.google.android.apps.youtube.creator"),
        "ig" to setOf("com.instagram.android"),
        "instagram" to setOf("com.instagram.android"),
        "threads" to setOf("com.instagram.barcelona"),
        "fb" to setOf("com.facebook.orca", "com.facebook.mlite", "com.facebook.katana"),
        "messenger" to setOf("com.facebook.orca", "com.facebook.mlite"),
        "discord" to setOf("com.discord"),
        "signal" to setOf("org.thoughtcrime.securesms"),
        "snapchat" to setOf("com.snapchat.android"),
        "linkedin" to setOf("com.linkedin.android"),
        "slack" to setOf("com.slack"),
        "teams" to setOf("com.microsoft.teams"),
        "reddit" to setOf("com.reddit.frontpage"),
        "bluesky" to setOf("xyz.blueskyweb.app"),
        "sms" to setOf("com.google.android.apps.messaging", "com.samsung.android.messaging"),
        "mensajes" to setOf("com.google.android.apps.messaging", "com.samsung.android.messaging"),
        "gmail" to setOf("com.google.android.gm"),
        "outlook" to setOf("com.microsoft.office.outlook"),
    )

    fun isWhatsAppPackage(packageName: String): Boolean =
        packageName == "com.whatsapp" || packageName == "com.whatsapp.w4b"

    fun isKnownMessagingPackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        return pkg in KNOWN_MESSAGING_LABELS
    }

    fun friendlyAppName(packageName: String, resolvedLabel: String?): String {
        val lowerPkg = packageName.trim().lowercase()
        KNOWN_MESSAGING_LABELS[lowerPkg]?.let { known ->
            // Prefer canonical short label for X (often still reported as "X" / "Twitter")
            if (lowerPkg == "com.twitter.android") return known
            val clean = resolvedLabel?.trim().orEmpty()
            return if (clean.isNotEmpty() && !clean.equals(packageName, ignoreCase = true)) clean else known
        }
        val clean = resolvedLabel?.trim().orEmpty()
        if (clean.isNotEmpty() && !clean.equals(packageName, ignoreCase = true)) return clean
        return packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
}
