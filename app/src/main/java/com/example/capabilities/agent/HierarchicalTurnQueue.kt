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
    NETWORKING_PRIORITY(priority = 1, labelEs = "Networking"),
    AGENT(priority = 2, labelEs = "Agente"),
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
 * Cola jerárquica determinista (User-First -> Networking-Priority -> Agent/Swarm)
 * para serializar el cerebro de MUR sin mezclar turnos:
 * - [TurnOrigin.USER] siempre entra primero.
 * - [TurnOrigin.NETWORKING_PRIORITY] siempre se resuelve ANTES que las conversaciones
 *   habituales entre MUR o tareas de sub-agentes.
 * - [TurnOrigin.AGENT] se encola FIFO con deduplicación.
 */
class HierarchicalTurnQueue {

    private val lock = Any()
    private val userQueue = ArrayDeque<QueuedTurn>()
    private val networkingQueue = ArrayDeque<QueuedTurn>()
    private val agentQueue = ArrayDeque<QueuedTurn>()

    fun enqueue(turn: QueuedTurn): EnqueueResult = synchronized(lock) {
        when (turn.origin) {
            TurnOrigin.USER -> {
                // Un nuevo input del usuario reemplaza inputs de usuario en espera obsoletos
                userQueue.clear()
                userQueue.addLast(turn)
                EnqueueResult(accepted = true, totalPendingAgent = networkingQueue.size + agentQueue.size)
            }
            TurnOrigin.NETWORKING_PRIORITY -> {
                val key = turn.dedupeKey
                if (!key.isNullOrBlank() && networkingQueue.any { it.dedupeKey == key }) {
                    EnqueueResult(accepted = false, totalPendingAgent = networkingQueue.size + agentQueue.size)
                } else {
                    networkingQueue.addLast(turn)
                    EnqueueResult(accepted = true, totalPendingAgent = networkingQueue.size + agentQueue.size)
                }
            }
            TurnOrigin.AGENT -> {
                val key = turn.dedupeKey
                if (!key.isNullOrBlank() && agentQueue.any { it.dedupeKey == key }) {
                    EnqueueResult(accepted = false, totalPendingAgent = networkingQueue.size + agentQueue.size)
                } else {
                    agentQueue.addLast(turn)
                    EnqueueResult(accepted = true, totalPendingAgent = networkingQueue.size + agentQueue.size)
                }
            }
        }
    }

    /**
     * Reencola al frente de su carril un turno prioritario/agente que fue interrumpido
     * por una entrada real del usuario antes de terminar su evaluación.
     */
    fun requeuePreemptedAgent(turn: QueuedTurn): Boolean = synchronized(lock) {
        val targetQueue = when (turn.origin) {
            TurnOrigin.NETWORKING_PRIORITY -> networkingQueue
            TurnOrigin.AGENT -> agentQueue
            TurnOrigin.USER -> return@synchronized false
        }
        val key = turn.dedupeKey
        if (!key.isNullOrBlank() && targetQueue.any { it.dedupeKey == key }) {
            return@synchronized false
        }
        targetQueue.addFirst(turn)
        true
    }

    fun peek(): QueuedTurn? = synchronized(lock) {
        userQueue.firstOrNull() ?: networkingQueue.firstOrNull() ?: agentQueue.firstOrNull()
    }

    fun pollUserOnly(): QueuedTurn? = synchronized(lock) {
        userQueue.removeFirstOrNull()
    }

    fun pollNext(allowAgent: Boolean): QueuedTurn? = synchronized(lock) {
        userQueue.removeFirstOrNull()
            ?: if (allowAgent) networkingQueue.removeFirstOrNull() ?: agentQueue.removeFirstOrNull() else null
    }

    fun hasPendingUser(): Boolean = synchronized(lock) { userQueue.isNotEmpty() }

    fun pendingNetworkingCount(): Int = synchronized(lock) { networkingQueue.size }

    fun pendingAgentCount(): Int = synchronized(lock) { networkingQueue.size + agentQueue.size }

    fun clearAll() = synchronized(lock) {
        userQueue.clear()
        networkingQueue.clear()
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
