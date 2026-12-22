package com.example.capabilities.swarm

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigInteger
import java.security.PrivateKey
import java.util.Locale
import java.util.UUID

@Serializable
data class SwarmHello(
    val card: SwarmPeerCard,
    val ephemeralKey: String,
    val nonce: String,
)

@Serializable
private data class SwarmTranscript(
    val v: Int = SWARM_PROTOCOL_VERSION,
    val initiator: SwarmHello,
    val responder: SwarmHello,
)

data class SwarmHandshakeStart(
    val localHello: SwarmHello,
    /** Clave efímera privada ECDH de este handshake (nunca se persiste). */
    val ephemeralPrivate: PrivateKey,
)

data class SwarmSessionMaterial(
    val session: SwarmSession,
    val proof: String,
    val peerCard: SwarmPeerCard,
    val transcript: ByteArray,
    val localHello: SwarmHello,
)

data class SwarmInboundData(
    val type: String,
    val text: String,
    val msgId: String,
    val sentAtMs: Long,
)

/**
 * Handshake autenticado entre dos MUR (estilo Noise XX simplificado):
 *  - Ambas partes tienen claves estáticas ECDSA (firma) + ECDH (acuerdo).
 *  - Cada handshake usa claves efímeras ECDH nuevas.
 *  - La clave de sesión deriva de tres DH (estática-efímera cruzadas + efímera-efímera)
 *    y del hash del transcript con HKDF-SHA256.
 *  - Las pruebas de posesión de clave son firmas ECDSA sobre el transcript.
 *  - El código SAS de 6 dígitos se deriva del mismo material y se muestra al usuario
 *    para confirmar el par (TOFU protegido contra MITM activo).
 */
object SwarmHandshake {

