package com.example.notifications

import android.app.Notification
import android.content.Intent
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.data.MurLocalStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val TAG = "MurNotifListener"

class MurNotificationListenerService : NotificationListenerService() {

    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var store: MurLocalStore

    override fun onCreate() {
        super.onCreate()
        store = MurLocalStore(applicationContext)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationBridgeRepository.attachService(this)
        workerScope.launch {
            val active = runCatching { activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
            val keys = active.map { it.key }.toSet()
            NotificationBridgeRepository.syncActiveKeys(keys)
            active.forEach { sbn -> processSbn(sbn, emitIncomingEvent = false) }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationBridgeRepository.detachService(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        workerScope.launch {
            processSbn(item, emitIncomingEvent = true)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        NotificationBridgeRepository.removeBySbnKey(item.key)
    }

    override fun onDestroy() {
        NotificationBridgeRepository.detachService(this)
        workerScope.cancel()
        super.onDestroy()
    }

    private fun processSbn(sbn: StatusBarNotification, emitIncomingEvent: Boolean) {
        val pkg = sbn.packageName.orEmpty()
        if (pkg.isBlank() || pkg == applicationContext.packageName) return

        val notification = sbn.notification ?: return
        val isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val isSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val isWhatsApp = NotificationBridgeRepository.isWhatsAppPackage(pkg)
        val isKnownMessaging = isWhatsApp || NotificationBridgeRepository.isKnownMessagingPackage(pkg)

        // Collect actions from both primary notification shade and WearableExtender (used by many chat/social apps)
        val standardActions = (0 until NotificationCompat.getActionCount(notification))
            .mapNotNull { i -> NotificationCompat.getAction(notification, i) }
        val wearableActions = runCatching {
            NotificationCompat.WearableExtender(notification).actions
        }.getOrDefault(emptyList())
        val allActions = standardActions + wearableActions
        val replyAction = NotificationBridgeRepository.pickBestReplyAction(allActions)

        // Ignore noisy persistent OS service banners unless they belong to WhatsApp or expose a live reply action
        if (isOngoing && !isWhatsApp && !(isKnownMessaging && replyAction != null)) return

        val messagingStyle = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        }.getOrNull()

        val extras = notification.extras
        val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().trim()

        // Avoid letting group summary banners (which usually lack RemoteInput) hide real replyable child notifications
        if (isSummary && (isWhatsApp || (isKnownMessaging && replyAction == null))) {
            val hasChildInGroup = runCatching {
                activeNotifications?.any { other ->
                    other.packageName == pkg &&
                        other.key != sbn.key &&
                        other.groupKey == sbn.groupKey &&
                        ((other.notification?.flags ?: 0) and Notification.FLAG_GROUP_SUMMARY) == 0
                } == true
            }.getOrDefault(false)
            if (hasChildInGroup) return
        }

        val threadLines = mutableListOf<String>()
        var sender = rawTitle
        var conversationTitle = ""
        var latestMessage = ""

        if (messagingStyle != null) {
            conversationTitle = messagingStyle.conversationTitle?.toString().orEmpty().trim()
            val msgs = messagingStyle.messages
            msgs.takeLast(6).forEach { msg ->
                val who = msg.person?.name?.toString()?.trim().orEmpty()
                val txt = msg.text?.toString()?.trim().orEmpty()
                if (txt.isNotEmpty()) {
                    threadLines += if (who.isNotEmpty()) "$who: $txt" else txt
                }
            }
            val last = msgs.lastOrNull()
            if (last != null) {
                sender = last.person?.name?.toString()?.trim().orEmpty().ifBlank { rawTitle }
                latestMessage = last.text?.toString()?.trim().orEmpty()
            }
        }

        val content = when {
            latestMessage.isNotBlank() -> latestMessage
            bigText.isNotBlank() -> bigText
            rawText.isNotBlank() -> rawText
            subText.isNotBlank() -> subText
            else -> ""
        }

        if (content.isBlank() && rawTitle.isBlank()) return

        val appLabel = resolveAppLabel(pkg)
        val friendlyApp = NotificationBridgeRepository.friendlyAppName(pkg, appLabel)

        val quickActions = mutableListOf<BridgedNotificationAction>()
        val quickActionHandles = mutableMapOf<Int, NotificationCompat.Action>()

        allActions.forEachIndexed { idx, act ->
            val actTitle = act.title?.toString()?.trim().orEmpty().ifBlank { "Acción ${idx + 1}" }
            val hasRemoteInput = act.remoteInputs?.any { !it.resultKey.isNullOrBlank() } == true
            if (act === replyAction) {
                quickActions += BridgedNotificationAction(actionIndex = idx, title = actTitle, isReply = true)
            } else if (!hasRemoteInput && act.actionIntent != null && idx < standardActions.size) {
                quickActions += BridgedNotificationAction(actionIndex = idx, title = actTitle, isReply = false)
                quickActionHandles[idx] = act
            }
        }

        val combinedForUrl = (listOf(content) + threadLines).joinToString(" ")
        val urls = NotificationBridgeRepository.extractUrls(combinedForUrl)
        val isOtp = NotificationBridgeRepository.isSensitiveOtpMessage("$rawTitle $content")
        val traits = runCatching { store.readLearnedTraits() }.getOrDefault(emptyList())
        val suggestions = NotificationBridgeRepository.buildContextualSuggestions(
            appName = friendlyApp,
            isWhatsApp = isWhatsApp,
            sender = sender.ifBlank { conversationTitle.ifBlank { rawTitle } },
            content = content,
            urls = urls,
            canReply = replyAction != null,
            quickActions = quickActions,
            learnedTraits = traits,
            packageName = pkg,
        )

        val stableId = "n_${Integer.toHexString(sbn.key.hashCode())}"
        val bridged = BridgedNotification(
            id = stableId,
            sbnKey = sbn.key,
            packageName = pkg,
            appName = friendlyApp,
            isWhatsApp = isWhatsApp,
            isMessaging = messagingStyle != null || replyAction != null || isKnownMessaging,
            sender = sender.ifBlank { rawTitle.ifBlank { friendlyApp } },
            conversationTitle = conversationTitle,
            title = rawTitle,
            content = content.ifBlank { rawTitle },
            threadLines = threadLines,
            extractedUrls = urls,
            canReply = replyAction != null,
            quickActions = quickActions.filterNot { it.isReply },
            hasContentIntent = notification.contentIntent != null,
            timestampMs = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
            isReadByMur = false,
            isSensitiveOtp = isOtp,
            suggestedActions = suggestions,
        )

        if (isWhatsApp && NotificationBridgeRepository.isWhatsAppNoiseOrSummary(
                isSummary = isSummary,
                title = rawTitle,
                content = content,
                hasMessagingStyle = messagingStyle != null,
                hasReplyAction = replyAction != null,
                isOngoing = isOngoing,
            )
        ) {
            return
        }

        NotificationBridgeRepository.publishFromListener(
            notification = bridged,
            handles = NotificationRuntimeHandles(
                sbnKey = sbn.key,
                replyAction = replyAction,
                quickActions = quickActionHandles,
                contentIntent = notification.contentIntent,
            ),
            isSummary = isSummary,
            emitIncomingEvent = emitIncomingEvent,
        )
    }

    private fun resolveAppLabel(packageName: String): String {
        return runCatching {
            val pm = applicationContext.packageManager
            val info = pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            pm.getApplicationLabel(info).toString()
        }.getOrElse {
            runCatching {
                val pm = applicationContext.packageManager
                @Suppress("DEPRECATION")
                val info = pm.getApplicationInfo(packageName, 0)
                pm.getApplicationLabel(info).toString()
            }.getOrDefault("")
        }
    }

    override fun onBind(intent: Intent?): android.os.IBinder? {
        Log.d(TAG, "MurNotificationListenerService bound by system")
        return super.onBind(intent)
    }
}
