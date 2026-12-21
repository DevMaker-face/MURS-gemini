package com.example.ui.hologram

/**
 * Formatea las llamadas de tools en líneas del feed holográfico: lo que MUR
 * hace en su PC se muestra como si estuviera operando un teclado de luz.
 * Todo puro y testeable (sin teléfono ni estado).
 */
object HologramFormatter {

    /** La llamada de tool tal como la recibe el bus (campos irrelevantes van vacíos). */
    data class ToolCall(
        val tool: String,
        val action: String = "",
        val path: String = "",
        val machine: String = "",
        val target: String = "",
        val command: String = "",
        val filename: String = "",
        val format: String = "",
        val model: String = "",
        val goal: String = "",
        val role: String = "",
    )

    /** Línea que se mostrará al invocar la tool, o null si no se proyecta. */
    fun commandLine(call: ToolCall): Spec? {
        val machine = call.machine.trim().takeIf { it.isNotEmpty() }
        val path = call.path.trim().takeIf { it.isNotEmpty() }
        return when (call.tool) {
            "pc_file" -> when (call.action.lowercase()) {
                "write" -> Spec("escribiendo ${path ?: "un archivo"}", HoloLineKind.FILE)
                "read" -> Spec("leyendo ${path ?: "un archivo"}", HoloLineKind.INFO)
                "list" -> Spec("listando el disco de MUR", HoloLineKind.INFO)
                "delete" -> Spec("borrando ${path ?: "un archivo"}", HoloLineKind.ERROR)
                else -> null
            }

            "pc_run" -> Spec(
                if (machine != null) "ejecutando ${path ?: "un programa"} en $machine (Linux real)"
                else "ejecutando ${path ?: "un programa"} en mi PC",
                HoloLineKind.COMMAND,
                machine,
            )

            "pc_doc" -> Spec(
                "componiendo ${call.filename.ifBlank { "documento" }}.${call.format.ifBlank { "docx" }}",
                HoloLineKind.DOC,
            )

            "pc_open" -> Spec("abriendo mi ventana de PC", HoloLineKind.INFO)
            "pc_machines" -> Spec("escaneando máquinas Linux", HoloLineKind.INFO)

            "pc_ssh" -> Spec(
                "ssh ${call.target.ifBlank { "linux" }}: ${call.command.trim().take(60)}",
                HoloLineKind.COMMAND,
                call.target.trim().takeIf { it.isNotEmpty() },
            )

            "model_catalog" -> Spec("revisando mi registro de modelos", HoloLineKind.INFO)
            "model_resync" -> Spec("sincronizando modelos del proveedor", HoloLineKind.INFO)
            "model_classify" -> Spec("clasificando capacidades de ${call.model.ifBlank { "un modelo nuevo" }}", HoloLineKind.INFO)
            "model_delegate" -> Spec("delegando subtarea en ${call.model.ifBlank { "otro modelo" }}", HoloLineKind.INFO)
            "agent_launch" -> Spec(
                "sub-agente ${call.role.ifBlank { "PC" }}: ${call.goal.trim().take(56)}",
                HoloLineKind.INFO,
            )
            "agent_cluster" -> Spec(
                "clúster Gemini+NVIDIA: ${call.goal.trim().take(52)}",
                HoloLineKind.INFO,
            )
            "agent_status" -> Spec("consultando sub-agente en PC", HoloLineKind.INFO)
            "agent_list" -> Spec("listando sub-agentes en PC", HoloLineKind.INFO)
            "agent_cancel" -> Spec("deteniendo sub-agente en PC", HoloLineKind.ERROR)
            "model_health" -> Spec("ping-pong de salud en clúster IA", HoloLineKind.INFO)
            else -> null
        }
    }

    data class Spec(val text: String, val kind: HoloLineKind, val machine: String? = null)

    /** Primera línea útil del resultado de una tool (o null si no tiene). */
    fun resultLine(result: String): String? =
        result.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(140)

    /** El resultado se pinta como error cuando trae marcas de fallo. */
    fun resultKind(result: String): HoloLineKind {
        val lower = result.lowercase()
        return when {
            "[error]" in lower || "[código de salida" in lower || "[cancelado" in lower -> HoloLineKind.ERROR
            lower.startsWith("no ") || lower.startsWith("falta") || lower.startsWith("no se pudo") -> HoloLineKind.ERROR
            lower.startsWith("documento creado") || lower.startsWith("archivo escrito") ||
                lower.startsWith("skill") || lower.startsWith("ok") -> HoloLineKind.SUCCESS

            else -> HoloLineKind.OUTPUT
        }
    }
}