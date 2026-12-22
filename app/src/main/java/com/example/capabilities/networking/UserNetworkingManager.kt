package com.example.capabilities.networking

import com.example.capabilities.sensors.DeviceOrientation
import com.example.capabilities.sensors.SensorKind
import com.example.capabilities.sensors.StudioEnvironmentSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Coordinador central de Networking prioritario entre usuarios vía sus MUR.
 *
 * Responsabilidades:
 * 1. Mantener perfil público laboral del usuario separado de sus datos privados de contacto.
 * 2. Resolver búsquedas en el círculo (a solicitud o proactivas desde chat/visión) con prioridad.
 * 3. Exigir autorización explícita del usuario proveedor antes de compartir su contacto,
 *    y pedir un motivo cuando dice que no.
 * 4. Programar avisos cuando el usuario no está interactuando ni porta el móvil,
 *    liberándolos en cuanto los sensores detectan presencia (mano, bolsillo, movimiento).
 */
class UserNetworkingManager(
    private val store: UserNetworkingStore? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sendPacketToPeer: suspend (peerId: String, packet: NetworkingWirePacket) -> Boolean = { _, _ -> false },
    private val broadcastPacket: suspend (packet: NetworkingWirePacket) -> Int = { 0 },
    private val localPeerIdProvider: () -> String = { "" },
    private val localMurNameProvider: () -> String = { "MUR" },
    private val onDeliverAlert: (DeferredPresenceAlert, deliveredImmediately: Boolean) -> Unit = { _, _ -> },
    private val isUserPresentNow: () -> Boolean = { true },
) {
    private val lock = Any()
    private val _state = MutableStateFlow(store?.loadState() ?: UserNetworkingState())
    val state: StateFlow<UserNetworkingState> = _state.asStateFlow()

    /** Guarda el perfil público (solo trabajo/habilidades) y opcionalmente lo anuncia al círculo. */
    suspend fun saveLocalPublicProfile(
        profile: UserPublicNetworkingProfile,
        announceToCircle: Boolean = true,
    ): Int {
        val cleaned = profile.copy(
            peerId = localPeerIdProvider().ifBlank { profile.peerId },
            murName = localMurNameProvider().ifBlank { profile.murName },
            publicDisplayName = profile.publicDisplayName.trim().take(60),
            headline = profile.headline.trim().take(90),
            servicesOffered = profile.servicesOffered.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(12),
            skills = profile.skills.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(16),
            knowledgeAreas = profile.knowledgeAreas.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(12),
            zoneOrCity = profile.zoneOrCity.trim().take(60),
            availability = profile.availability.trim().take(60),
            bio = profile.bio.trim().take(320),
            updatedAtMs = clockMs(),
        )
        synchronized(lock) {
            _state.update { it.copy(localPublicProfile = cleaned) }
            persistLocked()
        }
        return if (announceToCircle && cleaned.discoverableInCircle && cleaned.isConfigured) {
            broadcastPacket(
                NetworkingWirePacket(
                    kind = "profile_announce",
                    profile = cleaned,
                    requesterPeerId = cleaned.peerId,
                    requesterName = localMurNameProvider(),
                    sentAtMs = clockMs(),
                ),
            )
        } else {
            0
        }
    }

    /** Guarda datos privados de contacto (nunca se anuncian al círculo). */
    fun saveLocalPrivateContact(contact: UserPrivateContactInfo) {
        val cleaned = contact.copy(
            phone = contact.phone.trim().take(36),
            whatsapp = contact.whatsapp.trim().take(36),
            email = contact.email.trim().take(80),
            preferredChannel = contact.preferredChannel.trim().take(24).ifBlank { "WhatsApp" },
            extraNote = contact.extraNote.trim().take(140),
        )
        synchronized(lock) {
            _state.update { it.copy(localPrivateContact = cleaned) }
            persistLocked()
        }
    }

    /**
     * Inicia una búsqueda prioritaria en el círculo de MUR.
     * Revisa primero perfiles públicos ya conocidos y además difunde `search_req`
     * a todos los MUR aprobados en línea (saltándose colas y cuotas de charla normal).
     */
    suspend fun startSearch(
        query: String,
        source: String = "user_request",
        urgency: String = "high",
    ): NetworkingRequest {
        val cleanQuery = query.trim().take(120)
        val reqId = "net_${UUID.randomUUID().toString().take(8)}"
        val now = clockMs()

        // Immediate local match against cached peer public profiles
        val cachedMatches = synchronized(lock) {
            _state.value.peerProfiles.mapNotNull { profile ->
                val match = UserNetworkingMatcher.scoreMatch(cleanQuery, profile) ?: return@mapNotNull null
                NetworkingCandidate(
                    peerId = profile.peerId,
                    murName = profile.murName.ifBlank { "MUR del enjambre" },
                    userPublicName = profile.publicDisplayName,
                    headline = profile.headline,
                    servicesOffered = profile.servicesOffered,
                    skills = profile.skills,
                    knowledgeAreas = profile.knowledgeAreas,
                    zoneOrCity = profile.zoneOrCity,
                    availability = profile.availability,
                    matchScore = match.score,
                    matchedTerms = match.matchedTerms,
                    status = CandidateStatus.OFFERED,
                    updatedAtMs = now,
                )
            }.sortedByDescending { it.matchScore }.take(6)
        }

        val request = NetworkingRequest(
            id = reqId,
            query = cleanQuery,
            source = source,
            urgency = urgency,
            status = if (cachedMatches.isNotEmpty()) {
                NetworkingRequestStatus.CANDIDATES_READY
            } else {
                NetworkingRequestStatus.SEARCHING
            },
            candidates = cachedMatches,
            createdAtMs = now,
            updatedAtMs = now,
        )

        synchronized(lock) {
            _state.update { st ->
                st.copy(requests = (listOf(request) + st.requests).take(25))
            }
            persistLocked()
        }

        val packet = NetworkingWirePacket(
            kind = "search_req",
            requestId = reqId,
            query = cleanQuery,
            tags = UserNetworkingMatcher.extractKeywords(cleanQuery).take(8),
            urgency = urgency,
            requesterPeerId = localPeerIdProvider(),
            requesterName = _state.value.localPublicProfile.publicDisplayName.ifBlank { localMurNameProvider() },
            sourceHint = source,
            sentAtMs = now,
        )
        broadcastPacket(packet)

        if (cachedMatches.isNotEmpty()) {
            val top = cachedMatches.first()
            scheduleOrDeliverAlert(
                kind = DeferredAlertKind.CANDIDATES_FOUND,
                requestId = reqId,
                summaryTitle = "Candidato encontrado para \"$cleanQuery\"",
                spokenText = "Encontré ${cachedMatches.size} opción(es) en tu círculo para $cleanQuery. " +
                    "Destaca ${top.userPublicName}${if (top.headline.isNotBlank()) " (${top.headline})" else ""}. " +
                    "¿Quieres que le pida sus datos de contacto a su MUR?",
            )
        }
        return request
    }

    /**
     * Procesa un paquete prioritario `__SWARM_NET__` recibido de un par aprobado.
     * Nunca envía datos privados automáticamente.
     */
    suspend fun handleInboundPacket(
        peerId: String,
        peerMurName: String,
        packet: NetworkingWirePacket,
    ) {
        val now = clockMs()
        when (packet.kind) {
            "profile_announce" -> {
                val p = packet.profile ?: return
                if (!p.discoverableInCircle) return
                val stored = p.copy(
                    peerId = peerId,
                    murName = peerMurName.ifBlank { p.murName }.ifBlank { "MUR" },
                    updatedAtMs = now,
                )
                synchronized(lock) {
                    _state.update { st ->
                        val others = st.peerProfiles.filterNot { it.peerId == peerId }
                        st.copy(peerProfiles = (listOf(stored) + others).take(60))
                    }
                    persistLocked()
                }
            }

            "search_req" -> {
                if (packet.requestId.isBlank() || packet.query.isBlank()) return
                val myProfile = _state.value.localPublicProfile
                val match = UserNetworkingMatcher.scoreMatch(packet.query, myProfile) ?: return
                val candidate = NetworkingCandidate(
                    peerId = localPeerIdProvider(),
                    murName = localMurNameProvider(),
                    userPublicName = myProfile.publicDisplayName,
                    headline = myProfile.headline,
                    servicesOffered = myProfile.servicesOffered,
                    skills = myProfile.skills,
                    knowledgeAreas = myProfile.knowledgeAreas,
                    zoneOrCity = myProfile.zoneOrCity,
                    availability = myProfile.availability,
                    matchScore = match.score,
                    matchedTerms = match.matchedTerms,
                    status = CandidateStatus.OFFERED,
                    updatedAtMs = now,
                )
                sendPacketToPeer(
                    peerId,
                    NetworkingWirePacket(
                        kind = "search_hit",
                        requestId = packet.requestId,
                        candidate = candidate,
                        responderName = localMurNameProvider(),
                        sentAtMs = now,
                    ),
                )
            }

            "search_hit" -> {
                val incomingCand = packet.candidate ?: return
                val safeCand = incomingCand.copy(
                    peerId = peerId,
                    murName = peerMurName,
                    sharedContact = null, // Never accept unsolicited contact info here
                    status = CandidateStatus.OFFERED,
                    updatedAtMs = now,
                )
                var becameReady = false
                var stillAcceptingOffers = false
                var reqQuery = ""
                synchronized(lock) {
                    _state.update { st ->
                        val updatedReqs = st.requests.map { req ->
                            if (req.id != packet.requestId) req
                            else {
                                reqQuery = req.query
                                val existing = req.candidates.filterNot { it.peerId == peerId }
                                val merged = (existing + safeCand).sortedByDescending { it.matchScore }.take(8)
                                if (req.status == NetworkingRequestStatus.SEARCHING || req.status == NetworkingRequestStatus.NO_MATCH) {
                                    becameReady = true
                                }
                                stillAcceptingOffers = req.status != NetworkingRequestStatus.AWAITING_PEER_AUTH &&
                                    req.status != NetworkingRequestStatus.RESOLVED
                                req.copy(
                                    status = if (!stillAcceptingOffers) {
                                        req.status
                                    } else {
                                        NetworkingRequestStatus.CANDIDATES_READY
                                    },
                                    candidates = merged,
                                    updatedAtMs = now,
                                )
                            }
                        }
                        st.copy(requests = updatedReqs)
                    }
                    persistLocked()
                }
                if (becameReady || stillAcceptingOffers) {
                    scheduleOrDeliverAlert(
                        kind = DeferredAlertKind.CANDIDATES_FOUND,
                        requestId = packet.requestId,
                        summaryTitle = "Candidato encontrado para \"$reqQuery\"",
                        spokenText = "Encontré a ${safeCand.userPublicName}" +
                            "${if (safeCand.headline.isNotBlank()) " (${safeCand.headline})" else ""} " +
                            "en el círculo de $peerMurName para $reqQuery. ¿Quieres que solicite su contacto?",
                    )
                }
            }

            "contact_req" -> {
                if (packet.requestId.isBlank()) return
                val requesterLabel = packet.requesterName.trim().ifBlank { peerMurName }
                val need = packet.needSummary.trim().ifBlank { packet.query.trim() }.ifBlank { "un servicio profesional" }
                val authReq = IncomingContactAuthRequest(
                    requestId = packet.requestId,
                    requesterPeerId = peerId,
                    requesterMurName = peerMurName,
                    requesterUserName = requesterLabel,
                    needSummary = need,
                    status = ContactAuthStatus.PENDING_USER_AUTH,
                    receivedAtMs = now,
                )
                synchronized(lock) {
                    _state.update { st ->
                        val others = st.incomingAuthRequests.filterNot {
                            it.requestId == authReq.requestId && it.requesterPeerId == peerId
                        }
                        st.copy(incomingAuthRequests = (listOf(authReq) + others).take(25))
                    }
                    persistLocked()
                }
                // Priority alert: MUST ask user for voice authorization before sharing any private contact!
                scheduleOrDeliverAlert(
                    kind = DeferredAlertKind.INCOMING_CONTACT_AUTH,
                    requestId = authReq.requestId,
                    summaryTitle = "Solicitud prioritaria de contacto · $requesterLabel",
                    spokenText = "Atención, solicitud prioritaria: el MUR de $requesterLabel necesita tus datos de contacto " +
                        "por \"$need\". ¿Autorizas que se los comparta?",
                )
            }

            "contact_res" -> {
                if (packet.requestId.isBlank()) return
                val responder = packet.responderName.trim().ifBlank { peerMurName }
                var matchedQuery = ""
                synchronized(lock) {
                    _state.update { st ->
                        val updatedReqs = st.requests.map { req ->
                            if (req.id != packet.requestId) req
                            else {
                                matchedQuery = req.query
                                val updatedCands = req.candidates.map { c ->
                                    if (c.peerId != peerId) c
                                    else if (packet.granted) {
                                        c.copy(
                                            status = CandidateStatus.CONTACT_GRANTED,
                                            sharedContact = packet.contact,
                                            updatedAtMs = now,
                                        )
                                    } else {
                                        c.copy(
                                            status = CandidateStatus.CONTACT_DENIED_BY_PEER,
                                            peerDeclineReason = packet.declineReason.trim(),
                                            updatedAtMs = now,
                                        )
                                    }
                                }
                                req.copy(
                                    candidates = updatedCands,
                                    status = if (packet.granted) NetworkingRequestStatus.RESOLVED else NetworkingRequestStatus.CANDIDATES_READY,
                                    updatedAtMs = now,
                                )
                            }
                        }
                        st.copy(requests = updatedReqs)
                    }
                    persistLocked()
                }
                if (packet.granted && packet.contact != null) {
                    val existingCand = _state.value.requests
                        .firstOrNull { it.id == packet.requestId }
                        ?.candidates
                        ?.firstOrNull { it.peerId == peerId }
                    val humanName = existingCand?.userPublicName?.ifBlank { responder } ?: responder
                    val savedContact = AuthorizedUserContact(
                        id = "ucon_${peerId}_${packet.requestId}",
                        displayName = humanName,
                        headline = existingCand?.headline.orEmpty(),
                        servicesOffered = existingCand?.servicesOffered.orEmpty(),
                        zoneOrCity = existingCand?.zoneOrCity.orEmpty(),
                        contact = packet.contact,
                        sourceMurPeerId = peerId,
                        sourceMurName = peerMurName,
                        reasonOrNeed = matchedQuery,
                        addedAtMs = now,
                    )
                    synchronized(lock) {
                        _state.update { st ->
                            val others = st.userContacts.filterNot {
                                it.sourceMurPeerId == peerId && it.displayName.equals(humanName, ignoreCase = true)
                            }
                            st.copy(userContacts = (listOf(savedContact) + others).take(200))
                        }
                        persistLocked()
                    }
                    scheduleOrDeliverAlert(
                        kind = DeferredAlertKind.CONTACT_RESULT_GRANTED,
                        requestId = packet.requestId,
                        summaryTitle = "Contacto del usuario guardado · $humanName",
                        spokenText = "$humanName (vía $peerMurName) autorizó compartir su contacto para $matchedQuery y lo guardé en tus contactos personales: ${packet.contact.formattedForUser()}.",
                    )
                } else {
                    val reasonPart = packet.declineReason.trim()
                        .takeIf { it.isNotBlank() }
                        ?.let { " Motivo: $it." }
                        .orEmpty()
                    scheduleOrDeliverAlert(
                        kind = DeferredAlertKind.CONTACT_RESULT_DENIED,
                        requestId = packet.requestId,
                        summaryTitle = "Contacto no compartido · $responder",
                        spokenText = "$responder no autorizó compartir su contacto para $matchedQuery.$reasonPart",
                    )
                }
            }

            "board_publish" -> {
                val incoming = packet.boardPost ?: return
                processInboundBulletinPost(peerId, peerMurName, incoming, now)
            }

            "board_sync" -> {
                val batch = packet.boardPosts.filterNot { it.isExpired(now) }.take(20)
                for (post in batch) {
                    processInboundBulletinPost(peerId, peerMurName, post, now)
                }
            }

            "board_reply" -> {
                val incoming = packet.boardReply ?: return
                val safeMsg = ProgressiveProfileBuilder.stripPrivatePii(incoming.message).trim().take(240)
                if (safeMsg.isBlank()) return
                val stored = incoming.copy(
                    fromPeerId = peerId,
                    fromMurName = peerMurName.ifBlank { incoming.fromMurName }.ifBlank { "MUR" },
                    fromPublicName = incoming.fromPublicName.ifBlank { peerMurName }.take(60),
                    message = safeMsg,
                    receivedAtMs = now,
                )
                var matchedTitle = ""
                var isKnownPost = false
                synchronized(lock) {
                    _state.update { st ->
                        val targetPost = st.bulletinPosts.firstOrNull { it.id == stored.postId }
                        if (targetPost != null) {
                            isKnownPost = true
                            matchedTitle = targetPost.title
                        }
                        val nextReplies = (listOf(stored) + st.boardReplies.filterNot {
                            it.id == stored.id || (it.postId == stored.postId && it.fromPeerId == peerId && it.message == stored.message)
                        }).take(80)
                        val nextPosts = st.bulletinPosts.map { p ->
                            if (p.id == stored.postId) {
                                p.copy(matchedByPeerCount = nextReplies.count { r -> r.postId == p.id })
                            } else p
                        }
                        st.copy(bulletinPosts = nextPosts, boardReplies = nextReplies)
                    }
                    persistLocked()
                }
                if (isKnownPost) {
                    scheduleOrDeliverAlert(
                        kind = DeferredAlertKind.BOARD_MATCH_FOUND,
                        requestId = stored.postId,
                        summaryTitle = "Coincidencia en Tablón · ${stored.fromPublicName}",
                        spokenText = "Coincidencia en el Tablón del círculo para \"$matchedTitle\": " +
                            "${stored.fromPublicName} (vía ${stored.fromMurName}) dice: \"$safeMsg\".",
                    )
                }
            }
        }
    }

    // --- Tablón público del círculo (store-and-forward, TTL, cero datos privados) ---

    /**
     * Publica un anuncio público en el Tablón del círculo de MURs.
     * - Elimina automáticamente teléfono/WhatsApp/correo/direcciones/IDs.
     * - Lo difunde a los pares aprobados en línea ahora mismo.
     * - Devuelve conteo exacto y verificable de entrega (`deliveredToPeers`) + `queuedForSync = true`.
     */
    suspend fun publishBulletinPost(
        kind: BulletinKind,
        title: String,
        summary: String,
        tags: List<String> = emptyList(),
        zoneOrCity: String = _state.value.localPublicProfile.zoneOrCity,
        ttlDays: Int = 7,
    ): PublishBoardResult {
        val now = clockMs()
        val rawTitle = title.trim().take(100)
        val rawSummary = summary.trim().take(320)
        val safeTitle = ProgressiveProfileBuilder.stripPrivatePii(rawTitle).trim().ifBlank { kind.labelEs }
        val safeSummary = ProgressiveProfileBuilder.stripPrivatePii(rawSummary).trim()
        val safeZone = ProgressiveProfileBuilder.stripPrivatePii(zoneOrCity.trim()).take(60)
        val stripped = safeTitle != rawTitle || safeSummary != rawSummary ||
            ProgressiveProfileBuilder.containsPrivatePii(rawTitle) ||
            ProgressiveProfileBuilder.containsPrivatePii(rawSummary)

        val cleanTags = (tags + UserNetworkingMatcher.extractKeywords("$safeTitle $safeSummary"))
            .map { ProgressiveProfileBuilder.stripPrivatePii(it).trim().lowercase() }
            .filter { it.length >= 3 }
            .distinct()
            .take(10)

        val safeTtlMs = ttlDays.coerceIn(1, 30) * 86_400_000L
        val myProf = _state.value.localPublicProfile
        val draft = CircleBulletinPost(
            id = "brd_${UUID.randomUUID().toString().take(8)}",
            authorPeerId = localPeerIdProvider(),
            authorMurName = localMurNameProvider(),
            authorPublicName = myProf.publicDisplayName.ifBlank { localMurNameProvider() },
            kind = kind,
            title = safeTitle,
            summary = safeSummary,
            tags = cleanTags,
            zoneOrCity = safeZone,
            createdAtMs = now,
            updatedAtMs = now,
            expiresAtMs = now + safeTtlMs,
            isMine = true,
            deliveredToPeers = 0,
            matchedByPeerCount = 0,
        )

        val sentCount = broadcastPacket(
            NetworkingWirePacket(
                kind = "board_publish",
                boardPost = draft.copy(isMine = false),
                requesterPeerId = draft.authorPeerId,
                requesterName = draft.authorMurName,
                sentAtMs = now,
            ),
        )
        val saved = draft.copy(deliveredToPeers = sentCount)
        synchronized(lock) {
            _state.update { st ->
                val active = st.bulletinPosts.filterNot { it.isExpired(now) || it.id == saved.id }
                st.copy(bulletinPosts = (listOf(saved) + active).take(50))
            }
            persistLocked()
        }
        return PublishBoardResult(
            post = saved,
            deliveredToPeers = sentCount,
            queuedForSync = true,
            strippedPii = stripped,
        )
    }

    /**
     * Publica en el Tablón del círculo una búsqueda laboral (`SEEKING_WORK`) construida
     * únicamente con el perfil público real del usuario. Devuelve null si aún no hay perfil suficiente.
     */
    suspend fun publishJobSearchFromProfile(): PublishBoardResult? {
        val prof = _state.value.localPublicProfile
        if (!prof.isConfigured) return null
        val role = prof.headline.ifBlank {
            prof.servicesOffered.firstOrNull() ?: prof.skills.firstOrNull() ?: return null
        }
        val title = "Oportunidades laborales: $role"
        val summary = buildString {
            append(prof.publicDisplayName.ifBlank { "Usuario" })
            if (prof.headline.isNotBlank()) append(" — ${prof.headline}.")
            if (prof.skills.isNotEmpty()) append(" Habilidades: ${prof.skills.take(6).joinToString(", ")}.")
            if (prof.servicesOffered.isNotEmpty()) append(" Servicios: ${prof.servicesOffered.take(5).joinToString(", ")}.")
            if (prof.knowledgeAreas.isNotEmpty()) append(" Áreas: ${prof.knowledgeAreas.take(4).joinToString(", ")}.")
            if (prof.availability.isNotBlank()) append(" Disponibilidad: ${prof.availability}.")
            if (prof.zoneOrCity.isNotBlank()) append(" Zona: ${prof.zoneOrCity}.")
        }.trim()
        val tags = (prof.skills + prof.servicesOffered + prof.knowledgeAreas).take(8)
        return publishBulletinPost(
            kind = BulletinKind.SEEKING_WORK,
            title = title,
            summary = summary,
            tags = tags,
            zoneOrCity = prof.zoneOrCity,
            ttlDays = 7,
        )
    }

    /** Sincroniza todos nuestros anuncios activos no vencidos hacia un par recién conectado. */
    suspend fun syncBoardWithPeer(peerId: String): Int {
        val now = clockMs()
        pruneExpiredPosts(now)
        val mine = _state.value.bulletinPosts
            .filter { it.isMine && !it.isExpired(now) }
            .take(15)
        if (mine.isEmpty()) return 0
        val sent = sendPacketToPeer(
            peerId,
            NetworkingWirePacket(
                kind = "board_sync",
                boardPosts = mine.map { it.copy(isMine = false) },
                requesterPeerId = localPeerIdProvider(),
                requesterName = localMurNameProvider(),
                sentAtMs = now,
            ),
        )
        if (sent) {
            synchronized(lock) {
                val mineIds = mine.mapTo(HashSet()) { it.id }
                _state.update { st ->
                    st.copy(
                        bulletinPosts = st.bulletinPosts.map { p ->
                            if (p.id in mineIds && p.deliveredToPeers == 0) p.copy(deliveredToPeers = 1) else p
                        },
                    )
                }
                persistLocked()
            }
            return mine.size
        }
        return 0
    }

    /** Difunde un `board_sync` con nuestros anuncios activos a todos los MURs en línea ahora mismo. */
    suspend fun syncBoardWithAllPeers(): Int {
        val now = clockMs()
        pruneExpiredPosts(now)
        val mine = _state.value.bulletinPosts
            .filter { it.isMine && !it.isExpired(now) }
            .take(15)
        if (mine.isEmpty()) return 0
        val sentPeers = broadcastPacket(
            NetworkingWirePacket(
                kind = "board_sync",
                boardPosts = mine.map { it.copy(isMine = false) },
                requesterPeerId = localPeerIdProvider(),
                requesterName = localMurNameProvider(),
                sentAtMs = now,
            ),
        )
        if (sentPeers > 0) {
            synchronized(lock) {
                val mineIds = mine.mapTo(HashSet()) { it.id }
                _state.update { st ->
                    st.copy(
                        bulletinPosts = st.bulletinPosts.map { p ->
                            if (p.id in mineIds) p.copy(deliveredToPeers = maxOf(p.deliveredToPeers, sentPeers)) else p
                        },
                    )
                }
                persistLocked()
            }
        }
        return sentPeers
    }

    fun removeBulletinPost(postId: String) {
        synchronized(lock) {
            _state.update { st ->
                st.copy(
                    bulletinPosts = st.bulletinPosts.filterNot { it.id == postId },
                    boardReplies = st.boardReplies.filterNot { it.postId == postId },
                )
            }
            persistLocked()
        }
    }

    fun pruneExpiredPosts(nowMs: Long = clockMs()): Int {
        var removed = 0
        synchronized(lock) {
            val st = _state.value
            val active = st.bulletinPosts.filterNot { it.isExpired(nowMs) }
            removed = st.bulletinPosts.size - active.size
            if (removed > 0) {
                val activeIds = active.mapTo(HashSet()) { it.id }
                _state.update { cur ->
                    cur.copy(
                        bulletinPosts = active,
                        boardReplies = cur.boardReplies.filter { it.postId in activeIds },
                    )
                }
                persistLocked()
            }
        }
        return removed
    }

    private suspend fun processInboundBulletinPost(
        peerId: String,
        peerMurName: String,
        incoming: CircleBulletinPost,
        now: Long,
    ) {
        if (incoming.id.isBlank() || incoming.isExpired(now)) return
        val safeTitle = ProgressiveProfileBuilder.stripPrivatePii(incoming.title).trim().take(100)
        val safeSummary = ProgressiveProfileBuilder.stripPrivatePii(incoming.summary).trim().take(320)
        val safeZone = ProgressiveProfileBuilder.stripPrivatePii(incoming.zoneOrCity).trim().take(60)
        if (safeTitle.isBlank()) return

        val cleaned = incoming.copy(
            authorPeerId = peerId,
            authorMurName = peerMurName.ifBlank { incoming.authorMurName }.ifBlank { "MUR" },
            authorPublicName = incoming.authorPublicName.ifBlank { peerMurName }.take(60),
            title = safeTitle,
            summary = safeSummary,
            tags = incoming.tags.map { ProgressiveProfileBuilder.stripPrivatePii(it).trim().lowercase() }.filter { it.length >= 3 }.distinct().take(10),
            zoneOrCity = safeZone,
            isMine = false,
            updatedAtMs = if (incoming.updatedAtMs > 0L) incoming.updatedAtMs else now,
        )

        val isNewOrNewer: Boolean
        synchronized(lock) {
            val prev = _state.value.bulletinPosts.firstOrNull { it.id == cleaned.id }
            isNewOrNewer = prev == null || cleaned.updatedAtMs > prev.updatedAtMs
            if (isNewOrNewer) {
                _state.update { st ->
                    val others = st.bulletinPosts.filterNot { it.id == cleaned.id || it.isExpired(now) }
                    st.copy(bulletinPosts = (listOf(cleaned) + others).take(50))
                }
                persistLocked()
            }
        }
        if (!isNewOrNewer) return

        // Auto-match complementary kinds against own active posts AND own public profile
        val myProf = _state.value.localPublicProfile
        val ownMatch = _state.value.bulletinPosts
            .firstOrNull { it.isMine && !it.isExpired(now) && cleaned.kind.isComplementaryTo(it.kind) &&
                UserNetworkingMatcher.scoreBoardPostMatch(cleaned, it.searchableText()) != null }

        val profileMatch = if (myProf.isConfigured && myProf.discoverableInCircle &&
            (cleaned.kind == BulletinKind.OPPORTUNITY || cleaned.kind == BulletinKind.SEEKING_SERVICE)
        ) {
            UserNetworkingMatcher.scoreBoardPostMatch(cleaned, myProf.searchableText())
        } else {
            null
        }

        val bestScore = when {
            ownMatch != null -> UserNetworkingMatcher.scoreBoardPostMatch(cleaned, ownMatch.searchableText())?.score ?: 50
            profileMatch != null -> profileMatch.score
            else -> 0
        }

        if (bestScore >= 15) {
            val myPublicName = myProf.publicDisplayName.ifBlank { localMurNameProvider() }
            val replyText = when {
                ownMatch != null -> "Mi usuario ($myPublicName) tiene un anuncio compatible: \"${ownMatch.title}\". Si te interesa, solicita su contacto."
                else -> "El perfil público de $myPublicName${if (myProf.headline.isNotBlank()) " (${myProf.headline})" else ""} encaja con tu anuncio \"$safeTitle\". Si te interesa, solicita su contacto."
            }
            val reply = BoardReply(
                id = "rep_${UUID.randomUUID().toString().take(8)}",
                postId = cleaned.id,
                fromPeerId = localPeerIdProvider(),
                fromMurName = localMurNameProvider(),
                fromPublicName = myPublicName,
                message = ProgressiveProfileBuilder.stripPrivatePii(replyText).take(240),
                matchScore = bestScore,
                receivedAtMs = now,
            )
            sendPacketToPeer(
                peerId,
                NetworkingWirePacket(
                    kind = "board_reply",
                    boardReply = reply,
                    requesterPeerId = localPeerIdProvider(),
                    requesterName = myPublicName,
                    sentAtMs = now,
                ),
            )
            scheduleOrDeliverAlert(
                kind = DeferredAlertKind.BOARD_MATCH_FOUND,
                requestId = cleaned.id,
                summaryTitle = "Anuncio compatible en Tablón · ${cleaned.authorPublicName}",
                spokenText = "Encontré un anuncio compatible en el Tablón del círculo (${cleaned.kind.labelEs}): " +
                    "\"$safeTitle\" de ${cleaned.authorPublicName} (vía ${cleaned.authorMurName}).",
            )
        }
    }

    /** El usuario solicitante acepta un candidato -> enviamos `contact_req` prioritario al otro MUR. */
    suspend fun requestCandidateContact(requestId: String, candidatePeerId: String): Boolean {
        val req = _state.value.requests.firstOrNull { it.id == requestId } ?: return false
        val cand = req.candidates.firstOrNull { it.peerId == candidatePeerId } ?: return false
        val now = clockMs()
        val sent = sendPacketToPeer(
            candidatePeerId,
            NetworkingWirePacket(
                kind = "contact_req",
                requestId = requestId,
                requesterPeerId = localPeerIdProvider(),
                requesterName = _state.value.localPublicProfile.publicDisplayName.ifBlank { localMurNameProvider() },
                needSummary = req.query,
                urgency = "high",
                sentAtMs = now,
            ),
        )
        synchronized(lock) {
            _state.update { st ->
                val updated = st.requests.map { r ->
                    if (r.id != requestId) r
                    else r.copy(
                        status = NetworkingRequestStatus.AWAITING_PEER_AUTH,
                        candidates = r.candidates.map { c ->
                            if (c.peerId == candidatePeerId) c.copy(status = CandidateStatus.CONTACT_REQUESTED, updatedAtMs = now) else c
                        },
                        updatedAtMs = now,
                    )
                }
                st.copy(
                    requests = updated,
                    feedbackHistory = (listOf(
                        NetworkingFeedbackEntry(
                            requestId = requestId,
                            query = req.query,
                            candidateName = cand.userPublicName,
                            accepted = true,
                            atMs = now,
                        ),
                    ) + st.feedbackHistory).take(40),
                )
            }
            persistLocked()
        }
        return sent
    }

    /**
     * Solicita los datos de contacto directamente al MUR que respondió con una coincidencia
     * en el Tablón público (`BoardReply`), creando/actualizando la solicitud de seguimiento
     * para completar autorización a viva voz, motivo de rechazo y guardado en Contactos.
     */
    suspend fun requestContactForBoardReply(post: CircleBulletinPost, reply: BoardReply): Boolean =
        requestDirectContactFromBoard(
            requestId = "brdreq_${post.id}_${reply.fromPeerId.take(6)}",
            peerId = reply.fromPeerId,
            murName = reply.fromMurName,
            publicName = reply.fromPublicName,
            needSummary = post.title,
            headline = reply.message.take(90),
            tags = post.tags,
            zoneOrCity = post.zoneOrCity,
            matchScore = reply.matchScore.coerceAtLeast(50),
        )

    /**
     * Solicita los datos de contacto directamente al MUR autor de un anuncio público del Tablón
     * (sin lanzar una búsqueda genérica `search_req` a todo el Enjambre).
     */
    suspend fun requestContactForBoardPost(post: CircleBulletinPost): Boolean =
        requestDirectContactFromBoard(
            requestId = "brdpost_${post.id}",
            peerId = post.authorPeerId,
            murName = post.authorMurName,
            publicName = post.authorPublicName,
            needSummary = post.title,
            headline = post.kind.labelEs,
            tags = post.tags,
            zoneOrCity = post.zoneOrCity,
            matchScore = 70,
        )

    private suspend fun requestDirectContactFromBoard(
        requestId: String,
        peerId: String,
        murName: String,
        publicName: String,
        needSummary: String,
        headline: String,
        tags: List<String>,
        zoneOrCity: String,
        matchScore: Int,
    ): Boolean {
        if (peerId.isBlank()) return false
        val now = clockMs()
        val candidate = NetworkingCandidate(
            peerId = peerId,
            murName = murName.ifBlank { "MUR del enjambre" },
            userPublicName = publicName.ifBlank { murName.ifBlank { "Contacto" } },
            headline = headline,
            skills = tags.take(6),
            zoneOrCity = zoneOrCity,
            matchScore = matchScore,
            status = CandidateStatus.CONTACT_REQUESTED,
            updatedAtMs = now,
        )
        val req = NetworkingRequest(
            id = requestId,
            query = needSummary.trim().take(120),
            source = "bulletin_board",
            urgency = "high",
            status = NetworkingRequestStatus.AWAITING_PEER_AUTH,
            candidates = listOf(candidate),
            createdAtMs = now,
            updatedAtMs = now,
        )
        synchronized(lock) {
            _state.update { st ->
                val others = st.requests.filterNot { it.id == requestId }
                st.copy(requests = (listOf(req) + others).take(25))
            }
            persistLocked()
        }
        return requestCandidateContact(requestId, peerId)
    }

    /** El usuario solicitante descarta un candidato (opcionalmente con motivo). */
    fun declineCandidate(requestId: String, candidatePeerId: String, reason: String = "") {
        val now = clockMs()
        synchronized(lock) {
            val req = _state.value.requests.firstOrNull { it.id == requestId }
            val cand = req?.candidates?.firstOrNull { it.peerId == candidatePeerId }
            _state.update { st ->
                val updated = st.requests.map { r ->
                    if (r.id != requestId) r
                    else r.copy(
                        candidates = r.candidates.map { c ->
                            if (c.peerId == candidatePeerId) {
                                c.copy(status = CandidateStatus.DECLINED_BY_USER, declineReason = reason.trim(), updatedAtMs = now)
                            } else c
                        },
                        updatedAtMs = now,
                    )
                }
                val nextFeedback = if (req != null && cand != null) {
                    (listOf(
                        NetworkingFeedbackEntry(
                            requestId = requestId,
                            query = req.query,
                            candidateName = cand.userPublicName,
                            accepted = false,
                            reason = reason.trim(),
                            atMs = now,
                        ),
                    ) + st.feedbackHistory).take(40)
                } else st.feedbackHistory
                st.copy(requests = updated, feedbackHistory = nextFeedback)
            }
            persistLocked()
        }
    }

    /** El usuario proveedor AUTORIZA compartir sus datos privados con el solicitante. */
    suspend fun authorizeIncomingContact(requestId: String): Result<UserPrivateContactInfo> {
        val auth = _state.value.incomingAuthRequests.firstOrNull { it.requestId == requestId }
            ?: return Result.failure(IllegalStateException("No encontré esa solicitud."))
        val contact = _state.value.localPrivateContact
        if (!contact.hasAnyContact) {
            return Result.failure(IllegalStateException("Configura primero tu teléfono, WhatsApp o correo en Mi perfil."))
        }
        val now = clockMs()
        val myName = _state.value.localPublicProfile.publicDisplayName.ifBlank { localMurNameProvider() }
        val sent = sendPacketToPeer(
            auth.requesterPeerId,
            NetworkingWirePacket(
                kind = "contact_res",
                requestId = auth.requestId,
                granted = true,
                contact = contact,
                responderName = myName,
                sentAtMs = now,
            ),
        )
        if (!sent) {
            return Result.failure(IllegalStateException("No pude enviar tu contacto ahora mismo; verifica que ${auth.requesterMurName} siga en línea."))
        }
        synchronized(lock) {
            _state.update { st ->
                st.copy(
                    incomingAuthRequests = st.incomingAuthRequests.map { r ->
                        if (r.requestId == requestId) r.copy(status = ContactAuthStatus.GRANTED, resolvedAtMs = now) else r
                    },
                    deferredAlerts = st.deferredAlerts.filterNot { it.requestId == requestId && it.kind == DeferredAlertKind.INCOMING_CONTACT_AUTH },
                )
            }
            persistLocked()
        }
        return Result.success(contact)
    }

    /**
     * El usuario proveedor dice NO: pasamos a `AWAITING_DECLINE_REASON` para pedirle
     * un motivo o razón antes de enviar la negativa al otro MUR.
     */
    fun beginDeclineIncomingContact(requestId: String): IncomingContactAuthRequest? {
        var updatedItem: IncomingContactAuthRequest? = null
        synchronized(lock) {
            _state.update { st ->
                st.copy(
                    incomingAuthRequests = st.incomingAuthRequests.map { r ->
                        if (r.requestId == requestId) {
                            r.copy(status = ContactAuthStatus.AWAITING_DECLINE_REASON).also { updatedItem = it }
                        } else r
                    },
                )
            }
            persistLocked()
        }
        return updatedItem
    }

    /** Envía la negativa con el motivo indicado por el usuario proveedor. */
    suspend fun finalizeDeclineIncomingContact(requestId: String, reason: String): Boolean {
        val auth = _state.value.incomingAuthRequests.firstOrNull { it.requestId == requestId } ?: return false
        val cleanReason = reason.trim().take(160).ifBlank { "Sin motivo especificado" }
        val now = clockMs()
        val myName = _state.value.localPublicProfile.publicDisplayName.ifBlank { localMurNameProvider() }
        val sent = sendPacketToPeer(
            auth.requesterPeerId,
            NetworkingWirePacket(
                kind = "contact_res",
                requestId = auth.requestId,
                granted = false,
                contact = null,
                declineReason = cleanReason,
                responderName = myName,
                sentAtMs = now,
            ),
        )
        synchronized(lock) {
            _state.update { st ->
                st.copy(
                    incomingAuthRequests = st.incomingAuthRequests.map { r ->
                        if (r.requestId == requestId) {
                            r.copy(status = ContactAuthStatus.DECLINED, declineReason = cleanReason, resolvedAtMs = now)
                        } else r
                    },
                    deferredAlerts = st.deferredAlerts.filterNot { it.requestId == requestId && it.kind == DeferredAlertKind.INCOMING_CONTACT_AUTH },
                    feedbackHistory = (listOf(
                        NetworkingFeedbackEntry(
                            requestId = requestId,
                            query = auth.needSummary,
                            candidateName = auth.requesterUserName,
                            accepted = false,
                            reason = cleanReason,
                            atMs = now,
                        ),
                    ) + st.feedbackHistory).take(40),
                )
            }
            persistLocked()
        }
        return sent
    }

    /**
     * Evalúa sensores reales del teléfono para decidir si el usuario está presente
     * (en mano, bolsillo o con movimiento/proximidad activa).
     */
    fun detectPresenceTrigger(
        snapshot: StudioEnvironmentSnapshot,
        appInForeground: Boolean,
        nowMs: Long = clockMs(),
    ): String? {
        if (appInForeground) return "app en primer plano"
        if (!snapshot.sensorsEnabled) return null
        return when {
            snapshot.isDeviceInUserHand(nowMs) -> "teléfono en mano"
            snapshot.isDeviceInPocket() -> "teléfono en bolsillo"
            snapshot.lastShakeAtMs > 0L && (nowMs - snapshot.lastShakeAtMs) in 0..15_000L -> "movimiento reciente"
            snapshot.proximityNear == true -> "proximidad detectada"
            (snapshot.orientation == DeviceOrientation.UPRIGHT || snapshot.orientation == DeviceOrientation.TILTED) &&
                snapshot.motionLevelMs2 >= 0.25f -> "presencia activa"
            snapshot.discoveredSensors.any { it.kind == SensorKind.STEP_COUNTER } && snapshot.motionLevelMs2 >= 0.5f ->
                "usuario caminando"
            else -> null
        }
    }

    /**
     * Llamado cada vez que cambia el estado de los sensores o la app vuelve a primer plano.
     * Si había alertas prioritarias programadas esperando presencia del usuario, las libera ahora.
     */
    fun onPresenceUpdated(
        snapshot: StudioEnvironmentSnapshot,
        appInForeground: Boolean,
        nowMs: Long = clockMs(),
    ): List<DeferredPresenceAlert> {
        val trigger = detectPresenceTrigger(snapshot, appInForeground, nowMs) ?: return emptyList()
        val toDeliver: List<DeferredPresenceAlert>
        synchronized(lock) {
            val pending = _state.value.deferredAlerts.filter { it.deliveredAtMs == 0L }
            if (pending.isEmpty()) return emptyList()
            val priorityOrder = listOf(
                DeferredAlertKind.INCOMING_CONTACT_AUTH,
                DeferredAlertKind.CONTACT_RESULT_GRANTED,
                DeferredAlertKind.BOARD_MATCH_FOUND,
                DeferredAlertKind.CANDIDATES_FOUND,
                DeferredAlertKind.CONTACT_RESULT_DENIED,
            )
            toDeliver = pending.sortedBy { priorityOrder.indexOf(it.kind).takeIf { i -> i >= 0 } ?: 99 }
            _state.update { st ->
                st.copy(
                    deferredAlerts = st.deferredAlerts.map { alert ->
                        if (alert.deliveredAtMs == 0L) alert.copy(deliveredAtMs = nowMs, triggerReason = trigger) else alert
                    },
                )
            }
            persistLocked()
        }
        toDeliver.forEach { alert -> onDeliverAlert(alert, false) }
        return toDeliver
    }

    fun pendingDeferredAlerts(): List<DeferredPresenceAlert> =
        _state.value.deferredAlerts.filter { it.deliveredAtMs == 0L }

    fun removeUserContact(contactId: String) {
        synchronized(lock) {
            _state.update { st ->
                st.copy(userContacts = st.userContacts.filterNot { it.id == contactId })
            }
            persistLocked()
        }
    }

    // --- Perfil progresivo construido por MUR (interacciones reales + web segura en reposo) ---

    /**
     * Extrae pistas reales del historial/chat del usuario y las agrega como sugerencias
     * (y rellena únicamente el campo vacío en borrador local si es declaración directa de alta confianza).
     */
    fun ingestInteractionSignals(
        rawText: String,
        source: ProfileEvidenceSource = ProfileEvidenceSource.USER_CHAT,
    ): List<ProfileSuggestion> {
        if (!_state.value.researchSettings.autoBuildFromInteractions) return emptyList()
        val added: List<ProfileSuggestion>
        synchronized(lock) {
            val st = _state.value
            val found = ProgressiveProfileBuilder.extractFromText(
                rawText = rawText,
                source = source,
                existingProfile = st.localPublicProfile,
                existingSuggestions = st.profileSuggestions,
                nowMs = clockMs(),
            )
            if (found.isEmpty()) return emptyList()
            _state.update { cur ->
                cur.copy(profileSuggestions = (found + cur.profileSuggestions).take(40))
            }
            persistLocked()
            added = found
        }
        return added
    }

    /** Escanea `USER.md`, `MEMORY.md` y rasgos reales aprendidos para proponer datos sin rellenar a mano. */
    fun ingestMemoryAndTraits(
        userDocText: String,
        traitDetails: List<String>,
    ): List<ProfileSuggestion> {
        if (!_state.value.researchSettings.autoBuildFromInteractions) return emptyList()
        val added: List<ProfileSuggestion>
        synchronized(lock) {
            val st = _state.value
            val found = ProgressiveProfileBuilder.extractFromMemoryAndTraits(
                userDocText = userDocText,
                traitDetails = traitDetails,
                existingProfile = st.localPublicProfile,
                existingSuggestions = st.profileSuggestions,
                nowMs = clockMs(),
            )
            if (found.isEmpty()) return emptyList()
            _state.update { cur ->
                cur.copy(profileSuggestions = (found + cur.profileSuggestions).take(40))
            }
            persistLocked()
            added = found
        }
        return added
    }

    /** Aprueba una sugerencia y la integra al perfil público laboral (anuncia solo si es visible). */
    suspend fun applyProfileSuggestion(suggestionId: String, announceIfVisible: Boolean = true): UserPublicNetworkingProfile? {
        val merged: UserPublicNetworkingProfile
        synchronized(lock) {
            val st = _state.value
            val sug = st.profileSuggestions.firstOrNull { it.id == suggestionId } ?: return null
            merged = ProgressiveProfileBuilder.mergeSuggestionIntoProfile(st.localPublicProfile, sug, clockMs())
            _state.update { cur ->
                cur.copy(
                    localPublicProfile = merged,
                    profileSuggestions = cur.profileSuggestions.filterNot { it.id == suggestionId },
                )
            }
            persistLocked()
        }
        if (announceIfVisible && merged.discoverableInCircle && merged.isConfigured) {
            broadcastPacket(
                NetworkingWirePacket(
                    kind = "profile_announce",
                    profile = merged.copy(
                        peerId = localPeerIdProvider().ifBlank { merged.peerId },
                        murName = localMurNameProvider().ifBlank { merged.murName },
                    ),
                    requesterPeerId = localPeerIdProvider(),
                    requesterName = localMurNameProvider(),
                    sentAtMs = clockMs(),
                ),
            )
        }
        return merged
    }

    /**
     * Aprueba de un toque SOLO las sugerencias que provienen directamente de la interacción local
     * (conversación, USER.md, aprendizaje real). Los hallazgos web SIEMPRE requieren verificación individual.
     */
    suspend fun approveLocalSuggestions(announceIfVisible: Boolean = true): Int {
        val localCount: Int
        val merged: UserPublicNetworkingProfile
        synchronized(lock) {
            val st = _state.value
            val localSugs = st.profileSuggestions.filter { it.source != ProfileEvidenceSource.WEB_RESEARCH }
            if (localSugs.isEmpty()) return 0
            localCount = localSugs.size
            val now = clockMs()
            merged = localSugs.fold(st.localPublicProfile) { acc, sug ->
                ProgressiveProfileBuilder.mergeSuggestionIntoProfile(acc, sug, now)
            }
            _state.update { cur ->
                cur.copy(
                    localPublicProfile = merged,
                    profileSuggestions = cur.profileSuggestions.filter { it.source == ProfileEvidenceSource.WEB_RESEARCH },
                )
            }
            persistLocked()
        }
        if (announceIfVisible && merged.discoverableInCircle && merged.isConfigured) {
            broadcastPacket(
                NetworkingWirePacket(
                    kind = "profile_announce",
                    profile = merged.copy(
                        peerId = localPeerIdProvider().ifBlank { merged.peerId },
                        murName = localMurNameProvider().ifBlank { merged.murName },
                    ),
                    requesterPeerId = localPeerIdProvider(),
                    requesterName = localMurNameProvider(),
                    sentAtMs = clockMs(),
                ),
            )
        }
        return localCount
    }

    /** Descarta una sugerencia; si era web y se marca `blockDomain`, evita futuros homónimos de ese dominio. */
    fun rejectProfileSuggestion(suggestionId: String, blockDomain: Boolean = false) {
        synchronized(lock) {
            val st = _state.value
            val sug = st.profileSuggestions.firstOrNull { it.id == suggestionId } ?: return
            val nextBlocked = if (blockDomain && sug.sourceDomain.isNotBlank()) {
                (st.researchSettings.blockedDomains + sug.sourceDomain.lowercase().trim()).distinct().take(40)
            } else {
                st.researchSettings.blockedDomains
            }
            _state.update { cur ->
                cur.copy(
                    profileSuggestions = cur.profileSuggestions.filterNot { it.id == suggestionId },
                    researchSettings = cur.researchSettings.copy(blockedDomains = nextBlocked),
                )
            }
            persistLocked()
        }
    }

    fun updateResearchSettings(transform: (ProfileResearchSettings) -> ProfileResearchSettings) {
        synchronized(lock) {
            _state.update { st ->
                st.copy(researchSettings = transform(st.researchSettings))
            }
            persistLocked()
        }
    }

    fun setResearchingProfile(running: Boolean) {
        _state.update { it.copy(isResearchingProfile = running) }
    }

    fun recordWebResearchOutcome(
        query: String,
        status: String,
        newSuggestions: List<ProfileSuggestion>,
        nowMs: Long = clockMs(),
    ) {
        synchronized(lock) {
            _state.update { cur ->
                val merged = (newSuggestions + cur.profileSuggestions)
                    .distinctBy { it.field to UserNetworkingMatcher.normalize(it.value) }
                    .take(40)
                cur.copy(
                    isResearchingProfile = false,
                    profileSuggestions = merged,
                    researchSettings = cur.researchSettings.copy(
                        lastResearchAtMs = nowMs,
                        lastResearchQuery = query,
                        lastResearchStatus = status,
                    ),
                )
            }
            persistLocked()
        }
    }

    fun dismissRequest(requestId: String) {
        synchronized(lock) {
            _state.update { st ->
                st.copy(
                    requests = st.requests.filterNot { it.id == requestId },
                    deferredAlerts = st.deferredAlerts.filterNot { it.requestId == requestId },
                )
            }
            persistLocked()
        }
    }

    fun buildPromptDigest(): String {
        val st = _state.value
        val now = clockMs()
        val activeBoard = st.bulletinPosts.filterNot { it.isExpired(now) }
        val parts = mutableListOf(
            "REGLA DE IDENTIDAD: Los pares del Enjambre son otros MURs (nodos intermediarios), NO son contactos personales del usuario. " +
                "Los contactos reales del usuario viven únicamente en 'Contactos' y solo se agregan tras autorización explícita.",
            "SEPARACIÓN DE CANALES (OBLIGATORIO): `web_search` busca SOLO en internet pública. " +
                "`circle_board` opera sobre el Tablón público del círculo de MURs (visible en el Enjambre, con TTL y sincronización al conectar). " +
                "NUNCA digas que buscaste, publicaste o avisaste a tu círculo de MURs si solo usaste `web_search`, ni prometas haber enviado algo si no ejecutaste `circle_board` y leíste su conteo real `deliveredToPeers`.",
            "PERFIL PROGRESIVO: No obligues al usuario a rellenar formularios manuales. Construye su perfil laboral poco a poco a partir de sus conversaciones reales, y pide confirmar sugerencias cuando sea natural.",
        )
        if (st.localPublicProfile.isConfigured) {
            parts += "Tu usuario (perfil público laboral, ${st.profileCompletenessPercent}%): ${st.localPublicProfile.compactSummary()}"
        } else {
            parts += "Perfil laboral del usuario aún en construcción (${st.profileCompletenessPercent}%)."
        }
        if (st.profileSuggestions.isNotEmpty()) {
            parts += "Sugerencias pendientes por confirmar: ${st.profileSuggestions.size} (ej. ${st.profileSuggestions.take(2).joinToString { "${it.field.labelEs}: ${it.value}" }})"
        }
        if (activeBoard.isNotEmpty()) {
            val mineCount = activeBoard.count { it.isMine }
            val peerCount = activeBoard.size - mineCount
            parts += "Tablón del círculo activo: $mineCount propio(s), $peerCount de otros MURs, ${st.boardReplies.size} coincidencia(s)."
        }
        if (st.userContacts.isNotEmpty()) {
            parts += "Contactos humanos autorizados del usuario: ${st.userContacts.size} guardado(s) (${st.userContacts.take(5).joinToString { it.displayName }})"
        }
        st.activeAuthPending?.let { auth ->
            val note = if (auth.status == ContactAuthStatus.AWAITING_DECLINE_REASON) {
                "ESPERANDO MOTIVO DEL RECHAZO"
            } else {
                "ESPERANDO AUTORIZACIÓN A VIVA VOZ"
            }
            parts += "PRIORIDAD [$note]: ${auth.requesterUserName} (vía ${auth.requesterMurName}) pide contacto por \"${auth.needSummary}\"."
        }
        val readyReqs = st.requests.filter { it.status == NetworkingRequestStatus.CANDIDATES_READY }
        if (readyReqs.isNotEmpty()) {
            parts += "Candidatos listos: " + readyReqs.take(3).joinToString(" | ") { r ->
                "${r.query}: ${r.candidates.take(2).joinToString { it.userPublicName }}"
            }
        }
        val waitingAlerts = pendingDeferredAlerts()
        if (waitingAlerts.isNotEmpty()) {
            parts += "Avisos programados para cuando el usuario tome el móvil: ${waitingAlerts.size}"
        }
        return parts.joinToString("\n")
    }

    private fun scheduleOrDeliverAlert(
        kind: DeferredAlertKind,
        requestId: String,
        summaryTitle: String,
        spokenText: String,
    ) {
        val now = clockMs()
        val present = isUserPresentNow()
        val alert = DeferredPresenceAlert(
            id = "alert_${UUID.randomUUID().toString().take(8)}",
            kind = kind,
            requestId = requestId,
            spokenText = spokenText,
            summaryTitle = summaryTitle,
            createdAtMs = now,
            deliveredAtMs = if (present) now else 0L,
            triggerReason = if (present) "usuario presente" else "",
        )
        synchronized(lock) {
            _state.update { st ->
                st.copy(deferredAlerts = (listOf(alert) + st.deferredAlerts).take(30))
            }
            persistLocked()
        }
        if (present) {
            onDeliverAlert(alert, true)
        }
    }

    private fun persistLocked() {
        store?.saveState(_state.value)
    }
}
