package com.example.capabilities.config

import com.example.capabilities.memory.StoragePressureLevel
import com.example.capabilities.memory.StorageReport
import kotlin.math.roundToInt

/**
 * Acciones guiadas de un toque para ayudar a usuarios sin experiencia técnica
 * sin saltar jamás los permisos del sistema ni las protecciones de Sentinel.
 */
enum class SelfCareActionKind(val id: String, val buttonLabelEs: String) {
    OPEN_NOTIF_ACCESS("open_notif_access", "Activar lectura de mensajes"),
    OPEN_APP_SETTINGS("open_app_settings", "Revisar permisos"),
    OPEN_MODEL_SETUP("open_model_setup", "Configurar voz y cerebro"),
    COMPACT_SAFE_CACHE("compact_safe_cache", "Liberar caché temporal"),
    ENABLE_ACCESSIBLE_MODE("enable_accessible_mode", "Activar Lectura fácil"),
}

data class SelfCareAction(
    val kind: SelfCareActionKind,
    val explanationEs: String,
)

data class SelfCareEvaluation(
    val friendlyStatusEs: String,
    val highlightsEs: List<String>,
    val shouldRunSafeCacheCompaction: Boolean,
    val suggestedActions: List<SelfCareAction>,
    val promptDigest: String,
)

/**
 * Motor de autogestión y cuidado amigable de MUR.
 *
 * Evalúa el estado de batería, memoria, almacenamiento, comodidad de lectura y permisos
 * del ecosistema sin debilitar jamás `guardMode` (Sentinel), credenciales ni privacidad.
 */
object MurSelfCareEngine {

    const val MIN_SUBTITLE_SCALE = 0.90f
    const val MAX_SUBTITLE_SCALE = 1.45f
    const val ACCESSIBLE_SUBTITLE_SCALE_FLOOR = 1.25f

    const val MIN_SPEECH_SPEED = 0.75f
    const val MAX_SPEECH_SPEED = 1.15f
    const val ACCESSIBLE_SPEECH_SPEED_CEILING = 0.88f

    const val AUTO_CACHE_COMPACTION_COOLDOWN_MS = 6L * 60L * 60L * 1000L

    fun effectiveSpeechSpeed(config: MurCapabilitiesConfig): Float {
        val raw = config.speechSpeedScale.coerceIn(MIN_SPEECH_SPEED, MAX_SPEECH_SPEED)
        return if (config.accessibleCareMode) {
            raw.coerceAtMost(ACCESSIBLE_SPEECH_SPEED_CEILING)
        } else {
            raw
        }
    }

    fun effectiveSubtitleScale(config: MurCapabilitiesConfig): Float {
        val raw = config.subtitleSizeScale.coerceIn(MIN_SUBTITLE_SCALE, MAX_SUBTITLE_SCALE)
        return if (config.accessibleCareMode) {
            raw.coerceAtLeast(ACCESSIBLE_SUBTITLE_SCALE_FLOOR)
        } else {
            raw
        }
    }

