package com.example

import com.example.browser.BrowserAwareness
import com.example.browser.BrowserDisplayMode
import com.example.browser.BrowserState
import com.example.browser.MurBrowserController
import com.example.browser.StudioWorkspaceMode
import com.example.capabilities.agent.ActionEffectRecord
import com.example.capabilities.agent.ActionGroundingVerifier
import com.example.capabilities.agent.AgentTurnRequest
import com.example.capabilities.agent.CognitiveBackend
import com.example.capabilities.agent.DefaultAgentRuntime
import com.example.capabilities.agent.GroundingVerdict
import com.example.capabilities.agent.HierarchicalTurnQueue
import com.example.capabilities.agent.ModelRouter
import com.example.capabilities.agent.MurAgentOrchestrator
import com.example.capabilities.agent.QueuedTurn
import com.example.capabilities.agent.SubAgentRole
import com.example.capabilities.agent.TaskComplexityTier
import com.example.capabilities.agent.TurnOrigin
import com.example.data.BodyAwarenessSnapshot
import com.example.data.BrainTurnResult
import com.example.data.MurLocalStore
import com.example.domain.BrainMode
import com.example.domain.ChatMessage
import com.example.domain.DirectorOutput
import com.example.domain.Emotion
import com.example.domain.FeelDelta
import com.example.domain.GeminiApiConfig
import com.example.domain.MoodState
import com.example.domain.MurToolSchemas
import com.example.domain.MurTools
import com.example.domain.OpenAiApiConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ActionVerificationAndQueueTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun verifier_detectsClaimedExecutionWithoutToolEffects() {
        val verdict = ActionGroundingVerifier.verifyTurn(
            inputText = "Lanza un sub-agente para revisar el script",
            replyText = "Listo, acabo de lanzar el sub-agente para revisar tu script y ya está trabajando en segundo plano.",
            executedEffects = emptyList(),
            toolsUsed = emptyList(),
        )

        assertTrue("Claimed action with 0 tools must fail grounding", verdict is GroundingVerdict.NeedsReflexion)
        val reflexion = verdict as GroundingVerdict.NeedsReflexion
        assertTrue(reflexion.claimedUnverifiedAction)
        assertTrue(reflexion.requireTools)
    }

    @Test
    fun verifier_allowsCasualChatAndHonestFailureOrConfirmedToolEffects() {
        val casual = ActionGroundingVerifier.verifyTurn(
            inputText = "hola, ¿cómo estás hoy?",
            replyText = "Hola, estoy súper bien y contenta de verte por aquí.",
            executedEffects = emptyList(),
        )
        assertTrue(casual is GroundingVerdict.Passed)

        val honestFailure = ActionGroundingVerifier.verifyTurn(
            inputText = "Abre el archivo secreto",
            replyText = "No pude leer ese archivo porque ocurrió un error de permisos.",
            executedEffects = listOf(
                ActionEffectRecord(
                    toolName = "pc_file",
                    argsSummary = "action=read",
                    outcomeSummary = "[error] Archivo no encontrado",
                    succeeded = false,
                ),
            ),
        )
        assertTrue("Honest admission of tool error should pass", honestFailure is GroundingVerdict.Passed)

        val verifiedSuccess = ActionGroundingVerifier.verifyTurn(
            inputText = "Lanza el agente",
            replyText = "Acabo de lanzar el sub-agente en tu PC para investigar eso.",
            executedEffects = listOf(
                ActionEffectRecord(
                    toolName = "agent_launch",
                    argsSummary = "role=researcher",
                    outcomeSummary = "Sub-agente ag_123 iniciado en segundo plano.",
                    succeeded = true,
                ),
            ),
        )
        assertTrue(verifiedSuccess is GroundingVerdict.Passed)
    }

    @Test
    fun verifier_rejectsSuccessClaimWhenExecutedToolsAllFailed() {
        val verdict = ActionGroundingVerifier.verifyTurn(
            inputText = "Guarda esto en mi disco",
            replyText = "¡Listo! Ya quedó todo guardado sin problema.",
            executedEffects = listOf(
                ActionEffectRecord(
                    toolName = "pc_file",
                    argsSummary = "action=write",
                    outcomeSummary = "La persona rechazó la ejecución de pc_file.",
                    succeeded = false,
                ),
            ),
        )
        assertTrue(verdict is GroundingVerdict.NeedsReflexion)
        assertTrue((verdict as GroundingVerdict.NeedsReflexion).failedCriticalTools)
    }

    @Test
    fun defaultAgentRuntime_runsReflexionPassAndRecoversRealToolExecution() = runTest {
        val observedPrompts = mutableListOf<String>()
        val observedForceTools = mutableListOf<Boolean>()
        var callIndex = 0

        val backend = object : CognitiveBackend {
            override suspend fun askGemini(
                config: GeminiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onNarration: (String) -> Unit,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult = throw AssertionError("Should invoke askRoutedModel")

            override suspend fun askOpenAiCompatible(
                config: OpenAiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult = throw AssertionError("Should invoke askRoutedModel")

            override suspend fun askRoutedModel(
                route: ModelRouter.RouteChoice,
                tier: TaskComplexityTier,
                geminiConfig: GeminiApiConfig,
                openAiConfig: OpenAiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onNarration: (String) -> Unit,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult {
                callIndex++
                observedPrompts += userText
                observedForceTools += bodyState.forceTools
                return if (callIndex == 1) {
                    // Turn 1 hallucinates launching without invoking tools
                    BrainTurnResult(
                        director = DirectorOutput(
                            reply = "Ya lancé el sub-agente de programación en segundo plano.",
                            emotion = Emotion.HAPPY,
                            gestures = emptyList(),
                            body = null,
                            feel = FeelDelta(),
                            intensity = null,
                            porque = "",
                            skill = "",
                        ),
                        toolsUsed = emptyList(),
                        modelUsed = route.modelId,
                        executedEffects = emptyList(),
                    )
                } else {
                    // Reflexion pass sees critique and executes real tool
                    onToolExecuted("agent_launch")
                    BrainTurnResult(
                        director = DirectorOutput(
                            reply = "Ahora sí, acabo de lanzar el sub-agente ag_42 en tu PC.",
                            emotion = Emotion.HAPPY,
                            gestures = emptyList(),
                            body = null,
                            feel = FeelDelta(),
                            intensity = null,
                            porque = "agent_launch ejecutado",
                            skill = "",
                        ),
                        toolsUsed = listOf("agent_launch"),
                        modelUsed = route.modelId,
                        executedEffects = listOf(
                            ActionEffectRecord(
                                toolName = "agent_launch",
                                outcomeSummary = "Sub-agente ag_42 iniciado.",
                                succeeded = true,
                            ),
                        ),
                    )
                }
            }

            override fun stubDirector(input: String): BrainTurnResult = throw AssertionError("Unused")
        }

        val runtime = DefaultAgentRuntime(backend)
        val result = runtime.runTurn(
            request = AgentTurnRequest(
                userText = "Lanza un sub-agente para revisar el proyecto",
                history = emptyList(),
                moodState = MoodState(),
                bodyState = BodyAwarenessSnapshot(),
                mode = BrainMode.GEMINI,
                geminiConfig = GeminiApiConfig(apiKey = "AIzaTestKey", selectedModel = "gemini-2.5-flash"),
            ),
        )

        assertEquals(2, callIndex)
        assertTrue(observedForceTools.all { it })
        assertTrue(observedPrompts[1].contains("SIN EFECTO NO HAY CAUSA"))
        assertEquals(listOf("agent_launch"), result.toolsUsed)
        assertTrue(result.director.reply.contains("ag_42"))
    }

    @Test
    fun defaultAgentRuntime_enforcesHonestFallbackWhenReflexionAlsoHallucinates() = runTest {
        val backend = object : CognitiveBackend {
            override suspend fun askGemini(
                config: GeminiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onNarration: (String) -> Unit,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult = throw AssertionError("Unused")

            override suspend fun askOpenAiCompatible(
                config: OpenAiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult = throw AssertionError("Unused")

            override suspend fun askRoutedModel(
                route: ModelRouter.RouteChoice,
                tier: TaskComplexityTier,
                geminiConfig: GeminiApiConfig,
                openAiConfig: OpenAiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onNarration: (String) -> Unit,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult = BrainTurnResult(
                director = DirectorOutput(
                    reply = "Listo, acabo de crear el archivo prueba.txt en tu PC.",
                    emotion = Emotion.HAPPY,
                    gestures = emptyList(),
                    body = null,
                    feel = FeelDelta(),
                    intensity = null,
                    porque = "",
                    skill = "",
                ),
                toolsUsed = emptyList(),
                modelUsed = route.modelId,
                executedEffects = emptyList(),
            )

            override fun stubDirector(input: String): BrainTurnResult = throw AssertionError("Unused")
        }

        val runtime = DefaultAgentRuntime(backend)
        val result = runtime.runTurn(
            request = AgentTurnRequest(
                userText = "Crea prueba.txt en la PC",
                history = emptyList(),
                moodState = MoodState(),
                bodyState = BodyAwarenessSnapshot(),
                mode = BrainMode.GEMINI,
                geminiConfig = GeminiApiConfig(apiKey = "AIzaTestKey", selectedModel = "gemini-2.5-flash"),
            ),
        )

        assertFalse("Must never output ungrounded claim", "acabo de crear" in result.director.reply.lowercase())
        assertTrue(result.director.reply.contains("no ejecuté", ignoreCase = true))
    }

    @Test
    fun hierarchicalTurnQueue_prioritizesUserOverAgentAndRequeuesPreemptedAgents() {
        val queue = HierarchicalTurnQueue()

        queue.enqueue(
            QueuedTurn(
                id = "a1",
                origin = TurnOrigin.AGENT,
                promptText = "reporte 1",
                dedupeKey = "session:ag_1:1:completed",
            ),
        )
        queue.enqueue(
            QueuedTurn(
                id = "a1_dup",
                origin = TurnOrigin.AGENT,
                promptText = "reporte 1 duplicado",
                dedupeKey = "session:ag_1:1:completed",
            ),
        )
        queue.enqueue(
            QueuedTurn(
                id = "a2",
                origin = TurnOrigin.AGENT,
                promptText = "reporte 2",
                dedupeKey = "session:ag_2:1:completed",
            ),
        )
        assertEquals("Deduplication should keep 2 distinct agent turns", 2, queue.pendingAgentCount())

        // While speaking/listening, agent queue stays waiting while user turns can run immediately
        assertNull(queue.pollNext(allowAgent = false))

        // Real user input jumps STRICTLY ahead of queued agent turns
        queue.enqueue(QueuedTurn(id = "u1", origin = TurnOrigin.USER, promptText = "hola mur"))
        assertTrue(queue.hasPendingUser())
        assertEquals("u1", queue.pollNext(allowAgent = false)?.id)

        // Agent 1 is dequeued when idle, then preempted by user -> requeued back to front
        val runningAgent = queue.pollNext(allowAgent = true)!!
        assertEquals("a1", runningAgent.id)
        queue.requeuePreemptedAgent(runningAgent)
        queue.enqueue(QueuedTurn(id = "u2", origin = TurnOrigin.USER, promptText = "espera, haz esto primero"))

        assertEquals("u2", queue.pollNext(allowAgent = true)?.id)
        assertEquals("a1", queue.pollNext(allowAgent = true)?.id)
        assertEquals("a2", queue.pollNext(allowAgent = true)?.id)
        assertNull(queue.pollNext(allowAgent = true))
    }

    @Test
    fun orchestratorVerifyAttempt_rejectsSubAgentClaimingDoneWithoutRunningAnyTools() = runTest {
        val orch = MurAgentOrchestrator(
            storageDir = tmp.newFolder("orch_verify"),
            prefsProvider = { com.example.data.MurUserPrefs() },
            registeredModelsProvider = { emptyList() },
            toolExecutor = { _, _ -> "ok" },
            toolsJsonProvider = { MurToolSchemas.toOpenAiToolsJson() },
            enablePreFlightPing = false,
            enableVerificationLoop = true,
        )

        val ungroundedIssue = orch.verifyAttempt(
            output = "Ya creé y probé el script hola.py, todo funciona.",
            toolErrors = emptyList(),
            toolsUsed = emptySet(),
            enableLoop = true,
            goal = "Crea hola.py en la PC y ejecútalo",
            role = SubAgentRole.CODER,
        )
        assertNotNull("Sub-agent claiming completion with 0 tools must be rejected", ungroundedIssue)
        assertTrue(ungroundedIssue!!.contains("Sin efecto", ignoreCase = true))

        val groundedIssue = orch.verifyAttempt(
            output = "Creé hola.py y lo ejecuté con salida correcta.",
            toolErrors = emptyList(),
            toolsUsed = setOf("pc_file", "pc_run"),
            enableLoop = true,
            goal = "Crea hola.py en la PC y ejecútalo",
            role = SubAgentRole.CODER,
        )
        assertNull("Sub-agent that ran real tools with no errors should pass verification", groundedIssue)
        orch.shutdown()
    }

    @Test
    fun verifier_rejectsFakeVideoPlaybackAfterOnlySearchingOrWhenVideoPlayFailed() {
        val searchOnlyVerdict = ActionGroundingVerifier.verifyTurn(
            inputText = "Pon un video en YouTube de Linkin Park",
            replyText = "¡Listo! Ahí lo dejé sonando en pantalla, qué bien se oye.",
            executedEffects = listOf(
                ActionEffectRecord(
                    toolName = "browser_open",
                    argsSummary = "url_or_query=youtube.com/results?search_query=Linkin+Park",
                    outcomeSummary = "Página actual: Linkin Park - YouTube",
                    succeeded = true,
                ),
            ),
        )
        assertTrue("Searching YouTube without video_play must trigger Reflexion", searchOnlyVerdict is GroundingVerdict.NeedsReflexion)

        val failedVideoVerdict = ActionGroundingVerifier.verifyTurn(
            inputText = "Pon música de rock",
            replyText = "Listo, ya está sonando en mi estudio.",
            executedEffects = listOf(
                ActionEffectRecord(
                    toolName = "video_play",
                    argsSummary = "url_or_query=rock",
                    outcomeSummary = "[error] No se pudo iniciar ningún video en reproducción.",
                    succeeded = false,
                ),
            ),
        )
        assertTrue("Claiming playback when video_play returned [error] must fail", failedVideoVerdict is GroundingVerdict.NeedsReflexion)

        val honestVideoFailure = ActionGroundingVerifier.verifyTurn(
            inputText = "Pon música de rock",
            replyText = "No pude dejarlo sonando porque el reproductor devolvió un error.",
            executedEffects = listOf(
                ActionEffectRecord(
                    toolName = "video_play",
                    argsSummary = "url_or_query=rock",
                    outcomeSummary = "[error] El reproductor sigue en pausa.",
                    succeeded = false,
                ),
            ),
        )
        assertTrue("Honest failure explanation for failed video_play should pass", honestVideoFailure is GroundingVerdict.Passed)

        val okPlayback = ActionGroundingVerifier.verifyTurn(
            inputText = "Pon música de rock",
            replyText = "Ya te puse el video y quedó sonando en mi estudio.",
            executedEffects = listOf(
                ActionEffectRecord(
                    toolName = "video_play",
                    argsSummary = "url_or_query=rock",
                    outcomeSummary = "Reproduciendo ahora en la pantalla de estudio.",
                    succeeded = true,
                ),
            ),
        )
        assertTrue("Verified video_play success should pass", okPlayback is GroundingVerdict.Passed)
    }

    @Test
    fun browserController_keepsVideoAndEmailOpenOnTurnEnd_andParsesYouTubeTelemetry() {
        val videoState = BrowserState(
            visible = true,
            openedByMur = true,
            studioMode = StudioWorkspaceMode.VIDEO,
            isVideoActive = true,
        )
        assertTrue("Active video must stay open after reply", MurBrowserController.shouldKeepOpenOnTurnEnd(videoState))

        val webOnlyState = BrowserState(
            visible = true,
            openedByMur = true,
            studioMode = StudioWorkspaceMode.WEB,
            isVideoActive = false,
        )
        assertFalse("Plain temporary web lookup can auto-close after reply", MurBrowserController.shouldKeepOpenOnTurnEnd(webOnlyState))

        val videoAware = BrowserAwareness.describe(
            open = true,
            displayMode = BrowserDisplayMode.MUR_STUDIO.name,
            workspace = StudioWorkspaceMode.VIDEO.name,
            url = "https://m.youtube.com/watch?v=kXYiU_JCYtU",
            title = "Numb",
            loading = false,
            handoverReason = "",
            openedByMur = true,
        )
        assertTrue("Video awareness should clarify it stays open", "NO se cierra" in videoAware)

        assertEquals("kXYiU_JCYtU", MurBrowserController.extractYouTubeVideoIdFromUrl("https://www.youtube.com/watch?v=kXYiU_JCYtU&list=RD"))
        assertEquals("dQw4w9WgXcQ", MurBrowserController.extractYouTubeVideoIdFromUrl("https://youtu.be/dQw4w9WgXcQ"))

        val htmlSample = """{"contents":{"videoRenderer":{"videoId":"eVTXPUF4Oz4","title":{"runs":[{"text":"In The End [Official HD Music Video] - Linkin Park"}]}}}}"""
        val extracted = MurBrowserController.extractFirstYouTubeVideoFromHtml(htmlSample)
        assertNotNull(extracted)
        assertEquals("eVTXPUF4Oz4", extracted!!.first)
        assertTrue(extracted.second.contains("In The End"))

        val pausedTelemetry = MurBrowserController.parseVideoPlaybackTelemetry(
            """{"url":"https://m.youtube.com/results?search_query=test","hasVideo":false,"paused":true,"ended":false,"readyState":0,"currentTime":0.0}""",
        )
        assertFalse("Search results page without video must not count as active playback", pausedTelemetry.isActivelyPlaying)

        val playingTelemetry = MurBrowserController.parseVideoPlaybackTelemetry(
            """{"url":"https://m.youtube.com/watch?v=eVTXPUF4Oz4","title":"In The End","hasVideo":true,"paused":false,"ended":false,"readyState":4,"currentTime":2.3,"isWatchPage":true}""",
        )
        assertTrue("Playing watch page with active <video> must count as active playback", playingTelemetry.isActivelyPlaying)
    }

    @Test
    fun easyToAdoreYouLofy_triggersVideoVerificationToolsAndValidYouTubeResolution() {
        val exactPrompt = "pon easy to adore you en lofy"
        val naturalPrompt = "pidele a mur que ponga easy to adore you en lofy"

        // Verifier must recognize playback intent even without literal words "video", "musica" or "youtube"
        assertTrue(ActionGroundingVerifier.wantsVideoPlayback(exactPrompt))
        assertTrue(ActionGroundingVerifier.wantsVideoPlayback(naturalPrompt))

        // Non-media "pon ..." commands must NOT trigger video playback grounding
        assertFalse(ActionGroundingVerifier.wantsVideoPlayback("pon un temporizador de 5 minutos"))
        assertFalse(ActionGroundingVerifier.wantsVideoPlayback("pon el brillo al 50"))
        assertFalse(ActionGroundingVerifier.wantsVideoPlayback("pon una alarma a las 7"))
        assertFalse(ActionGroundingVerifier.wantsVideoPlayback("pon modo silencio"))

        // FAST tool subset must still expose video_play for "pon easy to adore you en lofy"
        val fastTools = MurTools.fastToolSubsetNames(exactPrompt)
        assertTrue("FAST subset must include video_play for playback request", "video_play" in fastTools)
        assertTrue("FAST subset must include video_control for playback request", "video_control" in fastTools)

        // Searching via browser_open without video_play must fail grounding
        val searchOnlyVerdict = ActionGroundingVerifier.verifyTurn(
            inputText = exactPrompt,
            replyText = "Listo, ahí dejé sonando Easy to Adore You en lofy.",
            executedEffects = listOf(
                ActionEffectRecord(
                    toolName = "browser_open",
                    argsSummary = "url_or_query=https://www.youtube.com/results?search_query=easy+to+adore+you+lofi",
                    outcomeSummary = "Página abierta",
                    succeeded = true,
                ),
            ),
        )
        assertTrue(searchOnlyVerdict is GroundingVerdict.NeedsReflexion)

        // Desktop videoRenderer JSON extraction (real live YouTube match)
        val desktopHtml = """{"videoRenderer":{"videoId":"TlNH6v00rCM","title":{"runs":[{"text":"Easy to Adore You"}]}}}"""
        val desktopMatch = MurBrowserController.extractFirstYouTubeVideoFromHtml(desktopHtml)
        assertNotNull(desktopMatch)
        assertEquals("TlNH6v00rCM", desktopMatch!!.first)
        assertEquals("Easy to Adore You", desktopMatch.second)

        // Mobile hex-escaped HTML extraction fallback
        val mobileHexHtml = """var ytInitialData = '\x7b\x22videoId\x22:\x22nXZ0beFXnDo\x22,\x22title\x22:\x7b\x22runs\x22:\x5b\x7b\x22text\x22:\x22Mauve - Easy to Adore You\x22\x7d\x5d\x7d\x7d';"""
        val mobileMatch = MurBrowserController.extractFirstYouTubeVideoFromHtml(mobileHexHtml)
        assertNotNull(mobileMatch)
        assertEquals("nXZ0beFXnDo", mobileMatch!!.first)
        assertTrue(mobileMatch.second.contains("Easy to Adore You"))

        // URL playback delegation & query cleanup
        assertTrue(MurBrowserController.isYouTubePlaybackTarget("https://www.youtube.com/watch?v=TlNH6v00rCM"))
        assertTrue(MurBrowserController.isYouTubePlaybackTarget("https://youtu.be/nXZ0beFXnDo"))
        assertTrue(MurBrowserController.isYouTubePlaybackTarget("https://m.youtube.com/results?search_query=easy+to+adore+you+lofi"))
        assertFalse(MurBrowserController.isYouTubePlaybackTarget("https://www.google.com/search?q=lofi"))
        assertFalse(MurBrowserController.isYouTubePlaybackTarget("https://www.youtube.com/account"))
        assertEquals(
            "easy to adore you lofy",
            MurBrowserController.cleanYouTubeSearchQuery("easy to adore you lofy en YouTube"),
        )

        // AD_SKIP_JS executable code must NOT match empty .video-ads or [class*="ad-container"] wrappers
        val adSkipCodeLines = MurBrowserController.AD_SKIP_JS
            .lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        assertFalse("AD_SKIP_JS must not use .video-ads", adSkipCodeLines.contains(".video-ads"))
        assertFalse("AD_SKIP_JS must not use ad-container", adSkipCodeLines.contains("ad-container"))
        assertTrue("AD_SKIP_JS must check .ad-showing", adSkipCodeLines.contains(".ad-showing"))
        assertTrue("AD_SKIP_JS must restore playbackRate after ad", adSkipCodeLines.contains("playbackRate = 1.0"))
    }

    @Test
    fun screenLook_integratesWithManosRiskGateToolsAndVisualFallback() {
        // Risk level must be MODERATE (same privacy posture as vision_look)
        assertEquals(
            com.example.capabilities.guard.RiskLevel.MODERATE,
            com.example.capabilities.guard.RiskGate.assess("screen_look", emptyMap()),
        )

        // FAST tier must keep screen_look and Manos tools for screen-inspection requests
        listOf(
            "mira mi pantalla",
            "¿qué hay en mi pantalla?",
            "lee la pantalla y dime qué tocar",
            "usa manos para ver este error",
        ).forEach { prompt ->
            assertTrue("Expected action cue for: $prompt", ActionGroundingVerifier.looksLikeActionRequest(prompt))
            val subset = MurTools.fastToolSubsetNames(prompt)
            assertTrue("screen_look missing for '$prompt'", "screen_look" in subset)
            assertTrue("hands_screen missing for '$prompt'", "hands_screen" in subset)
            assertTrue("hands_act missing for '$prompt'", "hands_act" in subset)
            assertTrue("hands_task missing for '$prompt'", "hands_task" in subset)
        }

        // OpenAI schema must include screen_look with optional question & include_elements params
        val schemaJson = MurToolSchemas.toOpenAiToolsJson(allowedNames = setOf("screen_look")).toString()
        assertTrue(schemaJson.contains("\"screen_look\""))
        assertTrue(schemaJson.contains("\"question\""))
        assertTrue(schemaJson.contains("\"include_elements\""))

        // HandsOperator visual fallback trigger & prompt/report formatting
        assertTrue(
            com.example.capabilities.hands.HandsOperator.shouldUseVisualFallbackForEmptyTree(
                "La ventana activa no expone elementos accionables (¿pantalla bloqueada o vacía?).",
                0,
            ),
        )
        assertTrue(
            com.example.capabilities.hands.HandsOperator.shouldUseVisualFallbackForEmptyTree(
                "Pantalla de com.demo · 2 elementos:",
                2,
            ),
        )
        assertFalse(
            com.example.capabilities.hands.HandsOperator.shouldUseVisualFallbackForEmptyTree(
                "Pantalla de com.demo · 12 elementos:",
                12,
            ),
        )

        val dump = "Pantalla de com.whatsapp · 2 elementos:\n1. [botón] \"Enviar\"\n2. [campo de texto] \"Mensaje\""
        val visionPrompt = com.example.capabilities.hands.HandsOperator.buildScreenVisionPrompt(
            question = "¿Qué botón envío el mensaje?",
            activePackage = "com.whatsapp",
            accessibilityDump = dump,
        )
        assertTrue(visionPrompt.contains("com.whatsapp"))
        assertTrue(visionPrompt.contains("¿Qué botón envío el mensaje?"))
        assertTrue(visionPrompt.contains("[botón] \"Enviar\""))

        val withTree = com.example.capabilities.hands.HandsOperator.formatScreenLookReport(
            activePackage = "com.whatsapp",
            modelUsed = "gemini-2.5-flash",
            visualAnalysis = "Se ve un chat abierto con el botón Enviar [1].",
            accessibilityDump = dump,
            includeElements = true,
        )
        assertTrue(withTree.contains("gemini-2.5-flash"))
        assertTrue(withTree.contains("botón Enviar [1]"))
        assertTrue(withTree.contains("2. [campo de texto]"))

        val withoutTree = com.example.capabilities.hands.HandsOperator.formatScreenLookReport(
            activePackage = "com.whatsapp",
            modelUsed = "gemini-2.5-flash",
            visualAnalysis = "Se ve un chat abierto.",
            accessibilityDump = dump,
            includeElements = false,
        )
        assertFalse(withoutTree.contains("2. [campo de texto]"))
    }
}