    private val json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
    }

    private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val FINGERPRINT_REGEX = Regex("^[0-9a-f]{32}$")
    private val CAPABILITY_REGEX = Regex("^[a-z0-9_.-]{1,24}$")

    fun validateCard(card: SwarmPeerCard) {
        if (card.v != SWARM_PROTOCOL_VERSION) throw SwarmProtocolException("Versión de tarjeta no soportada")
        if (!UUID_REGEX.matches(card.peerId)) throw SwarmProtocolException("peerId inválido")
        if (card.displayName.isBlank() || card.displayName.length > SWARM_MAX_DISPLAY_NAME) {
            throw SwarmProtocolException("Nombre público inválido")
        }
        if (card.displayName.any { it.isISOControl() }) throw SwarmProtocolException("Nombre con controles")
        if (card.capabilities.size > 8 || card.capabilities.any { !CAPABILITY_REGEX.matches(it) }) {
            throw SwarmProtocolException("Capacidades inválidas")
        }
        if (card.sigPublicKey.length > 1024 || card.kaPublicKey.length > 1024) {
            throw SwarmProtocolException("Clave pública demasiado grande")
        }
        val sig = SwarmCrypto.decodeEcPublicKey(card.sigPublicKey)
        val ka = SwarmCrypto.decodeEcPublicKey(card.kaPublicKey)
        if (SwarmCrypto.encodePublicKey(sig) != card.sigPublicKey ||
            SwarmCrypto.encodePublicKey(ka) != card.kaPublicKey
        ) {
            throw SwarmProtocolException("Codificación de clave no canónica")
        }
        if (!FINGERPRINT_REGEX.matches(card.fingerprint)) throw SwarmProtocolException("Huella inválida")
        if (SwarmCrypto.fingerprint(card.sigPublicKey, card.kaPublicKey) != card.fingerprint) {
            throw SwarmProtocolException("La huella no coincide con las claves")
        }
    }

    fun validateHello(hello: SwarmHello, ownPeerId: String) {
        validateCard(hello.card)
        if (hello.card.peerId.equals(ownPeerId, ignoreCase = true)) {
            throw SwarmProtocolException("Un MUR no puede emparejarse consigo mismo")
        }
        if (hello.nonce.length > 64) throw SwarmProtocolException("Nonce inválido")
        val nonce = SwarmCrypto.decodeBase64(hello.nonce)
        if (nonce.size != 16) throw SwarmProtocolException("Nonce inválido")
        val eph = SwarmCrypto.decodeEcPublicKey(hello.ephemeralKey)
        if (SwarmCrypto.encodePublicKey(eph) != hello.ephemeralKey) {
            throw SwarmProtocolException("Clave efímera no canónica")
        }
    }

    fun startInitiator(identity: SwarmOwnIdentity): SwarmHandshakeStart {
        val eph = SwarmCrypto.generateEcKeyPair()
        val hello = SwarmHello(
            card = identity.card,
            ephemeralKey = SwarmCrypto.encodePublicKey(eph.public),
            nonce = SwarmCrypto.encodeBase64(SwarmCrypto.randomBytes(16)),
        )
        return SwarmHandshakeStart(localHello = hello, ephemeralPrivate = eph.private)
    }

    fun respond(
        identity: SwarmOwnIdentity,
        initiatorHello: SwarmHello,
    ): SwarmSessionMaterial {
        validateHello(initiatorHello, identity.peerId)
        val eph = SwarmCrypto.generateEcKeyPair()
        val localHello = SwarmHello(
            card = identity.card,
            ephemeralKey = SwarmCrypto.encodePublicKey(eph.public),
            nonce = SwarmCrypto.encodeBase64(SwarmCrypto.randomBytes(16)),
        )
        val transcript = transcriptBytes(initiatorHello, localHello)
        val session = deriveSession(
            identity = identity,
            ephemeralPrivate = eph.private,
            roleInitiator = false,
            peerHello = initiatorHello,
            transcript = transcript,
        )
        val proof = SwarmCrypto.sign(identity.sigKeyPair.private, transcript)
        return SwarmSessionMaterial(
            session = session,
            proof = proof,
            peerCard = initiatorHello.card,
            transcript = transcript,
            localHello = localHello,
        )
    }

    fun finishInitiator(
        identity: SwarmOwnIdentity,
        start: SwarmHandshakeStart,
        responderHello: SwarmHello,
    ): SwarmSessionMaterial {
        validateHello(responderHello, identity.peerId)
        val transcript = transcriptBytes(start.localHello, responderHello)
        val session = deriveSession(
            identity = identity,
            ephemeralPrivate = start.ephemeralPrivate,
            roleInitiator = true,
            peerHello = responderHello,
            transcript = transcript,
        )
        val proof = SwarmCrypto.sign(identity.sigKeyPair.private, transcript)
        return SwarmSessionMaterial(
            session = session,
            proof = proof,
            peerCard = responderHello.card,
            transcript = transcript,
            localHello = start.localHello,
        )
    }

    fun verifyProof(peerCard: SwarmPeerCard, transcript: ByteArray, proofB64: String): Boolean {
        return runCatching {
            validateCard(peerCard)
            val pub = SwarmCrypto.decodeEcPublicKey(peerCard.sigPublicKey)
            SwarmCrypto.verify(pub, transcript, proofB64)
        }.getOrDefault(false)
    }

    private fun transcriptBytes(initiatorHello: SwarmHello, responderHello: SwarmHello): ByteArray =
        json.encodeToString(SwarmTranscript(initiator = initiatorHello, responder = responderHello))
            .toByteArray(Charsets.UTF_8)

    private fun deriveSession(
        identity: SwarmOwnIdentity,
        ephemeralPrivate: PrivateKey,
        roleInitiator: Boolean,
        peerHello: SwarmHello,
        transcript: ByteArray,
    ): SwarmSession {
        val peerKa = SwarmCrypto.decodeEcPublicKey(peerHello.card.kaPublicKey)
        val peerEphemeral = SwarmCrypto.decodeEcPublicKey(peerHello.ephemeralKey)

        val dh1: ByteArray
        val dh2: ByteArray
        val dh3: ByteArray
        if (roleInitiator) {
            // dh1 = S_I * E_R, dh2 = E_I * S_R, dh3 = E_I * E_R
            dh1 = SwarmCrypto.ecdh(identity.kaKeyPair.private, peerEphemeral)
            dh2 = SwarmCrypto.ecdh(ephemeralPrivate, peerKa)
            dh3 = SwarmCrypto.ecdh(ephemeralPrivate, peerEphemeral)
        } else {
            // dh1 = E_R * S_I, dh2 = S_R * E_I, dh3 = E_R * E_I
            dh1 = SwarmCrypto.ecdh(ephemeralPrivate, peerKa)
            dh2 = SwarmCrypto.ecdh(identity.kaKeyPair.private, peerEphemeral)
            dh3 = SwarmCrypto.ecdh(ephemeralPrivate, peerEphemeral)
        }
        val ikm = dh1 + dh2 + dh3
        val salt = SwarmCrypto.sha256(transcript)
        val okm = SwarmCrypto.hkdfSha256(
            ikm = ikm,
            salt = salt,
            info = "mur-swarm-v1-keys".toByteArray(Charsets.UTF_8),
            length = 64,
        )
        val i2r = okm.copyOfRange(0, 32)
        val r2i = okm.copyOfRange(32, 64)

        val sasBytes = SwarmCrypto.hkdfSha256(
            ikm = ikm,
            salt = salt,
            info = "mur-swarm-v1-sas".toByteArray(Charsets.UTF_8),
            length = 4,
        )
        val sasNumber = BigInteger(1, sasBytes).mod(BigInteger.valueOf(1_000_000L)).toInt()
        val sas = String.format(Locale.US, "%06d", sasNumber)
        val sessionId = SwarmCrypto.sha256Hex(transcript).take(32)

        val sendKey = if (roleInitiator) i2r else r2i
        val recvKey = if (roleInitiator) r2i else i2r
        return SwarmSession(
            peerCard = peerHello.card,
            sessionId = sessionId,
            sas = sas,
            sendKey = sendKey,
            recvKey = recvKey,
        )
    }
}

