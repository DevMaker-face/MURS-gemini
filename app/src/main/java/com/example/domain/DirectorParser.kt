package com.example.domain

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI

/**
 * Normaliza y valida la respuesta del modelo (portado de server/director.mjs y body-control.mjs).
 */
object DirectorParser {

    val ALLOWED_HEAD = setOf("asentir", "negar", "inclinar", "mirar_arriba", "mirar_abajo", "mirar_lado")
    val ALLOWED_GAZE = setOf("persona", "lejos", "abajo", "arriba", "izquierda", "derecha")
    val ALLOWED_POSTURE = setOf("relajada", "erguida", "inclinada", "tensa")

    val ALLOWED_GESTURES = listOf(
        "handup", "thumbup", "thumbdown", "ok", "index", "side", "shrug", "namaste",
        "senalar", "brazo_perpendicular", "mano_corazon", "brazos_cruzados",
        "palma_arriba", "palma_alto", "saludar", "pensar", "brazos_abiertos",
        "empujar", "hombro_al_hombro", "dedo_corazon", "tocar_pantalla", "contar",
        "mirar_abajo", "mirar_arriba", "mirar_lado",
    )

    val KNOWN_BONES = setOf(
        "Hips", "Spine", "Spine1", "Spine2", "Neck", "Head",
        "LeftShoulder", "LeftArm", "LeftForeArm", "LeftHand",
        "RightShoulder", "RightArm", "RightForeArm", "RightHand",
        "LeftUpLeg", "LeftLeg", "LeftFoot", "LeftToeBase",
        "RightUpLeg", "RightLeg", "RightFoot", "RightToeBase",
        "LeftEye", "RightEye",
    ) + listOf("LeftHand", "RightHand").flatMap { side ->
        listOf("Thumb", "Index", "Middle", "Ring", "Pinky").flatMap { finger ->
            (1..3).map { seg -> "$side$finger$seg" }
        }
    }

    private val LEG_BONES = setOf("UpLeg", "Leg", "Foot", "ToeBase")

