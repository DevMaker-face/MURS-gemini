package com.example.capabilities.networking

import kotlinx.serialization.Serializable
import java.text.Normalizer

const val SWARM_NET_PREFIX = "__SWARM_NET__"

/**
 * Perfil público de networking del usuario (solo datos laborales, habilidades y servicios).
 * NUNCA incluye teléfono, WhatsApp, correo privado, dirección exacta ni credenciales.
 */
@Serializable
data class UserPublicNetworkingProfile(
    val peerId: String = "",
    val murName: String = "",
    val publicDisplayName: String = "",
    val headline: String = "",
    val servicesOffered: List<String> = emptyList(),
    val skills: List<String> = emptyList(),
    val knowledgeAreas: List<String> = emptyList(),
    val zoneOrCity: String = "",
    val availability: String = "",
    val bio: String = "",
    val discoverableInCircle: Boolean = true,
    val updatedAtMs: Long = 0L,
) {
    val isConfigured: Boolean
        get() = publicDisplayName.isNotBlank() &&
            (headline.isNotBlank() || servicesOffered.isNotEmpty() || skills.isNotEmpty() || knowledgeAreas.isNotEmpty())

    fun searchableText(): String = buildString {
        append(publicDisplayName).append(' ')
        append(headline).append(' ')
        append(servicesOffered.joinToString(" ")).append(' ')
        append(skills.joinToString(" ")).append(' ')
        append(knowledgeAreas.joinToString(" ")).append(' ')
        append(zoneOrCity).append(' ')
        append(bio)
    }

    fun compactSummary(): String = buildString {
        append(publicDisplayName.ifBlank { "Usuario" })
        if (headline.isNotBlank()) append(" — $headline")
        if (servicesOffered.isNotEmpty()) append(" · Servicios: ${servicesOffered.take(4).joinToString(", ")}")
        if (zoneOrCity.isNotBlank()) append(" · Zona: $zoneOrCity")
    }
}

/**
 * Datos privados de contacto del usuario.
 * Viven exclusivamente en disco local y jamás se envían por el Enjambre sin
 * autorización explícita (por voz o toque) para cada solicitud concreta.
 */
@Serializable
data class UserPrivateContactInfo(
    val phone: String = "",
    val whatsapp: String = "",
    val email: String = "",
    val preferredChannel: String = "WhatsApp",
    val extraNote: String = "",
) {
    val hasAnyContact: Boolean
        get() = phone.isNotBlank() || whatsapp.isNotBlank() || email.isNotBlank()

    fun formattedForUser(): String = buildList {
        if (phone.isNotBlank()) add("Tel: $phone")
        if (whatsapp.isNotBlank()) add("WhatsApp: $whatsapp")
        if (email.isNotBlank()) add("Correo: $email")
        if (preferredChannel.isNotBlank() && isNotEmpty()) add("Preferido: $preferredChannel")
        if (extraNote.isNotBlank()) add("Nota: $extraNote")
    }.joinToString(" · ")
}

@Serializable
enum class SearchChannel(val labelEs: String) {
    WEB("Internet"),
    CIRCLE_BOARD("Tablón del círculo"),
    BOTH("Internet y círculo"),
}

@Serializable
enum class BulletinKind(val labelEs: String) {
    SEEKING_WORK("Busco trabajo"),
    OFFERING_SERVICE("Ofrezco servicio"),
    SEEKING_SERVICE("Busco servicio"),
    OPPORTUNITY("Oportunidad laboral");

    fun isComplementaryTo(other: BulletinKind): Boolean = when (this) {
        SEEKING_WORK -> other == OPPORTUNITY
        OPPORTUNITY -> other == SEEKING_WORK
        SEEKING_SERVICE -> other == OFFERING_SERVICE
        OFFERING_SERVICE -> other == SEEKING_SERVICE
    }
}

/**
 * Anuncio público del Tablón del círculo de MURs.
 * Se comparte únicamente entre pares aprobados del Enjambre con TTL (por defecto 7 días),
 * se sincroniza al conectar (store-and-forward) y jamás incluye datos privados de contacto.
 */
