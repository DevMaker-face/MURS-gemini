package com.example.capabilities.swarm

import kotlinx.serialization.Serializable

/** Versión del protocolo de enjambre MUR-MUR. */
const val SWARM_PROTOCOL_VERSION = 1

/** Tipo de servicio mDNS/NSD anunciado y buscado en la red local. */
const val SWARM_SERVICE_TYPE = "_mur-swarm._tcp."
const val SWARM_DISCOVERY_LABEL = "LAN / WiFi · Bluetooth · Remoto"
const val SWARM_UDP_PORT = 47821
const val SWARM_DEFAULT_RELAY_URL = "https://ntfy.sh"
const val SWARM_REMOTE_HANDSHAKE_TIMEOUT_MS = 14_000
const val SWARM_DEFAULT_MQTT_HOST = "broker.emqx.io"
const val SWARM_DEFAULT_MQTT_PORT = 8883
const val SWARM_DEFAULT_MQTT_TOPIC_PREFIX = "mur-swarm/v1"

/** Proveedor seleccionado para comunicación a distancia fuera de la LAN. */
@Serializable
enum class SwarmRemoteProvider(val id: String, val labelEs: String) {
    FIREBASE("firebase", "Firebase"),
    MQTT("mqtt", "MQTT"),
    HTTPS_RELAY("https", "HTTPS Relay");

    companion object {
        fun fromId(raw: String?): SwarmRemoteProvider =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: FIREBASE
    }
}

/** Transporte físico/lógico usado para conectar dos MUR. */
@Serializable
enum class SwarmTransportKind(val id: String, val labelEs: String) {
    LAN("lan", "WiFi/LAN"),
    BLUETOOTH("bluetooth", "Bluetooth"),
    REMOTE("remote", "Remoto"),
}

/** Límites duros de comunicación acotada. */
const val SWARM_MAX_TEXT_CHARS = 4_000
const val SWARM_MAX_FRAME_BYTES = 48 * 1024
const val SWARM_MAX_BEACON_BYTES = 512
const val SWARM_MAX_DISPLAY_NAME = 24
const val SWARM_DEFAULT_TTL_MS = 15 * 60_000L
const val SWARM_MAX_TTL_MS = 60 * 60_000L
const val SWARM_HANDSHAKE_TIMEOUT_MS = 8_000
const val SWARM_MAX_CONNECTIONS = 16
const val SWARM_MAX_INBOX = 50
const val SWARM_MAX_ALERTS = 20

/**
 * Tarjeta pública de un MUR (lo único que se comparte en el descubrimiento y
 * en el handshake). Nunca contiene datos del usuario, credenciales, cuenta de
 * Google, ubicación, notificaciones ni archivos.
 */
@Serializable
data class SwarmPeerCard(
    val v: Int = SWARM_PROTOCOL_VERSION,
    val peerId: String,
    val displayName: String,
    /** Clave pública ECDSA P-256 en X.509 DER (Base64) para firmar. */
    val sigPublicKey: String,
    /** Clave pública ECDH P-256 en X.509 DER (Base64) para acuerdo de claves. */
    val kaPublicKey: String,
    /** SHA-256 corto (32 hex) sobre las dos claves públicas. */
    val fingerprint: String,
    val capabilities: List<String> = listOf("lan", "bluetooth", "remote", "chat"),
)

@Serializable
enum class SwarmPeerStatus(val labelEs: String) {
    PENDING("Pendiente"),
    APPROVED("Aprobado"),
    REVOKED("Revocado"),
}

@Serializable
data class SwarmPeerRecord(
    val card: SwarmPeerCard,
    val status: SwarmPeerStatus = SwarmPeerStatus.PENDING,
    val alias: String? = null,
    val firstSeenAtMs: Long = 0L,
    val lastSeenAtMs: Long = 0L,
    val lastHost: String? = null,
    val lastPort: Int? = null,
    val approvedAtMs: Long? = null,
    val revokedAtMs: Long? = null,
    val lastBluetoothAddress: String? = null,
    val lastRelayUrl: String? = null,
    val lastRemoteUid: String? = null,
) {
    val publicName: String get() = alias?.takeIf { it.isNotBlank() } ?: card.displayName
}

@Serializable
enum class SwarmBlockCategory(val id: String, val labelEs: String) {
    OFFENSIVE("offensive", "Ofensivo"),
    DANGEROUS("dangerous", "Peligroso"),
    SPAM("spam", "Spam"),
    DECEPTIVE("deceptive", "Engañoso"),
    PROMPT_INJECTION("prompt_injection", "Inyección de instrucciones"),
    HARASSMENT("harassment", "Acoso"),
    OTHER("other", "Otro");

