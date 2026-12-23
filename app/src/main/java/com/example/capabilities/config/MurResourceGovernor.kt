package com.example.capabilities.config

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

/**
 * Perfiles de consumo y rendimiento de MUR en el dispositivo móvil.
 */
enum class PowerProfile(
    val id: String,
    val labelEs: String,
    val descriptionEs: String,
) {
    AUTO(
        id = "auto",
        labelEs = "Automático",
        descriptionEs = "MUR se adapta sola según la batería, memoria y uso.",
    ),
    ECO(
        id = "eco",
        labelEs = "Ahorro",
        descriptionEs = "Prioriza batería y frescura: 3D pausado o suave y menor uso de red.",
    ),
    BALANCED(
        id = "balanced",
        labelEs = "Equilibrado",
        descriptionEs = "Fluido al conversar y económico en reposo.",
    ),
    ACTIVE(
        id = "active",
        labelEs = "Máximo",
        descriptionEs = "Respuesta más rápida y animaciones completas cuando estás en línea o cargando.",
    ),
    ;

    companion object {
        fun fromId(raw: String?): PowerProfile {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.id == clean } ?: AUTO
        }
    }
}

/**
 * Telemetría real de recursos del móvil usada por el gobernador de MUR.
 */
data class DeviceResourceState(
    val batteryPct: Int = 100,
    val isCharging: Boolean = false,
    val isPowerSaveMode: Boolean = false,
    val thermalStatus: Int = 0,
    val availRamMb: Long = 2048L,
    val totalRamMb: Long = 4096L,
    val isLowMemory: Boolean = false,
    val swarmOnlinePeers: Int = 0,
    val swarmDesiredOrRunning: Boolean = false,
) {
    val isThermalElevated: Boolean
        get() = thermalStatus >= 3 // PowerManager.THERMAL_STATUS_SEVERE

    val isLowBatteryUnplugged: Boolean
        get() = !isCharging && batteryPct in 1..22

    val isCriticalBatteryUnplugged: Boolean
        get() = !isCharging && batteryPct in 1..12
}

/**
 * Política efectiva aplicada en tiempo real a cada subsistema móvil.
 */
data class EffectiveResourcePolicy(
    val configuredProfile: PowerProfile,
    val resolvedProfile: PowerProfile,
    val targetAvatarFps: Int,
    val pauseAvatarRender: Boolean,
    val hologramAnimationsEnabled: Boolean,
    val sensorEcoMode: Boolean,
    val accelerometerUiThrottleMs: Long,
    val swarmUdpIntervalMs: Long,
    val swarmNsdIntervalMs: Long,
    val swarmDialogueIntervalMs: Long,
    val swarmBtScanLowPower: Boolean,
    val swarmBtProbeIntervalMs: Long,
    val holdSwarmLocks: Boolean,
    val keepaliveIntervalMs: Long,
    val idleTickerIntervalMs: Long,
    val reasonEs: String,
)

/**
 * Motor puro y determinista de políticas de recursos.
 * Ajusta FPS 3D, frecuencia de sensores, intervalos de descubrimiento y WakeLocks
 * sin comprometer seguridad ni respuestas directas al usuario.
 */
object ResourcePolicyEngine {

