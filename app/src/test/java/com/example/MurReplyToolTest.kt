package com.example

import com.example.data.MurReplyTool
import com.example.data.PendingActionDetector
import com.example.domain.DirectorParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Herramienta de cierre explícito mur_reply: su esquema y la conversión de sus argumentos
 * al objeto JSON final que consume [DirectorParser].
 */
class MurReplyToolTest {

    @Test
    fun `esquema declara mur_reply con reply obligatorio`() {
        val spec = MurReplyTool.openAiSpec()
        assertEquals("function", spec.optString("type"))
        val fn = spec.optJSONObject("function")
        assertNotNull(fn)
        assertEquals(MurReplyTool.NAME, fn!!.optString("name"))
        val params = fn.optJSONObject("parameters")
        assertNotNull(params)
        val required = params!!.optJSONArray("required")!!
        assertTrue(required.length() == 1 && required.optString(0) == "reply")
        val props = params.optJSONObject("properties")
        assertTrue(props!!.has("reply"))
        assertTrue(props.has("emotion"))
        assertTrue(props.has("gestures"))
        assertTrue(props.has("body"))
    }

    @Test
    fun `construye el JSON final desde argumentos estructurados`() {
        val raw = JSONObject()
            .put("reply", "Listo, ya revisé tu correo y tienes dos mensajes nuevos.")
            .put("emotion", "happy")
            .put("gestures", JSONArray().put(JSONObject().put("word", "listo").put("name", "ok").put("intensity", 0.8)))
            .put("body", JSONObject().put("head", "asentir").put("gaze", "persona").put("posture", "erguida"))
            .put("porque", "tarea completada")
            .toString()

        val finalJson = MurReplyTool.buildFinalJson(raw)
        assertNotNull(finalJson)
        assertEquals("happy", finalJson!!.optString("emotion"))
        assertEquals("tarea completada", finalJson.optString("porque"))
        val director = DirectorParser.parseDirector(finalJson.toString())
        assertTrue("Listo" in director.reply)
        assertTrue(director.gestures.isNotEmpty())
    }

    @Test
    fun `acepta el JSON final envuelto como string en json`() {
        val inner = JSONObject()
            .put("reply", "Hola, aquí estoy contigo.")
            .put("emotion", "neutral")
        val raw = JSONObject().put("json", inner.toString()).toString()
        val finalJson = MurReplyTool.buildFinalJson(raw)
        assertNotNull(finalJson)
        assertEquals("Hola, aquí estoy contigo.", finalJson!!.optString("reply"))
    }

    @Test
    fun `normaliza bones y morphs en lista al mapa que espera DirectorParser`() {
        val raw = JSONObject()
            .put("reply", "Mira esta postura.")
            .put("emotion", "neutral")
            .put(
                "body",
                JSONObject()
                    .put("head", "asentir")
                    .put(
                        "pose",
                        JSONObject()
                            .put("name", "saludo")
                            .put(
                                "bones",
                                JSONArray()
                                    .put(JSONObject().put("bone", "RightArm").put("x", -0.45).put("y", 0.1).put("z", -0.35))
                                    .put(JSONObject().put("bone", "RightForeArm").put("y", 0.8)),
                            )
                            .put(
                                "morphs",
                                JSONArray()
                                    .put(JSONObject().put("name", "mouthSmileLeft").put("value", 0.4))
                                    .put(JSONObject().put("name", "browInnerUp").put("v", 0.35)),
                            ),
                    ),
            )
            .toString()

        val finalJson = MurReplyTool.buildFinalJson(raw)
        assertNotNull(finalJson)
        val pose = finalJson!!.optJSONObject("body")!!.optJSONObject("pose")!!
        val bones = pose.optJSONObject("bones")
        assertNotNull("bones debe ser un mapa", bones)
        assertTrue(bones!!.has("RightArm"))
        assertTrue(bones.has("RightForeArm"))
        assertEquals(-0.45, bones.getJSONObject("RightArm").optDouble("x"), 0.0001)
        val morphs = pose.optJSONObject("morphs")
        assertNotNull("morphs debe ser un mapa", morphs)
        assertEquals(0.4, morphs!!.optDouble("mouthSmileLeft"), 0.0001)
        assertEquals(0.35, morphs.optDouble("browInnerUp"), 0.0001)

        val director = DirectorParser.parseDirector(finalJson.toString())
        assertEquals("saludo", director.body?.pose?.name)
        assertTrue(director.body?.pose?.bones?.containsKey("RightArm") == true)
    }

    @Test
    fun `sin reply devuelve null para rechazar el cierre`() {
        assertNull(MurReplyTool.buildFinalJson("{}"))
        assertNull(MurReplyTool.buildFinalJson("{\"emotion\":\"happy\"}"))
        assertNull(MurReplyTool.buildFinalJson("no es json"))
        assertNull(MurReplyTool.buildFinalJson(""))
    }

    @Test
    fun `un cierre que anuncia una accion es detectable para rechazarlo`() {
        val pending = MurReplyTool.buildFinalJson(
            JSONObject().put("reply", "Voy a ajustar la pose para que quede perfecta.").toString(),
        )
        assertNotNull(pending)
        assertTrue(PendingActionDetector.looksLikePendingAction(pending.toString()))

        val done = MurReplyTool.buildFinalJson(
            JSONObject().put("reply", "Listo, ya ajusté la pose y quedó perfecta.").toString(),
        )
        assertNotNull(done)
        assertFalse(PendingActionDetector.looksLikePendingAction(done.toString()))
    }
}