    fun evaluate(
        config: MurCapabilitiesConfig,
        deviceState: DeviceResourceState,
        policy: EffectiveResourcePolicy,
        storageReport: StorageReport?,
        notificationAccessEnabled: Boolean,
        micGranted: Boolean,
        hasReadyBrainModel: Boolean,
        lastAutoCacheCompactionAtMs: Long,
        nowMs: Long,
    ): SelfCareEvaluation {
        val highlights = mutableListOf<String>()
        val actions = mutableListOf<SelfCareAction>()

        if (config.autonomousManagementEnabled) {
            highlights += "Autogestión activa (${policy.resolvedProfile.labelEs}): ${policy.reasonEs}."
        } else {
            highlights += "Control manual activo: perfil ${policy.resolvedProfile.labelEs}."
        }

        if (config.accessibleCareMode) {
            val pct = (effectiveSubtitleScale(config) * 100f).roundToInt()
            highlights += "Lectura fácil activa: letra al $pct% y voz pausada para mayor claridad."
        }

        if (deviceState.totalRamMb > 0L) {
            highlights += "Memoria libre: ${deviceState.availRamMb} MB · Batería: ${deviceState.batteryPct}%."
        }

        val cacheBytes = storageReport?.categories
            ?.firstOrNull { it.category.name == "CACHE" }
            ?.bytes ?: 0L
        val tempOrOldReady = storageReport != null &&
            (cacheBytes >= 24L * 1024L * 1024L ||
                storageReport.pressure == StoragePressureLevel.HIGH ||
                storageReport.pressure == StoragePressureLevel.CRITICAL)

        val shouldCompactCache = config.autonomousManagementEnabled &&
            tempOrOldReady &&
            (nowMs - lastAutoCacheCompactionAtMs >= AUTO_CACHE_COMPACTION_COOLDOWN_MS)

        if (storageReport != null) {
            val appSize = StorageReport.formatBytes(storageReport.appTotalBytes)
            highlights += "Espacio usado por MUR: $appSize (${storageReport.pressure.labelEs})."
            if (storageReport.pressure == StoragePressureLevel.HIGH || storageReport.pressure == StoragePressureLevel.CRITICAL) {
                actions += SelfCareAction(
                    kind = SelfCareActionKind.COMPACT_SAFE_CACHE,
                    explanationEs = "Tu teléfono tiene poco espacio libre; puedo limpiar archivos temporales sin borrar recuerdos ni conversaciones.",
                )
            }
        }

        if (!micGranted) {
            actions += SelfCareAction(
                kind = SelfCareActionKind.OPEN_APP_SETTINGS,
                explanationEs = "Si quieres hablar con voz, toca aquí para permitir el micrófono en tu teléfono.",
            )
        }
        if (!notificationAccessEnabled) {
            actions += SelfCareAction(
                kind = SelfCareActionKind.OPEN_NOTIF_ACCESS,
                explanationEs = "Si quieres que te lea mensajes de WhatsApp u otras apps, activa el permiso de notificaciones.",
            )
        }
        if (!hasReadyBrainModel) {
            actions += SelfCareAction(
                kind = SelfCareActionKind.OPEN_MODEL_SETUP,
                explanationEs = "Falta elegir el motor o clave en Modelo para conversar con toda capacidad.",
            )
        }

        val friendlyStatus = when {
            deviceState.isLowBatteryUnplugged ->
                "Cuidando tu batería (${deviceState.batteryPct}%): reduje animaciones y red."
            deviceState.isThermalElevated ->
                "Teléfono tibio: bajé el ritmo gráfico para mantenerlo fresco."
            config.accessibleCareMode ->
                "Modo sencillo activo: subtítulos grandes, voz clara y ajustes cuidados."
            config.autonomousManagementEnabled ->
                "Todo en orden · ${policy.resolvedProfile.labelEs} (${deviceState.batteryPct}% batería)"
            else ->
                "Perfil ${policy.resolvedProfile.labelEs} · ${deviceState.batteryPct}% batería"
        }

        val promptDigest = buildString {
            appendLine("- Autogestión activa: ${if (config.autonomousManagementEnabled) "sí" else "no"} (perfil ${policy.resolvedProfile.labelEs}; batería ${deviceState.batteryPct}%${if (deviceState.isCharging) " cargando" else ""}; RAM libre ${deviceState.availRamMb} MB).")
            appendLine("- Modo sencillo / Lectura fácil: ${if (config.accessibleCareMode) "ACTIVADO (subtítulos ${(effectiveSubtitleScale(config) * 100).roundToInt()}%, voz ${(effectiveSpeechSpeed(config) * 100).roundToInt()}% — habla pausado, cálido y sin tecnicismos)" else "estándar (subtítulos ${(effectiveSubtitleScale(config) * 100).roundToInt()}%, voz ${(effectiveSpeechSpeed(config) * 100).roundToInt()}%)"}.")
            appendLine("- Guardián Sentinel actual: ${config.guardMode} (INMUTABLE por autogestión; nunca se debilita solo).")
            if (!micGranted || !notificationAccessEnabled || !hasReadyBrainModel) {
                val missing = buildList {
                    if (!micGranted) add("micrófono")
                    if (!notificationAccessEnabled) add("acceso a notificaciones/WhatsApp")
                    if (!hasReadyBrainModel) add("modelo/API Key")
                }.joinToString(", ")
                append("- Elementos que solo la persona puede habilitar si los desea: $missing.")
            } else {
                append("- Permisos básicos listos para conversar y acompañar.")
            }
        }.trim()

        return SelfCareEvaluation(
            friendlyStatusEs = friendlyStatus,
            highlightsEs = highlights,
            shouldRunSafeCacheCompaction = shouldCompactCache,
            suggestedActions = actions,
            promptDigest = promptDigest,
        )
    }

