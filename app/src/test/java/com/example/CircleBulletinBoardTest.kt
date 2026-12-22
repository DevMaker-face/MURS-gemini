package com.example

import com.example.capabilities.networking.BoardReply
import com.example.capabilities.networking.BulletinKind
import com.example.capabilities.networking.CircleBulletinPost
import com.example.capabilities.networking.DeferredAlertKind
import com.example.capabilities.networking.DeferredPresenceAlert
import com.example.capabilities.networking.NetworkingRequestStatus
import com.example.capabilities.networking.NetworkingWirePacket
import com.example.capabilities.networking.SearchChannel
import com.example.capabilities.networking.UserNetworkingManager
import com.example.capabilities.networking.UserNetworkingMatcher
import com.example.capabilities.networking.UserPublicNetworkingProfile
import com.example.capabilities.swarm.SwarmInboxCategory
import com.example.capabilities.swarm.SwarmInboxMessage
import com.example.capabilities.swarm.inboxCategory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CircleBulletinBoardTest {

    @Test
    fun classifySearchChannel_separatesWebCircleAndBoth() {
        assertEquals(
            SearchChannel.WEB,
            UserNetworkingMatcher.classifySearchChannel("Busca oportunidades de trabajo en internet y Google"),
        )
        assertEquals(
            SearchChannel.CIRCLE_BOARD,
            UserNetworkingMatcher.classifySearchChannel("Publica en el tablón de tu círculo de MURs"),
        )
        assertEquals(
            SearchChannel.BOTH,
            UserNetworkingMatcher.classifySearchChannel("Busca oportunidades laborales en internet y en tu círculo"),
        )
        assertEquals(
            SearchChannel.BOTH,
            UserNetworkingMatcher.classifySearchChannel("Busca oportunidades laborales para mí según mi perfil"),
        )
        assertTrue(UserNetworkingMatcher.isJobOpportunitySearch("Busca oportunidades laborales para mí según mi perfil"))
        assertFalse(UserNetworkingMatcher.isJobOpportunitySearch("Qué tiempo hace hoy en Santiago"))
    }

    @Test
    fun publishBulletinPost_stripsPrivatePiiAndReportsHonestDeliveryCount() = runTest {
        val sentPackets = mutableListOf<NetworkingWirePacket>()
        val mgr = UserNetworkingManager(
            clockMs = { 1_000_000L },
            localPeerIdProvider = { "mur_self" },
            localMurNameProvider = { "MUR-Norte" },
            broadcastPacket = { pkt ->
                sentPackets += pkt
                0 // 0 peers online right now!
            },
        )

        val result = mgr.publishBulletinPost(
            kind = BulletinKind.SEEKING_WORK,
            title = "Busco proyectos Kotlin y Android",
            summary = "Disponible remoto. Escríbeme a maria@correo.com o +56912345678.",
        )

        assertEquals(0, result.deliveredToPeers)
        assertTrue(result.queuedForSync)
        assertTrue(result.strippedPii)
        assertFalse(result.post.summary.contains("maria@correo.com"))
        assertFalse(result.post.summary.contains("+56912345678"))
        assertTrue(result.factualReportEs().contains("0 MUR(s) en línea"))
        assertTrue(result.factualReportEs().contains("distinto de una búsqueda web"))
        assertEquals(1, sentPackets.size)
        assertEquals("board_publish", sentPackets.first().kind)
        assertFalse(sentPackets.first().boardPost?.summary?.contains("maria@correo.com") == true)
    }

    @Test
    fun publishJobSearchFromProfile_returnsNullWhenUnconfiguredAndPublishesWhenReady() = runTest {
        val mgr = UserNetworkingManager(
            clockMs = { 2_000_000L },
            localPeerIdProvider = { "mur_a" },
            localMurNameProvider = { "MUR-Alfa" },
            broadcastPacket = { 2 },
        )

        assertNull(mgr.publishJobSearchFromProfile())

        mgr.saveLocalPublicProfile(
            UserPublicNetworkingProfile(
                publicDisplayName = "Diego",
                headline = "Ingeniero Android Kotlin",
                skills = listOf("Kotlin", "Jetpack Compose", "Coroutines"),
                zoneOrCity = "Santiago",
                discoverableInCircle = true,
            ),
            announceToCircle = false,
        )

        val res = mgr.publishJobSearchFromProfile()
        assertNotNull(res)
        assertEquals(BulletinKind.SEEKING_WORK, res!!.post.kind)
        assertEquals(2, res.deliveredToPeers)
        assertTrue(res.post.title.contains("Ingeniero Android Kotlin"))
        assertTrue(res.factualReportEs().contains("2 MUR(s) en línea"))
    }

    @Test
    fun boardSync_storeAndForwardDeliversActivePostsAndSkipsExpiredOnes() = runTest {
        var now = 10_000_000L
        val sentToPeer = mutableListOf<Pair<String, NetworkingWirePacket>>()
        val mgr = UserNetworkingManager(
            clockMs = { now },
            localPeerIdProvider = { "mur_a" },
            localMurNameProvider = { "MUR-Alfa" },
            sendPacketToPeer = { peerId, pkt ->
                sentToPeer += peerId to pkt
                true
            },
            broadcastPacket = { 0 },
        )

        // Post 1: TTL 1 day
        mgr.publishBulletinPost(
            kind = BulletinKind.SEEKING_WORK,
            title = "Anuncio corto",
            summary = "Desarrollador Android",
            ttlDays = 1,
        )
        // Post 2: TTL 7 days
        mgr.publishBulletinPost(
            kind = BulletinKind.OFFERING_SERVICE,
            title = "Reparación eléctrica",
            summary = "Tableros y enchufes domiciliarios",
            ttlDays = 7,
        )

        // Advance clock by 2 days -> Post 1 expired, Post 2 active
        now += 2L * 86_400_000L
        val syncedCount = mgr.syncBoardWithPeer("mur_b")

        assertEquals(1, syncedCount)
        assertEquals(1, sentToPeer.size)
        assertEquals("mur_b", sentToPeer.first().first)
        assertEquals("board_sync", sentToPeer.first().second.kind)
        assertEquals(1, sentToPeer.first().second.boardPosts.size)
        assertEquals("Reparación eléctrica", sentToPeer.first().second.boardPosts.first().title)
    }

    @Test
    fun inboundOpportunity_matchesLocalSeekingWorkAndRepliesWithoutPrivatePii() = runTest {
        val outbound = mutableListOf<NetworkingWirePacket>()
        val deliveredAlerts = mutableListOf<DeferredPresenceAlert>()
        val now = 5_000_000L

        val mgr = UserNetworkingManager(
            clockMs = { now },
            localPeerIdProvider = { "mur_dev" },
            localMurNameProvider = { "MUR-Dev" },
            sendPacketToPeer = { _, pkt ->
                outbound += pkt
                true
            },
            broadcastPacket = { 0 },
            onDeliverAlert = { alert, _ -> deliveredAlerts += alert },
            isUserPresentNow = { true },
        )

        mgr.saveLocalPublicProfile(
            UserPublicNetworkingProfile(
                publicDisplayName = "Carla",
                headline = "Desarrolladora Kotlin Senior",
                skills = listOf("Kotlin", "Android", "Compose"),
                discoverableInCircle = true,
            ),
            announceToCircle = false,
        )
        mgr.publishJobSearchFromProfile()

        val peerOpportunity = CircleBulletinPost(
            id = "brd_opp_1",
            authorPeerId = "mur_emp",
            authorMurName = "MUR-Empresa",
            authorPublicName = "Laura",
            kind = BulletinKind.OPPORTUNITY,
            title = "Se busca desarrollador Kotlin Android",
            summary = "Proyecto remoto de 6 meses. Tel privado +56999887766",
            createdAtMs = now,
            updatedAtMs = now,
            expiresAtMs = now + 86_400_000L,
        )

        mgr.handleInboundPacket(
            peerId = "mur_emp",
            peerMurName = "MUR-Empresa",
            packet = NetworkingWirePacket(
                kind = "board_publish",
                boardPost = peerOpportunity,
                sentAtMs = now,
            ),
        )

        val storedOpp = mgr.state.value.bulletinPosts.firstOrNull { it.id == "brd_opp_1" }
        assertNotNull(storedOpp)
        assertFalse(storedOpp!!.summary.contains("+56999887766"))

        val replyPkt = outbound.firstOrNull { it.kind == "board_reply" }
        assertNotNull(replyPkt)
        assertEquals("brd_opp_1", replyPkt!!.boardReply!!.postId)
        assertTrue(replyPkt.boardReply!!.message.contains("Carla"))
        assertNull(replyPkt.contact)

        assertTrue(deliveredAlerts.any { it.kind == DeferredAlertKind.BOARD_MATCH_FOUND })
    }

    @Test
    fun buildPromptDigest_enforcesChannelSeparationAndHonesty() {
        val mgr = UserNetworkingManager()
        val digest = mgr.buildPromptDigest()
        assertTrue(digest.contains("web_search"))
        assertTrue(digest.contains("circle_board"))
        assertTrue(digest.contains("Tablón"))
        assertTrue(digest.contains("deliveredToPeers"))
    }

    @Test
    fun requestContactForBoardReply_sendsTargetedContactReqWithoutBroadcast() = runTest {
        val directSent = mutableListOf<Pair<String, NetworkingWirePacket>>()
        var broadcastCalls = 0
        val now = 8_000_000L
        val mgr = UserNetworkingManager(
            clockMs = { now },
            localPeerIdProvider = { "mur_self" },
            localMurNameProvider = { "MUR-Propio" },
            sendPacketToPeer = { peerId, pkt ->
                directSent += peerId to pkt
                true
            },
            broadcastPacket = {
                broadcastCalls++
                1
            },
        )
        val post = CircleBulletinPost(
            id = "brd_work_7",
            authorPeerId = "mur_self",
            authorMurName = "MUR-Propio",
            authorPublicName = "Ana",
            kind = BulletinKind.SEEKING_WORK,
            title = "Busco rol Kotlin Senior",
            summary = "Compose y Coroutines",
            isMine = true,
            createdAtMs = now,
            expiresAtMs = now + 86_400_000L,
        )
        val reply = BoardReply(
            id = "rep_42",
            postId = "brd_work_7",
            fromPeerId = "mur_hr",
            fromMurName = "MUR-HR",
            fromPublicName = "Roberto",
            message = "Tenemos vacante remota Kotlin",
            matchScore = 88,
            receivedAtMs = now,
        )

        val ok = mgr.requestContactForBoardReply(post, reply)
        assertTrue(ok)
        assertEquals(0, broadcastCalls)
        assertEquals(1, directSent.size)
        assertEquals("mur_hr", directSent.first().first)
        assertEquals("contact_req", directSent.first().second.kind)
        val tracked = mgr.state.value.requests.firstOrNull { it.source == "bulletin_board" }
        assertNotNull(tracked)
        assertEquals(NetworkingRequestStatus.AWAITING_PEER_AUTH, tracked!!.status)
        assertEquals("mur_hr", tracked.candidates.first().peerId)
    }

    @Test
    fun requestContactForBoardPost_targetsAuthorPeerDirectly() = runTest {
        val directSent = mutableListOf<Pair<String, NetworkingWirePacket>>()
        val now = 9_000_000L
        val mgr = UserNetworkingManager(
            clockMs = { now },
            localPeerIdProvider = { "mur_self" },
            localMurNameProvider = { "MUR-Propio" },
            sendPacketToPeer = { peerId, pkt ->
                directSent += peerId to pkt
                true
            },
        )
        val peerPost = CircleBulletinPost(
            id = "brd_opp_9",
            authorPeerId = "mur_lead",
            authorMurName = "MUR-Lead",
            authorPublicName = "Sofía",
            kind = BulletinKind.OPPORTUNITY,
            title = "Desarrollador Android freelance",
            summary = "3 meses remoto",
            isMine = false,
            createdAtMs = now,
            expiresAtMs = now + 86_400_000L,
        )

        val ok = mgr.requestContactForBoardPost(peerPost)
        assertTrue(ok)
        assertEquals(1, directSent.size)
        assertEquals("mur_lead", directSent.first().first)
        assertEquals("contact_req", directSent.first().second.kind)
    }

    @Test
    fun swarmInboxCategory_classifiesBoardNetworkingAndMessages() {
        val chatMsg = SwarmInboxMessage("1", "p1", "MUR-1", "Hola!", 100L, "OK")
        val boardMsg = SwarmInboxMessage("2", "p1", "MUR-1", "→ [Busco trabajo] Kotlin", 200L, "Tablón · Enviado")
        val boardSync = SwarmInboxMessage("3", "p1", "MUR-1", "← Sync 2 anuncios", 300L, "Tablón · Sync recibido")
        val netMsg = SwarmInboxMessage("4", "p1", "MUR-1", "→ Solicitud contacto", 400L, "Networking · Prioridad")
        val warnMsg = SwarmInboxMessage("5", "p1", "MUR-1", "Mensaje raro", 500L, "Aviso: spam")

        assertEquals(SwarmInboxCategory.MESSAGES, chatMsg.inboxCategory())
        assertEquals(SwarmInboxCategory.BOARD, boardMsg.inboxCategory())
        assertEquals(SwarmInboxCategory.BOARD, boardSync.inboxCategory())
        assertEquals(SwarmInboxCategory.NETWORKING, netMsg.inboxCategory())
        assertEquals(SwarmInboxCategory.MESSAGES, warnMsg.inboxCategory())
    }
}
