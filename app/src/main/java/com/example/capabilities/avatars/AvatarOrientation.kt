package com.example.capabilities.avatars

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Sugerencia leída del archivo; nunca sustituye a la corrección guardada por la persona. */
data class AvatarFitHint(
    val suggestedYawDegrees: Float = 0f,
    val needsTraining: Boolean = false,
    val vrmSpecVersion: String = "",
    val reason: String = "",
)

/**
 * Orientación de los avatares (Fase orientación): algunos rigs se exportan
 * "de espaldas" (Rin.vrm venía con yaw 180°). La corrección es un giro en Y
 * sobre la raíz del asset al cargar, y es persistente por avatar:
 * incorporados (mapa `avatarYaw` en el config) y personalizados
 * (`CustomAvatar.yawDegrees`). Puro y testeable.
 */
object AvatarOrientation {

    /**
     * Traduce lo que encontró el inspector a la jerga de orientación de MUR.
     * Se usa al ALTA de un avatar para proponer un giro inicial (igual que
     * `AvatarPersona.RIN` trae 180° por defecto) y para avisar cuando hace falta
     * calibración guiada. `updateYaw()` sigue siendo la fuente de verdad después.
     */
    fun hintFrom(info: AvatarGlbInfo): AvatarFitHint = AvatarFitHint(
        suggestedYawDegrees = normalizeYaw(info.suggestedYawDegrees),
        needsTraining = info.needsTraining,
        vrmSpecVersion = info.vrmSpecVersion,
        reason = info.orientationReason,
    )

    /** Interpreta una petición de giro: flip/180, left/right (90) o grados exactos. */
    fun parseTurn(raw: String): Float? = when (raw.trim().lowercase()) {
        "flip", "180", "-180", "espalda", "dar_vuelta", "girar" -> 180f
        "left", "izquierda", "izq" -> -90f
        "right", "derecha", "der" -> 90f
        else -> raw.trim().removeSuffix("°").removeSuffix(" grados").toFloatOrNull()
    }

    /** Normaliza a [0, 360). */
    fun normalizeYaw(yaw: Float): Float {
        val n = yaw % 360f
        return if (n < 0f) n + 360f else n
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** Mapa {idPersona: grados} desde JSON (config `avatarYaw`). Tolerante a basura. */
    fun decodeOverrides(raw: String): Map<String, Float> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            obj.mapNotNull { (key, value) ->
                (value as? JsonPrimitive)?.content?.toFloatOrNull()
                    ?.let { key to normalizeYaw(it) }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    /** JSON manual {id: grados} — sin dependencias del serializer de mapas. */
    fun encodeOverrides(overrides: Map<String, Float>): String =
        overrides.entries.joinToString(",", prefix = "{", postfix = "}") { (key, value) ->
            "\"${key.replace("\\", "\\\\").replace("\"", "\\\"")}\":$value"
        }
}