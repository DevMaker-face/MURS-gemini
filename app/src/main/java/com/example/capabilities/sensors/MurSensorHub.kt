package com.example.capabilities.sensors

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToInt

/**
 * Hub universal de sensores físicos de MUR.
 *
 * - Descubre dinámicamente cualquier sensor real presente en el dispositivo sin exigir ninguno.
 * - Soporta dos perfiles de energía:
 *   - [SensorPowerMode.FOREGROUND]: respuesta ágil en el estudio (sin dejar encendido el LED cardíaco).
 *   - [SensorPowerMode.BACKGROUND_LOW_POWER]: batching en acelerómetro + sensores on-change ligeros;
 *     desregistra giroscopio/orientación/pulso para un consumo mínimo de batería.
 * - Gestiona permisos peligrosos (BODY_SENSORS, ACTIVITY_RECOGNITION) sin lanzar excepciones.
 */
class MurSensorHub private constructor(private val context: Context) : SensorEventListener {

    private val sensorManager: SensorManager? =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private val shakeDetector = ShakeDetector()

    private val sensorByKind = linkedMapOf<SensorKind, Sensor>()
    private var registeredMode: SensorPowerMode = SensorPowerMode.OFF
    private var heartRateActive = false
    @Volatile
    private var ecoMode: Boolean = false
    @Volatile
    private var accelUiThrottleMs: Long = 280L
    private var lastAccelEmitMs: Long = 0L
    private var lastEmittedOrientation: DeviceOrientation? = null
    private var lastEmittedMotion: Float = -1f

    private val stopHeartRateRunnable = Runnable {
        unregisterHeartRateOnly()
    }

    private val _snapshot = MutableStateFlow(StudioEnvironmentSnapshot())
    val snapshot: StateFlow<StudioEnvironmentSnapshot> = _snapshot.asStateFlow()

    private val _shakes = MutableSharedFlow<ShakeEvent>(extraBufferCapacity = 8)
    val shakes: SharedFlow<ShakeEvent> = _shakes.asSharedFlow()

    init {
        discoverSensors()
    }

    fun discoverSensors(): List<DiscoveredSensor> {
        val manager = sensorManager
        sensorByKind.clear()
        if (manager == null) {
            _snapshot.update { it.copy(discoveredSensors = emptyList()) }
            return emptyList()
        }

        val discovered = mutableListOf<DiscoveredSensor>()
        val candidates = listOf(
            SensorKind.ACCELEROMETER to Sensor.TYPE_ACCELEROMETER,
            SensorKind.GYROSCOPE to Sensor.TYPE_GYROSCOPE,
            SensorKind.GRAVITY to Sensor.TYPE_GRAVITY,
            SensorKind.ROTATION_VECTOR to Sensor.TYPE_ROTATION_VECTOR,
            SensorKind.LIGHT to Sensor.TYPE_LIGHT,
            SensorKind.PROXIMITY to Sensor.TYPE_PROXIMITY,
            SensorKind.AMBIENT_TEMPERATURE to Sensor.TYPE_AMBIENT_TEMPERATURE,
            SensorKind.RELATIVE_HUMIDITY to Sensor.TYPE_RELATIVE_HUMIDITY,
            SensorKind.PRESSURE to Sensor.TYPE_PRESSURE,
            SensorKind.STEP_COUNTER to Sensor.TYPE_STEP_COUNTER,
            SensorKind.HEART_RATE to Sensor.TYPE_HEART_RATE,
        )

        for ((kind, type) in candidates) {
            val sensor = manager.getDefaultSensor(type) ?: continue
            val hasPerm = checkPermissionFor(kind)
            sensorByKind[kind] = sensor
            discovered += DiscoveredSensor(
                kind = kind,
                name = sensor.name.orEmpty().ifBlank { kind.labelEs },
                vendor = sensor.vendor.orEmpty(),
                powerMa = sensor.power,
                hasPermission = hasPerm,
                isWakeUp = sensor.isWakeUpSensor,
            )
        }

        _snapshot.update { it.copy(discoveredSensors = discovered) }
        return discovered
    }

    fun refreshPermissions() {
        val current = _snapshot.value.discoveredSensors
        val updated = current.map { item ->
            item.copy(hasPermission = checkPermissionFor(item.kind))
        }
        _snapshot.update { it.copy(discoveredSensors = updated) }
        if (_snapshot.value.sensorsEnabled && registeredMode != SensorPowerMode.OFF) {
            applyRegistration(registeredMode)
        }
    }

    fun setSensorsEnabled(enabled: Boolean) {
        _snapshot.update { it.copy(sensorsEnabled = enabled) }
        if (!enabled) {
            applyRegistration(SensorPowerMode.OFF)
        } else if (registeredMode == SensorPowerMode.OFF) {
            val target = if (_snapshot.value.isBackground) {
                SensorPowerMode.BACKGROUND_LOW_POWER
            } else {
                SensorPowerMode.FOREGROUND
            }
            applyRegistration(target)
        }
    }

