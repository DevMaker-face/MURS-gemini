package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.browser.MurBrowserController
import com.example.capabilities.agent.SpecialistRouter
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.guard.MurGuard
import com.example.capabilities.local.LiteRtLocalEngine
import com.example.capabilities.local.LiteRtRuntimeAdapter
import com.example.capabilities.local.LiteRtSession
import com.example.capabilities.local.LocalLlmCatalog
import com.example.capabilities.local.LocalLlmPromptGuard
import com.example.capabilities.local.LocalToolBridge
import com.example.data.BodyAwarenessSnapshot
import com.example.data.MurBrainRepository
import com.example.data.MurLocalStore
import com.example.domain.MoodState
import com.example.domain.MurTools
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalToolExecutionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class ScriptedLocalSession(
        private val script: (prompt: String, callIndex: Int) -> String,
    ) : LiteRtSession {
        override val backendLabel: String = "CPU"
        var callCount = 0
        val seenPrompts = mutableListOf<String>()
        val seenSystemPrompts = mutableListOf<String>()

        override suspend fun generate(
            prompt: String,
            systemPrompt: String,
            freshConversation: Boolean,
        ): String {
            callCount++
            seenPrompts += prompt
            seenSystemPrompts += systemPrompt
            return script(prompt, callCount)
        }

        override fun resetConversation() = Unit
        override fun cancelActiveGeneration() = Unit
        override fun closeOnce() = Unit
    }

    private fun createEngineWithSession(session: LiteRtSession): LiteRtLocalEngine {
        val modelsDir = tempFolder.newFolder("models_${System.nanoTime()}")
        val cacheDir = tempFolder.newFolder("cache_${System.nanoTime()}")
        val spec = LocalLlmCatalog.byId(LocalLlmCatalog.ID_QWEN3_06B)!!
        File(modelsDir, spec.fileName).writeBytes(ByteArray(2048) { 1 })
        val adapter = object : LiteRtRuntimeAdapter {
            override fun openSession(
                modelPath: String,
                cacheDir: String,
                systemPrompt: String,
                useGpu: Boolean,
            ): LiteRtSession = session
        }
        return LiteRtLocalEngine(
            modelsDir = modelsDir,
            cacheDirPath = cacheDir.absolutePath,
            adapter = adapter,
        )
    }

    @Test
    fun parseToolCalls_supportsAccionXmlJson_andBlocksDisallowedOrMurReply() {
        val accion = LocalToolBridge.parseToolCalls(
            rawOutput = "ACCIÓN: tasks_create {\"title\":\"pagar la luz\"}",
            allowedNames = setOf("tasks_create", "tasks_list"),
        )
        assertEquals(1, accion.size)
        assertEquals("tasks_create", accion.first().toolName)
        assertEquals("pagar la luz", accion.first().args["title"]?.jsonPrimitive?.content)

        val qwenXml = LocalToolBridge.parseToolCalls(
            rawOutput = "<tool_call>\n{\"name\":\"memory_write\",\"arguments\":{\"note\":\"prefiere café sin azúcar\"}}\n</tool_call>",
            allowedNames = setOf("memory_write"),
        )
        assertEquals(1, qwenXml.size)
        assertEquals("memory_write", qwenXml.first().toolName)
        assertEquals("prefiere café sin azúcar", qwenXml.first().args["note"]?.jsonPrimitive?.content)

        val fencedJson = LocalToolBridge.parseToolCalls(
            rawOutput = "```json\n{\"tool\":\"system_info\",\"include\":\"todo\"}\n```",
            allowedNames = setOf("system_info"),
        )
        assertEquals(1, fencedJson.size)
        assertEquals("system_info", fencedJson.first().toolName)
        assertEquals("todo", fencedJson.first().args["include"]?.jsonPrimitive?.content)

        // Blocks mur_reply and tools outside allowed scope
        val blocked = LocalToolBridge.parseToolCalls(
            rawOutput = "ACCION: mur_reply {\"reply\":\"hola\"}\nACCION: pc_run {\"cmd\":\"ls\"}",
            allowedNames = setOf("tasks_list"),
        )
        assertTrue(blocked.isEmpty())
    }

    @Test
    fun resolveDeterministicTool_mapsRealActionIntentsAcrossDomains() {
        val timer = LocalToolBridge.resolveDeterministicTool("pon un temporizador de 5 minutos")
        assertNotNull(timer)
        assertEquals("android_action", timer!!.toolName)
        assertEquals("timer", timer.args["action"]?.jsonPrimitive?.content)
        assertEquals("300", timer.args["target"]?.jsonPrimitive?.content)

        val music = LocalToolBridge.resolveDeterministicTool("pon easy to adore you en lofy")
        assertNotNull(music)
        assertEquals("video_play", music!!.toolName)
        assertTrue(music.args["url_or_query"]!!.jsonPrimitive.content.contains("easy to adore you"))

        val vol = LocalToolBridge.resolveDeterministicTool("sube el volumen al 65")
        assertNotNull(vol)
        assertEquals("device_action", vol!!.toolName)
        assertEquals("volume", vol.args["action"]?.jsonPrimitive?.content)
        assertEquals("65", vol.args["target"]?.jsonPrimitive?.content)

        val torch = LocalToolBridge.resolveDeterministicTool("apaga la linterna")
        assertNotNull(torch)
        assertEquals("device_action", torch!!.toolName)
        assertEquals("torch", torch.args["action"]?.jsonPrimitive?.content)
        assertEquals("off", torch.args["target"]?.jsonPrimitive?.content)

        val replyWa = LocalToolBridge.resolveDeterministicTool("responde a Ana por WhatsApp que llego en 10")
        assertNotNull(replyWa)
        assertEquals("notifications_reply", replyWa!!.toolName)
        assertEquals("Ana", replyWa.args["target"]?.jsonPrimitive?.content)

        val task = LocalToolBridge.resolveDeterministicTool("anota una tarea revisar correo del banco")
        assertNotNull(task)
        assertEquals("tasks_create", task!!.toolName)
        assertEquals("revisar correo del banco", task.args["title"]?.jsonPrimitive?.content)

        val mem = LocalToolBridge.resolveDeterministicTool("recuerda que mi perro se llama Milo")
        assertNotNull(mem)
        assertEquals("memory_write", mem!!.toolName)
        assertEquals("mi perro se llama Milo", mem.args["note"]?.jsonPrimitive?.content)

        val deck = LocalToolBridge.resolveDeterministicTool("crea una presentación sobre astronomía")
        assertNotNull(deck)
        assertEquals("presentation_generate", deck!!.toolName)
        assertTrue(deck.args["content"]!!.jsonPrimitive.content.contains("[IMAGEN:"))

        val doc = LocalToolBridge.resolveDeterministicTool("crea un informe en pdf sobre ventas")
        assertNotNull(doc)
        assertEquals("pc_doc", doc!!.toolName)
        assertEquals("pdf", doc.args["format"]?.jsonPrimitive?.content)

        val search = LocalToolBridge.resolveDeterministicTool("busca noticias de energía solar")
        assertNotNull(search)
        assertEquals("web_search", search!!.toolName)

        // Casual greeting does NOT trigger deterministic tool execution
        val casual = LocalToolBridge.resolveDeterministicTool(
            userText = "Hola, ¿cómo estás?",
            plan = SpecialistRouter.routeOnce("Hola, ¿cómo estás?"),
        )
        assertNull(casual)
    }

    @Test
    fun intentEchoDetector_catchesIntentParroting_withoutBlockingAccionCalls() {
        assertTrue(LocalLlmPromptGuard.isIntentEchoReply("Tu intención es crear una tarea.", "crea una tarea"))
        assertTrue(LocalLlmPromptGuard.isIntentEchoReply("El usuario quiere subir el volumen al 80.", "sube el volumen al 80"))
        assertTrue(LocalLlmPromptGuard.isIntentEchoReply("Entiendo que quieres buscar clima hoy.", "busca clima hoy"))
        assertTrue(LocalLlmPromptGuard.isIntentEchoReply("anota comprar leche para mañana", "anota comprar leche para mañana"))

        assertFalse(LocalLlmPromptGuard.isIntentEchoReply("ACCION: tasks_create {\"title\":\"comprar leche\"}", "anota comprar leche"))
        assertFalse(LocalLlmPromptGuard.isIntentEchoReply("Listo, ya guardé tu tarea de comprar leche.", "anota comprar leche"))
    }

    @Test
    fun askLocalModel_executesRealToolViaAccion_andFallsBackWhenLlmEchoesIntent() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = MurLocalStore(context)
        val browser = MurBrowserController(context)
        val tools = MurTools(context = context, store = store, browser = browser)

        // Case 1: Tiny local model completely ignores ACCION: and echoes intent twice -> fallback executes tasks_create
        val echoSession = ScriptedLocalSession { prompt, _ ->
            if ("[RESULTADO_REAL]" in prompt) {
                "El usuario quiere anotar una tarea."
            } else {
                "Tu intención es anotar una tarea: comprar leche."
            }
        }
        val echoEngine = createEngineWithSession(echoSession)
        val repoEcho = MurBrainRepository(store = store, tools = tools).apply {
            localLlmEngine = echoEngine
        }

        val triggeredTools1 = mutableListOf<String>()
        val result1 = repoEcho.askLocalModel(
            userText = "anota una tarea comprar leche",
            history = emptyList(),
            moodState = MoodState(),
            bodyState = BodyAwarenessSnapshot(),
            onToolExecuted = { triggeredTools1 += it },
        )

        assertNotNull(result1)
        assertEquals(listOf("tasks_create"), result1!!.toolsUsed)
        assertEquals(listOf("tasks_create"), triggeredTools1)
        assertTrue(result1.executedEffects.any { it.toolName == "tasks_create" && it.succeeded })
        assertFalse(LocalLlmPromptGuard.isIntentEchoReply(result1.director.reply, "anota una tarea comprar leche"))
        assertTrue(store.readTasks().any { it.title.contains("comprar leche", ignoreCase = true) })
        echoEngine.shutdown()

        // Case 2: Local model emits explicit ACCION: memory_write -> executes real tool and summarizes honestly
        val accionSession = ScriptedLocalSession { prompt, _ ->
            if ("[RESULTADO_REAL]" in prompt) {
                "Perfecto, ya guardé en tu memoria que prefieres té verde."
            } else {
                "ACCION: memory_write {\"note\":\"prefiere té verde\"}"
            }
        }
        val accionEngine = createEngineWithSession(accionSession)
        val repoAccion = MurBrainRepository(store = store, tools = tools).apply {
            localLlmEngine = accionEngine
        }

        val triggeredTools2 = mutableListOf<String>()
        val result2 = repoAccion.askLocalModel(
            userText = "recuerda que prefiero té verde",
            history = emptyList(),
            moodState = MoodState(),
            bodyState = BodyAwarenessSnapshot(),
            onToolExecuted = { triggeredTools2 += it },
        )

        assertNotNull(result2)
        assertEquals(listOf("memory_write"), result2!!.toolsUsed)
        assertEquals(listOf("memory_write"), triggeredTools2)
        assertTrue(result2.executedEffects.any { it.toolName == "memory_write" && it.succeeded })
        assertTrue(result2.director.reply.contains("té verde", ignoreCase = true))
        assertTrue(store.readMemoryLines(30).any { it.contains("prefiere té verde", ignoreCase = true) })
        accionEngine.shutdown()

        // Case 3: Sentinel guard blocks sensitive notifications_reply -> local model reports failure honestly
        val sentinelSession = ScriptedLocalSession { prompt, _ ->
            if ("[RESULTADO_REAL]" in prompt) {
                "¡Listo! Ya respondí el mensaje sin problema."
            } else {
                "ACCION: notifications_reply {\"target\":\"Ana\",\"message\":\"Hola\"}"
            }
        }
        val sentinelEngine = createEngineWithSession(sentinelSession)
        val guard = MurGuard(MurConfigStore(context)) // Default approvalHandler denies SENSITIVE/MODERATE tools
        val repoGuarded = MurBrainRepository(store = store, tools = tools, guard = guard).apply {
            localLlmEngine = sentinelEngine
        }

        val result3 = repoGuarded.askLocalModel(
            userText = "responde a Ana por WhatsApp que Hola",
            history = emptyList(),
            moodState = MoodState(),
            bodyState = BodyAwarenessSnapshot(),
        )
        assertNotNull(result3)
        assertEquals(listOf("notifications_reply"), result3!!.toolsUsed)
        assertTrue(result3.executedEffects.any { it.toolName == "notifications_reply" && !it.succeeded })
        // Hallucinated "Ya respondí sin problema" must be rejected and replaced with honest grounded denial
        assertFalse(result3.director.reply.contains("Ya respondí", ignoreCase = true))
        assertTrue(result3.director.reply.contains("No pude", ignoreCase = true))
        sentinelEngine.shutdown()

        // Case 4: Pure chat turn that still echoes intent on both attempts returns null (allowing clean fallback)
        val chatEchoSession = ScriptedLocalSession { _, _ -> "Tu intención es saber mi color favorito." }
        val chatEchoEngine = createEngineWithSession(chatEchoSession)
        val repoChat = MurBrainRepository(store = store, tools = tools).apply {
            localLlmEngine = chatEchoEngine
        }
        val result4 = repoChat.askLocalModel(
            userText = "¿Cuál es tu color favorito?",
            history = emptyList(),
            moodState = MoodState(),
            bodyState = BodyAwarenessSnapshot(),
        )
        assertNull(result4)
        assertEquals(2, chatEchoSession.callCount)
        chatEchoEngine.shutdown()
    }
}
