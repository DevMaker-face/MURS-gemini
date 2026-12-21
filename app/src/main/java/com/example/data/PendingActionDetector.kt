package com.example.data

import org.json.JSONObject

/**
 * Detecta cuando el modelo ANUNCIA una acción en vez de ejecutarla
 * ("voy a ajustar la pose…", "déjame revisar…", "un momento", "ahora lo hago").
 *
 * Es el fallo que deja a MUR "a la espera": narra lo que va a hacer y cierra el turno sin
 * llamar a ninguna herramienta. El detector se usa en los dos bucles de chat (OpenAI y Gemini)
 * para empujar al modelo a ejecutar de verdad y, si aun así no lo hace, no aceptar la promesa
 * como respuesta final.
 */
object PendingActionDetector {

    /** Verbos de acción típicos en infinitivo (con sus terminaciones -ar/-er/-ir). */
    private const val ACTION_VERB =
        "(?:ajust|revis|comprob|verific|busc|le(?:e|er)|ejecut|hac|cre|escrib|gener|aplic|mov|pon|" +
            "configur|actualiz|abr|cerr|env|prepar|calcul|analiz|instal|descarg|carg|correg|arregl|" +
            "prob|mir|sac|obten|consult|adapt|coloc|rot|sub|baj|cambi|edit|modific|guard|ejecut)\\w*"

    /**
     * Promesas inmediatas: anuncian una acción que "ya" se hace. Anulan incluso la presencia
     * de un marcador de completado ("te aviso cuando termine" NO es un resultado).
     */
    private val IMMEDIATE_PROMISES = listOf(
        // "voy a ajustar", "vamos a revisar", "iré a comprobar"
        Regex("\\b(?:voy|vamos|ire|iré)\\s+a\\s+$ACTION_VERB\\b"),
        // "déjame revisar", "permíteme ajustar"
        Regex("\\b(?:dejame|déjame|permiteme|permíteme)\\s+$ACTION_VERB\\b"),
        // "procedo a", "paso a", "empiezo a", "comienzo a"
        Regex("\\b(?:procedo|paso|empiezo|comienzo|arranco)\\s+a\\s+$ACTION_VERB\\b"),
        // "ahora lo hago", "enseguida lo ajusto", "ya mismo lo aplico"
        Regex(
            "\\b(?:ahora|enseguida|en\\s+seguida|ya\\s+mismo|ahorita)\\s+" +
                "(?:lo|la|los|las|te|le)?\\s*(?:hago|ajusto|reviso|aplico|ejecuto|lanzo|muevo|" +
                "pongo|corrijo|arreglo|adapto|compruebo)\\b",
        ),
        // "lo haré", "lo ajustaré", "lo aplicaré" (lookahead Unicode: tras "é" no hay \b ASCII)
        Regex("\\blo\\s+(?:hare|haré|ajustare|ajustaré|aplicare|aplicaré|revisare|revisaré|ejecutare|ejecutaré)(?!\\p{L})"),
        // "un momento", "espera un momento", "dame un segundo"
        Regex("\\b(?:un\\s+momento|espera(?:te)?\\s+(?:un\\s+)?(?:momento|segundo|poquito)|dame\\s+un\\s+(?:momento|segundo))\\b"),
        // "en cuanto termine te aviso", "te aviso cuando esté"
        Regex("\\b(?:te\\s+aviso|le\\s+aviso)\\s+(?:cuando|en\\s+cuanto|apenas)\\b"),
    )

    /** Narración débil de proceso: sólo cuenta si NO hay señales de que ya terminó. */
    private val WEAK_PROMISES = listOf(
        // "estoy ajustando" (narración de proceso sin herramienta)
        Regex("\\bestoy\\s+$ACTION_VERB\\b"),
    )

    /** Cualquier verbo de acción en el texto (para detectar narración cortada en ":"). */
    private val COMMAND_VERB = Regex("\\b$ACTION_VERB\\b")

    /** Señales de que la acción YA se hizo: si están, no es una promesa vacía. */
    private val COMPLETION_MARKERS = listOf(
        "ya esta", "ya está", "ya quedo", "ya quedó", "listo", "hecho", "termine", "terminé",
        "ejecute", "ejecuté", "aplique", "apliqué", "movi", "moví", "resultado:", "resultado ",
        "he ajustado", "he aplicado", "he revisado", "acabo de",
    )

    /**
     * Texto que realmente "dice" la respuesta: si es el JSON final (reply/emotion/gestures),
     * devuelve el campo `reply`; si no, el texto tal cual.
     */
    fun extractSpokenText(rawText: String?): String {
        val text = rawText?.trim().orEmpty()
        if (text.isEmpty()) return ""
        if (!text.startsWith("{")) return text
        val reply = runCatching { JSONObject(text).optString("reply", "") }.getOrDefault("")
        return reply.ifBlank { text }
    }

    /**
     * true si el texto es un anuncio de acción inmediata en lugar de un resultado.
     * Las preguntas ("¿quieres que lo ajuste?") NO cuentan: pedir permiso es legítimo.
     */
    fun looksLikePendingAction(rawText: String?): Boolean {
        val spoken = extractSpokenText(rawText)
        if (spoken.isBlank()) return false
        val normalized = spoken.lowercase().replace(Regex("\\s+"), " ").trim()
        if (normalized.endsWith("?") || '¿' in normalized) return false
        // Promesa inmediata: es narración aunque mencione "termine"/"listo" de forma subordinada.
        if (IMMEDIATE_PROMISES.any { it.containsMatchIn(normalized) }) return true
        if (COMPLETION_MARKERS.any { it in normalized }) return false
        // Narración cortada en dos puntos ("Voy a ajustar la pose:") o con verbo de acción
        // pendiente: es el mismo patrón de "anuncia y no hace" (visto en OpenCode/DeepSeek).
        if (normalized.endsWith(":") && COMMAND_VERB.containsMatchIn(normalized)) return true
        return WEAK_PROMISES.any { it.containsMatchIn(normalized) }
    }
}
