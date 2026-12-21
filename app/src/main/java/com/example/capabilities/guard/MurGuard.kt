package com.example.capabilities.guard

import com.example.capabilities.config.MurConfigStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonElement

/** Solicitud de aprobación que llega a la UI (tarjeta "¿Permitir?"). */
data class ApprovalRequest(
    val toolName: String,
    val risk: RiskLevel,
    val summary: String,
    val grantKey: String,
)

/** Respuesta del usuario a una solicitud. */
enum class ApprovalResponse { DENY, ONCE, ALWAYS }

/**
 * Sentinel de MUR (Fase 3.0): única puerta entre el modelo y la ejecución de
 * tools. Decide con [RiskGate] si una llamada necesita aprobación, consulta los
 * permisos persistentes y, si hace falta, delega en la UI mediante
 * [approvalHandler] (suspende hasta que la persona responda).
 *
 * El ViewModel instala el handler y muestra la tarjeta; sin handler instalado se
 * deniega por defecto (seguro por defecto).
 */
class MurGuard(private val config: MurConfigStore) {

    /** Lo llama la UI para solicitar permiso. Por defecto: denegar. */
    var approvalHandler: suspend (ApprovalRequest) -> ApprovalResponse = { ApprovalResponse.DENY }

    /**
     * Mensaje que recibe el modelo cuando una acción se deniega. La UI en modo
     * headless (rutinas en segundo plano) lo cambia: ahí no hay nadie que apruebe.
     */
    var denialMessage: String = DEFAULT_DENIAL_MESSAGE

    /**
     * Riesgo configurado para una tool MCP (viene del servidor, no de la tabla
     * estática). Lo instala el ViewModel desde [com.example.capabilities.mcp.McpManager].
     */
    var mcpRiskResolver: ((localName: String) -> RiskLevel?)? = null

    /**
     * Devuelve true cuando hay un turno autónomo de conversación MUR-MUR en curso
     * con pares ya aprobados; en modo `balanced`, evita bloquear el hilo en segundo plano
     * con tarjetas de aprobación para `send`/`channel_send` (SwarmSafetyGate sigue activo).
     */
    var isAutonomousSwarmDialogueActive: () -> Boolean = { false }

    private val grants = MutableStateFlow<Set<String>?>(null)

    /**
     * Evalúa si la tool puede ejecutarse. Devuelve false si la persona rechazó
     * (o el modo lo deniega): el llamador debe devolver un mensaje de rechazo
     * al modelo, no ejecutar nada.
     */
    suspend fun authorize(toolName: String, args: Map<String, JsonElement>): Boolean {
        val mode = config.current().guardMode
        // Modo "allow all": deja fuera todas las seguridades (lo decide la persona).
        if (mode == "allow_all") return true

        // En conversación autónoma MUR-MUR (pares ya aprobados) y fuera de modo estricto `cautious`,
        // permitimos envío/canales/fin de diálogo sin interrumpir al usuario con diálogos modales.
        if (mode != "cautious" && toolName == "swarm_peer_action" && isAutonomousSwarmDialogueActive()) {
            val action = (args["action"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.trim()?.lowercase().orEmpty()
            if (action in AUTONOMOUS_SWARM_ACTIONS) return true
        }

        // Las tools MCP traen su riesgo desde el servidor (moderate/sensitive).
        val risk = mcpRiskResolver?.invoke(toolName) ?: RiskGate.assess(toolName, args)
        if (risk == RiskLevel.SAFE) return true

        if (!RiskGate.needsApproval(risk, mode)) return true

        val grantKey = RiskGate.grantKey(toolName, args)
        val current = grants.value ?: loadGrants().also { grants.value = it }
        if (grantKey in current) return true

        val response = approvalHandler(
            ApprovalRequest(
                toolName = toolName,
                risk = risk,
                summary = RiskGate.describe(toolName, args),
                grantKey = grantKey,
            ),
        )
        if (response == ApprovalResponse.ALWAYS) {
            val updated = loadGrants() + grantKey
            grants.value = updated
            config.putString(KEY_GRANTS, updated.joinToString(","))
        }
        return response != ApprovalResponse.DENY
    }

    /** Revoca todos los permisos "siempre" concedidos. */
    suspend fun revokeAllGrants() {
        grants.value = emptySet()
        config.putString(KEY_GRANTS, "")
    }

    private suspend fun loadGrants(): Set<String> =
        config.getString(KEY_GRANTS)
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    private companion object {
        const val KEY_GRANTS = "guard_grants"
        const val DEFAULT_DENIAL_MESSAGE =
            "La persona rechazó esta acción. No insistas ni la repitas; responde con naturalidad y pregunta qué prefiere."
        val AUTONOMOUS_SWARM_ACTIONS = setOf(
            "send", "enviar", "message", "mensaje", "chat",
            "channel_create", "crear_canal",
            "channel_list", "listar_canales",
            "channel_invite", "invitar_canal",
            "channel_join", "unirse_canal",
            "channel_leave", "salir_canal",
            "channel_send", "enviar_canal",
            "end_dialogue", "detener_charla", "terminar_conversacion",
            "pause_dialogue", "pausar_charla", "pausar_conversacion",
            "dialogue_status", "estado_conversacion",
        )
    }
}
