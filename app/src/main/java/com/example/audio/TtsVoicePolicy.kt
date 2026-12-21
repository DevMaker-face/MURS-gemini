package com.example.audio

import com.example.capabilities.background.Proactivity
import com.example.capabilities.swarm.SwarmProximity

/** Categorías de salida de voz (TTS a viva voz) en MUR. */
enum class TtsCategory {
    /** Respuesta directa al usuario (input de texto, micrófono, toque o prueba de voz). */
    USER_DIRECT_REPLY,

    /** Notificación dirigida al usuario (ej. "El MUR de X te solicita Y", lectura de avisos). */
    USER_NOTIFICATION,

    /** Notificación o alerta crítica para el usuario (se escucha incluso en modo silencioso). */
    CRITICAL_USER_NOTIFICATION,

    /** Aviso o alerta general del sistema. */
    SYSTEM_ALERT,

    /** Interacción autónoma MUR-MUR (propia o entrante del par). */
    SWARM_DIALOGUE,
}

data class TtsPolicyContext(
    val category: TtsCategory,
    val voiceSilentMode: Boolean = false,
    val proactiveLevel: String = Proactivity.DEFAULT,
    val inQuietHours: Boolean = false,
    val userForegroundActive: Boolean = false,
    val appInForeground: Boolean = true,
    val deviceInUseOrPocket: Boolean = false,
    val swarmReadPeerAloud: Boolean = false,
    val peerProximity: SwarmProximity = SwarmProximity.UNKNOWN,
    val isExplicitUserRequest: Boolean = false,
)

/**
 * Política centralizada para decidir cuándo MUR puede hablar a viva voz (TTS):
 *  - Solo habla cuando la interacción involucra al usuario (respuesta directa,
 *    notificación dirigida al usuario, alerta del sistema).
 *  - En interacción MUR-MUR NO habla a viva voz salvo autorización explícita
 *    (`swarmReadPeerAloud == true` y par en proximidad `NEAR`), y siempre que el
 *    dispositivo no esté en mano/bolsillo/en uso ni el usuario esté interactuando
 *    con MUR o en modo silencioso.
 *  - Si el usuario activa modo silencioso (`voiceSilentMode`), anula todo TTS
 *    excepto notificaciones críticas dirigidas al usuario.
 */
object TtsVoicePolicy {

    fun shouldSpeak(ctx: TtsPolicyContext): Boolean {
        if (ctx.category == TtsCategory.CRITICAL_USER_NOTIFICATION) {
            return true
        }
        val proactivityOff = Proactivity.isPaused(ctx.proactiveLevel)
        return when (ctx.category) {
            TtsCategory.USER_DIRECT_REPLY -> !ctx.voiceSilentMode
            TtsCategory.USER_NOTIFICATION -> {
                if (ctx.voiceSilentMode) {
                    false
                } else if (ctx.isExplicitUserRequest) {
                    true
                } else {
                    !proactivityOff && !ctx.inQuietHours
                }
            }
            TtsCategory.SYSTEM_ALERT -> {
                !ctx.voiceSilentMode && !proactivityOff && !ctx.inQuietHours
            }
            TtsCategory.SWARM_DIALOGUE -> {
                ctx.swarmReadPeerAloud &&
                    ctx.peerProximity == SwarmProximity.NEAR &&
                    !ctx.voiceSilentMode &&
                    !proactivityOff &&
                    !ctx.inQuietHours &&
                    !ctx.userForegroundActive &&
                    ctx.appInForeground &&
                    !ctx.deviceInUseOrPocket
            }
            TtsCategory.CRITICAL_USER_NOTIFICATION -> true
        }
    }
}
