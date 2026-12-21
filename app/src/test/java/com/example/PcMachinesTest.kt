package com.example

import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import com.example.capabilities.pc.PcSsh
import com.example.capabilities.pc.PcTarget
import com.example.capabilities.pc.PcTargetsJson
import com.example.capabilities.pc.TargetResolution
import com.example.capabilities.pc.buildPcTarget
import com.example.capabilities.pc.resolveTarget
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de las máquinas Linux (SSH) de la PC de MUR: resolución de destinos,
 * serialización, normalización, sondeo de puertos y fallos de conexión legibles.
 */
class PcMachinesTest {

    private fun target(name: String, id: String = name.lowercase(), host: String = "servidor.cl", port: Int = 22) =
        PcTarget(id = id, name = name, host = host, port = port, username = "mur", password = "secreta")

    // --- Resolución de destinos ---

    @Test
    fun `no targets means none configured`() {
        assertEquals(TargetResolution.NoneConfigured, resolveTarget(emptyList(), ""))
        assertEquals(TargetResolution.NoneConfigured, resolveTarget(emptyList(), "algo"))
    }

    @Test
    fun `single target is used when the query is empty`() {
        val only = target("Termux", host = "127.0.0.1", port = 8022)
        assertEquals(TargetResolution.Found(only), resolveTarget(listOf(only), ""))
        assertEquals(TargetResolution.Found(only), resolveTarget(listOf(only), "   "))
    }

    @Test
    fun `several targets with empty query force a choice`() {
        val a = target("Termux")
        val b = target("Trabajo")
        assertEquals(TargetResolution.NeedChoice(listOf(a, b)), resolveTarget(listOf(a, b), ""))
    }

    @Test
    fun `query matches by name id or host ignoring case`() {
        val a = target("Termux", id = "abc123", host = "127.0.0.1")
        val b = target("Trabajo", id = "xyz789", host = "srv.ejemplo.cl")
        assertEquals(TargetResolution.Found(a), resolveTarget(listOf(a, b), "termux"))
        assertEquals(TargetResolution.Found(a), resolveTarget(listOf(a, b), "ABC123"))
        assertEquals(TargetResolution.Found(b), resolveTarget(listOf(a, b), "srv.ejemplo"))
        val missing = resolveTarget(listOf(a, b), "no-existe")
        assertTrue(missing is TargetResolution.NotFound)
        assertEquals("no-existe", (missing as TargetResolution.NotFound).query)
        assertEquals(listOf(a, b), missing.targets)
    }

    // --- Serialización ---

    @Test
    fun `targets json roundtrips and tolerates garbage`() {
        val list = listOf(target("Termux", host = "127.0.0.1", port = 8022), target("Trabajo"))
        val encoded = PcTargetsJson.encode(list)
        assertEquals(list, PcTargetsJson.decode(encoded))
        assertEquals(emptyList<PcTarget>(), PcTargetsJson.decode(""))
        assertEquals(emptyList<PcTarget>(), PcTargetsJson.decode("{no-es-json"))
    }

    // --- Normalización ---

    @Test
    fun `target normalization fills defaults and clamps the port`() {
        val termux = buildPcTarget("", "", 0, " u0_a123 ", "p", "", "termux")
        assertEquals("Termux", termux.name)
        assertEquals("127.0.0.1", termux.host)
        assertEquals(22, termux.port)
        assertEquals("u0_a123", termux.username)
        assertEquals("termux", termux.kind)

        val autoTermux = buildPcTarget("Mi Termux", "127.0.0.1", 8022, "u", "p", "", "server")
        assertEquals("termux", autoTermux.kind) // localhost:8022 se detecta como Termux

        val servidor = buildPcTarget("", "srv.cl", 99999, "u", "p", "  PEM ", "server")
        assertEquals("servidor", servidor.name)
        assertEquals(22, servidor.port) // puerto inválido → 22
        assertEquals("PEM", servidor.privateKey)
    }

    // --- Conexión SSH ---

    @Test
    fun `closed local ports are detected as closed`() {
        assertFalse(PcSsh.portOpen("127.0.0.1", 1, timeoutMs = 500))
    }

    @Test
    fun `blank commands never open a connection`() = runBlocking {
        val bogus = target("Bogus", host = "host-que-no-existe.invalid")
        val result = PcSsh.exec(bogus, "   ")
        assertEquals(-1, result.exitCode)
        assertEquals("No hay comando que ejecutar.", result.output)
    }

    @Test
    fun `refused connections fail gracefully with a readable message`() = runBlocking {
        // Nada escucha en 127.0.0.1:1 → conexión rechazada al instante, sin lanzar.
        val refused = target("Local cerrado", host = "127.0.0.1", port = 1)
        val result = PcSsh.exec(refused, "echo hola", timeoutMs = 8_000L)
        assertEquals(-1, result.exitCode)
        assertFalse(result.timedOut)
        val output = result.output.lowercase()
        assertTrue(
            "Mensaje ilegible: ${result.output}",
            listOf("escucha", "rechazada", "refused", "no pude", "conectar", "timeout").any { it in output },
        )
    }

    // --- Sentinel ---

    @Test
    fun `ssh tools follow the sentinel policy`() {
        val args = mapOf("command" to JsonPrimitive("echo hola"))
        assertEquals(RiskLevel.SENSITIVE, RiskGate.assess("pc_ssh", args))
        assertEquals(RiskLevel.SAFE, RiskGate.assess("pc_machines", emptyMap()))
        // El permiso se liga a la tool; sin acción, la clave es el nombre.
        assertEquals("pc_ssh", RiskGate.grantKey("pc_ssh", args))
    }
}