package com.example.capabilities.guard

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Niveles de riesgo estilo Sentinel (nanoMuse): cada tool declara un riesgo
 * estático y puede subirlo dinámicamente según sus argumentos (p. ej.
 * `browser_interact` con `action=submit` envía un formulario → sensible).
 */
enum class RiskLevel { SAFE, MODERATE, SENSITIVE }

/**
 * Política de aprobación de MUR.
 *
 * Modos (configurables en [com.example.capabilities.config.MurCapabilitiesConfig.guardMode]):
 *  - `cautious`   → pide aprobación para riesgo moderado y sensible
 *  - `balanced`   → pide aprobación solo para riesgo sensible (por defecto)
 *  - `allow_all`  → desactiva el guard por completo: todo se ejecuta sin preguntar
 *
 * Idea portada de nanoMuse Sentinel: un permiso es una capacidad ligada a un
 * destino (`tool:action`), con revocación; aquí MVP con scopes "una vez" y
 * "siempre".
 */
object RiskGate {

    // --- Riesgo estático por tool ---

    private val SAFE_TOOLS = setOf(
        "web_search", "web_fetch", "system_info",
        "tasks_list", "memory_read", "pose_list", "notifications_list",
        "user_profile_read", "list_programs", "run_skill", "routines_list",
        "browser_open", "pose_set", "video_play", "video_control",
        // Leer la estructura de la pantalla es privado pero inocuo: moderado.
        "hands_screen",
        // Abrir la ventana de PC no toca datos; leer/archivar el disco sube
        // riesgo solo de forma dinámica según la acción.
        "pc_open", "pc_file",
        // Ver el inventario de máquinas Linux no expone credenciales.
        "pc_machines",
        // El estado del navegador es lectura pura (lo que ya ve en el prompt).
        "browser_status",
        // Ver el registro de modelos es lectura pura.
        "model_catalog",
        // Ver el repertorio de avatares no cambia nada.
        "avatar_list",
        // Consultar el catálogo libre de avatares es lectura pura (la carga valida aparte).
        "avatar_search", "avatar_details", "avatar_diagnose",
        // Leer la propia ficha de identidad es lectura pura.
        "identity_read",
        // Consultar sub-agentes y verificar salud del clúster es lectura/ping ligero.
        "agent_list", "agent_status", "model_health",
        // Mensajería interna entre agentes/MUR y consulta GPS pasiva.
        "agent_send", "agent_report", "agent_mailbox", "location_now",
        // Leer el estado del Enjambre (pares, huellas, bloqueos) es lectura local.
        "swarm_peers",
        // Auditar uso de almacenamiento interno y espacio libre es lectura pura.
        "storage_status",
        // Consultar estado y optimizar recursos/comodidad sin debilitar seguridad.
        "mur_settings",
        // Consultar el catálogo de herramientas creadas por MUR.
        "custom_tool_list",
    )

    private val customToolRisks = java.util.concurrent.ConcurrentHashMap<String, RiskLevel>()

    fun registerCustomToolRisk(toolName: String, level: RiskLevel) {
        if (toolName.startsWith("custom_") && toolName != "custom_tool_create" &&
            toolName != "custom_tool_list" && toolName != "custom_tool_delete"
        ) {
            customToolRisks[toolName] = level
        }
    }

    fun unregisterCustomToolRisk(toolName: String) {
        customToolRisks.remove(toolName)
    }

