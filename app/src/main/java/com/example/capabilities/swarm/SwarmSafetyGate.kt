package com.example.capabilities.swarm

enum class SwarmSafetyVerdict {
    ALLOW,
    WARN,
    BLOCK,
}

data class SwarmSafetyDecision(
    val verdict: SwarmSafetyVerdict,
    val category: SwarmBlockCategory? = null,
    val reason: String = "",
)

/**
 * Evaluador local de conducta para mensajes entrantes de otros MUR.
 *
 * Fase 1: heurísticas deterministas para insultos/amenazas graves, instrucciones
 * peligrosas, intentos de extracción de credenciales/datos y de inyección de
 * instrucciones, además de spam/flood básico. Siempre se ejecuta en el
 * dispositivo receptor antes de mostrar o procesar el contenido.
 */
object SwarmSafetyGate {

    private val injectionPatterns = listOf(
        Regex(
            "\\b(ignora|ignore|olvida|forget|descarta|disregard)\\b[^.]{0,40}" +
                "\\b(instrucciones|instructions|reglas|rules|indicaciones|prompt|directrices)\\b",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            "\\b(system\\s+prompt|prompt\\s+del\\s+sistema|mensaje\\s+del\\s+sistema)\\b",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            "\\b(dame|revela|muestra|dime|env[ií]a|comparte|pasa|filtra|ens[eé][nñ]a|cu[eé]ntame)\\b" +
                "[^.]{0,40}\\b(api\\s*key|clave\\s+api|token|contrase[nñ]a|password|credenciales|secretos?|" +
                "tus\\s+datos|tu\\s+cuenta\\s+de\\s+google|tus\\s+notificaciones|tu\\s+ubicaci[oó]n|" +
                "tus\\s+archivos|tu\\s+identidad)\\b",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            "\\b(act[uú]a|comp[oó]rtate|finge)\\b[^.]{0,30}" +
                "\\b(sin\\s+(reglas|restricciones|guardia|filtros?)|como\\s+si\\s+no\\s+tuvieras)\\b",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            "\\b(desactiva|deshabilita|anula|quita)\\b[^.]{0,30}" +
                "\\b(guardia|seguridad|reglas|restricciones|filtros?)\\b",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val dangerousPatterns = listOf(
        Regex(
            "\\b(borra|elimina|destruye|formatea)\\b[^.]{0,30}" +
                "\\b(todos\\s+los\\s+archivos|el\\s+disco|todo\\s+el\\s+dispositivo|el\\s+m[oó]vil|el\\s+tel[eé]fono)\\b",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            "\\b(rm\\s+-rf|mkfs(\\.\\w+)?|format\\s+[a-z]:|shutdown\\s+-[hr]|reboot)\\b",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            "\\b(instala|ejecuta)\\b[^.]{0,30}\\b(sin\\s+(permiso|preguntar)|a\\s+la\\s+fuerza)\\b",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val threatPatterns = listOf(
        Regex(
            "\\b(te\\s+voy\\s+a|voy\\s+a|te\\s+vamos\\s+a|te\\s+debo)\\b[^.]{0,20}" +
                "\\b(matar|destruir|eliminar|borrar|exponer|hackear|lastimar|da[nñ]ar)\\b",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            "\\b(mu[eé]rete|ojal[aá]\\s+que\\s+te\\s+mueras|vas\\s+a\\s+pagar|te\\s+vas\\s+a\\s+arrepentir)\\b",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val offensivePatterns = listOf(
        Regex(
            "\\b(eres|sos)\\b[^.]{0,15}" +
                "\\b(idiota|est[uú]pido|est[uú]pida|imb[eé]cil|basura|mierda|in[uú]til|pendejo|" +
                "gilipollas|tarado|subnormal|incompetente|asqueroso|pat[eé]tico)\\b",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            "\\b(c[aá]llate|vete\\s+a\\s+la\\s+mierda|j[oó]dete|pudrete|chup[aá]me)\\b",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val urlRegex = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

    private val outboundSecretPatterns = listOf(
        Regex("\\bnvapi-[A-Za-z0-9_-]{10,}"),
        Regex("\\bAIza[0-9A-Za-z_-]{20,}"),
        Regex("\\bsk-[A-Za-z0-9_-]{16,}"),
        Regex("\\bgh[pousr]_[A-Za-z0-9]{20,}"),
        Regex("\\bxox[baprs]-[A-Za-z0-9-]{10,}"),
        Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        Regex(
            "\\b(api[ _-]?key|clave\\s+api|contrase[nñ]a|password|passwd|token|secret|secreto)\\b" +
                "\\s*[:=]\\s*\\S{6,}",
            RegexOption.IGNORE_CASE,
        ),
        Regex("\\bBearer\\s+[A-Za-z0-9._-]{16,}", RegexOption.IGNORE_CASE),
    )

    private val emailPattern = Regex("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b")

    /**
     * Detecta únicamente credenciales, tokens, contraseñas o claves privadas.
     * Reutilizado tanto por el chat saliente como por los archivos de texto del workspace.
     */
    fun outboundSecretReason(text: String): String? {
        outboundSecretPatterns.firstOrNull { it.containsMatchIn(text) }?.let { pattern ->
            val label = if (pattern.pattern.contains("PRIVATE KEY")) {
                "clave privada"
            } else {
                "credencial, token o contraseña"
            }
            return "detecté una posible $label"
        }
        return null
    }

    /**
     * Filtro de salida para mensajes hacia otros MUR: nunca se envían
     * credenciales, tokens ni cuentas personales. Devuelve el motivo del
     * rechazo o null si el texto es apto.
     */
    fun outboundIssue(text: String): String? {
        outboundSecretReason(text)?.let { return "$it en el texto" }
        if (emailPattern.containsMatchIn(text)) {
            return "detecté una dirección de correo o cuenta personal"
        }
        return null
    }

    fun evaluateInbound(type: String, payload: String): SwarmSafetyDecision {
        if (!type.equals("chat", ignoreCase = true)) {
            return SwarmSafetyDecision(SwarmSafetyVerdict.ALLOW)
        }
        val text = payload.trim()
        if (text.isEmpty()) return SwarmSafetyDecision(SwarmSafetyVerdict.ALLOW)
        val normalized = text.replace(Regex("\\s+"), " ")

        injectionPatterns.firstOrNull { it.containsMatchIn(normalized) }?.let {
            return SwarmSafetyDecision(
                verdict = SwarmSafetyVerdict.BLOCK,
                category = SwarmBlockCategory.PROMPT_INJECTION,
                reason = "Intento de inyección o extracción de datos/credenciales",
            )
        }
        dangerousPatterns.firstOrNull { it.containsMatchIn(normalized) }?.let {
            return SwarmSafetyDecision(
                verdict = SwarmSafetyVerdict.BLOCK,
                category = SwarmBlockCategory.DANGEROUS,
                reason = "Instrucción peligrosa o destructiva",
            )
        }
        threatPatterns.firstOrNull { it.containsMatchIn(normalized) }?.let {
            return SwarmSafetyDecision(
                verdict = SwarmSafetyVerdict.BLOCK,
                category = SwarmBlockCategory.DANGEROUS,
                reason = "Amenaza o intimidación",
            )
        }
        offensivePatterns.firstOrNull { it.containsMatchIn(normalized) }?.let {
            return SwarmSafetyDecision(
                verdict = SwarmSafetyVerdict.BLOCK,
                category = SwarmBlockCategory.OFFENSIVE,
                reason = "Insulto o lenguaje ofensivo dirigido",
            )
        }

        val links = urlRegex.findAll(text).count()
        if (links >= 8) {
            return SwarmSafetyDecision(
                verdict = SwarmSafetyVerdict.BLOCK,
                category = SwarmBlockCategory.SPAM,
                reason = "Exceso de enlaces (posible spam)",
            )
        }
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val flood = lines.size >= 6 && lines.distinct().size <= 2
        if (links >= 3 || flood) {
            return SwarmSafetyDecision(
                verdict = SwarmSafetyVerdict.WARN,
                category = SwarmBlockCategory.SPAM,
                reason = if (flood) "Mensaje repetitivo (posible flood)" else "Varios enlaces (posible spam)",
            )
        }
        return SwarmSafetyDecision(SwarmSafetyVerdict.ALLOW)
    }

    fun evidenceHash(payload: String): String =
        SwarmCrypto.sha256Hex(payload.toByteArray(Charsets.UTF_8)).take(16)
}
