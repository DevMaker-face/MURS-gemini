package com.example.domain

import kotlinx.serialization.Serializable

enum class Emotion(val id: String, val labelEs: String) {
    NEUTRAL("neutral", "Neutral"),
    HAPPY("happy", "Alegre"),
    LOVE("love", "Cercano"),
    SAD("sad", "Triste"),
    ANGRY("angry", "Molesto"),
    SLEEP("sleep", "Somnoliento"),
    TIERNA("tierna", "Tierna"),
    ESTRESADA("estresada", "Estresada"),
    AGOTADA("agotada", "Agotada");

    companion object {
        fun fromId(raw: String?): Emotion? {
            val clean = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.id == clean }
        }
    }
}

enum class CameraView(val id: String, val labelEs: String) {
    HEAD("head", "Rostro"),
    UPPER("upper", "Medio"),
    FULL("full", "Completo");
}

enum class PresenceStatus(val labelEs: String) {
    IDLE("En espera"),
    LISTENING("Escuchando"),
    THINKING("Pensando"),
    SPEAKING("Hablando"),
}

enum class VoiceOption(
    val id: String,
    val labelEs: String,
    val languageTag: String,
    val pitchBias: Float,
    val geminiVoiceName: String? = null,
) {
    GEMINI_AOEDE("gemini-Aoede", "Gemini · Brisa natural (Aoede)", "es-US", 1.0f, "Aoede"),
    GEMINI_SULAFAT("gemini-Sulafat", "Gemini · Cálida (Sulafat)", "es-US", 1.0f, "Sulafat"),
    GEMINI_KORE("gemini-Kore", "Gemini · Clara (Kore)", "es-US", 1.0f, "Kore"),
    GEMINI_LEDA("gemini-Leda", "Gemini · Juvenil (Leda)", "es-US", 1.0f, "Leda"),
    GEMINI_ZEPHYR("gemini-Zephyr", "Gemini · Luminosa (Zephyr)", "es-US", 1.0f, "Zephyr"),
    CATALINA("es-CL-CatalinaNeural", "Sistema · Catalina (CL)", "es-CL", 1.02f),
    ELENA("es-AR-ElenaNeural", "Sistema · Elena (AR)", "es-AR", 0.98f),
    ELVIRA("es-ES-ElviraNeural", "Sistema · Elvira (ES)", "es-ES", 1.0f),
    DALIA("es-MX-DaliaNeural", "Sistema · Dalia (MX)", "es-MX", 1.04f);

    val isGeminiNative: Boolean get() = geminiVoiceName != null
}

enum class AvatarPersona(
    val id: String,
    val labelEs: String,
    /** Giro en Y al cargar (grados): rigs exportados "de espaldas" (Rin: 180°). */
    val yawDegrees: Float = 0f,
    /** Ruta relativa dentro de `assets/` para este avatar incorporado. */
    val assetPath: String,
) {
    AVATURN("avaturn", "avaturn (base)", assetPath = "avatars/avaturn.glb"),
    AVATURN2("avaturn2", "avaturn2 (alternativo)", assetPath = "avatars/avaturn2.glb"),
    RIN("rin", "rin (VRM)", 180f, assetPath = "avatars/Rin.vrm"),
    SENDAGAYA("sendagaya", "sendagaya (VRoid)", 180f, assetPath = "avatars/sendagaya.vrm"),
    VDROID("vdroid", "vDroid (VRM)", 180f, assetPath = "avatars/vDroid.vrm");
}

enum class BrainMode(val id: String, val labelEs: String) {
    GEMINI("gemini", "Gemini · tu API Key"),
    OPENAI_COMPATIBLE("openai", "Proveedor externo · OpenAI/otros"),
    LOCAL("local", "Local · sin API");
}

@Serializable
data class GeminiApiConfig(
    val apiKey: String = "",
    val selectedModel: String = DEFAULT_GEMINI_MODEL,
    val availableModels: List<String> = emptyList(),
    val extraApiKeys: List<String> = emptyList(),
) {
    /** Lista deduplicada de credenciales válidas (soporta también claves separadas por coma/salto en `apiKey`). */
    fun allApiKeys(): List<String> =
        com.example.capabilities.models.ApiKeyPoolManager.parseKeys(apiKey, extraApiKeys)

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
        const val FALLBACK_GEMINI_MODEL = "gemini-2.5-flash-lite"
        val SUGGESTED_MODELS = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.5-pro",
            "gemini-3.5-flash-lite",
        )
    }
}

