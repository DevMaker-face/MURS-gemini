package com.example.capabilities.networking

import com.example.capabilities.sensors.StudioEnvironmentSnapshot
import java.util.Locale
import java.util.UUID

data class WebFindingSource(
    val title: String,
    val uri: String,
    val domain: String,
)

/**
 * Motor seguro y coherente de construcción progresiva del perfil laboral del usuario.
 *
 * Principios de diseño:
 * 1. Basado solo en evidencia real (conversaciones, USER.md, memoria, rasgos aprendidos y web pública).
 * 2. Jamás incluye teléfono, WhatsApp, correo, direcciones ni identificadores privados en búsquedas
 *    ni en sugerencias para el perfil público.
 * 3. Guardia anti-homónimos: los hallazgos web exigen al menos 2 señales ancla coincidentes
 *    (p. ej. nombre público + profesión/ciudad/servicio conocido) y nunca se publican sin aprobación.
 * 4. Investigación web en reposo solo con opt-in explícito, cargando, sin uso/porte y con enfriamiento.
 */
object ProgressiveProfileBuilder {

    private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val PHONE_REGEX = Regex("(?:\\+?\\d[\\d\\s\\-()]{6,}\\d)")
    private val URL_REGEX = Regex("https?://\\S+")
    private val RUT_OR_ID_REGEX = Regex("\\b\\d{1,2}\\.?\\d{3}\\.?\\d{3}-[\\dkK]\\b")
    private val ADDRESS_REGEX = Regex("\\b(?:calle|av\\.?|avenida|pasaje|dept\\.?|depto\\.?|dpto\\.?)\\s+[\\p{L}0-9\\s#\\-]{3,40}\\d{1,5}\\b", RegexOption.IGNORE_CASE)

    /** Elimina datos privados de contacto o domicilio para proteger el perfil público y consultas web. */
    fun stripPrivatePii(raw: String): String = raw
        .replace(EMAIL_REGEX, "")
        .replace(URL_REGEX, "")
        .replace(RUT_OR_ID_REGEX, "")
        .replace(ADDRESS_REGEX, "")
        .replace(PHONE_REGEX, "")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Verifica si la cadena contiene datos privados que no deberían ir al perfil público. */
    fun containsPrivatePii(raw: String): Boolean =
        EMAIL_REGEX.containsMatchIn(raw) ||
            PHONE_REGEX.containsMatchIn(raw) ||
            RUT_OR_ID_REGEX.containsMatchIn(raw)

