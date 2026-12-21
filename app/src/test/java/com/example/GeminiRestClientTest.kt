package com.example

import com.example.data.GeminiRestClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiRestClientTest {

    private val client = GeminiRestClient()

    @Test
    fun normalizeApiKey_trimsAndStripsBearerPrefix() {
        assertEquals("AIzaSyTestKey123", client.normalizeApiKey("  AIzaSyTestKey123  "))
        assertEquals("AIzaSyTestKey123", client.normalizeApiKey("Bearer AIzaSyTestKey123"))
        assertEquals("AIzaSyTestKey123", client.normalizeApiKey("bearer   AIzaSyTestKey123 "))
        assertEquals("", client.normalizeApiKey("   "))
    }

    @Test
    fun cleanModelId_removesModelsPrefixAndWhitespace() {
        assertEquals("gemini-2.5-flash", client.cleanModelId("models/gemini-2.5-flash"))
        assertEquals("gemini-2.5-pro", client.cleanModelId("  gemini-2.5-pro  "))
    }

    @Test
    fun parseModelsList_filtersNonChatModelsAndPrioritizesFlash() {
        val body = """
            {
              "models": [
                {"name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-lite", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-preview-tts", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/text-embedding-004", "supportedGenerationMethods": ["embedContent"]},
                {"name": "models/imagen-3.0-generate-002", "supportedGenerationMethods": ["predict"]},
                {"name": "models/veo-2.0-generate-001", "supportedGenerationMethods": ["predictLongRunning"]},
                {"name": "models/aqa", "supportedGenerationMethods": ["generateAnswer"]},
                {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]}
              ]
            }
        """.trimIndent()

        val result = client.parseModelsList(body)
        assertEquals(
            listOf("gemini-2.5-flash-lite", "gemini-2.5-flash", "gemini-2.5-pro"),
            result,
        )
    }

    @Test
    fun convertOpenAiToolsToGemini_uppercasesTypesAndDropsUnsupportedKeys() {
        val openAiTools = JSONArray().put(
            JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", "open_url")
                        .put("description", "Abre una URL")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put("additionalProperties", false)
                                .put("\$schema", "https://json-schema.org/draft/2020-12/schema")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put(
                                            "url",
                                            JSONObject()
                                                .put("type", "string")
                                                .put("default", "https://example.com")
                                                .put("description", "Destino"),
                                        ),
                                )
                                .put("required", JSONArray().put("url")),
                        ),
                ),
        )

        val converted = client.convertOpenAiToolsToGemini(openAiTools)
        assertEquals(1, converted.length())
        val fn = converted.getJSONObject(0)
        assertEquals("open_url", fn.getString("name"))
        val params = fn.getJSONObject("parameters")
        assertEquals("OBJECT", params.getString("type"))
        assertFalse(params.has("additionalProperties"))
        assertFalse(params.has("\$schema"))
        val urlProp = params.getJSONObject("properties").getJSONObject("url")
        assertEquals("STRING", urlProp.getString("type"))
        assertFalse(urlProp.has("default"))
    }

    @Test
    fun isTransientError_neverRetriesAuthErrors() {
        assertFalse(GeminiRestClient.isTransientError(RuntimeException("API Key de Gemini inválida (401)")))
        assertFalse(GeminiRestClient.isTransientError(RuntimeException("API Key sin permiso (403)")))
        assertTrue(GeminiRestClient.isTransientError(RuntimeException("Cuota o límite alcanzado (429)")))
        assertTrue(GeminiRestClient.isTransientError(RuntimeException("Modelo no encontrado (404)")))
        assertTrue(GeminiRestClient.isTransientError(RuntimeException("Service unavailable (503)")))
    }
}
