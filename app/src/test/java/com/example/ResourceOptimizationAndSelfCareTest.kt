package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.browser.MurBrowserController
import com.example.capabilities.agent.TurnOrigin
import com.example.capabilities.config.DeviceResourceState
import com.example.capabilities.config.MurCapabilitiesConfig
import com.example.capabilities.config.MurSelfCareEngine
import com.example.capabilities.config.PowerProfile
import com.example.capabilities.config.ResourcePolicyEngine
import com.example.capabilities.config.SelfCareActionKind
import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import com.example.capabilities.memory.StorageCategory
import com.example.capabilities.memory.StorageCategoryUsage
import com.example.capabilities.memory.StoragePressureLevel
import com.example.capabilities.memory.StorageReport
import com.example.data.MurLocalStore
import com.example.domain.MurTools
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ResourceOptimizationAndSelfCareTest {

    @Test
    fun resourcePolicyPausesRenderWhenOccludedOrBackgrounded() {
        val device = DeviceResourceState(
            batteryPct = 82,
            isCharging = false,
            isPowerSaveMode = false,
            thermalStatus = 0,
            availRamMb = 2200L,
            totalRamMb = 4096L,
            swarmOnlinePeers = 1,
            swarmDesiredOrRunning = true,
        )

        val idleVisible = ResourcePolicyEngine.computePolicy(
            configuredProfile = PowerProfile.AUTO,
            deviceState = device,
            appInForeground = true,
            stageOccluded = false,
            isAnimatingActive = false,
        )
        assertEquals(PowerProfile.BALANCED, idleVisible.resolvedProfile)
        assertEquals(24, idleVisible.targetAvatarFps)
        assertFalse(idleVisible.pauseAvatarRender)
        assertTrue(idleVisible.hologramAnimationsEnabled)

        val occludedIdle = ResourcePolicyEngine.computePolicy(
            configuredProfile = PowerProfile.AUTO,
            deviceState = device,
            appInForeground = true,
            stageOccluded = true,
            isAnimatingActive = false,
        )
        assertEquals(0, occludedIdle.targetAvatarFps)
        assertTrue(occludedIdle.pauseAvatarRender)
        assertFalse(occludedIdle.hologramAnimationsEnabled)

        val backgrounded = ResourcePolicyEngine.computePolicy(
            configuredProfile = PowerProfile.AUTO,
            deviceState = device,
            appInForeground = false,
            stageOccluded = false,
            isAnimatingActive = false,
        )
        assertEquals(PowerProfile.ECO, backgrounded.resolvedProfile)
        assertEquals(0, backgrounded.targetAvatarFps)
        assertTrue(backgrounded.sensorEcoMode)
        assertTrue(backgrounded.swarmBtScanLowPower)
    }

    @Test
    fun resourcePolicyDegradesGracefullyUnderBatteryThermalAndRamPressure() {
        val lowBattery = DeviceResourceState(
            batteryPct = 10,
            isCharging = false,
            swarmOnlinePeers = 1,
            swarmDesiredOrRunning = true,
        )
        val policy = ResourcePolicyEngine.computePolicy(
            configuredProfile = PowerProfile.ACTIVE,
            deviceState = lowBattery,
            appInForeground = true,
            stageOccluded = false,
            isAnimatingActive = false,
        )
        assertEquals(PowerProfile.ECO, policy.resolvedProfile)
        assertEquals(12, policy.targetAvatarFps)
        assertTrue(policy.sensorEcoMode)
        assertFalse(policy.holdSwarmLocks)
        assertEquals(90_000L, policy.keepaliveIntervalMs)
    }

    @Test
    fun selfCareEngineEnforcesAccessibleCareModeWithoutWeakeningSentinel() {
        val initial = MurCapabilitiesConfig(
            guardMode = "cautious",
            accessibleCareMode = false,
            speechSpeedScale = 1.05f,
            subtitleSizeScale = 1.0f,
        )
        val tuned = MurSelfCareEngine.applySafeComfortTuning(
            current = initial,
            accessibleCareMode = true,
            powerProfile = "eco",
            quietHoursStart = "21:30",
            quietHoursEnd = "invalid",
            proactiveLevel = "super_invalid",
        )
        assertTrue(tuned.accessibleCareMode)
        assertEquals("cautious", tuned.guardMode)
        assertEquals("eco", tuned.powerProfile)
        assertEquals("21:30", tuned.quietHoursStart)
        assertEquals("08:00", tuned.quietHoursEnd)
        assertEquals("default", tuned.proactiveLevel)
        assertTrue(MurSelfCareEngine.effectiveSpeechSpeed(tuned) <= MurSelfCareEngine.ACCESSIBLE_SPEECH_SPEED_CEILING)
        assertTrue(MurSelfCareEngine.effectiveSubtitleScale(tuned) >= MurSelfCareEngine.ACCESSIBLE_SUBTITLE_SCALE_FLOOR)
    }

    @Test
    fun selfCareEvaluationSurfacesPlainSpanishActionsAndSafeCacheCompaction() {
        val cfg = MurCapabilitiesConfig(autonomousManagementEnabled = true, accessibleCareMode = true)
        val dev = DeviceResourceState(batteryPct = 65, availRamMb = 1400L, totalRamMb = 4096L)
        val policy = ResourcePolicyEngine.computePolicy(
            configuredProfile = PowerProfile.AUTO,
            deviceState = dev,
            appInForeground = true,
            stageOccluded = false,
            isAnimatingActive = false,
        )
        val report = StorageReport(
            appTotalBytes = 190L * 1024L * 1024L,
            deviceFreeBytes = 900L * 1024L * 1024L,
            deviceAllocatableBytes = 180L * 1024L * 1024L,
            deviceTotalBytes = 32L * 1024L * 1024L * 1024L,
            pressure = StoragePressureLevel.HIGH,
            categories = listOf(
                StorageCategoryUsage(StorageCategory.CACHE, 42L * 1024L * 1024L, 12),
            ),
        )
        val eval = MurSelfCareEngine.evaluate(
            config = cfg,
            deviceState = dev,
            policy = policy,
            storageReport = report,
            notificationAccessEnabled = false,
            micGranted = false,
            hasReadyBrainModel = false,
            lastAutoCacheCompactionAtMs = 0L,
            nowMs = 10_000_000_000L,
        )
        assertTrue(eval.shouldRunSafeCacheCompaction)
        assertTrue(eval.suggestedActions.any { it.kind == SelfCareActionKind.COMPACT_SAFE_CACHE })
        assertTrue(eval.suggestedActions.any { it.kind == SelfCareActionKind.OPEN_NOTIF_ACCESS })
        assertTrue(eval.suggestedActions.any { it.kind == SelfCareActionKind.OPEN_APP_SETTINGS })
        assertTrue(eval.suggestedActions.any { it.kind == SelfCareActionKind.OPEN_MODEL_SETUP })
        assertTrue(eval.promptDigest.contains("INMUTABLE"))
    }

    @Test
    fun riskGateClassifiesMurSettingsDynamically() {
        assertEquals(
            RiskLevel.SAFE,
            RiskGate.assess("mur_settings", mapOf("action" to JsonPrimitive("status"))),
        )
        assertEquals(
            RiskLevel.SAFE,
            RiskGate.assess("mur_settings", mapOf("action" to JsonPrimitive("optimize_resources"))),
        )
        assertEquals(
            RiskLevel.MODERATE,
            RiskGate.assess(
                "mur_settings",
                mapOf(
                    "action" to JsonPrimitive("tune"),
                    "accessible_mode" to JsonPrimitive(true),
                    "power_profile" to JsonPrimitive("eco"),
                ),
            ),
        )
        assertEquals(
            RiskLevel.SENSITIVE,
            RiskGate.assess(
                "mur_settings",
                mapOf(
                    "action" to JsonPrimitive("tune"),
                    "camera_awareness" to JsonPrimitive(true),
                ),
            ),
        )
        assertEquals(
            RiskLevel.SENSITIVE,
            RiskGate.assess(
                "mur_settings",
                mapOf(
                    "action" to JsonPrimitive("tune"),
                    "autonomous_management" to JsonPrimitive(false),
                ),
            ),
        )
        assertEquals(
            RiskLevel.SENSITIVE,
            RiskGate.assess(
                "mur_settings",
                mapOf(
                    "action" to JsonPrimitive("tune"),
                    "open_settings_guide" to JsonPrimitive("notifications"),
                ),
            ),
        )
    }

    @Test
    fun murToolsRoutesAndIsolatesMurSettingsByTurnOrigin() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val subset1 = MurTools.fastToolSubsetNames("me cuesta leer y habla muy rápido")
        assertTrue(subset1.contains("mur_settings"))

        val subset2 = MurTools.fastToolSubsetNames("está consumiendo mucha batería y se calienta el celular")
        assertTrue(subset2.contains("mur_settings"))

        val tools = MurTools(
            context = context,
            store = MurLocalStore(context),
            browser = MurBrowserController(context),
            headless = true,
        )
        tools.activeTurnOrigin = TurnOrigin.AGENT
        val rejected = tools.execute("mur_settings", mapOf("action" to JsonPrimitive("status")))
        assertTrue(rejected.contains("Seguridad MUR"))

        tools.activeTurnOrigin = TurnOrigin.USER
        val allowed = tools.execute("mur_settings", mapOf("action" to JsonPrimitive("status")))
        assertTrue(allowed.contains("Estado actual:"))
    }

    @Test
    fun resourcePolicy_enforces8GbRamBudget_and15MinBackgroundUnloadWithSwarmDialogueProtection() {
        val healthy8Gb = DeviceResourceState(availRamMb = 3_200L, totalRamMb = 8_192L, isLowMemory = false)
        val tight8Gb = DeviceResourceState(availRamMb = 1_500L, totalRamMb = 8_192L, isLowMemory = false)
        val criticalLow = DeviceResourceState(availRamMb = 400L, totalRamMb = 8_192L, isLowMemory = true)

        assertTrue(ResourcePolicyEngine.canLoadLocalModel(healthy8Gb, estimatedModelRamMb = 1_850L))
        assertTrue(ResourcePolicyEngine.canLoadLocalModel(tight8Gb, estimatedModelRamMb = 750L))
        assertFalse(ResourcePolicyEngine.canLoadLocalModel(tight8Gb, estimatedModelRamMb = 1_850L))
        assertFalse(ResourcePolicyEngine.canLoadLocalModel(criticalLow, estimatedModelRamMb = 750L))

        val fifteenMin = ResourcePolicyEngine.LOCAL_LLM_BG_IDLE_UNLOAD_MS
        assertFalse(
            ResourcePolicyEngine.shouldUnloadLocalModelOnIdle(
                appInForeground = true,
                backgroundIdleMs = fifteenMin * 2,
                isSwarmDialogueActive = false,
                isLowMemory = false,
            ),
        )
        assertFalse(
            ResourcePolicyEngine.shouldUnloadLocalModelOnIdle(
                appInForeground = false,
                backgroundIdleMs = fifteenMin - 1_000L,
                isSwarmDialogueActive = false,
                isLowMemory = false,
            ),
        )
        assertFalse(
            ResourcePolicyEngine.shouldUnloadLocalModelOnIdle(
                appInForeground = false,
                backgroundIdleMs = fifteenMin + 60_000L,
                isSwarmDialogueActive = true,
                isLowMemory = false,
            ),
        )
        assertTrue(
            ResourcePolicyEngine.shouldUnloadLocalModelOnIdle(
                appInForeground = false,
                backgroundIdleMs = fifteenMin,
                isSwarmDialogueActive = false,
                isLowMemory = false,
            ),
        )
        assertTrue(
            ResourcePolicyEngine.shouldUnloadLocalModelOnIdle(
                appInForeground = false,
                backgroundIdleMs = 1_000L,
                isSwarmDialogueActive = true,
                isLowMemory = true,
            ),
        )

        val tuned = MurSelfCareEngine.applySafeComfortTuning(
            current = MurCapabilitiesConfig(),
            cameraGazeSeconds = 5,
        )
        assertEquals(15, tuned.cameraGazeIntervalSec)
        val tunedHigh = MurSelfCareEngine.applySafeComfortTuning(
            current = tuned,
            cameraGazeSeconds = 90,
        )
        assertEquals(45, tunedHigh.cameraGazeIntervalSec)
    }
}
