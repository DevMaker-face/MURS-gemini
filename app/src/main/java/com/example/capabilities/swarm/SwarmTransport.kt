package com.example.capabilities.swarm

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Canal de flujo bidireccional genérico para cualquier transporte del Enjambre
 * (TCP/LAN, Bluetooth L2CAP/RFCOMM o Relay Remoto HTTPS/SSE).
 */
interface SwarmStreamLink : Closeable {
    val input: InputStream
    val output: OutputStream
    val transportKind: SwarmTransportKind
    val remoteHost: String?
    val remotePort: Int
    val remoteAddress: String? get() = null
    val isClosed: Boolean
    val handshakeTimeoutMs: Int get() = SWARM_HANDSHAKE_TIMEOUT_MS
    fun setTimeout(timeoutMs: Int) {}
    fun clearTimeout() = setTimeout(0)
    fun configureNoDelay() {}
}

/** Adaptador de `java.net.Socket` al canal genérico [SwarmStreamLink]. */
class TcpSwarmStreamLink(private val socket: Socket) : SwarmStreamLink {
    override val input: InputStream = BufferedInputStream(socket.getInputStream(), 16 * 1024)
    override val output: OutputStream = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)
    override val transportKind: SwarmTransportKind = SwarmTransportKind.LAN
    override val remoteHost: String?
        get() = runCatching { socket.inetAddress?.hostAddress }.getOrNull()
    override val remotePort: Int
        get() = runCatching { socket.port }.getOrDefault(0)
    override val isClosed: Boolean
        get() = socket.isClosed

    override fun setTimeout(timeoutMs: Int) {
        runCatching { socket.soTimeout = timeoutMs }
    }

    override fun configureNoDelay() {
        runCatching { socket.tcpNoDelay = true }
        runCatching { socket.keepAlive = true }
    }

    override fun close() {
        runCatching { socket.close() }
    }
}

/**
 * Conexión cifrada con un par MUR sobre cualquier transporte ([SwarmStreamLink]):
 * ejecuta el handshake autenticado (Noise-like + SAS) y luego intercambia sobres
 * cifrados AES-256-GCM. Los frames tienen tamaño máximo y el handshake tiene timeout estricto.
 */
class SwarmConnection(
    private val link: SwarmStreamLink,
    private val identity: SwarmOwnIdentity,
    val initiator: Boolean,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onClosed: ((SwarmConnection) -> Unit)? = null,
) : Closeable {

    constructor(
        socket: Socket,
        identity: SwarmOwnIdentity,
        initiator: Boolean,
        clockMs: () -> Long = { System.currentTimeMillis() },
        onClosed: ((SwarmConnection) -> Unit)? = null,
    ) : this(
        link = TcpSwarmStreamLink(socket),
        identity = identity,
        initiator = initiator,
        clockMs = clockMs,
        onClosed = onClosed,
    )

    private val input: InputStream get() = link.input
    private val output: OutputStream get() = link.output
    private val writeLock = Any()
    private val handshakeLock = Any()
    @Volatile
    private var closed = false

    var peerCard: SwarmPeerCard? = null
        private set
    var session: SwarmSession? = null
        private set

    val transportKind: SwarmTransportKind get() = link.transportKind
    val remoteHost: String? get() = link.remoteHost
    val remotePort: Int get() = link.remotePort
    val remoteAddress: String? get() = link.remoteAddress
    val isClosed: Boolean
        get() = closed || link.isClosed

    fun performHandshake(authorizePeer: (SwarmPeerCard) -> Boolean): SwarmSession {
        synchronized(handshakeLock) {
            session?.let { return it }
            runCatching {
                link.setTimeout(link.handshakeTimeoutMs)
                link.configureNoDelay()
            }
            try {
                if (initiator) {
                    performInitiator(authorizePeer)
                } else {
                    performResponder(authorizePeer)
                }
            } catch (e: SwarmProtocolException) {
                close()
                throw e
            } catch (e: IOException) {
                close()
                throw SwarmProtocolException("Fallo de red durante el handshake")
            } catch (e: Exception) {
                close()
                throw SwarmProtocolException("Handshake rechazado")
            }
            val established = session ?: run {
                close()
                throw SwarmProtocolException("Handshake incompleto")
            }
            runCatching { link.clearTimeout() }
            return established
        }
    }

    private fun performInitiator(authorizePeer: (SwarmPeerCard) -> Boolean) {
        val start = SwarmHandshake.startInitiator(identity)
        writeWire(SwarmWireMessage(kind = "hello", hello = start.localHello))
        val responderHello = readHelloFrame()
        SwarmHandshake.validateHello(responderHello, identity.peerId)
        if (!authorizePeer(responderHello.card)) {
            throw SwarmProtocolException("Par no autorizado")
        }
        val material = SwarmHandshake.finishInitiator(identity, start, responderHello)
        writeWire(SwarmWireMessage(kind = "proof", proof = material.proof))
        val proofMsg = readWireKind("proof")
        if (!SwarmHandshake.verifyProof(material.peerCard, material.transcript, proofMsg.proof.orEmpty())) {
            throw SwarmProtocolException("Prueba de identidad del par inválida")
        }
        peerCard = material.peerCard
        session = material.session
    }

    private fun performResponder(authorizePeer: (SwarmPeerCard) -> Boolean) {
        val initiatorHello = readHelloFrame()
        SwarmHandshake.validateHello(initiatorHello, identity.peerId)
        if (!authorizePeer(initiatorHello.card)) {
            throw SwarmProtocolException("Par no autorizado")
        }
        val material = SwarmHandshake.respond(identity, initiatorHello)
        writeWire(SwarmWireMessage(kind = "hello", hello = material.localHello))
        writeWire(SwarmWireMessage(kind = "proof", proof = material.proof))
        val proofMsg = readWireKind("proof")
        if (!SwarmHandshake.verifyProof(material.peerCard, material.transcript, proofMsg.proof.orEmpty())) {
            throw SwarmProtocolException("Prueba de identidad del par inválida")
        }
        peerCard = material.peerCard
        session = material.session
    }

    private fun readHelloFrame(): SwarmHello {
        val msg = readWireKind("hello")
        return msg.hello ?: throw SwarmProtocolException("Hello vacío")
    }

    private fun readWireKind(expected: String): SwarmWireMessage {
        val msg = readWire() ?: throw SwarmProtocolException("Conexión cerrada antes de tiempo")
        if (msg.kind != expected) throw SwarmProtocolException("Se esperaba $expected y llegó ${msg.kind}")
        return msg
    }

    private fun readWire(): SwarmWireMessage? {
        val frame = SwarmFraming.readFrame(input) ?: return null
        return SwarmWireCodec.parse(frame)
    }

    private fun writeWire(message: SwarmWireMessage) {
        synchronized(writeLock) {
            SwarmFraming.writeFrame(output, SwarmWireCodec.encode(message))
        }
    }

    /** Sella y envía un dato cifrado; null si el mensaje no cabe o la conexión falló. */
    fun sendData(type: String, payload: String, ttlMs: Long = SWARM_DEFAULT_TTL_MS): SwarmEnvelope? {
        if (isClosed) return null
        val active = session ?: return null
        val envelope = try {
            active.seal(type = type, payload = payload, nowMs = clockMs(), ttlMs = ttlMs)
        } catch (e: SwarmProtocolException) {
            return null
        }
        return try {
            writeWire(SwarmWireMessage(kind = "data", envelope = envelope))
            envelope
        } catch (e: Exception) {
            close()
            null
        }
    }

    fun readDataEnvelope(): SwarmEnvelope? {
        val msg = readWire() ?: return null
        if (msg.kind != "data") throw SwarmProtocolException("Frame inesperado en sesión: ${msg.kind}")
        return msg.envelope ?: throw SwarmProtocolException("Dato sin sobre")
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { link.close() }
        runCatching { onClosed?.invoke(this) }
    }
}

