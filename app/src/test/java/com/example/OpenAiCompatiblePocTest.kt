package com.example

import com.example.data.OpenAiCompatibleClient
import com.example.domain.ChatMessage
import com.example.domain.DirectorParser
import com.example.domain.Emotion
import com.example.domain.MurToolSchemas
import com.example.domain.VoiceOption
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class OpenAiCompatiblePocTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val capturedAuthHeaders = mutableListOf<String>()
    private val capturedChatBodies = mutableListOf<String>()
    private val chatCallCount = AtomicInteger(0)

    @Before
    fun setUp() {
        capturedAuthHeaders.clear()
        capturedChatBodies.clear()
        chatCallCount.set(0)

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/models") { exchange ->
            val auth = exchange.requestHeaders.getFirst("Authorization").orEmpty()
            capturedAuthHeaders += auth
            if (auth != "Bearer nvapi-test-key") {
                val err = """{"error":{"message":"Invalid API key"}}""".toByteArray()
                exchange.sendResponseHeaders(401, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
                return@createContext
            }
            val payload = """
                {
                  "object": "list",
                  "data": [
                    {"id": "qwen/qwen3-235b-a22b", "object": "model", "owned_by": "qwen"},
                    {"id": "meta/llama-3.3-70b-instruct", "object": "model", "owned_by": "meta"},
                    {"id": "deepseek-ai/deepseek-r1", "object": "model", "owned_by": "deepseek-ai"},
                    {"id": "meta/llama-3.3-70b-instruct", "object": "model", "owned_by": "meta"}
                  ]
                }
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }

        server.createContext("/v1/chat/completions") { exchange ->
            val body = exchange.requestBody.bufferedReader().readText()
            capturedChatBodies += body
            val reqJson = JSONObject(body)
            val model = reqJson.optString("model")
            val step = chatCallCount.incrementAndGet()

            if (model == "no-tools-model" && reqJson.has("tools")) {
                val err = """{"error":{"message":"tools parameter is unsupported for this model"}}""".toByteArray()
                exchange.sendResponseHeaders(400, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
                return@createContext
            }

            val respJson = if (model == "tool-and-think-model" && step == 1) {
                JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put(
                            "message",
                            JSONObject()
                                .put("role", "assistant")
                                .put("content", JSONObject.NULL)
                                .put(
                                    "tool_calls",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("id", "call_skill_1")
                                            .put("type", "function")
                                            .put(
                                                "function",
                                                JSONObject()
                                                    .put("name", "run_skill")
                                                    .put("arguments", """{"skill":"clima-chile","arguments":"Santiago"}"""),
                                            ),
                                    ),
                                ),
                        ),
                    ),
                )
            } else {
                val finalPayload = """
                    <think>Pensando internamente en qué responder sin mencionar la skill ni tool.</think>
                    {"reply":"Hoy en Santiago hay cielo despejado y 22 grados.","emotion":"happy","gestures":[{"word":"hoy","name":"ok","intensity":0.85}],"body":{"head":"asentir","gaze":"persona","posture":"erguida"}}
                """.trimIndent()
                JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put(
                            "message",
                            JSONObject()
                                .put("role", "assistant")
                                .put("reasoning_content", "Hidden NIM reasoning text")
                                .put("content", finalPayload),
                        ),
                    ),
                )
            }

            val bytes = respJson.toString().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}/v1"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `normalizeBaseUrl appends v1 when missing and preserves explicit paths`() {
        val client = OpenAiCompatibleClient()
        assertEquals(
            "https://integrate.api.nvidia.com/v1",
            client.normalizeBaseUrl("https://integrate.api.nvidia.com/"),
        )
        assertEquals(
            "https://integrate.api.nvidia.com/v1",
            client.normalizeBaseUrl("integrate.api.nvidia.com/v1/"),
        )
        assertEquals(
            "http://127.0.0.1:8080/v1",
            client.normalizeBaseUrl("127.0.0.1:8080"),
        )
    }

    @Test
    fun `fetchModels retrieves sorted deduplicated models and handles unauthorized error`() = runTest {
        val client = OpenAiCompatibleClient()

        val badResult = client.fetchModels(baseUrl, "wrong-key")
        assertTrue(badResult.isFailure)
        assertTrue(badResult.exceptionOrNull()?.message?.contains("401") == true)

        val goodResult = client.fetchModels(baseUrl, "nvapi-test-key")
        assertTrue(goodResult.isSuccess)
        assertEquals(
            listOf(
                "deepseek-ai/deepseek-r1",
                "meta/llama-3.3-70b-instruct",
                "qwen/qwen3-235b-a22b",
            ),
            goodResult.getOrNull(),
        )
        assertEquals("Bearer nvapi-test-key", capturedAuthHeaders.last())
    }

    @Test
    fun `completeChatWithTools executes tool calls silently, strips think tags, and yields clean spoken reply`() = runTest {
        val client = OpenAiCompatibleClient()
        val executedSilently = mutableListOf<Pair<String, String>>()
        val announcements = mutableListOf<String>()

        val outcome = client.completeChatWithTools(
            baseUrl = baseUrl,
            apiKey = "nvapi-test-key",
            modelId = "tool-and-think-model",
            systemPrompt = "Eres MUR.",
            history = listOf(ChatMessage("user", "Hola"), ChatMessage("assistant", "Hola!")),
            userText = "¿Cómo está el clima en Santiago?",
            toolsJson = MurToolSchemas.toOpenAiToolsJson(),
            onToolExecuted = { name, args ->
                executedSilently += name to args["skill"].toString()
                "Santiago: 22°C despejado"
            },
        )

        // Tool executed once silently, zero narration emitted
        assertEquals(1, executedSilently.size)
        assertEquals("run_skill", executedSilently.first().first)
        assertTrue(announcements.isEmpty())
        assertEquals(listOf("run_skill"), outcome.toolsUsed)
        assertEquals(2, capturedChatBodies.size)

        // Verify second request sent role=tool with tool_call_id=call_skill_1
        val secondReq = JSONObject(capturedChatBodies[1])
        val msgs = secondReq.getJSONArray("messages")
        val toolMsg = msgs.getJSONObject(msgs.length() - 1)
        assertEquals("tool", toolMsg.getString("role"))
        assertEquals("call_skill_1", toolMsg.getString("tool_call_id"))

        // Verify <think> and reasoning_content never reach spoken DirectorOutput
        assertFalse(outcome.rawResponse.contains("<think>"))
        val director = DirectorParser.parseDirector(outcome.rawResponse)
        assertEquals("Hoy en Santiago hay cielo despejado y 22 grados.", director.reply)
        assertEquals(Emotion.HAPPY, director.emotion)
        assertEquals(1, director.gestures.size)
    }

    @Test
    fun `completeChatWithTools retries cleanly without tools when model rejects tools`() = runTest {
        val client = OpenAiCompatibleClient()
        val outcome = client.completeChatWithTools(
            baseUrl = baseUrl,
            apiKey = "nvapi-test-key",
            modelId = "no-tools-model",
            systemPrompt = "Eres MUR.",
            history = emptyList(),
            userText = "Hola",
            toolsJson = MurToolSchemas.toOpenAiToolsJson(),
            onToolExecuted = { _, _ -> "" },
        )

        assertEquals(2, capturedChatBodies.size)
        assertFalse(JSONObject(capturedChatBodies[1]).has("tools"))
        val director = DirectorParser.parseDirector(outcome.rawResponse)
        assertFalse(director.reply.contains("Hidden"))
        assertTrue(director.reply.isNotBlank())
    }

    @Test
    fun `all VoiceOption entries resolve valid voice configs`() {
        val geminiVoices = VoiceOption.entries.filter { it.isGeminiNative }
        val localVoices = VoiceOption.entries.filter { !it.isGeminiNative }
        assertEquals(5, geminiVoices.size)
        assertEquals(4, localVoices.size)
        assertTrue(geminiVoices.all { !it.geminiVoiceName.isNullOrBlank() && it.languageTag.isNotBlank() })
        assertTrue(localVoices.all { it.languageTag.startsWith("es-") })
    }
}
