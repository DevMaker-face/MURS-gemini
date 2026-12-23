package com.example.capabilities.swarm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Límites de la conversación autónoma entre dos MUR (Fase 2 de diálogo).
 *
 * La conversación se ve como un intercambio natural en el que cada MUR decide
 * localmente qué decir; si alcanza [SWARM_DIALOGUE_MAX_LOCAL_TURNS] envíos
 * consecutivos sin respuesta del par entra en lista de espera (`waitingForPeer`)
 * y solo se pausa definitivamente si pasa el cooldown sin respuesta.
 */
const val SWARM_DIALOGUE_MAX_LOCAL_TURNS = 6
const val SWARM_DIALOGUE_MIN_WAKE_GAP_MS = 2_500L
const val SWARM_DIALOGUE_IDLE_TIMEOUT_MS = 120_000L
const val SWARM_DIALOGUE_COOLDOWN_MS = 10 * 60_000L
const val SWARM_DIALOGUE_OFFLINE_COOLDOWN_MS = 15_000L

enum class SwarmDialoguePhase(val labelEs: String) {
    ACTIVE("Conversando"),
    PAUSED("En pausa"),
}

/** Estado de conversación con un par MUR concreto. */
data class SwarmDialogueThread(
    val peerId: String,
    val peerName: String,
    val phase: SwarmDialoguePhase = SwarmDialoguePhase.ACTIVE,
    /** Respuestas enviadas por este MUR en la ronda actual. */
    val localTurns: Int = 0,
    /** Respuestas recibidas del par. */
    val peerTurns: Int = 0,
    val maxLocalTurns: Int = SWARM_DIALOGUE_MAX_LOCAL_TURNS,
    /** true cuando localTurns >= 6 y este MUR espera respuesta del par antes de seguir enviando. */
    val waitingForPeer: Boolean = false,
    /** true cuando el último onInbound del par reinició la ronda (localTurns = 0). */
    val roundReiniciada: Boolean = false,
    /** Timestamp de entrada en waitingForPeer (0 si no está en espera). */
    val waitingSinceMs: Long = 0L,
    /** Mensajes enviados por este MUR pendientes de respuesta del par. */
    val pendingResponseCount: Int = 0,
    /** true si este MUR dio por terminada la conversación y dejó de responder. */
    val endedByMur: Boolean = false,
    /** true si se pausó definitivamente por agotar cooldown en waitingForPeer con cuota pendiente. */
    val pausedByQuota: Boolean = false,
    val startedAtMs: Long = 0L,
    val lastActivityAtMs: Long = 0L,
    val lastWakeAtMs: Long = 0L,
    val cooldownUntilMs: Long = 0L,
    val pausedByUser: Boolean = false,
    val reason: String = "",
) {
    val active: Boolean get() = phase == SwarmDialoguePhase.ACTIVE
    val paused: Boolean get() = phase == SwarmDialoguePhase.PAUSED
    val totalTurns: Int get() = localTurns + peerTurns
    val statusLabel: String
        get() = when {
            endedByMur -> "Finalizada por este MUR · ${reason.ifBlank { "sin respuestas automáticas" }}"
            active && waitingForPeer -> "En lista de espera · $localTurns/$maxLocalTurns sin respuesta · ${peerTurns} recibidas"
            active -> "Activa · $localTurns/$maxLocalTurns respuestas · ${peerTurns} recibidas"
            pausedByUser -> "En pausa por ti"
            pausedByQuota -> "En pausa · esperando $pendingResponseCount respuesta(s) pendiente(s)"
            cooldownUntilMs > 0 -> "En pausa · ${reason.ifBlank { "esperando reanudar" }}"
            else -> "Inactiva · ${reason.ifBlank { "sin actividad" }}"
        }
}

data class SwarmDialogueState(
    val autoEnabled: Boolean = true,
    /** true cuando la persona está interactuando con MUR: la charla sigue en segundo plano, sin voz. */
    val background: Boolean = false,
    /** true si el usuario activó continuidad explícita en segundo plano aunque use el móvil. */
    val backgroundContinue: Boolean = false,
    val threads: List<SwarmDialogueThread> = emptyList(),
) {
    fun thread(peerId: String?): SwarmDialogueThread? {
        val clean = peerId?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return threads.firstOrNull { it.peerId.equals(clean, ignoreCase = true) }
    }

    val activeCount: Int get() = threads.count { it.active }
    val waitingCount: Int get() = threads.count { it.waitingForPeer || it.pausedByQuota }
}

