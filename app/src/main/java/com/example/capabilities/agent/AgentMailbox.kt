package com.example.capabilities.agent

import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "AgentMailbox"
private const val MAX_MESSAGES = 120
const val MAILBOX_RECIPIENT_MUR = "mur"
const val MAILBOX_RECIPIENT_SUPERVISOR = "supervisor"

@Serializable
enum class AgentMessageType(val id: String, val labelEs: String) {
    TASK("task", "Encargo"),
    QUESTION("question", "Consulta"),
    REPORT("report", "Reporte"),
    ERROR("error", "Error"),
    REVIEW_REQUEST("review_request", "Revisión"),
    HANDOFF("handoff", "Traspaso"),
    WAKE_SIGNAL("wake_signal", "Despertar"),
    SLEEP_CONSOLIDATION("sleep_consolidation", "Consolidación");

    companion object {
        fun fromId(raw: String): AgentMessageType = entries.firstOrNull {
            it.id.equals(raw.trim(), ignoreCase = true)
        } ?: REPORT
    }
}

@Serializable
enum class AgentMessageStatus(val id: String, val labelEs: String) {
    PENDING("pending", "Pendiente"),
    DELIVERED("delivered", "Entregado"),
    PROCESSED("processed", "Procesado"),
    DEAD_LETTER("dead_letter", "Cuarentena");
}

@Serializable
data class AgentMessage(
    val id: String,
    val missionId: String,
    val fromId: String,
    val toId: String,
    val type: AgentMessageType,
    val payload: String,
    val evidence: List<String> = emptyList(),
    val replyToId: String? = null,
    val status: AgentMessageStatus = AgentMessageStatus.PENDING,
    val createdAtMs: Long = System.currentTimeMillis(),
    val deliveredAtMs: Long? = null,
    val processedAtMs: Long? = null,
)

@Serializable
private data class MailboxWrapper(
    val messages: List<AgentMessage> = emptyList(),
)

/**
 * Buzón persistente y atómico para comunicación asíncrona entre agentes, sub-agentes,
 * supervisor y MUR. Cada mensaje emitido dispara [incoming] para despertar únicamente
 * al receptor correspondiente (sin polling continuo ni acoplamiento directo).
 */