/**
 * Servidor TCP local para conexiones entrantes de otros MUR. Acepta, ejecuta
 * el handshake en coroutines de IO y entrega conexiones verificadas al hub.
 */
class SwarmTcpServer(
    private val identityProvider: () -> SwarmOwnIdentity,
    private val authorizePeer: (SwarmPeerCard, remoteHost: String?, remotePort: Int?) -> Boolean,
    private val onConnection: (SwarmConnection) -> Unit,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onRejected: (String) -> Unit = {},
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var serverSocket: ServerSocket? = null
    private val connections = ConcurrentHashMap.newKeySet<SwarmConnection>()
    private val activeCount = AtomicInteger(0)
    @Volatile
    private var running = false

    val port: Int
        get() = synchronized(lock) { serverSocket?.localPort ?: 0 }

    fun start(bindPort: Int = 0): Int {
        synchronized(lock) {
            if (running) return serverSocket?.localPort ?: 0
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(bindPort))
            serverSocket = socket
            running = true
            scope.launch { acceptLoop(socket) }
            return socket.localPort
        }
    }

    private suspend fun acceptLoop(server: ServerSocket) {
        while (running && scope.isActive) {
            val socket = try {
                server.accept()
            } catch (e: Exception) {
                if (!running) break else continue
            }
            if (activeCount.incrementAndGet() > SWARM_MAX_CONNECTIONS) {
                activeCount.decrementAndGet()
                runCatching { socket.close() }
                continue
            }
            scope.launch {
                var conn: SwarmConnection? = null
                try {
                    conn = SwarmConnection(
                        socket = socket,
                        identity = identityProvider(),
                        initiator = false,
                        clockMs = clockMs,
                        onClosed = { closedConn ->
                            activeCount.decrementAndGet()
                            connections.remove(closedConn)
                        },
                    )
                    conn.performHandshake { card ->
                        authorizePeer(card, conn.remoteHost, conn.remotePort)
                    }
                    if (!running) {
                        conn.close()
                        return@launch
                    }
                    connections += conn
                    onConnection(conn)
                } catch (e: Exception) {
                    onRejected(e.message ?: "Conexión entrante rechazada")
                    if (conn != null) {
                        conn.close()
                    } else {
                        activeCount.decrementAndGet()
                        runCatching { socket.close() }
                    }
                }
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            running = false
            runCatching { serverSocket?.close() }
            serverSocket = null
        }
        connections.forEach { runCatching { it.close() } }
        connections.clear()
        scope.cancel()
    }
}