/** Decisión para un mensaje entrante de un par MUR. */
data class SwarmDialogueInbound(
    val active: Boolean = false,
    val autoReply: Boolean = false,
    val wake: Boolean = true,
    val turnNumber: Int = 0,
    val maxTurns: Int = SWARM_DIALOGUE_MAX_LOCAL_TURNS,
    val background: Boolean = false,
    val waitingForPeer: Boolean = false,
    val roundReiniciada: Boolean = false,
    val pendingResponseCount: Int = 0,
    val pausedReason: String? = null,
)

/** Resultado de contar una respuesta saliente en la conversación. */
data class SwarmDialogueOutbound(
    val active: Boolean = false,
    val paused: Boolean = false,
    val waitingForPeer: Boolean = false,
    val blocked: Boolean = false,
    val localTurns: Int = 0,
    val maxTurns: Int = SWARM_DIALOGUE_MAX_LOCAL_TURNS,
    val cooldownUntilMs: Long = 0L,
    val reason: String = "",
)

/**
 * Motor puro de conversación autónoma (sin Android). Mantiene un hilo por par y
 * aplica:
 *  - arranque determinista: solo el MUR con `peer_id` menor inicia la charla al
 *    conectarse con un par aprobado;
 *  - lista de espera (`waitingForPeer`) al llegar a [SWARM_DIALOGUE_MAX_LOCAL_TURNS]
 *    intervenciones seguidas sin respuesta del par;
 *  - reinicio de ronda (`localTurns = 0`, `waitingForPeer = false`, `roundReiniciada = true`)
 *    cuando el par responde;
 *  - pausa definitiva solo si `waitingForPeer` sigue activo sin mensajes del par y
 *    se supera el cooldown ([SWARM_DIALOGUE_COOLDOWN_MS]);
 *  - si un MUR da por terminada la conversación (`endByMur`), el otro alcanza su cuota
 *    y no reanuda el envío hasta recibir respuesta a todos los mensajes pendientes en cola;
 *  - nunca se detiene por inactividad normal salvo que el usuario pause/detenga/bloquee o un MUR finalice.
 */
