package com.example.capabilities.swarm

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

@Serializable
data class SwarmEnvelope(
    val v: Int = SWARM_PROTOCOL_VERSION,
    val sid: String,
    val seq: Long,
    val msgId: String,
    val type: String,
    val sentAtMs: Long,
    val expiresAtMs: Long,
    val nonce: String,
    val ciphertext: String,
)

/**
 * Sobre de transporte previo al cifrado: solo el handshake viaja en claro
 * (tarjeta pública + clave efímera + prueba de firma). Todo dato de aplicación
 * va dentro de `SwarmEnvelope` cifrado con AES-256-GCM.
 */
@Serializable
data class SwarmWireMessage(
    val v: Int = SWARM_PROTOCOL_VERSION,
    val kind: String,
    val hello: SwarmHello? = null,
    val proof: String? = null,
    val envelope: SwarmEnvelope? = null,
)

object SwarmWireCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(message: SwarmWireMessage): String {
        val raw = json.encodeToString(message)
        if (raw.toByteArray(Charsets.UTF_8).size > SWARM_MAX_FRAME_BYTES) {
            throw SwarmProtocolException("Frame demasiado grande")
        }
        return raw
    }

    fun parse(raw: String): SwarmWireMessage {
        if (raw.isBlank() || raw.length > SWARM_MAX_FRAME_BYTES) {
            throw SwarmProtocolException("Frame inválido")
        }
        val msg = try {
            json.decodeFromString<SwarmWireMessage>(raw)
        } catch (e: Exception) {
            throw SwarmProtocolException("JSON de protocolo inválido")
        }
        if (msg.v != SWARM_PROTOCOL_VERSION) throw SwarmProtocolException("Versión de protocolo no soportada")
        when (msg.kind) {
            "hello" -> if (msg.hello == null) throw SwarmProtocolException("Hello sin contenido")
            "proof" -> if (msg.proof.isNullOrBlank()) throw SwarmProtocolException("Prueba vacía")
            "data" -> if (msg.envelope == null) throw SwarmProtocolException("Dato sin sobre")
            else -> throw SwarmProtocolException("Tipo de mensaje de protocolo desconocido")
        }
        return msg
    }
}

/**
 * Framing TCP simple con longitud de 4 bytes big-endian. Impone un máximo
 * estricto por frame para evitar agotamiento de memoria por un par malicioso.
 */
object SwarmFraming {

    fun writeFrame(output: OutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > SWARM_MAX_FRAME_BYTES) {
            throw SwarmProtocolException("Frame fuera de límites (${bytes.size})")
        }
        val header = byteArrayOf(
            (bytes.size ushr 24).toByte(),
            (bytes.size ushr 16).toByte(),
            (bytes.size ushr 8).toByte(),
            bytes.size.toByte(),
        )
        output.write(header)
        output.write(bytes)
        output.flush()
    }

    /** Devuelve null si el flujo terminó limpiamente antes del header. */
    fun readFrame(input: InputStream): String? {
        val header = ByteArray(4)
        val first = input.read()
        if (first == -1) return null
        header[0] = first.toByte()
        var off = 1
        while (off < 4) {
            val n = input.read(header, off, 4 - off)
            if (n == -1) throw EOFException("Conexión cerrada durante el header")
            off += n
        }
        val length = ((header[0].toInt() and 0xFF) shl 24) or
            ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or
            (header[3].toInt() and 0xFF)
        if (length <= 0 || length > SWARM_MAX_FRAME_BYTES) {
            throw SwarmProtocolException("Frame fuera de límites ($length)")
        }
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n == -1) throw EOFException("Conexión cerrada durante el cuerpo")
            read += n
        }
        return String(body, Charsets.UTF_8)
    }
}