@Serializable
data class OpenAiApiConfig(
    val baseUrl: String = DEFAULT_NVIDIA_BASE_URL,
    val apiKey: String = "",
    val selectedModel: String = "",
    val availableModels: List<String> = emptyList(),
    val extraApiKeys: List<String> = emptyList(),
) {
    /** Lista deduplicada de credenciales válidas (soporta también claves separadas por coma/salto en `apiKey`). */
    fun allApiKeys(): List<String> =
        com.example.capabilities.models.ApiKeyPoolManager.parseKeys(apiKey, extraApiKeys)

    companion object {
        const val DEFAULT_NVIDIA_BASE_URL = "https://integrate.api.nvidia.com/v1"
        const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1"
        const val DEFAULT_OPENROUTER_BASE_URL = "https://openrouter.ai/api/v1"
    }
}

enum class BodySide(val id: String) {
    LEFT("left"),
    RIGHT("right"),
    BOTH("both");

    companion object {
        fun fromId(raw: String?): BodySide? {
            val clean = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.id == clean }
        }
    }
}

@Serializable
data class GestureSpec(
    val word: String = "",
    val name: String,
    val intensity: Float = 0.8f,
    val side: String? = null,
)

@Serializable
data class BoneRotation(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
)

@Serializable
data class BodyPose(
    val name: String = "pose",
    val bones: Map<String, BoneRotation> = emptyMap(),
    val morphs: Map<String, Float> = emptyMap(),
    val ajustes: List<String> = emptyList(),
)

@Serializable
data class BodyDirective(
    val head: String? = null,
    val gaze: String? = null,
    val posture: String? = null,
    val side: String? = null,
    val pose: BodyPose? = null,
)

@Serializable
data class FeelDelta(
    val valencia: Float? = null,
    val tension: Float? = null,
    val energia: Float? = null,
    val vinculo: Float? = null,
)

data class DirectorOutput(
    val reply: String,
    val emotion: Emotion?,
    val gestures: List<GestureSpec>,
    val body: BodyDirective?,
    val feel: FeelDelta,
    val intensity: Float?,
    val porque: String,
    val skill: String,
)

@Serializable
data class ChatMessage(
    val role: String,
    val content: String,
)

@Serializable
data class MurTaskNote(
    val at: String,
    val note: String,
)

@Serializable
data class MurTask(
    val id: String,
    val title: String,
    val description: String = "",
    val acceptance: String = "",
    val status: String = "todo",
    val auto: Boolean = false,
    val createdAt: String = "",
    val notes: List<MurTaskNote> = emptyList(),
    val result: String = "",
    val planJson: String = "",
    val blockerReason: String = "",
    val verified: Boolean = false,
)

data class MurSkill(
    val name: String,
    val description: String,
    val instructions: String,
    /** Escalera en la que trabaja la skill (formato Agent Skills): api | cli | web | browser | gui | mixed */
    val channel: String = "mixed",
    val allowedTools: List<String> = emptyList(),
)

@Serializable
data class MoodSnapshot(
    val at: String,
    val visible: String,
    val valencia: Float,
    val tension: Float,
    val energia: Float,
    val vinculo: Float,
    val senales: List<String> = emptyList(),
    val emocionPropuesta: String = "",
)

@Serializable
data class MoodState(
    val valencia: Float = 0.15f,
    val energia: Float = 0.80f,
    val tension: Float = 0.12f,
    val vinculo: Float = 0.35f,
    val emocion: String = "neutral",
    val intensidad: Float = 0.40f,
    val motivo: String = "",
    val ultimaVezMillis: Long = System.currentTimeMillis(),
    val horaLocal: Int = 12,
    val historial: List<MoodSnapshot> = emptyList(),
)

data class VoiceProsody(
    val rateMultiplier: Float,
    val pitchMultiplier: Float,
    val volumeMultiplier: Float,
)

@Serializable
data class LearnedPose(
    val nombre: String,
    val bones: Map<String, BoneRotation> = emptyMap(),
    val morphs: Map<String, Float> = emptyMap(),
    val usos: Int = 1,
    val vistoMillis: Long = System.currentTimeMillis(),
)

