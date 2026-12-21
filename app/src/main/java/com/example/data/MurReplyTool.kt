package com.example.data

import com.example.domain.DirectorParser
import com.example.domain.Emotion
import org.json.JSONArray
import org.json.JSONObject

/**
 * Herramienta de CIERRE EXPLÍCITO del turno (`mur_reply`).
 *
 * Sigue el patrón de los harness maduros (FinishAction de OpenHands, `exit` de SWE-agent,
 * `output_type`/final tool de OpenAI Agents SDK): el turno no termina porque el modelo
 * "escribió texto", sino porque invoca esta función con la respuesta final. Así la
 * narración intermedia ("voy a…", "déjame…") deja de poder cerrar el turno y el payload
 * final se puede validar (si falta `reply` o llega mal formado, se le responde con el error
 * y el bucle sigue, como el FormatError de SWE-agent).
 *
 * Esquema plano/estándar (sin mapas dinámicos) para que lo acepten tanto proveedores
 * OpenAI-compatibles como Gemini: `body.pose.bones` y `body.pose.morphs` viajan como
 * listas y aquí se normalizan al mapa que espera [DirectorParser].
 */
object MurReplyTool {

    const val NAME = "mur_reply"

    /** Declaración en formato OpenAI (GeminiRestClient la convierte con convertOpenAiToolsToGemini). */
    fun openAiSpec(): JSONObject {
        val gestureItem = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("word", JSONObject().put("type", "string").put("description", "Palabra exacta de tu reply a la que acompaña el gesto."))
                    .put("name", JSONObject().put("type", "string").put("description", "Nombre del gesto permitido (ej. saludar, ok, palma_arriba, pensar)."))
                    .put("intensity", JSONObject().put("type", "number").put("description", "Intensidad 0.3 a 1.0."))
                    .put("side", JSONObject().put("type", "string").put("description", "left, right o both.")),
            )
            .put("required", JSONArray().put("name"))