    fun setBackgroundPresenceFlag(enabled: Boolean) {
        _snapshot.update { it.copy(backgroundPresenceEnabled = enabled) }
    }

    fun setEcoMode(eco: Boolean, throttleMs: Long = if (eco) 600L else 280L) {
        accelUiThrottleMs = throttleMs.coerceIn(150L, 1_500L)
        if (ecoMode == eco) return
        ecoMode = eco
        if (_snapshot.value.sensorsEnabled && registeredMode != SensorPowerMode.OFF) {
            applyRegistration(registeredMode)
        }
    }

    fun setPowerMode(mode: SensorPowerMode) {
        val isBg = mode == SensorPowerMode.BACKGROUND_LOW_POWER
        _snapshot.update { it.copy(isBackground = isBg) }
        if (!_snapshot.value.sensorsEnabled && mode != SensorPowerMode.OFF) {
            applyRegistration(SensorPowerMode.OFF)
            return
        }
        if (mode == registeredMode) return
        applyRegistration(mode)
    }

    /**
     * Toma una lectura puntual de ritmo cardíaco durante 20 segundos para proteger la batería
     * (solo si el hardware existe y BODY_SENSORS fue concedido).
     */
    fun requestHeartRateSample(windowMs: Long = 20_000L): Boolean {
        val manager = sensorManager ?: return false
        val hrSensor = sensorByKind[SensorKind.HEART_RATE] ?: return false
        if (!checkPermissionFor(SensorKind.HEART_RATE)) return false
        if (!_snapshot.value.sensorsEnabled) return false

        mainHandler.removeCallbacks(stopHeartRateRunnable)
        runCatching { manager.unregisterListener(this, hrSensor) }
        val ok = runCatching {
            manager.registerListener(this, hrSensor, SensorManager.SENSOR_DELAY_NORMAL)
        }.getOrDefault(false)
        heartRateActive = ok
        if (ok) {
            mainHandler.postDelayed(stopHeartRateRunnable, windowMs)
        }
        return ok
    }

    fun recordReaction(line: String) {
        _snapshot.update { it.copy(lastReactionLine = line) }
    }

    fun stopAll() {
        applyRegistration(SensorPowerMode.OFF)
    }

    private fun unregisterHeartRateOnly() {
        val hrSensor = sensorByKind[SensorKind.HEART_RATE] ?: return
        runCatching { sensorManager?.unregisterListener(this, hrSensor) }
        heartRateActive = false
    }

    private fun applyRegistration(mode: SensorPowerMode) {
        val manager = sensorManager ?: return
        mainHandler.removeCallbacks(stopHeartRateRunnable)
        runCatching { manager.unregisterListener(this) }
        heartRateActive = false
        registeredMode = mode
        _snapshot.update { it.copy(powerMode = mode) }

        if (mode == SensorPowerMode.OFF || sensorByKind.isEmpty()) {
            return
        }

        when (mode) {
            SensorPowerMode.FOREGROUND -> {
                register(
                    kind = SensorKind.ACCELEROMETER,
                    samplingPeriodUs = SensorManager.SENSOR_DELAY_NORMAL,
                    maxLatencyUs = if (ecoMode) 600_000 else 300_000,
                )
                register(SensorKind.LIGHT, SensorManager.SENSOR_DELAY_NORMAL, maxLatencyUs = 1_000_000)
                register(SensorKind.PROXIMITY, SensorManager.SENSOR_DELAY_NORMAL)
                if (!ecoMode) {
                    register(SensorKind.AMBIENT_TEMPERATURE, SensorManager.SENSOR_DELAY_NORMAL, maxLatencyUs = 2_000_000)
                    register(SensorKind.RELATIVE_HUMIDITY, SensorManager.SENSOR_DELAY_NORMAL, maxLatencyUs = 2_000_000)
                    register(SensorKind.PRESSURE, SensorManager.SENSOR_DELAY_NORMAL, maxLatencyUs = 2_000_000)
                    if (checkPermissionFor(SensorKind.STEP_COUNTER)) {
                        register(SensorKind.STEP_COUNTER, SensorManager.SENSOR_DELAY_NORMAL, maxLatencyUs = 2_000_000)
                    }
                    // Si el usuario concedió pulso cardíaco, hacemos un muestreo puntual al entrar.
                    if (checkPermissionFor(SensorKind.HEART_RATE)) {
                        requestHeartRateSample(windowMs = 15_000L)
                    }
                }
            }

            SensorPowerMode.BACKGROUND_LOW_POWER -> {
                // Perfil de mínimo consumo: acelerómetro con batching amplio (hardware FIFO) y
                // solo sensores on-change de luz/proximidad. Giroscopio y pulso apagados.
                register(
                    kind = SensorKind.ACCELEROMETER,
                    samplingPeriodUs = SensorManager.SENSOR_DELAY_NORMAL,
                    maxLatencyUs = 2_000_000,
                )
                register(SensorKind.LIGHT, SensorManager.SENSOR_DELAY_NORMAL, maxLatencyUs = 3_000_000)
                register(SensorKind.PROXIMITY, SensorManager.SENSOR_DELAY_NORMAL)
            }

            SensorPowerMode.OFF -> Unit
        }
    }