    private val MODERATE_TOOLS = setOf(
        "tasks_create", "tasks_update", "memory_write", "pose_save",
        "user_learn", "notifications_rule", "create_program", "run_program",
        "device_action", "android_action", "browser_interact", "browser_handover",
        "notifications_action", "routines_create", "routines_delete",
        // Crear documentos Word/PDF en el disco de MUR.
        "pc_doc",
        // Sincronizar, clasificar y delegar gastan cuota del proveedor: moderado.
        "model_resync", "model_classify", "model_delegate",
        // Cambiar de avatar o descargar uno nuevo modifica su apariencia: moderado.
        "avatar_set", "avatar_load",
        // Reescribir la propia ficha de identidad: moderado (es su dato, no del usuario).
        "identity_update",
        // Gestión y aprendizaje autónomo de poses (edición, borrado seguro e importación GLB/VRM).
        "pose_edit", "pose_delete", "pose_learn_from_url", "pose_learn_from_pc",
        // Lanzar o cancelar sub-agentes / clúster en segundo plano en la PC de MUR.
        "agent_launch", "agent_cluster", "agent_cancel",
        // Captura visual puntual de entorno y presencia humana con la cámara.
        "vision_look",
        // Captura visual puntual de la pantalla bajo demanda mediante Manos (no se guarda en disco).
        "screen_look",
        // Gestionar pares y bloqueos del Enjambre modifica la confianza local.
        "swarm_peer_action", "swarm_block",
        // Compactar y resumir datos antiguos o caché temporal (agresivo sube a SENSITIVE).
        "storage_compact",
        // Crear o borrar herramientas propias dinámicas (sube a SENSITIVE si ejecuta JS o steps sensibles).
        "custom_tool_create", "custom_tool_delete",
    )

    private val SENSITIVE_TOOLS = setOf(
        "notifications_reply", "email_action",
        // Escribir o borrar skills es un vector de inyección de instrucciones:
        // siempre pide aprobación (igual que en nanoMuse).
        "create_skill", "update_skill", "delete_skill",
        // Ejecutar shell con el UID de la app: siempre pide aprobación.
        "shell_exec",
        // Ejecutar programas en la PC de MUR: mismo criterio que shell_exec.
        "pc_run",
        // Ejecutar comandos en máquinas Linux ajenas (Termux/servidores):
        // aún más potente que el shell local, siempre pide aprobación.
        "pc_ssh",
        // Entrar a la cuenta de Google de MUR usa credenciales reales: aprobación.
        "gmail_login",
        // Tocar y escribir en la pantalla de la persona: siempre pide aprobación.
        "hands_act", "hands_task",
    )

    fun assess(toolName: String, args: Map<String, JsonElement>): RiskLevel {
        val static = when {
            toolName in SENSITIVE_TOOLS -> RiskLevel.SENSITIVE
            toolName in MODERATE_TOOLS -> RiskLevel.MODERATE
            toolName in SAFE_TOOLS -> RiskLevel.SAFE
            toolName.startsWith("custom_") -> customToolRisks[toolName] ?: RiskLevel.MODERATE
            else -> RiskLevel.MODERATE // tool desconocido: prudente por defecto
        }
        val dynamic = dynamicRisk(toolName, args) ?: return static
        // El riesgo dinámico solo puede subir el nivel, nunca bajarlo.
        return if (dynamic.ordinal > static.ordinal) dynamic else static
    }

