package com.example.notifications

enum class NotificationActionKind {
    REPLY,
    READ_ALOUD,
    OPEN_BACKGROUND,
    QUICK_ACTION,
    OPEN_APP,
    CREATE_TASK,
    ADD_CALENDAR,
    PLAY_VIDEO,
    OPEN_EMAIL_STUDIO,
    SHARE_DOCUMENT,
    DISMISS,
}

data class BridgedNotificationAction(
    val actionIndex: Int,
    val title: String,
    val isReply: Boolean = false,
)

data class SuggestedNotificationAction(
    val id: String,
    val label: String,
    val kind: NotificationActionKind,
    val actionIndex: Int? = null,
    val promptInstruction: String = "",
)

data class BridgedNotification(
    val id: String,
    val sbnKey: String,
    val packageName: String,
    val appName: String,
    val isWhatsApp: Boolean,
    val isMessaging: Boolean,
    val sender: String,
    val conversationTitle: String,
    val title: String,
    val content: String,
    val threadLines: List<String> = emptyList(),
    val extractedUrls: List<String> = emptyList(),
    val canReply: Boolean = false,
    val quickActions: List<BridgedNotificationAction> = emptyList(),
    val hasContentIntent: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
    val isReadByMur: Boolean = false,
    val declinedByUser: Boolean = false,
    val isSensitiveOtp: Boolean = false,
    val suggestedActions: List<SuggestedNotificationAction> = emptyList(),
) {
    val displayOrigin: String
        get() = when {
            conversationTitle.isNotBlank() && sender.isNotBlank() && !conversationTitle.equals(sender, ignoreCase = true) ->
                "$conversationTitle ($sender)"
            sender.isNotBlank() -> sender
            conversationTitle.isNotBlank() -> conversationTitle
            title.isNotBlank() -> title
            else -> appName
        }

    val safeVoiceSummary: String
        get() = if (isSensitiveOtp) {
            "Notificación de $appName con un código de verificación privado. Dime si quieres que lo lea o lo revise en pantalla."
        } else {
            val who = displayOrigin
            val body = content.take(240)
            if (isWhatsApp) "WhatsApp de $who: $body" else "$appName, $who: $body"
        }
}
