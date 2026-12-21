package com.example.capabilities.agent

/**
 * Origen e importancia jerárquica de cada turno que entra al cerebro de MUR.
 *
 * - [USER] (Prioridad 0 — Máxima): Entradas reales de la persona (voz, texto, acciones directas).
 *   Siempre desplazan o interrumpen cualquier evaluación interna de agentes y se ejecutan antes.
 * - [AGENT] (Prioridad 1 — En cola): Finalizaciones de sub-agentes/clústeres y mensajes del
 *   buzón dirigidos a MUR. Se tratan como entradas hacia su cerebro para evaluarlos contra el
 *   objetivo, pero esperan pacientemente en cola cuando el usuario está activo.
 */
enum class TurnOrigin(val priority: Int, val labelEs: String) {
    USER(priority = 0, labelEs = "Usuario"),
    AGENT(priority = 1, labelEs = "Agente"),
}

data class QueuedTurn(
    val id: String,
    val origin: TurnOrigin,
    val promptText: String,
    val displayLabel: String = "",
    val dedupeKey: String? = null,
    val sessionId: String? = null,
    val clusterId: String? = null,
    val mailboxMessageId: String? = null,
    val historyUserNote: String? = null,
    /** Si no es null, este turno responde a una conversación autónoma con ese par MUR. */
    val dialoguePeerId: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * Cola jerárquica determinista (User-First Priority Queue) para serializar el cerebro de MUR
 * sin mezclar turnos ni dejar sin respuesta los reportes de sub-agentes:
 * - Cualquier turno [TurnOrigin.USER] entra SIEMPRE por delante de toda la cola [TurnOrigin.AGENT].
 * - Los turnos [TurnOrigin.AGENT] se encolan en orden FIFO, se deduplican por [QueuedTurn.dedupeKey],
 *   y ceden paso de inmediato ante entradas reales del usuario (pudiendo reencolarse al frente si
 *   fueron interrumpidos antes de completarse).
 */
class HierarchicalTurnQueue {

    private val lock = Any()
    private val userQueue = ArrayDeque<QueuedTurn>()
    private val agentQueue = ArrayDeque<QueuedTurn>()

    fun enqueue(turn: QueuedTurn): EnqueueResult = synchronized(lock) {
        if (turn.origin == TurnOrigin.USER) {
            // Un nuevo input del usuario reemplaza inputs de usuario en espera obsoletos
            userQueue.clear()
            userQueue.addLast(turn)
            EnqueueResult(accepted = true, totalPendingAgent = agentQueue.size)
        } else {
            val key = turn.dedupeKey
            if (!key.isNullOrBlank() && agentQueue.any { it.dedupeKey == key }) {
                EnqueueResult(accepted = false, totalPendingAgent = agentQueue.size)
            } else {
                agentQueue.addLast(turn)
                EnqueueResult(accepted = true, totalPendingAgent = agentQueue.size)
            }
        }
    }

    /**
     * Reencola al frente de la cola de agentes un turno que fue interrumpido por una entrada
     * real del usuario antes de terminar su evaluación.
     */
    fun requeuePreemptedAgent(turn: QueuedTurn): Boolean = synchronized(lock) {
        if (turn.origin != TurnOrigin.AGENT) return@synchronized false
        val key = turn.dedupeKey
        if (!key.isNullOrBlank() && agentQueue.any { it.dedupeKey == key }) {
            return@synchronized false
        }
        agentQueue.addFirst(turn)
        true
    }

    fun peek(): QueuedTurn? = synchronized(lock) {
        userQueue.firstOrNull() ?: agentQueue.firstOrNull()
    }

    fun pollUserOnly(): QueuedTurn? = synchronized(lock) {
        userQueue.removeFirstOrNull()
    }

    fun pollNext(allowAgent: Boolean): QueuedTurn? = synchronized(lock) {
        userQueue.removeFirstOrNull() ?: if (allowAgent) agentQueue.removeFirstOrNull() else null
    }

    fun hasPendingUser(): Boolean = synchronized(lock) { userQueue.isNotEmpty() }

    fun pendingAgentCount(): Int = synchronized(lock) { agentQueue.size }

    fun clearAll() = synchronized(lock) {
        userQueue.clear()
        agentQueue.clear()
    }

    fun clearAgents() = synchronized(lock) {
        agentQueue.clear()
    }

    data class EnqueueResult(
        val accepted: Boolean,
        val totalPendingAgent: Int,
    )
}