    fun computePolicy(
        configuredProfile: PowerProfile,
        deviceState: DeviceResourceState,
        appInForeground: Boolean,
        stageOccluded: Boolean,
        isAnimatingActive: Boolean,
        tvMode: Boolean = false,
    ): EffectiveResourcePolicy {
        val (resolved, reason) = resolveEffectiveProfile(
            configured = configuredProfile,
            deviceState = deviceState,
            appInForeground = appInForeground,
        )

        val pauseRender = !appInForeground || (stageOccluded && !isAnimatingActive)

        val targetFps = when {
            pauseRender -> 0
            resolved == PowerProfile.ECO -> if (isAnimatingActive) 30 else if (tvMode) 15 else 12
            resolved == PowerProfile.ACTIVE -> if (isAnimatingActive) 60 else 30
            else -> if (isAnimatingActive) 60 else 24
        }

        val hologramAnim = appInForeground && !stageOccluded && resolved != PowerProfile.ECO
        val sensorEco = !appInForeground || resolved == PowerProfile.ECO
        val accelThrottleMs = when {
            !appInForeground -> 750L
            resolved == PowerProfile.ECO -> 600L
            resolved == PowerProfile.ACTIVE -> 180L
            else -> 280L
        }

        val udpIntervalMs = when {
            !appInForeground && resolved == PowerProfile.ECO -> 45_000L
            resolved == PowerProfile.ECO -> 35_000L
            deviceState.swarmOnlinePeers > 0 -> 15_000L
            resolved == PowerProfile.ACTIVE -> 5_000L
            else -> 12_000L
        }

        val nsdIntervalMs = when {
            resolved == PowerProfile.ECO -> 60_000L
            deviceState.swarmOnlinePeers > 0 -> 25_000L
            else -> 12_000L
        }

        val dialogueIntervalMs = if (resolved == PowerProfile.ECO || !appInForeground) 30_000L else 15_000L
        val btLowPower = !appInForeground || resolved == PowerProfile.ECO
        val btProbeIntervalMs = if (btLowPower) 35_000L else 14_000L

        val holdLocks = deviceState.swarmDesiredOrRunning &&
            !deviceState.isCriticalBatteryUnplugged &&
            !deviceState.isPowerSaveMode &&
            (appInForeground || deviceState.isCharging)

        val keepaliveIntervalMs = when {
            !deviceState.swarmDesiredOrRunning -> 120_000L
            resolved == PowerProfile.ECO || deviceState.swarmOnlinePeers == 0 -> 90_000L
            else -> 35_000L
        }

        val idleTickerIntervalMs = when {
            !appInForeground -> 240_000L
            resolved == PowerProfile.ECO -> 180_000L
            else -> 120_000L
        }

        return EffectiveResourcePolicy(
            configuredProfile = configuredProfile,
            resolvedProfile = resolved,
            targetAvatarFps = targetFps,
            pauseAvatarRender = pauseRender,
            hologramAnimationsEnabled = hologramAnim,
            sensorEcoMode = sensorEco,
            accelerometerUiThrottleMs = accelThrottleMs,
            swarmUdpIntervalMs = udpIntervalMs,
            swarmNsdIntervalMs = nsdIntervalMs,
            swarmDialogueIntervalMs = dialogueIntervalMs,
            swarmBtScanLowPower = btLowPower,
            swarmBtProbeIntervalMs = btProbeIntervalMs,
            holdSwarmLocks = holdLocks,
            keepaliveIntervalMs = keepaliveIntervalMs,
            idleTickerIntervalMs = idleTickerIntervalMs,
            reasonEs = reason,
        )
    }

    const val LOCAL_LLM_BG_IDLE_UNLOAD_MS = 15L * 60L * 1000L
    const val LOCAL_ACTIVE_RAM_BUDGET_MB = 2_500L
    const val MIN_AVAIL_RAM_SAFETY_BUFFER_MB = 450L
    const val MIN_AVAIL_RAM_FOR_LIGHT_MODEL_MB = 900L

    /**
     * Evalúa si el dispositivo tiene RAM disponible suficiente para cargar los pesos LiteRT-LM
     * sin exceder el presupuesto activo de un móvil de 8 GB ni provocar OOM.
     */
    fun canLoadLocalModel(
        deviceState: DeviceResourceState,
        estimatedModelRamMb: Long,
    ): Boolean {
        if (deviceState.isLowMemory) return false
        val safeModelMb = estimatedModelRamMb.coerceIn(512L, LOCAL_ACTIVE_RAM_BUDGET_MB)
        val requiredAvailMb = maxOf(
            MIN_AVAIL_RAM_FOR_LIGHT_MODEL_MB,
            safeModelMb + MIN_AVAIL_RAM_SAFETY_BUFFER_MB,
        )
        return deviceState.availRamMb >= requiredAvailMb
    }

