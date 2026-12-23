package com.example.capabilities.sensors

import com.example.domain.Emotion
import com.example.domain.MoodState

enum class SensorKind(
    val labelEs: String,
    val requiresRuntimePermission: String? = null,
) {
    ACCELEROMETER("Acelerómetro"),
    GYROSCOPE("Giroscopio"),
    GRAVITY("Gravedad"),
    ROTATION_VECTOR("Orientación"),
    LIGHT("Luz ambiente"),
    PROXIMITY("Proximidad"),
    AMBIENT_TEMPERATURE("Temperatura"),
    RELATIVE_HUMIDITY("Humedad"),
    PRESSURE("Barómetro"),
    STEP_COUNTER("Pasos", requiresRuntimePermission = "android.permission.ACTIVITY_RECOGNITION"),
    HEART_RATE("Ritmo cardíaco", requiresRuntimePermission = "android.permission.BODY_SENSORS"),
}

data class DiscoveredSensor(
    val kind: SensorKind,
    val name: String,
    val vendor: String,
    val powerMa: Float,
    val hasPermission: Boolean = true,
    val isWakeUp: Boolean = false,
)

enum class DeviceOrientation(val labelEs: String) {
    FLAT_FACE_UP("sobre el escritorio (boca arriba)"),
    FLAT_FACE_DOWN("boca abajo sobre una superficie"),
    UPRIGHT("de pie o en mano"),
    TILTED("inclinado"),
    UNKNOWN("indeterminado"),
}

enum class ShakeIntensity(val labelEs: String) {
    GENTLE("suave"),
    STRONG("fuerte"),
}

data class ShakeEvent(
    val intensity: ShakeIntensity,
    val peakDeltaMs2: Float,
    val timestampMs: Long,
)

enum class SensorPowerMode(val labelEs: String) {
    OFF("Apagado"),
    BACKGROUND_LOW_POWER("Bajo consumo"),
    FOREGROUND("Activo"),
}

data class StudioEnvironmentSnapshot(
    val powerMode: SensorPowerMode = SensorPowerMode.OFF,
    val sensorsEnabled: Boolean = true,
    val backgroundPresenceEnabled: Boolean = false,
    val discoveredSensors: List<DiscoveredSensor> = emptyList(),
    val lux: Float? = null,
    val proximityNear: Boolean? = null,
    val orientation: DeviceOrientation = DeviceOrientation.UNKNOWN,
    val ambientTempC: Float? = null,
    val humidityPct: Float? = null,
    val pressureHpa: Float? = null,
    val stepsSinceBoot: Int? = null,
    val heartRateBpm: Int? = null,
    val heartRateUpdatedAtMs: Long = 0L,
    val motionLevelMs2: Float = 0f,
    val lastMotionAtMs: Long = 0L,
    val lastShakeAtMs: Long = 0L,
    val lastShakeIntensity: ShakeIntensity? = null,
    val lastReactionLine: String = "",
    val isBackground: Boolean = false,
) {
    val sensorCount: Int get() = discoveredSensors.size
    val hasHeartRateSensor: Boolean get() = discoveredSensors.any { it.kind == SensorKind.HEART_RATE }
    val hasHeartRatePermission: Boolean
        get() = discoveredSensors.firstOrNull { it.kind == SensorKind.HEART_RATE }?.hasPermission ?: false
    val hasStepSensor: Boolean get() = discoveredSensors.any { it.kind == SensorKind.STEP_COUNTER }
    val hasStepPermission: Boolean
        get() = discoveredSensors.firstOrNull { it.kind == SensorKind.STEP_COUNTER }?.hasPermission ?: false
    val activeSensorCount: Int get() = discoveredSensors.count { it.hasPermission }

    /** true si el teléfono parece estar guardado en un bolsillo/bolso (proximidad cubierta + poca luz o sin lectura de luz). */
    fun isDeviceInPocket(): Boolean =
        sensorsEnabled && proximityNear == true && (lux == null || lux <= 25f)

    /** true si el teléfono está en posición vertical/inclinada con movimiento activo o sacudida reciente (en mano del usuario). */
    fun isDeviceInUserHand(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!sensorsEnabled) return false
        val activeGripOrientation =
            orientation == DeviceOrientation.UPRIGHT || orientation == DeviceOrientation.TILTED
        val recentShake = lastShakeAtMs > 0L && nowMs >= lastShakeAtMs && (nowMs - lastShakeAtMs) <= 15_000L
        return activeGripOrientation && (motionLevelMs2 >= 0.30f || recentShake)
    }

    /** true si el dispositivo está siendo usado activamente, sostenido en mano o guardado en el bolsillo. */
    fun isDeviceInUseOrPocket(nowMs: Long = System.currentTimeMillis()): Boolean =
        isDeviceInPocket() || isDeviceInUserHand(nowMs) || (sensorsEnabled && proximityNear == true)
}

data class PhysicalReaction(
    val updatedMood: MoodState,
    val emotion: Emotion,
    val gestureName: String,
    val headAction: String,
    val spokenLine: String,
    val reason: String,
    val intensity: ShakeIntensity,
)
