package com.example.capabilities.swarm

import com.example.capabilities.config.AtomicFileStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
enum class SwarmOutboxKind {
    CHAT,
    NETWORKING_PACKET,
}

@Serializable
data class SwarmQueuedItem(
    val id: String = UUID.randomUUID().toString().take(12),
    val peerId: String,
    val kind: SwarmOutboxKind,
    val payload: String,
    val dedupKey: String = "",
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val attempts: Int = 0,
)

@Serializable
private data class SwarmOutboxFile(
    val items: List<SwarmQueuedItem> = emptyList(),
)

/**
 * Cola persistente asíncrona (at-least-once con deduplicación y TTL) para paquetes y mensajes
 * dirigidos a pares MUR aprobados que no están conectados en ese momento.
 * Al reconectarse el par en [SwarmHub], los elementos pendientes se drenan automáticamente.
 */
class SwarmOutboxStore(
    private val storageDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val file = File(storageDir, "peer_outbox.json")
    private val lock = Any()

    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<SwarmQueuedItem>> = _items.asStateFlow()

    fun enqueue(
        peerId: String,
        kind: SwarmOutboxKind,
        payload: String,
        dedupKey: String = "",
        ttlMs: Long = DEFAULT_TTL_MS,
    ): SwarmQueuedItem = synchronized(lock) {
        val now = clockMs()
        val cleanPeer = peerId.trim()
        val cleanDedup = dedupKey.trim().take(96)
        val active = pruneLocked(now)
        val filtered = if (cleanDedup.isNotEmpty()) {
            active.filterNot {
                it.peerId.equals(cleanPeer, ignoreCase = true) &&
                    it.kind == kind &&
                    it.dedupKey == cleanDedup
            }
        } else {
            active
        }
        val entry = SwarmQueuedItem(
            id = UUID.randomUUID().toString().take(12),
            peerId = cleanPeer,
            kind = kind,
            payload = payload,
            dedupKey = cleanDedup,
            createdAtMs = now,
            expiresAtMs = now + ttlMs.coerceIn(60_000L, MAX_TTL_MS),
        )
        val next = (filtered + entry).takeLast(MAX_QUEUED_ITEMS)
        commitLocked(next)
        entry
    }

    fun pendingForPeer(peerId: String): List<SwarmQueuedItem> = synchronized(lock) {
        val now = clockMs()
        val active = pruneLocked(now)
        if (active.size != _items.value.size) commitLocked(active)
        active.filter { it.peerId.equals(peerId.trim(), ignoreCase = true) }
    }

    fun markDelivered(id: String) = synchronized(lock) {
        val current = _items.value
        val next = current.filterNot { it.id == id }
        if (next.size != current.size) commitLocked(next)
    }

    fun markAttemptFailed(id: String) = synchronized(lock) {
        val current = _items.value
        val next = current.mapNotNull { item ->
            if (item.id != id) {
                item
            } else {
                val nextAttempts = item.attempts + 1
                if (nextAttempts >= MAX_ATTEMPTS) null else item.copy(attempts = nextAttempts)
            }
        }
        if (next != current) commitLocked(next)
    }

    fun removeForPeer(peerId: String) = synchronized(lock) {
        val current = _items.value
        val next = current.filterNot { it.peerId.equals(peerId.trim(), ignoreCase = true) }
        if (next.size != current.size) commitLocked(next)
    }

    fun count(): Int = synchronized(lock) {
        val active = pruneLocked(clockMs())
        if (active.size != _items.value.size) commitLocked(active)
        active.size
    }

    private fun pruneLocked(nowMs: Long): List<SwarmQueuedItem> =
        _items.value.filter { it.expiresAtMs > nowMs && it.attempts < MAX_ATTEMPTS }

    private fun commitLocked(next: List<SwarmQueuedItem>) {
        _items.value = next
        runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            AtomicFileStore.writeTextAtomic(file, json.encodeToString(SwarmOutboxFile(items = next)))
        }
    }

    private fun load(): List<SwarmQueuedItem> {
        if (!file.exists()) return emptyList()
        val parsed = runCatching {
            json.decodeFromString<SwarmOutboxFile>(file.readText())
        }.getOrNull() ?: return emptyList()
        val now = clockMs()
        return parsed.items.filter { it.peerId.isNotBlank() && it.expiresAtMs > now && it.attempts < MAX_ATTEMPTS }
            .takeLast(MAX_QUEUED_ITEMS)
    }

    companion object {
        const val DEFAULT_TTL_MS = 14L * 24L * 60L * 60L * 1000L
        const val MAX_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        const val MAX_QUEUED_ITEMS = 80
        const val MAX_ATTEMPTS = 6
    }
}