    /**
     * Normaliza actualizaciones seguras pedidas por el usuario o mediante `mur_settings`.
     * No toca jamás `guardMode`, credenciales ni aprobaciones del Enjambre.
     */
    fun applySafeComfortTuning(
        current: MurCapabilitiesConfig,
        autonomousManagement: Boolean? = null,
        accessibleCareMode: Boolean? = null,
        powerProfile: String? = null,
        speechSpeedScale: Float? = null,
        subtitleSizeScale: Float? = null,
        sensorsEnabled: Boolean? = null,
        backgroundPresenceEnabled: Boolean? = null,
        hologramEnabled: Boolean? = null,
        voiceSilentMode: Boolean? = null,
        quietHoursStart: String? = null,
        quietHoursEnd: String? = null,
        proactiveLevel: String? = null,
        cameraAwarenessEnabled: Boolean? = null,
        cameraGazeSeconds: Int? = null,
    ): MurCapabilitiesConfig {
        var next = current
        if (autonomousManagement != null) {
            next = next.copy(autonomousManagementEnabled = autonomousManagement)
        }
        if (accessibleCareMode != null) {
            next = if (accessibleCareMode) {
                next.copy(
                    accessibleCareMode = true,
                    speechSpeedScale = next.speechSpeedScale.coerceAtMost(ACCESSIBLE_SPEECH_SPEED_CEILING),
                    subtitleSizeScale = next.subtitleSizeScale.coerceAtLeast(ACCESSIBLE_SUBTITLE_SCALE_FLOOR),
                )
            } else {
                next.copy(
                    accessibleCareMode = false,
                    speechSpeedScale = if (speechSpeedScale == null && next.speechSpeedScale <= ACCESSIBLE_SPEECH_SPEED_CEILING) 1.0f else next.speechSpeedScale,
                    subtitleSizeScale = if (subtitleSizeScale == null && next.subtitleSizeScale >= ACCESSIBLE_SUBTITLE_SCALE_FLOOR) 1.0f else next.subtitleSizeScale,
                )
            }
        }
        if (!powerProfile.isNullOrBlank()) {
            next = next.copy(powerProfile = PowerProfile.fromId(powerProfile).id)
        }
        if (speechSpeedScale != null) {
            next = next.copy(speechSpeedScale = speechSpeedScale.coerceIn(MIN_SPEECH_SPEED, MAX_SPEECH_SPEED))
        }
        if (subtitleSizeScale != null) {
            next = next.copy(subtitleSizeScale = subtitleSizeScale.coerceIn(MIN_SUBTITLE_SCALE, MAX_SUBTITLE_SCALE))
        }
        if (sensorsEnabled != null) {
            next = next.copy(sensorsEnabled = sensorsEnabled)
        }
        if (backgroundPresenceEnabled != null) {
            next = next.copy(backgroundPresenceEnabled = backgroundPresenceEnabled)
        }
        if (hologramEnabled != null) {
            next = next.copy(hologramEnabled = hologramEnabled)
        }
        if (voiceSilentMode != null) {
            next = next.copy(voiceSilentMode = voiceSilentMode)
        }
        if (!quietHoursStart.isNullOrBlank() && Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(quietHoursStart.trim())) {
            next = next.copy(quietHoursStart = quietHoursStart.trim())
        }
        if (!quietHoursEnd.isNullOrBlank() && Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(quietHoursEnd.trim())) {
            next = next.copy(quietHoursEnd = quietHoursEnd.trim())
        }
        if (!proactiveLevel.isNullOrBlank()) {
            val clean = proactiveLevel.trim().lowercase()
            if (clean in setOf("off", "low", "default", "high")) {
                next = next.copy(proactiveLevel = clean)
            }
        }
        if (cameraAwarenessEnabled != null) {
            next = next.copy(
                cameraAwarenessEnabled = cameraAwarenessEnabled,
                cameraUserExplicitlyDisabled = !cameraAwarenessEnabled,
            )
        }
        if (cameraGazeSeconds != null) {
            next = next.copy(cameraGazeIntervalSec = cameraGazeSeconds.coerceIn(15, 45))
        }
        return next
    }
}