enum class TouchZone(val id: String, val labelEs: String) {
    HEAD("head", "cabeza y pelo"),
    CHEEK_LEFT("cheek_left", "mejilla izquierda"),
    CHEEK_RIGHT("cheek_right", "mejilla derecha"),
    NOSE_FACE("nose_face", "rostro"),
    CHIN("chin", "mentón"),
    NECK("neck", "cuello"),
    SHOULDER_LEFT("shoulder_left", "hombro izquierdo"),
    SHOULDER_RIGHT("shoulder_right", "hombro derecho"),
    ARM_LEFT("arm_left", "brazo izquierdo"),
    ARM_RIGHT("arm_right", "brazo derecho"),
    HAND_LEFT("hand_left", "mano izquierda"),
    HAND_RIGHT("hand_right", "mano derecha"),
    TORSO("torso", "pecho y torso"),
    ABDOMEN("abdomen", "abdomen y cintura"),
    HIPS("hips", "cadera"),
    LEG_LEFT("leg_left", "pierna izquierda"),
    LEG_RIGHT("leg_right", "pierna derecha");

    companion object {
        fun fromId(raw: String?): TouchZone? {
            val clean = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.id == clean }
        }
    }
}

enum class TouchType(val id: String, val labelEs: String) {
    CARESS("caress", "caricia"),
    TICKLE("tickle", "cosquillas"),
    SWIPE("swipe", "deslizamiento rápido"),
    TAP("tap", "toque"),
}

enum class TouchSpeed(val id: String, val labelEs: String) {
    SLOW("slow", "lento"),
    MEDIUM("medium", "moderado"),
    FAST("fast", "rápido"),
}

@Serializable
data class TouchReactionSnapshot(
    val zone: TouchZone = TouchZone.HEAD,
    val type: TouchType = TouchType.CARESS,
    val speed: TouchSpeed = TouchSpeed.SLOW,
    val speedValue: Float = 0f,
    val velocityX: Float = 0f,
    val velocityY: Float = 0f,
    val intensity: Float = 0f,
    val normalizedX: Float = 0f,
    val normalizedY: Float = 0f,
    val onBody: Boolean = true,
    val active: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis(),
)

enum class LearningCategory(val id: String, val labelEs: String) {
    PREFERENCE("preference", "Preferencia"),
    RELATIONSHIP("relationship", "Contacto"),
    HABIT("habit", "Hábito"),
    CONTEXT_RULE("context_rule", "Regla contextual");

    companion object {
        fun fromId(raw: String?): LearningCategory {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull {
                it.id == clean ||
                    (clean in listOf("contacto", "persona", "relacion", "relación") && it == RELATIONSHIP) ||
                    (clean in listOf("habito", "hábito", "rutina") && it == HABIT) ||
                    (clean in listOf("regla", "rule", "contexto") && it == CONTEXT_RULE)
            } ?: PREFERENCE
        }
    }
}

@Serializable
data class LearnedUserTrait(
    val id: String,
    val category: LearningCategory,
    val subject: String,
    val detail: String,
    val confidence: Float = 0.72f,
    val uses: Int = 1,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

enum class NotificationRulePolicy(val id: String, val labelEs: String) {
    ASK_FIRST("ask_first", "Preguntar primero"),
    ALWAYS_READ("always_read", "Leer siempre"),
    IGNORE("ignore", "Ignorar avisos");

    companion object {
        fun fromId(raw: String?): NotificationRulePolicy = when (raw?.trim()?.lowercase()) {
            "always_read", "siempre", "always", "read" -> ALWAYS_READ
            "ignore", "ignorar", "mute", "silenciar" -> IGNORE
            else -> ASK_FIRST
        }
    }
}

@Serializable
data class NotificationSenderRule(
    val id: String,
    val target: String,
    val policy: NotificationRulePolicy = NotificationRulePolicy.ASK_FIRST,
    val acceptedCount: Int = 0,
    val declinedCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class NotificationBridgeSettings(
    val autoReadIncoming: Boolean = true,
    val whatsappPriorityOnly: Boolean = false,
    val readSensitiveAloud: Boolean = false,
    val mutedPackages: Set<String> = emptySet(),
)