        val boneItem = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("bone", JSONObject().put("type", "string").put("description", "Hueso real: RightArm, LeftArm, Head, RightForeArm, Hips…"))
                    .put("x", JSONObject().put("type", "number").put("description", "Rotación en x."))
                    .put("y", JSONObject().put("type", "number").put("description", "Rotación en y."))
                    .put("z", JSONObject().put("type", "number").put("description", "Rotación en z."))
                    .put("unit", JSONObject().put("type", "string").put("description", "rad (por defecto) o deg.")),
            )
            .put("required", JSONArray().put("bone").put("x").put("y").put("z"))

        val morphItem = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("name", JSONObject().put("type", "string").put("description", "Morph ARKit (ej. mouthSmileLeft)."))
                    .put("value", JSONObject().put("type", "number").put("description", "Valor 0.0 a 1.0.")),
            )
            .put("required", JSONArray().put("name").put("value"))

        val poseObj = JSONObject()
            .put("type", "object")
            .put("description", "Postura corporal completa opcional.")
            .put(
                "properties",
                JSONObject()
                    .put("name", JSONObject().put("type", "string").put("description", "Nombre corto de la pose."))
                    .put(
                        "bones",
                        JSONObject()
                            .put("type", "array")
                            .put("description", "Rotaciones de huesos de la pose.")
                            .put("items", boneItem),
                    )
                    .put(
                        "morphs",
                        JSONObject()
                            .put("type", "array")
                            .put("description", "Blendshapes faciales de la pose.")
                            .put("items", morphItem),
                    ),
            )

        val bodyObj = JSONObject()
            .put("type", "object")
            .put("description", "Dirección escénica de tu cuerpo.")
            .put(
                "properties",
                JSONObject()
                    .put("head", JSONObject().put("type", "string").put("description", DirectorParser.ALLOWED_HEAD.joinToString(", ")))
                    .put("gaze", JSONObject().put("type", "string").put("description", DirectorParser.ALLOWED_GAZE.joinToString(", ")))
                    .put("posture", JSONObject().put("type", "string").put("description", DirectorParser.ALLOWED_POSTURE.joinToString(", ")))
                    .put("side", JSONObject().put("type", "string").put("description", "left, right o both."))
                    .put("pose", poseObj),
            )

        val feelObj = JSONObject()
            .put("type", "object")
            .put("description", "Deltas de ánimo (-0.5 a 0.5).")
            .put(
                "properties",
                JSONObject()
                    .put("valencia", JSONObject().put("type", "number"))
                    .put("tension", JSONObject().put("type", "number"))
                    .put("energia", JSONObject().put("type", "number"))
                    .put("vinculo", JSONObject().put("type", "number")),
            )

        val properties = JSONObject()
            .put("reply", JSONObject().put("type", "string").put("description", "Tu respuesta hablada final para la persona (1 a 3 oraciones naturales, sin markdown)."))
            .put("emotion", JSONObject().put("type", "string").put("description", "Tu emoción: " + Emotion.entries.joinToString(", ") { it.id }))
            .put("gestures", JSONObject().put("type", "array").put("description", "0 a 3 gestos ligados a palabras de reply.").put("items", gestureItem))
            .put("body", bodyObj)
            .put("feel", feelObj)
            .put("porque", JSONObject().put("type", "string").put("description", "Motivo breve interno de tu respuesta."))

        return JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", NAME)
                    .put(
                        "description",
                        "CIERRA el turno entregando tu respuesta final hablada (reply), tu emoción y tu cuerpo. " +
                            "Llámala SIEMPRE para cerrar: primero ejecuta las herramientas de acción que necesites y, " +
                            "cuando tengas el resultado real, cierra con mur_reply. Esta herramienta NO ejecuta acciones.",
                    )
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "object")
                            .put("properties", properties)
                            .put("required", JSONArray().put("reply")),
                    ),
            )
    }

    /**
     * Convierte los argumentos crudos de la llamada a [NAME] en el objeto JSON final que
     * consume DirectorParser. Devuelve null si no hay un `reply` utilizable (payload inválido).
     *
     * Acepta:
     *  - argumentos estructurados: {"reply": "...", "emotion": "...", "body": {...}, ...}
     *  - un envoltorio de texto: {"json": "{...JSON final completo...}"}
     *  - bones/morphs como lista [{bone,x,y,z}] / [{name,value}] o ya como mapa.
     */
    fun buildFinalJson(rawArgsJson: String): JSONObject? {
        val args = runCatching { JSONObject(rawArgsJson.ifBlank { "{}" }) }.getOrNull() ?: return null

        // Variante tolerante: el JSON final viaja como string en "json"/"final_json"/"payload".
        val wrapped = listOf("json", "final_json", "payload")
            .map { args.optString(it, "").trim() }
            .firstOrNull { it.startsWith("{") }
        if (wrapped != null) {
            val inner = runCatching { JSONObject(wrapped) }.getOrNull()
            if (inner != null && firstReply(inner).isNotBlank()) return normalize(inner)
        }

        if (firstReply(args).isNotBlank()) return normalize(args)
        return null
    }

    /** Objeto de error que se devuelve al modelo cuando la llamada a mur_reply no trae reply. */
    fun invalidReplyToolMessage(): String = com.example.data.ChatHarnessPolicy.INVALID_REPLY_TOOL

    private fun firstReply(obj: JSONObject): String =
        obj.optString("reply", obj.optString("text", obj.optString("message", ""))).trim()

    private fun normalize(src: JSONObject): JSONObject {
        val out = JSONObject()
        out.put("reply", firstReply(src))
        src.opt("emotion")?.let { out.put("emotion", it) }
        if (src.has("gestures")) out.put("gestures", src.opt("gestures"))
        normalizeBody(src.opt("body"))?.let { out.put("body", it) }
        if (src.has("feel")) out.put("feel", src.opt("feel"))
        if (src.has("porque")) out.put("porque", src.opt("porque"))
        if (src.has("intensity")) out.put("intensity", src.opt("intensity"))
        return out
    }

    private fun normalizeBody(raw: Any?): JSONObject? {
        val body = asObject(raw) ?: return null
        val out = JSONObject(body.toString())
        val pose = asObject(body.opt("pose")) ?: return out
        val poseOut = JSONObject(pose.toString())

        val bonesArr = pose.optJSONArray("bones")
        if (bonesArr != null) {
            val bonesObj = JSONObject()
            for (i in 0 until bonesArr.length()) {
                val item = bonesArr.optJSONObject(i) ?: continue
                val bone = item.optString("bone", item.optString("name", "")).trim()
                if (bone.isBlank()) continue
                val rot = JSONObject()
                listOf("x", "y", "z").forEach { k -> if (item.has(k)) rot.put(k, item.opt(k)) }
                item.optString("unit", "").takeIf { it.isNotBlank() }?.let { rot.put("unit", it) }
                bonesObj.put(bone, rot)
            }
            poseOut.remove("bones")
            poseOut.put("bones", bonesObj)
        }

        val morphsArr = pose.optJSONArray("morphs")
        if (morphsArr != null) {
            val morphsObj = JSONObject()
            for (i in 0 until morphsArr.length()) {
                val item = morphsArr.optJSONObject(i) ?: continue
                val name = item.optString("name", "").trim()
                if (name.isBlank()) continue
                when {
                    item.has("value") -> morphsObj.put(name, item.opt("value"))
                    item.has("v") -> morphsObj.put(name, item.opt("v"))
                }
            }
            poseOut.remove("morphs")
            poseOut.put("morphs", morphsObj)
        }

        out.remove("pose")
        out.put("pose", poseOut)
        return out
    }

    private fun asObject(raw: Any?): JSONObject? = when (raw) {
        null, JSONObject.NULL -> null
        is JSONObject -> raw
        is String -> runCatching { JSONObject(raw) }.getOrNull()
        else -> null
    }
}