@Serializable
data class CircleBulletinPost(
    val id: String,
    val authorPeerId: String = "",
    val authorMurName: String = "",
    val authorPublicName: String = "",
    val kind: BulletinKind = BulletinKind.SEEKING_WORK,
    val title: String,
    val summary: String,
    val tags: List<String> = emptyList(),
    val zoneOrCity: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = createdAtMs,
    val expiresAtMs: Long = createdAtMs + DEFAULT_BULLETIN_TTL_MS,
    val isMine: Boolean = false,
    val deliveredToPeers: Int = 0,
    val matchedByPeerCount: Int = 0,
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        expiresAtMs > 0L && nowMs >= expiresAtMs

    fun remainingDays(nowMs: Long = System.currentTimeMillis()): Int {
        val diff = expiresAtMs - nowMs
        if (diff <= 0L) return 0
        return ((diff + 86_399_999L) / 86_400_000L).toInt().coerceAtLeast(1)
    }

    fun searchableText(): String = buildString {
        append(title).append(' ')
        append(summary).append(' ')
        append(tags.joinToString(" ")).append(' ')
        append(zoneOrCity).append(' ')
        append(authorPublicName)
    }
}

/**
 * Respuesta pública de coincidencia enviada por otro MUR al Tablón.
 * Nunca contiene teléfono, WhatsApp, correo ni dirección privada.
 */
@Serializable
data class BoardReply(
    val id: String,
    val postId: String,
    val fromPeerId: String,
    val fromMurName: String,
    val fromPublicName: String,
    val message: String,
    val matchScore: Int = 0,
    val receivedAtMs: Long = System.currentTimeMillis(),
)

data class PublishBoardResult(
    val post: CircleBulletinPost,
    val deliveredToPeers: Int,
    val queuedForSync: Boolean,
    val strippedPii: Boolean = false,
) {
    fun factualReportEs(): String {
        val delivery = if (deliveredToPeers > 0) {
            "enviado en vivo a $deliveredToPeers MUR(s) en línea"
        } else {
            "0 MUR(s) en línea ahora mismo (guardado en cola para sincronizar cuando se conecten)"
        }
        val piiNote = if (strippedPii) " Se omitieron datos privados antes de publicar." else ""
        return "Anuncio público \"${post.title}\" (${post.kind.labelEs}, id ${post.id}) publicado en el Tablón del círculo: $delivery. " +
            "Vence en ${post.remainingDays()} día(s).$piiNote " +
            "Esto es distinto de una búsqueda web en internet."
    }
}

const val DEFAULT_BULLETIN_TTL_MS = 7L * 24L * 60L * 60L * 1000L

/**
 * Sobre tipado de networking prioritario que viaja cifrado dentro de SwarmHub (`__SWARM_NET__`).
 * Siempre se procesa con prioridad sobre la conversación autónoma habitual entre MUR.
 */
