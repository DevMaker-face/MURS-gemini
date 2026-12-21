package com.example

import com.example.data.ChatHarnessPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reglas del arnés de chat (finish_reason / turno vacío / tool_calls perdido / presupuesto
 * de reintentos). Fijan el comportamiento que los harnesses maduros usan para no cerrar un
 * turno en silencio cuando el modelo no terminó de verdad.
 */
class ChatHarnessPolicyTest {

    @Test
    fun `detecta corte por longitud en ambos proveedores`() {
        assertTrue(ChatHarnessPolicy.isTruncated("length"))
        assertTrue(ChatHarnessPolicy.isTruncated("MAX_TOKENS"))
        assertFalse(ChatHarnessPolicy.isTruncated("stop"))
        assertFalse(ChatHarnessPolicy.isTruncated("STOP"))
        assertFalse(ChatHarnessPolicy.isTruncated(null))
    }

    @Test
    fun `detecta tool_calls anunciado sin llama recibida`() {
        assertTrue(ChatHarnessPolicy.claimsToolCallsWithoutCalls(0, "tool_calls"))
        assertTrue(ChatHarnessPolicy.claimsToolCallsWithoutCalls(0, "tool_use"))
        assertTrue(ChatHarnessPolicy.claimsToolCallsWithoutCalls(0, "function_call"))
        // Si SÍ llegó la llamada, no es un tool-call perdido.
        assertFalse(ChatHarnessPolicy.claimsToolCallsWithoutCalls(1, "tool_calls"))
        // Un stop normal no finge tool calls.
        assertFalse(ChatHarnessPolicy.claimsToolCallsWithoutCalls(0, "stop"))
        assertFalse(ChatHarnessPolicy.claimsToolCallsWithoutCalls(0, null))
    }

    @Test
    fun `turno vacio solo cuando no hay texto ni herramientas`() {
        assertTrue(ChatHarnessPolicy.isEmptyTurn(hasVisibleText = false, hasToolCalls = false))
        assertFalse(ChatHarnessPolicy.isEmptyTurn(hasVisibleText = true, hasToolCalls = false))
        assertFalse(ChatHarnessPolicy.isEmptyTurn(hasVisibleText = false, hasToolCalls = true))
    }

    @Test
    fun `presupuesto de reintentos acotado`() {
        assertTrue(ChatHarnessPolicy.canRetry(0))
        assertTrue(ChatHarnessPolicy.canRetry(ChatHarnessPolicy.MAX_TURN_RETRIES - 1))
        assertFalse(ChatHarnessPolicy.canRetry(ChatHarnessPolicy.MAX_TURN_RETRIES))
        assertEquals(2, ChatHarnessPolicy.MAX_TURN_RETRIES)
    }

    @Test
    fun `los empellones exigen ejecutar o cerrar con JSON`() {
        assertTrue("herramienta" in ChatHarnessPolicy.CONTINUE_AFTER_EMPTY.lowercase())
        assertTrue("json" in ChatHarnessPolicy.CONTINUE_AFTER_EMPTY.lowercase())
        assertTrue("longitud" in ChatHarnessPolicy.CONTINUE_AFTER_LENGTH.lowercase())
        assertTrue("herramienta" in ChatHarnessPolicy.RETRY_DROPPED_TOOL.lowercase())
        assertTrue("mur_reply" in ChatHarnessPolicy.REQUIRE_REPLY_TOOL)
        assertEquals(2, ChatHarnessPolicy.MAX_REPLY_NUDGES)
    }
}
