package com.example

import com.example.capabilities.swarm.CloseableSubscription
import com.example.capabilities.swarm.RelayTransportIo
import com.example.capabilities.swarm.RemotePacketChunker
import com.example.capabilities.swarm.RemoteReassemblyBuffer
import com.example.capabilities.swarm.RemoteTopicDirectory
import com.example.capabilities.swarm.SWARM_MAX_FRAME_BYTES
import com.example.capabilities.swarm.SwarmBtBeaconCodec
import com.example.capabilities.swarm.SwarmConnection
import com.example.capabilities.swarm.SwarmFraming
import com.example.capabilities.swarm.SwarmIdentityManager
import com.example.capabilities.swarm.SwarmInviteCardCodec
import com.example.capabilities.swarm.SwarmPeerRegistry
import com.example.capabilities.swarm.SwarmPeerUpsert
import com.example.capabilities.swarm.SwarmProtocolException
import com.example.capabilities.swarm.SwarmRemoteTransport
import com.example.capabilities.swarm.SwarmTransportKind
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SwarmTransportAndRemoteTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun btBeaconCodec_roundTripsCompact25BytesAndRejectsInvalid() {
        val id = SwarmIdentityManager(tmp.newFolder("btId")).loadOrCreate()
        val payload = SwarmBtBeaconCodec.encode(id.card, l2capPsm = 192)
        assertEquals(SwarmBtBeaconCodec.PAYLOAD_SIZE, payload.size)

        val decoded = SwarmBtBeaconCodec.decode(payload)
        assertNotNull(decoded)
        assertEquals(id.peerId, decoded!!.peerId)
        assertEquals(id.card.fingerprint.take(8), decoded.fingerprintPrefix)
        assertEquals(192, decoded.l2capPsm)

        val zeroPsm = SwarmBtBeaconCodec.decode(SwarmBtBeaconCodec.encode(id.card, 0))
        assertEquals(0, zeroPsm?.l2capPsm)

        assertNull(SwarmBtBeaconCodec.decode(null))
        assertNull(SwarmBtBeaconCodec.decode(payload.copyOf(20)))
        val badMagic = payload.copyOf().apply { this[0] = 0x00 }
        assertNull(SwarmBtBeaconCodec.decode(badMagic))
    }

    @Test
    fun remoteTopicAndUrlValidation_enforcesHttpsAndSsrfSafety() {
        val topic1 = RemoteTopicDirectory.inboxTopic("11111111-1111-1111-1111-111111111111", "abcd".repeat(8))
        val topic2 = RemoteTopicDirectory.inboxTopic("11111111-1111-1111-1111-111111111111", "abcd".repeat(8))
        assertEquals(topic1, topic2)
        assertTrue(topic1.startsWith("mur1_"))
        assertTrue(topic1.length <= 36)

        assertEquals("https://ntfy.sh", RemoteTopicDirectory.normalizeRelayUrl("https://ntfy.sh/"))
        assertNull(RemoteTopicDirectory.normalizeRelayUrl("http://ntfy.sh", allowLocalHttp = false))
        assertNull(RemoteTopicDirectory.normalizeRelayUrl("https://user:pass@ntfy.sh"))
        assertNull(RemoteTopicDirectory.normalizeRelayUrl("https://169.254.169.254/latest"))
        assertEquals(
            "http://127.0.0.1:8080",
            RemoteTopicDirectory.normalizeRelayUrl("http://127.0.0.1:8080/", allowLocalHttp = true),
        )
    }

    @Test
    fun inviteCardCodec_roundTripsAndRejectsTamperedCards() {
        val id = SwarmIdentityManager(tmp.newFolder("cardId")).loadOrCreate()
        val encoded = SwarmInviteCardCodec.encode(id.card, "https://ntfy.sh/")
        assertTrue(encoded.startsWith("mur-card://v1/"))

        val decoded = SwarmInviteCardCodec.decode(encoded)
        assertEquals(id.card, decoded.card)
        assertEquals("https://ntfy.sh", decoded.relayUrl)

        var failed = false
        try {
            SwarmInviteCardCodec.decode("mur-card://v1/not_valid_base64!!!")
        } catch (_: SwarmProtocolException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun remoteChunkerAndReassembler_handlesMultiChunkOutOfOrder() {
        val text = "Mensaje largo de prueba ".repeat(220) // ~5.2 KB -> multiple chunks
        val frameOut = ByteArrayOutputStream()
        SwarmFraming.writeFrame(frameOut, text)
        val rawFrame = frameOut.toByteArray()

        val packets = RemotePacketChunker.splitFrame(
            sid = "sess1234",
            fromPid = "11111111-1111-1111-1111-111111111111",
            fromFp = "abcd".repeat(8),
            seq = 7,
            frameBytes = rawFrame,
        )
        assertTrue(packets.size >= 3)
        // Verify each serialized packet stays comfortably under ntfy.sh 4096 byte HTTP limit
        packets.forEach { pkt ->
            val wire = RemotePacketChunker.encodePacket(pkt)
            assertTrue("Packet too big (${wire.length})", wire.length < 3600)
            assertNotNull(RemotePacketChunker.decodePacket(wire))
        }

        val reassembler = RemoteReassemblyBuffer()
        // Feed in reverse order to test out-of-order reassembly
        var reassembled: ByteArray? = null
        packets.reversed().forEach { pkt ->
            val res = reassembler.push(pkt)
            if (pkt != packets.first()) assertNull(res) else reassembled = res
        }
        assertNotNull(reassembled)
        assertTrue(rawFrame.contentEquals(reassembled))
        assertTrue(rawFrame.size <= SWARM_MAX_FRAME_BYTES + 4)
    }

    @Test
    fun peerRegistry_persistsBluetoothAndRemoteAddresses() {
        val dir = tmp.newFolder("regTransports")
        val reg = SwarmPeerRegistry(dir)
        val peerId = SwarmIdentityManager(tmp.newFolder("peerBT")).loadOrCreate()

        val res = reg.upsertSeen(
            card = peerId.card,
            bluetoothAddress = "AA:BB:CC:DD:EE:FF",
            relayUrl = "https://ntfy.sh",
        )
        assertTrue(res is SwarmPeerUpsert.NewPending)

        val reloaded = SwarmPeerRegistry(dir).find(peerId.peerId)
        assertEquals("AA:BB:CC:DD:EE:FF", reloaded?.lastBluetoothAddress)
        assertEquals("https://ntfy.sh", reloaded?.lastRelayUrl)
    }

    private class InMemoryRelayIo : RelayTransportIo {
        private val topics = ConcurrentHashMap<String, LinkedBlockingQueue<String>>()
        private val eof = "__EOF__"

        private fun queue(topic: String) = topics.computeIfAbsent(topic) { LinkedBlockingQueue() }

        override fun publish(relayUrl: String, topic: String, body: String) {
            val ndjson = kotlinx.serialization.json.Json.encodeToString(
                JsonObject(
                    mapOf(
                        "id" to JsonPrimitive("evt_" + System.nanoTime()),
                        "event" to JsonPrimitive("message"),
                        "topic" to JsonPrimitive(topic),
                        "message" to JsonPrimitive(body),
                    ),
                ),
            )
            queue(topic).offer(ndjson)
        }

        override fun openSubscribeStream(relayUrl: String, topic: String, since: String): CloseableSubscription {
            val q = queue(topic)
            q.offer("""{"id":"open1","event":"open","topic":"$topic"}""")
            return object : CloseableSubscription {
                @Volatile
                private var closed = false
                override fun readLine(): String? {
                    if (closed) return null
                    val next = q.take()
                    return if (next == eof || closed) null else next
                }

                override fun close() {
                    closed = true
                    q.offer(eof)
                }
            }
        }
    }

    @Test
    fun remoteTransport_endToEndHandshakeAndEncryptedChatAndChannelMessage() {
        runBlocking {
            val relayIo = InMemoryRelayIo()
            val idA = SwarmIdentityManager(tmp.newFolder("remA")).loadOrCreate()
            val idB = SwarmIdentityManager(tmp.newFolder("remB")).loadOrCreate()

            val connBRef = AtomicReference<SwarmConnection>()
            val connBLatch = CountDownLatch(1)

            val transportA = SwarmRemoteTransport(
                identityProvider = { idA },
                isBlocked = { _, _ -> false },
                peerRelayProvider = { "https://ntfy.sh" },
                authorizePeer = { _, _ -> true },
                onConnection = { _ -> },
                onStatusChanged = { _, _ -> },
                io = relayIo,
            )
            val transportB = SwarmRemoteTransport(
                identityProvider = { idB },
                isBlocked = { _, _ -> false },
                peerRelayProvider = { "https://ntfy.sh" },
                authorizePeer = { _, _ -> true },
                onConnection = { conn ->
                    connBRef.set(conn)
                    connBLatch.countDown()
                },
                onStatusChanged = { _, _ -> },
                io = relayIo,
            )

            transportA.start("https://ntfy.sh")
            transportB.start("https://ntfy.sh")

            try {
                val recB = com.example.capabilities.swarm.SwarmPeerRecord(
                    card = idB.card,
                    lastRelayUrl = "https://ntfy.sh",
                )
                val connA = transportA.connectSync(recB)
                assertNotNull("La conexión remota iniciadora debe completar handshake", connA)
                assertEquals(SwarmTransportKind.REMOTE, connA!!.transportKind)
                assertTrue(connBLatch.await(8, TimeUnit.SECONDS))
                val connB = connBRef.get()
                assertNotNull(connB)

                assertEquals(connA.session!!.sas, connB!!.session!!.sas)

                // Chat cifrado multi-fragmento (>3KB) por relay
                val largeChat = "Mensaje remoto E2EE " + "abc123 ".repeat(450)
                val sent = connA.sendData("chat", largeChat)
                assertNotNull(sent)
                val env1 = connB.readDataEnvelope()
                assertNotNull(env1)
                val openedChat = connB.session!!.open(env1!!, System.currentTimeMillis())
                assertEquals("chat", openedChat.type)
                assertEquals(largeChat, openedChat.text)

                // Mensaje de canal cifrado (ALLOWED_TYPES incluye channel_message)
                val chSent = connB.sendData("channel_message", "__CHANNEL_MSG__c1|Canal|Hola grupo remoto")
                assertNotNull(chSent)
                val env2 = connA.readDataEnvelope()
                assertNotNull(env2)
                val openedChannel = connA.session!!.open(env2!!, System.currentTimeMillis())
                assertEquals("channel_message", openedChannel.type)
                assertTrue(openedChannel.text.contains("Hola grupo remoto"))
            } finally {
                transportA.close()
                transportB.close()
            }
        }
    }

    @Test
    fun remoteProviderAndExtendedInviteCard_roundTripCleanly() {
        assertEquals(
            com.example.capabilities.swarm.SwarmRemoteProvider.FIREBASE,
            com.example.capabilities.swarm.SwarmRemoteProvider.fromId("firebase"),
        )
        assertEquals(
            com.example.capabilities.swarm.SwarmRemoteProvider.MQTT,
            com.example.capabilities.swarm.SwarmRemoteProvider.fromId("MQTT"),
        )
        assertEquals(
            com.example.capabilities.swarm.SwarmRemoteProvider.HTTPS_RELAY,
            com.example.capabilities.swarm.SwarmRemoteProvider.fromId("https"),
        )
        assertEquals(
            com.example.capabilities.swarm.SwarmRemoteProvider.FIREBASE,
            com.example.capabilities.swarm.SwarmRemoteProvider.fromId("unknown-provider"),
        )

        val id = SwarmIdentityManager(tmp.newFolder("cardExt")).loadOrCreate()
        val encoded = SwarmInviteCardCodec.encode(
            card = id.card,
            relayUrl = "https://ntfy.sh",
            firebaseUid = "uid_google_123",
            mqttHost = "broker.emqx.io",
            mqttPort = 8883,
            mqttPrefix = "mur-swarm/v1",
        )
        val decoded = SwarmInviteCardCodec.decode(encoded)
        assertEquals(id.card, decoded.card)
        assertEquals("uid_google_123", decoded.firebaseUid)
        assertEquals("broker.emqx.io", decoded.mqttHost)
        assertEquals(8883, decoded.mqttPort)
        assertEquals("mur-swarm/v1", decoded.mqttPrefix)
    }

    @Test
    fun mqttBrokerConfigAndCodec_validateAndRoundTripPackets() {
        val valid = com.example.capabilities.swarm.MqttBrokerConfig.normalize(
            host = " broker.emqx.io ",
            port = 8883,
            useTls = true,
            username = " mur_user ",
            password = "secret",
            topicPrefix = "/mur-swarm/v1/",
        )
        assertNotNull(valid)
        assertEquals("broker.emqx.io", valid!!.host)
        assertEquals(8883, valid.port)
        assertTrue(valid.useTls)
        assertEquals("mur_user", valid.username)
        assertEquals("secret", valid.password)
        assertEquals("mur-swarm/v1", valid.topicPrefix)

        assertNull(com.example.capabilities.swarm.MqttBrokerConfig.normalize("169.254.169.254", 8883, true))
        assertNull(com.example.capabilities.swarm.MqttBrokerConfig.normalize("broker.emqx.io", 0, true))
        assertNull(com.example.capabilities.swarm.MqttBrokerConfig.normalize("broker.emqx.io:8883", 8883, true))
        assertNull(com.example.capabilities.swarm.MqttBrokerConfig.normalize("broker.emqx.io", 8883, true, topicPrefix = "bad/#"))
        assertNull(com.example.capabilities.swarm.MqttBrokerConfig.normalize("broker.emqx.io", 8883, true, topicPrefix = "bad/+/t"))

        val connectBytes = com.example.capabilities.swarm.Mqtt311Codec.encodeConnect(
            clientId = "mur-test",
            username = "u1",
            password = "p1",
        )
        assertEquals(0x10, connectBytes[0].toInt() and 0xFF)
        assertEquals(0xE0, com.example.capabilities.swarm.Mqtt311Codec.encodeDisconnect()[0].toInt() and 0xFF)
        assertEquals(0xC0, com.example.capabilities.swarm.Mqtt311Codec.encodePingreq()[0].toInt() and 0xFF)

        val pubBytes = com.example.capabilities.swarm.Mqtt311Codec.encodePublish(
            topic = "mur-swarm/v1/mur1_abc",
            payload = "hola-mqtt".toByteArray(Charsets.UTF_8),
            qos = 1,
            packetId = 42,
        )
        val parsed = com.example.capabilities.swarm.Mqtt311Codec.readPacket(pubBytes.inputStream())
            as com.example.capabilities.swarm.MqttIncomingPacket.Publish
        assertEquals("mur-swarm/v1/mur1_abc", parsed.topic)
        assertEquals(1, parsed.qos)
        assertEquals(42, parsed.packetId)
        assertEquals("hola-mqtt", String(parsed.payload, Charsets.UTF_8))
    }

    /** Mini broker MQTT 3.1.1 en memoria sobre sockets loopback para probar SwarmMqttTransport de extremo a extremo. */
    private class LoopbackMqttBroker : java.io.Closeable {
        private val server = java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        private val subscriptions = ConcurrentHashMap<String, java.util.concurrent.CopyOnWriteArrayList<java.io.OutputStream>>()
        private val clientSockets = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        @Volatile
        private var closed = false

        val port: Int get() = server.localPort

        init {
            Thread {
                while (!closed) {
                    val sock = runCatching { server.accept() }.getOrNull() ?: break
                    clientSockets.add(sock)
                    Thread { handleClient(sock) }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true }.start()
        }

        private fun handleClient(sock: java.net.Socket) {
            try {
                val input = java.io.BufferedInputStream(sock.getInputStream())
                val out = sock.getOutputStream()
                while (!closed) {
                    val header = input.read()
                    if (header < 0) break
                    val type = (header ushr 4) and 0x0F
                    val flags = header and 0x0F
                    var mult = 1
                    var remLen = 0
                    while (true) {
                        val b = input.read()
                        if (b < 0) return
                        remLen += (b and 0x7F) * mult
                        if ((b and 0x80) == 0) break
                        mult *= 128
                    }
                    val body = ByteArray(remLen)
                    var off = 0
                    while (off < remLen) {
                        val r = input.read(body, off, remLen - off)
                        if (r < 0) return
                        off += r
                    }
                    when (type) {
                        1 -> { // CONNECT -> CONNACK(0)
                            synchronized(out) {
                                out.write(byteArrayOf(0x20, 0x02, 0x00, 0x00))
                                out.flush()
                            }
                        }
                        3 -> { // PUBLISH -> route to subscribed topic outputs + PUBACK
                            val qos = (flags ushr 1) and 0x03
                            val tLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
                            var pos = 2
                            val topic = String(body, pos, tLen, Charsets.UTF_8)
                            pos += tLen
                            val pid = if (qos > 0) {
                                val id = ((body[pos].toInt() and 0xFF) shl 8) or (body[pos + 1].toInt() and 0xFF)
                                pos += 2
                                id
                            } else null
                            val payload = body.copyOfRange(pos, body.size)
                            if (qos > 0 && pid != null) {
                                synchronized(out) {
                                    out.write(com.example.capabilities.swarm.Mqtt311Codec.encodePuback(pid))
                                    out.flush()
                                }
                            }
                            subscriptions[topic]?.forEach { targetOut ->
                                val fwd = com.example.capabilities.swarm.Mqtt311Codec.encodePublish(
                                    topic = topic,
                                    payload = payload,
                                    qos = 1,
                                    packetId = 99,
                                )
                                runCatching {
                                    synchronized(targetOut) {
                                        targetOut.write(fwd)
                                        targetOut.flush()
                                    }
                                }
                            }
                        }
                        8 -> { // SUBSCRIBE -> SUBACK + register output
                            val pidHi = body[0]
                            val pidLo = body[1]
                            val tLen = ((body[2].toInt() and 0xFF) shl 8) or (body[3].toInt() and 0xFF)
                            val topic = String(body, 4, tLen, Charsets.UTF_8)
                            subscriptions.computeIfAbsent(topic) { java.util.concurrent.CopyOnWriteArrayList() }.add(out)
                            synchronized(out) {
                                out.write(byteArrayOf(0x90.toByte(), 0x03, pidHi, pidLo, 0x01))
                                out.flush()
                            }
                        }
                        12 -> { // PINGREQ -> PINGRESP
                            synchronized(out) {
                                out.write(byteArrayOf(0xD0.toByte(), 0x00))
                                out.flush()
                            }
                        }
                        14 -> break // DISCONNECT
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { sock.close() }
            }
        }

        override fun close() {
            closed = true
            runCatching { server.close() }
            clientSockets.forEach { runCatching { it.close() } }
        }
    }

    @Test
    fun mqttTransport_endToEndHandshakeAndEncryptedChatOverLoopbackBroker() {
        runBlocking {
            LoopbackMqttBroker().use { broker ->
                val idA = SwarmIdentityManager(tmp.newFolder("mqttA")).loadOrCreate()
                val idB = SwarmIdentityManager(tmp.newFolder("mqttB")).loadOrCreate()

                val statusALatch = CountDownLatch(1)
                val statusBLatch = CountDownLatch(1)
                val connBRef = AtomicReference<SwarmConnection>()
                val connBLatch = CountDownLatch(1)

                val connector = com.example.capabilities.swarm.MqttSocketConnector { cfg ->
                    java.net.Socket("127.0.0.1", cfg.port).apply { soTimeout = 15_000 }
                }
                val transportA = com.example.capabilities.swarm.SwarmMqttTransport(
                    identityProvider = { idA },
                    isBlocked = { _, _ -> false },
                    authorizePeer = { true },
                    onConnection = { },
                    onStatusChanged = { connected, _ -> if (connected) statusALatch.countDown() },
                    connector = connector,
                )
                val transportB = com.example.capabilities.swarm.SwarmMqttTransport(
                    identityProvider = { idB },
                    isBlocked = { _, _ -> false },
                    authorizePeer = { true },
                    onConnection = { conn ->
                        connBRef.set(conn)
                        connBLatch.countDown()
                    },
                    onStatusChanged = { connected, _ -> if (connected) statusBLatch.countDown() },
                    connector = connector,
                )

                val cfg = com.example.capabilities.swarm.MqttBrokerConfig(
                    host = "127.0.0.1",
                    port = broker.port,
                    useTls = false,
                    topicPrefix = "mur-swarm/test",
                )
                transportA.start(cfg)
                transportB.start(cfg)

                try {
                    assertTrue("MQTT A debe conectarse al broker", statusALatch.await(5, TimeUnit.SECONDS))
                    assertTrue("MQTT B debe conectarse al broker", statusBLatch.await(5, TimeUnit.SECONDS))
                    // Breve margen para completar SUBSCRIBE tras status CONNECTED
                    Thread.sleep(150L)

                    val connA = transportA.connectSync(com.example.capabilities.swarm.SwarmPeerRecord(card = idB.card))
                    assertNotNull("SwarmMqttTransport debe completar handshake", connA)
                    assertEquals(SwarmTransportKind.REMOTE, connA!!.transportKind)
                    assertTrue(connBLatch.await(8, TimeUnit.SECONDS))
                    val connB = connBRef.get()
                    assertNotNull(connB)
                    assertEquals(connA.session!!.sas, connB!!.session!!.sas)

                    val payload = "Mensaje cifrado MQTT " + "xyz987 ".repeat(350)
                    assertNotNull(connA.sendData("chat", payload))
                    val env = connB.readDataEnvelope()
                    assertNotNull(env)
                    val opened = connB.session!!.open(env!!, System.currentTimeMillis())
                    assertEquals("chat", opened.type)
                    assertEquals(payload, opened.text)
                } finally {
                    transportA.close()
                    transportB.close()
                }
            }
        }
    }

    @Test
    fun deliverInboundFrame_reordersOutOfOrderFramesAndIgnoresDuplicates() {
        val scope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
        )
        val link = com.example.capabilities.swarm.RelaySwarmStreamLink(
            sid = "order-test",
            remoteHost = "firebase:test",
            sendFramePackets = { _, _ -> },
            onCloseCallback = {},
            watchdogScope = scope,
        )
        try {
            link.deliverInboundFrame(3, "THREE|".toByteArray(Charsets.UTF_8))
            link.deliverInboundFrame(2, "TWO|".toByteArray(Charsets.UTF_8))
            link.deliverInboundFrame(1, "ONE|".toByteArray(Charsets.UTF_8))
            // Duplicado tardío: debe ignorarse.
            link.deliverInboundFrame(1, "DUP|".toByteArray(Charsets.UTF_8))

            val buf = ByteArray(64)
            val collected = StringBuilder()
            while (collected.length < "ONE|TWO|THREE|".length) {
                val n = link.input.read(buf)
                assertTrue(n > 0)
                collected.append(String(buf, 0, n, Charsets.UTF_8))
            }
            assertEquals("ONE|TWO|THREE|", collected.toString())
        } finally {
            link.close()
            scope.cancel()
        }
    }

    @Test
    fun formatReceivedTime_formatsSameDayPreviousDayAndInvalid() {
        val zone = java.time.ZoneId.of("UTC")
        val nowMs = java.time.ZonedDateTime.of(2026, 12, 20, 22, 30, 0, 0, zone).toInstant().toEpochMilli()
        val sameDayMs = java.time.ZonedDateTime.of(2026, 12, 20, 9, 5, 0, 0, zone).toInstant().toEpochMilli()
        val prevDayMs = java.time.ZonedDateTime.of(2026, 12, 19, 14, 42, 0, 0, zone).toInstant().toEpochMilli()

        assertEquals("09:05", com.example.capabilities.swarm.SwarmHub.formatReceivedTime(sameDayMs, nowMs, zone))
        assertEquals("19/12 14:42", com.example.capabilities.swarm.SwarmHub.formatReceivedTime(prevDayMs, nowMs, zone))
        assertEquals("", com.example.capabilities.swarm.SwarmHub.formatReceivedTime(0L, nowMs, zone))
    }
}