    companion object {
        fun fromId(raw: String?): SwarmBlockCategory {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return OTHER
            return entries.firstOrNull {
                it.id.equals(clean, ignoreCase = true) ||
                    it.name.equals(clean, ignoreCase = true) ||
                    it.labelEs.equals(clean, ignoreCase = true)
            } ?: OTHER
        }
    }
}

/**
 * Bloqueo local y privado de un MUR. Puede ser decidido por el usuario o por
 * la evaluación de conducta de MUR ([autoBlocked]). Nunca se difunde una lista
 * global de bloqueos entre dispositivos.
 */
@Serializable
data class PeerBlock(
    val peerId: String,
    val fingerprint: String = "",
    val category: SwarmBlockCategory = SwarmBlockCategory.OTHER,
    val reason: String = "",
    val evidenceHash: String? = null,
    val autoBlocked: Boolean = false,
    val createdAtMs: Long = 0L,
    /** null = bloqueo permanente hasta que el usuario lo desbloquee. */
    val expiresAtMs: Long? = null,
    /** Mensajes en cuarentena local que no llegaron al prompt. */
    val quarantineCount: Int = 0,
    val quarantinePreviews: List<String> = emptyList(),
)

@Serializable
data class SwarmInboxMessage(
    val id: String,
    val peerId: String,
    val peerName: String,
    val text: String,
    val receivedAtMs: Long,
    val safetyLabel: String = "OK",
)

enum class SwarmInboxCategory(val labelEs: String) {
    ALL("Todos"),
    MESSAGES("Mensajes"),
    FILES("Archivos"),
    BOARD("Tablón"),
    NETWORKING("Networking"),
}

fun SwarmInboxMessage.inboxCategory(): SwarmInboxCategory = when {
    safetyLabel.startsWith("Tablón", ignoreCase = true) -> SwarmInboxCategory.BOARD
    safetyLabel.startsWith("Networking", ignoreCase = true) -> SwarmInboxCategory.NETWORKING
    safetyLabel.startsWith("Archivo", ignoreCase = true) -> SwarmInboxCategory.FILES
    else -> SwarmInboxCategory.MESSAGES
}

/**
 * Etiquetado explícito de remitentes para que MUR jamás confunda al dueño local
 * del dispositivo con otro MUR del enjambre, una persona externa o un sub-agente interno.
 */
object SwarmSpeakerContext {
    fun localIdentityLine(localMurName: String, localPeerId: String): String {
        val murLabel = localMurName.trim().ifBlank { "MUR" }
        val idSuffix = localPeerId.trim().takeIf { it.isNotBlank() }?.let { " (peer:$it)" }.orEmpty()
        return "Tu instancia local es «$murLabel»$idSuffix. Tu único USUARIO/DUEÑO es la persona física que sostiene este móvil."
    }

    fun peerHistoryNote(peerName: String, peerId: String, snippet: String, autonomous: Boolean): String {
        val name = peerName.trim().ifBlank { "MUR" }
        val tag = if (autonomous) "CHARLA_AUTÓNOMA" else "MENSAJE_EXTERNO"
        val cleanSnippet = snippet.replace('\n', ' ').trim().take(80)
        return "[EVENTO_NO_USUARIO · $tag · PAR_MUR «$name» (peer:$peerId) — NO ES TU USUARIO]: $cleanSnippet"
    }

    fun dialogueStartHistoryNote(peerName: String, peerId: String): String {
        val name = peerName.trim().ifBlank { "MUR" }
        return "[EVENTO_NO_USUARIO · INICIO_CHARLA · PAR_MUR «$name» (peer:$peerId) — NO ES TU USUARIO]"
    }

    fun mailboxHistoryNote(fromId: String, snippet: String): String {
        val isPeer = fromId.startsWith("peer:", ignoreCase = true)
        val role = if (isPeer) "PAR_MUR" else "SUB_AGENTE"
        val cleanSnippet = snippet.replace('\n', ' ').trim().take(80)
        return "[EVENTO_NO_USUARIO · $role «$fromId» — NO ES TU USUARIO]: $cleanSnippet"
    }

    fun fileReceivedHistoryNote(peerName: String, peerId: String, fileName: String, relativePath: String): String {
        val name = peerName.trim().ifBlank { "MUR" }
        return "[EVENTO_NO_USUARIO · ARCHIVO_RECIBIDO · PAR_MUR «$name» (peer:$peerId) — NO ES TU USUARIO]: $fileName guardado en workspace/$relativePath (sin ejecutar)"
    }
}

enum class SwarmAlertKind {
    INFO,
    WARNING,
    SECURITY,
    AUTO_BLOCK,
}

data class SwarmAlert(
    val id: String,
    val kind: SwarmAlertKind,
    val peerId: String? = null,
    val message: String,
    val atMs: Long,
)

/** Estado de proximidad de un par MUR: híbrido (red + cámara). */
enum class SwarmProximity(val labelEs: String) {
    UNKNOWN("Desconocida"),
    NEAR("Cerca (<1 m)"),
    FAR("Lejana (>1 m)"),
}

