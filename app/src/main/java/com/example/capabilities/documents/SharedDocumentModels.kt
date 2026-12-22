package com.example.capabilities.documents

import kotlinx.serialization.Serializable
import java.text.Normalizer

/**
 * Política de acceso memorizada por origen/remitente para correos y documentos compartidos.
 */
enum class DocumentAccessPolicy(val id: String, val labelEs: String) {
    ASK_FIRST("ask_first", "Preguntar primero"),
    ALLOW_ALWAYS("allow_always", "Leer siempre"),
    DENY_ALWAYS("deny_always", "No leer nunca");

    companion object {
        fun fromId(raw: String?): DocumentAccessPolicy = when (raw?.trim()?.lowercase()) {
            "allow_always", "allow", "siempre", "permitir" -> ALLOW_ALWAYS
            "deny_always", "deny", "never", "nunca", "bloquear", "no_leer" -> DENY_ALWAYS
            else -> ASK_FIRST
        }
    }
}

/**
 * Regla persistente por remitente, correo, dominio o app de origen.
 * Ejemplo: "Ana" -> ALLOW_ALWAYS, "Carlos" -> DENY_ALWAYS.
 */
@Serializable
data class DocumentAccessRule(
    val id: String,
    val target: String,
    val policy: DocumentAccessPolicy = DocumentAccessPolicy.ASK_FIRST,
    val scope: String = "documentos y correos",
    val acceptedCount: Int = 0,
    val declinedCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Metadatos seguros de un documento pendiente de aprobación.
 * Nunca contiene bytes ni texto del archivo: MUR no abre el stream hasta que el usuario acepta.
 */
data class PendingSharedDocument(
    val id: String,
    val uriString: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long = -1L,
    val sourceApp: String = "Desconocido",
    val sourcePackage: String = "",
    val senderHint: String = "",
    val subjectHint: String = "",
    val receivedAtMs: Long = System.currentTimeMillis(),
    val fromNotificationId: String? = null,
) {
    /** Etiqueta legible del origen efectivo (remitente si se detectó, o app de origen). */
    val effectiveRuleTarget: String
        get() = senderHint.trim().ifBlank { sourceApp.trim() }.ifBlank { "Origen desconocido" }

    val formattedSize: String
        get() = when {
            sizeBytes <= 0L -> "Tamaño desconocido"
            sizeBytes < 1024L -> "$sizeBytes B"
            sizeBytes < 1024L * 1024L -> "${sizeBytes / 1024L} KB"
            else -> String.format("%.1f MB", sizeBytes / (1024.0 * 1024.0))
        }

    val typeBadge: String
        get() {
            val lowerName = displayName.lowercase()
            val lowerMime = mimeType.lowercase()
            return when {
                lowerMime == "application/pdf" || lowerName.endsWith(".pdf") -> "PDF"
                lowerName.endsWith(".docx") || "wordprocessingml" in lowerMime -> "DOCX"
                lowerName.endsWith(".doc") || lowerMime == "application/msword" -> "DOC"
                lowerName.endsWith(".xlsx") || "spreadsheetml" in lowerMime -> "XLSX"
                lowerName.endsWith(".xls") || lowerMime == "application/vnd.ms-excel" -> "XLS"
                lowerName.endsWith(".pptx") || "presentationml" in lowerMime -> "PPTX"
                lowerName.endsWith(".csv") || lowerMime == "text/csv" -> "CSV"
                lowerName.endsWith(".md") || lowerMime == "text/markdown" -> "MD"
                lowerName.endsWith(".json") || lowerMime == "application/json" -> "JSON"
                lowerName.endsWith(".html") || lowerName.endsWith(".htm") || lowerMime == "text/html" -> "HTML"
                lowerMime.startsWith("image/") -> "IMAGEN"
                lowerMime.startsWith("text/") || lowerName.endsWith(".txt") -> "TEXTO"
                else -> "ARCHIVO"
            }
        }
}

/**
 * Resultado persistente (solo resumen/puntos, nunca el archivo original salvo que el usuario lo guarde)
 * después de que el usuario autorizó la lectura de un documento.
 */
@Serializable
data class AnalyzedDocumentRecord(
    val id: String,
    val displayName: String,
    val typeBadge: String,
    val sourceApp: String,
    val senderHint: String = "",
    val summary: String,
    val keyPoints: List<String> = emptyList(),
    val datesAndNumbers: List<String> = emptyList(),
    val suggestedNextStep: String = "",
    val analyzedAtMs: Long = System.currentTimeMillis(),
) {
    fun toMarkdownPresentation(): String = buildString {
        appendLine("# $displayName")
        val origin = senderHint.ifBlank { sourceApp }
        appendLine("*Origen: $origin · Tipo: $typeBadge*")
        appendLine()
        appendLine("## Resumen")
        appendLine(summary)
        if (keyPoints.isNotEmpty()) {
            appendLine()
            appendLine("## Puntos importantes")
            keyPoints.forEach { appendLine("- $it") }
        }
        if (datesAndNumbers.isNotEmpty()) {
            appendLine()
            appendLine("## Fechas, montos y datos clave")
            datesAndNumbers.forEach { appendLine("- $it") }
        }
        if (suggestedNextStep.isNotBlank()) {
            appendLine()
            appendLine("## Siguiente paso sugerido")
            appendLine(suggestedNextStep)
        }
    }.trim()

    fun toBriefSpeech(): String = buildString {
        append("Revisé $displayName. ")
        append(summary.trim())
        if (keyPoints.isNotEmpty()) {
            append(" Puntos clave: ")
            append(keyPoints.take(3).joinToString(". "))
            append(".")
        }
    }.take(520)
}

/**
 * Decisión evaluada para un documento entrante antes de abrir cualquier byte del archivo.
 */
data class DocumentPolicyEvaluation(
    val policy: DocumentAccessPolicy,
    val matchedRule: DocumentAccessRule? = null,
    val reasonEs: String,
)

/**
 * Motor puro y determinista de coincidencia de reglas de documentos y correos.
 * Prioridad estricta: DENY_ALWAYS > ALLOW_ALWAYS > ASK_FIRST.
 * Así, si "Gmail" tiene ALLOW_ALWAYS pero "Carlos" tiene DENY_ALWAYS,
 * cualquier adjunto/correo de Carlos en Gmail se bloquea sin leerse.
 */
object DocumentAccessEngine {

    private fun normalize(raw: String): String =
        Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("[\\u0300-\\u036f]"), "")
            .replace(Regex("[^a-z0-9@.\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun matchesTarget(
        ruleTarget: String,
        senderHint: String,
        subjectHint: String = "",
        sourceApp: String = "",
        sourcePackage: String = "",
    ): Boolean {
        val tNorm = normalize(ruleTarget)
        if (tNorm.isBlank()) return false

        val senderCandidates = listOf(senderHint, sourceApp, sourcePackage)
            .map { normalize(it) }
            .filter { it.isNotBlank() }

        if (senderCandidates.any { c ->
                c == tNorm ||
                    (tNorm.length >= 2 && Regex("(^|\\s|[.@])${Regex.escape(tNorm)}(\\s|$|[.@])").containsMatchIn(c)) ||
                    (c.length >= 3 && c in tNorm)
            }
        ) {
            return true
        }

        // Fallback on subject only for specific multi-char targets (e.g. "banco", "juan@empresa.com")
        val subjNorm = normalize(subjectHint)
        if (subjNorm.isNotBlank() && tNorm.length >= 3) {
            if (Regex("(^|\\s|[.@])${Regex.escape(tNorm)}(\\s|$|[.@])").containsMatchIn(subjNorm)) {
                return true
            }
        }
        return false
    }

    fun evaluate(
        doc: PendingSharedDocument,
        rules: List<DocumentAccessRule>,
        ignoredNotificationTargets: List<String> = emptyList(),
    ): DocumentPolicyEvaluation {
        // 1. Check explicit DENY_ALWAYS document rules first (always wins).
        val matchingRules = rules.filter { rule ->
            matchesTarget(
                ruleTarget = rule.target,
                senderHint = doc.senderHint,
                subjectHint = doc.subjectHint,
                sourceApp = doc.sourceApp,
                sourcePackage = doc.sourcePackage,
            )
        }
        matchingRules.firstOrNull { it.policy == DocumentAccessPolicy.DENY_ALWAYS }?.let { denied ->
            return DocumentPolicyEvaluation(
                policy = DocumentAccessPolicy.DENY_ALWAYS,
                matchedRule = denied,
                reasonEs = "Bloqueado por tu regla memorizada para \"${denied.target}\". No se abrió el archivo.",
            )
        }

        // 2. Also respect notification IGNORE rules (e.g. user said "no me avises de B").
        val ignoredNotif = ignoredNotificationTargets.firstOrNull { target ->
            matchesTarget(
                ruleTarget = target,
                senderHint = doc.senderHint,
                subjectHint = doc.subjectHint,
                sourceApp = doc.sourceApp,
                sourcePackage = doc.sourcePackage,
            )
        }
        if (ignoredNotif != null) {
            return DocumentPolicyEvaluation(
                policy = DocumentAccessPolicy.DENY_ALWAYS,
                matchedRule = null,
                reasonEs = "Bloqueado porque tienes ignorado a \"$ignoredNotif\". No se abrió el archivo.",
            )
        }

        // 3. Specific ALLOW_ALWAYS (prefer longest/most specific match, e.g. sender over app).
        val allowMatch = matchingRules
            .filter { it.policy == DocumentAccessPolicy.ALLOW_ALWAYS }
            .maxByOrNull { it.target.length }
        if (allowMatch != null) {
            return DocumentPolicyEvaluation(
                policy = DocumentAccessPolicy.ALLOW_ALWAYS,
                matchedRule = allowMatch,
                reasonEs = "Permitido por tu regla memorizada para \"${allowMatch.target}\".",
            )
        }

        return DocumentPolicyEvaluation(
            policy = DocumentAccessPolicy.ASK_FIRST,
            matchedRule = matchingRules.maxByOrNull { it.target.length },
            reasonEs = "Requiere tu confirmación antes de abrir o leer el archivo.",
        )
    }

    sealed class DocumentCommandIntent {
        data class SetPolicy(
            val target: String,
            val policy: DocumentAccessPolicy,
        ) : DocumentCommandIntent()

        data class RemoveRule(val target: String) : DocumentCommandIntent()

        data class ApprovePending(val always: Boolean) : DocumentCommandIntent()

        data class DenyPending(val always: Boolean) : DocumentCommandIntent()
    }

    /**
     * Detecta instrucciones directas en español sobre permisos de correos/adjuntos/documentos:
     * - "puedes leer correos y adjuntos de Ana pero no de Carlos"
     * - "no leas documentos de B"
     * - "lee siempre los archivos de A"
     * - "vuelve a preguntar para documentos de B"
     */
    fun classifyCommand(
        userText: String,
        activePendingTarget: String? = null,
    ): List<DocumentCommandIntent> {
        val raw = userText.trim()
        if (raw.isEmpty()) return emptyList()
        val norm = normalize(raw)
        val out = mutableListOf<DocumentCommandIntent>()

        // Dual rule in a single sentence: "...de A pero no de B"
        val dualRegex = Regex(
            "(?:puedes|puede|permito|permite|autorizo|autoriza|lee|leer)\\s+(?:siempre\\s+)?(?:los\\s+)?(?:correos|emails|mails|mensajes|adjuntos|documentos|archivos)(?:\\s+(?:y|o)\\s+(?:correos|emails|mails|mensajes|adjuntos|documentos|archivos))*\\s+de\\s+(.+?)\\s+(?:pero|y)\\s+no\\s+(?:los\\s+)?(?:de\\s+)?(.+)",
        )
        dualRegex.find(norm)?.let { m ->
            val allowTarget = cleanTarget(m.groupValues[1], activePendingTarget)
            val denyTarget = cleanTarget(m.groupValues[2], activePendingTarget)
            if (allowTarget.isNotBlank()) out += DocumentCommandIntent.SetPolicy(allowTarget, DocumentAccessPolicy.ALLOW_ALWAYS)
            if (denyTarget.isNotBlank()) out += DocumentCommandIntent.SetPolicy(denyTarget, DocumentAccessPolicy.DENY_ALWAYS)
            if (out.isNotEmpty()) return out
        }

        // Remove / ask again
        val resetRegex = Regex(
            "(?:vuelve a preguntar|quita la regla|borra la regla|desbloquea|olvida la regla)\\s+(?:para\\s+|de\\s+)?(?:los\\s+)?(?:correos|adjuntos|documentos|archivos)?\\s*(?:de\\s+)?(.+)",
        )
        resetRegex.find(norm)?.let { m ->
            val target = cleanTarget(m.groupValues[1], activePendingTarget)
            if (target.isNotBlank()) {
                return listOf(DocumentCommandIntent.RemoveRule(target))
            }
        }

        // Explicit DENY
        val denyRegex = Regex(
            "(?:no\\s+(?:leas|abras|toques|revises|analices|quiero que leas|quiero que abras)|bloquea(?:r)?|nunca\\s+(?:leas|abras|toques))\\s+(?:los\\s+|las\\s+)?(?:correos|emails|mails|adjuntos|documentos|archivos|pdfs?)(?:\\s+(?:ni|y|o)\\s+(?:correos|emails|mails|adjuntos|documentos|archivos|pdfs?))*\\s+de\\s+(.+)",
        )
        denyRegex.find(norm)?.let { m ->
            val target = cleanTarget(m.groupValues[1], activePendingTarget)
            if (target.isNotBlank()) {
                return listOf(DocumentCommandIntent.SetPolicy(target, DocumentAccessPolicy.DENY_ALWAYS))
            }
        }

        // Explicit ALLOW
        val allowRegex = Regex(
            "(?:puedes\\s+leer|puede\\s+leer|lee\\s+siempre|siempre\\s+lee|permite\\s+leer|autorizo\\s+leer|si\\s+lee)\\s+(?:los\\s+|las\\s+)?(?:correos|emails|mails|adjuntos|documentos|archivos|pdfs?)(?:\\s+(?:y|o)\\s+(?:correos|emails|mails|adjuntos|documentos|archivos|pdfs?))*\\s+de\\s+(.+)",
        )
        allowRegex.find(norm)?.let { m ->
            val target = cleanTarget(m.groupValues[1], activePendingTarget)
            if (target.isNotBlank()) {
                return listOf(DocumentCommandIntent.SetPolicy(target, DocumentAccessPolicy.ALLOW_ALWAYS))
            }
        }

        // Quick replies when a document permission request is actively pending
        if (!activePendingTarget.isNullOrBlank()) {
            val isDenyNever = norm in setOf(
                "nunca de este origen", "nunca de ahi", "no nunca", "bloquealo", "no lo leas nunca",
                "nunca leas sus archivos", "nunca leas sus documentos",
            )
            if (isDenyNever) return listOf(DocumentCommandIntent.DenyPending(always = true))

            val isDenyOnce = norm in setOf(
                "no", "no lo abras", "no lo leas", "no toques el archivo", "no gracias",
                "denegar", "ahora no", "no lo revises",
            )
            if (isDenyOnce) return listOf(DocumentCommandIntent.DenyPending(always = false))

            val always = "siempre" in norm || "todos sus" in norm || "cada vez" in norm
            val isAccept = norm in setOf(
                "si", "si leelo", "si revisalo", "si explicalo", "explicalo", "leelo", "resumelo",
                "dale", "claro", "adelante", "permitir", "siempre", "si siempre", "lee siempre",
            ) || (always && ("lee" in norm || "abre" in norm || "revisa" in norm || "si" in norm))
            if (isAccept) return listOf(DocumentCommandIntent.ApprovePending(always = always))
        }

        return emptyList()
    }

    private fun cleanTarget(raw: String, activePendingTarget: String?): String {
        val cleaned = raw
            .replace(Regex("^(?:de|sobre|a|el|la|los|las|ese|esa|este|esta)\\s+"), "")
            .replace(Regex("\\s+(?:por favor|porfa|siempre|nunca|mas|ya|y memorizalo|memorizalo)$"), "")
            .trim(' ', '.', ',', ';', ':')
        if (cleaned in setOf("", "eso", "ese", "esa", "este", "esta", "este origen", "ese origen", "el", "ella", "remitente")) {
            return activePendingTarget.orEmpty().trim()
        }
        return cleaned.take(64)
    }

    /**
     * Detecta si una notificación entrante de correo o mensajería menciona un documento adjunto.
     */
    fun notificationMentionsAttachment(text: String): Boolean {
        val lower = text.lowercase()
        return "adjunto" in lower ||
            "attachment" in lower ||
            "📎" in lower ||
            "documento" in lower ||
            "archivo" in lower ||
            Regex("\\.(pdf|docx?|xlsx?|pptx?|csv|txt)\\b").containsMatchIn(lower)
    }

    /**
     * Extrae una pista de remitente legible desde los extras de un Intent de compartir.
     */
    fun inferSenderHint(
        subject: String,
        extraText: String,
        emails: List<String>,
        sourceApp: String,
    ): String {
        emails.firstOrNull { it.isNotBlank() }?.let { return it.trim().take(64) }
        val emailInText = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
            .find("$subject $extraText")?.value
        if (!emailInText.isNullOrBlank()) return emailInText.take(64)

        val fromRegex = Regex("(?:de|from)\\s*[:\\-]\\s*([^\\n,;<>]{2,48})", RegexOption.IGNORE_CASE)
        fromRegex.find("$subject\n$extraText")?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { return it.take(48) }

        return sourceApp.takeIf {
            it.isNotBlank() && !it.equals("Desconocido", ignoreCase = true) && !it.equals("Selector", ignoreCase = true)
        }.orEmpty()
    }
}
