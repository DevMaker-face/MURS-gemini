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
}
