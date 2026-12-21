package com.example.browser

/**
 * Conciencia real del navegador de MUR (Fase navegador): describe el estado
 * vivo del WebView —abierto o cerrado, dónde se muestra, qué carga, si la
 * persona tiene el control— en un texto que usan tanto el system prompt
 * (cada turno) como la tool `browser_status` (bajo demanda). Puro y testeable.
 */
object BrowserAwareness {

    fun describe(
        open: Boolean,
        displayMode: String,
        workspace: String,
        url: String,
        title: String,
        loading: Boolean,
        handoverReason: String,
        openedByMur: Boolean,
    ): String {
        if (!open) {
            return "Navegador CERRADO: sin navegador visible; atención directa cara a cara con la persona."
        }
        val where = if (displayMode == BrowserDisplayMode.USER_SHEET.name) {
            "ABIERTO en la hoja de la persona (ella lo ve y puede tocarlo; no es tu estudio)"
        } else {
            "ABIERTO en tu pantalla de estudio, detrás de ti, sin tapar la videollamada"
        }
        val what = when (workspace) {
            "VIDEO" -> "tu estudio está en modo video (reproduciendo en pantalla; NO se cierra al responder)"
            "EMAIL" -> "tu estudio está en modo correo (abierto en pantalla)"
            else -> "mostrando \"$title\" en $url"
        }
        val extras = mutableListOf<String>()
        if (loading) extras += "cargando la página ahora mismo (espera a que termine antes de interactuar)"
        if (handoverReason.isNotBlank()) {
            extras += "LA PERSONA tiene el control ahora ($handoverReason): no interactúes con la página hasta su señal"
        }
        if (openedByMur && displayMode != BrowserDisplayMode.USER_SHEET.name && workspace == "WEB" && handoverReason.isBlank()) {
            extras += "lo abriste tú con browser_open y se cerrará solo al terminar de obtener los datos"
        }
        return "Navegador $where: $what." +
            if (extras.isEmpty()) "" else " ${extras.joinToString("; ")}."
    }
}