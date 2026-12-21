package com.example.capabilities.swarm

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyPair
import java.util.UUID

/** Identidad local del MUR (claves privadas solo en memoria/disco privado). */
data class SwarmOwnIdentity(
    val peerId: String,
    val displayName: String,
    val sigKeyPair: KeyPair,
    val kaKeyPair: KeyPair,
    val card: SwarmPeerCard,
)

@Serializable
private data class StoredSwarmIdentity(
    val v: Int = 1,
    val peerId: String,
    val displayName: String,
    val sigPrivateKey: String,
    val sigPublicKey: String,
    val kaPrivateKey: String,
    val kaPublicKey: String,
    val createdAtMs: Long = 0L,
)

/**
 * Identidad persistente de par para el enjambre MUR. Se guarda en el
 * almacenamiento privado de la app (`filesDir/swarm/identity.json`).
 *
 * Importante: el `peerId` es un UUID aleatorio, no derivado de hardware ni de
 * la identidad personal. El nombre público por defecto es `MUR-XXXX` aleatorio.
 */
class SwarmIdentityManager(
    private val storageDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val file = File(storageDir, "identity.json")
    private val lock = Any()
    private var cached: SwarmOwnIdentity? = null

    fun loadOrCreate(): SwarmOwnIdentity = synchronized(lock) {
        cached?.let { return it }
        val fromDisk = runCatching { readFromDisk() }.getOrNull()
        if (fromDisk != null) {
            cached = fromDisk
            return fromDisk
        }
        val created = createNew()
        persist(created)
        cached = created
        created
    }

    /** Cambia el nombre público propio (máx. 24 caracteres, sin controles). */
    fun rename(newDisplayName: String): SwarmOwnIdentity = synchronized(lock) {
        val current = loadOrCreate()
        val clean = sanitizeDisplayName(newDisplayName, current.peerId)
        val updated = rebuild(current, clean)
        persist(updated)
        cached = updated
        updated
    }

    private fun readFromDisk(): SwarmOwnIdentity? {
        if (!file.exists()) return null
        val stored = runCatching {
            json.decodeFromString<StoredSwarmIdentity>(file.readText())
        }.getOrNull() ?: return null
        if (stored.peerId.isBlank()) return null
        return runCatching {
            val sigPrivate = SwarmCrypto.decodeEcPrivateKey(stored.sigPrivateKey)
            val sigPublic = SwarmCrypto.decodeEcPublicKey(stored.sigPublicKey)
            val kaPrivate = SwarmCrypto.decodeEcPrivateKey(stored.kaPrivateKey)
            val kaPublic = SwarmCrypto.decodeEcPublicKey(stored.kaPublicKey)
            // Comprueba que las claves privadas correspondan a las públicas.
            val probe = "mur-swarm-key-check".toByteArray(Charsets.UTF_8)
            val sig = SwarmCrypto.sign(sigPrivate, probe)
            if (!SwarmCrypto.verify(sigPublic, probe, sig)) return null
            // ECDH con ambas claves debe funcionar (misma curva, sin excepción).
            SwarmCrypto.ecdh(kaPrivate, SwarmCrypto.decodeEcPublicKey(SwarmCrypto.encodePublicKey(kaPublic)))
            val displayName = sanitizeDisplayName(stored.displayName, stored.peerId)
            val sigKeyPair = KeyPair(sigPublic, sigPrivate)
            val kaKeyPair = KeyPair(kaPublic, kaPrivate)
            buildIdentity(stored.peerId, displayName, sigKeyPair, kaKeyPair)
        }.getOrNull()
    }

    private fun createNew(): SwarmOwnIdentity {
        val peerId = UUID.randomUUID().toString()
        val sigKeyPair = SwarmCrypto.generateEcKeyPair()
        val kaKeyPair = SwarmCrypto.generateEcKeyPair()
        return buildIdentity(peerId, defaultDisplayName(peerId), sigKeyPair, kaKeyPair)
    }

    private fun rebuild(identity: SwarmOwnIdentity, displayName: String): SwarmOwnIdentity =
        buildIdentity(identity.peerId, displayName, identity.sigKeyPair, identity.kaKeyPair)

    private fun buildIdentity(
        peerId: String,
        displayName: String,
        sigKeyPair: KeyPair,
        kaKeyPair: KeyPair,
    ): SwarmOwnIdentity {
        val sigPub = SwarmCrypto.encodePublicKey(sigKeyPair.public)
        val kaPub = SwarmCrypto.encodePublicKey(kaKeyPair.public)
        val card = SwarmPeerCard(
            v = SWARM_PROTOCOL_VERSION,
            peerId = peerId,
            displayName = displayName,
            sigPublicKey = sigPub,
            kaPublicKey = kaPub,
            fingerprint = SwarmCrypto.fingerprint(sigPub, kaPub),
            capabilities = listOf("lan", "chat"),
        )
        return SwarmOwnIdentity(
            peerId = peerId,
            displayName = displayName,
            sigKeyPair = sigKeyPair,
            kaKeyPair = kaKeyPair,
            card = card,
        )
    }

    private fun persist(identity: SwarmOwnIdentity) {
        runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            val stored = StoredSwarmIdentity(
                peerId = identity.peerId,
                displayName = identity.displayName,
                sigPrivateKey = SwarmCrypto.encodePrivateKey(identity.sigKeyPair.private),
                sigPublicKey = SwarmCrypto.encodePublicKey(identity.sigKeyPair.public),
                kaPrivateKey = SwarmCrypto.encodePrivateKey(identity.kaKeyPair.private),
                kaPublicKey = SwarmCrypto.encodePublicKey(identity.kaKeyPair.public),
                createdAtMs = clockMs(),
            )
            file.writeText(json.encodeToString(stored))
        }
    }

    companion object {
        fun defaultDisplayName(peerId: String): String {
            val code = peerId.filter { it.isLetterOrDigit() }.take(4).uppercase().ifBlank { "MUR0" }
            return "MUR-$code"
        }

        fun sanitizeDisplayName(raw: String, peerId: String): String {
            val cleaned = raw
                .replace(Regex("[\\p{Cntrl}]+"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(SWARM_MAX_DISPLAY_NAME)
            return cleaned.ifBlank { defaultDisplayName(peerId) }
        }
    }
}