class AgentMailbox(
    private val storageDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val storageFile = File(storageDir, "agent_mailbox.json")
    private val lock = Any()
    private val seq = AtomicInteger(0)

    private val _messages = MutableStateFlow(loadFromDisk())
    val messages: StateFlow<List<AgentMessage>> = _messages.asStateFlow()

    private val _incoming = MutableSharedFlow<AgentMessage>(extraBufferCapacity = 64)
    val incoming: SharedFlow<AgentMessage> = _incoming.asSharedFlow()

    fun send(
        missionId: String,
        fromId: String,
        toId: String,
        type: AgentMessageType,
        payload: String,
        evidence: List<String> = emptyList(),
        replyToId: String? = null,
    ): AgentMessage {
        val now = clockMs()
        val msg = AgentMessage(
            id = "msg_${java.lang.Long.toString(now and 0xFFFFF, 36)}_${seq.incrementAndGet()}",
            missionId = missionId.ifBlank { "default" },
            fromId = fromId.trim().ifBlank { "unknown" },
            toId = toId.trim().ifBlank { MAILBOX_RECIPIENT_MUR },
            type = type,
            payload = payload.trim().take(4_000),
            evidence = evidence.map { it.trim().take(300) }.filter { it.isNotEmpty() }.take(12),
            replyToId = replyToId,
            status = AgentMessageStatus.PENDING,
            createdAtMs = now,
        )
        _messages.update { current -> (current + msg).takeLast(MAX_MESSAGES) }
        persist()
        _incoming.tryEmit(msg)
        return msg
    }

    fun pendingFor(recipientId: String): List<AgentMessage> =
        _messages.value.filter {
            it.toId.equals(recipientId.trim(), ignoreCase = true) &&
                it.status == AgentMessageStatus.PENDING
        }

    fun allPending(): List<AgentMessage> =
        _messages.value.filter { it.status == AgentMessageStatus.PENDING }

    fun markDelivered(messageId: String): AgentMessage? = updateStatus(messageId, AgentMessageStatus.DELIVERED)

    fun markProcessed(messageId: String): AgentMessage? = updateStatus(messageId, AgentMessageStatus.PROCESSED)

    fun markDeadLetter(messageId: String): AgentMessage? = updateStatus(messageId, AgentMessageStatus.DEAD_LETTER)

    fun conversationFor(missionId: String, limit: Int = 20): List<AgentMessage> =
        _messages.value.filter { it.missionId == missionId }.takeLast(limit)

    fun messagesForAgent(agentId: String, limit: Int = 12): List<AgentMessage> =
        _messages.value.filter {
            it.toId.equals(agentId, ignoreCase = true) || it.fromId.equals(agentId, ignoreCase = true)
        }.takeLast(limit)

    fun unreadReportsForMur(limit: Int = 10): List<AgentMessage> =
        _messages.value.filter {
            it.toId.equals(MAILBOX_RECIPIENT_MUR, ignoreCase = true) &&
                it.status != AgentMessageStatus.PROCESSED &&
                it.status != AgentMessageStatus.DEAD_LETTER
        }.takeLast(limit)

    fun formatDigest(missionId: String? = null, limit: Int = 12): String {
        val list = if (missionId.isNullOrBlank()) {
            _messages.value.takeLast(limit)
        } else {
            conversationFor(missionId, limit)
        }
        if (list.isEmpty()) return "Buzón vacío: todavía no hay mensajes entre agentes."
        return buildString {
            appendLine("Buzón de agentes (${list.size}):")
            list.forEach { m ->
                val ev = if (m.evidence.isNotEmpty()) " [evidencia: ${m.evidence.size}]" else ""
                appendLine("- [${m.status.labelEs}] ${m.fromId} → ${m.toId} (${m.type.labelEs}): ${m.payload.lineSequence().firstOrNull().orEmpty().take(120)}$ev")
            }
        }.trim()
    }

    fun clearProcessed() {
        _messages.update { current ->
            current.filter { it.status == AgentMessageStatus.PENDING || it.status == AgentMessageStatus.DELIVERED }
        }
        persist()
    }

    fun pruneProcessed(maxKept: Int, maxProcessedAgeMs: Long): Int {
        val now = clockMs()
        var removed = 0
        _messages.update { current ->
            val active = current.filter {
                it.status == AgentMessageStatus.PENDING || it.status == AgentMessageStatus.DELIVERED
            }
            val done = current.filter {
                it.status == AgentMessageStatus.PROCESSED || it.status == AgentMessageStatus.DEAD_LETTER
            }
            val freshDone = done.filter { msg ->
                if (maxProcessedAgeMs == 0L) false
                else {
                    val ts = msg.processedAtMs ?: msg.createdAtMs
                    (now - ts) < maxProcessedAgeMs
                }
            }
            val roomForDone = (maxKept - active.size).coerceAtLeast(0)
            val keptDone = freshDone.takeLast(roomForDone)
            val keptIds = (active + keptDone).mapTo(HashSet()) { it.id }
            val result = current.filter { it.id in keptIds }
            removed = current.size - result.size
            result
        }
        if (removed > 0) persist()
        return removed
    }

    private fun updateStatus(messageId: String, status: AgentMessageStatus): AgentMessage? {
        val now = clockMs()
        var updated: AgentMessage? = null
        _messages.update { list ->
            list.map { m ->
                if (m.id == messageId) {
                    val next = m.copy(
                        status = status,
                        deliveredAtMs = if (status == AgentMessageStatus.DELIVERED || status == AgentMessageStatus.PROCESSED) {
                            m.deliveredAtMs ?: now
                        } else m.deliveredAtMs,
                        processedAtMs = if (status == AgentMessageStatus.PROCESSED || status == AgentMessageStatus.DEAD_LETTER) {
                            now
                        } else m.processedAtMs,
                    )
                    updated = next
                    next
                } else m
            }
        }
        if (updated != null) persist()
        return updated
    }

    private fun persist() {
        synchronized(lock) {
            runCatching {
                storageDir.mkdirs()
                val tmpFile = File(storageDir, "agent_mailbox.json.tmp")
                val payload = json.encodeToString(MailboxWrapper(_messages.value.takeLast(MAX_MESSAGES)))
                tmpFile.writeText(payload)
                if (!tmpFile.renameTo(storageFile)) {
                    storageFile.writeText(payload)
                    tmpFile.delete()
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to persist mailbox", err)
            }
        }
    }

    private fun loadFromDisk(): List<AgentMessage> {
        if (!storageFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<MailboxWrapper>(storageFile.readText()).messages
        }.getOrDefault(emptyList())
    }
}
