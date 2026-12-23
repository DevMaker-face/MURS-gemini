package com.example.capabilities.local

import com.example.domain.ChatMessage
import com.example.domain.DirectorParser
import java.text.Normalizer

/**
 * Protección anti-arrastre y anti-bucle para modelos locales compactos (Qwen3 0.6B / Gemma 4 E2B):
 * 1) Filtra mensajes automáticos de oferta de notificaciones/documentos ("¿Quieres que la lea?",
 *    "¿Quieres que intente leer a viva voz?", etc.) del historial enviado al LLM local.
 * 2) Elimina tokens de control (`<|im_end|>`, `<|endoftext|>`, `<think>`) de la salida.
 * 3) Detecta respuestas envenenadas o repetidas para disparar un reintento limpio sin historial.
 */
object LocalLlmPromptGuard {

    private val notificationBoilerplatePatterns = listOf(
        "leer a viva voz",
        "quieres que intente leer",
        "quieres que la lea",
        "quieres que lo lea",
        "quieres que lea",
        "tienes una notificacion de",
        "te llego una notificacion de",
        "te envio un mensaje por whatsapp",
        "aun no lo he abierto. quieres que",
    )

    private val internalPrefixPatterns = listOf(
        "[evento_no_usuario",
        "[reporte interno",
        "[reporte consolidado",
        "[conversacion autonoma",
        "[inicio de conversacion",
        "[mensaje entrante de otro mur",
        "[mensaje de agente",
    )

    private val userAsksAboutNotificationsPatterns = listOf(
        "notificaci",
        "mensaje",
        "whatsapp",
        "telegram",
        "correo",
        "email",
        "viva voz",
        "en voz alta",
        "lee ",
        "leer",
        "leelo",
        "leela",
        "leeme",
        "documento",
        "archivo",
        "pdf",
    )

    fun normalize(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("[\\u0300-\\u036f]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun isNotificationBoilerplate(content: String): Boolean {
        val norm = normalize(content)
        if (norm.isBlank()) return false
        return notificationBoilerplatePatterns.any { it in norm }
    }

    private fun isInternalSystemTurn(content: String): Boolean {
        val norm = normalize(content)
        return internalPrefixPatterns.any { norm.startsWith(it) }
    }

    /**
     * Devuelve un historial limpio y deduplicado para modelos locales pequeños,
     * excluyendo ofertas automáticas de notificaciones/documentos, turnos internos
     * y evitando duplicar el turno actual del usuario al final.
     */
    fun sanitizeHistory(
        history: List<ChatMessage>,
        currentUserText: String,
        maxMessages: Int = 4,
    ): List<ChatMessage> {
        val normCurrent = normalize(currentUserText)
        val filtered = history
            .filter { msg ->
                val raw = msg.content.trim()
                raw.isNotBlank() &&
                    !isNotificationBoilerplate(raw) &&
                    !isInternalSystemTurn(raw)
            }
            .let { list ->
                // Evita duplicar "Usuario: X\nUsuario: X" si el ViewModel ya agregó el turno.
                if (normCurrent.isNotBlank() &&
                    list.lastOrNull()?.let {
                        it.role.equals("user", ignoreCase = true) && normalize(it.content) == normCurrent
                    } == true
                ) {
                    list.dropLast(1)
                } else {
                    list
                }
            }

        // Deduplica respuestas consecutivas idénticas del asistente para que no refuercen bucles.
        val deduped = mutableListOf<ChatMessage>()
        for (msg in filtered) {
            val prev = deduped.lastOrNull()
            if (prev != null &&
                prev.role.equals(msg.role, ignoreCase = true) &&
                normalize(prev.content) == normalize(msg.content)
            ) {
                continue
            }
            deduped += msg
        }

        return deduped.takeLast(maxMessages.coerceIn(0, 6))
    }

    /**
     * Limpia etiquetas de razonamiento (`<think>...</think>` cerradas o abiertas) y tokens de fin
     * emitidos por Qwen3 / chat templates.
     */
    fun sanitizeReply(raw: String): String {
        val withoutThink = DirectorParser.stripReasoningTags(raw)
        return withoutThink
            .replace(Regex("</?think>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<\\|im_end\\|>|<\\|im_start\\|>|<\\|endoftext\\|>|<\\|eot_id\\|>"), " ")
            .replace(Regex("^\\s*/(?:no_)?think\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^\\s*(?:MUR|Asistente)\\s*:\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }

    /**
     * Detecta si el modelo local quedó atrapado repitiendo ofertas de lectura de notificaciones
     * ("¿Quieres que lea a viva voz?"), el mismo mensaje anterior o un bucle de frases.
     */
    fun isPoisonedOrLoopedReply(
        reply: String,
        userText: String,
        lastAssistantReply: String,
    ): Boolean {
        val normReply = normalize(reply)
        if (normReply.isBlank()) return true

        val normUser = normalize(userText)
        val userAskedNotification = userAsksAboutNotificationsPatterns.any { it in normUser }

        if (!userAskedNotification) {
            val mentionsOfferToRead =
                ("quieres que" in normReply && ("lea" in normReply || "leer" in normReply || "viva voz" in normReply)) ||
                    ("leer a viva voz" in normReply) ||
                    isNotificationBoilerplate(reply)
            if (mentionsOfferToRead) return true
        }

        val normLast = normalize(lastAssistantReply)
        if (normLast.length >= 16 && normReply == normLast && normUser.length >= 3) {
            return true
        }

        // Bucle evidente: el mismo fragmento corto repetido 3+ veces.
        val sentences = normReply.split(Regex("[.!?]+"))
            .map { it.trim() }
            .filter { it.length >= 8 }
        if (sentences.size >= 3) {
            val counts = sentences.groupingBy { it }.eachCount()
            if (counts.values.any { it >= 3 }) return true
        }

        return false
    }

    private val intentEchoPrefixes = listOf(
        "tu intencion es",
        "la intencion del usuario es",
        "el usuario quiere",
        "el usuario desea",
        "el usuario pide",
        "el usuario solicita",
        "entiendo que quieres",
        "entendido, quieres",
        "claro, quieres",
        "quieres que haga",
        "puedo ayudarte a",
        "la solicitud es",
    )

    /**
     * Detecta cuando un modelo local pequeño (ej. Qwen3 0.6B) no ejecuta ni invoca nada y se limita
     * a parafrasear o devolver literalmente la intención del usuario.
     */
    fun isIntentEchoReply(reply: String, userText: String): Boolean {
        val normReply = normalize(reply)
        if (normReply.isBlank()) return true
        if ("accion:" in normReply || "\"name\"" in normReply || "\"tool\"" in normReply) return false
        if (intentEchoPrefixes.any { normReply.startsWith(it) || "\n$it" in normReply || ". $it" in normReply }) {
            return true
        }
        val userTokens = com.example.capabilities.memory.LocalHybridRetriever.tokenize(userText)
        val replyTokens = com.example.capabilities.memory.LocalHybridRetriever.tokenize(reply)
        if (userTokens.size >= 3 && replyTokens.size in 2..(userTokens.size + 4)) {
            val overlap = replyTokens.count { it in userTokens }.toDouble() / userTokens.size.toDouble()
            if (overlap >= 0.78) return true
        }
        return false
    }
}
