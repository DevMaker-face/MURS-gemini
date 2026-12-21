package com.example.capabilities.providers

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Cuatro slots de modelo (idea portada de nanoMuse): cada capacidad puede usar
 * un modelo distinto del proveedor configurado.
 *
 *  - [chat]  → conversación y herramientas (el que ya usa MUR)
 *  - [hands] → operador de pantalla (Fase 3.10, requiere visión)
 *  - [image] → generación de imágenes
 *  - [video] → generación de clips
 *
 * Resolución *Automatic*: si un slot está vacío se usa el modelo de chat; si el
 * proveedor no tiene esa capacidad, la capacidad se desactiva y se avisa.
 */
@Serializable
data class ModelSlots(
    val chat: String = "",
    val hands: String = "",
    val image: String = "",
    val video: String = "",
) {
    fun modelFor(slot: Slot): String = when (slot) {
        Slot.CHAT -> chat
        Slot.HANDS -> hands.ifBlank { chat }
        Slot.IMAGE -> image.ifBlank { chat }
        Slot.VIDEO -> video.ifBlank { chat }
    }

    enum class Slot(val id: String, val labelEs: String) {
        CHAT("chat", "Chat"),
        HANDS("hands", "Manos"),
        IMAGE("image", "Imagen"),
        VIDEO("video", "Vídeo"),
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun parse(raw: String?): ModelSlots {
            if (raw.isNullOrBlank()) return ModelSlots()
            return runCatching { json.decodeFromString<ModelSlots>(raw) }.getOrDefault(ModelSlots())
        }

        fun serialize(slots: ModelSlots): String = json.encodeToString(slots)
    }
}
