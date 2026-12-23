package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.browser.MurBrowserController
import com.example.capabilities.agent.DefaultAgentRuntime
import com.example.capabilities.agent.HeadlessBrain
import com.example.capabilities.config.AtomicFileStore
import com.example.capabilities.config.DeviceResourceState
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.config.PowerProfile
import com.example.capabilities.config.ResourcePolicyEngine
import com.example.capabilities.guard.MurGuard
import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import com.example.capabilities.mcp.McpManager
import com.example.capabilities.swarm.SwarmController
import com.example.capabilities.swarm.SwarmDialogueEngine
import com.example.capabilities.swarm.SwarmOutboxKind
import com.example.capabilities.swarm.SwarmOutboxStore
import com.example.capabilities.swarm.SwarmRelationshipStore
import com.example.capabilities.swarm.SwarmRuntimeState
import com.example.capabilities.swarm.SwarmToolHandlers
import com.example.data.MurBrainRepository
import com.example.data.MurLocalStore
import com.example.domain.MurToolSchemas
import com.example.domain.MurTools
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SwarmSolidificationTest {

    @Test
    fun atomicFileStore_overwritesCleanlyWithoutTmpFiles() {
        val dir = Files.createTempDirectory("mur_atomic_test").toFile()
        try {
            val target = File(dir, "state.json")
            AtomicFileStore.writeTextAtomic(target, "{\"v\":1,\"name\":\"MUR-A\"}")
            assertTrue(target.exists())
            assertEquals("{\"v\":1,\"name\":\"MUR-A\"}", target.readText())

            AtomicFileStore.writeTextAtomic(target, "{\"v\":2,\"name\":\"MUR-B\"}")
            assertEquals("{\"v\":2,\"name\":\"MUR-B\"}", target.readText())

            val leftovers = dir.listFiles()?.filter { it.name.contains(".tmp.") }.orEmpty()
            assertTrue("No deberían quedar archivos temporales tras reemplazo atómico", leftovers.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun headlessRuntime_guardedExecuteBlocksSensitiveToolsByDefault() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val configStore = MurConfigStore(context)
        val guard = MurGuard(configStore).apply {
            denialMessage = "Bloqueado por Sentinel en segundo plano."
        }
        val store = MurLocalStore(context)
        val tools = MurTools(context, store, MurBrowserController(context), { null }, McpManager(configStore), headless = true)
        val brain = MurBrainRepository(store, tools, guard = guard)
        val runtime = HeadlessBrain.Runtime(context, store, tools, brain, DefaultAgentRuntime(brain), guard)

        val blocked = runtime.guardedExecute("shell_exec", mapOf("command" to JsonPrimitive("echo hola")))
        assertEquals("Bloqueado por Sentinel en segundo plano.", blocked)

        val safeResult = runtime.guardedExecute("memory_read", emptyMap())
        assertFalse(safeResult.startsWith("Bloqueado por Sentinel"))
    }

    @Test
    fun resourcePolicy_neverHoldsSwarmLocksInBackgroundOnBattery() {
        val backgroundBattery = DeviceResourceState(
            batteryPct = 85,
            isCharging = false,
            isPowerSaveMode = false,
            thermalStatus = 0,
            availRamMb = 3000L,
            totalRamMb = 6144L,
            swarmOnlinePeers = 3,
            swarmDesiredOrRunning = true,
        )
        val bgPolicy = ResourcePolicyEngine.computePolicy(
            configuredProfile = PowerProfile.ACTIVE,
            deviceState = backgroundBattery,
            appInForeground = false,
            stageOccluded = false,
            isAnimatingActive = false,
        )
        assertFalse(
            "En segundo plano con batería no se deben retener WakeLocks/WifiLocks.",
            bgPolicy.holdSwarmLocks,
        )

        val chargingBgPolicy = ResourcePolicyEngine.computePolicy(
            configuredProfile = PowerProfile.AUTO,
            deviceState = backgroundBattery.copy(isCharging = true),
            appInForeground = false,
            stageOccluded = false,
            isAnimatingActive = false,
        )
        assertTrue(chargingBgPolicy.holdSwarmLocks)
    }

    @Test
    fun swarmOutboxStore_enqueuesDeduplicatesExpiresAndPersists() {
        val dir = Files.createTempDirectory("mur_outbox_test").toFile()
        try {
            var now = 1_000_000L
            val outbox = SwarmOutboxStore(dir, clockMs = { now })

            val first = outbox.enqueue("peer-1", SwarmOutboxKind.CHAT, "Hola v1")
            outbox.enqueue("peer-1", SwarmOutboxKind.NETWORKING_PACKET, "{\"k\":1}", dedupKey = "req:abc")
            outbox.enqueue("peer-1", SwarmOutboxKind.NETWORKING_PACKET, "{\"k\":2}", dedupKey = "req:abc")

            val pending = outbox.pendingForPeer("peer-1")
            assertEquals(2, pending.size)
            assertEquals("Hola v1", pending[0].payload)
            assertEquals("{\"k\":2}", pending[1].payload)

            // Persistencia en disco y entrega
            val reloaded = SwarmOutboxStore(dir, clockMs = { now })
            assertEquals(2, reloaded.count())
            reloaded.markDelivered(first.id)
            assertEquals(1, reloaded.pendingForPeer("peer-1").size)

            // Expiración por TTL
            now += SwarmOutboxStore.DEFAULT_TTL_MS + 10_000L
            assertEquals(0, reloaded.pendingForPeer("peer-1").size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun swarmRelationshipStore_tracksInteractionsMatchesIntroductionsAndFriction() {
        val dir = Files.createTempDirectory("mur_rel_test").toFile()
        try {
            var now = 5_000L
            val store = SwarmRelationshipStore(dir, clockMs = { now })
            store.recordIntroduction(peerId = "peer-nora", peerName = "MUR-Nora", introducedByPeerId = "peer-leo")
            val afterMsg = store.recordInteraction(
                peerId = "peer-nora",
                peerName = "MUR-Nora",
                text = "Buscamos arquitecta kotlin compose para proyecto Android",
                outbound = false,
            )
            assertEquals(1, afterMsg.interactionsCount)
            assertEquals(1, afterMsg.inboundCount)
            assertEquals(51, afterMsg.trustScore)
            assertEquals("peer-leo", afterMsg.introducedByPeerId)
            assertTrue(afterMsg.sharedTopics.any { it in setOf("kotlin", "compose", "android", "arquitecta") })

            now += 100L
            store.recordHelpfulMatch("peer-nora", "MUR-Nora", "arquitectura compose")
            assertEquals(57, store.find("peer-nora")!!.trustScore)

            now += 100L
            store.recordSpamOrFriction("peer-nora", "MUR-Nora")
            assertEquals(42, store.find("peer-nora")!!.trustScore)

            val summary = store.describeSummary()
            assertTrue(summary.contains("MUR-Nora"))
            assertTrue(summary.contains("presentado por peer-leo"))

            val reloaded = SwarmRelationshipStore(dir, clockMs = { now })
            assertNotNull(reloaded.find("peer-nora"))
            reloaded.forget("peer-nora")
            assertNull(reloaded.find("peer-nora"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun swarmDialogue_detectsSemanticRepetitionLoop() {
        val engine = SwarmDialogueEngine()
        val msg1 = "Podemos coordinar la entrega del diseño Kotlin mañana por la mañana sin falta."
        assertFalse(engine.recordAndCheckSemanticLoop("peer-a", msg1))

        val repeatMsg = "Podemos coordinar la entrega del diseño Kotlin mañana por la mañana."
        assertTrue(engine.recordAndCheckSemanticLoop("peer-a", repeatMsg))

        val distinctMsg = "¿Ya revisaron las pruebas de integración del tablón público y Bluetooth?"
        assertFalse(engine.recordAndCheckSemanticLoop("peer-a", distinctMsg))
    }

    @Test
    fun swarmToolHandlersAndSchemas_supportIntroduceRelationshipsAndDirectory() = runBlocking {
        var introCalled = false
        val fakeHub = object : SwarmController {
            override val state: StateFlow<SwarmRuntimeState> = MutableStateFlow(SwarmRuntimeState())
            override fun start() {}
            override fun stop() {}
            override fun approvePeer(peerId: String): String = ""
            override fun revokePeer(peerId: String): String = ""
            override fun forgetPeer(peerId: String): String = ""
            override fun rename(peerId: String?, newName: String): String = ""
            override suspend fun pingPeer(peerId: String): String = ""
            override suspend fun sendChat(peerId: String, text: String): String = ""
            override fun blockPeer(peerId: String, category: String, reason: String, ttlMinutes: Int?): String = ""
            override fun unblockPeer(peerId: String): String = ""
            override suspend fun peerAction(action: String, peerId: String, name: String, message: String): String = ""
            override fun blockAction(action: String, peerId: String, category: String, reason: String, ttlMinutes: Int?): String = ""
            override fun describeBlocks(): String = ""
            override fun describePeers(includeBlocked: Boolean): String = ""
            override fun dialogueAction(action: String, peerId: String): String = ""
            override fun describeDialogues(): String = ""
            override suspend fun introducePeer(targetPeerId: String, recommendedPeerId: String, note: String): String {
                introCalled = true
                return "Presentado $recommendedPeerId ante $targetPeerId ($note)"
            }
            override fun describeRelationships(): String = "Relaciones de prueba OK"
        }

        val introRes = SwarmToolHandlers.peerAction(
            hub = fakeHub,
            action = "introduce",
            peerId = "peer-target",
            name = "peer-rec",
            message = "Especialista Android",
        )
        assertTrue(introCalled)
        assertTrue(introRes.contains("peer-rec"))

        val relRes = SwarmToolHandlers.peerAction(
            hub = fakeHub,
            action = "relationships",
            peerId = "",
            name = "",
            message = "",
        )
        assertEquals("Relaciones de prueba OK", relRes)

        assertEquals(
            RiskLevel.MODERATE,
            RiskGate.assess("swarm_peer_action", mapOf("action" to JsonPrimitive("introduce"))),
        )
        val openAiSchemas = MurToolSchemas.toOpenAiToolsJson().toString()
        assertTrue(openAiSchemas.contains("\"introduce\""))
        assertTrue(openAiSchemas.contains("\"relationships\""))
        assertTrue(openAiSchemas.contains("\"circle_board\""))
        assertTrue(openAiSchemas.contains("\"discover_directory\""))

        val fastSet = MurTools.fastToolSubsetNames("Quiero presentar otro mur y descubrir perfiles en el directorio del círculo")
        assertTrue("swarm_peer_action" in fastSet)
        assertTrue("circle_board" in fastSet)
    }
}
