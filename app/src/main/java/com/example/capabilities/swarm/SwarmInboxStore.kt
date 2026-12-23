package com.example.capabilities.swarm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
private data class SwarmInboxFile(
    val messages: List<SwarmInboxMessage> = emptyList(),
)

/**
 * Bandeja local acotada de mensajes recibidos de pares aprobados que superaron
 * el filtro de conducta. En la Fase 1 se muestra en la hoja Enjambre; la Fase 2
 * la conectará a canales y al turno de MUR.
 */
class SwarmInboxStore(
    private val storageDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val file = File(storageDir, "inbox.json")
    private val lock = Any()

    private val _messages = MutableStateFlow(load())
    val messages: StateFlow<List<SwarmInboxMessage>> = _messages.asStateFlow()

    fun add(
        peerId: String,
        peerName: String,
        text: String,
        safetyLabel: String = "OK",
    ): SwarmInboxMessage = synchronized(lock) {
        val cleanText = sanitizeText(text)
        val cleanLabel = safetyLabel
            .replace(Regex("[\\p{Cntrl}]+"), " ")
            .trim()
            .take(60)
            .ifBlank { "OK" }
        val msg = SwarmInboxMessage(
            id = UUID.randomUUID().toString(),
            peerId = peerId.trim(),
            peerName = peerName.trim().take(SWARM_MAX_DISPLAY_NAME),
            text = cleanText,
            receivedAtMs = clockMs(),
            safetyLabel = cleanLabel,
        )
        val next = (_messages.value + msg).takeLast(SWARM_MAX_INBOX)
        _messages.value = next
        persist(next)
        msg
    }

    fun clear() = synchronized(lock) {
        _messages.value = emptyList()
        persist(emptyList())
    }

    private fun sanitizeText(raw: String): String = raw
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]"), "")
        .trim()
        .take(2_000)

    private fun load(): List<SwarmInboxMessage> {
        if (!file.exists()) return emptyList()
        val parsed = runCatching {
            json.decodeFromString<SwarmInboxFile>(file.readText())
        }.getOrNull() ?: return emptyList()
        return parsed.messages.takeLast(SWARM_MAX_INBOX)
    }

    private fun persist(list: List<SwarmInboxMessage>) {
        runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            com.example.capabilities.config.AtomicFileStore.writeTextAtomic(
                file,
                json.encodeToString(SwarmInboxFile(messages = list)),
            )
        }
    }
}
