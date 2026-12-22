package com.example

import com.example.capabilities.agent.HierarchicalTurnQueue
import com.example.capabilities.agent.QueuedTurn
import com.example.capabilities.agent.TurnOrigin
import com.example.capabilities.networking.CandidateStatus
import com.example.capabilities.networking.ContactAuthStatus
import com.example.capabilities.networking.DeferredAlertKind
import com.example.capabilities.networking.DeferredPresenceAlert
import com.example.capabilities.networking.NetworkingCandidate
import com.example.capabilities.networking.NetworkingRequestStatus
import com.example.capabilities.networking.NetworkingWirePacket
import com.example.capabilities.networking.UserNetworkingManager
import com.example.capabilities.networking.UserNetworkingMatcher
import com.example.capabilities.networking.UserPrivateContactInfo
import com.example.capabilities.networking.UserPublicNetworkingProfile
import com.example.capabilities.sensors.DeviceOrientation
import com.example.capabilities.sensors.StudioEnvironmentSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserNetworkingTest {

    @Test
    fun hierarchicalTurnQueue_prioritizesUserThenNetworkingThenAgent() {
        val queue = HierarchicalTurnQueue()
        queue.enqueue(QueuedTurn(id = "a1", origin = TurnOrigin.AGENT, promptText = "charla normal", displayLabel = "agent"))
        queue.enqueue(QueuedTurn(id = "n1", origin = TurnOrigin.NETWORKING_PRIORITY, promptText = "networking urgente", displayLabel = "net"))
        queue.enqueue(QueuedTurn(id = "u1", origin = TurnOrigin.USER, promptText = "usuario", displayLabel = "user"))

        assertEquals(1, queue.pendingNetworkingCount())
        assertEquals("u1", queue.pollNext(allowAgent = true)?.id)
        assertEquals("n1", queue.pollNext(allowAgent = true)?.id)
        assertEquals("a1", queue.pollNext(allowAgent = true)?.id)
        assertNull(queue.pollNext(allowAgent = true))
    }

    @Test
    fun matcher_matchesDirectAndSpanishSynonymsAndRespectsVisibility() {
        val plumber = UserPublicNetworkingProfile(
            peerId = "peer_1",
            publicDisplayName = "Carlos",
            headline = "Gasfíter domiciliario",
            servicesOffered = listOf("reparación de fugas", "destapes"),
            skills = listOf("soldadura cobre", "llaves de agua"),
            discoverableInCircle = true,
        )
        val hiddenElectrician = UserPublicNetworkingProfile(
            peerId = "peer_2",
            publicDisplayName = "Ana",
            headline = "Electricista certificada",
            servicesOffered = listOf("reparación eléctrica"),
            discoverableInCircle = false,
        )

        val plumberMatch = UserNetworkingMatcher.scoreMatch("cañería rota", plumber)
        assertNotNull(plumberMatch)
        assertTrue(plumberMatch!!.score >= 14)

        assertNull(UserNetworkingMatcher.scoreMatch("servicio reparación eléctrica", hiddenElectrician))
    }

    @Test
    fun matcher_detectsNeedsFromChatAndCameraVision() {
        assertEquals(
            "reparación de cañería / gasfitería",
            UserNetworkingMatcher.detectNeedFromText("En la imagen se observa una cañería rota bajo el lavamanos", fromVision = true),
        )
        assertEquals(
            "servicio de reparación eléctrica",
            UserNetworkingMatcher.detectNeedFromText("Veo un enchufe quemado con chispas", fromVision = true),
        )
        assertNull(UserNetworkingMatcher.detectNeedFromText("Una taza de café sobre la mesa", fromVision = true))

        val chatNeed = UserNetworkingMatcher.detectNeedFromText("Necesito un servicio de reparación eléctrica en mi círculo", fromVision = false)
        assertNotNull(chatNeed)
        assertTrue(chatNeed!!.contains("electrica") || chatNeed.contains("reparacion"))
    }

    @Test
    fun matcher_classifiesVoiceResponsesForAuthAndDeclineReason() {
        val pendingAuth = com.example.capabilities.networking.IncomingContactAuthRequest(
            requestId = "req_1",
            requesterPeerId = "peer_a",
            requesterMurName = "MUR-A",
            requesterUserName = "Lucía",
            needSummary = "reparación eléctrica",
            status = ContactAuthStatus.PENDING_USER_AUTH,
        )
        assertTrue(
            UserNetworkingMatcher.classifyVoiceResponse("Sí, autorizo", pendingAuth, null)
                is UserNetworkingMatcher.VoiceNetworkingIntent.AuthorizeContactShare,
        )
        assertTrue(
            UserNetworkingMatcher.classifyVoiceResponse("No, no compartas mi contacto", pendingAuth, null)
                is UserNetworkingMatcher.VoiceNetworkingIntent.DeclineContactShare,
        )

        val awaitingReason = pendingAuth.copy(status = ContactAuthStatus.AWAITING_DECLINE_REASON)
        val reasonIntent = UserNetworkingMatcher.classifyVoiceResponse("Estoy de viaje esta semana", awaitingReason, null)
        assertTrue(reasonIntent is UserNetworkingMatcher.VoiceNetworkingIntent.ProvideDeclineReason)
        assertEquals("Estoy de viaje esta semana", (reasonIntent as UserNetworkingMatcher.VoiceNetworkingIntent.ProvideDeclineReason).reason)
    }

    @Test
    fun networkingManager_neverSharesPrivateContactWithoutExplicitAuth_andSendsDeclineReason() = runTest {
        val sentPackets = mutableListOf<Pair<String, NetworkingWirePacket>>()
        val alerts = mutableListOf<DeferredPresenceAlert>()
        var now = 1_000L

        val provider = UserNetworkingManager(
            store = null,
            clockMs = { now },
            sendPacketToPeer = { peerId, pkt ->
                sentPackets += peerId to pkt
                true
            },
            localPeerIdProvider = { "provider_peer" },
            localMurNameProvider = { "MUR-Pro" },
            onDeliverAlert = { alert, _ -> alerts += alert },
            isUserPresentNow = { true },
        )

        provider.saveLocalPublicProfile(
            UserPublicNetworkingProfile(
                publicDisplayName = "Mario",
                headline = "Electricista",
                servicesOffered = listOf("reparación eléctrica", "tableros"),
                discoverableInCircle = true,
            ),
            announceToCircle = false,
        )
        provider.saveLocalPrivateContact(
            UserPrivateContactInfo(phone = "+56912345678", whatsapp = "+56912345678", email = "mario@privado.cl"),
        )

        // Step 1: search_req replies with public candidate ONLY (no contact info)
        provider.handleInboundPacket(
            peerId = "requester_peer",
            peerMurName = "MUR-Req",
            packet = NetworkingWirePacket(kind = "search_req", requestId = "r1", query = "servicio reparación eléctrica"),
        )
        val hitPacket = sentPackets.last().second
        assertEquals("search_hit", hitPacket.kind)
        assertNull(hitPacket.contact)
        assertNull(hitPacket.candidate?.sharedContact)

        // Step 2: contact_req asks user for authorization — private contact NOT sent yet
        val packetsBeforeAuth = sentPackets.size
        provider.handleInboundPacket(
            peerId = "requester_peer",
            peerMurName = "MUR-Req",
            packet = NetworkingWirePacket(
                kind = "contact_req",
                requestId = "r1",
                requesterName = "Elena",
                needSummary = "servicio reparación eléctrica",
            ),
        )
        assertEquals(packetsBeforeAuth, sentPackets.size)
        assertEquals(ContactAuthStatus.PENDING_USER_AUTH, provider.state.value.activeAuthPending?.status)
        assertEquals(DeferredAlertKind.INCOMING_CONTACT_AUTH, alerts.last().kind)

        // Step 3a: decline -> enters AWAITING_DECLINE_REASON -> sends reason
        provider.beginDeclineIncomingContact("r1")
        assertEquals(ContactAuthStatus.AWAITING_DECLINE_REASON, provider.state.value.activeAuthPending?.status)
        provider.finalizeDeclineIncomingContact("r1", "Sin agenda esta semana")
        val declinePacket = sentPackets.last().second
        assertEquals("contact_res", declinePacket.kind)
        assertEquals(false, declinePacket.granted)
        assertNull(declinePacket.contact)
        assertEquals("Sin agenda esta semana", declinePacket.declineReason)

        // Step 3b: new request authorized -> sends private contact
        provider.handleInboundPacket(
            peerId = "requester_peer",
            peerMurName = "MUR-Req",
            packet = NetworkingWirePacket(
                kind = "contact_req",
                requestId = "r2",
                requesterName = "Elena",
                needSummary = "cortocircuito urgente",
            ),
        )
        val authResult = provider.authorizeIncomingContact("r2")
        assertTrue(authResult.isSuccess)
        val grantPacket = sentPackets.last().second
        assertEquals("contact_res", grantPacket.kind)
        assertEquals(true, grantPacket.granted)
        assertEquals("+56912345678", grantPacket.contact?.phone)
    }

    @Test
    fun networkingManager_defersAlertsWhenAbsentAndDeliversInPriorityOrderOnPresence() = runTest {
        var now = 10_000L
        var present = false
        val delivered = mutableListOf<Pair<DeferredPresenceAlert, Boolean>>()

        val manager = UserNetworkingManager(
            store = null,
            clockMs = { now },
            sendPacketToPeer = { _, _ -> true },
            broadcastPacket = { 1 },
            localPeerIdProvider = { "local_peer" },
            localMurNameProvider = { "MUR-Local" },
            onDeliverAlert = { alert, immediate -> delivered += alert to immediate },
            isUserPresentNow = { present },
        )

        // Start a search so incoming search_hit attaches to it
        val req = manager.startSearch("gasfíter", source = "vision_detected")
        manager.handleInboundPacket(
            peerId = "peer_plumber",
            peerMurName = "MUR-Gasfiter",
            packet = NetworkingWirePacket(
                kind = "search_hit",
                requestId = req.id,
                candidate = NetworkingCandidate(
                    peerId = "peer_plumber",
                    murName = "MUR-Gasfiter",
                    userPublicName = "Pedro",
                    headline = "Gasfíter",
                    matchScore = 80,
                ),
            ),
        )
        manager.handleInboundPacket(
            peerId = "peer_other",
            peerMurName = "MUR-Otro",
            packet = NetworkingWirePacket(
                kind = "contact_req",
                requestId = "auth_prio",
                requesterName = "Sofía",
                needSummary = "asesoría técnica",
            ),
        )

        // Neither delivered while phone is unattended
        assertEquals(0, delivered.size)
        assertEquals(2, manager.pendingDeferredAlerts().size)

        // Still flat, backgrounded, no motion -> remains deferred
        val flatSnap = StudioEnvironmentSnapshot(
            sensorsEnabled = true,
            orientation = DeviceOrientation.FLAT_FACE_UP,
            motionLevelMs2 = 0.02f,
            proximityNear = false,
            isBackground = true,
        )
        assertTrue(manager.onPresenceUpdated(flatSnap, appInForeground = false, nowMs = now).isEmpty())

        // User picks up phone in hand -> BOTH delivered, INCOMING_CONTACT_AUTH FIRST!
        now += 5_000L
        val inHandSnap = StudioEnvironmentSnapshot(
            sensorsEnabled = true,
            orientation = DeviceOrientation.UPRIGHT,
            motionLevelMs2 = 0.65f,
            proximityNear = false,
            isBackground = true,
        )
        val released = manager.onPresenceUpdated(inHandSnap, appInForeground = false, nowMs = now)
        assertEquals(2, released.size)
        assertEquals(DeferredAlertKind.INCOMING_CONTACT_AUTH, delivered[0].first.kind)
        assertEquals(false, delivered[0].second)
        assertEquals(DeferredAlertKind.CANDIDATES_FOUND, delivered[1].first.kind)
        assertEquals(NetworkingRequestStatus.CANDIDATES_READY, manager.state.value.requests.first().status)
    }

    @Test
    fun networkingManager_detectsPocketPresenceTrigger() {
        val manager = UserNetworkingManager(store = null, isUserPresentNow = { false })
        val pocketSnap = StudioEnvironmentSnapshot(
            sensorsEnabled = true,
            proximityNear = true,
            lux = 3f,
            isBackground = true,
        )
        assertEquals("teléfono en bolsillo", manager.detectPresenceTrigger(pocketSnap, appInForeground = false))
    }

    @Test
    fun networkingManager_keepsMurPeersDistinctFromAuthorizedUserContacts() = runTest {
        val manager = UserNetworkingManager(
            store = null,
            sendPacketToPeer = { _, _ -> true },
            broadcastPacket = { 1 },
            localPeerIdProvider = { "local_mur" },
            localMurNameProvider = { "MUR-Casa" },
            isUserPresentNow = { true },
        )

        // 1. A MUR announces its user's public profile -> goes to peerProfiles (MURs), NOT userContacts!
        manager.handleInboundPacket(
            peerId = "peer_mur_taller",
            peerMurName = "MUR-Taller",
            packet = NetworkingWirePacket(
                kind = "profile_announce",
                profile = UserPublicNetworkingProfile(
                    publicDisplayName = "Carlos Gómez",
                    headline = "Electricista industrial",
                    servicesOffered = listOf("tableros", "reparación eléctrica"),
                    discoverableInCircle = true,
                ),
            ),
        )
        assertEquals(1, manager.state.value.peerProfiles.size)
        assertEquals("MUR-Taller", manager.state.value.peerProfiles.first().murName)
        assertEquals("Carlos Gómez", manager.state.value.peerProfiles.first().publicDisplayName)
        assertEquals(0, manager.state.value.userContacts.size)
        assertTrue(manager.buildPromptDigest().contains("NO son contactos personales del usuario"))

        // 2. Start search -> candidate keeps MUR name separate from human user name
        val req = manager.startSearch("reparación eléctrica")
        assertEquals("MUR-Taller", req.candidates.first().murName)
        assertEquals("Carlos Gómez", req.candidates.first().userPublicName)

        // 3. Denied contact_res does NOT create a user contact
        manager.handleInboundPacket(
            peerId = "peer_mur_taller",
            peerMurName = "MUR-Taller",
            packet = NetworkingWirePacket(
                kind = "contact_res",
                requestId = req.id,
                granted = false,
                declineReason = "Ocupado",
                responderName = "Carlos Gómez",
            ),
        )
        assertEquals(0, manager.state.value.userContacts.size)

        // 4. Granted contact_res DOES create a human contact in userContacts, distinct from peerProfiles
        manager.handleInboundPacket(
            peerId = "peer_mur_taller",
            peerMurName = "MUR-Taller",
            packet = NetworkingWirePacket(
                kind = "contact_res",
                requestId = req.id,
                granted = true,
                contact = UserPrivateContactInfo(phone = "+56987654321", whatsapp = "+56987654321"),
                responderName = "Carlos Gómez",
            ),
        )
        assertEquals(1, manager.state.value.userContacts.size)
        val saved = manager.state.value.userContacts.first()
        assertEquals("Carlos Gómez", saved.displayName)
        assertEquals("MUR-Taller", saved.sourceMurName)
        assertEquals("+56987654321", saved.contact.phone)

        // 5. Removing the user contact leaves the Swarm MUR profile untouched
        manager.removeUserContact(saved.id)
        assertEquals(0, manager.state.value.userContacts.size)
        assertEquals(1, manager.state.value.peerProfiles.size)
    }
}
