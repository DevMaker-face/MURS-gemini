package com.example

import com.example.capabilities.sensors.DeviceOrientation
import com.example.capabilities.sensors.DiscoveredSensor
import com.example.capabilities.sensors.SensorKind
import com.example.capabilities.sensors.SensorPowerMode
import com.example.capabilities.sensors.SensorReactionEngine
import com.example.capabilities.sensors.ShakeDetector
import com.example.capabilities.sensors.ShakeEvent
import com.example.capabilities.sensors.ShakeIntensity
import com.example.capabilities.sensors.StudioAwarenessFormatter
import com.example.capabilities.sensors.StudioEnvironmentSnapshot
import com.example.domain.Emotion
import com.example.domain.MoodState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MurSensorPerceptionTest {

    @Test
    fun shakeDetectorIgnoresStillPhoneAndDetectsStrongShakeWithCooldown() {
        val detector = ShakeDetector(cooldownMs = 6_500L)

        // Inicialización + reposo plano en el escritorio
        assertNull(detector.onAccelerometerSample(0f, 0f, 9.81f, nowMs = 1_000L))
        assertNull(detector.onAccelerometerSample(0.05f, -0.02f, 9.80f, nowMs = 1_100L))
        assertNull(detector.onAccelerometerSample(0.10f, 0.03f, 9.79f, nowMs = 1_200L))

        // Sacudida fuerte (dos picos claros)
        assertNull(detector.onAccelerometerSample(22f, 10f, 9.8f, nowMs = 1_400L))
        val firstShake = detector.onAccelerometerSample(-20f, -12f, 10f, nowMs = 1_550L)
        assertNotNull(firstShake)
        assertEquals(ShakeIntensity.STRONG, firstShake!!.intensity)

        // Durante el cooldown no vuelve a disparar
        assertNull(detector.onAccelerometerSample(25f, 10f, 9.8f, nowMs = 3_000L))
        assertNull(detector.onAccelerometerSample(-24f, -11f, 9.8f, nowMs = 3_100L))

        // Pasado el cooldown vuelve a detectar
        assertNull(detector.onAccelerometerSample(22f, 8f, 9.8f, nowMs = 8_500L))
        val secondShake = detector.onAccelerometerSample(-21f, -9f, 9.8f, nowMs = 8_650L)
        assertNotNull(secondShake)
        assertEquals(ShakeIntensity.STRONG, secondShake!!.intensity)
    }

    @Test
    fun shakeDetectorClassifiesDeviceOrientation() {
        assertEquals(DeviceOrientation.FLAT_FACE_UP, ShakeDetector.classifyOrientation(0f, 0f, 9.8f))
        assertEquals(DeviceOrientation.FLAT_FACE_DOWN, ShakeDetector.classifyOrientation(0f, 0f, -9.8f))
        assertEquals(DeviceOrientation.UPRIGHT, ShakeDetector.classifyOrientation(0f, 9.6f, 1.2f))
        assertEquals(DeviceOrientation.TILTED, ShakeDetector.classifyOrientation(5.5f, 5.5f, 5.5f))
    }

    @Test
    fun shakeReactionChangesBasedOnCurrentMood() {
        val strongShake = ShakeEvent(ShakeIntensity.STRONG, peakDeltaMs2 = 18.4f, timestampMs = 10_000L)

        val happyMood = MoodState(valencia = 0.65f, tension = 0.10f, energia = 0.70f, vinculo = 0.60f, emocion = "happy")
        val happyReaction = SensorReactionEngine.applyShakeReaction(happyMood, strongShake)
        assertEquals(Emotion.HAPPY, happyReaction.emotion)
        assertTrue(happyReaction.updatedMood.valencia >= happyMood.valencia)
        assertTrue(happyReaction.spokenLine.contains("mareas", ignoreCase = true))

        val angryMood = MoodState(valencia = -0.50f, tension = 0.72f, energia = 0.65f, vinculo = 0.30f, emocion = "angry")
        val angryReaction = SensorReactionEngine.applyShakeReaction(angryMood, strongShake)
        assertEquals(Emotion.ANGRY, angryReaction.emotion)
        assertTrue(angryReaction.updatedMood.tension > angryMood.tension)
        assertTrue(angryReaction.updatedMood.valencia < angryMood.valencia)

        val sleepyMood = MoodState(valencia = 0.0f, tension = 0.10f, energia = 0.10f, vinculo = 0.50f, emocion = "sleep")
        val sleepyReaction = SensorReactionEngine.applyShakeReaction(sleepyMood, strongShake)
        assertTrue(sleepyReaction.updatedMood.energia > sleepyMood.energia)
        assertTrue(sleepyReaction.spokenLine.contains("despertaste", ignoreCase = true))
    }

    @Test
    fun studioAwarenessFormatterAdaptsDynamicallyToAvailableSensorsOnly() {
        val minimalSnapshot = StudioEnvironmentSnapshot(
            powerMode = SensorPowerMode.BACKGROUND_LOW_POWER,
            sensorsEnabled = true,
            isBackground = true,
            discoveredSensors = listOf(
                DiscoveredSensor(SensorKind.ACCELEROMETER, "Accel", "Vendor", 0.25f),
            ),
            orientation = DeviceOrientation.FLAT_FACE_UP,
        )
        val minimalText = StudioAwarenessFormatter.describe(minimalSnapshot, nowMs = 5_000L)
        assertTrue(minimalText.contains("segundo plano", ignoreCase = true))
        assertTrue(minimalText.contains("sobre el escritorio", ignoreCase = true))
        assertFalse(minimalText.contains("lpm", ignoreCase = true))
        assertFalse(minimalText.contains("lux", ignoreCase = true))

        val richSnapshot = minimalSnapshot.copy(
            isBackground = false,
            discoveredSensors = listOf(
                DiscoveredSensor(SensorKind.ACCELEROMETER, "Accel", "Vendor", 0.25f),
                DiscoveredSensor(SensorKind.LIGHT, "Light", "Vendor", 0.1f),
                DiscoveredSensor(SensorKind.HEART_RATE, "HR", "Vendor", 1.2f, hasPermission = true),
            ),
            lux = 5f,
            heartRateBpm = 112,
            heartRateUpdatedAtMs = 4_000L,
            lastShakeAtMs = 3_000L,
            lastShakeIntensity = ShakeIntensity.STRONG,
        )
        val richText = StudioAwarenessFormatter.describe(richSnapshot, nowMs = 5_000L)
        assertTrue(richText.contains("penumbra", ignoreCase = true))
        assertTrue(richText.contains("112 lpm", ignoreCase = true))
        assertTrue(richText.contains("acelerado", ignoreCase = true))
        assertTrue(richText.contains("sacudida fuerte", ignoreCase = true))
    }

    @Test
    fun backgroundShakeNotificationRespectsQuietHoursProactivityAndCooldown() {
        assertTrue(
            SensorReactionEngine.shouldNotifyBackgroundShake(
                intensity = ShakeIntensity.STRONG,
                isQuiet = false,
                proactiveLevel = "default",
                lastNotifAtMs = 0L,
                nowMs = 200_000L,
            ),
        )
        // Ignora sacudidas suaves
        assertFalse(
            SensorReactionEngine.shouldNotifyBackgroundShake(
                intensity = ShakeIntensity.GENTLE,
                isQuiet = false,
                proactiveLevel = "default",
                lastNotifAtMs = 0L,
                nowMs = 200_000L,
            ),
        )
        // Respeta horas de silencio
        assertFalse(
            SensorReactionEngine.shouldNotifyBackgroundShake(
                intensity = ShakeIntensity.STRONG,
                isQuiet = true,
                proactiveLevel = "default",
                lastNotifAtMs = 0L,
                nowMs = 200_000L,
            ),
        )
        // Respeta proactividad apagada
        assertFalse(
            SensorReactionEngine.shouldNotifyBackgroundShake(
                intensity = ShakeIntensity.STRONG,
                isQuiet = false,
                proactiveLevel = "off",
                lastNotifAtMs = 0L,
                nowMs = 200_000L,
            ),
        )
        // Respeta cooldown de 2 minutos
        assertFalse(
            SensorReactionEngine.shouldNotifyBackgroundShake(
                intensity = ShakeIntensity.STRONG,
                isQuiet = false,
                proactiveLevel = "default",
                lastNotifAtMs = 150_000L,
                nowMs = 200_000L,
            ),
        )
    }

    @Test
    fun detectsDeviceInPocketAndInUserHandAccurately() {
        val now = 100_000L
        val onDesk = StudioEnvironmentSnapshot(
            sensorsEnabled = true,
            isBackground = false,
            discoveredSensors = listOf(
                DiscoveredSensor(SensorKind.ACCELEROMETER, "Accel", "Vendor", 0.2f),
                DiscoveredSensor(SensorKind.PROXIMITY, "Prox", "Vendor", 0.1f),
                DiscoveredSensor(SensorKind.LIGHT, "Light", "Vendor", 0.1f),
            ),
            orientation = DeviceOrientation.FLAT_FACE_UP,
            proximityNear = false,
            lux = 180f,
        )
        assertFalse(onDesk.isDeviceInPocket())
        assertFalse(onDesk.isDeviceInUserHand(now))
        assertFalse(onDesk.isDeviceInUseOrPocket(now))

        val inPocket = onDesk.copy(
            orientation = DeviceOrientation.UPRIGHT,
            proximityNear = true,
            lux = 3f,
        )
        assertTrue(inPocket.isDeviceInPocket())
        assertTrue(inPocket.isDeviceInUseOrPocket(now))
        assertTrue(StudioAwarenessFormatter.describe(inPocket, now).contains("bolsillo", ignoreCase = true))

        val inHandTilted = onDesk.copy(
            orientation = DeviceOrientation.TILTED,
            proximityNear = false,
            motionLevelMs2 = 0.45f,
            lux = 220f,
        )
        assertFalse(inHandTilted.isDeviceInPocket())
        assertTrue(inHandTilted.isDeviceInUserHand(now))
        assertTrue(inHandTilted.isDeviceInUseOrPocket(now))
        assertTrue(StudioAwarenessFormatter.describe(inHandTilted, now).contains("mano", ignoreCase = true))

        val recentlyShakenInHand = onDesk.copy(
            orientation = DeviceOrientation.UPRIGHT,
            lastShakeAtMs = now - 10_000L,
        )
        assertTrue(recentlyShakenInHand.isDeviceInUserHand(now))
        assertTrue(recentlyShakenInHand.isDeviceInUseOrPocket(now))
    }
}