class SwarmDialogueEngine(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val maxLocalTurns: Int = SWARM_DIALOGUE_MAX_LOCAL_TURNS,
    private val minWakeGapMs: Long = SWARM_DIALOGUE_MIN_WAKE_GAP_MS,
    @Suppress("unused") private val idleTimeoutMs: Long = SWARM_DIALOGUE_IDLE_TIMEOUT_MS,
    private val cooldownMs: Long = SWARM_DIALOGUE_COOLDOWN_MS,
    private val offlineCooldownMs: Long = SWARM_DIALOGUE_OFFLINE_COOLDOWN_MS,
) {
    private val lock = Any()
    private val _state = MutableStateFlow(SwarmDialogueState())
    val state: StateFlow<SwarmDialogueState> = _state.asStateFlow()

    fun setAutoEnabled(enabled: Boolean) {
        synchronized(lock) {
            val cur = _state.value
            if (cur.autoEnabled == enabled) return
            val now = clockMs()
            val updated = if (!enabled) {
                cur.threads.map { t ->
                    if (t.active) {
                        t.copy(
                            phase = SwarmDialoguePhase.PAUSED,
                            pausedByUser = false,
                            waitingForPeer = false,
                            reason = "Conversación autónoma desactivada",
                            cooldownUntilMs = 0L,
                            lastActivityAtMs = now,
                        )
                    } else {
                        t
                    }
                }
            } else {
                cur.threads.filterNot {
                    it.paused && !it.pausedByUser && !it.endedByMur && !it.pausedByQuota &&
                        it.reason == "Conversación autónoma desactivada"
                }
            }
            _state.value = cur.copy(autoEnabled = enabled, threads = updated)
        }
    }

    fun setBackground(background: Boolean) {
        synchronized(lock) {
            val cur = _state.value
            if (cur.background == background) return
            _state.value = cur.copy(background = background)
        }
    }

    fun setBackgroundContinue(enabled: Boolean) {
        synchronized(lock) {
            val cur = _state.value
            if (cur.backgroundContinue == enabled) return
            _state.value = cur.copy(backgroundContinue = enabled)
        }
    }

    /** Inicia (o reinicia) una conversación activa con el par. */
    fun begin(peerId: String, peerName: String): SwarmDialogueThread? = synchronized(lock) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return@synchronized null
        val now = clockMs()
        val cur = _state.value
        val existing = cur.thread(cleanId)
        val thread = newThread(existing?.peerId ?: cleanId, peerName.trim().ifBlank { "MUR" }, now)
        _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + thread)
        thread
    }

    /**
     * Intenta arrancar automáticamente al conectar con un par aprobado. Devuelve
     * true solo en el lado que debe iniciar (el de `peer_id` lexicográficamente menor)
     * y si no hay conversación activa, pausada por usuario/cuota, finalizada por MUR o en espera.
     * Si se había perdido la conexión temporalmente y ya pasó el cooldown offline, se recupera.
     */
    fun beginIfEligible(
        localPeerId: String,
        peerId: String,
        peerName: String,
        approved: Boolean,
        online: Boolean,
    ): Boolean = synchronized(lock) {
        if (!approved || !online) return@synchronized false
        val cleanLocal = localPeerId.trim()
        val cleanPeer = peerId.trim()
        if (cleanLocal.isEmpty() || cleanPeer.isEmpty()) return@synchronized false
        if (cleanLocal.compareTo(cleanPeer, ignoreCase = true) >= 0) return@synchronized false
        val cur = _state.value
        if (!cur.autoEnabled) return@synchronized false
        val now = clockMs()
        val existing = cur.thread(cleanPeer)
        if (existing != null) {
            val transientOfflineReady = existing.paused &&
                !existing.pausedByUser &&
                !existing.endedByMur &&
                !existing.pausedByQuota &&
                existing.reason == "Conexión perdida" &&
                now >= existing.cooldownUntilMs
            if (!transientOfflineReady) {
                return@synchronized false
            }
        }
        val thread = newThread(existing?.peerId ?: cleanPeer, peerName.trim().ifBlank { "MUR" }, now)
        _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanPeer, true) } + thread)
        true
    }

    /**
     * Arranque de respaldo para el lado de `peer_id` mayor cuando no existe hilo aún.
     */
    fun beginBackupIfEligible(
        localPeerId: String,
        peerId: String,
        peerName: String,
        approved: Boolean,
        online: Boolean,
    ): Boolean = synchronized(lock) {
        if (!approved || !online) return@synchronized false
        val cleanLocal = localPeerId.trim()
        val cleanPeer = peerId.trim()
        if (cleanLocal.isEmpty() || cleanPeer.isEmpty()) return@synchronized false
        if (cleanLocal.compareTo(cleanPeer, ignoreCase = true) <= 0) return@synchronized false
        val cur = _state.value
        if (!cur.autoEnabled) return@synchronized false
        if (cur.thread(cleanPeer) != null) return@synchronized false
        val now = clockMs()
        val thread = newThread(cleanPeer, peerName.trim().ifBlank { "MUR" }, now)
        _state.value = cur.copy(threads = cur.threads + thread)
        true
    }

    /** Procesa un mensaje entrante y decide si despierta a MUR y reinicia la ronda. */
    fun onInbound(peerId: String, peerName: String): SwarmDialogueInbound = synchronized(lock) {
        val cleanId = peerId.trim()
        val cleanName = peerName.trim().ifBlank { "MUR" }
        if (cleanId.isEmpty()) {
            return@synchronized SwarmDialogueInbound(active = false, autoReply = false, wake = false)
        }
        val now = clockMs()
        val cur = _state.value
        val existing = cur.thread(cleanId)

        if (!cur.autoEnabled) {
            return@synchronized SwarmDialogueInbound(
                active = false,
                autoReply = false,
                wake = true,
                turnNumber = existing?.totalTurns ?: 0,
                maxTurns = existing?.maxLocalTurns ?: maxLocalTurns,
                background = cur.background,
                waitingForPeer = existing?.waitingForPeer ?: false,
                pendingResponseCount = existing?.pendingResponseCount ?: 0,
                pausedReason = "Conversación autónoma desactivada",
            )
        }
        if (existing != null && existing.pausedByUser) {
            return@synchronized SwarmDialogueInbound(
                active = false,
                autoReply = false,
                wake = false,
                turnNumber = existing.totalTurns,
                maxTurns = existing.maxLocalTurns,
                background = cur.background,
                waitingForPeer = false,
                pendingResponseCount = existing.pendingResponseCount,
                pausedReason = existing.reason.ifBlank { "Conversación en pausa por el usuario" },
            )
        }
        if (existing != null && existing.endedByMur) {
            val updated = existing.copy(
                peerName = cleanName,
                peerTurns = existing.peerTurns + 1,
                lastActivityAtMs = now,
            )
            _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + updated)
            return@synchronized SwarmDialogueInbound(
                active = false,
                autoReply = false,
                wake = false,
                turnNumber = updated.peerTurns,
                maxTurns = updated.maxLocalTurns,
                background = cur.background,
                waitingForPeer = false,
                pendingResponseCount = updated.pendingResponseCount,
                pausedReason = updated.reason.ifBlank { "Conversación finalizada por este MUR" },
            )
        }
        if (existing != null && existing.pausedByQuota) {
            val remainingPending = (existing.pendingResponseCount - 1).coerceAtLeast(0)
            val newPeerTurns = existing.peerTurns + 1
            if (remainingPending > 0) {
                val stillWaiting = existing.copy(
                    peerName = cleanName,
                    peerTurns = newPeerTurns,
                    pendingResponseCount = remainingPending,
                    waitingForPeer = true,
                    roundReiniciada = false,
                    lastActivityAtMs = now,
                    reason = "Esperando $remainingPending respuesta(s) pendiente(s) en cola",
                )
                _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + stillWaiting)
                return@synchronized SwarmDialogueInbound(
                    active = false,
                    autoReply = false,
                    wake = false,
                    turnNumber = stillWaiting.peerTurns,
                    maxTurns = stillWaiting.maxLocalTurns,
                    background = cur.background,
                    waitingForPeer = true,
                    roundReiniciada = false,
                    pendingResponseCount = remainingPending,
                    pausedReason = stillWaiting.reason,
                )
            }
            val gapOk = now - existing.lastWakeAtMs >= minWakeGapMs
            val resumed = existing.copy(
                peerName = cleanName,
                phase = SwarmDialoguePhase.ACTIVE,
                localTurns = 0,
                peerTurns = newPeerTurns,
                waitingForPeer = false,
                roundReiniciada = true,
                waitingSinceMs = 0L,
                pendingResponseCount = 0,
                pausedByQuota = false,
                cooldownUntilMs = 0L,
                lastActivityAtMs = now,
                lastWakeAtMs = if (gapOk) now else existing.lastWakeAtMs,
                reason = "",
            )
            _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + resumed)
            return@synchronized SwarmDialogueInbound(
                active = true,
                autoReply = gapOk,
                wake = gapOk,
                turnNumber = resumed.totalTurns,
                maxTurns = resumed.maxLocalTurns,
                background = cur.background,
                waitingForPeer = false,
                roundReiniciada = true,
                pendingResponseCount = 0,
                pausedReason = if (gapOk) null else "Mensajes demasiado seguidos; no respondo automáticamente",
            )
        }

        var base = existing
        var recoveredFromPause = false
        if (existing != null && existing.phase == SwarmDialoguePhase.PAUSED) {
            if (now < existing.cooldownUntilMs) {
                return@synchronized SwarmDialogueInbound(
                    active = false,
                    autoReply = false,
                    wake = false,
                    turnNumber = existing.totalTurns,
                    maxTurns = existing.maxLocalTurns,
                    background = cur.background,
                    waitingForPeer = existing.waitingForPeer,
                    pendingResponseCount = existing.pendingResponseCount,
                    pausedReason = existing.reason.ifBlank { "Conversación en pausa" },
                )
            }
            base = newThread(existing.peerId, cleanName, now).copy(
                peerTurns = existing.peerTurns,
            )
            recoveredFromPause = true
        }

        val thread = base ?: newThread(cleanId, cleanName, now)
        val resetRound = recoveredFromPause || thread.localTurns > 0 || thread.waitingForPeer
        val gapOk = now - thread.lastWakeAtMs >= minWakeGapMs
        val newPending = 0
        val updated = thread.copy(
            peerName = cleanName,
            localTurns = 0,
            peerTurns = thread.peerTurns + 1,
            waitingForPeer = false,
            roundReiniciada = resetRound,
            waitingSinceMs = 0L,
            pendingResponseCount = newPending,
            lastActivityAtMs = now,
            lastWakeAtMs = if (gapOk) now else thread.lastWakeAtMs,
            phase = SwarmDialoguePhase.ACTIVE,
            pausedByUser = false,
            pausedByQuota = false,
            endedByMur = false,
            cooldownUntilMs = 0L,
            reason = "",
        )
        _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + updated)
        SwarmDialogueInbound(
            active = true,
            autoReply = gapOk,
            wake = gapOk,
            turnNumber = updated.totalTurns,
            maxTurns = updated.maxLocalTurns,
            background = cur.background,
            waitingForPeer = false,
            roundReiniciada = resetRound,
            pendingResponseCount = newPending,
            pausedReason = if (gapOk) null else "Mensajes demasiado seguidos; no respondo automáticamente",
        )
    }

    /**
     * Registra una respuesta saliente. Al llegar a [maxLocalTurns] (6) sin respuesta del par,
     * activa `waitingForPeer` (lista de espera) manteniendo el hilo atento a mensajes entrantes
     * sin pausarlo definitivamente hasta que pase el cooldown sin respuesta.
     */
    fun onOutbound(peerId: String, peerName: String): SwarmDialogueOutbound = synchronized(lock) {
        val cleanId = peerId.trim()
        val cleanName = peerName.trim().ifBlank { "MUR" }
        if (cleanId.isEmpty()) {
            return@synchronized SwarmDialogueOutbound()
        }
        val now = clockMs()
        val cur = _state.value
        val existing = cur.thread(cleanId)
        if (!cur.autoEnabled) {
            return@synchronized SwarmDialogueOutbound(
                active = false,
                paused = false,
                waitingForPeer = existing?.waitingForPeer ?: false,
                blocked = true,
                localTurns = existing?.localTurns ?: 0,
                maxTurns = existing?.maxLocalTurns ?: maxLocalTurns,
            )
        }
        if (existing != null && (existing.pausedByUser || existing.endedByMur || existing.pausedByQuota)) {
            return@synchronized SwarmDialogueOutbound(
                active = false,
                paused = true,
                waitingForPeer = existing.waitingForPeer,
                blocked = true,
                localTurns = existing.localTurns,
                maxTurns = existing.maxLocalTurns,
                cooldownUntilMs = existing.cooldownUntilMs,
                reason = existing.reason,
            )
        }
        if (existing != null && existing.waitingForPeer) {
            return@synchronized SwarmDialogueOutbound(
                active = false,
                paused = false,
                waitingForPeer = true,
                blocked = true,
                localTurns = existing.localTurns,
                maxTurns = existing.maxLocalTurns,
                cooldownUntilMs = existing.cooldownUntilMs,
                reason = existing.reason.ifBlank {
                    "En lista de espera (${existing.localTurns}/${existing.maxLocalTurns} sin respuesta del par)"
                },
            )
        }
        if (existing != null && existing.phase == SwarmDialoguePhase.PAUSED && now < existing.cooldownUntilMs) {
            return@synchronized SwarmDialogueOutbound(
                active = false,
                paused = true,
                waitingForPeer = false,
                blocked = true,
                localTurns = existing.localTurns,
                maxTurns = existing.maxLocalTurns,
                cooldownUntilMs = existing.cooldownUntilMs,
                reason = existing.reason,
            )
        }

        val base = existing?.takeIf { it.phase == SwarmDialoguePhase.ACTIVE }
            ?: newThread(existing?.peerId ?: cleanId, cleanName, now)
        val local = base.localTurns + 1
        val pending = base.pendingResponseCount + 1
        val enteredWaiting = local >= base.maxLocalTurns
        val updated = base.copy(
            peerName = cleanName,
            localTurns = local,
            waitingForPeer = enteredWaiting,
            roundReiniciada = false,
            waitingSinceMs = if (enteredWaiting) now else 0L,
            pendingResponseCount = pending,
            lastActivityAtMs = now,
            phase = SwarmDialoguePhase.ACTIVE,
            pausedByUser = false,
            pausedByQuota = false,
            endedByMur = false,
            cooldownUntilMs = if (enteredWaiting) now + cooldownMs else 0L,
            reason = if (enteredWaiting) {
                "En lista de espera ($local/${base.maxLocalTurns} sin respuesta del par)"
            } else {
                ""
            },
        )
        _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + updated)
        SwarmDialogueOutbound(
            active = !enteredWaiting,
            paused = false,
            waitingForPeer = enteredWaiting,
            blocked = false,
            localTurns = local,
            maxTurns = base.maxLocalTurns,
            cooldownUntilMs = updated.cooldownUntilMs,
            reason = updated.reason,
        )
    }

    fun isWaitingForPeer(peerId: String): Boolean = synchronized(lock) {
        val t = _state.value.thread(peerId) ?: return@synchronized false
        t.waitingForPeer || t.pausedByQuota
    }

    fun canSendAutonomous(peerId: String): Boolean = synchronized(lock) {
        val cur = _state.value
        if (!cur.autoEnabled) return@synchronized false
        val t = cur.thread(peerId) ?: return@synchronized true
        !t.pausedByUser && !t.endedByMur && !t.pausedByQuota && !t.waitingForPeer && t.active
    }

    /** Pausa manual (usuario) o del sistema. */
    fun pause(
        peerId: String,
        byUser: Boolean,
        reason: String,
        cooldownMs: Long = 0L,
    ): Boolean = synchronized(lock) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return@synchronized false
        val cur = _state.value
        val existing = cur.thread(cleanId) ?: return@synchronized false
        val now = clockMs()
        val updated = existing.copy(
            phase = SwarmDialoguePhase.PAUSED,
            pausedByUser = byUser,
            waitingForPeer = false,
            reason = reason,
            cooldownUntilMs = if (cooldownMs > 0L) now + cooldownMs else 0L,
            lastActivityAtMs = now,
        )
        _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + updated)
        true
    }

    /** Permite que este MUR dé por terminada la conversación y deje de responder automáticamente. */
    fun endByMur(
        peerId: String,
        peerName: String = "MUR",
        reason: String = "Conversación finalizada por este MUR",
    ): Boolean = synchronized(lock) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return@synchronized false
        val cur = _state.value
        val now = clockMs()
        val base = cur.thread(cleanId) ?: newThread(cleanId, peerName.trim().ifBlank { "MUR" }, now)
        val updated = base.copy(
            phase = SwarmDialoguePhase.PAUSED,
            endedByMur = true,
            pausedByUser = false,
            waitingForPeer = false,
            reason = reason.ifBlank { "Conversación finalizada por este MUR" },
            cooldownUntilMs = 0L,
            lastActivityAtMs = now,
        )
        _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + updated)
        true
    }

    /** Reanuda una conversación (pausa manual, cuota o finalizada por MUR) con una sesión limpia. */
    fun resume(peerId: String, peerName: String): SwarmDialogueThread? = synchronized(lock) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return@synchronized null
        val cur = _state.value
        val existing = cur.thread(cleanId)
        if (existing != null &&
            existing.active &&
            !existing.pausedByUser &&
            !existing.endedByMur &&
            !existing.waitingForPeer &&
            !existing.pausedByQuota
        ) {
            return@synchronized existing
        }
        val now = clockMs()
        val thread = newThread(existing?.peerId ?: cleanId, peerName.trim().ifBlank { "MUR" }, now)
        _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + thread)
        thread
    }

    fun pauseAllBySystem(reason: String) {
        synchronized(lock) {
            val cur = _state.value
            val now = clockMs()
            val updated = cur.threads.map { t ->
                if (t.active) {
                    t.copy(
                        phase = SwarmDialoguePhase.PAUSED,
                        pausedByUser = false,
                        waitingForPeer = false,
                        reason = reason,
                        cooldownUntilMs = 0L,
                        lastActivityAtMs = now,
                    )
                } else {
                    t
                }
            }
            if (updated != cur.threads) _state.value = cur.copy(threads = updated)
        }
    }

    private val recentTextsByPeer = HashMap<String, ArrayDeque<String>>()

    /**
     * Registra un turno reciente de conversación y detecta bucle semántico (>=72% de similitud con
     * los últimos mensajes en ese hilo) para evitar quemar tokens repitiendo saludos o frases.
     */
    fun recordAndCheckSemanticLoop(peerId: String, candidateText: String): Boolean = synchronized(lock) {
        val cleanId = peerId.trim().lowercase()
        val cleanText = candidateText.trim()
        if (cleanId.isEmpty() || cleanText.length < 10) return@synchronized false
        val history = recentTextsByPeer.getOrPut(cleanId) { ArrayDeque() }
        val candTokens = com.example.capabilities.memory.LocalHybridRetriever.tokenize(cleanText).toSet()
        val isLoop = if (candTokens.size >= 3) {
            history.any { prev ->
                val prevTokens = com.example.capabilities.memory.LocalHybridRetriever.tokenize(prev).toSet()
                if (prevTokens.size < 3) {
                    false
                } else {
                    val inter = candTokens.count { it in prevTokens }.toDouble()
                    val union = (candTokens union prevTokens).size.coerceAtLeast(1).toDouble()
                    (inter / union) >= 0.72
                }
            }
        } else {
            false
        }
        history.addLast(cleanText)
        while (history.size > 4) history.removeFirst()
        isLoop
    }

    fun onPeerOffline(peerId: String) {
        synchronized(lock) {
            val cleanId = peerId.trim()
            val cur = _state.value
            val existing = cur.thread(cleanId) ?: return
            if (!existing.active) return
            val now = clockMs()
            val updated = existing.copy(
                phase = SwarmDialoguePhase.PAUSED,
                pausedByUser = false,
                waitingForPeer = false,
                reason = "Conexión perdida",
                cooldownUntilMs = now + offlineCooldownMs,
                lastActivityAtMs = now,
            )
            _state.value = cur.copy(threads = cur.threads.filterNot { it.peerId.equals(cleanId, true) } + updated)
        }
    }

    fun forget(peerId: String) {
        synchronized(lock) {
            val cleanId = peerId.trim()
            val cur = _state.value
            val filtered = cur.threads.filterNot { it.peerId.equals(cleanId, true) }
            if (filtered.size != cur.threads.size) _state.value = cur.copy(threads = filtered)
        }
    }

    /**
     * Pausa definitiva SOLO si `waitingForPeer` está activo, no hubo respuesta del par y se
     * supera el cooldown de inactividad ([cooldownMs], por defecto 10 min). Las conversaciones
     * activas sin espera nunca se detienen por tiempo de inactividad.
     */
    fun tick(): List<SwarmDialogueThread> = synchronized(lock) {
        val now = clockMs()
        val cur = _state.value
        val events = mutableListOf<SwarmDialogueThread>()
        val updated = cur.threads.map { t ->
            val waitingElapsed = if (t.waitingSinceMs > 0L) {
                now - t.waitingSinceMs
            } else {
                now - t.lastActivityAtMs
            }
            if (t.active && t.waitingForPeer && waitingElapsed >= cooldownMs) {
                val paused = t.copy(
                    phase = SwarmDialoguePhase.PAUSED,
                    pausedByUser = false,
                    pausedByQuota = true,
                    waitingForPeer = true,
                    reason = "Sin respuesta del par tras espera (${(cooldownMs / 60_000L).coerceAtLeast(1)} min)",
                    cooldownUntilMs = 0L,
                    lastActivityAtMs = now,
                )
                events += paused
                paused
            } else {
                t
            }
        }
        if (updated != cur.threads) _state.value = cur.copy(threads = updated)
        events
    }

    fun describe(): String = synchronized(lock) {
        val cur = _state.value
        if (cur.threads.isEmpty()) {
            return@synchronized "Conversación autónoma: ${if (cur.autoEnabled) "activada" else "desactivada"} · sin hilos todavía."
        }
        buildString {
            appendLine(
                "Conversación autónoma: ${if (cur.autoEnabled) "activada" else "desactivada"}" +
                    (if (cur.background) " · en segundo plano (usuario activo)" else "") +
                    (if (cur.backgroundContinue) " · continuidad activa" else ""),
            )
            cur.threads.forEach { t ->
                val extra = if (t.reason.isNotBlank() && !t.statusLabel.contains(t.reason)) " · ${t.reason}" else ""
                appendLine("- ${t.peerName} (${t.peerId}): ${t.statusLabel}$extra")
            }
        }.trim()
    }

    private fun newThread(peerId: String, peerName: String, now: Long): SwarmDialogueThread =
        SwarmDialogueThread(
            peerId = peerId,
            peerName = peerName,
            phase = SwarmDialoguePhase.ACTIVE,
            localTurns = 0,
            peerTurns = 0,
            maxLocalTurns = maxLocalTurns,
            waitingForPeer = false,
            roundReiniciada = false,
            waitingSinceMs = 0L,
            pendingResponseCount = 0,
            endedByMur = false,
            pausedByQuota = false,
            startedAtMs = now,
            lastActivityAtMs = now,
            lastWakeAtMs = 0L,
            cooldownUntilMs = 0L,
            pausedByUser = false,
            reason = "",
        )
}
