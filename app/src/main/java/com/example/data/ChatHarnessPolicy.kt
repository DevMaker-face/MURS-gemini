package com.example.data

/**
 * Reglas del arnés de chat que usan tanto [OpenAiCompatibleClient] como [GeminiRestClient],
 * alineadas con lo que hacen los harnesses maduros (OpenCode, OpenAI Agents SDK, OpenHands,
 * SWE-agent):
 *
 *  - El cierre del turno se decide por señales explícitas, no por "el modelo devolvió texto".
 *  - Si la respuesta se cortó por longitud (`length` / `MAX_TOKENS`), NO es un final:
 *    se pide continuar exactamente donde quedó.
 *  - Si el proveedor dice `tool_calls` pero no llegó ninguna llamada (bug conocido de
 *    gateways OpenAI-compatibles), se reintenta una vez en vez de dar el turno por cerrado.
 *  - Si el turno terminó vacío (sin texto visible ni herramienta), se pide UNA continuación;
 *    si vuelve a vaciarse, se cae al cierre honesto (nunca a un "Listo" fabricado).
 *  - El forzado de herramienta (`tool_choice=required` / `mode=ANY`) se RESETEA tras ejecutar
 *    la herramienta; si no, el bucle se fuerza para siempre hasta agotar rondas.
 */
object ChatHarnessPolicy {

    /** Rondas máximas de continuación/reintento por turno (además de las rondas normales). */
    const val MAX_TURN_RETRIES = 2

    /** Empellones máximos para que el modelo cierre con mur_reply en vez de texto suelto. */
    const val MAX_REPLY_NUDGES = 2

    /** El modelo respondió texto suelto teniendo tools: debe cerrar con mur_reply. */
    const val REQUIRE_REPLY_TOOL =
        "[SISTEMA] Tu turno NO quedó cerrado: con herramientas disponibles debes cerrar SIEMPRE " +
            "llamando a la herramienta de cierre mur_reply(reply, emotion, gestures, body, feel, porque). " +
            "No respondas con texto suelto ni con un JSON escrito como texto. " +
            "Si aún te falta ejecutar una acción, invoca primero esa herramienta; " +
            "si ya tienes el resultado real, llama AHORA a mur_reply con tu respuesta final."

    const val CONTINUE_AFTER_EMPTY =
        "[SISTEMA] Tu última respuesta terminó sin texto visible ni llamada a herramienta. " +
            "Cierra ahora con mur_reply (o, si no tienes herramientas, con el objeto JSON final completo reply/emotion/gestures/body)."

    const val CONTINUE_AFTER_LENGTH =
        "[SISTEMA] Tu respuesta se cortó por longitud. Continúa exactamente donde quedaste; " +
            "si ya terminaste, cierra con mur_reply (o, si no tienes herramientas, con el objeto JSON final completo reply/emotion/gestures/body)."

    const val RETRY_DROPPED_TOOL =
        "[SISTEMA] Tu respuesta indicó tool_calls pero no llegó ninguna llamada a herramienta. " +
            "Emite de nuevo la llamada a la herramienta que necesitabas, o cierra con mur_reply / el JSON final completo."

    /** La herramienta de cierre mur_reply llegó sin un `reply` utilizable. */
    const val INVALID_REPLY_TOOL =
        "[SISTEMA] La llamada a mur_reply no trajo un campo reply utilizable. " +
            "Vuelve a llamar a mur_reply con {\"reply\":\"tu respuesta hablada\", \"emotion\":\"...\", " +
            "\"gestures\":[...], \"body\":{...}}."

    /** Se rechazó el cierre porque anunciaba una acción sin haberla ejecutado. */
    const val REPLY_TOOL_REJECT =
        "[SISTEMA] No puedes cerrar el turno anunciando una acción (\"voy a…\", \"un momento…\") sin ejecutarla. " +
            "Si existe una herramienta que hace eso, invócala AHORA y luego cierra con mur_reply usando su resultado real. " +
            "Si ya lo hiciste, llama a mur_reply con el resultado concreto."

    /** finish_reason / finishReason que indican corte por límite de tokens (incompleto). */
    fun isTruncated(finishReason: String?): Boolean {
        val r = finishReason?.trim()?.lowercase().orEmpty()
        return r == "length" || r == "max_tokens"
    }

    /**
     * El proveedor afirma que hubo llamadas a herramientas pero no llegó ninguna:
     * algunos gateways OpenAI-compatibles devuelven `finish_reason: "tool_calls"` con
     * `tool_calls: []`. Sin este manejo el turno moría en silencio.
     */
    fun claimsToolCallsWithoutCalls(toolCallCount: Int, finishReason: String?): Boolean {
        if (toolCallCount > 0) return false
        val r = finishReason?.trim()?.lowercase().orEmpty()
        return r == "tool_calls" || r == "tool_use" || r == "function_call"
    }

    /** Turno vacío: sin texto visible y sin herramientas ejecutadas en esta ronda. */
    fun isEmptyTurn(hasVisibleText: Boolean, hasToolCalls: Boolean): Boolean =
        !hasVisibleText && !hasToolCalls

    /** ¿Queda presupuesto para otra ronda de reintento/continuación? */
    fun canRetry(retriesSoFar: Int): Boolean = retriesSoFar < MAX_TURN_RETRIES
}
