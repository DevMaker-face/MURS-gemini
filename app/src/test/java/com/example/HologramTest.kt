package com.example

import com.example.ui.hologram.HologramBus
import com.example.ui.hologram.HologramFormatter
import com.example.ui.hologram.HologramSessionLogic
import com.example.ui.hologram.HoloLine
import com.example.ui.hologram.HoloLineKind
import com.example.ui.hologram.HologramSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pruebas del holograma de la PC de MUR: formateo puro de las llamadas de
 * tools, lógica de visibilidad (auto-ocultado, pin, apagado) y el bus de
 * estados que alimenta la proyección.
 */
class HologramTest {

    @Before
    fun resetBus() {
        HologramBus.clear()
        HologramBus.setEnabled(true)
    }

    // --- Formateador (puro) ---

    @Test
    fun `pc tool calls become holographic lines`() {
        val file = HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "pc_file", action = "write", path = "informe.md"))
        assertEquals("escribiendo informe.md", file?.text)
        assertEquals(HoloLineKind.FILE, file?.kind)

        val run = HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "pc_run", path = "calculo.js", machine = "Termux"))
        assertEquals("ejecutando calculo.js en Termux (Linux real)", run?.text)
        assertEquals(HoloLineKind.COMMAND, run?.kind)
        assertEquals("Termux", run?.machine)

        val local = HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "pc_run", path = "saludo.sh"))
        assertEquals("ejecutando saludo.sh en mi PC", local?.text)
        assertNull(local?.machine)

        val doc = HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "pc_doc", filename = "carta", format = "pdf"))
        assertEquals("componiendo carta.pdf", doc?.text)
        assertEquals(HoloLineKind.DOC, doc?.kind)

        val ssh = HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "pc_ssh", target = "servidor", command = "npm run build"))
        assertEquals("ssh servidor: npm run build", ssh?.text)
        assertEquals("servidor", ssh?.machine)
    }

    @Test
    fun `model and scan tools are projected too`() {
        assertEquals("revisando mi registro de modelos", HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "model_catalog"))?.text)
        assertEquals("clasificando capacidades de llama-3.3", HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "model_classify", model = "llama-3.3"))?.text)
        assertEquals("delegando subtarea en flux-dev", HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "model_delegate", model = "flux-dev"))?.text)
        assertEquals("escaneando máquinas Linux", HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "pc_machines"))?.text)
        assertEquals("abriendo mi ventana de PC", HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "pc_open"))?.text)
        // Tools ajenas a la PC no se proyectan.
        assertNull(HologramFormatter.commandLine(HologramFormatter.ToolCall(tool = "web_search")))
    }

    @Test
    fun `results keep only the first useful line`() {
        assertEquals("Documento creado: carta.pdf", HologramFormatter.resultLine("Documento creado: carta.pdf\nmás cosas"))
        assertNull(HologramFormatter.resultLine("   \n  "))
        assertEquals(HoloLineKind.ERROR, HologramFormatter.resultKind("No se pudo escribir: ruta fuera"))
        assertEquals(HoloLineKind.ERROR, HologramFormatter.resultKind("[error] boom"))
        assertEquals(HoloLineKind.ERROR, HologramFormatter.resultKind("salida\n[código de salida: 1]"))
        assertEquals(HoloLineKind.SUCCESS, HologramFormatter.resultKind("Documento creado en tu PC"))
        assertEquals(HoloLineKind.OUTPUT, HologramFormatter.resultKind("hola desde el script"))
    }

    // --- Lógica de visibilidad (pura) ---

    @Test
    fun `visibility follows pin activity and enable`() {
        val now = 10_000L
        val recent = HologramSession(active = true, lastEventAt = now - 1_000)
        val stale = HologramSession(active = true, lastEventAt = now - HologramSessionLogic.AUTO_HIDE_MS - 1)
        val idle = HologramSession(active = false)
        val pinned = HologramSession(pinned = true)

        assertTrue(HologramSessionLogic.isVisible(recent, now, enabled = true))
        assertFalse(HologramSessionLogic.isVisible(stale, now, enabled = true))
        assertFalse(HologramSessionLogic.isVisible(idle, now, enabled = true))
        assertTrue(HologramSessionLogic.isVisible(pinned, now, enabled = true))
        // El interruptor de apagado manda sobre todo.
        assertFalse(HologramSessionLogic.isVisible(pinned, now, enabled = false))
        assertFalse(HologramSessionLogic.isVisible(recent, now, enabled = false))
    }

    @Test
    fun `feed is capped to the last lines`() {
        val old = (1..70).map { HoloLine(id = it.toLong(), text = "linea $it", kind = HoloLineKind.INFO, at = it.toLong()) }
        val fresh = HologramSessionLogic.append(old, listOf(HoloLine(71, "nueva", HoloLineKind.COMMAND, 71)))
        assertEquals(HologramSessionLogic.MAX_LINES, fresh.size)
        assertEquals("nueva", fresh.last().text)
        assertEquals("linea 12", fresh.first().text)
    }

    // --- Bus de estados ---

    @Test
    fun `post activates the session with machine and result preview`() {
        HologramBus.post(
            text = "ejecutando calculo.js en Termux (Linux real)",
            kind = HoloLineKind.COMMAND,
            machine = "Termux",
            result = "resultado: 42\nsegunda línea",
        )
        val session = HologramBus.session.value
        assertTrue(session.active)
        assertEquals("Termux", session.machine)
        assertEquals(1L, session.eventCount)
        assertEquals(2, session.lines.size)
        assertEquals("ejecutando calculo.js en Termux (Linux real)", session.lines[0].text)
        assertEquals(HoloLineKind.COMMAND, session.lines[0].kind)
        assertEquals("resultado: 42", session.lines[1].text)
        assertEquals(HoloLineKind.OUTPUT, session.lines[1].kind)
    }

    @Test
    fun `pin and disable control the session`() {
        HologramBus.post(text = "trabajo", machine = "servidor")
        HologramBus.setPinned(true)
        assertTrue(HologramBus.session.value.pinned)
        HologramBus.setEnabled(false)
        val session = HologramBus.session.value
        assertFalse(session.pinned)
        assertFalse(session.active)
        assertFalse(HologramBus.enabled.value)
    }

    @Test
    fun `blank posts are ignored`() {
        val before = HologramBus.session.value.eventCount
        HologramBus.post(text = "   ")
        assertEquals(before, HologramBus.session.value.eventCount)
    }
}