/**
 * Sesión cifrada y autenticada entre dos MUR. Cada mensaje va con AES-256-GCM
 * y AAD que liga sesión, secuencia, id, tipo y caducidad; la secuencia y los
 * IDs vistos impiden replay/rollback dentro de la sesión.
 */
class SwarmSession internal constructor(
    val peerCard: SwarmPeerCard,
    val sessionId: String,
    val sas: String,
    private val sendKey: ByteArray,
    private val recvKey: ByteArray,
) {
    private val seenIds = ArrayDeque<String>()
    private var sendSeq = 0L
    private var lastRecvSeq = 0L

    @Synchronized
    fun seal(
        type: String,
        payload: String,
        nowMs: Long,
        ttlMs: Long = SWARM_DEFAULT_TTL_MS,
    ): SwarmEnvelope {
        if (type !in ALLOWED_TYPES) throw SwarmProtocolException("Tipo de mensaje no permitido")
        val maxChars = maxPayloadChars(type)
        if (payload.length > maxChars) {
            throw SwarmProtocolException("Mensaje demasiado largo (${payload.length} > $maxChars)")
        }
        if (ttlMs !in MIN_TTL_MS..SWARM_MAX_TTL_MS) throw SwarmProtocolException("TTL fuera de rango")
        sendSeq += 1
        val seq = sendSeq
        val msgId = UUID.randomUUID().toString()
        val sentAt = nowMs
        val expiresAt = nowMs + ttlMs
        val nonce = SwarmCrypto.randomBytes(12)
        val nonceB64 = SwarmCrypto.encodeBase64(nonce)
        val aad = aadBytes(sessionId, seq, msgId, type, sentAt, expiresAt, nonceB64)
        val ciphertext = SwarmCrypto.aesGcmSeal(
            key = sendKey,
            nonce = nonce,
            aad = aad,
            plaintext = payload.toByteArray(Charsets.UTF_8),
        )
        return SwarmEnvelope(
            v = SWARM_PROTOCOL_VERSION,
            sid = sessionId,
            seq = seq,
            msgId = msgId,
            type = type,
            sentAtMs = sentAt,
            expiresAtMs = expiresAt,
            nonce = nonceB64,
            ciphertext = SwarmCrypto.encodeBase64(ciphertext),
        )
    }

    @Synchronized
    fun open(envelope: SwarmEnvelope, nowMs: Long): SwarmInboundData {
        if (envelope.v != SWARM_PROTOCOL_VERSION) throw SwarmProtocolException("Versión de sobre inválida")
        if (envelope.sid != sessionId) throw SwarmProtocolException("Sesión distinta")
        if (envelope.type !in ALLOWED_TYPES) throw SwarmProtocolException("Tipo desconocido")
        if (envelope.msgId.isBlank() || envelope.msgId.length > 64) throw SwarmProtocolException("msgId inválido")
        if (envelope.seq <= lastRecvSeq) throw SwarmProtocolException("Replay o secuencia inválida")
        if (envelope.msgId in seenIds) throw SwarmProtocolException("Mensaje duplicado")
        if (envelope.seq > MAX_SEQ_JUMP) throw SwarmProtocolException("Secuencia fuera de rango")
        if (envelope.expiresAtMs < nowMs) throw SwarmProtocolException("Mensaje expirado")
        if (envelope.sentAtMs > nowMs + MAX_CLOCK_SKEW_MS) throw SwarmProtocolException("Mensaje del futuro")
        val ttl = envelope.expiresAtMs - envelope.sentAtMs
        if (ttl !in MIN_TTL_MS..SWARM_MAX_TTL_MS) throw SwarmProtocolException("TTL inválido")
        if (envelope.nonce.length > 64 || envelope.ciphertext.length > 32_000) {
            throw SwarmProtocolException("Sobre demasiado grande")
        }
        val nonce = SwarmCrypto.decodeBase64(envelope.nonce)
        if (nonce.size != 12) throw SwarmProtocolException("Nonce inválido")
        val ciphertext = SwarmCrypto.decodeBase64(envelope.ciphertext)
        if (ciphertext.size < 16 || ciphertext.size > 32_000) throw SwarmProtocolException("Cifrado inválido")
        val aad = aadBytes(
            sessionId = sessionId,
            seq = envelope.seq,
            msgId = envelope.msgId,
            type = envelope.type,
            sentAt = envelope.sentAtMs,
            expiresAt = envelope.expiresAtMs,
            nonceB64 = envelope.nonce,
        )
        val plain = try {
            SwarmCrypto.aesGcmOpen(recvKey, nonce, aad, ciphertext)
        } catch (e: Exception) {
            throw SwarmProtocolException("Autenticación del mensaje fallida")
        }
        val maxChars = maxPayloadChars(envelope.type)
        if (plain.size > maxChars * 4) throw SwarmProtocolException("Contenido demasiado grande")
        val text = String(plain, Charsets.UTF_8)
        if (text.length > maxChars) throw SwarmProtocolException("Contenido demasiado largo")
        lastRecvSeq = envelope.seq
        seenIds.addLast(envelope.msgId)
        while (seenIds.size > MAX_SEEN_IDS) seenIds.removeFirst()
        return SwarmInboundData(
            type = envelope.type,
            text = text,
            msgId = envelope.msgId,
            sentAtMs = envelope.sentAtMs,
        )
    }

    private fun aadBytes(
        sessionId: String,
        seq: Long,
        msgId: String,
        type: String,
        sentAt: Long,
        expiresAt: Long,
        nonceB64: String,
    ): ByteArray = "mur-swarm-v1|$sessionId|$seq|$msgId|$type|$sentAt|$expiresAt|$nonceB64"
        .toByteArray(Charsets.UTF_8)

    private fun maxPayloadChars(type: String): Int =
        if (type == "file_chunk") SWARM_MAX_FILE_FRAME_CHARS else SWARM_MAX_TEXT_CHARS

    companion object {
        val ALLOWED_TYPES = setOf("chat", "ping", "pong", "channel_message", "channel_event", "file_chunk")
        const val MIN_TTL_MS = 1_000L
        const val MAX_CLOCK_SKEW_MS = 5 * 60_000L
        private const val MAX_SEQ_JUMP = 1_000_000L
        private const val MAX_SEEN_IDS = 256
    }
}
