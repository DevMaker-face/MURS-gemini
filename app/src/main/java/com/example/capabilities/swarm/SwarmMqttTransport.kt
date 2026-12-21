package com.example.capabilities.swarm

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

private const val MQTT_TAG = "SwarmMqtt"

data class MqttBrokerConfig(
    val host: String = SWARM_DEFAULT_MQTT_HOST,
    val port: Int = SWARM_DEFAULT_MQTT_PORT,
    val useTls: Boolean = true,
    val username: String = "",
    val password: String = "",
    val topicPrefix: String = SWARM_DEFAULT_MQTT_TOPIC_PREFIX,
) {
    companion object {
        fun normalize(
            host: String?,
            port: Int,
            useTls: Boolean,
            username: String? = null,
            password: String? = null,
            topicPrefix: String? = null,
        ): MqttBrokerConfig? {
            val cleanHost = host?.trim().orEmpty()
            if (cleanHost.isEmpty() || cleanHost.length > 128) return null
            if (cleanHost.any { it.isWhitespace() || it.isISOControl() || it == '/' || it == ':' }) return null
            if (cleanHost.startsWith("169.254.")) return null
            if (port !in 1..65535) return null
            val rawPrefix = topicPrefix?.trim().orEmpty().trim('/')
                .ifEmpty { SWARM_DEFAULT_MQTT_TOPIC_PREFIX }
            if (rawPrefix.length > 96 || rawPrefix.any { it.isWhitespace() || it.isISOControl() || it == '#' || it == '+' }) {
                return null
            }
            return MqttBrokerConfig(
                host = cleanHost,
                port = port,
                useTls = useTls,
                username = username?.trim().orEmpty().take(128),
                password = password.orEmpty().take(128),
                topicPrefix = rawPrefix,
            )
        }
    }

    fun topicFor(peerId: String, fingerprint: String): String =
        "$topicPrefix/${RemoteTopicDirectory.inboxTopic(peerId, fingerprint)}"
}

sealed class MqttIncomingPacket {
    data class Connack(val returnCode: Int) : MqttIncomingPacket()
    data class Publish(val topic: String, val payload: ByteArray, val qos: Int, val packetId: Int?) : MqttIncomingPacket()
    data class Puback(val packetId: Int) : MqttIncomingPacket()
    data class Suback(val packetId: Int) : MqttIncomingPacket()
    data object Pingresp : MqttIncomingPacket()
    data class Other(val packetType: Int) : MqttIncomingPacket()
}

