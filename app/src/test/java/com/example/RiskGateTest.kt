package com.example

import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pruebas del Sentinel (Fase 3.0): clasificación estática y dinámica de riesgo,
 * modos de aprobación y claves de permiso.
 */
class RiskGateTest {

    private fun args(vararg pairs: Pair<String, String>): Map<String, kotlinx.serialization.json.JsonElement> =
        pairs.associate { (k, v) -> k to JsonPrimitive(v) }

    @Test
    fun `read-only tools are safe`() {
        assertEquals(RiskLevel.SAFE, RiskGate.assess("web_search", args("query" to "clima")))
        assertEquals(RiskLevel.SAFE, RiskGate.assess("tasks_list", emptyMap()))
        assertEquals(RiskLevel.SAFE, RiskGate.assess("memory_read", emptyMap()))
    }

    @Test
    fun `outgoing communication tools are sensitive`() {
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("notifications_reply", args("target" to "chat")))
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("email_action", args("action" to "send", "to" to "a@b.c")))
    }

    @Test
    fun `dynamic risk only raises, never lowers`() {
        // browser_interact es moderado por defecto; "submit" lo sube a sensible.
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("browser_interact", args("action" to "scroll_down")))
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("browser_interact", args("action" to "submit")))

        // android_action es moderado; compartir/marcar/preparar correo lo suben.
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("android_action", args("action" to "timer")))
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("android_action", args("action" to "share")))
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("android_action", args("action" to "dial")))

        // Un tool sensible no puede bajar con argumentos.
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("email_action", args("action" to "draft")))
    }

    @Test
    fun `unknown tools default to moderate`() {
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("tool_del_futuro", emptyMap()))
    }

    @Test
    fun `writing or deleting skills always requires approval`() {
        // Guardar/borrar skills es vector de inyección de instrucciones: siempre sensible.
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("create_skill", args("name" to "x")))
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("update_skill", args("name" to "x")))
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("delete_skill", args("name" to "x")))
        assertEquals(true, RiskGate.needsApproval(RiskLevel.SENSITIVE, "balanced"))
        // Salvo en modo allow all, que deja fuera todas las seguridades.
        assertEquals(false, RiskGate.needsApproval(RiskLevel.SENSITIVE, "allow_all"))
    }

    @Test
    fun `approval modes`() {
        // cautious: pregunta moderado y sensible
        assertEquals(true, RiskGate.needsApproval(RiskLevel.MODERATE, "cautious"))
        assertEquals(true, RiskGate.needsApproval(RiskLevel.SENSITIVE, "cautious"))
        // balanced (defecto): solo sensible
        assertEquals(false, RiskGate.needsApproval(RiskLevel.MODERATE, "balanced"))
        assertEquals(true, RiskGate.needsApproval(RiskLevel.SENSITIVE, "balanced"))
        // allow_all: deja fuera todas las seguridades
        assertEquals(false, RiskGate.needsApproval(RiskLevel.SENSITIVE, "allow_all"))
        assertEquals(false, RiskGate.needsApproval(RiskLevel.MODERATE, "allow_all"))
    }

    @Test
    fun `grant key binds tool to its destination`() {
        assertEquals("browser_interact:submit", RiskGate.grantKey("browser_interact", args("action" to "submit")))
        assertEquals("web_fetch", RiskGate.grantKey("web_fetch", args("url" to "https://x.cl")))
    }
}