    /** Extrae pistas reales del usuario a partir de una frase natural (chat, memoria o USER.md). */
    fun extractFromText(
        rawText: String,
        source: ProfileEvidenceSource,
        existingProfile: UserPublicNetworkingProfile = UserPublicNetworkingProfile(),
        existingSuggestions: List<ProfileSuggestion> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
    ): List<ProfileSuggestion> {
        val clean = stripPrivatePii(rawText).take(400)
        if (clean.length < 5) return emptyList()
        val results = mutableListOf<ProfileSuggestion>()

        fun addIfNew(field: ProfileFieldKind, valueRaw: String, confidence: Int) {
            val value = stripPrivatePii(valueRaw)
                .trim(' ', '.', ',', ';', ':', '-', '«', '»', '"', '\'')
                .take(80)
            if (value.length < 3) return
            if (containsPrivatePii(value)) return
            if (isAlreadyKnown(field, value, existingProfile, existingSuggestions + results)) return
            results += ProfileSuggestion(
                id = "psug_${UUID.randomUUID().toString().take(8)}",
                field = field,
                value = value,
                source = source,
                evidenceSnippet = clean.take(140),
                confidence = confidence.coerceIn(30, 95),
                matchSignals = listOf(source.labelEs),
                createdAtMs = nowMs,
            )
        }

        // Nombre público (solo si el usuario se presenta explícitamente)
        Regex("(?:[Mm]e llamo|[Mm]i nombre es)\\s+([A-ZÁÉÍÓÚÑ][a-záéíóúñ]+(?:\\s+[A-ZÁÉÍÓÚÑ][a-záéíóúñ]+){0,2})")
            .find(clean)?.let { m ->
                addIfNew(ProfileFieldKind.NAME, m.groupValues[1], confidence = 90)
            }

        // Profesión / rol
        val roleRegexes = listOf(
            Regex("(?:soy|trabajo como|me dedico a ser|mi profesi[oó]n es)\\s+(?:un\\s+|una\\s+)?([^.,;\\n]{4,55})", RegexOption.IGNORE_CASE),
            Regex("(?:trabajo en el [aá]rea de|mi especialidad es)\\s+([^.,;\\n]{4,55})", RegexOption.IGNORE_CASE),
        )
        for (rx in roleRegexes) {
            rx.find(clean)?.let { m ->
                val candidate = m.groupValues[1]
                    .replace(Regex("\\s+(?:(?i:y\\s+(?:vivo|trabajo|estoy|atiendo))|en\\s+[A-ZÁÉÍÓÚÑ][a-záéíóúñ]+).*$"), "")
                    .trim()
                val lower = candidate.lowercase(Locale.ROOT)
                val skip = lower.startsWith("de ") && lower.length < 10 ||
                    lower in setOf("muy", "aqui", "aquí", "bien", "mal", "disponible", "ocupado", "nuevo", "nueva")
                if (!skip && !lower.startsWith("disponible") && !lower.startsWith("en ")) {
                    addIfNew(ProfileFieldKind.HEADLINE, candidate.replaceFirstChar { it.uppercase() }, confidence = 86)
                }
            }
        }

        // Servicios ofrecidos
        Regex("(?:ofrezco|hago|realizo|presto)\\s+(?:servicios?\\s+de\\s+)?([^.,;\\n]{4,60})", RegexOption.IGNORE_CASE)
            .findAll(clean).forEach { m ->
                val cand = m.groupValues[1].trim()
                val lower = cand.lowercase(Locale.ROOT)
                if (lower.length >= 4 && !lower.startsWith("eso") && !lower.startsWith("algo") && !lower.startsWith("todo")) {
                    addIfNew(ProfileFieldKind.SERVICE, cand.replaceFirstChar { it.uppercase() }, confidence = 82)
                }
            }

        // Habilidades y experiencia
        Regex("(?:tengo experiencia en|se me da bien|domino|sé de|se de|experto en|experta en)\\s+([^.,;\\n]{3,55})", RegexOption.IGNORE_CASE)
            .findAll(clean).forEach { m ->
                val cand = m.groupValues[1].trim()
                if (cand.length >= 3) {
                    addIfNew(ProfileFieldKind.SKILL, cand.replaceFirstChar { it.uppercase() }, confidence = 78)
                }
            }

        // Conocimientos / formación
        Regex("(?:estudi[eé]|soy titulado en|tengo conocimientos en|me especializo en|certificado en|certificada en)\\s+([^.,;\\n]{3,55})", RegexOption.IGNORE_CASE)
            .findAll(clean).forEach { m ->
                val cand = m.groupValues[1].trim()
                if (cand.length >= 3) {
                    addIfNew(ProfileFieldKind.KNOWLEDGE, cand.replaceFirstChar { it.uppercase() }, confidence = 80)
                }
            }

        // Zona / ciudad
        Regex("(?:[Vv]ivo en|[Tt]rabajo en|[Ee]stoy en|[Aa]tiendo en|[Mm]e ubico en)\\s+([A-ZÁÉÍÓÚÑa-záéíóúñ][A-ZÁÉÍÓÚÑa-záéíóúñ\\s]{2,35})(?=[.,;]|\\s+(?:y|pero|para|con)|$)")
            .find(clean)?.let { m ->
                val city = m.groupValues[1].trim()
                val lower = city.lowercase(Locale.ROOT)
                val looksLikePlace = lower !in setOf("casa", "mi casa", "el trabajo", "la oficina", "esto", "un proyecto", "ello")
                if (looksLikePlace) {
                    addIfNew(ProfileFieldKind.ZONE, city.replaceFirstChar { it.uppercase() }, confidence = 76)
                }
            }

        // Disponibilidad
        Regex("(?:estoy disponible|atiendo)\\s+([^.,;\\n]{4,50})", RegexOption.IGNORE_CASE)
            .find(clean)?.let { m ->
                val avail = m.groupValues[1].trim()
                if (!avail.lowercase(Locale.ROOT).startsWith("en ")) {
                    addIfNew(ProfileFieldKind.AVAILABILITY, avail.replaceFirstChar { it.uppercase() }, confidence = 75)
                }
            }

        return results
    }

