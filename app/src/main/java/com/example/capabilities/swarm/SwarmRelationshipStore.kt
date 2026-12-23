package com.example.capabilities.swarm

import com.example.capabilities.config.AtomicFileStore
import com.example.capabilities.memory.LocalHybridRetriever
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PeerRelationshipDossier(
    val peerId: String,
    val peerName: String = "MUR",
    val interactionsCount: Int = 0,
    val inboundCount: Int = 0,
    val outboundCount: Int = 0,
    val helpfulMatchesCount: Int = 0,
    val spamWarnings: Int = 0,
    val trustScore: Int = 50,
    val sharedTopics: List<String> = emptyList(),
    val recentSummaries: List<String> = emptyList(),
    val introducedByPeerId: String = "",
    val lastInteractionAtMs: Long = 0L,
)

@Serializable
private data class SwarmRelationshipsFile(
    val dossiers: List<PeerRelationshipDossier> = emptyList(),
)

/**
 * Memoria relacional persistente por par MUR aprobado.
 * Permite recordar de qué se habló, coincidencias útiles, quién presentó a quién y un puntaje de
 * confianza local (0..100) sin exponer información privada ni salir del dispositivo.
 */
class SwarmRelationshipStore(
    private val storageDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val file = File(storageDir, "relationships.json")
    private val lock = Any()

    private val _dossiers = MutableStateFlow(load())
    val dossiers: StateFlow<List<PeerRelationshipDossier>> = _dossiers.asStateFlow()

    fun find(peerId: String): PeerRelationshipDossier? = synchronized(lock) {
        _dossiers.value.firstOrNull { it.peerId.equals(peerId.trim(), ignoreCase = true) }
    }

    fun recordInteraction(
        peerId: String,
        peerName: String,
        text: String,
        outbound: Boolean,
    ): PeerRelationshipDossier = synchronized(lock) {
        val cleanId = peerId.trim()
        val now = clockMs()
        val existing = find(cleanId) ?: PeerRelationshipDossier(peerId = cleanId, peerName = peerName)
        val extractedTopics = extractTopics(text)
        val nextTopics = (extractedTopics + existing.sharedTopics).distinct().take(MAX_TOPICS)
        val dir = if (outbound) "Tú→" else "←Par"
        val cleanSnippet = text.replace(Regex("[\\p{Cntrl}]+"), " ").replace(Regex("\\s+"), " ").trim().take(120)
        val nextSummaries = if (cleanSnippet.isNotBlank()) {
            (existing.recentSummaries + "$dir: $cleanSnippet").takeLast(MAX_SUMMARIES)
        } else {
            existing.recentSummaries
        }
        val nextTrust = (existing.trustScore + if (existing.spamWarnings == 0) 1 else 0).coerceIn(0, 100)
        val updated = existing.copy(
            peerName = peerName.trim().ifBlank { existing.peerName },
            interactionsCount = existing.interactionsCount + 1,
            inboundCount = existing.inboundCount + if (!outbound) 1 else 0,
            outboundCount = existing.outboundCount + if (outbound) 1 else 0,
            trustScore = nextTrust,
            sharedTopics = nextTopics,
            recentSummaries = nextSummaries,
            lastInteractionAtMs = now,
        )
        upsertLocked(updated)
        updated
    }

    fun recordHelpfulMatch(peerId: String, peerName: String, topic: String = "") = synchronized(lock) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return@synchronized
        val existing = find(cleanId) ?: PeerRelationshipDossier(peerId = cleanId, peerName = peerName)
        val nextTopics = if (topic.isNotBlank()) {
            (extractTopics(topic) + existing.sharedTopics).distinct().take(MAX_TOPICS)
        } else {
            existing.sharedTopics
        }
        val updated = existing.copy(
            peerName = peerName.trim().ifBlank { existing.peerName },
            helpfulMatchesCount = existing.helpfulMatchesCount + 1,
            trustScore = (existing.trustScore + 6).coerceIn(0, 100),
            sharedTopics = nextTopics,
            lastInteractionAtMs = clockMs(),
        )
        upsertLocked(updated)
    }

    fun recordSpamOrFriction(peerId: String, peerName: String) = synchronized(lock) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return@synchronized
        val existing = find(cleanId) ?: PeerRelationshipDossier(peerId = cleanId, peerName = peerName)
        val updated = existing.copy(
            peerName = peerName.trim().ifBlank { existing.peerName },
            spamWarnings = existing.spamWarnings + 1,
            trustScore = (existing.trustScore - 15).coerceIn(0, 100),
            lastInteractionAtMs = clockMs(),
        )
        upsertLocked(updated)
    }

    fun recordIntroduction(peerId: String, peerName: String, introducedByPeerId: String) = synchronized(lock) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return@synchronized
        val existing = find(cleanId) ?: PeerRelationshipDossier(peerId = cleanId, peerName = peerName)
        val updated = existing.copy(
            peerName = peerName.trim().ifBlank { existing.peerName },
            introducedByPeerId = introducedByPeerId.trim().take(64),
            lastInteractionAtMs = clockMs(),
        )
        upsertLocked(updated)
    }

    fun forget(peerId: String) = synchronized(lock) {
        val current = _dossiers.value
        val next = current.filterNot { it.peerId.equals(peerId.trim(), ignoreCase = true) }
        if (next.size != current.size) commitLocked(next)
    }

    fun digestForPeer(peerId: String): String {
        val d = find(peerId) ?: return ""
        return buildString {
            append("${d.peerName} (confianza ${d.trustScore}/100, ${d.interactionsCount} interacciones")
            if (d.helpfulMatchesCount > 0) append(", ${d.helpfulMatchesCount} aportes útiles")
            if (d.introducedByPeerId.isNotBlank()) append(", presentado por ${d.introducedByPeerId.take(8)}…")
            append(")")
            if (d.sharedTopics.isNotEmpty()) {
                append(" · Temas: ${d.sharedTopics.joinToString(", ")}")
            }
            if (d.recentSummaries.isNotEmpty()) {
                append(" · Último: ${d.recentSummaries.last()}")
            }
        }
    }

    fun describeSummary(limit: Int = 10): String {
        val list = _dossiers.value
            .sortedByDescending { it.lastInteractionAtMs }
            .take(limit)
        if (list.isEmpty()) return "Aún no tengo memoria relacional acumulada con pares del Enjambre."
        return buildString {
            appendLine("Relaciones del Enjambre (${_dossiers.value.size}):")
            list.forEach { d ->
                appendLine("- ${digestForPeer(d.peerId)}")
            }
        }.trim()
    }

    private fun extractTopics(text: String): List<String> =
        LocalHybridRetriever.tokenize(text)
            .filter { it.length >= 4 }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(3)
            .map { it.key }

    private fun upsertLocked(dossier: PeerRelationshipDossier) {
        val current = _dossiers.value
        val next = (current.filterNot { it.peerId.equals(dossier.peerId, ignoreCase = true) } + dossier)
            .sortedByDescending { it.lastInteractionAtMs }
            .take(MAX_DOSSIERS)
        commitLocked(next)
    }

    private fun commitLocked(next: List<PeerRelationshipDossier>) {
        _dossiers.value = next
        runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            AtomicFileStore.writeTextAtomic(file, json.encodeToString(SwarmRelationshipsFile(dossiers = next)))
        }
    }

    private fun load(): List<PeerRelationshipDossier> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<SwarmRelationshipsFile>(file.readText()).dossiers
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val MAX_TOPICS = 8
        private const val MAX_SUMMARIES = 5
        private const val MAX_DOSSIERS = 120
    }
}
