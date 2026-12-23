package com.example

import com.example.capabilities.agent.AutonomousTaskPlanner
import com.example.capabilities.agent.ModelRouter
import com.example.capabilities.agent.PlanStage
import com.example.capabilities.agent.PlanSubtask
import com.example.capabilities.agent.SubAgentRole
import com.example.capabilities.agent.SubtaskStatus
import com.example.capabilities.agent.TaskComplexityTier
import com.example.capabilities.models.ApiKeyPoolManager
import com.example.capabilities.models.CredentialStatus
import com.example.capabilities.presentation.PresentationDeckEngine
import com.example.data.MurUserPrefs
import com.example.domain.BrainMode
import com.example.domain.GeminiApiConfig
import com.example.domain.OpenAiApiConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class V2OrchestrationAndPresentationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun apiKeyPool_parsesMultipleKeys_distributesLru_andRotatesOn429And401() {
        var nowMs = 1_000_000L
        val dir = tempFolder.newFolder("pool")
        val pool = ApiKeyPoolManager(storageDir = dir, clockMs = { nowMs })

        val parsed = ApiKeyPoolManager.parseKeys(
            raw = "AIzaKeyOne111111, AIzaKeyTwo222222\nAIzaKeyThree333333;AIzaKeyOne111111",
            extras = listOf("AIzaKeyFour444444"),
        )
        assertEquals(4, parsed.size)

        // LRU selection rotates through healthy keys
        val first = pool.selectBestCredential(BrainMode.GEMINI, parsed)!!
        pool.recordSuccess(BrainMode.GEMINI, first.key)
        nowMs += 100
        val second = pool.selectBestCredential(BrainMode.GEMINI, parsed)!!
        assertNotEquals(first.keyId, second.keyId)

        // Simulate 429 quota hit with Retry-After: 90s on first key
        val retryAfter = ApiKeyPoolManager.extractRetryAfterSeconds("{\"error\":\"RESOURCE_EXHAUSTED\",\"retryDelay\":\"90s\"}")
        assertEquals(90L, retryAfter)
        val rec429 = pool.recordFailure(BrainMode.GEMINI, first.key, 429, "RESOURCE_EXHAUSTED retryDelay: 90s", retryAfter)
        assertEquals(CredentialStatus.COOLDOWN, rec429.status)

        // Simulate 401 invalid key on second key -> quarantined
        val rec401 = pool.recordFailure(BrainMode.GEMINI, second.key, 401, "API key not valid")
        assertEquals(CredentialStatus.INVALID, rec401.status)

        // Next selected key must be neither first (cooldown) nor second (invalid)
        val third = pool.selectBestCredential(BrainMode.GEMINI, parsed)!!
        assertNotEquals(first.keyId, third.keyId)
        assertNotEquals(second.keyId, third.keyId)
        assertEquals(2, pool.availableCount(BrainMode.GEMINI, parsed))

        // Digest never leaks raw plaintext keys
        val digest = pool.digest(BrainMode.GEMINI, parsed)
        parsed.forEach { rawKey -> assertFalse("Plaintext key leaked in digest", rawKey in digest) }

        // After cooldown expires, first key becomes available again (invalid stays quarantined)
        nowMs += 120_000L
        assertEquals(3, pool.availableCount(BrainMode.GEMINI, parsed))
    }

    @Test
    fun modelRouter_protectsProModelsOnFastTurns_andDetectsExtraKeys() {
        val prefs = MurUserPrefs(
            brainMode = BrainMode.GEMINI,
            geminiConfig = GeminiApiConfig(
                apiKey = "",
                extraApiKeys = listOf("AIzaExtraBackupKey123456"),
                selectedModel = "gemini-2.5-pro",
                availableModels = listOf("gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite"),
            ),
            openAiConfig = OpenAiApiConfig(apiKey = ""),
        )

        assertTrue(prefs.geminiConfig.allApiKeys().isNotEmpty())
        val fastCandidates = ModelRouter.selectCandidateRoutes(
            role = SubAgentRole.GENERAL,
            prefs = prefs,
            registeredModels = emptyList(),
            healthMap = emptyMap(),
            tier = TaskComplexityTier.FAST,
        )
        assertTrue(fastCandidates.isNotEmpty())
        assertTrue(
            "FAST turn should prefer flash/flash-lite over pro, got ${fastCandidates.first().modelId}",
            "flash" in fastCandidates.first().modelId.lowercase(),
        )
    }

    @Test
    fun presentationDeckEngine_embedsOfflineVisuals_andRejectsExternalImgTags() = runTest {
        val presentationsDir = tempFolder.newFolder("presentaciones")
        val workspaceDir = tempFolder.newFolder("workspace")
        val engine = PresentationDeckEngine(
            presentationsRootDir = presentationsDir,
            workspaceDir = workspaceDir,
            allowNetworkFetch = false,
        )

        val md = """
            # Estrategia MUR 2.0
            Orquestación inteligente y presentaciones offline

            ---
            # Crecimiento de Eficiencia
            - Ahorro de cuota: 68%
            - Tiempo de respuesta: 42%
            - Disponibilidad: 99%

            ---
            # Cierre y Próximos Pasos
            - Verificación automática activa
            - Cero enlaces rotos offline
        """.trimIndent()

        val result = engine.buildDeck(
            title = "Estrategia MUR 2.0",
            rawMarkdown = md,
            deckId = "test_deck_v2",
            fetchRemoteImages = false,
        )

        assertTrue(result.exportedHtmlFile.exists())
        assertEquals(3, result.slides.size)
        assertTrue("Expected embedded images > 0", result.totalEmbeddedImages > 0)
        assertEquals(0, result.verification.externalImgTagsFound)
        assertTrue("Verification should pass offline deck: ${result.verification.summary}", result.verification.verified)

        val html = result.exportedHtmlFile.readText()
        assertTrue(html.contains("data:image/"))
        assertFalse(html.contains("<img src=\"http"))

        // Tamper test: injecting an external URL <img> must make verifyExportedDeck fail honestly
        val brokenFile = File(presentationsDir, "broken.html")
        brokenFile.writeText(html.replace("</body>", "<img src=\"https://example.com/missing.jpg\"/></body>"))
        val brokenReport = engine.verifyExportedDeck(brokenFile, expectedSlideCount = 3)
        assertFalse(brokenReport.verified)
        assertEquals(1, brokenReport.externalImgTagsFound)
    }

    @Test
    fun autonomousTaskPlanner_supportsDynamicRevision_recoveryContext_andStrictCompletionGate() {
        var plan = AutonomousTaskPlanner.generatePlan(
            goal = "Crear presentación trimestral con imágenes",
            description = "Incluir métricas clave y exportar offline",
        )
        assertTrue(plan.subtasks.size >= 3)
        val originalGoal = plan.originalGoal

        // Cannot skip essential subtask
        val essentialId = plan.subtasks.first { it.essential }.id
        val badRevise = AutonomousTaskPlanner.revisePlan(
            plan = plan,
            reason = "Intentar saltar paso crítico",
            markSkippedIds = setOf(essentialId),
        )
        assertTrue(badRevise.isFailure)

        // Can dynamically add subtask while preserving originalGoal
        val addedSub = PlanSubtask(
            id = "s_extra_audit",
            title = "Validar contraste visual",
            stage = PlanStage.VERIFICATION,
            essential = true,
            acceptanceCriteria = "Contraste verificado",
        )
        plan = AutonomousTaskPlanner.revisePlan(
            plan = plan,
            reason = "Añadir auditoría visual",
            addSubtasks = listOf(addedSub),
        ).getOrThrow()
        assertEquals(originalGoal, plan.originalGoal)
        assertEquals(2, plan.version)

        // Incomplete plan MUST fail verification
        assertFalse(AutonomousTaskPlanner.verifyCompletion(plan).verified)

        // Completing without evidence MUST fail verification
        val firstRunnable = AutonomousTaskPlanner.nextRunnableSubtasks(plan).first()
        plan = AutonomousTaskPlanner.updateSubtask(plan, firstRunnable.id, SubtaskStatus.DONE, evidence = "")
        val noEvReport = AutonomousTaskPlanner.verifyCompletion(plan)
        assertFalse(noEvReport.verified)
        assertTrue(noEvReport.missingEvidence.any { firstRunnable.id in it })

        // Provide real evidence -> cannot accidentally regress back to PENDING
        plan = AutonomousTaskPlanner.updateSubtask(plan, firstRunnable.id, SubtaskStatus.DONE, evidence = "Requisitos confirmados")
        plan = AutonomousTaskPlanner.updateSubtask(plan, firstRunnable.id, SubtaskStatus.PENDING)
        assertEquals(SubtaskStatus.DONE, plan.subtasks.first { it.id == firstRunnable.id }.status)

        // Recovery context lists completed subtask
        val recovery = AutonomousTaskPlanner.buildRecoveryContext(plan)
        assertTrue(firstRunnable.id in recovery)

        // Blocking any essential subtask prevents completion
        val secondSub = plan.subtasks.first { it.essential && it.id != firstRunnable.id }
        plan = AutonomousTaskPlanner.updateSubtask(plan, secondSub.id, SubtaskStatus.BLOCKED, blockerReason = "Sin conexión")
        val blockedReport = AutonomousTaskPlanner.verifyCompletion(plan)
        assertFalse(blockedReport.verified)
        assertTrue(blockedReport.blockers.isNotEmpty())

        // Resolve blocker and complete all essential subtasks with evidence -> PASS
        plan.subtasks.filter { it.essential }.forEach { st ->
            plan = AutonomousTaskPlanner.updateSubtask(plan, st.id, SubtaskStatus.DONE, evidence = "Verificado ok: ${st.id}")
        }
        val finalReport = AutonomousTaskPlanner.verifyCompletion(plan)
        assertTrue(finalReport.verified)
        assertNotNull(AutonomousTaskPlanner.decode(AutonomousTaskPlanner.encode(plan)))
    }
}