@Serializable
data class NetworkingWirePacket(
    val kind: String, // profile_announce | search_req | search_hit | contact_req | contact_res | board_publish | board_sync | board_reply
    val requestId: String = "",
    val profile: UserPublicNetworkingProfile? = null,
    val query: String = "",
    val tags: List<String> = emptyList(),
    val urgency: String = "normal", // normal | high
    val requesterPeerId: String = "",
    val requesterName: String = "",
    val sourceHint: String = "", // user_request | chat_detected | vision_detected
    val candidate: NetworkingCandidate? = null,
    val needSummary: String = "",
    val granted: Boolean = false,
    val contact: UserPrivateContactInfo? = null,
    val declineReason: String = "",
    val responderName: String = "",
    val boardPost: CircleBulletinPost? = null,
    val boardPosts: List<CircleBulletinPost> = emptyList(),
    val boardReply: BoardReply? = null,
    val introducedInviteCard: String = "",
    val sentAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class NetworkingCandidate(
    val peerId: String,
    val murName: String,
    val userPublicName: String,
    val headline: String = "",
    val servicesOffered: List<String> = emptyList(),
    val skills: List<String> = emptyList(),
    val knowledgeAreas: List<String> = emptyList(),
    val zoneOrCity: String = "",
    val availability: String = "",
    val matchScore: Int = 0,
    val matchedTerms: List<String> = emptyList(),
    val status: CandidateStatus = CandidateStatus.OFFERED,
    val declineReason: String = "",
    val sharedContact: UserPrivateContactInfo? = null,
    val peerDeclineReason: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
enum class CandidateStatus(val labelEs: String) {
    OFFERED("Disponible"),
    CONTACT_REQUESTED("Esperando autorización"),
    CONTACT_GRANTED("Contacto recibido"),
    CONTACT_DENIED_BY_PEER("No autorizado por el otro usuario"),
    DECLINED_BY_USER("Descartado"),
}

@Serializable
enum class NetworkingRequestStatus(val labelEs: String) {
    SEARCHING("Buscando en tu círculo"),
    CANDIDATES_READY("Candidatos encontrados"),
    AWAITING_PEER_AUTH("Esperando autorización del contacto"),
    RESOLVED("Resuelto"),
    NO_MATCH("Sin candidatos en línea"),
}

@Serializable
data class NetworkingRequest(
    val id: String,
    val query: String,
    val source: String = "user_request", // user_request | chat_detected | vision_detected
    val urgency: String = "high",
    val status: NetworkingRequestStatus = NetworkingRequestStatus.SEARCHING,
    val candidates: List<NetworkingCandidate> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
enum class ContactAuthStatus(val labelEs: String) {
    PENDING_USER_AUTH("Esperando tu autorización"),
    AWAITING_DECLINE_REASON("Indica motivo del rechazo"),
    GRANTED("Autorizado y enviado"),
    DECLINED("Rechazado"),
}

/**
 * Solicitud entrante de otro MUR pidiendo los datos de contacto privados del usuario.
 * Requiere autorización explícita a viva voz (o toque); si se deniega, MUR pide un motivo.
 */
@Serializable
data class IncomingContactAuthRequest(
    val requestId: String,
    val requesterPeerId: String,
    val requesterMurName: String,
    val requesterUserName: String,
    val needSummary: String,
    val status: ContactAuthStatus = ContactAuthStatus.PENDING_USER_AUTH,
    val declineReason: String = "",
    val receivedAtMs: Long = System.currentTimeMillis(),
    val resolvedAtMs: Long = 0L,
)

@Serializable
enum class DeferredAlertKind {
    CANDIDATES_FOUND,
    INCOMING_CONTACT_AUTH,
    CONTACT_RESULT_GRANTED,
    CONTACT_RESULT_DENIED,
    BOARD_MATCH_FOUND,
}

/**
 * Notificación prioritaria programada cuando el usuario no tiene el móvil en la mano,
 * ni en el bolsillo, ni hay presencia detectada por sensores.
 */
@Serializable
data class DeferredPresenceAlert(
    val id: String,
    val kind: DeferredAlertKind,
    val requestId: String,
    val spokenText: String,
    val summaryTitle: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val deliveredAtMs: Long = 0L,
    val triggerReason: String = "",
)

@Serializable
data class NetworkingFeedbackEntry(
    val requestId: String,
    val query: String,
    val candidateName: String,
    val accepted: Boolean,
    val reason: String = "",
    val atMs: Long = System.currentTimeMillis(),
)

/**
 * Contacto humano autorizado del USUARIO (distinto de los pares MUR del Enjambre).
 * Solo se crea cuando la otra persona autoriza explícitamente compartir sus datos
 * vía Networking; vive en `user-contacts.json` e independientemente del Enjambre.
 */
@Serializable
data class AuthorizedUserContact(
    val id: String,
    val displayName: String,
    val headline: String = "",
    val servicesOffered: List<String> = emptyList(),
    val zoneOrCity: String = "",
    val contact: UserPrivateContactInfo,
    val sourceMurPeerId: String = "",
    val sourceMurName: String = "",
    val reasonOrNeed: String = "",
    val addedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
enum class ProfileFieldKind(val labelEs: String) {
    NAME("Nombre público"),
    HEADLINE("Rol / profesión"),
    SERVICE("Servicio"),
    SKILL("Habilidad"),
    KNOWLEDGE("Conocimiento"),
    ZONE("Zona / ciudad"),
    AVAILABILITY("Disponibilidad"),
    BIO("Resumen"),
}

@Serializable
enum class ProfileEvidenceSource(val labelEs: String) {
    USER_CHAT("Conversación"),
    MEMORY_DOC("USER.md / Memoria"),
    LEARNED_TRAIT("Aprendizaje real"),
    WEB_RESEARCH("Web (por verificar)"),
    USER_MANUAL("Manual"),
}

@Serializable
data class ProfileSuggestion(
    val id: String,
    val field: ProfileFieldKind,
    val value: String,
    val source: ProfileEvidenceSource,
    val evidenceSnippet: String = "",
    val sourceUrl: String = "",
    val sourceDomain: String = "",
    val confidence: Int = 70, // 0..100
    val matchSignals: List<String> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class ProfileResearchSettings(
    val autoBuildFromInteractions: Boolean = true,
    /** Opt-in explícito: nunca investiga en internet sin permiso del usuario. */
    val allowIdleWebResearch: Boolean = false,
    val requireChargingForWeb: Boolean = true,
    val requireUnattendedForWeb: Boolean = true,
    val cooldownHours: Int = 24,
    val lastResearchAtMs: Long = 0L,
    val lastResearchStatus: String = "",
    val lastResearchQuery: String = "",
    val blockedDomains: List<String> = emptyList(),
)

data class UserNetworkingState(
    val localPublicProfile: UserPublicNetworkingProfile = UserPublicNetworkingProfile(),
    val localPrivateContact: UserPrivateContactInfo = UserPrivateContactInfo(),
    val peerProfiles: List<UserPublicNetworkingProfile> = emptyList(),
    /** Contactos humanos autorizados del usuario (NO son MURs del Enjambre). */
    val userContacts: List<AuthorizedUserContact> = emptyList(),
    /** Sugerencias progresivas construidas por MUR desde historia real e investigación segura. */
    val profileSuggestions: List<ProfileSuggestion> = emptyList(),
    val researchSettings: ProfileResearchSettings = ProfileResearchSettings(),
    val isResearchingProfile: Boolean = false,
    val requests: List<NetworkingRequest> = emptyList(),
    val incomingAuthRequests: List<IncomingContactAuthRequest> = emptyList(),
    val deferredAlerts: List<DeferredPresenceAlert> = emptyList(),
    val feedbackHistory: List<NetworkingFeedbackEntry> = emptyList(),
    /** Anuncios públicos del Tablón del círculo (TTL 7 días, store-and-forward). */
    val bulletinPosts: List<CircleBulletinPost> = emptyList(),
    /** Coincidencias públicas recibidas desde otros MURs sobre anuncios del Tablón. */
    val boardReplies: List<BoardReply> = emptyList(),
) {
    val activeAuthPending: IncomingContactAuthRequest?
        get() = incomingAuthRequests.firstOrNull {
            it.status == ContactAuthStatus.PENDING_USER_AUTH || it.status == ContactAuthStatus.AWAITING_DECLINE_REASON
        }

    val pendingSuggestionsCount: Int
        get() = profileSuggestions.size

    val pendingCount: Int
        get() = incomingAuthRequests.count {
            it.status == ContactAuthStatus.PENDING_USER_AUTH || it.status == ContactAuthStatus.AWAITING_DECLINE_REASON
        } + requests.count { it.status == NetworkingRequestStatus.CANDIDATES_READY }

    val activeBulletinCount: Int
        get() = bulletinPosts.count { !it.isExpired() }

    val profileCompletenessPercent: Int
        get() {
            var score = 0
            if (localPublicProfile.publicDisplayName.isNotBlank()) score += 20
            if (localPublicProfile.headline.isNotBlank()) score += 20
            if (localPublicProfile.servicesOffered.isNotEmpty()) score += 20
            if (localPublicProfile.skills.isNotEmpty()) score += 15
            if (localPublicProfile.knowledgeAreas.isNotEmpty()) score += 10
            if (localPublicProfile.zoneOrCity.isNotBlank()) score += 10
            if (localPublicProfile.availability.isNotBlank() || localPublicProfile.bio.isNotBlank()) score += 5
            return score.coerceIn(0, 100)
        }
}

/**
 * Resultado del matching entre una necesidad y un perfil público de networking.
 */
data class ProfileMatchResult(
    val score: Int,
    val matchedTerms: List<String>,
)

/**
 * Motor puro de coincidencia de perfiles, detección proactiva de necesidades
 * (texto/historial/visión) y clasificación de respuestas por voz/chat.
 */
object UserNetworkingMatcher {

    private val STOP_WORDS = setOf(
        "de", "del", "la", "las", "el", "los", "un", "una", "unos", "unas", "y", "o", "en", "por",
        "para", "con", "sin", "que", "me", "mi", "mis", "tu", "tus", "su", "sus", "al", "se", "es",
        "necesito", "busco", "buscar", "alguien", "servicio", "servicios", "ayuda", "favor", "urgent",
        "urgente", "hola", "mur", "puedes", "pueda", "hacer", "reparar", "arreglo", "arreglar",
        "quiero", "tengo", "esta", "este", "esto", "aqui", "ahora", "mucho", "algo",
    )

    private val SYNONYM_GROUPS = listOf(
        setOf("electricista", "electrico", "electrica", "electricidad", "luz", "enchufe", "tablero", "cortocircuito", "cableado", "voltaje", "amperaje", "lampara", "interruptor"),
        setOf("gasfiter", "gasfiteria", "plomero", "plomeria", "fontanero", "caneria", "tuberia", "tubo", "fuga", "gotera", "llave", "grifo", "desague", "inodoro", "agua", "roto", "rota"),
        setOf("carpintero", "carpinteria", "mueble", "puerta", "bisagra", "madera", "cerradura", "cerrajero", "cerrajeria"),
        setOf("pintor", "pintura", "pared", "muro", "humedad", "yeso", "albanil", "albanileria", "construccion", "obra"),
        setOf("mecanico", "mecanica", "auto", "vehiculo", "coche", "freno", "motor", "bateria", "neumatico"),
        setOf("computador", "computadora", "pc", "laptop", "notebook", "tecnico", "soporte", "informatica", "wifi", "red", "redes", "servidor", "linux", "software", "programador", "desarrollador", "app", "web"),
        setOf("abogado", "legal", "contrato", "demanda", "notaria", "asesoria", "juridico"),
        setOf("contador", "contabilidad", "impuesto", "impuestos", "factura", "finanzas", "tributario"),
        setOf("medico", "doctor", "salud", "enfermero", "enfermeria", "kinesiologo", "psicologo", "dentista"),
        setOf("profesor", "tutor", "clases", "ingles", "matematicas", "capacitacion", "disenador", "diseno", "grafico"),
        setOf("limpieza", "aseo", "jardinero", "jardineria", "mudanza", "flete", "transporte"),
        setOf("climatizacion", "aire", "acondicionado", "calefaccion", "estufa", "refrigerador", "electrodomestico", "tecnico"),
    )

    fun normalize(raw: String): String =
        Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("[\\u0300-\\u036f]"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun extractKeywords(raw: String): List<String> =
        normalize(raw)
            .split(' ')
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .distinct()

    private fun expandSynonyms(tokens: Set<String>): Set<String> {
        val expanded = tokens.toMutableSet()
        for (group in SYNONYM_GROUPS) {
            if (group.any { g -> tokens.any { t -> t == g || (t.length >= 4 && g.startsWith(t)) || (g.length >= 4 && t.startsWith(g)) } }) {
                expanded.addAll(group)
            }
        }
        return expanded
    }

    /**
     * Evalúa qué tan bien encaja un perfil público con una necesidad (consulta).
     * Devuelve null si no hay coincidencia real.
     */
    fun scoreMatch(query: String, profile: UserPublicNetworkingProfile): ProfileMatchResult? {
        if (!profile.discoverableInCircle) return null
        val queryTokens = extractKeywords(query).toSet()
        if (queryTokens.isEmpty()) return null
        val expandedQuery = expandSynonyms(queryTokens)

        val servicesText = normalize(profile.servicesOffered.joinToString(" "))
        val headlineText = normalize(profile.headline)
        val skillsText = normalize((profile.skills + profile.knowledgeAreas).joinToString(" "))
        val bioText = normalize(profile.bio + " " + profile.zoneOrCity)

        val profileTokens = extractKeywords(profile.searchableText()).toSet()
        val expandedProfile = expandSynonyms(profileTokens)

        var score = 0
        val matched = mutableSetOf<String>()

        for (qt in queryTokens) {
            val stem = qt.take(5.coerceAtMost(qt.length))
            when {
                qt in servicesText || (stem.length >= 4 && stem in servicesText) -> {
                    score += 35
                    matched += qt
                }
                qt in headlineText || (stem.length >= 4 && stem in headlineText) -> {
                    score += 28
                    matched += qt
                }
                qt in skillsText || (stem.length >= 4 && stem in skillsText) -> {
                    score += 22
                    matched += qt
                }
                qt in bioText -> {
                    score += 12
                    matched += qt
                }
            }
        }

        // Semantic synonym overlap (e.g., "cañería rota" -> "gasfíter" / "plomería")
        val sharedSynonyms = expandedQuery.intersect(expandedProfile)
        if (sharedSynonyms.isNotEmpty() && matched.isEmpty()) {
            score += (sharedSynonyms.size.coerceAtMost(4) * 14)
            matched.addAll(sharedSynonyms.take(3))
        } else if (sharedSynonyms.isNotEmpty()) {
            score += (sharedSynonyms.size.coerceAtMost(3) * 6)
        }

        return if (score >= 14) {
            ProfileMatchResult(score = score.coerceAtMost(100), matchedTerms = matched.take(5).toList())
        } else {
            null
        }
    }

    /**
     * Detecta si un mensaje del usuario o una descripción de cámara (`vision_look`)
     * expresa una necesidad de servicio o problema reparable/profesional.
     */
    fun detectNeedFromText(text: String, fromVision: Boolean = false): String? {
        val clean = text.trim()
        if (clean.length < 6) return null
        val norm = normalize(clean)

        if (fromVision) {
            val visionProblems = listOf(
                listOf("caneria rota", "tuberia rota", "tubo roto", "fuga de agua", "filtracion", "gotera") to
                    "reparación de cañería / gasfitería",
                listOf("enchufe quemado", "cable pelado", "cortocircuito", "tablero electrico", "chispas") to
                    "servicio de reparación eléctrica",
                listOf("cerradura rota", "puerta danada", "bisagra rota") to
                    "carpintería o cerrajería",
                listOf("humedad en pared", "grieta", "pared rota", "filtracion") to
                    "albañilería / reparación de humedad",
                listOf("pantalla rota", "error en servidor", "auto averiado", "neumatico pinchado") to
                    "soporte técnico / reparación",
            )
            for ((triggers, need) in visionProblems) {
                if (triggers.any { it in norm }) return need
            }
            return null
        }

        // Explicit networking / service search cues
        val explicitSearchRegex = Regex(
            "(?:necesito|busco|buscar|consigue|encuentra|conoceras?|alguien que|me hace falta|requiero)\\s+(?:un\\s+|una\\s+|algun\\s+|alguna\\s+|alguien\\s+para\\s+|servicio\\s+de\\s+|servicio\\s+)?(.{4,70})",
        )
        explicitSearchRegex.find(norm)?.let { m ->
            val captured = m.groupValues[1]
                .replace(Regex("\\s+(?:en mi circulo|por favor|porfa|urgente|ahora|rapido|cerca)$"), "")
                .trim()
            val kws = extractKeywords(captured)
            val isServiceCue = kws.any { k -> SYNONYM_GROUPS.any { g -> g.any { it.startsWith(k.take(4)) || k.startsWith(it.take(4)) } } } ||
                "servicio" in norm || "reparacion" in norm || "circulo" in norm || "contacto" in norm || "profesional" in norm || "tecnico" in norm
            if (isServiceCue && captured.isNotBlank()) return captured
        }

        // Urgent household/work problem statements
        val problemRegex = Regex(
            "(?:se rompio|se quemo|se dano|tengo una fuga|hay una fuga|no funciona el|no funciona la|problema con)\\s+(?:la\\s+|el\\s+|una\\s+|un\\s+)?(.{3,55})",
        )
        problemRegex.find(norm)?.let { m ->
            val target = m.groupValues[1].trim()
            val kws = extractKeywords(target)
            if (kws.any { k -> SYNONYM_GROUPS.any { g -> g.any { it.startsWith(k.take(4)) || k.startsWith(it.take(4)) } } }) {
                return "reparación de $target"
            }
        }
        return null
    }

    /**
     * Distingue explícitamente si una consulta del usuario apunta a internet (`WEB`),
     * al Tablón del círculo de MURs (`CIRCLE_BOARD`) o a ambos (`BOTH`).
     * Evita confundir una búsqueda web con una publicación/consulta en el Enjambre.
     */
    fun classifySearchChannel(text: String): SearchChannel {
        val norm = normalize(text)
        val asksWeb = listOf(
            "internet", "en la web", "por la web", "google", "online", "portales",
            "linkedin", "computrabajo", "indeed", "getonboard", "paginas web", "sitios web",
        ).any { it in norm }
        val asksCircle = listOf(
            "circulo", "enjambre", "otros mur", "tus mur", "tablon", "anuncio",
            "red de mur", "comunidad mur", "networking",
        ).any { it in norm }
        val asksJobFromProfile = isJobOpportunitySearch(text)
        return when {
            asksWeb && asksCircle -> SearchChannel.BOTH
            asksCircle -> SearchChannel.CIRCLE_BOARD
            asksWeb -> SearchChannel.WEB
            asksJobFromProfile -> SearchChannel.BOTH
            else -> SearchChannel.WEB
        }
    }

    /** Detecta solicitudes de búsqueda de empleo/oportunidades basadas en el perfil del usuario. */
    fun isJobOpportunitySearch(text: String): Boolean {
        val norm = normalize(text)
        val hasAction = listOf("busca", "buscar", "encuentra", "encontrar", "consigue", "revisa", "explora", "oportunidad").any { it in norm }
        val hasWorkTarget = listOf(
            "oportunidad laboral", "oportunidades laborales", "trabajo", "empleo",
            "puesto", "vacante", "chamba", "proyecto freelance", "oferta laboral", "ofertas laborales",
        ).any { it in norm }
        return hasAction && hasWorkTarget
    }

    /** Evalúa coincidencia textual entre un anuncio del Tablón y un texto o perfil. */
    fun scoreBoardPostMatch(post: CircleBulletinPost, otherText: String): ProfileMatchResult? {
        val aTokens = extractKeywords(post.searchableText()).toSet()
        val bTokens = extractKeywords(otherText).toSet()
        if (aTokens.isEmpty() || bTokens.isEmpty()) return null
        val expA = expandSynonyms(aTokens)
        val expB = expandSynonyms(bTokens)
        val direct = aTokens.intersect(bTokens)
        val sharedSyn = expA.intersect(expB)
        var score = direct.size * 26
        if (score == 0 && sharedSyn.isNotEmpty()) {
            score = sharedSyn.size.coerceAtMost(4) * 15
        } else if (sharedSyn.isNotEmpty()) {
            score += sharedSyn.size.coerceAtMost(3) * 6
        }
        return if (score >= 15) {
            ProfileMatchResult(
                score = score.coerceAtMost(100),
                matchedTerms = (direct + sharedSyn).take(5).toList(),
            )
        } else {
            null
        }
    }

    sealed class VoiceNetworkingIntent {
        data class AuthorizeContactShare(val requestId: String) : VoiceNetworkingIntent()
        data class DeclineContactShare(val requestId: String) : VoiceNetworkingIntent()
        data class ProvideDeclineReason(val requestId: String, val reason: String) : VoiceNetworkingIntent()
        data class AcceptCandidate(val requestId: String, val candidatePeerId: String) : VoiceNetworkingIntent()
        data class DeclineCandidate(val requestId: String, val candidatePeerId: String, val reason: String = "") : VoiceNetworkingIntent()
        data class SearchService(val query: String) : VoiceNetworkingIntent()
    }

    fun classifyVoiceResponse(
        userText: String,
        activeAuth: IncomingContactAuthRequest?,
        activeOfferRequest: NetworkingRequest?,
    ): VoiceNetworkingIntent? {
        val raw = userText.trim()
        if (raw.isEmpty()) return null
        val norm = normalize(raw)

        // 1. If we are waiting for a decline reason after user refused to share contact
        if (activeAuth?.status == ContactAuthStatus.AWAITING_DECLINE_REASON) {
            val skip = norm in setOf("no", "ninguno", "sin motivo", "nada", "omitir", "prefiero no decirlo", "no importa")
            val reason = if (skip) "Sin motivo especificado" else raw.take(160)
            return VoiceNetworkingIntent.ProvideDeclineReason(activeAuth.requestId, reason)
        }

        // 2. If there is a pending incoming contact-share authorization (PRIORITY!)
        if (activeAuth?.status == ContactAuthStatus.PENDING_USER_AUTH) {
            val isYes = norm in setOf(
                "si", "si autorizo", "autorizo", "dale", "claro", "ok", "okay", "compartelo",
                "si compartelo", "pasale mi contacto", "si pasale mi contacto", "si adelante", "adelante",
            ) || (norm.startsWith("si ") && ("autorizo" in norm || "comparte" in norm || "contacto" in norm || "dale" in norm))
            if (isYes) return VoiceNetworkingIntent.AuthorizeContactShare(activeAuth.requestId)

            val isNo = norm in setOf(
                "no", "no autorizo", "no compartas", "denegar", "rechazar", "ahora no", "no gracias",
            ) || (norm.startsWith("no ") && ("autorizo" in norm || "compart" in norm || "contacto" in norm || "quiero" in norm))
            if (isNo) return VoiceNetworkingIntent.DeclineContactShare(activeAuth.requestId)
        }

        // 3. If a candidate was just offered to our user
        val offeredCandidate = activeOfferRequest?.candidates?.firstOrNull { it.status == CandidateStatus.OFFERED }
        if (activeOfferRequest != null && offeredCandidate != null) {
            val isYes = norm in setOf(
                "si", "si pidelo", "pidele el contacto", "si contactalo", "contactalo", "dale",
                "si por favor", "me interesa", "solicitar contacto",
            ) || ("pidele" in norm && "contacto" in norm) || ("solicita" in norm && "contacto" in norm)
            if (isYes) return VoiceNetworkingIntent.AcceptCandidate(activeOfferRequest.id, offeredCandidate.peerId)

            val isNo = norm in setOf(
                "no", "no gracias", "descartar", "otro", "no me interesa", "ahora no",
            ) || (norm.startsWith("no ") && ("contacto" in norm || "ese" in norm || "esa" in norm))
            if (isNo) {
                val inlineReason = if (norm.contains("porque ")) raw.substringAfter("porque ").trim().take(140) else ""
                return VoiceNetworkingIntent.DeclineCandidate(activeOfferRequest.id, offeredCandidate.peerId, inlineReason)
            }
        }

        // 4. Explicit request to search the circle for a service
        val explicitCircleCue = ("circulo" in norm || "enjambre" in norm || "networking" in norm ||
            "servicio" in norm || "reparacion" in norm || "electricista" in norm ||
            "gasfiter" in norm || "plomero" in norm || "caneria" in norm) &&
            ("busca" in norm || "necesito" in norm || "consigue" in norm || "encuentra" in norm || "requiero" in norm)
        if (explicitCircleCue) {
            val detected = detectNeedFromText(raw, fromVision = false)
            if (!detected.isNullOrBlank()) {
                return VoiceNetworkingIntent.SearchService(detected)
            }
        }

        return null
    }
}
