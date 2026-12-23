package com.example.capabilities.swarm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

sealed class SwarmPeerUpsert {
    data class NewPending(val record: SwarmPeerRecord) : SwarmPeerUpsert()
    data class Known(val record: SwarmPeerRecord) : SwarmPeerUpsert()
    data class IdentityChanged(
        val existing: SwarmPeerRecord,
        val attemptedFingerprint: String,
    ) : SwarmPeerUpsert()
    data class Invalid(val reason: String) : SwarmPeerUpsert()
}

@Serializable
private data class SwarmPeersFile(
    val records: List<SwarmPeerRecord> = emptyList(),
)

/**
 * Registro local de pares MUR conocidos (TOFU + aprobación explícita por SAS).
 * Persistente en `filesDir/swarm/peers.json`; nunca sale del dispositivo.
 */
class SwarmPeerRegistry(
    private val storageDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val file = File(storageDir, "peers.json")
    private val lock = Any()

    private val _records = MutableStateFlow(load())
    val records: StateFlow<List<SwarmPeerRecord>> = _records.asStateFlow()

    fun find(peerId: String): SwarmPeerRecord? {
        val id = peerId.trim()
        if (id.isEmpty()) return null
        return _records.value.firstOrNull { it.card.peerId.equals(id, ignoreCase = true) }
    }

    fun approved(peerId: String): Boolean =
        find(peerId)?.status == SwarmPeerStatus.APPROVED

    /**
     * Registra un par visto por descubrimiento o handshake. Si un `peerId`
     * conocido aparece con claves/huella distintas se rechaza como cambio de
     * identidad (posible suplantación) y se deja el registro intacto.
     */
    fun upsertSeen(
        card: SwarmPeerCard,
        host: String? = null,
        port: Int? = null,
        bluetoothAddress: String? = null,
        relayUrl: String? = null,
        remoteUid: String? = null,
    ): SwarmPeerUpsert {
        try {
            SwarmHandshake.validateCard(card)
        } catch (e: SwarmProtocolException) {
            return SwarmPeerUpsert.Invalid(e.message ?: "Tarjeta inválida")
        }
        val cleanHost = host?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 }
        val cleanPort = port?.takeIf { it in 1..65535 }
        val cleanBt = bluetoothAddress?.trim()?.takeIf { it.isNotEmpty() && it.length <= 32 }
        val cleanRelay = relayUrl?.trim()?.takeIf { it.isNotEmpty() && it.length <= 256 }
        val cleanUid = remoteUid?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 }
        return synchronized(lock) {
            val now = clockMs()
            val current = _records.value
            val existing = current.firstOrNull { it.card.peerId.equals(card.peerId, ignoreCase = true) }
            if (existing == null) {
                val record = SwarmPeerRecord(
                    card = card,
                    status = SwarmPeerStatus.PENDING,
                    firstSeenAtMs = now,
                    lastSeenAtMs = now,
                    lastHost = cleanHost,
                    lastPort = cleanPort,
                    lastBluetoothAddress = cleanBt,
                    lastRelayUrl = cleanRelay,
                    lastRemoteUid = cleanUid,
                )
                val next = current + record
                commit(next)
                SwarmPeerUpsert.NewPending(record)
            } else {
                if (existing.card.fingerprint != card.fingerprint ||
                    existing.card.sigPublicKey != card.sigPublicKey ||
                    existing.card.kaPublicKey != card.kaPublicKey
                ) {
                    SwarmPeerUpsert.IdentityChanged(existing, card.fingerprint)
                } else {
                    val nextHost = cleanHost ?: existing.lastHost
                    val nextPort = cleanPort ?: existing.lastPort
                    val nextBt = cleanBt ?: existing.lastBluetoothAddress
                    val nextRelay = cleanRelay ?: existing.lastRelayUrl
                    val nextUid = cleanUid ?: existing.lastRemoteUid
                    val metadataChanged = existing.card != card ||
                        existing.lastHost != nextHost ||
                        existing.lastPort != nextPort ||
                        existing.lastBluetoothAddress != nextBt ||
                        existing.lastRelayUrl != nextRelay ||
                        existing.lastRemoteUid != nextUid
                    val seenStale = now - existing.lastSeenAtMs >= 60_000L
                    if (!metadataChanged && !seenStale) {
                        SwarmPeerUpsert.Known(existing)
                    } else {
                        val updated = existing.copy(
                            // Mismo material de claves: se acepta el nombre público actualizado.
                            card = card,
                            lastSeenAtMs = if (seenStale) maxOf(existing.lastSeenAtMs, now) else existing.lastSeenAtMs,
                            lastHost = nextHost,
                            lastPort = nextPort,
                            lastBluetoothAddress = nextBt,
                            lastRelayUrl = nextRelay,
                            lastRemoteUid = nextUid,
                        )
                        if (updated != existing) {
                            commit(current.map { if (it.card.peerId.equals(card.peerId, ignoreCase = true)) updated else it })
                        }
                        SwarmPeerUpsert.Known(updated)
                    }
                }
            }
        }
    }

    fun approve(peerId: String): Boolean = synchronized(lock) {
        val current = _records.value
        val now = clockMs()
        var changed = false
        val next = current.map { rec ->
            if (!rec.card.peerId.equals(peerId.trim(), ignoreCase = true)) {
                rec
            } else {
                changed = true
                rec.copy(
                    status = SwarmPeerStatus.APPROVED,
                    approvedAtMs = now,
                    revokedAtMs = null,
                )
            }
        }
        if (changed) commit(next)
        changed
    }

    fun revoke(peerId: String): Boolean = synchronized(lock) {
        val current = _records.value
        val now = clockMs()
        var changed = false
        val next = current.map { rec ->
            if (!rec.card.peerId.equals(peerId.trim(), ignoreCase = true)) {
                rec
            } else {
                changed = true
                rec.copy(
                    status = SwarmPeerStatus.REVOKED,
                    revokedAtMs = now,
                )
            }
        }
        if (changed) commit(next)
        changed
    }

    fun forget(peerId: String): Boolean = synchronized(lock) {
        val current = _records.value
        val next = current.filterNot { it.card.peerId.equals(peerId.trim(), ignoreCase = true) }
        if (next.size == current.size) return false
        commit(next)
        true
    }

    fun setAlias(peerId: String, alias: String?): Boolean = synchronized(lock) {
        val clean = sanitizeAlias(alias)
        val current = _records.value
        var changed = false
        val next = current.map { rec ->
            if (!rec.card.peerId.equals(peerId.trim(), ignoreCase = true)) {
                rec
            } else {
                if (rec.alias == clean) rec else {
                    changed = true
                    rec.copy(alias = clean)
                }
            }
        }
        if (changed) commit(next)
        changed
    }

    private fun commit(next: List<SwarmPeerRecord>) {
        _records.value = next
        persist(next)
    }

    private fun load(): List<SwarmPeerRecord> {
        if (!file.exists()) return emptyList()
        val parsed = runCatching {
            json.decodeFromString<SwarmPeersFile>(file.readText())
        }.getOrNull() ?: return emptyList()
        return parsed.records.filter { rec ->
            runCatching { SwarmHandshake.validateCard(rec.card) }.isSuccess
        }
    }

    private fun persist(list: List<SwarmPeerRecord>) {
        runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            com.example.capabilities.config.AtomicFileStore.writeTextAtomic(
                file,
                json.encodeToString(SwarmPeersFile(records = list)),
            )
        }
    }

    companion object {
        fun sanitizeAlias(raw: String?): String? {
            val clean = raw
                ?.replace(Regex("[\\p{Cntrl}]+"), " ")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.take(SWARM_MAX_DISPLAY_NAME)
                .orEmpty()
            return clean.ifEmpty { null }
        }
    }
}
