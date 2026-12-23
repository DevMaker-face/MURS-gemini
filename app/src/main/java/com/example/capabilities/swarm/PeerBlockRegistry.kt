package com.example.capabilities.swarm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class SwarmBlocksFile(
    val blocks: List<PeerBlock> = emptyList(),
)

/**
 * Registro local y privado de MUR bloqueados. Un bloqueo puede ser manual o
 * automático (conducta ofensiva/peligrosa). Los mensajes del bloqueado no se
 * procesan: se guardan solo vistas previas mínimas en cuarentena local.
 */
class PeerBlockRegistry(
    private val storageDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val file = File(storageDir, "blocks.json")
    private val lock = Any()

    private val _blocks = MutableStateFlow(load())
    val blocks: StateFlow<List<PeerBlock>> = _blocks.asStateFlow()

    fun list(): List<PeerBlock> = synchronized(lock) {
        purgeExpiredLocked()
        _blocks.value
    }

    fun findBlock(peerId: String): PeerBlock? = synchronized(lock) {
        purgeExpiredLocked()
        _blocks.value.firstOrNull { it.peerId.equals(peerId.trim(), ignoreCase = true) }
    }

    fun isBlocked(peerId: String, fingerprint: String? = null): Boolean = synchronized(lock) {
        purgeExpiredLocked()
        val id = peerId.trim()
        val fp = fingerprint?.trim().orEmpty()
        _blocks.value.any { block ->
            block.peerId.equals(id, ignoreCase = true) ||
                (fp.isNotEmpty() && block.fingerprint.isNotBlank() && block.fingerprint == fp)
        }
    }

    fun block(
        peerId: String,
        fingerprint: String = "",
        category: SwarmBlockCategory = SwarmBlockCategory.OTHER,
        reason: String = "",
        autoBlocked: Boolean = false,
        evidenceHash: String? = null,
        ttlMs: Long? = null,
    ): PeerBlock = synchronized(lock) {
        purgeExpiredLocked()
        val id = peerId.trim()
        if (id.isEmpty()) throw SwarmProtocolException("peerId vacío")
        val now = clockMs()
        val expiresAt = ttlMs?.takeIf { it > 0 }?.let { now + it.coerceAtMost(30L * 24 * 60 * 60 * 1000) }
        val current = _blocks.value
        val existing = current.firstOrNull { it.peerId.equals(id, ignoreCase = true) }
        val entry = PeerBlock(
            peerId = id,
            fingerprint = fingerprint.trim().take(64),
            category = category,
            reason = sanitizeReason(reason),
            evidenceHash = evidenceHash?.take(64),
            autoBlocked = autoBlocked,
            createdAtMs = now,
            expiresAtMs = expiresAt,
            quarantineCount = existing?.quarantineCount ?: 0,
            quarantinePreviews = existing?.quarantinePreviews.orEmpty(),
        )
        val next = current.filterNot { it.peerId.equals(id, ignoreCase = true) } + entry
        commit(next)
        entry
    }

    fun unblock(peerId: String): Boolean = synchronized(lock) {
        val current = _blocks.value
        val next = current.filterNot { it.peerId.equals(peerId.trim(), ignoreCase = true) }
        if (next.size == current.size) return false
        commit(next)
        true
    }

    /** Añade una vista previa acotada y sanitizada del mensaje en cuarentena. */
    fun addQuarantine(peerId: String, preview: String): PeerBlock? = synchronized(lock) {
        purgeExpiredLocked()
        val current = _blocks.value
        val existing = current.firstOrNull { it.peerId.equals(peerId.trim(), ignoreCase = true) } ?: return null
        val clean = preview
            .replace(Regex("[\\p{Cntrl}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(200)
        val updated = existing.copy(
            quarantineCount = existing.quarantineCount + 1,
            quarantinePreviews = (existing.quarantinePreviews + clean).takeLast(3),
        )
        commit(current.map { if (it.peerId.equals(existing.peerId, ignoreCase = true)) updated else it })
        updated
    }

    private fun purgeExpiredLocked() {
        val now = clockMs()
        val current = _blocks.value
        val next = current.filter { it.expiresAtMs == null || it.expiresAtMs > now }
        if (next.size != current.size) commit(next)
    }

    private fun commit(next: List<PeerBlock>) {
        _blocks.value = next
        persist(next)
    }

    private fun load(): List<PeerBlock> {
        if (!file.exists()) return emptyList()
        val parsed = runCatching {
            json.decodeFromString<SwarmBlocksFile>(file.readText())
        }.getOrNull() ?: return emptyList()
        val now = clockMs()
        return parsed.blocks.filter { it.peerId.isNotBlank() && (it.expiresAtMs == null || it.expiresAtMs > now) }
    }

    private fun persist(list: List<PeerBlock>) {
        runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            com.example.capabilities.config.AtomicFileStore.writeTextAtomic(
                file,
                json.encodeToString(SwarmBlocksFile(blocks = list)),
            )
        }
    }

    companion object {
        fun sanitizeReason(raw: String): String = raw
            .replace(Regex("[\\p{Cntrl}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(200)
    }
}
