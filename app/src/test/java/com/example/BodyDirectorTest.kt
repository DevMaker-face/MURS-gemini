package com.example

import com.example.domain.DirectorParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pruebas del parse de directivas corporales (ahora emitidas por el mismo
 * modelo único junto con la respuesta hablada).
 */
class BodyDirectorTest {

    @Test
    fun `body directive parses from json fences or prose`() {
        val json = """{"body":{"head":"asentir","gaze":"persona","posture":"erguida","pose":{"name":"saludo","bones":{"LeftArm":{"x":0.4,"y":0,"z":0.2}},"morphs":{"mouthSmile":0.8}}}}"""
        val directive = DirectorParser.parseBodyDirective(json)
        assertNotNull(directive)
        assertEquals("asentir", directive?.head)
        assertEquals("persona", directive?.gaze)
        assertEquals(0.4f, directive?.pose?.bones?.get("LeftArm")?.x ?: -1f, 0.001f)
        assertEquals(0.8f, directive?.pose?.morphs?.get("mouthSmile") ?: -1f, 0.001f)

        val fenced = DirectorParser.parseBodyDirective("Aquí tienes:\n```json\n$json\n```")
        assertNotNull(fenced)
        assertEquals("asentir", fenced?.head)

        val prose = DirectorParser.parseBodyDirective("Claro! $json ESPERANDO")
        assertNotNull(prose)
        assertEquals("asentir", prose?.head)
    }

    @Test
    fun `garbage and empty bodies produce no directive`() {
        assertNull(DirectorParser.parseBodyDirective(""))
        assertNull(DirectorParser.parseBodyDirective("no soy json"))
        assertNull(DirectorParser.parseBodyDirective("""{"body":{}}"""))
        assertNull(DirectorParser.parseBodyDirective("""{"reply":"hola"}"""))
    }

    @Test
    fun `unknown bones leave the pose out but keep valid directives`() {
        val raw = """{"body":{"head":"negar","pose":{"name":"x","bones":{"TailFin":{"x":0.1,"y":0,"z":0}}}}}"""
        val directive = DirectorParser.parseBodyDirective(raw)
        assertNotNull(directive)
        assertEquals("negar", directive?.head)
        assertNull(directive?.pose) // solo huesos desconocidos → sin pose
    }
}