/** Codec MQTT 3.1.1 compacto en Kotlin puro (sin dependencias legacy de Paho). */
object Mqtt311Codec {
    private fun writeUtf8(out: OutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > 65_535) throw IOException("Cadena MQTT demasiado larga")
        out.write((bytes.size ushr 8) and 0xFF)
        out.write(bytes.size and 0xFF)
        out.write(bytes)
    }

    private fun writeRemainingLength(out: OutputStream, length: Int) {
        var rem = length
        do {
            var byte = rem % 128
            rem /= 128
            if (rem > 0) byte = byte or 0x80
            out.write(byte)
        } while (rem > 0)
    }

    private fun readFully(input: InputStream, dst: ByteArray) {
        var off = 0
        while (off < dst.size) {
            val read = input.read(dst, off, dst.size - off)
            if (read < 0) throw EOFException("Stream MQTT cerrado")
            off += read
        }
    }

    private fun readRemainingLength(input: InputStream): Int {
        var multiplier = 1
        var value = 0
        var count = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException("Stream MQTT cerrado")
            value += (b and 0x7F) * multiplier
            if ((b and 0x80) == 0) return value
            multiplier *= 128
            count++
            if (count > 4) throw IOException("Longitud variable MQTT inválida")
        }
    }

    fun encodeConnect(
        clientId: String,
        cleanSession: Boolean = true,
        keepAliveSec: Int = 45,
        username: String = "",
        password: String = "",
    ): ByteArray {
        val body = ByteArrayOutputStream(128)
        writeUtf8(body, "MQTT")
        body.write(4) // MQTT 3.1.1
        var flags = 0
        if (cleanSession) flags = flags or 0x02
        val hasUser = username.isNotEmpty()
        val hasPass = hasUser && password.isNotEmpty()
        if (hasUser) flags = flags or 0x80
        if (hasPass) flags = flags or 0x40
        body.write(flags)
        val ka = keepAliveSec.coerceIn(5, 65_535)
        body.write((ka ushr 8) and 0xFF)
        body.write(ka and 0xFF)

        writeUtf8(body, clientId)
        if (hasUser) writeUtf8(body, username)
        if (hasPass) writeUtf8(body, password)

        val bodyBytes = body.toByteArray()
        val frame = ByteArrayOutputStream(bodyBytes.size + 5)
        frame.write(0x10)
        writeRemainingLength(frame, bodyBytes.size)
        frame.write(bodyBytes)
        return frame.toByteArray()
    }

    fun encodeSubscribe(packetId: Int, topicFilter: String, qos: Int = 1): ByteArray {
        val body = ByteArrayOutputStream(64)
        body.write((packetId ushr 8) and 0xFF)
        body.write(packetId and 0xFF)
        writeUtf8(body, topicFilter)
        body.write(qos.coerceIn(0, 1))
        val bodyBytes = body.toByteArray()
        val frame = ByteArrayOutputStream(bodyBytes.size + 5)
        frame.write(0x82)
        writeRemainingLength(frame, bodyBytes.size)
        frame.write(bodyBytes)
        return frame.toByteArray()
    }

    fun encodePublish(topic: String, payload: ByteArray, qos: Int = 1, packetId: Int = 1): ByteArray {
        val q = qos.coerceIn(0, 1)
        val body = ByteArrayOutputStream(payload.size + topic.length + 8)
        writeUtf8(body, topic)
        if (q > 0) {
            body.write((packetId ushr 8) and 0xFF)
            body.write(packetId and 0xFF)
        }
        body.write(payload)
        val bodyBytes = body.toByteArray()
        val frame = ByteArrayOutputStream(bodyBytes.size + 5)
        frame.write(0x30 or (q shl 1))
        writeRemainingLength(frame, bodyBytes.size)
        frame.write(bodyBytes)
        return frame.toByteArray()
    }

    fun encodePuback(packetId: Int): ByteArray = byteArrayOf(
        0x40.toByte(),
        0x02.toByte(),
        ((packetId ushr 8) and 0xFF).toByte(),
        (packetId and 0xFF).toByte(),
    )

    fun encodePingreq(): ByteArray = byteArrayOf(0xC0.toByte(), 0x00.toByte())

    fun encodeDisconnect(): ByteArray = byteArrayOf(0xE0.toByte(), 0x00.toByte())

    fun readPacket(input: InputStream): MqttIncomingPacket? {
        val header = input.read()
        if (header < 0) return null
        val type = (header ushr 4) and 0x0F
        val flags = header and 0x0F
        val remLen = readRemainingLength(input)
        if (remLen > 128 * 1024) throw IOException("Paquete MQTT demasiado grande ($remLen)")
        val body = ByteArray(remLen)
        if (remLen > 0) readFully(input, body)

        return when (type) {
            2 -> {
                val code = if (body.size >= 2) (body[1].toInt() and 0xFF) else -1
                MqttIncomingPacket.Connack(returnCode = code)
            }
            3 -> {
                val qos = (flags ushr 1) and 0x03
                if (body.size < 2) throw IOException("PUBLISH MQTT malformado")
                val topicLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
                var pos = 2
                if (pos + topicLen > body.size) throw IOException("Topic PUBLISH truncado")
                val topic = String(body, pos, topicLen, Charsets.UTF_8)
                pos += topicLen
                val pid = if (qos > 0) {
                    if (pos + 2 > body.size) throw IOException("PacketId PUBLISH truncado")
                    val id = ((body[pos].toInt() and 0xFF) shl 8) or (body[pos + 1].toInt() and 0xFF)
                    pos += 2
                    id
                } else {
                    null
                }
                val payload = if (pos < body.size) body.copyOfRange(pos, body.size) else ByteArray(0)
                MqttIncomingPacket.Publish(topic = topic, payload = payload, qos = qos, packetId = pid)
            }
            4 -> {
                val pid = if (body.size >= 2) ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF) else 0
                MqttIncomingPacket.Puback(pid)
            }
            9 -> {
                val pid = if (body.size >= 2) ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF) else 0
                MqttIncomingPacket.Suback(pid)
            }
            13 -> MqttIncomingPacket.Pingresp
            else -> MqttIncomingPacket.Other(type)
        }
    }
}

fun interface MqttSocketConnector {
    fun open(config: MqttBrokerConfig): Socket
}

object DefaultMqttSocketConnector : MqttSocketConnector {
    override fun open(config: MqttBrokerConfig): Socket {
        return if (config.useTls) {
            val base = Socket()
            base.connect(InetSocketAddress(config.host, config.port), 10_000)
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(base, config.host, config.port, true) as SSLSocket
            ssl.soTimeout = 70_000
            runCatching {
                val params = ssl.sslParameters
                params.serverNames = listOf(SNIHostName(config.host))
                ssl.sslParameters = params
            }
            ssl.startHandshake()
            ssl
        } else {
            Socket().apply {
                connect(InetSocketAddress(config.host, config.port), 10_000)
                soTimeout = 70_000
            }
        }
    }
}