    /** Riesgo dinámico según los argumentos (null = no altera el estático). */
    private fun dynamicRisk(toolName: String, args: Map<String, JsonElement>): RiskLevel? {
        val action = arg(args, "action")
        return when (toolName) {
            // Enviar un formulario en la web = actuar hacia afuera de forma irreversible.
            "browser_interact" -> when (action) {
                "submit" -> RiskLevel.SENSITIVE
                "type" -> RiskLevel.MODERATE
                else -> null
            }
            // Compartir/marcar/preparar correo salen del dispositivo.
            "android_action" -> when (action) {
                "email", "share", "dial" -> RiskLevel.SENSITIVE
                else -> null
            }
            "notifications_action" -> when (action) {
                "quick_action" -> RiskLevel.SENSITIVE // responde/actúa por el usuario
                "dismiss" -> RiskLevel.MODERATE
                else -> null
            }
            "email_action" -> when (action) {
                "send" -> RiskLevel.SENSITIVE
                else -> null
            }
            // Reescribir la identidad o el perfil de la persona es irreversible.
            "memory_doc" -> when (arg(args, "action")?.lowercase()) {
                "replace" -> RiskLevel.SENSITIVE
                "append" -> RiskLevel.MODERATE
                else -> null
            }
            // El disco de MUR: leer/listar es inocuo, escribir modifica y
            // borrar destruye trabajo (aunque sea recreable).
            "pc_file" -> when (arg(args, "action")?.lowercase()) {
                "delete" -> RiskLevel.SENSITIVE
                "write" -> RiskLevel.MODERATE
                else -> null
            }
            // Aprobar la confianza de otro dispositivo o enviarle un mensaje
            // sale del dispositivo y afecta a la seguridad: aprobación.
            "swarm_peer_action" -> when (arg(args, "action")?.lowercase()) {
                "send", "enviar", "message", "mensaje", "chat" -> RiskLevel.SENSITIVE
                "send_file", "enviar_archivo", "file" -> RiskLevel.SENSITIVE
                "approve", "aprobar" -> RiskLevel.SENSITIVE
                "start_dialogue", "iniciar_charla", "reanudar_charla",
                "resume_dialogue", "reanudar_conversacion",
                "pause_dialogue", "pausar_charla", "pausar_conversacion",
                "end_dialogue", "detener_charla", "terminar_conversacion",
                "share_profile", "compartir_perfil",
                "channel_create", "crear_canal",
                "channel_list", "listar_canales",
                "channel_invite", "invitar_canal",
                "channel_join", "unirse_canal",
                "channel_leave", "salir_canal",
                "channel_remove", "eliminar_canal",
                "import_card", "importar_tarjeta",
                "introduce", "presentar",
                -> RiskLevel.MODERATE
                "channel_send", "enviar_canal" -> RiskLevel.SENSITIVE
                else -> null
            }
            "storage_compact" -> when (arg(args, "mode")?.lowercase()) {
                "aggressive", "profunda", "agresiva", "deep", "max" -> RiskLevel.SENSITIVE
                else -> null
            }
            "mur_settings" -> {
                val camOn = arg(args, "camera_awareness")?.lowercase() == "true"
                val autoOff = arg(args, "autonomous_management")?.lowercase() == "false"
                val guide = arg(args, "open_settings_guide")
                when {
                    camOn || autoOff || !guide.isNullOrBlank() -> RiskLevel.SENSITIVE
                    action?.lowercase() == "tune" -> RiskLevel.MODERATE
                    else -> null
                }
            }
            "custom_tool_create" -> {
                val kind = arg(args, "kind")?.lowercase()
                val autoCreated = arg(args, "auto_created")?.lowercase() == "true"
                val stepsJson = arg(args, "steps_json").orEmpty()
                val usesSensitiveStep = SENSITIVE_TOOLS.any { s -> "\"$s\"" in stepsJson }
                if (kind == "js_script" || autoCreated || usesSensitiveStep) {
                    RiskLevel.SENSITIVE
                } else {
                    RiskLevel.MODERATE
                }
            }
            else -> null
        }
    }

    fun needsApproval(risk: RiskLevel, mode: String): Boolean = when (mode) {
        "cautious" -> risk != RiskLevel.SAFE
        "allow_all" -> false // modo total: ninguna capacidad pasa por el guard
        else -> risk == RiskLevel.SENSITIVE // balanced (defecto)
    }

    /** Clave del permiso: capacidad ligada a su destino (tool + acción). */
    fun grantKey(toolName: String, args: Map<String, JsonElement>): String {
        val action = arg(args, "action").orEmpty()
        return if (action.isBlank()) toolName else "$toolName:$action"
    }

    /** Resumen legible de la llamada para la tarjeta de aprobación. */
    fun describe(toolName: String, args: Map<String, JsonElement>): String {
        val interesting = listOf("action", "url", "url_or_query", "target", "title", "query", "note", "message", "to")
        val parts = interesting.mapNotNull { key ->
            arg(args, key)?.takeIf { it.isNotBlank() }?.let { "$key=$it" }
        }
        val tail = parts.joinToString(", ").take(140)
        return if (tail.isBlank()) toolName else "$toolName — $tail"
    }

    private fun arg(args: Map<String, JsonElement>, key: String): String? =
        (args[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}
