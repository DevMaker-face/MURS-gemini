package com.example.capabilities.hands

import kotlinx.coroutines.delay

/**
 * Operador de pantalla de MUR (Fase 3.10): convierte la estructura de la
 * ventana activa en una lista numerada y ejecuta las acciones que el modelo
 * devuelve, con detección de bucles y límite de pasos.
 *
 * Ideas portadas de nanoMuse: la pantalla es el último escalón, el modelo ve
 * los elementos numerados (no píxeles), una acción por respuesta, y se para si
 * la pantalla no cambia o si algo requiere la persona (login, pago).
 */
object HandsOperator {

    const val MAX_STEPS = 20
    const val MAX_ELEMENTS = 60

    sealed class HandsAction {
        data class Tap(val index: Int) : HandsAction()
        data class Type(val index: Int, val text: String) : HandsAction()
        data class Swipe(val direction: String) : HandsAction()
        data object Back : HandsAction()
        data object Home : HandsAction()
        data class Done(val summary: String) : HandsAction()
        data class Blocked(val reason: String) : HandsAction()
    }

    /** Lista numerada de lo que hay en pantalla (lo que ve el modelo). */
    fun screenDump(service: MurHandsService, maxElements: Int = MAX_ELEMENTS): String {
        val elements = service.screenElements(maxElements)
        if (elements.isEmpty()) {
            return "La ventana activa no expone elementos accionables (¿pantalla bloqueada o vacía?)."
        }
        val header = "Pantalla de ${service.activeAppPackage()} · ${elements.size} elementos:"
        val body = elements.joinToString("\n") { el ->
            "${el.index}. [${el.role}] \"${el.label.take(60)}\"${if (el.clickable) "" else " (no clicable)"}"
        }
        return "$header\n$body"
    }

