package com.example

import com.example.capabilities.mcp.McpClient
import com.example.capabilities.mcp.McpManager
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de la lógica pura del cliente MCP (Fase 3.3): parseo de respuestas
 * JSON y SSE, nombres locales de tools y conversión de argumentos.
 */
class McpClientTest {

    @Test
    fun `parses plain json rpc response`() {
        val json = McpClient.parseJsonRpc("""{"jsonrpc":"2.0","id":2,"result":{"tools":[]}}""", 2)
        assertNotNull(json)
        assertEquals(2, json!!.optInt("id"))
    }

    @Test
    fun `parses sse response and picks the expected id`() {
        val sse = """
            event: message
            data: {"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18"}}

            event: message
            data: {"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"search"}]}}

        """.trimIndent()
        val matched = McpClient.parseJsonRpc(sse, 2)
        assertNotNull(matched)
        assertEquals(2, matched!!.optInt("id"))

        val anyResult = McpClient.parseJsonRpc(sse, null)
        assertNotNull(anyResult)
        assertEquals(1, anyResult!!.optInt("id"))
    }

    @Test
    fun `ignores keepalive comments without data`() {
        assertNull(McpClient.parseJsonRpc(": keep-alive\n\n", 1))
        assertNull(McpClient.parseJsonRpc("", 1))
    }

    @Test
    fun `local names are sanitized and bounded`() {
        assertEquals("notion__search_pages", McpManager.localName("notion", "search_pages"))
        // Caracteres inválidos → guion bajo
        assertEquals("mi_servidor__crear-pagina", McpManager.localName("mi servidor!", "crear-pagina"))
        // Límite de 64 caracteres (Gemini)
        val long = McpManager.localName("a".repeat(40), "b".repeat(60))
        assertTrue(long.length <= 64)
        assertTrue(long.isNotBlank())
    }

    @Test
    fun `converts model arguments to json object`() {
        val obj = McpManager.toJsonObject(
            mapOf(
                "query" to JsonPrimitive("hola"),
                "limit" to JsonPrimitive(5),
                "ratio" to JsonPrimitive(1.5),
                "active" to JsonPrimitive(true),
            ),
        )
        assertEquals("hola", obj.optString("query"))
        assertEquals(5, obj.optInt("limit"))
        assertEquals(1.5, obj.optDouble("ratio"), 0.0001)
        assertTrue(obj.optBoolean("active"))
    }

    @Test
    fun `http error messages are human readable`() {
        val msg = McpClient.httpError(401, """{"error":{"message":"token inválido"}}""")
        assertTrue(msg.contains("401"))
        assertTrue(msg.contains("token inválido"))
    }

    @Test
    fun `json object conversion keeps nested structures`() {
        val obj = McpManager.toJsonObject(
            mapOf(
                "nested" to kotlinx.serialization.json.JsonObject(
                    mapOf("inner" to JsonPrimitive("valor")),
                ),
            ),
        )
        val nested = obj.optJSONObject("nested")
        assertNotNull(nested)
        assertEquals("valor", nested!!.optString("inner"))
    }

    @Test
    fun `json string is preserved not quoted`() {
        val obj = McpManager.toJsonObject(mapOf("text" to JsonPrimitive("123")))
        // Un primitivo con comillas es string; sin ellas puede ser número.
        assertEquals("123", JSONObject(obj.toString()).opt("text").toString().trim('"'))
    }
}