/**
 * Transporte remoto E2EE por MQTT 3.1.1 (TLS 1.2/1.3 por defecto en `broker.emqx.io:8883`
 * o broker Mosquitto/HiveMQ/EMQX propio). Sin dependencia de cuentas de Google.
 */
class SwarmMqttTransport(
    private val identityProvider: () -> SwarmOwnIdentity,
    private val isBlocked: (peerId: String?, fingerprint: String?) -> Boolean,
    private val authorizePeer: (card: SwarmPeerCard) -> Boolean,
    private val onConnection: (SwarmConnection) -> Unit,
    private val onStatusChanged: (connected: Boolean, status: String) -> Unit,
    private val connector: MqttSocketConnector = DefaultMqttSocketConnector,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val writeLock = Any()
    private val packetIdCounter = AtomicInteger(1)
    private val linksBySid = ConcurrentHashMap<String, RelaySwarmStreamLink>()
    private val reassembler = RemoteReassemblyBuffer()

    @Volatile
    private var running = false
    @Volatile
    private var currentConfig = MqttBrokerConfig()
    private var loopJob: Job? = null
    @Volatile
    private var activeSocket: Socket? = null
    @Volatile
    private var activeOut: OutputStream? = null

    fun currentConfig(): MqttBrokerConfig = currentConfig

    fun start(config: MqttBrokerConfig) {
        synchronized(lock) {
            if (running && currentConfig == config) return
            stopInternal()
            currentConfig = config
            running = true
            val scheme = if (config.useTls) "TLS" else "TCP"
            onStatusChanged(false, "Conectando MQTT ($scheme ${config.host}:${config.port})…")
            val own = identityProvider()
            val ownTopic = config.topicFor(own.peerId, own.card.fingerprint)
            loopJob = scope.launch { runSessionLoop(config, own.peerId, ownTopic) }
        }
    }

    fun stop() {
        synchronized(lock) {
            stopInternal()
            onStatusChanged(false, "Apagado")
        }
    }

    private fun stopInternal() {
        running = false
        sendRawSafely(Mqtt311Codec.encodeDisconnect())
        runCatching { activeSocket?.close() }
        activeSocket = null
        activeOut = null
        loopJob?.cancel()
        loopJob = null
        linksBySid.values.toList().forEach { runCatching { it.close() } }
        linksBySid.clear()
    }

    fun connectSync(record: SwarmPeerRecord): SwarmConnection? {
        if (!running) return null
        val own = identityProvider()
        if (record.card.peerId.equals(own.peerId, ignoreCase = true)) return null
        if (isBlocked(record.card.peerId, record.card.fingerprint)) return null
        val cfg = currentConfig
        val targetTopic = cfg.topicFor(record.card.peerId, record.card.fingerprint)
        val sid = UUID.randomUUID().toString().replace("-", "").take(16)
        val link = createLink(sid = sid, targetTopic = targetTopic, hostLabel = cfg.host)
        return try {
            val conn = SwarmConnection(
                link = link,
                identity = own,
                initiator = true,
            )
            conn.performHandshake { card ->
                if (!card.peerId.equals(record.card.peerId, ignoreCase = true)) {
                    false
                } else {
                    authorizePeer(card)
                }
            }
            onConnection(conn)
            conn
        } catch (e: Exception) {
            Log.d(MQTT_TAG, "Fallo conexión MQTT con ${record.publicName}: ${e.message}")
            link.close()
            null
        }
    }

    private fun nextPacketId(): Int = (packetIdCounter.incrementAndGet() and 0x7FFF).coerceAtLeast(1)

    private fun sendRawSafely(bytes: ByteArray): Boolean = synchronized(writeLock) {
        val out = activeOut ?: return@synchronized false
        return@synchronized try {
            out.write(bytes)
            out.flush()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun publishPacket(topic: String, body: String) {
        val frame = Mqtt311Codec.encodePublish(
            topic = topic,
            payload = body.toByteArray(Charsets.UTF_8),
            qos = 1,
            packetId = nextPacketId(),
        )
        if (!sendRawSafely(frame)) {
            throw IOException("Broker MQTT no conectado")
        }
    }

    private fun createLink(sid: String, targetTopic: String, hostLabel: String): RelaySwarmStreamLink {
        lateinit var created: RelaySwarmStreamLink
        created = RelaySwarmStreamLink(
            sid = sid,
            remoteHost = "mqtt:$hostLabel",
            sendFramePackets = { frameBytes, seq ->
                val own = identityProvider()
                val packets = RemotePacketChunker.splitFrame(
                    sid = sid,
                    fromPid = own.peerId,
                    fromFp = own.card.fingerprint,
                    seq = seq,
                    frameBytes = frameBytes,
                )
                packets.forEach { pkt ->
                    publishPacket(targetTopic, RemotePacketChunker.encodePacket(pkt))
                }
            },
            onCloseCallback = { closedSid -> linksBySid.remove(closedSid, created) },
            watchdogScope = scope,
        )
        linksBySid[sid] = created
        return created
    }

    private suspend fun runSessionLoop(config: MqttBrokerConfig, peerId: String, ownTopic: String) {
        var backoffMs = 2_000L
        while (running && currentCoroutineContext().isActive) {
            var socket: Socket? = null
            var keepAliveJob: Job? = null
            try {
                socket = connector.open(config)
                val input = BufferedInputStream(socket.getInputStream())
                val output = socket.getOutputStream()
                synchronized(writeLock) {
                    activeSocket = socket
                    activeOut = output
                }
                val clientId = "mur-${peerId.filter { it.isLetterOrDigit() }.take(14)}-${UUID.randomUUID().toString().take(4)}"
                val connectBytes = Mqtt311Codec.encodeConnect(
                    clientId = clientId,
                    cleanSession = true,
                    keepAliveSec = 45,
                    username = config.username,
                    password = config.password,
                )
                if (!sendRawSafely(connectBytes)) throw IOException("Fallo enviando CONNECT MQTT")
                val ack = Mqtt311Codec.readPacket(input) as? MqttIncomingPacket.Connack
                    ?: throw IOException("Broker no devolvió CONNACK")
                if (ack.returnCode != 0) {
                    throw IOException("CONNACK rechazado (código ${ack.returnCode})")
                }
                val subBytes = Mqtt311Codec.encodeSubscribe(
                    packetId = nextPacketId(),
                    topicFilter = ownTopic,
                    qos = 1,
                )
                if (!sendRawSafely(subBytes)) throw IOException("Fallo suscribiendo tópico MQTT")

                backoffMs = 2_000L
                val tlsNote = if (config.useTls) "TLS" else "TCP"
                onStatusChanged(true, "MQTT conectado ($tlsNote ${config.host}:${config.port})")

                keepAliveJob = scope.launch {
                    while (running && isActive && activeSocket === socket) {
                        delay(30_000L)
                        if (!sendRawSafely(Mqtt311Codec.encodePingreq())) {
                            runCatching { socket.close() }
                            break
                        }
                    }
                }

                while (running && currentCoroutineContext().isActive) {
                    val pkt = Mqtt311Codec.readPacket(input) ?: break
                    if (pkt is MqttIncomingPacket.Publish) {
                        if (pkt.qos > 0 && pkt.packetId != null) {
                            sendRawSafely(Mqtt311Codec.encodePuback(pkt.packetId))
                        }
                        val body = String(pkt.payload, Charsets.UTF_8)
                        val remotePkt = RemotePacketChunker.decodePacket(body)
                        if (remotePkt != null) {
                            handleInboundPacket(config, remotePkt)
                        }
                    }
                }
            } catch (e: Exception) {
                if (!running) break
                Log.d(MQTT_TAG, "Desconexión MQTT (${config.host}:${config.port}): ${e.message}")
                onStatusChanged(false, "Reconectando MQTT (${config.host})…")
            } finally {
                keepAliveJob?.cancel()
                synchronized(writeLock) {
                    if (activeSocket === socket) {
                        activeSocket = null
                        activeOut = null
                    }
                }
                runCatching { socket?.close() }
            }
            if (!running) break
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }

    internal fun handleInboundPacket(config: MqttBrokerConfig, packet: RemotePacket) {
        val own = identityProvider()
        if (packet.fromPid.equals(own.peerId, ignoreCase = true)) return
        if (isBlocked(packet.fromPid, packet.fromFp)) return
        val fullFrame = reassembler.push(packet) ?: return

        val existing = linksBySid[packet.sid]
        if (existing != null) {
            existing.deliverInboundFrame(packet.seq, fullFrame)
            return
        }

        val targetTopic = config.topicFor(packet.fromPid, packet.fromFp)
        val responderLink = createLink(
            sid = packet.sid,
            targetTopic = targetTopic,
            hostLabel = config.host,
        )
        responderLink.deliverInboundFrame(packet.seq, fullFrame)

        scope.launch {
            var conn: SwarmConnection? = null
            try {
                conn = SwarmConnection(
                    link = responderLink,
                    identity = identityProvider(),
                    initiator = false,
                )
                conn.performHandshake { card ->
                    if (!card.peerId.equals(packet.fromPid, ignoreCase = true)) {
                        false
                    } else {
                        authorizePeer(card)
                    }
                }
                if (!running) {
                    conn.close()
                    return@launch
                }
                onConnection(conn)
            } catch (e: Exception) {
                Log.d(MQTT_TAG, "Handshake MQTT entrante rechazado: ${e.message}")
                if (conn != null) conn.close() else responderLink.close()
            }
        }
    }

    override fun close() {
        stop()
        scope.cancel()
    }
}