    private fun register(kind: SensorKind, samplingPeriodUs: Int, maxLatencyUs: Int = 0) {
        val manager = sensorManager ?: return
        val sensor = sensorByKind[kind] ?: return
        if (!checkPermissionFor(kind)) return
        runCatching {
            if (maxLatencyUs > 0) {
                manager.registerListener(this, sensor, samplingPeriodUs, maxLatencyUs)
            } else {
                manager.registerListener(this, sensor, samplingPeriodUs)
            }
        }
    }

    private fun checkPermissionFor(kind: SensorKind): Boolean {
        val perm = when (kind) {
            SensorKind.HEART_RATE -> Manifest.permission.BODY_SENSORS
            SensorKind.STEP_COUNTER -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Manifest.permission.ACTIVITY_RECOGNITION
                } else {
                    return true
                }
            }
            else -> return true
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val e = event ?: return
        val values = e.values ?: return
        val nowMs = System.currentTimeMillis()

        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                if (values.size < 3) return
                val x = values[0]
                val y = values[1]
                val z = values[2]
                val orientation = ShakeDetector.classifyOrientation(x, y, z)
                val shake = shakeDetector.onAccelerometerSample(x, y, z, nowMs)
                val motion = shakeDetector.lastLinearDeltaMs2
                val orientationChanged = orientation != lastEmittedOrientation
                val throttleElapsed = nowMs - lastAccelEmitMs >= accelUiThrottleMs
                val motionChanged = kotlin.math.abs(motion - lastEmittedMotion) >= 0.15f
                if (shake != null || orientationChanged || (throttleElapsed && motionChanged)) {
                    lastAccelEmitMs = nowMs
                    lastEmittedOrientation = orientation
                    lastEmittedMotion = motion
                    _snapshot.update { cur ->
                        val nextMotionAt = if (shake != null || orientationChanged || motion >= 0.25f) nowMs else cur.lastMotionAtMs
                        cur.copy(
                            orientation = orientation,
                            motionLevelMs2 = motion,
                            lastMotionAtMs = nextMotionAt,
                            lastShakeAtMs = shake?.timestampMs ?: cur.lastShakeAtMs,
                            lastShakeIntensity = shake?.intensity ?: cur.lastShakeIntensity,
                        )
                    }
                }
                if (shake != null) {
                    _shakes.tryEmit(shake)
                }
            }

            Sensor.TYPE_LIGHT -> {
                if (values.isNotEmpty()) {
                    _snapshot.update { it.copy(lux = values[0].coerceAtLeast(0f)) }
                }
            }

            Sensor.TYPE_PROXIMITY -> {
                if (values.isNotEmpty()) {
                    val maxRange = e.sensor.maximumRange.coerceAtLeast(1f)
                    val near = values[0] < minOf(maxRange, 5f)
                    _snapshot.update { cur ->
                        val toggled = cur.proximityNear != null && cur.proximityNear != near
                        cur.copy(
                            proximityNear = near,
                            lastMotionAtMs = if (toggled && !near) nowMs else cur.lastMotionAtMs,
                        )
                    }
                }
            }

            Sensor.TYPE_AMBIENT_TEMPERATURE -> {
                if (values.isNotEmpty()) {
                    _snapshot.update { it.copy(ambientTempC = values[0]) }
                }
            }

            Sensor.TYPE_RELATIVE_HUMIDITY -> {
                if (values.isNotEmpty()) {
                    _snapshot.update { it.copy(humidityPct = values[0].coerceIn(0f, 100f)) }
                }
            }

            Sensor.TYPE_PRESSURE -> {
                if (values.isNotEmpty()) {
                    _snapshot.update { it.copy(pressureHpa = values[0]) }
                }
            }

            Sensor.TYPE_STEP_COUNTER -> {
                if (values.isNotEmpty()) {
                    _snapshot.update { it.copy(stepsSinceBoot = values[0].roundToInt().coerceAtLeast(0)) }
                }
            }

            Sensor.TYPE_HEART_RATE -> {
                if (values.isNotEmpty() && e.accuracy != SensorManager.SENSOR_STATUS_NO_CONTACT) {
                    val bpm = values[0].roundToInt()
                    if (bpm in 30..240) {
                        _snapshot.update {
                            it.copy(
                                heartRateBpm = bpm,
                                heartRateUpdatedAtMs = nowMs,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        @Volatile
        private var instance: MurSensorHub? = null

        fun get(context: Context): MurSensorHub = instance ?: synchronized(this) {
            instance ?: MurSensorHub(context.applicationContext).also { instance = it }
        }
    }
}
