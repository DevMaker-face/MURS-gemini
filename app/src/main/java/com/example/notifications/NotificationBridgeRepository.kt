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

    fun findNotification(idOrQuery: String): BridgedNotification? {
        val list = _notifications.value
        if (list.isEmpty()) return null
        val q = idOrQuery.trim()
        if (q.isEmpty()) return list.firstOrNull()
        return list.firstOrNull { it.id.equals(q, ignoreCase = true) }
            ?: list.firstOrNull { it.sender.equals(q, ignoreCase = true) || it.conversationTitle.equals(q, ignoreCase = true) }
            ?: list.firstOrNull {
                it.sender.contains(q, ignoreCase = true) ||
                    it.conversationTitle.contains(q, ignoreCase = true) ||
                    it.appName.contains(q, ignoreCase = true) ||
                    it.content.contains(q, ignoreCase = true)
            }
    }

    fun sendRemoteInputReply(
        context: Context,
        notificationId: String,
        replyText: String,
    ): Result<String> {
        val cleanReply = replyText.trim()
        if (cleanReply.isEmpty()) {
            return Result.failure(IllegalArgumentException("La respuesta no puede estar vacía."))
        }
        val item = findNotification(notificationId)
            ?: return Result.failure(IllegalStateException("No encontré esa notificación activa."))
        val handles = runtimeHandles[item.id]
            ?: return Result.failure(IllegalStateException("La notificación ya expiró o fue cerrada."))
        val action = handles.replyAction
            ?: return Result.failure(IllegalStateException("${item.appName} no admite respuesta rápida en esta notificación."))
        val remoteInputs = action.remoteInputs
        if (remoteInputs.isNullOrEmpty()) {
            return Result.failure(IllegalStateException("Esta notificación no tiene campo de respuesta directa."))
        }

        val targetInput = remoteInputs.firstOrNull { it.resultKey.isNotBlank() }
            ?: return Result.failure(IllegalStateException("No se encontró clave de texto en RemoteInput."))

        return runCatching {
            val fillIntent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(targetInput.resultKey, cleanReply)
            }
            androidx.core.app.RemoteInput.addResultsToIntent(remoteInputs, fillIntent, bundle)
            val actionIntent = action.actionIntent
                ?: throw IllegalStateException("La acción de respuesta ya no tiene PendingIntent.")
            actionIntent.send(context.applicationContext, 0, fillIntent)
            markReadByMur(item.id)
            "Respuesta enviada a ${item.displayOrigin} en ${item.appName}: \"$cleanReply\""
        }.onFailure { err ->
            Log.w(TAG, "RemoteInput reply failed for ${item.id}", err)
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
            val label = if (isWhatsApp) "Responder WhatsApp" else "Responder"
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

    fun isWhatsAppPackage(packageName: String): Boolean =
        packageName == "com.whatsapp" || packageName == "com.whatsapp.w4b"

    fun friendlyAppName(packageName: String, resolvedLabel: String?): String {
        val clean = resolvedLabel?.trim().orEmpty()
        if (clean.isNotEmpty() && !clean.equals(packageName, ignoreCase = true)) return clean
        return when (packageName) {
            "com.whatsapp" -> "WhatsApp"
            "com.whatsapp.w4b" -> "WhatsApp Business"
            "org.telegram.messenger" -> "Telegram"
            "com.google.android.gm" -> "Gmail"
            "com.instagram.android" -> "Instagram"
            "com.google.android.apps.messaging" -> "Mensajes"
            else -> packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
    }
}