    /**
     * Regla de descarga automática tras 15 minutos en segundo plano,
     * protegiendo conversaciones autónomas MUR-MUR en curso y descargando de inmediato ante presión de RAM.
     */
    fun shouldUnloadLocalModelOnIdle(
        appInForeground: Boolean,
        backgroundIdleMs: Long,
        isSwarmDialogueActive: Boolean,
        isLowMemory: Boolean,
    ): Boolean {
        if (isLowMemory) return true
        if (appInForeground) return false
        if (isSwarmDialogueActive) return false
        return backgroundIdleMs >= LOCAL_LLM_BG_IDLE_UNLOAD_MS
    }

    private fun resolveEffectiveProfile(
        configured: PowerProfile,
        deviceState: DeviceResourceState,
        appInForeground: Boolean,
    ): Pair<PowerProfile, String> {
        if (configured != PowerProfile.AUTO) {
            return when {
                !appInForeground && configured == PowerProfile.BALANCED ->
                    PowerProfile.ECO to "En segundo plano: consumo reducido automáticamente"
                deviceState.isCriticalBatteryUnplugged && configured == PowerProfile.ACTIVE ->
                    PowerProfile.ECO to "Batería muy baja (${deviceState.batteryPct}%): modo ahorro protector"
                else -> configured to "Perfil elegido: ${configured.labelEs}"
            }
        }

        return when {
            !appInForeground ->
                PowerProfile.ECO to "App en segundo plano: recursos al mínimo"
            deviceState.isPowerSaveMode ->
                PowerProfile.ECO to "Ahorro de batería del teléfono activo"
            deviceState.isLowBatteryUnplugged ->
                PowerProfile.ECO to "Batería en ${deviceState.batteryPct}%: cuidando energía"
            deviceState.isThermalElevated ->
                PowerProfile.ECO to "Teléfono tibio: reduciendo carga gráfica"
            deviceState.isLowMemory ->
                PowerProfile.ECO to "Memoria justa (${deviceState.availRamMb} MB libres): modo ligero"
            deviceState.isCharging && deviceState.batteryPct >= 50 ->
                PowerProfile.BALANCED to "Cargando (${deviceState.batteryPct}%): funcionamiento fluido"
            else ->
                PowerProfile.BALANCED to "Consumo equilibrado (${deviceState.batteryPct}% batería)"
        }
    }
}

/**
 * Lector seguro de telemetría de batería, ahorro, temperatura y RAM en Android.
 */
object DeviceResourceProbe {

    fun sample(
        context: Context,
        swarmOnlinePeers: Int = 0,
        swarmDesiredOrRunning: Boolean = false,
    ): DeviceResourceState {
        val appCtx = context.applicationContext
        val batteryIntent = runCatching {
            appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
        } else {
            runCatching {
                val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            }.getOrNull() ?: 100
        }

        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = plugged != 0 ||
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val pm = runCatching { appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager }.getOrNull()
        val isPowerSave = runCatching { pm?.isPowerSaveMode == true }.getOrDefault(false)
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { pm?.currentThermalStatus ?: 0 }.getOrDefault(0)
        } else {
            0
        }

        val am = runCatching { appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager }.getOrNull()
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(memInfo) }
        val availMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)
        val totalMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(0L)

        return DeviceResourceState(
            batteryPct = batteryPct,
            isCharging = isCharging,
            isPowerSaveMode = isPowerSave,
            thermalStatus = thermalStatus,
            availRamMb = if (totalMb > 0L) availMb else 2048L,
            totalRamMb = if (totalMb > 0L) totalMb else 4096L,
            isLowMemory = memInfo.lowMemory || (totalMb > 0L && availMb in 1L..450L),
            swarmOnlinePeers = swarmOnlinePeers,
            swarmDesiredOrRunning = swarmDesiredOrRunning,
        )
    }
}