    /**
     * Gramática de una sola línea que el modelo debe responder:
     * `tap N` · `type N texto` · `swipe up|down|left|right` · `back` · `home`
     * · `done resumen` · `blocked motivo`
     */
    fun parseAction(raw: String): HandsAction? {
        val line = raw.lineSequence()
            .map { it.trim().trim('*', '-', '#', '`', ' ').trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null
        val tokens = line.split(Regex("\\s+"))
        val remainder = tokens.drop(1).joinToString(" ").trim()
        return when (tokens.first().lowercase()) {
            "tap" -> tokens.getOrNull(1)?.toIntOrNull()?.let { HandsAction.Tap(it) }
            "type" -> {
                val index = tokens.getOrNull(1)?.toIntOrNull() ?: return null
                val text = tokens.drop(2).joinToString(" ").trim()
                if (text.isBlank()) null else HandsAction.Type(index, text)
            }

            "swipe" -> tokens.getOrNull(1)?.lowercase()?.let { HandsAction.Swipe(it) }
            "back" -> HandsAction.Back
            "home" -> HandsAction.Home
            "done" -> HandsAction.Done(remainder.ifBlank { "tarea completada" })
            "blocked" -> HandsAction.Blocked(remainder.ifBlank { "sin motivo" })
            else -> null
        }
    }

    fun shouldUseVisualFallbackForEmptyTree(dump: String, elementCount: Int): Boolean =
        elementCount <= 3 || dump.contains("no expone elementos", ignoreCase = true)

    fun buildScreenVisionPrompt(
        question: String,
        activePackage: String,
        accessibilityDump: String,
    ): String = buildString {
        appendLine("Analiza esta captura real de la pantalla del teléfono tomada bajo demanda por MUR (función Manos).")
        if (activePackage.isNotBlank()) appendLine("App en primer plano: $activePackage")
        val focus = question.trim().ifBlank { "Describe claramente qué está viendo la persona en pantalla, textos clave, estado o posibles errores, y qué controles/botones destacan." }
        appendLine("Pregunta o foco del usuario: $focus")
        appendLine()
        appendLine("Responde en español claro, directo y concreto (sin inventar nada que no veas en los píxeles):")
        appendLine("1) Qué se ve en pantalla (app, contenido, mensajes o errores visibles).")
        appendLine("2) Si el usuario pregunta qué tocar o cómo seguir, indica el elemento exacto y su número [N] de la lista de accesibilidad si coincide.")
        appendLine("3) Si la imagen es borrosa, oscura o no se distingue un dato, dilo honestamente.")
        if (accessibilityDump.isNotBlank()) {
            appendLine()
            appendLine("Referencia de accesibilidad actual (para correlacionar índices con hands_act):")
            append(accessibilityDump.take(2200))
        }
    }

    fun formatScreenLookReport(
        activePackage: String,
        modelUsed: String,
        visualAnalysis: String,
        accessibilityDump: String,
        includeElements: Boolean,
    ): String = buildString {
        append("Vista visual real de pantalla")
        if (activePackage.isNotBlank()) append(" ($activePackage)")
        if (modelUsed.isNotBlank()) append(" · $modelUsed")
        appendLine(":")
        appendLine(visualAnalysis.trim())
        if (includeElements && accessibilityDump.isNotBlank()) {
            appendLine()
            append(accessibilityDump)
        }
    }.trim()

    fun promptFor(goal: String, dump: String, step: Int, visualContext: String = ""): String = buildString {
        appendLine("Eres el operador de pantalla de MUR. Objetivo: $goal")
        appendLine()
        appendLine("Responde con UNA sola línea, sin explicaciones, en esta gramática:")
        appendLine("tap N            → toca el elemento N")
        appendLine("type N texto     → toca el campo N y escribe \"texto\"")
        appendLine("swipe up|down|left|right")
        appendLine("back             → volver atrás")
        appendLine("home             → ir a inicio")
        appendLine("done resumen     → la tarea terminó")
        appendLine("blocked motivo   → necesitas a la persona o no hay forma")
        appendLine()
        appendLine("Reglas duras:")
        appendLine("- Usa solo los números que aparecen en la lista de elementos.")
        appendLine("- Nunca escribas contraseñas, códigos ni datos de pago: responde \"blocked\" y pide a la persona que lo haga.")
        appendLine("- No compres ni envíes nada que la persona no haya pedido explícitamente.")
        appendLine("- Si la pantalla no avanza tras dos intentos, responde \"blocked\" explicando por qué.")
        appendLine("- Paso actual: $step.")
        if (visualContext.isNotBlank()) {
            appendLine()
            appendLine("Contexto visual real (captura de pantalla):")
            appendLine(visualContext.take(1200))
        }
        appendLine()
        append(dump)
    }

    /** Ejecuta una acción sobre el servicio y devuelve el resultado legible. */
    suspend fun execute(service: MurHandsService, action: HandsAction): String {
        val elements = service.screenElements(MAX_ELEMENTS)
        return when (action) {
            is HandsAction.Tap -> {
                val element = elements.firstOrNull { it.index == action.index }
                    ?: return "El elemento ${action.index} no existe en la pantalla actual."
                val ok = service.tapElement(element)
                if (ok) "Toqué [${element.role}] \"${element.label.take(40)}\"." else "El toque no se pudo enviar."
            }

            is HandsAction.Type -> {
                val element = elements.firstOrNull { it.index == action.index }
                    ?: return "El elemento ${action.index} no existe en la pantalla actual."
                service.tapElement(element)
                delay(350)
                val ok = service.type(action.text)
                if (ok) "Escribí en [${element.role}] \"${element.label.take(40)}\"." else "No encontré un campo con foco para escribir."
            }

            is HandsAction.Swipe -> {
                val ok = service.swipe(action.direction)
                if (ok) "Deslicé hacia ${action.direction}." else "El deslizamiento no se pudo enviar."
            }

            HandsAction.Back -> if (service.pressBack()) "Fui atrás." else "No pude volver atrás."
            HandsAction.Home -> if (service.pressHome()) "Fui al inicio." else "No pude ir al inicio."

            is HandsAction.Done -> "Hecho: ${action.summary}"
            is HandsAction.Blocked -> "Bloqueado: ${action.reason}"
        }
    }

    private fun describe(action: HandsAction): String = when (action) {
        is HandsAction.Tap -> "tap ${action.index}"
        is HandsAction.Type -> "type ${action.index}"
        is HandsAction.Swipe -> "swipe ${action.direction}"
        HandsAction.Back -> "back"
        HandsAction.Home -> "home"
        is HandsAction.Done -> "done"
        is HandsAction.Blocked -> "blocked"
    }

    /**
     * Bucle completo: mira la pantalla (y usa captura visual bajo demanda cuando el árbol
     * está vacío o la pantalla se repite), pregunta la siguiente acción, la ejecuta y repite
     * hasta `done`, `blocked`, el límite de pasos o un bucle detectado.
     */
    suspend fun runTask(
        service: MurHandsService,
        goal: String,
        maxSteps: Int = MAX_STEPS,
        askModel: suspend (String) -> String,
        onStep: (String) -> Unit = {},
        visualContextProvider: (suspend (goal: String, dump: String) -> String)? = null,
    ): String {
        val seenScreens = mutableSetOf<Int>()
        val visualTriedScreens = mutableSetOf<Int>()
        val trace = StringBuilder().apply { append("Objetivo: ${goal.take(160)}\n") }
        var steps = 0

        while (steps < maxSteps) {
            steps++
            val elements = service.screenElements(MAX_ELEMENTS)
            val dump = if (elements.isEmpty()) {
                "La ventana activa no expone elementos accionables (¿pantalla bloqueada o vacía?)."
            } else {
                val header = "Pantalla de ${service.activeAppPackage()} · ${elements.size} elementos:"
                val body = elements.joinToString("\n") { el ->
                    "${el.index}. [${el.role}] \"${el.label.take(60)}\"${if (el.clickable) "" else " (no clicable)"}"
                }
                "$header\n$body"
            }

            val screenHash = dump.hashCode()
            val repeated = !seenScreens.add(screenHash)
            val canRetryVisually = visualContextProvider != null && repeated && visualTriedScreens.add(screenHash)
            if (repeated && !canRetryVisually) {
                trace.append("Paso $steps: la pantalla no cambia; me detengo para no entrar en bucle.\n")
                break
            }
            val visualContext = if (visualContextProvider != null &&
                (shouldUseVisualFallbackForEmptyTree(dump, elements.size) || canRetryVisually)
            ) {
                runCatching { visualContextProvider(goal, dump) }.getOrDefault("")
            } else {
                ""
            }

            val reply = runCatching { askModel(promptFor(goal, dump, steps, visualContext)) }
                .getOrElse { err -> "Error al pedir la siguiente acción: ${err.message ?: "desconocido"}" }

            val action = parseAction(reply)
            if (action == null) {
                trace.append("Paso $steps: la respuesta no tenía una acción válida; me detengo.\n")
                break
            }
            if (action is HandsAction.Done) {
                trace.append("Paso $steps: hecho. ${action.summary}\n")
                break
            }
            if (action is HandsAction.Blocked) {
                trace.append("Paso $steps: necesito a la persona. ${action.reason}\n")
                break
            }

            val result = execute(service, action)
            trace.append("Paso $steps: ${describe(action)} → $result\n")
            onStep(trace.toString())
            delay(450) // dar tiempo a que la interfaz cambie
        }

        if (steps >= maxSteps) {
            trace.append("Límite de $maxSteps pasos alcanzado.\n")
        }
        return trace.toString()
    }
}