/** Perfil público de networking de un MUR: solo datos no sensibles que se intercambian entre pares aprobados. */
@Serializable
data class SwarmPeerProfile(
    val peerId: String,
    val publicName: String,
    /** Intereses y áreas de conocimiento del MUR (texto libre, sin datos del usuario). */
    val interests: List<String> = emptyList(),
    /** Herramientas/capacidades que este MUR puede ofrecer a otros MUR. */
    val capabilities: List<String> = emptyList(),
    /** Correo del MUR si lo tiene y eligió compartirlo; vacío si no. */
    val email: String = "",
    /** Cuándo se compartió este perfil por última vez. */
    val sharedAtMs: Long = 0L,
)

/** Vista de un par para herramientas y UI (combina registro + estado online). */
data class SwarmPeerView(
    val peerId: String,
    val displayName: String,
    val fingerprint: String,
    val fingerprintShort: String,
    val status: SwarmPeerStatus,
    val online: Boolean,
    val sas: String?,
    val lastHost: String?,
    val lastPort: Int?,
    val lastSeenAtMs: Long,
    val blocked: Boolean,
    val block: PeerBlock?,
    /** Perfil de networking intercambiado (null si aún no se ha compartido). */
    val profile: SwarmPeerProfile? = null,
    /** Proximidad híbrida: cerca si está online por red y la cámara detecta persona cercana. */
    val proximity: SwarmProximity = SwarmProximity.UNKNOWN,
    val transportKind: SwarmTransportKind? = null,
    val lastBluetoothAddress: String? = null,
    val lastRelayUrl: String? = null,
    val lastRemoteUid: String? = null,
) {
    val statusLabel: String
        get() = when {
            blocked -> "Bloqueado"
            online && status == SwarmPeerStatus.PENDING -> "Cerca · pendiente de aprobar"
            online && status == SwarmPeerStatus.APPROVED -> "En línea"
            online && status == SwarmPeerStatus.REVOKED -> "Cerca · acceso revocado"
            else -> status.labelEs
        }

    val transportLabel: String?
        get() = transportKind?.labelEs
}

/** Estado reactivo del enjambre para Compose, ViewModel y herramientas. */
data class SwarmRuntimeState(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val listeningPort: Int = 0,
    val discoveryLabel: String = SWARM_DISCOVERY_LABEL,
    val localName: String = "",
    val localPeerId: String = "",
    val localFingerprint: String = "",
    val peers: List<SwarmPeerView> = emptyList(),
    val blocks: List<PeerBlock> = emptyList(),
    val inbox: List<SwarmInboxMessage> = emptyList(),
    val alerts: List<SwarmAlert> = emptyList(),
    val lastError: String? = null,
    val dialogue: SwarmDialogueState = SwarmDialogueState(),
    val channels: List<SwarmChannel> = emptyList(),
    val bluetoothEnabled: Boolean = false,
    val bluetoothActive: Boolean = false,
    val bluetoothStatus: String = "",
    val remoteEnabled: Boolean = false,
    val remoteConnected: Boolean = false,
    val remoteProvider: SwarmRemoteProvider = SwarmRemoteProvider.FIREBASE,
    val remoteRelayUrl: String = SWARM_DEFAULT_RELAY_URL,
    val remoteStatus: String = "",
    val remoteAuthSignedIn: Boolean = false,
    val remoteAuthUid: String = "",
    val remoteAuthLabel: String = "",
    val mqttHost: String = SWARM_DEFAULT_MQTT_HOST,
    val mqttPort: Int = SWARM_DEFAULT_MQTT_PORT,
    val mqttTls: Boolean = true,
    val mqttUsername: String = "",
    val mqttTopicPrefix: String = SWARM_DEFAULT_MQTT_TOPIC_PREFIX,
) {
    val pendingCount: Int get() = peers.count { it.status == SwarmPeerStatus.PENDING && !it.blocked }
    val onlineCount: Int get() = peers.count { it.online && !it.blocked }
    val nearCount: Int get() = peers.count { it.proximity == SwarmProximity.NEAR && !it.blocked }
    val channelsCount: Int get() = channels.size
}

/** Rol de un miembro dentro de un canal MUR-MUR. */
enum class ChannelRole(val id: String, val labelEs: String) {
    OWNER("owner", "Creador"),
    MEMBER("member", "Miembro"),
}

/** Canal de interacción entre MUR aprobados. Solo el creador puede eliminarlo. */
@Serializable
data class SwarmChannel(
    val channelId: String,
    val name: String,
    val creatorPeerId: String,
    val createdAtMs: Long = 0L,
    /** peer_id -> rol. El creador siempre es OWNER. */
    val members: Map<String, ChannelRole> = emptyMap(),
    val estado: String = "activo", // "activo" | "cerrado"
)
