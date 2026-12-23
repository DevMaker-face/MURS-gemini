package com.example.domain

import java.text.Normalizer

/**
 * Pure contextual ranking and passive habit extraction for MUR's adaptive user learning system.
 */
object UserLearningEngine {

    private fun normalize(raw: String): String =
        Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("[\\u0300-\\u036f]"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun rankTraitsForContext(
        traits: List<LearnedUserTrait>,
        contextText: String,
        activeSendersOrApps: List<String> = emptyList(),
        limit: Int = 10,
    ): List<LearnedUserTrait> {
        if (traits.isEmpty()) return emptyList()

        val queryTokens = normalize(contextText)
            .split(' ')
            .filter { it.length >= 3 }
            .toSet()

        val senderTokens = activeSendersOrApps
            .flatMap { normalize(it).split(' ') }
            .filter { it.length >= 3 }
            .toSet()

        val allTokens = queryTokens + senderTokens

        return traits
            .sortedByDescending { trait ->
                val subjNorm = normalize(trait.subject)
                val detailNorm = normalize(trait.detail)
                var score = trait.confidence * 2.0f + (trait.uses.coerceAtMost(8) * 0.25f)

                if (trait.category == LearningCategory.PREFERENCE || trait.category == LearningCategory.CONTEXT_RULE) {
                    score += 0.65f
                }

                for (tok in allTokens) {
                    if (tok in subjNorm) score += 4.0f
                    if (tok in detailNorm) score += 1.8f
                }
                if (activeSendersOrApps.any { sender ->
                        val sNorm = normalize(sender)
                        sNorm.isNotBlank() && (sNorm in subjNorm || subjNorm in sNorm)
                    }
                ) {
                    score += 6.0f
                }
                score
            }
            .take(limit.coerceIn(1, 20))
    }

    fun formatContextualDigest(
        traits: List<LearnedUserTrait>,
        contextText: String,
        activeSendersOrApps: List<String> = emptyList(),
        limit: Int = 10,
    ): String {
        val ranked = rankTraitsForContext(traits, contextText, activeSendersOrApps, limit)
        if (ranked.isEmpty()) return ""
        return ranked.joinToString("\n") { t ->
            val pct = (t.confidence * 100).toInt().coerceIn(10, 100)
            "- [${t.category.labelEs}] ${t.subject}: ${t.detail} (confianza ${pct}%, usos ${t.uses})"
        }
    }

    /**
     * Detects clear explicit preference or persona/style adjustments in user utterances
     * so MUR learns immediately even without waiting for a tool call.
     */
    fun detectQuickUserPreference(userText: String): Triple<LearningCategory, String, String>? {
        val clean = userText.trim()
        if (clean.length < 6) return null
        val norm = normalize(clean)

        val nameMatch = Regex("(?:llamame|dime|mi nombre es|soy)\\s+([a-z]{2,20})").find(norm)
        if (nameMatch != null && "no soy" !in norm && "quien soy" !in norm) {
            val userName = nameMatch.groupValues[1].replaceFirstChar { it.uppercase() }
            if (userName.lowercase() !in setOf("mur", "como", "aqui", "feliz", "triste")) {
                return Triple(
                    LearningCategory.PREFERENCE,
                    "Nombre del usuario",
                    "Prefiere que lo llames $userName.",
                )
            }
        }

        if (Regex("(responde|habla|se)\\s+(mas\\s+)?(breve|corto|conciso|directo|al grano)").containsMatchIn(norm)) {
            return Triple(
                LearningCategory.PREFERENCE,
                "Estilo de respuesta",
                "Prefiere respuestas cortas, directas y sin rodeos.",
            )
        }
        if (Regex("(responde|explica|habla)\\s+(con\\s+)?(mas\\s+)?(detalle|detallado|profundo|largo)").containsMatchIn(norm)) {
            return Triple(
                LearningCategory.PREFERENCE,
                "Estilo de respuesta",
                "Prefiere explicaciones detalladas y completas.",
            )
        }
        return null
    }

    sealed class NotificationDecisionIntent {
        data class AcceptRead(val always: Boolean = false) : NotificationDecisionIntent()
        data class DeclineRead(val targetOverride: String? = null) : NotificationDecisionIntent()
        data class IgnoreTarget(val target: String) : NotificationDecisionIntent()
        data class UnignoreTarget(val target: String) : NotificationDecisionIntent()
    }

    fun matchesRuleTarget(
        ruleTarget: String,
        sender: String,
        conversationTitle: String,
        appName: String,
        packageName: String,
    ): Boolean {
        val tNorm = normalize(ruleTarget)
        if (tNorm.isBlank()) return false
        val candidates = listOf(sender, conversationTitle, appName, packageName)
            .map { normalize(it) }
            .filter { it.isNotBlank() }
        return candidates.any { c -> c == tNorm || (tNorm.length >= 3 && tNorm in c) || (c.length >= 3 && c in tNorm) }
    }

    fun classifyNotificationDecision(
        userText: String,
        activeOfferSender: String? = null,
    ): NotificationDecisionIntent? {
        val raw = userText.trim()
        if (raw.isEmpty()) return null
        val norm = normalize(raw)

        // 1. Explicit unignore / re-enable alerts for X
        val unignoreRegex = Regex(
            "(?:vuelve a avisar(?:me)?|si avisame|activa(?:r)? avisos|desbloquea(?:r)?(?: avisos)?|deja de ignorar)\\s+(?:sobre\\s+)?(?:los\\s+)?(?:mensajes\\s+|notificaciones\\s+|avisos\\s+)?(?:de\\s+)?(.+)",
        )
        unignoreRegex.find(norm)?.let { m ->
            val target = cleanExtractedTarget(m.groupValues[1], activeOfferSender)
            if (target.isNotBlank()) return NotificationDecisionIntent.UnignoreTarget(target)
        }

        // 2. Explicit ignore / do not notify about X
        val ignoreSpecificRegex = Regex(
            "(?:no me avises|no me notifiques|deja de avisar(?:me)?|no quiero avisos|no quiero notificaciones|no quiero mensajes|ignora|silencia|no me muestres)\\s+(?:(?:mas|sobre|acerca de|nada de|los|las|mensajes|notificaciones|avisos|whatsapp|de)\\s+)*(.+)?",
        )
        ignoreSpecificRegex.find(norm)?.let { m ->
            val captured = m.groupValues.getOrNull(1).orEmpty()
            val target = cleanExtractedTarget(captured, activeOfferSender)
            if (target.isNotBlank()) {
                return NotificationDecisionIntent.IgnoreTarget(target)
            }
        }

        if (activeOfferSender.isNullOrBlank()) return null

        val hasReplyCommand = listOf(
            "responde", "contesta", "dile", "mandale", "enviale", "escribele", "ponle", "avisale",
        ).any { it in norm }

        // 3. Declining the pending offer ("no", "no la leas", "no lo abras", "ahora no")
        val isShortDecline = !hasReplyCommand && (norm in setOf(
            "no", "no gracias", "nop", "nope", "nel", "ahora no", "despues",
            "dejalo", "dejala", "no lo leas", "no la leas", "no lo abras",
            "no la abras", "no hace falta", "no quiero", "paso",
            "no lo leas ni lo abras", "no la leas ni la abras",
        ) || Regex("^no[,\\s]+(?:no\\s+)?(?:lo|la)?\\s*(?:leas|abras)").containsMatchIn(norm) ||
            ("no lo leas" in norm && norm.length <= 48) ||
            ("no la leas" in norm && norm.length <= 48) ||
            ("no lo abras" in norm && norm.length <= 48) ||
            ("no la abras" in norm && norm.length <= 48) ||
            ("no quiero que" in norm && ("leas" in norm || "abras" in norm) && norm.length <= 54))

        if (isShortDecline) {
            return NotificationDecisionIntent.DeclineRead()
        }

        // 4. Accepting the pending offer ("sí", "léelo", "dime qué dice", "sí siempre")
        val alwaysCue = "siempre" in norm || "todos sus mensajes" in norm || "cada vez" in norm
        val isShortAccept = !hasReplyCommand && (norm in setOf(
            "si", "claro", "dale", "vale", "ok", "okay", "bueno", "por favor",
            "leelo", "leela", "leemelo", "leemela", "dime", "dime que dice",
            "si por favor", "si leelo", "si leela", "siempre", "si siempre", "leelo siempre",
        ) || Regex("^(?:si|dale|claro|ok)\\b.*\\b(?:leelo|leela|leemelo|leemela|dime|siempre)\\b").containsMatchIn(norm))

        if (isShortAccept) {
            return NotificationDecisionIntent.AcceptRead(always = alwaysCue)
        }

        return null
    }

    private fun cleanExtractedTarget(captured: String, activeOfferSender: String?): String {
        val cleaned = captured
            .replace(Regex("^(?:de|sobre|a|el|la|los|las|ese|esa|eso|esos|esas|esta|este|estos|estas)\\s+"), "")
            .replace(Regex("\\s+(?:por favor|porfa|nunca|mas|ya)$"), "")
            .trim()
        if (cleaned in setOf(
                "", "eso", "esa", "ese", "esos", "esas", "este", "esta", "estos", "estas",
                "el", "ella", "ellos", "ellas", "contacto", "persona", "remitente", "chat", "grupo",
                "esa persona", "esta persona", "ese contacto", "este contacto", "ese chat", "este chat",
            )
        ) {
            return activeOfferSender.orEmpty().trim()
        }
        return cleaned
    }
}
