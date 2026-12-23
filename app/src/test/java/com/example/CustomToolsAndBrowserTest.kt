package com.example

import com.example.capabilities.agent.ComplexityClassifier
import com.example.capabilities.agent.SubAgentRole
import com.example.capabilities.config.MurMemoryManager
import com.example.capabilities.pc.PcWorkspace
import com.example.capabilities.tools.CustomToolExecutor
import com.example.capabilities.tools.CustomToolKind
import com.example.capabilities.tools.CustomToolParam
import com.example.capabilities.tools.CustomToolRegistry
import com.example.capabilities.tools.CustomToolSpec
import com.example.capabilities.tools.CustomToolStep
import com.example.capabilities.tools.TaskRepetitionTracker
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class CustomToolsAndBrowserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var registry: CustomToolRegistry
    private lateinit var repetitionTracker: TaskRepetitionTracker
    private lateinit var workspaceDir: File

    @Before
    fun setUp() {
        val rootDir = tempFolder.newFolder("data")
        workspaceDir = tempFolder.newFolder("workspace")
        registry = CustomToolRegistry(rootDir)
        repetitionTracker = TaskRepetitionTracker(rootDir)
    }

    @Test
    fun testCustomToolRegistryLifecycle() {
        val tool = CustomToolSpec(
            name = "custom_quick_weather",
            description = "Consulta rápida del clima para una ciudad",
            kind = CustomToolKind.PIPELINE,
            params = listOf(
                CustomToolParam(
                    name = "city",
                    type = "string",
                    description = "Nombre de la ciudad",
                    required = true,
                )
            ),
            pipelineSteps = listOf(
                CustomToolStep(
                    tool = "web_search",
                    argsJson = "{\"query\":\"clima actual en {city}\"}",
                )
            ),
            autoCreated = false,
        )

        val createResult = registry.createOrUpdate(tool)
        assertTrue("Tool should be registered successfully", createResult.isSuccess)

        val list = registry.list()
        assertEquals(1, list.size)
        assertEquals("custom_quick_weather", list[0].name)
        assertFalse(list[0].autoCreated)

        val fetched = registry.find("custom_quick_weather")
        assertNotNull(fetched)
        assertEquals("Consulta rápida del clima para una ciudad", fetched?.description)

        // Delete tool
        val deleted = registry.delete("custom_quick_weather")
        assertTrue("Tool should be deleted", deleted)
        assertEquals(0, registry.list().size)
    }

    @Test
    fun testTaskRepetitionTrackerAutonomousCreation() {
        val request = "resume el correo de juan"
        val tools = listOf("web_fetch", "email_action")

        // Turn 1
        val opp1 = repetitionTracker.recordUserWorkflow(request, tools, registry.list())
        assertEquals(null, opp1)

        // Turn 2
        val opp2 = repetitionTracker.recordUserWorkflow(request, tools, registry.list())
        assertEquals(null, opp2)

        // Turn 3 - Autonomous opportunity triggered (count >= 3)
        val opp3 = repetitionTracker.recordUserWorkflow(request, tools, registry.list())
        assertNotNull("Should trigger opportunity on 3 repetitions", opp3)
        assertEquals(3, opp3!!.count)

        // Synthesize autonomous tool from opportunity
        val autoTool = CustomToolSpec(
            name = opp3.suggestedName,
            description = "Automatización autónoma para ${opp3.sampleGoal}",
            kind = CustomToolKind.PIPELINE,
            pipelineSteps = opp3.toolsSequence.map { CustomToolStep(tool = it) },
            autoCreated = true,
            sourcePattern = opp3.intentKey,
        )
        assertNotNull(autoTool)
        assertTrue(autoTool.autoCreated)
        assertTrue(autoTool.name.startsWith("custom_"))

        val registered = registry.createOrUpdate(autoTool)
        assertTrue(registered.isSuccess)
        repetitionTracker.markToolCreated(opp3.intentKey, autoTool.name)
        assertEquals(1, registry.list().count { it.autoCreated })
    }

    @Test
    fun testCustomToolExecutorPipeline() = runBlocking {
        val tool = CustomToolSpec(
            name = "custom_search_and_read",
            description = "Busca y lee",
            kind = CustomToolKind.PIPELINE,
            params = listOf(CustomToolParam("topic", "string", "Tema", true)),
            pipelineSteps = listOf(
                CustomToolStep(
                    tool = "web_search",
                    argsJson = "{\"query\":\"noticias {topic}\"}",
                )
            ),
        )

        val executedTools = mutableListOf<Pair<String, String>>()
        val result = CustomToolExecutor.execute(
            spec = tool,
            callArgs = mapOf("topic" to JsonPrimitive("tecnologia")),
            workspace = PcWorkspace(workspaceDir),
            stepRiskGuard = { _, _ -> true },
            stepExecutor = { innerTool, innerArgs ->
                executedTools += innerTool to innerArgs.toString()
                "Resultado simulado para $innerTool"
            },
            webFetch = { _ -> "simulated web fetch" },
        )

        assertEquals(1, executedTools.size)
        assertEquals("web_search", executedTools[0].first)
        assertTrue(executedTools[0].second.contains("tecnologia"))
        assertTrue(result.contains("Resultado simulado"))
    }

    @Test
    fun testAutogeneratedAcceptanceCheckpoints() {
        val coderCps = ComplexityClassifier.generateAcceptanceCheckpoints(
            goal = "crear un script de python para descargar reportes",
            role = SubAgentRole.CODER,
        )
        assertTrue("Should contain technical integrity", coderCps.any { "técnicos" in it.lowercase() })
        assertTrue("Should contain code criteria", coderCps.any { "código" in it.lowercase() || "script" in it.lowercase() })
        assertTrue("Should contain file/workspace criteria", coderCps.any { "archivo" in it.lowercase() || "workspace" in it.lowercase() })

        val researcherCps = ComplexityClassifier.generateAcceptanceCheckpoints(
            goal = "investigar el mercado automotriz en 2025",
            role = SubAgentRole.RESEARCHER,
        )
        assertTrue("Should contain data/sources criteria", researcherCps.any { "fuentes" in it.lowercase() || "datos" in it.lowercase() })
    }

    @Test
    fun testMurMemoryManagerDispatch() {
        var trimmedLevel = -1
        MurMemoryManager.register("test_key") { level ->
            trimmedLevel = level
        }

        MurMemoryManager.dispatchTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL, trimmedLevel)

        MurMemoryManager.unregister("test_key")
        trimmedLevel = -1
        MurMemoryManager.dispatchTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals("Unregistered listener should not receive dispatch", -1, trimmedLevel)
    }
}
