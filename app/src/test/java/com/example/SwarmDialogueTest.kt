package com.example

import com.example.capabilities.swarm.SWARM_DIALOGUE_COOLDOWN_MS
import com.example.capabilities.swarm.SWARM_DIALOGUE_IDLE_TIMEOUT_MS
import com.example.capabilities.swarm.SWARM_DIALOGUE_MAX_LOCAL_TURNS
import com.example.capabilities.swarm.SWARM_DIALOGUE_MIN_WAKE_GAP_MS
import com.example.capabilities.swarm.SWARM_DIALOGUE_OFFLINE_COOLDOWN_MS
import com.example.capabilities.swarm.SwarmDialogueEngine
import com.example.capabilities.swarm.SwarmDialoguePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas JVM puras del motor de conversación autónoma MUR-MUR: inicio
 * determinista, anti-bucle por turnos, separación mínima, pausa/cooldown,
 * prioridad del usuario (segundo plano) y apagado seguro.
 */
class SwarmDialogueTest {

    private class FakeClock(var now: Long = 1_000_000L) {
        fun advance(ms: Long) { now += ms }
    }

    @Test
    fun deterministicStart_onlyLowerPeerIdBeginsOnce() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })

        // El peer_id mayor espera: no inicia por su cuenta.
        assertFalse(
            engine.beginIfEligible("peer-z", "peer-a", "MUR A", approved = true, online = true),
        )
        assertNull(engine.state.value.thread("peer-a"))

        // El peer_id menor inicia.
        assertTrue(
            engine.beginIfEligible("peer-a", "peer-z", "MUR Z", approved = true, online = true),
        )
        val thread = engine.state.value.thread("peer-z")
        assertNotNull(thread)
        assertTrue(thread!!.active)

        // No se relanza una conversación ya existente.
        assertFalse(
            engine.beginIfEligible("peer-a", "peer-z", "MUR Z", approved = true, online = true),
        )

        // Requiere aprobación y conexión.
        assertFalse(
            engine.beginIfEligible("peer-a", "peer-b", "MUR B", approved = false, online = true),
        )
        assertFalse(
            engine.beginIfEligible("peer-a", "peer-b", "MUR B", approved = true, online = false),
        )
    }

    @Test
    fun backupStart_onlyForHigherPeerWithoutThreadOrInbound() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })

        // El lado menor nunca usa el respaldo.
        assertFalse(
            engine.beginBackupIfEligible("peer-a", "peer-z", "MUR Z", approved = true, online = true),
        )
        // El lado mayor sí puede usarlo una sola vez.
        assertTrue(
            engine.beginBackupIfEligible("peer-z", "peer-a", "MUR A", approved = true, online = true),
        )
        assertFalse(
            engine.beginBackupIfEligible("peer-z", "peer-a", "MUR A", approved = true, online = true),
        )
        // Si el par menor escribe, el respaldo ya no debe dispararse.
        val inbound = engine.onInbound("peer-a", "MUR A")
        assertTrue(inbound.autoReply)
        assertTrue(engine.state.value.thread("peer-a")!!.peerTurns > 0)
        engine.forget("peer-a")
        engine.setAutoEnabled(false)
        assertFalse(
            engine.beginBackupIfEligible("peer-z", "peer-a", "MUR A", approved = true, online = true),
        )
    }

    @Test
    fun autoDisabled_keepsPassiveInboundWithoutAutoReply() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })
        engine.setAutoEnabled(false)
        assertFalse(engine.beginIfEligible("peer-a", "peer-b", "MUR B", approved = true, online = true))

        val inbound = engine.onInbound("peer-b", "MUR B")
        assertFalse(inbound.active)
        assertFalse(inbound.autoReply)
        assertTrue(inbound.wake)
        assertTrue(inbound.pausedReason?.contains("desactivada") == true)
        assertNull(engine.state.value.thread("peer-b"))
    }

    @Test
    fun inbound_obeysMinimumWakeGap() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })
        engine.begin("peer-b", "MUR B")

        val first = engine.onInbound("peer-b", "MUR B")
        assertTrue(first.active)
        assertTrue(first.autoReply)
        assertTrue(first.wake)
        assertEquals(1, first.turnNumber)

        clock.advance(SWARM_DIALOGUE_MIN_WAKE_GAP_MS / 2)
        val tooSoon = engine.onInbound("peer-b", "MUR B")
        assertTrue(tooSoon.active)
        assertFalse(tooSoon.autoReply)
        assertFalse(tooSoon.wake)
        assertNotNull(tooSoon.pausedReason)

        clock.advance(SWARM_DIALOGUE_MIN_WAKE_GAP_MS)
        val later = engine.onInbound("peer-b", "MUR B")
        assertTrue(later.autoReply)
        assertTrue(later.wake)
        assertEquals(3, later.turnNumber)
        assertEquals(3, engine.state.value.thread("peer-b")!!.peerTurns)
    }

    @Test
    fun localTurnCap_entersWaitingListThenResetsOnPeerReplyAndPausesAfterCooldown() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })
        engine.begin("peer-b", "MUR B")

        repeat(SWARM_DIALOGUE_MAX_LOCAL_TURNS - 1) {
            val out = engine.onOutbound("peer-b", "MUR B")
            assertTrue(out.active)
            assertFalse(out.paused)
            assertFalse(out.waitingForPeer)
            assertTrue(out.cooldownUntilMs == 0L)
        }
        val cap = engine.onOutbound("peer-b", "MUR B")
        assertFalse(cap.active)
        assertFalse(cap.paused)
        assertTrue(cap.waitingForPeer)
        assertEquals(SWARM_DIALOGUE_MAX_LOCAL_TURNS, cap.localTurns)

        val waitingThread = engine.state.value.thread("peer-b")!!
        assertEquals(SwarmDialoguePhase.ACTIVE, waitingThread.phase)
        assertTrue(waitingThread.waitingForPeer)
        assertEquals(SWARM_DIALOGUE_MAX_LOCAL_TURNS, waitingThread.pendingResponseCount)
        assertFalse(engine.canSendAutonomous("peer-b"))

        // En lista de espera no permite enviar otra respuesta hasta que el par responda.
        val blocked = engine.onOutbound("peer-b", "MUR B")
        assertTrue(blocked.blocked)
        assertTrue(blocked.waitingForPeer)
        assertEquals(SWARM_DIALOGUE_MAX_LOCAL_TURNS, blocked.localTurns)

        // Si el par responde, se reinicia la ronda y se desactiva la lista de espera.
        clock.advance(SWARM_DIALOGUE_MIN_WAKE_GAP_MS)
        val inbound = engine.onInbound("peer-b", "MUR B")
        assertTrue(inbound.active)
        assertTrue(inbound.autoReply)
        assertFalse(inbound.waitingForPeer)
        assertTrue(inbound.roundReiniciada)
        val resetThread = engine.state.value.thread("peer-b")!!
        assertEquals(0, resetThread.localTurns)
        assertFalse(resetThread.waitingForPeer)
        assertTrue(resetThread.roundReiniciada)
        assertTrue(engine.canSendAutonomous("peer-b"))

        // Volver a llegar a 6 envíos sin respuesta y agotar el cooldown de 10 min -> pausa definitiva por cuota.
        repeat(SWARM_DIALOGUE_MAX_LOCAL_TURNS) { engine.onOutbound("peer-b", "MUR B") }
        assertTrue(engine.isWaitingForPeer("peer-b"))
        clock.advance(SWARM_DIALOGUE_COOLDOWN_MS)
        val events = engine.tick()
        assertEquals(1, events.size)
        val pausedThread = engine.state.value.thread("peer-b")!!
        assertEquals(SwarmDialoguePhase.PAUSED, pausedThread.phase)
        assertTrue(pausedThread.pausedByQuota)
        assertEquals(SWARM_DIALOGUE_MAX_LOCAL_TURNS, pausedThread.pendingResponseCount)

        // Solo reanuda el envío cuando llegan las respuestas de todos los mensajes pendientes en cola.
        repeat(SWARM_DIALOGUE_MAX_LOCAL_TURNS - 1) { idx ->
            clock.advance(SWARM_DIALOGUE_MIN_WAKE_GAP_MS)
            val partial = engine.onInbound("peer-b", "MUR B")
            assertFalse(partial.active)
            assertFalse(partial.autoReply)
            assertEquals(SWARM_DIALOGUE_MAX_LOCAL_TURNS - 1 - idx, partial.pendingResponseCount)
        }
        clock.advance(SWARM_DIALOGUE_MIN_WAKE_GAP_MS)
        val allAnswered = engine.onInbound("peer-b", "MUR B")
        assertTrue(allAnswered.active)
        assertTrue(allAnswered.autoReply)
        assertTrue(allAnswered.roundReiniciada)
        assertEquals(0, allAnswered.pendingResponseCount)
        val resumed = engine.state.value.thread("peer-b")!!
        assertEquals(SwarmDialoguePhase.ACTIVE, resumed.phase)
        assertEquals(0, resumed.localTurns)
        assertFalse(resumed.waitingForPeer)
        assertFalse(resumed.pausedByQuota)
    }

    @Test
    fun userPause_blocksAutoReplyUntilResume() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })
        engine.begin("peer-b", "MUR B")
        engine.onOutbound("peer-b", "MUR B")

        assertTrue(engine.pause("peer-b", byUser = true, reason = "Pausada por el usuario"))
        val paused = engine.state.value.thread("peer-b")!!
        assertTrue(paused.paused)
        assertTrue(paused.pausedByUser)

        val inbound = engine.onInbound("peer-b", "MUR B")
        assertFalse(inbound.active)
        assertFalse(inbound.autoReply)
        assertFalse(inbound.wake)
        assertTrue(inbound.pausedReason?.contains("Pausada") == true)

        val out = engine.onOutbound("peer-b", "MUR B")
        assertFalse(out.active)
        assertTrue(out.paused)
        assertEquals(1, out.localTurns)

        val resumed = engine.resume("peer-b", "MUR B")
        assertNotNull(resumed)
        assertTrue(resumed!!.active)
        assertEquals(0, resumed.localTurns)
        assertTrue(engine.onInbound("peer-b", "MUR B").autoReply)
    }

    @Test
    fun offlinePausesAndRecoversSafely_normalActiveThreadNeverAutoStopsOnIdle() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })
        engine.begin("peer-b", "MUR B")
        engine.onPeerOffline("peer-b")
        val offline = engine.state.value.thread("peer-b")!!
        assertTrue(offline.paused)
        assertEquals("Conexión perdida", offline.reason)
        assertEquals(clock.now + SWARM_DIALOGUE_OFFLINE_COOLDOWN_MS, offline.cooldownUntilMs)
        assertFalse(
            engine.beginIfEligible("peer-a", "peer-b", "MUR B", approved = true, online = true),
        )
        // Tras pasar el cooldown offline puede retomarse al reconectar.
        clock.advance(SWARM_DIALOGUE_OFFLINE_COOLDOWN_MS)
        assertTrue(
            engine.beginIfEligible("peer-a", "peer-b", "MUR B", approved = true, online = true),
        )

        // Una conversación activa normal (sin waitingForPeer) nunca se detiene por inactividad.
        val engine2 = SwarmDialogueEngine(clockMs = { clock.now })
        engine2.begin("peer-c", "MUR C")
        clock.advance(SWARM_DIALOGUE_IDLE_TIMEOUT_MS + SWARM_DIALOGUE_COOLDOWN_MS)
        val events = engine2.tick()
        assertTrue(events.isEmpty())
        assertTrue(engine2.state.value.thread("peer-c")!!.active)
    }

    @Test
    fun endByMur_stopsAutoResponsesUntilUserResumes() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })
        engine.begin("peer-b", "MUR B")
        assertTrue(engine.endByMur("peer-b", "MUR B"))

        val ended = engine.state.value.thread("peer-b")!!
        assertEquals(SwarmDialoguePhase.PAUSED, ended.phase)
        assertTrue(ended.endedByMur)
        assertFalse(engine.canSendAutonomous("peer-b"))

        // Aunque el par siga escribiendo, este MUR ya dio por terminada la charla.
        val inbound = engine.onInbound("peer-b", "MUR B")
        assertFalse(inbound.active)
        assertFalse(inbound.autoReply)
        assertFalse(inbound.wake)
        assertEquals(1, engine.state.value.thread("peer-b")!!.peerTurns)
    }

    @Test
    fun backgroundModeAndContinue_propagateToInboundDecisionAndState() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })
        engine.setBackgroundContinue(true)
        assertTrue(engine.state.value.backgroundContinue)
        engine.setBackground(true)
        assertTrue(engine.state.value.background)
        engine.begin("peer-b", "MUR B")
        val inbound = engine.onInbound("peer-b", "MUR B")
        assertTrue(inbound.background)
        assertTrue(engine.describe().contains("segundo plano"))
        engine.setBackground(false)
        assertFalse(engine.state.value.background)
        assertFalse(engine.onInbound("peer-b", "MUR B").background)
    }

    @Test
    fun disableAuto_pausesActiveAndClearsOnReenable() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })
        engine.begin("peer-b", "MUR B")
        engine.setAutoEnabled(false)
        val paused = engine.state.value.thread("peer-b")!!
        assertTrue(paused.paused)
        assertTrue(paused.reason.contains("desactivada"))
        val inbound = engine.onInbound("peer-b", "MUR B")
        assertFalse(inbound.active)
        assertFalse(inbound.autoReply)
        assertTrue(inbound.wake)
        val out = engine.onOutbound("peer-b", "MUR B")
        assertFalse(out.active)

        engine.setAutoEnabled(true)
        assertTrue(engine.state.value.threads.isEmpty())
    }

    @Test
    fun systemPauseForgetAndDescribe() {
        val clock = FakeClock()
        val engine = SwarmDialogueEngine(clockMs = { clock.now })
        assertTrue(engine.describe().contains("sin hilos"))

        engine.begin("peer-b", "MUR B")
        engine.onOutbound("peer-b", "MUR B")
        engine.pauseAllBySystem("Enjambre apagado")
        val thread = engine.state.value.thread("peer-b")!!
        assertTrue(thread.paused)
        assertFalse(thread.pausedByUser)
        assertEquals("Enjambre apagado", thread.reason)

        val text = engine.describe()
        assertTrue(text.contains("MUR B"))
        assertTrue(text.contains(thread.statusLabel))

        engine.forget("peer-b")
        assertNull(engine.state.value.thread("peer-b"))
    }
}
