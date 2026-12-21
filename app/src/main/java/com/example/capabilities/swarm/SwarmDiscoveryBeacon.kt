package com.example.capabilities.swarm

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Anuncio mínimo de descubrimiento (UDP broadcast/multicast como respaldo de
 * mDNS). Solo lleva presencia pública: versión, peerId, nombre público, huella
 * de identidad, puerto TCP y protocolo. Nunca canales, mensajes ni datos del
 * usuario.
 */
@Serializable
data class SwarmBeacon(
    val v: Int = SWARM_PROTOCOL_VERSION,
    val pid: String,
    val name: String,
    val fp: String,
    val port: Int,
    val proto: String = "tcp",
)

object SwarmDiscoveryBeacon {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
    private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val FINGERPRINT_REGEX = Regex("^[0-9a-f]{32}$")

    fun encode(card: SwarmPeerCard, port: Int): ByteArray {
        if (port !in 1..65535) throw SwarmProtocolException("Puerto de descubrimiento inválido")
        SwarmHandshake.validateCard(card)
        val beacon = SwarmBeacon(
            pid = card.peerId,
            name = card.displayName,
            fp = card.fingerprint,
            port = port,
        )
        val raw = json.encodeToString(beacon).toByteArray(Charsets.UTF_8)
        if (raw.size > SWARM_MAX_BEACON_BYTES) throw SwarmProtocolException("Beacon demasiado grande")
        return raw
    }

    fun decode(bytes: ByteArray): SwarmBeacon? {
        if (bytes.isEmpty() || bytes.size > SWARM_MAX_BEACON_BYTES) return null
        val beacon = runCatching {
            json.decodeFromString<SwarmBeacon>(String(bytes, Charsets.UTF_8))
        }.getOrNull() ?: return null
        if (beacon.v != SWARM_PROTOCOL_VERSION) return null
        if (!UUID_REGEX.matches(beacon.pid)) return null
        if (!FINGERPRINT_REGEX.matches(beacon.fp)) return null
        if (beacon.port !in 1..65535) return null
        if (!beacon.proto.equals("tcp", ignoreCase = true)) return null
        if (beacon.name.isBlank() || beacon.name.length > SWARM_MAX_DISPLAY_NAME) return null
        if (beacon.name.any { it.isISOControl() }) return null
        return beacon
    }
}