    fun limpiarHablado(texto: String): String {
        return texto
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
            .replace(Regex("__([^_]+)__"), "$1")
            .replace(Regex("^\\s*#{1,6}\\s*", RegexOption.MULTILINE), "")
            .replace(Regex("^\\s*[-*+]\\s+", RegexOption.MULTILINE), "")
            .replace(Regex("^\\s*\\d+[.)]\\s+", RegexOption.MULTILINE), "")
            .replace(Regex("\\s*:\\s*\\."), ".")
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("\\n{2,}"), ". ")
            .replace(Regex("\\s*\\.\\s*\\."), ".")
            .trim()
    }

    private fun extractBalancedJsonObjects(text: String): List<JSONObject> {
        val candidates = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inQuotes = false
        var escaped = false

        for (i in text.indices) {
            val ch = text[i]
            if (inQuotes) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inQuotes = false
                continue
            }
            when (ch) {
                '"' -> inQuotes = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 0 && start >= 0) {
                        candidates += text.substring(start, i + 1)
                        start = -1
                    } else if (depth < 0) {
                        depth = 0
                    }
                }
            }
        }

        return candidates.mapNotNull { candidate ->
            runCatching { JSONObject(candidate) }.getOrNull()
        }
    }

    fun stripReasoningTags(raw: String): String {
        return raw
            .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<think>[\\s\\S]*$", RegexOption.IGNORE_CASE), " ")
            .trim()
    }

    fun parseDirector(raw: String, fallbackText: String = "Estoy aquí. ¿Me dices algo?"): DirectorOutput {
        val text = stripReasoningTags(raw)
        val safeFallback = fallbackText.trim().ifBlank { "Estoy aquí. ¿Me dices algo?" }

        val fenced = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(text)
        val candidate = fenced?.groupValues?.getOrNull(1)?.trim() ?: text

        val data: JSONObject? = runCatching { JSONObject(candidate) }.getOrNull()
            ?: extractBalancedJsonObjects(text).firstOrNull { obj ->
                listOf("reply", "text", "message", "emotion", "gestures").any { obj.has(it) }
            }
            ?: extractBalancedJsonObjects(text).firstOrNull()

        if (data == null) {
            val plain = text
                .replace(Regex("```[\\s\\S]*?```"), "")
                .replace(Regex("[{}\\[\\]]"), "")
                .replace(Regex("^\\s*json\\s*:", RegexOption.IGNORE_CASE), "")
                .trim()
            val esAndamiaje = plain.isBlank() ||
                Regex("^\\s*[\"']?(reply|text|message|emotion|gestures)[\"']?\\s*[:=]\\s*[\"']?\\s*[\"']?\\s*[,}]?\\s*$", RegexOption.IGNORE_CASE)
                    .matches(plain) ||
                Regex("^\\s*[{|\\[][\\s\\S]*$").matches(text)
            return DirectorOutput(
                reply = if (esAndamiaje) safeFallback else limpiarHablado(plain),
                emotion = null,
                gestures = emptyList(),
                body = null,
                feel = FeelDelta(),
                intensity = null,
                porque = "",
                skill = "",
            )
        }

        val replyRaw = data.optString("reply", data.optString("text", data.optString("message", ""))).trim()
        val emotion = Emotion.fromId(data.optString("emotion", data.optString("mood", "")))
        val gestures = normalizeGestures(data.optJSONArray("gestures"))
        val body = normalizeBody(data.optJSONObject("body"))
        val feel = normalizeFeel(data.optJSONObject("feel"))
        val intensity = if (data.has("intensity") && !data.isNull("intensity")) {
            data.optDouble("intensity", Double.NaN).takeIf { !it.isNaN() }?.toFloat()?.coerceIn(0f, 1f)
        } else null
        val porque = data.optString("porque", data.optString("motivo", "")).trim().take(200)
        val skill = data.optString("skill", "").trim()

        return DirectorOutput(
            reply = if (replyRaw.isNotBlank()) limpiarHablado(replyRaw) else safeFallback,
            emotion = emotion,
            gestures = gestures,
            body = body,
            feel = feel,
            intensity = intensity,
            porque = porque,
            skill = skill,
        )
    }

    /**
     * Parse público solo-cuerpo para el canal dedicado de coreografía
     * (BodyDirector): extrae el objeto JSON y devuelve únicamente su
     * [BodyDirective]. Null si no hay body válido.
     */
    fun parseBodyDirective(raw: String): BodyDirective? {
        val text = stripReasoningTags(raw)
        if (text.isBlank()) return null
        val fenced = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(text)
        val candidate = (fenced?.groupValues?.getOrNull(1) ?: text).trim()
        val data = runCatching { JSONObject(candidate) }.getOrNull()
            ?: extractBalancedJsonObjects(text).firstOrNull()
            ?: return null
        return normalizeBody(data.optJSONObject("body"))
    }

    private fun normalizeName(value: String): String =
        value.trim().lowercase()
            .replace(Regex("[^a-z0-9_-]+"), "_")
            .trim('_')
            .take(40)

    private fun normalizeGestures(arr: JSONArray?): List<GestureSpec> {
        if (arr == null) return emptyList()
        val out = mutableListOf<GestureSpec>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = normalizeName(obj.optString("name", obj.optString("gesture", "")))
            if (name.isBlank() || name == "none") continue
            val word = obj.optString("word", obj.optString("anchor", ""))
                .trim()
                .lowercase()
                .replace(Regex("[^\\p{L}\\p{N}\\s-]"), "")
                .take(40)
            val intensity = obj.optDouble("intensity", 0.8)
                .let { if (it.isNaN()) 0.8 else it }
                .toFloat()
                .coerceIn(0.3f, 1f)
            val side = obj.optString("side", "").trim().lowercase()
                .takeIf { it in setOf("left", "right", "both") }
            out += GestureSpec(word = word, name = name, intensity = intensity, side = side)
            if (out.size >= 3) break
        }
        return out
    }

    private fun normalizeBody(obj: JSONObject?): BodyDirective? {
        if (obj == null) return null
        val head = obj.optString("head", "").trim().lowercase().takeIf { it in ALLOWED_HEAD }
        val gaze = obj.optString("gaze", "").trim().lowercase().takeIf { it in ALLOWED_GAZE }
        val posture = obj.optString("posture", "").trim().lowercase().takeIf { it in ALLOWED_POSTURE }
        val side = obj.optString("side", "").trim().lowercase().takeIf { it in setOf("left", "right", "both") }
        val pose = normalizePose(obj.optJSONObject("pose"))
        if (head == null && gaze == null && posture == null && side == null && pose == null) return null
        return BodyDirective(head = head, gaze = gaze, posture = posture, side = side, pose = pose)
    }

    private fun normalizePose(obj: JSONObject?): BodyPose? {
        if (obj == null) return null
        val ajustes = mutableListOf<String>()
        val bones = mutableMapOf<String, BoneRotation>()
        val bonesObj = obj.optJSONObject("bones")
        if (bonesObj != null) {
            val keys = bonesObj.keys()
            // El esqueleto completo son 54 nombres (22 centrales + 30 de dedos
            // + 2 toes); una pose admite hasta 30 huesos para poder articular
            // manos y cuerpo a la vez.
            while (keys.hasNext() && bones.size < 30) {
                val rawKey = keys.next()
                val boneName = rawKey.replace(Regex("\\.(rotation|quaternion)$", RegexOption.IGNORE_CASE), "")
                if (boneName !in KNOWN_BONES) {
                    ajustes += "hueso desconocido: $boneName"
                    continue
                }
                val bVal = bonesObj.optJSONObject(rawKey) ?: continue
                val rotObj = bVal.optJSONObject("rotation") ?: bVal
                var x = rotObj.optDouble("x", rotObj.optDouble("rx", Double.NaN)).toFloat()
                var y = rotObj.optDouble("y", rotObj.optDouble("ry", Double.NaN)).toFloat()
                var z = rotObj.optDouble("z", rotObj.optDouble("rz", Double.NaN)).toFloat()
                if (x.isNaN() || y.isNaN() || z.isNaN()) continue
                val unit = bVal.optString("unit", rotObj.optString("unit", ""))
                if (Regex("deg|grado|°", RegexOption.IGNORE_CASE).containsMatchIn(unit)) {
                    val rad = (PI / 180.0).toFloat()
                    x *= rad; y *= rad; z *= rad
                }
                val maxAng = if (LEG_BONES.any { boneName.endsWith(it) }) 0.7f else 2.6f
                bones[boneName] = BoneRotation(
                    x = x.coerceIn(-maxAng, maxAng),
                    y = y.coerceIn(-maxAng, maxAng),
                    z = z.coerceIn(-maxAng, maxAng),
                )
            }
        }
        val morphs = mutableMapOf<String, Float>()
        val morphsObj = obj.optJSONObject("morphs")
        if (morphsObj != null) {
            val keys = morphsObj.keys()
            while (keys.hasNext() && morphs.size < 10) {
                val k = keys.next()
                val v = morphsObj.optDouble(k, Double.NaN)
                if (!v.isNaN()) {
                    morphs[k] = v.toFloat().coerceIn(0f, 1f)
                }
            }
        }
        if (bones.isEmpty() && morphs.isEmpty()) return null
        val name = normalizeName(obj.optString("name", "pose_sin_nombre")).ifBlank { "pose_sin_nombre" }
        return BodyPose(name = name, bones = bones, morphs = morphs, ajustes = ajustes)
    }

    private fun normalizeFeel(obj: JSONObject?): FeelDelta {
        if (obj == null) return FeelDelta()
        fun read(key: String): Float? {
            if (!obj.has(key) || obj.isNull(key)) return null
            val v = obj.optDouble(key, Double.NaN)
            return if (v.isNaN()) null else v.toFloat().coerceIn(-0.5f, 0.5f)
        }
        return FeelDelta(
            valencia = read("valencia"),
            tension = read("tension"),
            energia = read("energia"),
            vinculo = read("vinculo"),
        )
    }
}