    /** Construye sugerencias a partir de texto acumulado real (`USER.md`, `MEMORY.md`, rasgos aprendidos). */
    fun extractFromMemoryAndTraits(
        userDocText: String,
        traitDetails: List<String>,
        existingProfile: UserPublicNetworkingProfile,
        existingSuggestions: List<ProfileSuggestion>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ProfileSuggestion> {
        val acc = mutableListOf<ProfileSuggestion>()
        userDocText.lines()
            .map { it.trim().removePrefix("-").removePrefix("*").trim() }
            .filter { it.length >= 6 }
            .take(40)
            .forEach { line ->
                acc += extractFromText(
                    rawText = line,
                    source = ProfileEvidenceSource.MEMORY_DOC,
                    existingProfile = existingProfile,
                    existingSuggestions = existingSuggestions + acc,
                    nowMs = nowMs,
                )
            }
        traitDetails.take(40).forEach { detail ->
            acc += extractFromText(
                rawText = detail,
                source = ProfileEvidenceSource.LEARNED_TRAIT,
                existingProfile = existingProfile,
                existingSuggestions = existingSuggestions + acc,
                nowMs = nowMs,
            )
        }
        return acc.take(15)
    }

    /**
     * Construye una consulta web SEGURA usando solo anclas públicas laborales.
     * Devuelve null si no hay suficientes anclas reales (evita búsquedas ambiguas / homónimos).
     */
    fun buildSafeResearchQuery(
        profile: UserPublicNetworkingProfile,
        knownNameFallback: String = "",
        knownRoleFallback: String = "",
        knownZoneFallback: String = "",
    ): String? {
        val name = stripPrivatePii(profile.publicDisplayName.ifBlank { knownNameFallback }).trim()
        if (name.length < 3 || containsPrivatePii(name)) return null

        val role = stripPrivatePii(profile.headline.ifBlank { knownRoleFallback }).trim()
        val zone = stripPrivatePii(profile.zoneOrCity.ifBlank { knownZoneFallback }).trim()
        val service = profile.servicesOffered.firstOrNull()?.let { stripPrivatePii(it) }.orEmpty()

        val anchors = listOf(role, service, zone).filter { it.length >= 3 }
        // Require at least 1 strong work/city anchor alongside the public name
        if (anchors.isEmpty()) return null

        val query = buildString {
            append('"').append(name).append('"')
            anchors.take(2).forEach { append(' ').append(it) }
            append(" perfil profesional trayectoria servicios")
        }
        return stripPrivatePii(query).take(140)
    }

    /**
     * Determina si el teléfono está en condiciones seguras para investigar en segundo plano:
     * opt-in activo, cargando, sin uso ni porte detectado, enfriamiento cumplido y consulta segura disponible.
     */
    fun canRunIdleWebResearch(
        settings: ProfileResearchSettings,
        profile: UserPublicNetworkingProfile,
        snapshot: StudioEnvironmentSnapshot,
        isCharging: Boolean,
        appInForeground: Boolean,
        nowMs: Long,
        knownNameFallback: String = "",
        knownRoleFallback: String = "",
        knownZoneFallback: String = "",
    ): Pair<Boolean, String> {
        if (!settings.allowIdleWebResearch) return false to "Investigación en reposo desactivada"
        if (settings.requireChargingForWeb && !isCharging) return false to "Esperando que el teléfono esté cargando"
        if (settings.requireUnattendedForWeb && (appInForeground || snapshot.isDeviceInUseOrPocket(nowMs))) {
            return false to "Esperando a que el usuario no esté usando ni portando el móvil"
        }
        val cooldownMs = settings.cooldownHours.coerceAtLeast(1) * 3_600_000L
        if (settings.lastResearchAtMs > 0L && (nowMs - settings.lastResearchAtMs) < cooldownMs) {
            return false to "Enfriamiento activo (evita consultas repetitivas)"
        }
        val query = buildSafeResearchQuery(profile, knownNameFallback, knownRoleFallback, knownZoneFallback)
            ?: return false to "Falta nombre público + al menos un dato laboral/ciudad para evitar homónimos"
        return true to query
    }

    /**
     * Filtra hallazgos web reales con guardia anti-homónimos (>=2 señales coincidentes)
     * y los convierte en sugerencias pendientes de aprobación (NUNCA se publican solas).
     */
    fun parseWebFindings(
        answerText: String,
        sources: List<WebFindingSource>,
        profile: UserPublicNetworkingProfile,
        existingSuggestions: List<ProfileSuggestion>,
        blockedDomains: List<String>,
        knownNameFallback: String = "",
        knownRoleFallback: String = "",
        knownZoneFallback: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): List<ProfileSuggestion> {
        val blockedSet = blockedDomains.map { it.lowercase(Locale.ROOT).trim() }.filter { it.isNotEmpty() }.toSet()
        val usableSources = sources.filter { src ->
            val dom = src.domain.lowercase(Locale.ROOT).trim()
            dom.isBlank() || blockedSet.none { b -> dom == b || dom.endsWith(".$b") }
        }
        if (sources.isNotEmpty() && usableSources.isEmpty()) return emptyList()

        val normAnswer = UserNetworkingMatcher.normalize(answerText)
        val anchorName = profile.publicDisplayName.ifBlank { knownNameFallback }.trim()
        val anchorRole = profile.headline.ifBlank { knownRoleFallback }.trim()
        val anchorZone = profile.zoneOrCity.ifBlank { knownZoneFallback }.trim()
        val anchorTerms = (
            listOf(anchorRole, anchorZone) +
                profile.servicesOffered.take(3) +
                profile.skills.take(3)
            ).map { UserNetworkingMatcher.normalize(it) }.filter { it.length >= 3 }.distinct()

        val matchedSignals = mutableListOf<String>()
        val nameTokens = UserNetworkingMatcher.extractKeywords(anchorName)
        if (nameTokens.isNotEmpty() && nameTokens.all { it in normAnswer }) {
            matchedSignals += "Nombre: $anchorName"
        }
        anchorTerms.forEach { term ->
            val kw = term.split(' ').firstOrNull { it.length >= 4 } ?: return@forEach
            if (kw in normAnswer) {
                matchedSignals += "Ancla: $term"
            }
        }

        // Anti-homonym gate: require at least 2 independent signals matching the real user
        if (matchedSignals.size < 2) return emptyList()

        val primarySource = usableSources.firstOrNull()
        val safeSummary = stripPrivatePii(answerText).take(320)
        if (safeSummary.length < 15) return emptyList()

        val suggestions = mutableListOf<ProfileSuggestion>()
        // Extract structured lines if Gemini returned bullet items; otherwise offer a clean summary bio
        val bullets = safeSummary.lines()
            .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
            .filter { it.length in 10..120 }

        val extractedFromBullets = bullets.flatMap { line ->
            extractFromText(
                rawText = line,
                source = ProfileEvidenceSource.WEB_RESEARCH,
                existingProfile = profile,
                existingSuggestions = existingSuggestions + suggestions,
                nowMs = nowMs,
            )
        }.map { sug ->
            sug.copy(
                sourceUrl = primarySource?.uri.orEmpty(),
                sourceDomain = primarySource?.domain.orEmpty(),
                matchSignals = matchedSignals.take(4),
                confidence = (58 + matchedSignals.size * 8).coerceAtMost(88),
            )
        }
        suggestions += extractedFromBullets.take(5)

        if (suggestions.isEmpty() && !isAlreadyKnown(ProfileFieldKind.BIO, safeSummary, profile, existingSuggestions)) {
            suggestions += ProfileSuggestion(
                id = "psug_${UUID.randomUUID().toString().take(8)}",
                field = ProfileFieldKind.BIO,
                value = safeSummary.take(220),
                source = ProfileEvidenceSource.WEB_RESEARCH,
                evidenceSnippet = primarySource?.title?.ifBlank { primarySource.domain } ?: "Resultado verificado en web",
                sourceUrl = primarySource?.uri.orEmpty(),
                sourceDomain = primarySource?.domain.orEmpty(),
                confidence = (55 + matchedSignals.size * 8).coerceAtMost(85),
                matchSignals = matchedSignals.take(4),
                createdAtMs = nowMs,
            )
        }
        return suggestions.take(6)
    }

    /** Aplica una sugerencia aprobada al perfil público laboral (siempre sanitizada). */
    fun mergeSuggestionIntoProfile(
        profile: UserPublicNetworkingProfile,
        suggestion: ProfileSuggestion,
        nowMs: Long = System.currentTimeMillis(),
    ): UserPublicNetworkingProfile {
        val cleanValue = stripPrivatePii(suggestion.value).trim()
        if (cleanValue.isBlank() || containsPrivatePii(cleanValue)) return profile
        return when (suggestion.field) {
            ProfileFieldKind.NAME -> profile.copy(publicDisplayName = cleanValue.take(60), updatedAtMs = nowMs)
            ProfileFieldKind.HEADLINE -> profile.copy(headline = cleanValue.take(90), updatedAtMs = nowMs)
            ProfileFieldKind.SERVICE -> profile.copy(
                servicesOffered = (profile.servicesOffered + cleanValue).distinctBy { UserNetworkingMatcher.normalize(it) }.take(12),
                updatedAtMs = nowMs,
            )
            ProfileFieldKind.SKILL -> profile.copy(
                skills = (profile.skills + cleanValue).distinctBy { UserNetworkingMatcher.normalize(it) }.take(16),
                updatedAtMs = nowMs,
            )
            ProfileFieldKind.KNOWLEDGE -> profile.copy(
                knowledgeAreas = (profile.knowledgeAreas + cleanValue).distinctBy { UserNetworkingMatcher.normalize(it) }.take(12),
                updatedAtMs = nowMs,
            )
            ProfileFieldKind.ZONE -> profile.copy(zoneOrCity = cleanValue.take(60), updatedAtMs = nowMs)
            ProfileFieldKind.AVAILABILITY -> profile.copy(availability = cleanValue.take(60), updatedAtMs = nowMs)
            ProfileFieldKind.BIO -> profile.copy(bio = cleanValue.take(320), updatedAtMs = nowMs)
        }
    }

    private fun isAlreadyKnown(
        field: ProfileFieldKind,
        value: String,
        profile: UserPublicNetworkingProfile,
        suggestions: List<ProfileSuggestion>,
    ): Boolean {
        val norm = UserNetworkingMatcher.normalize(value)
        if (norm.isBlank()) return true
        if (suggestions.any { it.field == field && UserNetworkingMatcher.normalize(it.value) == norm }) return true
        return when (field) {
            ProfileFieldKind.NAME -> UserNetworkingMatcher.normalize(profile.publicDisplayName) == norm
            ProfileFieldKind.HEADLINE -> UserNetworkingMatcher.normalize(profile.headline) == norm
            ProfileFieldKind.SERVICE -> profile.servicesOffered.any { UserNetworkingMatcher.normalize(it) == norm }
            ProfileFieldKind.SKILL -> profile.skills.any { UserNetworkingMatcher.normalize(it) == norm }
            ProfileFieldKind.KNOWLEDGE -> profile.knowledgeAreas.any { UserNetworkingMatcher.normalize(it) == norm }
            ProfileFieldKind.ZONE -> UserNetworkingMatcher.normalize(profile.zoneOrCity) == norm
            ProfileFieldKind.AVAILABILITY -> UserNetworkingMatcher.normalize(profile.availability) == norm
            ProfileFieldKind.BIO -> UserNetworkingMatcher.normalize(profile.bio) == norm
        }
    }
}
