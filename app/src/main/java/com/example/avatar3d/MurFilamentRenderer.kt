package com.example.avatar3d

import android.content.Context
import android.opengl.Matrix
import android.util.Log
import android.view.Surface
import android.view.TextureView
import com.example.capabilities.avatars.AvatarMorphAliases
import com.example.capabilities.avatars.BoneMapper
import com.example.domain.AvatarPersona
import com.example.domain.BodyPose
import com.example.domain.CameraView
import com.example.domain.Emotion
import com.example.domain.MoodState
import com.example.domain.PresenceStatus
import com.example.domain.TouchReactionSnapshot
import com.example.domain.TouchType
import com.example.domain.TouchZone
import com.example.ui.ActiveGestureEvent
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.TransformManager
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.Utils
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAG = "MurFilamentRenderer"

data class AvatarRenderSnapshot(
    val status: PresenceStatus = PresenceStatus.IDLE,
    val emotion: Emotion = Emotion.NEUTRAL,
    val moodState: MoodState = MoodState(),
    val cameraView: CameraView = CameraView.UPPER,
    val cameraZoom: Float = 1.0f,
    val avatar: AvatarPersona = AvatarPersona.AVATURN,
    /** Avatar personalizado activo (id); null = el avatar incorporado. */
    val customAvatarId: String? = null,
    /** Giro en Y del avatar actual (grados); se aplica a la raíz del GLB al cargar. */
    val avatarYawDegrees: Float = 0f,
    /** True si el usuario fijó el giro manualmente; false permite autocorrección si aparece de espaldas. */
    val yawLockedByUser: Boolean = false,
    val activeGesture: ActiveGestureEvent? = null,
    val activeHeadAction: String? = null,
    val activeGaze: String = "persona",
    val activePosture: String = "erguida",
    val activePose: BodyPose? = null,
    val idleCycle: Int = 0,
    val gazeDragX: Float = 0f,
    val gazeDragY: Float = 0f,
    val touchReaction: TouchReactionSnapshot? = null,
    val isBrowsing: Boolean = false,
    val diagnosticSession: AvatarDiagnosticSession? = null,
    /** Id de petición de lectura de extremidades; el renderer responde al cambiar. */
    val limbSnapshotRequest: Long = 0L,
)

/** Devuelve los avatares incorporados cuyo archivo existe realmente en `assets/avatars/`. */
fun availableAvatarPersonas(context: Context): List<AvatarPersona> {
    val bundled = runCatching { context.assets.list("avatars")?.toSet().orEmpty() }
        .getOrDefault(emptySet())
    return AvatarPersona.entries.filter { persona ->
        persona.assetPath.substringAfterLast('/') in bundled
    }.ifEmpty { listOf(AvatarPersona.AVATURN) }
}

/** Resuelve una persona a un avatar incorporado disponible (con respaldo seguro). */
fun resolveBundledAvatarPersona(context: Context, requested: AvatarPersona): AvatarPersona {
    val available = availableAvatarPersonas(context)
    return if (requested in available) requested else available.first()
}

class MurFilamentRenderer(
    private val context: Context,
    private val onReadyChanged: (Boolean) -> Unit,
    private val onSkeletonDiscovered: (List<String>) -> Unit = {},
    private val onAvatarCalibrated: (AvatarCalibration) -> Unit = {},
    private val onDiagnosticCompleted: (AvatarDiagnosticReport) -> Unit = {},
    /** Lectura de vuelta REAL de dónde quedaron las extremidades tras aplicar una pose. */
    private val onLimbSnapshotCompleted: (Map<String, FloatArray>) -> Unit = {},
) {
    companion object {
        @Volatile
        private var filamentInitialized = false

        fun ensureInit() {
            if (!filamentInitialized) {
                synchronized(this) {
                    if (!filamentInitialized) {
                        Filament.init()
                        Utils.init()
                        filamentInitialized = true
                    }
                }
            }
        }

        internal const val SWAP_FADE_OUT_WAIT_NANOS = 180_000_000L
        internal const val POST_UPLOAD_WARMUP_STEPS = 30
        internal const val POST_UPLOAD_WARMUP_DT = 0.032f
        internal const val POST_UPLOAD_SETTLE_FRAMES = 2
        internal const val DIAGNOSTIC_DURATION_SEC = 3.0f

        internal fun isSwapFadeOutComplete(nowNanos: Long, swapFadeOutWaitUntilNanos: Long): Boolean =
            swapFadeOutWaitUntilNanos <= 0L || nowNanos >= swapFadeOutWaitUntilNanos

        private val CORE_BONES = arrayOf(
            "Hips", "Spine", "Spine1", "Spine2", "Neck", "Head",
            "LeftEye", "RightEye",
            "LeftShoulder", "LeftArm", "LeftForeArm", "LeftHand",
            "RightShoulder", "RightArm", "RightForeArm", "RightHand",
            "LeftUpLeg", "LeftLeg", "LeftFoot",
            "RightUpLeg", "RightLeg", "RightFoot",
        )

        private val OPTIONAL_FACIAL_BONES = arrayOf(
            "Jaw", "Tongue",
            "LeftUpperEyelid", "RightUpperEyelid",
            "LeftLowerEyelid", "RightLowerEyelid",
        )

        private val FINGER_GROUPS = arrayOf("Thumb", "Index", "Middle", "Ring", "Pinky")

        /** Extremidades/puntos whose world position we read back to verify a pose. */
        private val LIMB_SNAPSHOT_BONES = arrayOf(
            "Head", "LeftHand", "RightHand", "LeftForeArm", "RightForeArm",
            "LeftFoot", "RightFoot", "Hips",
        )

        /**
         * Detecta en coordenadas mundiales reales de Filament si el avatar quedó mirando -Z
         * (dando la espalda a la cámara en +Z):
         * - Cara al frente (+Z): LeftArm está en +X, RightArm en -X, ojos/dedos delante en +Z.
         * - De espaldas (-Z): LeftArm está en -X, RightArm en +X, ojos/dedos detrás en -Z.
         */
        internal fun isFacingBackwardInWorld(
            leftArmX: Float?,
            rightArmX: Float?,
            headZ: Float? = null,
            eyeZ: Float? = null,
            footZ: Float? = null,
            toeZ: Float? = null,
        ): Boolean {
            if (leftArmX != null && rightArmX != null) {
                val armSpanX = leftArmX - rightArmX
                if (abs(armSpanX) >= 0.04f) {
                    return armSpanX < 0f
                }
            }
            val eyeDelta = if (headZ != null && eyeZ != null) eyeZ - headZ else null
            if (eyeDelta != null && abs(eyeDelta) > 0.008f) return eyeDelta < 0f
            val toeDelta = if (footZ != null && toeZ != null) toeZ - footZ else null
            if (toeDelta != null && abs(toeDelta) > 0.01f) return toeDelta < 0f
            return false
        }
    }

    init {
        ensureInit()
    }

    private val engine: Engine = Engine.create()
    private val renderer: Renderer = engine.createRenderer()
    private val scene: Scene = engine.createScene()
    private val view: View = engine.createView()
    private val cameraEntity: Int = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity)

    private val materialProvider = UbershaderProvider(engine)
    private val assetLoader = AssetLoader(engine, materialProvider, EntityManager.get())
    private val resourceLoader = ResourceLoader(engine)

    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply {
        isOpaque = false
    }

    private val ioExecutor = Executors.newSingleThreadExecutor()

    /** Qué avatar se está subiendo: incorporado (persona) o personalizado (id). */
    private data class AvatarRequest(
        val persona: AvatarPersona?,
        val customId: String?,
        val yawDegrees: Float = 0f,
        val yawWasSetByUser: Boolean = false,
        val vrmMurToNodeName: Map<String, String> = emptyMap(),
        val morphMetadata: com.example.capabilities.avatars.AvatarMorphMetadata =
            com.example.capabilities.avatars.AvatarMorphMetadata(),
    ) {
        fun label(): String = customId ?: persona?.name ?: "?"
    }

    private class PreparedGlb(
        val buffer: ByteBuffer,
        val vrmMurToNodeName: Map<String, String>,
        val morphMetadata: com.example.capabilities.avatars.AvatarMorphMetadata,
    )

    private val pendingUpload = AtomicReference<Pair<AvatarRequest, ByteBuffer>?>(null)

    private var swapChain: SwapChain? = null
    private var asset: FilamentAsset? = null
    private var requestedPersona: AvatarPersona? = null
    private var loadedPersona: AvatarPersona? = null
    private var requestedCustomId: String? = null
    private var loadedCustomId: String? = null
    /** Giro del snapshot que originó la carga actual/en vuelo. */
    private var requestedSourceYawDegrees: Float = 0f
    /** Giro final aplicado a la raíz del asset cargado (incluye autocorrección). */
    private var appliedYawDegrees: Float = 0f
    private var swapFadeOutWaitUntilNanos: Long = 0L
    private var pendingReadyRevealFrames: Int = 0
    private var isDestroyed = false

    /**
     * Rollback en runtime: si un GLB personalizado falla al crear el asset,
     * se avisa al ViewModel para volver al avatar incorporado sin intervención.
     */
    var onCustomAvatarLoadFailed: ((String) -> Unit)? = null
    /** Notifica al ViewModel si Filament detectó y corrigió un avatar que cargó de espaldas. */
    var onAutoYawCorrected: ((customId: String?, personaId: String?, newYawDegrees: Float) -> Unit)? = null

    private var indirectLight: IndirectLight? = null
    private var keyLightEntity = 0
    private var fillLightEntity = 0
    private var rimLightEntity = 0

    // Cached GLB bone hierarchy & anatomical rest-pose orientation matrices (zero alloc per frame)
    private val boneEntities = HashMap<String, Int>(64)
    private val restLocalMatrices = HashMap<String, FloatArray>(64)
    private val worldRestRot = HashMap<String, FloatArray>(32)
    private val worldRestInv = HashMap<String, FloatArray>(32)
    private val boneStates = HashMap<String, BoneAnimState>(64)
    private var leftArmRestAngleDeg = 90f
    private var rightArmRestAngleDeg = -90f

    private val tmpWorld = FloatArray(16)
    private val tmpMid = FloatArray(16)
    private val tmpLocalDelta = FloatArray(16)
    private val tmpOut = FloatArray(16)

    private class BoneAnimState(
        var pitch: Float = 0f,
        var yaw: Float = 0f,
        var roll: Float = 0f,
        var vPitch: Float = 0f,
        var vYaw: Float = 0f,
        var vRoll: Float = 0f,
    )

    // Pre-indexed zero-allocation morph target tables for the loaded GLB
    private val morphRenderables = ArrayList<MorphRenderable>(8)
    private val morphNameToGlobalIdx = HashMap<String, Int>(80)
    private var morphGoals = FloatArray(0)
    private var morphCurrent = FloatArray(0)
    private var morphEyeBlinkLeftIdx = -1
    private var morphEyeBlinkRightIdx = -1
    private var morphMouthSmileIdx = -1
    private var morphMouthSmileLeftIdx = -1
    private var morphMouthSmileRightIdx = -1
    private var morphCheekSquintLeftIdx = -1
    private var morphCheekSquintRightIdx = -1
    private var morphBrowOuterUpLeftIdx = -1
    private var morphBrowOuterUpRightIdx = -1
    private var morphBrowInnerUpIdx = -1
    private var morphBrowDownLeftIdx = -1
    private var morphBrowDownRightIdx = -1
    private var morphMouthFrownLeftIdx = -1
    private var morphMouthFrownRightIdx = -1
    private var morphMouthFunnelIdx = -1
    private var morphMouthStretchLeftIdx = -1
    private var morphMouthStretchRightIdx = -1
    private var morphEyeSquintLeftIdx = -1
    private var morphEyeSquintRightIdx = -1
    private var morphEyesClosedIdx = -1
    private var morphJawOpenIdx = -1
    private var morphMouthOpenIdx = -1
    private var morphMouthCloseIdx = -1
    private var morphMouthPuckerIdx = -1
    private var morphEyeLookInLeftIdx = -1
    private var morphEyeLookInRightIdx = -1
    private var morphEyeLookOutLeftIdx = -1
    private var morphEyeLookOutRightIdx = -1
    private var morphEyeLookUpLeftIdx = -1
    private var morphEyeLookUpRightIdx = -1
    private var morphEyeLookDownLeftIdx = -1
    private var morphEyeLookDownRightIdx = -1
    private var morphLookLeftIdx = -1
    private var morphLookRightIdx = -1
    private var morphLookUpIdx = -1
    private var morphLookDownIdx = -1
    private val visemeGlobalIdx = HashMap<String, Int>(16)
    private var rawMorphTargetTotal = 0
    private var vrmExpressionBindTotal = 0
    private var unmappedMorphSamples: List<String> = emptyList()
    private var lastLookAtType: String = ""
    private var lastDiscoveredBones: List<String> = emptyList()
    private var lastMissingBones: List<String> = emptyList()

    private var modelMinY = 0f
    private var modelMaxY = 1.85f
    private var headWorldY = 1.67f
    private var viewportAspect = 9f / 16f
    private var lastProjFov = -1f
    private var lastProjAspect = -1f

    // Smooth camera & expressive micro-behavior state
    private var camEyeY = 1.56f
    private var camEyeZ = 1.38f
    private var camTargetY = 1.48f
    private var camFov = 32f
    private var blinkValue = 0f
    private var latestEffectiveBlink = 0f
    private var lastEyeYawDeg = 0f
    private var lastEyePitchDeg = 0f
    private var nextBlinkTimeSec = 2.6
    private var doubleBlinkQueued = false
    private var saccadeTargetYaw = 0f
    private var saccadeTargetPitch = 0f
    private var nextSaccadeTimeSec = 1.5
    private var speechBeatEnergy = 0f
    private var lastFrameNanos = 0L

    // On-demand live diagnostic sweep state (only active when MUR invokes avatar_diagnose)
    private var activeDiagnosticId: Long = 0L
    private var diagnosticStartSec: Double = 0.0
    private var diagnosticReported: Boolean = false

    // Lectura de extremidades bajo demanda (verificación real de poses / avatar_adapt)
    private var activeLimbSnapshotId: Long = 0L

    private val touchPhysics = TouchPhysicsSimulation()
    private val bodyProjection = BodyProjectionUpdater()

    @Volatile
    private var latestBodyHitMap: ProjectedBodyHitMap? = null

    @Volatile
    var snapshot: AvatarRenderSnapshot = AvatarRenderSnapshot()

    @Volatile
    var telemetry: AvatarLiveTelemetry = AvatarLiveTelemetry()

    fun hitTestBody(u: Float, v: Float): BodyHitResult? =
        latestBodyHitMap?.hitTest(u, v)

    private class VrmLocalBind(
        val globalIdx: Int,
        val localIdx: Int,
        val weightScale: Float,
    )

    private class MorphRenderable(
        val entity: Int,
        val localToGlobalIdx: IntArray,
        val vrmBinds: List<VrmLocalBind> = emptyList(),
        val weights: FloatArray,
        val scratchWeights: FloatArray = FloatArray(weights.size),
        var forceUpload: Boolean = true,
    )

    private data class CameraGoal(
        val targetY: Float,
        val eyeY: Float,
        val z: Float,
        val fov: Float,
    )

    init {
        view.scene = scene
        view.camera = camera
        view.blendMode = View.BlendMode.TRANSLUCENT
        view.antiAliasing = View.AntiAliasing.FXAA
        renderer.clearOptions = renderer.clearOptions.apply {
            clear = true
            clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        }
        scene.skybox = null
        setupStudioLighting()
    }

    fun attachTo(textureView: TextureView) {
        textureView.isOpaque = false
        uiHelper.renderCallback = object : UiHelper.RendererCallback {
            override fun onNativeWindowChanged(surface: Surface) {
                swapChain?.let { engine.destroySwapChain(it) }
                swapChain = engine.createSwapChain(surface, uiHelper.swapChainFlags)
            }

            override fun onDetachedFromSurface() {
                swapChain?.let {
                    engine.destroySwapChain(it)
                    swapChain = null
                }
            }

            override fun onResized(width: Int, height: Int) {
                if (width <= 0 || height <= 0) return
                viewportAspect = width.toFloat() / height.toFloat()
                view.viewport = Viewport(0, 0, width, height)
                updateCameraProjection(force = true)
            }
        }
        uiHelper.attachTo(textureView)
        requestAvatarLoad(snapshot.avatar, snapshot.avatarYawDegrees, snapshot.yawLockedByUser)
    }

    private fun requestAvatarLoad(persona: AvatarPersona, yawDegrees: Float = 0f, yawLockedByUser: Boolean = false) {
        val yaw = com.example.capabilities.avatars.AvatarOrientation.normalizeYaw(yawDegrees)
        if (isDestroyed ||
            (requestedPersona == persona && requestedCustomId == null &&
                kotlin.math.abs(requestedSourceYawDegrees - yaw) < 0.01f)
        ) {
            return
        }
        requestedPersona = persona
        requestedCustomId = null
        requestedSourceYawDegrees = yaw
        pendingReadyRevealFrames = 0
        swapFadeOutWaitUntilNanos = if (asset != null) System.nanoTime() + SWAP_FADE_OUT_WAIT_NANOS else 0L
        onReadyChanged(false)

        val resolvedPersona = resolveBundledAvatarPersona(context, persona)
        val usingFallback = resolvedPersona != persona
        val effectiveYaw = if (usingFallback) resolvedPersona.yawDegrees else yaw
        val assetPath = resolvedPersona.assetPath
        if (usingFallback) {
            Log.w(TAG, "Avatar asset ${persona.assetPath} not bundled; falling back to $assetPath (yaw=$effectiveYaw°)")
        }

        ioExecutor.execute {
            if (isDestroyed || requestedPersona != persona || requestedCustomId != null) return@execute
            try {
                val prepared = readAssetToPreparedGlb(assetPath)
                if (!isDestroyed && requestedPersona == persona && requestedCustomId == null &&
                    kotlin.math.abs(requestedSourceYawDegrees - yaw) < 0.01f
                ) {
                    pendingUpload.set(
                        AvatarRequest(
                            persona = persona,
                            customId = null,
                            yawDegrees = effectiveYaw,
                            yawWasSetByUser = yawLockedByUser,
                            vrmMurToNodeName = prepared.vrmMurToNodeName,
                            morphMetadata = prepared.morphMetadata,
                        ) to prepared.buffer,
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed reading GLB $assetPath off-thread", e)
            }
        }
    }

    /**
     * Carga un avatar personalizado GLB desde `filesDir/avatars/avatar_<id>.glb`
     * (Fase avatares). El resto del pipeline es idéntico al de los incorporados:
     * createAsset no distingue el origen de los bytes. Si el archivo falta o
     * Filament falla, se avisa al VM para volver al avatar incorporado.
     */
    private fun requestCustomAvatarLoad(customId: String, yawDegrees: Float = 0f, yawLockedByUser: Boolean = false) {
        if (isDestroyed) return
        val yaw = com.example.capabilities.avatars.AvatarOrientation.normalizeYaw(yawDegrees)
        if (requestedCustomId == customId && loadedCustomId == customId &&
            kotlin.math.abs(requestedSourceYawDegrees - yaw) < 0.01f
        ) {
            return
        }
        requestedPersona = null
        requestedCustomId = customId
        requestedSourceYawDegrees = yaw
        pendingReadyRevealFrames = 0
        swapFadeOutWaitUntilNanos = if (asset != null) System.nanoTime() + SWAP_FADE_OUT_WAIT_NANOS else 0L
        onReadyChanged(false)

        ioExecutor.execute {
            if (isDestroyed || requestedCustomId != customId) return@execute
            try {
                val file = File(context.filesDir, "avatars/avatar_$customId.glb")
                if (!file.isFile) {
                    Log.e(TAG, "Custom avatar file missing: ${file.absolutePath}")
                    onCustomAvatarLoadFailed?.invoke(customId)
                    return@execute
                }
                val prepared = readFileToPreparedGlb(file)
                if (!isDestroyed && requestedCustomId == customId &&
                    kotlin.math.abs(requestedSourceYawDegrees - yaw) < 0.01f
                ) {
                    pendingUpload.set(
                        AvatarRequest(
                            persona = null,
                            customId = customId,
                            yawDegrees = yaw,
                            yawWasSetByUser = yawLockedByUser,
                            vrmMurToNodeName = prepared.vrmMurToNodeName,
                            morphMetadata = prepared.morphMetadata,
                        ) to prepared.buffer,
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed reading custom avatar $customId off-thread", e)
                onCustomAvatarLoadFailed?.invoke(customId)
            }
        }
    }

    private fun readFileToPreparedGlb(file: File): PreparedGlb =
        toPreparedGlb(file.readBytes())

    private fun readAssetToPreparedGlb(assetPath: String): PreparedGlb {
        val bytes = runCatching {
            context.assets.openFd(assetPath).use { afd ->
                val buf = ByteArray(afd.declaredLength.toInt())
                java.io.FileInputStream(afd.fileDescriptor).use { fis ->
                    fis.channel.position(afd.startOffset)
                    var offset = 0
                    while (offset < buf.size) {
                        val read = fis.channel.read(java.nio.ByteBuffer.wrap(buf, offset, buf.size - offset))
                        if (read < 0) break
                        offset += read
                    }
                }
                buf
            }
        }.getOrElse {
            // Asset comprimido o no apto para openFd: streaming normal.
            context.assets.open(assetPath).use { input ->
                val out = java.io.ByteArrayOutputStream(input.available().coerceAtLeast(1024))
                val scratch = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(scratch)
                    if (read <= 0) break
                    out.write(scratch, 0, read)
                }
                out.toByteArray()
            }
        }
        return toPreparedGlb(bytes)
    }

    /**
     * Buffer directo con el parche de mimeType del GLB (GlbMimePatcher):
     * UniGLTF escribe "image\/png" y gltfio busca el proveedor de texturas
     * con la cadena literal — sin parche, las texturas PNG se pierden.
     */
    private fun toPreparedGlb(bytes: ByteArray): PreparedGlb {
        val vrmBones = com.example.capabilities.avatars.AvatarGlbInspector.extractVrmHumanoidBoneMap(bytes)
        val morphMeta = com.example.capabilities.avatars.AvatarGlbInspector.extractMorphMetadata(bytes)
        val fixed = com.example.capabilities.avatars.GlbMimePatcher.apply(bytes)
        val direct = ByteBuffer.allocateDirect(fixed.size)
        direct.put(fixed)
        direct.flip()
        return PreparedGlb(direct, vrmBones, morphMeta)
    }

    private fun commitPendingUploadIfReady(frameTimeNanos: Long) {
        if (pendingUpload.get() == null) return
        if (!isSwapFadeOutComplete(System.nanoTime(), swapFadeOutWaitUntilNanos)) return
        val pending = pendingUpload.getAndSet(null) ?: return
        val (request, buffer) = pending
        if (isDestroyed) return
        // Descarta subidas que quedaron obsoletas (cambio de avatar o de yaw mientras leía).
        val stillCurrent = if (request.customId != null) {
            requestedCustomId == request.customId &&
                kotlin.math.abs(request.yawDegrees - requestedSourceYawDegrees) < 0.01f
        } else {
            request.persona == requestedPersona && requestedCustomId == null
        }
        if (!stillCurrent) return

        try {
            swapFadeOutWaitUntilNanos = 0L
            unloadCurrentAsset()
            val loaded = assetLoader.createAsset(buffer)
            if (loaded == null) {
                Log.e(TAG, "createAsset returned null for ${request.label()}")
                request.customId?.let { onCustomAvatarLoadFailed?.invoke(it) }
                return
            }
            resourceLoader.loadResources(loaded)
            loaded.releaseSourceData()
            scene.addEntities(loaded.entities)
            asset = loaded
            loadedPersona = request.persona
            loadedCustomId = request.customId
            applyRootYaw(loaded, request.yawDegrees)
            var finalYaw = request.yawDegrees
            var autoCorrected = false
            var structure = cacheAssetStructureAndCheckBackward(loaded, request.vrmMurToNodeName, request.morphMetadata)
            if (structure.facingBackward && !request.yawWasSetByUser) {
                Log.w(TAG, "Avatar ${request.label()} cargó de espaldas (-Z); aplicando giro automático +180°")
                applyRootYaw(loaded, 180f)
                finalYaw = com.example.capabilities.avatars.AvatarOrientation.normalizeYaw(request.yawDegrees + 180f)
                clearCachedStructureOnly()
                structure = cacheAssetStructureAndCheckBackward(loaded, request.vrmMurToNodeName, request.morphMetadata)
                autoCorrected = true
                onAutoYawCorrected?.invoke(request.customId, request.persona?.id, finalYaw)
            }
            appliedYawDegrees = finalYaw
            emitSkeletonAndCalibration(
                discoveredBones = structure.discoveredBones,
                candidateNames = structure.candidateNames,
                customId = request.customId,
                personaId = request.persona?.id,
                finalYaw = finalYaw,
                autoCorrected = autoCorrected,
            )
            if (kotlin.math.abs(finalYaw) >= 0.01f) {
                Log.i(TAG, "Root yaw $finalYaw° applied to ${request.label()}")
            }
            warmUpInitialPostureAndCamera(loaded, snapshot, frameTimeNanos)
            pendingReadyRevealFrames = POST_UPLOAD_SETTLE_FRAMES
        } catch (e: Exception) {
            Log.e(TAG, "Failed uploading GLB ${request.label()} to Filament", e)
            request.customId?.let { onCustomAvatarLoadFailed?.invoke(it) }
        }
    }

    private fun warmUpInitialPostureAndCamera(
        loaded: FilamentAsset,
        snap: AvatarRenderSnapshot,
        frameTimeNanos: Long,
    ) {
        val timeSec = frameTimeNanos / 1_000_000_000.0
        speechBeatEnergy = if (snap.status == PresenceStatus.SPEAKING) {
            telemetry.sampleMouthFrame().amplitude
        } else {
            0f
        }
        nextBlinkTimeSec = timeSec + 2.4
        blinkValue = 0f
        latestEffectiveBlink = 0f

        updateCamera(snap, timeSec, dt = 1.0f)

        val emptyMouth = AvatarLiveTelemetry.MouthFrame()
        val tm = engine.transformManager
        tm.openLocalTransformTransaction()
        repeat(POST_UPLOAD_WARMUP_STEPS) {
            animateBones(snap, emptyMouth, timeSec, frameTimeNanos, POST_UPLOAD_WARMUP_DT, tm)
        }
        tm.commitLocalTransformTransaction()
        animateMorphs(snap, emptyMouth, timeSec, dt = 1.0f)
        loaded.instance.animator.updateBoneMatrices()
    }

    private fun clearCachedStructureOnly() {
        boneEntities.clear()
        restLocalMatrices.clear()
        worldRestRot.clear()
        worldRestInv.clear()
        boneStates.clear()
        morphRenderables.clear()
        morphNameToGlobalIdx.clear()
        visemeGlobalIdx.clear()
        morphGoals = FloatArray(0)
        morphCurrent = FloatArray(0)
        rawMorphTargetTotal = 0
        vrmExpressionBindTotal = 0
        unmappedMorphSamples = emptyList()
        lastLookAtType = ""
        lastDiscoveredBones = emptyList()
        lastMissingBones = emptyList()
        leftArmRestAngleDeg = 90f
        rightArmRestAngleDeg = -90f
    }

    private fun unloadCurrentAsset() {
        pendingReadyRevealFrames = 0
        asset?.let { old ->
            scene.removeEntities(old.entities)
            assetLoader.destroyAsset(old)
            engine.flushAndWait()
        }
        asset = null
        loadedPersona = null
        loadedCustomId = null
        clearCachedStructureOnly()
    }

    /**
     * Giro en Y sobre la raíz del asset (Fase orientación): algunos rigs se
     * exportan "de espaldas" (Rin.vrm venía con yaw 180°). Se aplica ANTES de
     * cacheAssetStructure para que la pose de reposo del esqueleto ya incluya
     * el giro (poses aprendidas y hit-test quedan consistentes).
     */
    private fun applyRootYaw(loaded: FilamentAsset, yawDegrees: Float) {
        if (kotlin.math.abs(yawDegrees) < 0.01f) return
        val tm = engine.transformManager
        val root = loaded.root
        if (!tm.hasComponent(root)) {
            Log.w(TAG, "La raíz $root no tiene TransformManager; no se aplica yaw ${yawDegrees}°")
            return
        }
        // TransformManager usa ÍNDICES de instancia, no Entity: pasar la Entity
        // directamente rota otra instancia o provoca SIGSEGV nativo si no existe.
        val instance = tm.getInstance(root)
        if (instance <= 0) {
            Log.w(TAG, "Instancia inválida ($instance) para la raíz $root; no se aplica yaw")
            return
        }
        val rad = Math.toRadians(yawDegrees.toDouble()).toFloat()
        val cos = kotlin.math.cos(rad)
        val sin = kotlin.math.sin(rad)
        // Rotación alrededor de Y en column-major (Filament).
        val rot = floatArrayOf(
            cos, 0f, -sin, 0f,
            0f, 1f, 0f, 0f,
            sin, 0f, cos, 0f,
            0f, 0f, 0f, 1f,
        )
        // Rotar alrededor de +Y del MUNDO (rot * existing) conservando la traslación raíz,
        // para que un root con -90° X (Z-up de Blender) no quede boca abajo al girar 180°.
        val existing = FloatArray(16)
        tm.getTransform(instance, existing)
        val combined = FloatArray(16)
        android.opengl.Matrix.multiplyMM(combined, 0, rot, 0, existing, 0)
        combined[12] = existing[12]
        combined[13] = existing[13]
        combined[14] = existing[14]
        tm.setTransform(instance, combined)
    }

    private class CachedStructureResult(
        val discoveredBones: List<String>,
        val candidateNames: List<String>,
        val facingBackward: Boolean,
    )

    private fun cacheAssetStructureAndCheckBackward(
        loaded: FilamentAsset,
        vrmMurToNodeName: Map<String, String> = emptyMap(),
        morphMetadata: com.example.capabilities.avatars.AvatarMorphMetadata =
            com.example.capabilities.avatars.AvatarMorphMetadata(),
    ): CachedStructureResult {
        val box = loaded.boundingBox
        val halfExtent = box.halfExtent
        val center = box.center
        modelMinY = center[1] - halfExtent[1]
        modelMaxY = center[1] + halfExtent[1]
        headWorldY = modelMinY + (modelMaxY - modelMinY) * 0.905f

        val tm = engine.transformManager
        val rm = engine.renderableManager
        tm.openLocalTransformTransaction()
        tm.commitLocalTransformTransaction()
        val discoveredBones = ArrayList<String>(64)

        val candidateNames = ArrayList<String>(64).apply {
            addAll(CORE_BONES)
            add("LeftToeBase")
            add("RightToeBase")
            for (side in arrayOf("LeftHand", "RightHand")) {
                for (finger in FINGER_GROUPS) {
                    for (seg in 1..3) {
                        add("$side$finger$seg")
                    }
                }
            }
        }
        val allBoneTargets = ArrayList<String>(candidateNames.size + OPTIONAL_FACIAL_BONES.size).apply {
            addAll(candidateNames)
            addAll(OPTIONAL_FACIAL_BONES)
        }

        // Preferimos nodos que pertenezcan al skin / no sean mallas renderizables cuando un nombre se repite.
        val jointEntityByName = HashMap<String, Int>(loaded.entities.size)
        val jointNames = ArrayList<String>(loaded.entities.size)
        for (entity in loaded.entities) {
            val n = loaded.getName(entity)?.takeIf { it.isNotBlank() } ?: continue
            jointNames += n
            val isMesh = rm.hasComponent(entity)
            val prev = jointEntityByName[n]
            if (prev == null || (!isMesh && rm.hasComponent(prev))) {
                jointEntityByName[n] = entity
            }
        }
        val mappedJoints: Map<String, String> = runCatching {
            BoneMapper.mapToMur(jointNames)
        }.getOrDefault(emptyMap())

        fun findJointEntity(nodeName: String): Int {
            val candidate = jointEntityByName[nodeName]
            if (candidate != null && tm.hasComponent(candidate)) return candidate
            return loaded.getFirstEntityByName(nodeName)
        }

        var hipsX: Float? = null
        var leftArmPos: FloatArray? = null
        var leftForeArmPos: FloatArray? = null
        var rightArmPos: FloatArray? = null
        var rightForeArmPos: FloatArray? = null
        var headZ: Float? = null
        var leftEyeZ: Float? = null
        var rightEyeZ: Float? = null
        var leftFootZ: Float? = null
        var rightFootZ: Float? = null
        var leftToeZ: Float? = null
        var rightToeZ: Float? = null
        val worldScratch = FloatArray(16)
        for (name in allBoneTargets) {
            var entity = vrmMurToNodeName[name]?.let { vrmNode -> findJointEntity(vrmNode) } ?: 0
            if (entity == 0) {
                entity = findJointEntity(name)
            }
            if (entity == 0 && mappedJoints.isNotEmpty()) {
                mappedJoints[name]?.let { alias -> entity = findJointEntity(alias) }
            }
            if (entity == 0 || !tm.hasComponent(entity)) continue
            val inst = tm.getInstance(entity)
            if (inst <= 0) continue
            val localMat = FloatArray(16)
            tm.getTransform(inst, localMat)
            tm.getWorldTransform(inst, worldScratch)
            when (name) {
                "Hips" -> hipsX = worldScratch[12]
                "LeftArm" -> leftArmPos = floatArrayOf(worldScratch[12], worldScratch[13])
                "LeftForeArm" -> leftForeArmPos = floatArrayOf(worldScratch[12], worldScratch[13])
                "RightArm" -> rightArmPos = floatArrayOf(worldScratch[12], worldScratch[13])
                "RightForeArm" -> rightForeArmPos = floatArrayOf(worldScratch[12], worldScratch[13])
                "Head" -> headZ = worldScratch[14]
                "LeftEye" -> leftEyeZ = worldScratch[14]
                "RightEye" -> rightEyeZ = worldScratch[14]
                "LeftFoot" -> leftFootZ = worldScratch[14]
                "RightFoot" -> rightFootZ = worldScratch[14]
                "LeftToeBase" -> leftToeZ = worldScratch[14]
                "RightToeBase" -> rightToeZ = worldScratch[14]
            }

            val wRot = extractOrthonormalRotation(worldScratch)
            val wInv = FloatArray(16)
            Matrix.transposeM(wInv, 0, wRot, 0)

            boneEntities[name] = entity
            restLocalMatrices[name] = localMat
            worldRestRot[name] = wRot
            worldRestInv[name] = wInv
            boneStates[name] = BoneAnimState()
            discoveredBones += name
        }

        // Ángulo real del brazo (hueso -> antebrazo), no el eje local +Y:
        // en rigs VRM/VRoid ese eje apunta hacia arriba y el cálculo antiguo
        // daba 180°, cruzando los brazos en la cara al relajarlos.
        leftArmRestAngleDeg = restArmAngle(leftArmPos, leftForeArmPos, worldRestRot["LeftArm"], 90f)
        rightArmRestAngleDeg = restArmAngle(rightArmPos, rightForeArmPos, worldRestRot["RightArm"], -90f)
        Log.i(TAG, "Cached ${discoveredBones.size} bones. Arm rest angles: L=$leftArmRestAngleDeg R=$rightArmRestAngleDeg")

        lastLookAtType = morphMetadata.lookAtType
        val vrmMeshIds = morphMetadata.vrmExpressionBinds.mapTo(HashSet()) { it.meshIndex }
        val unmappedCollector = LinkedHashSet<String>()
        rawMorphTargetTotal = 0
        vrmExpressionBindTotal = 0

        for (entity in loaded.renderableEntities) {
            if (!rm.hasComponent(entity)) continue
            val inst = rm.getInstance(entity)
            val count = rm.getMorphTargetCount(inst)
            if (count <= 0) continue

            val entityName = loaded.getName(entity)?.trim().orEmpty()
            var meshIdx: Int? = morphMetadata.nodeNameToMeshIndex[entityName]
                ?: morphMetadata.meshNameToIndex[entityName]
            if (meshIdx == null) {
                val matchingCountMeshes = morphMetadata.meshPrimitiveTargetCounts.entries
                    .filter { (_, counts) -> count in counts }
                    .map { it.key }
                if (matchingCountMeshes.size == 1) {
                    meshIdx = matchingCountMeshes.first()
                } else if (vrmMeshIds.size == 1) {
                    val onlyVrmMesh = vrmMeshIds.first()
                    val vrmMaxIdx = morphMetadata.vrmExpressionBinds.maxOfOrNull { it.morphIndex } ?: -1
                    if (vrmMaxIdx < count) meshIdx = onlyVrmMesh
                }
            }

            val gltfioNames = loaded.getMorphTargetNames(entity)
            val metaMeshNames = meshIdx?.let { m ->
                morphMetadata.meshTargetNames[m]
                    ?: morphMetadata.primitiveTargetNames.entries.firstOrNull { (k, v) ->
                        k.first == m && v.size == count
                    }?.value
            }

            val localToGlobal = IntArray(count) { -1 }
            for (idx in 0 until count) {
                rawMorphTargetTotal++
                val rawName = gltfioNames?.getOrNull(idx)?.takeIf { it.isNotBlank() }
                    ?: metaMeshNames?.getOrNull(idx)?.takeIf { it.isNotBlank() }
                if (!rawName.isNullOrBlank()) {
                    val resolved = AvatarMorphAliases.resolve(rawName)
                    val globalIdx = morphNameToGlobalIdx.getOrPut(resolved) { morphNameToGlobalIdx.size }
                    localToGlobal[idx] = globalIdx
                    if (resolved == rawName.trim() && unmappedCollector.size < 10 &&
                        !resolved.startsWith("viseme_") && !resolved.startsWith("eye") &&
                        !resolved.startsWith("mouth") && !resolved.startsWith("brow") &&
                        !resolved.startsWith("jaw") && !resolved.startsWith("cheek") &&
                        !resolved.startsWith("look")
                    ) {
                        unmappedCollector += rawName.trim()
                    }
                }
            }

            val vrmBinds = if (meshIdx != null) {
                morphMetadata.vrmExpressionBinds.mapNotNull { bind ->
                    if (bind.meshIndex == meshIdx && bind.morphIndex in 0 until count) {
                        val gIdx = morphNameToGlobalIdx.getOrPut(bind.canonicalName) { morphNameToGlobalIdx.size }
                        vrmExpressionBindTotal++
                        VrmLocalBind(globalIdx = gIdx, localIdx = bind.morphIndex, weightScale = bind.weightScale)
                    } else null
                }
            } else emptyList()

            if (localToGlobal.any { it >= 0 } || vrmBinds.isNotEmpty()) {
                morphRenderables += MorphRenderable(
                    entity = entity,
                    localToGlobalIdx = localToGlobal,
                    vrmBinds = vrmBinds,
                    weights = FloatArray(count),
                )
            }
        }
        unmappedMorphSamples = unmappedCollector.toList()

        val totalMorphs = morphNameToGlobalIdx.size
        morphGoals = FloatArray(totalMorphs)
        morphCurrent = FloatArray(totalMorphs)

        morphEyeBlinkLeftIdx = morphNameToGlobalIdx["eyeBlinkLeft"] ?: -1
        morphEyeBlinkRightIdx = morphNameToGlobalIdx["eyeBlinkRight"] ?: -1
        morphMouthSmileIdx = morphNameToGlobalIdx["mouthSmile"] ?: -1
        morphMouthSmileLeftIdx = morphNameToGlobalIdx["mouthSmileLeft"] ?: -1
        morphMouthSmileRightIdx = morphNameToGlobalIdx["mouthSmileRight"] ?: -1
        morphCheekSquintLeftIdx = morphNameToGlobalIdx["cheekSquintLeft"] ?: -1
        morphCheekSquintRightIdx = morphNameToGlobalIdx["cheekSquintRight"] ?: -1
        morphBrowOuterUpLeftIdx = morphNameToGlobalIdx["browOuterUpLeft"] ?: -1
        morphBrowOuterUpRightIdx = morphNameToGlobalIdx["browOuterUpRight"] ?: -1
        morphBrowInnerUpIdx = morphNameToGlobalIdx["browInnerUp"] ?: -1
        morphBrowDownLeftIdx = morphNameToGlobalIdx["browDownLeft"] ?: -1
        morphBrowDownRightIdx = morphNameToGlobalIdx["browDownRight"] ?: -1
        morphMouthFrownLeftIdx = morphNameToGlobalIdx["mouthFrownLeft"] ?: -1
        morphMouthFrownRightIdx = morphNameToGlobalIdx["mouthFrownRight"] ?: -1
        morphMouthFunnelIdx = morphNameToGlobalIdx["mouthFunnel"] ?: -1
        morphMouthStretchLeftIdx = morphNameToGlobalIdx["mouthStretchLeft"] ?: -1
        morphMouthStretchRightIdx = morphNameToGlobalIdx["mouthStretchRight"] ?: -1
        morphEyeSquintLeftIdx = morphNameToGlobalIdx["eyeSquintLeft"] ?: -1
        morphEyeSquintRightIdx = morphNameToGlobalIdx["eyeSquintRight"] ?: -1
        morphEyesClosedIdx = morphNameToGlobalIdx["eyesClosed"] ?: -1
        morphJawOpenIdx = morphNameToGlobalIdx["jawOpen"] ?: -1
        morphMouthOpenIdx = morphNameToGlobalIdx["mouthOpen"] ?: -1
        morphMouthCloseIdx = morphNameToGlobalIdx["mouthClose"] ?: -1
        morphMouthPuckerIdx = morphNameToGlobalIdx["mouthPucker"] ?: -1
        morphEyeLookInLeftIdx = morphNameToGlobalIdx["eyeLookInLeft"] ?: -1
        morphEyeLookInRightIdx = morphNameToGlobalIdx["eyeLookInRight"] ?: -1
        morphEyeLookOutLeftIdx = morphNameToGlobalIdx["eyeLookOutLeft"] ?: -1
        morphEyeLookOutRightIdx = morphNameToGlobalIdx["eyeLookOutRight"] ?: -1
        morphEyeLookUpLeftIdx = morphNameToGlobalIdx["eyeLookUpLeft"] ?: -1
        morphEyeLookUpRightIdx = morphNameToGlobalIdx["eyeLookUpRight"] ?: -1
        morphEyeLookDownLeftIdx = morphNameToGlobalIdx["eyeLookDownLeft"] ?: -1
        morphEyeLookDownRightIdx = morphNameToGlobalIdx["eyeLookDownRight"] ?: -1
        morphLookLeftIdx = morphNameToGlobalIdx["lookLeft"] ?: -1
        morphLookRightIdx = morphNameToGlobalIdx["lookRight"] ?: -1
        morphLookUpIdx = morphNameToGlobalIdx["lookUp"] ?: -1
        morphLookDownIdx = morphNameToGlobalIdx["lookDown"] ?: -1

        visemeGlobalIdx.clear()
        val visemeNames = arrayOf(
            "sil", "PP", "FF", "TH", "DD", "kk", "CH", "SS", "nn", "RR", "aa", "E", "I", "O", "U"
        )
        for (v in visemeNames) {
            morphNameToGlobalIdx["viseme_$v"]?.let { visemeGlobalIdx[v] = it }
        }
        Log.i(
            TAG,
            "Morphs cached: raw=$rawMorphTargetTotal mapped=${morphNameToGlobalIdx.size} " +
                "vrmBinds=$vrmExpressionBindTotal visemes=${visemeGlobalIdx.size} lookAt=$lastLookAtType",
        )

        camTargetY = when (snapshot.cameraView) {
            CameraView.HEAD -> headWorldY - 0.02f
            CameraView.UPPER -> modelMinY + (modelMaxY - modelMinY) * 0.78f
            CameraView.FULL -> modelMinY + (modelMaxY - modelMinY) * 0.50f
        }
        camEyeY = camTargetY + 0.03f
        updateCameraProjection(force = true)

        val originX = hipsX ?: 0f
        val avgEyeZ = listOfNotNull(leftEyeZ, rightEyeZ).takeIf { it.isNotEmpty() }?.let { it.sum() / it.size }
        val avgFootZ = listOfNotNull(leftFootZ, rightFootZ).takeIf { it.isNotEmpty() }?.let { it.sum() / it.size }
        val avgToeZ = listOfNotNull(leftToeZ, rightToeZ).takeIf { it.isNotEmpty() }?.let { it.sum() / it.size }
        val effLeftX = leftArmPos?.get(0)?.takeIf { abs(it - originX) >= 0.02f } ?: leftForeArmPos?.get(0) ?: leftArmPos?.get(0)
        val effRightX = rightArmPos?.get(0)?.takeIf { abs(it - originX) >= 0.02f } ?: rightForeArmPos?.get(0) ?: rightArmPos?.get(0)
        val backward = isFacingBackwardInWorld(
            leftArmX = effLeftX,
            rightArmX = effRightX,
            headZ = headZ,
            eyeZ = avgEyeZ,
            footZ = avgFootZ,
            toeZ = avgToeZ,
        )
        return CachedStructureResult(
            discoveredBones = discoveredBones,
            candidateNames = candidateNames,
            facingBackward = backward,
        )
    }

    private fun emitSkeletonAndCalibration(
        discoveredBones: List<String>,
        candidateNames: List<String>,
        customId: String?,
        personaId: String?,
        finalYaw: Float,
        autoCorrected: Boolean,
    ) {
        onSkeletonDiscovered(discoveredBones)
        // Calibración: qué huesos responden de verdad, qué puede expresar el
        // rostro y cómo están de reposo los brazos. Se manda al ViewModel en
        // CADA carga de avatar (ya con la orientación final) para que el modelo comande solo lo real.
        val facialKeys = listOf(
            "eyeBlinkLeft", "eyeBlinkRight", "eyesClosed",
            "eyeSquintLeft", "eyeSquintRight", "eyeWideLeft", "eyeWideRight",
            "eyeLookInLeft", "eyeLookInRight", "eyeLookOutLeft", "eyeLookOutRight",
            "eyeLookUpLeft", "eyeLookUpRight", "eyeLookDownLeft", "eyeLookDownRight",
            "lookLeft", "lookRight", "lookUp", "lookDown",
            "browInnerUp", "browOuterUpLeft", "browOuterUpRight", "browDownLeft", "browDownRight",
            "cheekPuff", "cheekSquintLeft", "cheekSquintRight",
            "mouthSmile", "mouthSmileLeft", "mouthSmileRight",
            "mouthFrownLeft", "mouthFrownRight",
            "mouthPucker", "mouthFunnel", "mouthStretchLeft", "mouthStretchRight",
            "mouthClose", "jawOpen", "mouthOpen",
        )
        val discoveredSet = discoveredBones.toSet()
        val missing = candidateNames.filter { it !in discoveredSet }
        lastDiscoveredBones = discoveredBones.toList()
        lastMissingBones = missing
        onAvatarCalibrated(
            AvatarCalibration(
                discoveredBones = lastDiscoveredBones,
                missingBones = missing,
                facialMorphs = facialKeys.filter { morphNameToGlobalIdx.containsKey(it) },
                visemeCount = morphNameToGlobalIdx.keys.count { it.startsWith("viseme_") },
                armRestAngleL = leftArmRestAngleDeg,
                armRestAngleR = rightArmRestAngleDeg,
                heightMeters = modelMaxY - modelMinY,
                customId = customId,
                personaId = personaId,
                appliedYawDegrees = finalYaw,
                autoYawCorrected = autoCorrected,
                rawMorphTargetCount = rawMorphTargetTotal,
                vrmExpressionBindCount = vrmExpressionBindTotal,
            ),
        )
    }

    private fun restArmAngle(
        upperPos: FloatArray?,
        lowerPos: FloatArray?,
        worldRot: FloatArray?,
        fallback: Float,
    ): Float {
        if (upperPos != null && lowerPos != null) {
            armRestAngleFromDirection(upperPos[0], upperPos[1], lowerPos[0], lowerPos[1])
                ?.let { return it }
        }
        // Respaldo para rigs donde el eje +Y local sí sigue al hueso.
        if (worldRot != null) {
            val angle = Math.toDegrees(atan2(worldRot[4].toDouble(), -worldRot[5].toDouble())).toFloat()
            if (angle.isFinite()) return angle
        }
        return fallback
    }

    private fun extractOrthonormalRotation(m: FloatArray): FloatArray {
        val out = FloatArray(16)
        Matrix.setIdentityM(out, 0)
        for (col in 0..2) {
            val base = col * 4
            val x = m[base]
            val y = m[base + 1]
            val z = m[base + 2]
            val len = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-5f)
            out[base] = x / len
            out[base + 1] = y / len
            out[base + 2] = z / len
        }
        return out
    }

    private fun setupStudioLighting() {
        val sh = floatArrayOf(
            0.42f, 0.45f, 0.48f,
            0.06f, 0.08f, 0.09f, -0.04f, -0.04f, -0.03f, 0.05f, 0.04f, 0.03f,
            0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
            0.02f, 0.02f, 0.02f, 0.0f, 0.0f, 0.0f,
        )
        indirectLight = IndirectLight.Builder()
            .intensity(28_000f)
            .irradiance(3, sh)
            .build(engine)
        scene.indirectLight = indirectLight

        keyLightEntity = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.99f, 0.95f, 0.90f)
            .intensity(92_000f)
            .direction(0.38f, -0.48f, -0.78f)
            .castShadows(false)
            .build(engine, keyLightEntity)
        scene.addEntity(keyLightEntity)

        fillLightEntity = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.56f, 0.86f, 0.88f)
            .intensity(36_000f)
            .direction(-0.68f, -0.18f, -0.68f)
            .castShadows(false)
            .build(engine, fillLightEntity)
        scene.addEntity(fillLightEntity)

        rimLightEntity = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.94f, 0.64f, 0.44f)
            .intensity(64_000f)
            .direction(-0.42f, -0.35f, 0.84f)
            .castShadows(false)
            .build(engine, rimLightEntity)
        scene.addEntity(rimLightEntity)
    }

    fun renderFrame(frameTimeNanos: Long) {
        if (isDestroyed) return
        val sc = swapChain ?: return
        if (!uiHelper.isReadyToRender) return

        val snap = snapshot
        val customId = snap.customAvatarId
        val yaw = snap.avatarYawDegrees
        val sameAvatar = if (customId != null) {
            requestedCustomId == customId
        } else {
            requestedPersona == snap.avatar && requestedCustomId == null
        }
        val matchesApplied = sameAvatar && kotlin.math.abs(appliedYawDegrees - yaw) < 0.01f
        if (matchesApplied) {
            requestedSourceYawDegrees = yaw
        }
        val yawChanged = kotlin.math.abs(requestedSourceYawDegrees - yaw) >= 0.01f && !matchesApplied
        if (customId != null) {
            if (requestedCustomId != customId || yawChanged) {
                requestCustomAvatarLoad(customId, yaw, snap.yawLockedByUser)
            }
        } else if (requestedPersona != snap.avatar || requestedCustomId != null || yawChanged) {
            requestAvatarLoad(snap.avatar, yaw, snap.yawLockedByUser)
        }
        commitPendingUploadIfReady(frameTimeNanos)

        val dt = if (lastFrameNanos == 0L) 0.016f
        else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
        lastFrameNanos = frameTimeNanos
        val timeSec = frameTimeNanos / 1_000_000_000.0

        val mouth = if (snap.status == PresenceStatus.SPEAKING) {
            telemetry.sampleMouthFrame()
        } else {
            AvatarLiveTelemetry.MouthFrame()
        }
        val speechTarget = if (snap.status == PresenceStatus.SPEAKING) mouth.amplitude else 0f
        speechBeatEnergy = lerp(speechBeatEnergy, speechTarget, (dt * 7.5f).coerceAtMost(1f))

        val currentAsset = asset
        if (currentAsset != null) {
            val diag = snap.diagnosticSession
            if (diag != null && diag.id != activeDiagnosticId) {
                activeDiagnosticId = diag.id
                diagnosticStartSec = timeSec
                diagnosticReported = false
            } else if (diag == null) {
                activeDiagnosticId = 0L
                diagnosticReported = false
            }

            stepBlink(snap, timeSec, dt)
            touchPhysics.step(snap.touchReaction, dt, timeSec)
            val tm = engine.transformManager
            tm.openLocalTransformTransaction()
            animateBones(snap, mouth, timeSec, frameTimeNanos, dt, tm)
            tm.commitLocalTransformTransaction()
            animateMorphs(snap, mouth, timeSec, dt)
            currentAsset.instance.animator.updateBoneMatrices()

            // Lectura de extremidades bajo demanda (verificación real de pose / avatar_adapt).
            val limbReq = snap.limbSnapshotRequest
            if (limbReq != 0L && limbReq != activeLimbSnapshotId) {
                activeLimbSnapshotId = limbReq
                onLimbSnapshotCompleted(captureLimbPositions())
            }

            if (diag != null && !diagnosticReported && (timeSec - diagnosticStartSec) >= DIAGNOSTIC_DURATION_SEC) {
                diagnosticReported = true
                onDiagnosticCompleted(buildDiagnosticReport(diag))
            }
        }

        updateCamera(snap, timeSec, dt)

        if (currentAsset != null && boneEntities.isNotEmpty()) {
            val orbitX = snap.gazeDragX * 0.14f + sin(timeSec * 0.42).toFloat() * 0.018f
            val orbitY = -snap.gazeDragY * 0.07f + sin(timeSec * 0.68).toFloat() * 0.008f
            latestBodyHitMap = bodyProjection.update(
                eyeX = orbitX,
                eyeY = camEyeY + orbitY,
                eyeZ = camEyeZ,
                targetY = camTargetY,
                fovDeg = camFov,
                aspect = viewportAspect,
                boneEntities = boneEntities,
                headRestInv = worldRestInv["Head"],
                tm = engine.transformManager,
            )
        }

        if (renderer.beginFrame(sc, frameTimeNanos)) {
            renderer.render(view)
            renderer.endFrame()
            if (pendingReadyRevealFrames > 0 && asset != null) {
                pendingReadyRevealFrames--
                if (pendingReadyRevealFrames == 0) {
                    onReadyChanged(true)
                }
            }
        }
    }

    private fun updateCamera(snap: AvatarRenderSnapshot, timeSec: Double, dt: Float) {
        val height = (modelMaxY - modelMinY).coerceAtLeast(1.2f)
        val goal = when (snap.cameraView) {
            CameraView.HEAD -> CameraGoal(
                targetY = headWorldY - 0.02f,
                eyeY = headWorldY + 0.01f,
                z = 0.68f,
                fov = 28f,
            )
            CameraView.UPPER -> CameraGoal(
                targetY = modelMinY + height * 0.78f,
                eyeY = modelMinY + height * 0.81f,
                z = 1.41f,
                fov = 32f,
            )
            CameraView.FULL -> CameraGoal(
                targetY = modelMinY + height * 0.50f,
                eyeY = modelMinY + height * 0.54f,
                z = 3.03f,
                fov = 36f,
            )
        }

        val zoomScale = snap.cameraZoom.coerceIn(0.55f, 1.75f)
        val targetZ = (goal.z / zoomScale).coerceAtLeast(0.35f)
        val rate = (dt * 6.5f).coerceAtMost(1f)
        camTargetY = lerp(camTargetY, goal.targetY, rate)
        camEyeY = lerp(camEyeY, goal.eyeY, rate)
        camEyeZ = lerp(camEyeZ, targetZ, rate)
        camFov = lerp(camFov, goal.fov, rate)

        val orbitX = snap.gazeDragX * 0.14f + sin(timeSec * 0.42).toFloat() * 0.018f
        val orbitY = -snap.gazeDragY * 0.07f + sin(timeSec * 0.68).toFloat() * 0.008f
        updateCameraProjection(force = false)
        camera.lookAt(
            orbitX.toDouble(),
            (camEyeY + orbitY).toDouble(),
            camEyeZ.toDouble(),
            0.0,
            camTargetY.toDouble(),
            0.0,
            0.0,
            1.0,
            0.0,
        )
    }

    private fun updateCameraProjection(force: Boolean) {
        if (!force && abs(camFov - lastProjFov) < 0.01f && abs(viewportAspect - lastProjAspect) < 0.001f) {
            return
        }
        lastProjFov = camFov
        lastProjAspect = viewportAspect
        camera.setProjection(
            camFov.toDouble(),
            viewportAspect.toDouble().coerceIn(0.3, 3.0),
            0.08,
            20.0,
            Camera.Fov.VERTICAL,
        )
    }

    private fun stepBlink(snap: AvatarRenderSnapshot, timeSec: Double, dt: Float) {
        val diag = snap.diagnosticSession
        if (diag != null && diag.focus in setOf("all", "face", "eyes")) {
            val elapsed = (timeSec - diagnosticStartSec).toFloat().coerceAtLeast(0f)
            val blinkPulse = if (elapsed in 0.15f..0.48f) sin(((elapsed - 0.15f) / 0.33f) * Math.PI).toFloat() else 0f
            blinkValue = blinkPulse.coerceIn(0f, 1f)
            latestEffectiveBlink = blinkValue
            return
        }
        if (timeSec >= nextBlinkTimeSec) {
            blinkValue = 1f
            if (!doubleBlinkQueued && (timeSec.toInt() % 5 == 0)) {
                doubleBlinkQueued = true
                nextBlinkTimeSec = timeSec + 0.22
            } else {
                doubleBlinkQueued = false
                nextBlinkTimeSec = timeSec + when (snap.emotion) {
                    Emotion.SLEEP, Emotion.AGOTADA -> 2.1
                    Emotion.ESTRESADA -> 1.8
                    else -> 3.1 + ((timeSec * 1.3) % 1.9)
                }
            }
        } else {
            blinkValue = (blinkValue - dt * 8.5f).coerceAtLeast(0f)
        }
        latestEffectiveBlink = when (snap.emotion) {
            Emotion.SLEEP -> maxOf(blinkValue, 0.85f)
            Emotion.AGOTADA -> maxOf(blinkValue, 0.22f)
            else -> blinkValue
        }
    }

    /**
     * Lee la posición mundial REAL (x, y, z en metros) de las extremidades clave tal y como
     * quedaron tras aplicar la pose del frame actual. Es la "observación" que antes no
     * existía: permite comparar lo que el modelo intentó con lo que el cuerpo hizo de verdad.
     */
    private fun captureLimbPositions(): Map<String, FloatArray> {
        if (boneEntities.isEmpty()) return emptyMap()
        val tm = engine.transformManager
        val result = LinkedHashMap<String, FloatArray>()
        val world = FloatArray(16)
        for (name in LIMB_SNAPSHOT_BONES) {
            val entity = boneEntities[name] ?: continue
            if (!tm.hasComponent(entity)) continue
            val inst = tm.getInstance(entity)
            if (inst <= 0) continue
            tm.getWorldTransform(inst, world)
            result[name] = floatArrayOf(world[12], world[13], world[14])
        }
        return result
    }

    private fun buildDiagnosticReport(diag: AvatarDiagnosticSession): AvatarDiagnosticReport {
        val bones = lastDiscoveredBones.toSet()
        val morphs = morphNameToGlobalIdx.keys
        val hasEyeBones = "LeftEye" in bones || "RightEye" in bones
        val hasEyeLookMorphs = listOf(
            morphEyeLookInLeftIdx, morphEyeLookInRightIdx, morphEyeLookOutLeftIdx,
            morphEyeLookOutRightIdx, morphLookLeftIdx, morphLookRightIdx, morphLookUpIdx, morphLookDownIdx,
        ).any { it >= 0 }
        val eyeChannel = when {
            hasEyeBones && hasEyeLookMorphs -> "Huesos LeftEye/RightEye + morphs eyeLook/look activos"
            hasEyeBones -> "Huesos LeftEye/RightEye activos (${if (lastLookAtType == "bone") "VRM bone" else "rig óseo"})"
            hasEyeLookMorphs -> "Morphs eyeLook/look activos (sin huesos oculares)"
            else -> "Sin huesos oculares ni morphs de mirada en este archivo"
        }

        val hasVisemes = visemeGlobalIdx.isNotEmpty()
        val hasArkitMouth = morphJawOpenIdx >= 0 || morphMouthOpenIdx >= 0 ||
            morphMouthFunnelIdx >= 0 || morphMouthSmileIdx >= 0 || morphMouthSmileLeftIdx >= 0
        val hasJawBone = "Jaw" in bones
        val mouthChannel = buildList {
            if (hasVisemes) add("visemas (${visemeGlobalIdx.size})")
            if (hasArkitMouth) add("morphs boca/mandíbula")
            if (hasJawBone) add("hueso Jaw activo")
        }.joinToString(" + ").ifBlank { "Sin visemas, morphs de boca ni hueso Jaw en este archivo" }

        val hasBlinkMorphs = morphEyeBlinkLeftIdx >= 0 || morphEyeBlinkRightIdx >= 0 || morphEyesClosedIdx >= 0
        val hasEyelidBones = "LeftUpperEyelid" in bones || "RightUpperEyelid" in bones
        val blinkChannel = buildList {
            if (hasBlinkMorphs) add("morphs de parpadeo")
            if (hasEyelidBones) add("huesos de párpado")
        }.joinToString(" + ").ifBlank { "Sin morphs ni huesos de párpado en este archivo" }

        val hasArms = "LeftArm" in bones && "RightArm" in bones
        val hasFingers = bones.any { it.startsWith("LeftHand") && it.endsWith("1") }
        val hasLegs = "LeftUpLeg" in bones && "LeftLeg" in bones
        val bodySummary = buildList {
            add("torso=${if ("Spine" in bones) "ok" else "parcial"}")
            add("brazos=${if (hasArms) "ok" else "no"}")
            add("dedos=${if (hasFingers) "ok" else "sin rig de dedos"}")
            add("piernas=${if (hasLegs) "ok" else "no"}")
        }.joinToString(", ")

        return AvatarDiagnosticReport(
            sessionId = diag.id,
            focus = diag.focus,
            avatarLabel = loadedCustomId ?: loadedPersona?.labelEs ?: "avatar",
            discoveredBones = lastDiscoveredBones,
            missingBones = lastMissingBones,
            rawMorphTargetCount = rawMorphTargetTotal,
            mappedMorphNames = morphs.sorted(),
            vrmExpressionBindCount = vrmExpressionBindTotal,
            eyeChannel = eyeChannel,
            mouthChannel = mouthChannel,
            blinkChannel = blinkChannel,
            bodySummary = bodySummary,
            unmappedMorphSamples = unmappedMorphSamples,
        )
    }

    private fun animateBones(
        snap: AvatarRenderSnapshot,
        mouth: AvatarLiveTelemetry.MouthFrame,
        timeSec: Double,
        frameTimeNanos: Long,
        dt: Float,
        tm: TransformManager,
    ) {
        val energy = snap.moodState.energia.coerceIn(0.2f, 1f)
        val tension = snap.moodState.tension.coerceIn(0f, 1f)

        // Multi-harmonic organic breathing & counter-balanced human weight shift
        val breathPhase = timeSec * (1.42 + tension * 0.52)
        val breath = (sin(breathPhase) * 0.72 + sin(breathPhase * 2.0 + 0.4) * 0.28).toFloat() * (1.8f + energy * 1.1f)
        val shift = HumanKinematics.naturalWeightShift(timeSec, energy)
        val weightShiftYaw = shift.hipsYawDeg / 0.6f
        val weightShiftRoll = shift.hipsRollDeg / 0.7f

        val leanPitch = when {
            snap.activePosture == "inclinada" -> 8.5f
            snap.activePosture.contains("relaj") -> -3.5f
            snap.activePosture == "tensa" -> -2f
            snap.emotion == Emotion.SAD || snap.emotion == Emotion.AGOTADA -> 6.5f
            snap.status == PresenceStatus.LISTENING -> 4.8f
            snap.status == PresenceStatus.SPEAKING -> 2.2f + speechBeatEnergy * 3.2f
            else -> 1.2f
        }

        val poseBones = snap.activePose?.bones.orEmpty()
        fun poseX(name: String, maxDeg: Float = 55f) = ((poseBones[name]?.x ?: 0f) * 57.3f).coerceIn(-maxDeg, maxDeg)
        fun poseY(name: String, maxDeg: Float = 55f) = ((poseBones[name]?.y ?: 0f) * 57.3f).coerceIn(-maxDeg, maxDeg)
        fun poseZ(name: String, maxDeg: Float = 55f) = ((poseBones[name]?.z ?: 0f) * 57.3f).coerceIn(-maxDeg, maxDeg)

        applyAnatomicalOffset(
            "Hips",
            pitchDeg = poseX("Hips", 20f),
            yawDeg = shift.hipsYawDeg + poseY("Hips", 25f) + touchPhysics.hipsYaw.pos,
            rollDeg = shift.hipsRollDeg + poseZ("Hips", 20f) + touchPhysics.hipsRoll.pos,
            speed = 5.5f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "Spine",
            pitchDeg = leanPitch * 0.35f + breath * 0.35f + poseX("Spine", 25f) + touchPhysics.spinePitch.pos * 0.35f,
            yawDeg = shift.spineYawDeg * 0.45f + poseY("Spine", 25f) + touchPhysics.spineYaw.pos * 0.35f,
            rollDeg = shift.spineRollDeg * 0.55f + poseZ("Spine", 20f) + touchPhysics.spineRoll.pos * 0.35f,
            speed = 6.8f,
            dt = dt,
            tm = tm,
        )
        val touchHeadPitch = touchPhysics.headPitch.pos
        val touchHeadYaw = touchPhysics.headYaw.pos
        val touchHeadRoll = touchPhysics.headRoll.pos
        val touchLShRoll = touchPhysics.lShRoll.pos
        val touchRShRoll = touchPhysics.rShRoll.pos

        applyAnatomicalOffset(
            "Spine1",
            pitchDeg = leanPitch * 0.45f + breath * 0.55f + poseX("Spine1", 28f) + touchPhysics.spinePitch.pos * 0.45f,
            yawDeg = weightShiftYaw * 0.42f + poseY("Spine1", 28f) + touchPhysics.spineYaw.pos * 0.45f,
            rollDeg = shift.spineRollDeg * 0.65f + poseZ("Spine1", 22f) + touchPhysics.spineRoll.pos * 0.45f,
            speed = 7.4f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "Spine2",
            pitchDeg = leanPitch * 0.25f - breath * 0.95f + poseX("Spine2", 28f) + touchPhysics.spinePitch.pos * 0.35f,
            yawDeg = weightShiftYaw * 0.35f + speechBeatEnergy * sin(timeSec * 2.1).toFloat() * 3.5f + poseY("Spine2", 28f) + touchPhysics.spineYaw.pos * 0.35f,
            rollDeg = shift.spineRollDeg * 0.5f + poseZ("Spine2", 22f) + touchPhysics.spineRoll.pos * 0.35f,
            speed = 7.8f,
            dt = dt,
            tm = tm,
        )

        // Counter-balance + subtle knee softening + physical touch recoil + AI pose on full lower body
        applyAnatomicalOffset(
            "LeftUpLeg",
            pitchDeg = -weightShiftRoll * 0.6f - shift.kneeLeftDeg * 0.45f + poseX("LeftUpLeg", 35f) + touchPhysics.lLegPitch.pos,
            yawDeg = 2f + poseY("LeftUpLeg", 25f),
            rollDeg = -weightShiftRoll * 0.4f + poseZ("LeftUpLeg", 25f) + touchPhysics.lLegRoll.pos,
            speed = 5.8f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "RightUpLeg",
            pitchDeg = weightShiftRoll * 0.6f - shift.kneeRightDeg * 0.45f + poseX("RightUpLeg", 35f) + touchPhysics.rLegPitch.pos,
            yawDeg = -2f + poseY("RightUpLeg", 25f),
            rollDeg = -weightShiftRoll * 0.4f + poseZ("RightUpLeg", 25f) + touchPhysics.rLegRoll.pos,
            speed = 5.8f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "LeftLeg",
            pitchDeg = shift.kneeLeftDeg + poseX("LeftLeg", 40f),
            yawDeg = poseY("LeftLeg", 15f),
            rollDeg = poseZ("LeftLeg", 15f),
            speed = 5.8f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "RightLeg",
            pitchDeg = shift.kneeRightDeg + poseX("RightLeg", 40f),
            yawDeg = poseY("RightLeg", 15f),
            rollDeg = poseZ("RightLeg", 15f),
            speed = 5.8f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "LeftFoot",
            pitchDeg = poseX("LeftFoot", 25f),
            yawDeg = poseY("LeftFoot", 20f),
            rollDeg = poseZ("LeftFoot", 20f),
            speed = 6.5f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "RightFoot",
            pitchDeg = poseX("RightFoot", 25f),
            yawDeg = poseY("RightFoot", 20f),
            rollDeg = poseZ("RightFoot", 20f),
            speed = 6.5f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "LeftToeBase",
            pitchDeg = poseX("LeftToeBase", 20f),
            yawDeg = 0f,
            rollDeg = 0f,
            speed = 7.0f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "RightToeBase",
            pitchDeg = poseX("RightToeBase", 20f),
            yawDeg = 0f,
            rollDeg = 0f,
            speed = 7.0f,
            dt = dt,
            tm = tm,
        )

        // Natural gaze & saccades so eyes & head stay genuinely attentive
        if (timeSec >= nextSaccadeTimeSec) {
            nextSaccadeTimeSec = timeSec + 1.4 + ((timeSec * 1.7) % 2.1)
            val phase = sin(timeSec * 3.7).toFloat()
            val phase2 = sin(timeSec * 5.3 + 0.8).toFloat()
            val focused = snap.activeGaze == "persona" && snap.status != PresenceStatus.THINKING
            val (sy, sp) = HumanKinematics.boundedSaccade(phase, phase2, focused)
            saccadeTargetYaw = sy
            saccadeTargetPitch = sp
        }

        val gazeYaw = when {
            snap.isBrowsing -> 12f + sin(timeSec * 1.4).toFloat() * 4.5f
            snap.activeGaze == "izquierda" -> -18f
            snap.activeGaze == "derecha" -> 18f
            snap.activeGaze == "lejos" -> sin(timeSec * 0.65).toFloat() * 14f + 10f
            else -> snap.gazeDragX * 16f + when (snap.status) {
                PresenceStatus.THINKING -> 8f + sin(timeSec * 0.9).toFloat() * 4f
                PresenceStatus.SPEAKING -> sin(timeSec * 1.1).toFloat() * 3.2f
                else -> sin(timeSec * 0.55).toFloat() * 3.0f
            }
        }
        val gazePitch = when {
            snap.isBrowsing -> 10.5f + sin(timeSec * 1.8).toFloat() * 2.5f
            snap.activeGaze == "arriba" || snap.activeGaze == "techo" -> -14f
            snap.activeGaze == "abajo" || snap.activeGaze == "piso" -> 14f
            else -> snap.gazeDragY * 10f + when (snap.status) {
                PresenceStatus.THINKING -> -6.5f
                PresenceStatus.LISTENING -> 2.5f
                else -> sin(timeSec * 0.48 + 0.7).toFloat() * 2.0f
            }
        }
        val listenNod = if (snap.status == PresenceStatus.LISTENING) {
            (sin(timeSec * 2.4) * 3.2 + sin(timeSec * 0.9) * 1.5).toFloat()
        } else 0f
        val speakHeadEmphasis = if (snap.status == PresenceStatus.SPEAKING) {
            speechBeatEnergy * 5.5f * sin(timeSec * 4.2).toFloat()
        } else 0f

        val isIdleState = snap.status == PresenceStatus.IDLE && snap.activeGesture == null && snap.activePose == null && !snap.isBrowsing
        val idleT = timeSec + snap.idleCycle * 17.37
        val idleAct = ((idleT / 9.2).toLong() % 5).toInt()
        val idleRawPhase = ((idleT % 9.2) / 9.2).toFloat()
        val idleW = if (isIdleState) (sin((idleRawPhase - 0.5) * Math.PI).toFloat() * 0.5f + 0.5f) else 0f

        val idleHeadPitch = if (isIdleState && idleAct == 1) -3.8f * idleW else if (isIdleState && idleAct == 3) 2.2f * idleW else 0f
        val idleHeadYaw = if (isIdleState && idleAct == 4) 14.5f * idleW else if (isIdleState && idleAct == 1) 5.5f * idleW else 0f
        val idleHeadRoll = if (isIdleState && idleAct == 1) 6.8f * idleW else if (isIdleState && idleAct == 4) 4.2f * idleW else 0f

        val headActionPitch = when (snap.activeHeadAction) {
            "asentir" -> sin(timeSec * 9.5).toFloat() * 10.5f
            "mirar_arriba" -> -13f
            "mirar_abajo" -> 13f
            else -> listenNod + speakHeadEmphasis + idleHeadPitch
        }
        val headActionYaw = when (snap.activeHeadAction) {
            "negar" -> sin(timeSec * 12.5).toFloat() * 14f
            "mirar_lado" -> 16f
            else -> sin(timeSec * 0.63 + 1.2).toFloat() * 2.4f + idleHeadYaw
        }
        val headTiltRoll = when {
            snap.isBrowsing -> 5.0f + sin(timeSec * 0.9).toFloat() * 1.8f
            snap.activeHeadAction == "inclinar" -> 10f
            snap.emotion == Emotion.TIERNA || snap.emotion == Emotion.LOVE -> 6.5f
            snap.status == PresenceStatus.LISTENING -> 4.5f + sin(timeSec * 0.8).toFloat() * 2.2f
            snap.status == PresenceStatus.THINKING -> 7.0f
            snap.status == PresenceStatus.SPEAKING -> sin(timeSec * 1.65).toFloat() * 4.2f
            else -> sin(timeSec * 0.52).toFloat() * 3.2f + idleHeadRoll
        }

        applyAnatomicalOffset(
            "Neck",
            pitchDeg = (gazePitch + headActionPitch) * 0.38f + touchHeadPitch * 0.38f + poseX("Neck", 30f),
            yawDeg = (gazeYaw + headActionYaw) * 0.38f + touchHeadYaw * 0.38f + poseY("Neck", 35f),
            rollDeg = (headTiltRoll + touchHeadRoll) * 0.38f + poseZ("Neck", 25f),
            speed = 7.5f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "Head",
            pitchDeg = (gazePitch + headActionPitch) * 0.62f + touchHeadPitch * 0.62f + poseX("Head", 35f),
            yawDeg = (gazeYaw + headActionYaw) * 0.62f + touchHeadYaw * 0.62f + poseY("Head", 45f),
            rollDeg = (headTiltRoll + touchHeadRoll) * 0.62f + poseZ("Head", 30f),
            speed = 8.5f,
            dt = dt,
            tm = tm,
        )

        val diag = snap.diagnosticSession
        val diagElapsed = if (diag != null) (timeSec - diagnosticStartSec).toFloat().coerceAtLeast(0f) else -1f
        val diagEyeTest = diag != null && diag.focus in setOf("all", "face", "eyes") && diagElapsed in 0.4f..1.4f
        val eyeYawTarget = if (diagEyeTest) {
            sin(((diagElapsed - 0.4f) / 1.0f) * Math.PI * 2.0).toFloat() * 20f
        } else {
            (gazeYaw * 0.72f + saccadeTargetYaw + poseY("LeftEye", 24f)).coerceIn(-24f, 24f)
        }
        val eyePitchTarget = if (diagEyeTest) {
            sin(((diagElapsed - 0.4f) / 1.0f) * Math.PI * 4.0).toFloat() * 12f
        } else {
            (gazePitch * 0.72f + saccadeTargetPitch + poseX("LeftEye", 18f)).coerceIn(-18f, 18f)
        }
        lastEyeYawDeg = eyeYawTarget
        lastEyePitchDeg = eyePitchTarget

        applyAnatomicalOffset(
            "LeftEye",
            pitchDeg = eyePitchTarget,
            yawDeg = eyeYawTarget,
            rollDeg = 0f,
            speed = 22f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "RightEye",
            pitchDeg = if (diagEyeTest) eyePitchTarget else (gazePitch * 0.72f + saccadeTargetPitch + poseX("RightEye", 18f)).coerceIn(-18f, 18f),
            yawDeg = if (diagEyeTest) eyeYawTarget else (gazeYaw * 0.72f + saccadeTargetYaw + poseY("RightEye", 24f)).coerceIn(-24f, 24f),
            rollDeg = 0f,
            speed = 22f,
            dt = dt,
            tm = tm,
        )

        val eyelidBlinkDeg = latestEffectiveBlink * 26f
        applyAnatomicalOffset(
            "LeftUpperEyelid",
            pitchDeg = eyelidBlinkDeg + poseX("LeftUpperEyelid", 30f),
            yawDeg = 0f,
            rollDeg = 0f,
            speed = 26f,
            dt = dt,
            tm = tm,
        )
        applyAnatomicalOffset(
            "RightUpperEyelid",
            pitchDeg = eyelidBlinkDeg + poseX("RightUpperEyelid", 30f),
            yawDeg = 0f,
            rollDeg = 0f,
            speed = 26f,
            dt = dt,
            tm = tm,
        )

        val hasMorphMouth = visemeGlobalIdx.isNotEmpty() || morphJawOpenIdx >= 0 || morphMouthOpenIdx >= 0
        val diagMouthTest = diag != null && diag.focus in setOf("all", "face", "mouth") && diagElapsed in 1.1f..2.2f
        val jawSpeechDeg = if (diagMouthTest) {
            (sin(((diagElapsed - 1.1f) / 1.1f) * Math.PI * 2.0).toFloat() * 0.5f + 0.5f) * 18f
        } else if (snap.status == PresenceStatus.SPEAKING) {
            HumanKinematics.jawBoneSpeechPitchDeg(mouth.primaryViseme, mouth.amplitude, hasMorphMouth)
        } else {
            0f
        }
        applyAnatomicalOffset(
            "Jaw",
            pitchDeg = (jawSpeechDeg + poseX("Jaw", 28f)).coerceIn(-5f, 28f),
            yawDeg = poseY("Jaw", 12f),
            rollDeg = 0f,
            speed = 24f,
            dt = dt,
            tm = tm,
        )

        // Calibrated natural arm relaxation (handles T-pose avaturn.glb & A-pose avaturn2.glb identically!)
        val leftRelaxDrop = 16f - leftArmRestAngleDeg    // ~ -74° on avaturn, ~ -19° on avaturn2
        val rightRelaxDrop = -16f - rightArmRestAngleDeg // ~ +74° on avaturn, ~ +19° on avaturn2

        val idleArmWave = sin(timeSec * 0.85).toFloat()
        val idleArmWave2 = sin(timeSec * 0.58 + 1.4).toFloat()

        // Evolving Idle Choreography Engine: cycles through 5 distinct natural behavioral micro-acts in IDLE,
        // interrupted immediately on interaction/speech and renewed with fresh seed on turn completion!
        val isIdle = snap.status == PresenceStatus.IDLE && snap.activeGesture == null && snap.activePose == null && !snap.isBrowsing
        val idleTime = timeSec + snap.idleCycle * 17.37
        val actDuration = 9.2
        val actIndex = ((idleTime / actDuration).toLong() % 5).toInt()
        val rawPhase = ((idleTime % actDuration) / actDuration).toFloat()
        val actWeight = if (isIdle) (sin((rawPhase - 0.5) * Math.PI).toFloat() * 0.5f + 0.5f) else 0f

        // Default relaxed anatomical posture with visible organic life:
        // Negative pitchDeg swings hanging arms FORWARD (+Z); positive yawDeg rotates LeftArm INWARD / RightArm OUTWARD.
        var lShRoll = breath * 0.75f + touchLShRoll
        var rShRoll = -breath * 0.75f + touchRShRoll
        var lShPitch = -idleArmWave2 * 1.6f
        var rShPitch = idleArmWave2 * 1.6f

        var lArmPitch = -8f + idleArmWave * 3.0f
        var lArmYaw = -6f + idleArmWave2 * 3.5f
        var lArmRoll = leftRelaxDrop - idleArmWave2 * 2.2f
        var lForeFlex = 22f + idleArmWave * 4.0f
        var lHandPitch = 6f + idleArmWave2 * 4f
        var lHandRoll = -8f

        var rArmPitch = -8f - idleArmWave * 3.0f
        var rArmYaw = 6f - idleArmWave2 * 3.5f
        var rArmRoll = rightRelaxDrop + idleArmWave2 * 2.2f
        var rForeFlex = 22f - idleArmWave * 4.0f
        var rHandPitch = 6f - idleArmWave2 * 4f
        var rHandRoll = 8f

        var fingerCurlScale = 1.0f
        var leftIndexStraight = false
        var rightIndexStraight = false
        var thumbOpen = false

        if (isIdle && actWeight > 0.02f) {
            when (actIndex) {
                0 -> {
                    // Act 0: Reposo vivo asimétrico
                    lForeFlex += 12f * actWeight
                    rForeFlex += 4f * actWeight
                }
                1 -> {
                    // Act 1: Postura pensativa suave (mano sube cerca del mentón/clavícula, cabeza ladeada)
                    val useRight = (snap.idleCycle % 2) == 0
                    if (useRight) {
                        rShRoll -= 4f * actWeight
                        rArmPitch -= 32f * actWeight
                        rArmYaw += 18f * actWeight
                        rArmRoll -= 8f * actWeight
                        rForeFlex += 66f * actWeight
                        rHandPitch += 14f * actWeight
                    } else {
                        lShRoll += 4f * actWeight
                        lArmPitch -= 32f * actWeight
                        lArmYaw -= 18f * actWeight
                        lArmRoll += 8f * actWeight
                        lForeFlex += 66f * actWeight
                        lHandPitch += 14f * actWeight
                    }
                }
                2 -> {
                    // Act 2: Acomodo de hombros y descompresión (suspiro suave)
                    lShPitch -= 4f * actWeight
                    rShPitch -= 4f * actWeight
                    lShRoll += 8f * actWeight
                    rShRoll -= 8f * actWeight
                    fingerCurlScale = lerp(1.0f, 0.45f, actWeight)
                }
                3 -> {
                    // Act 3: Atención cercana y cálida (torso y manos hacia adelante)
                    lArmPitch -= 14f * actWeight
                    rArmPitch -= 14f * actWeight
                    lForeFlex += 28f * actWeight
                    rForeFlex += 28f * actWeight
                }
                4 -> {
                    // Act 4: Mirada contemplativa al entorno
                    lForeFlex += 8f * actWeight
                    rForeFlex += 8f * actWeight
                }
            }
        }

        val g = snap.activeGesture
        val gestureWeight = if (g != null) {
            val elapsedSec = ((frameTimeNanos - g.startTimeNanos) / 1_000_000_000.0).toFloat().coerceAtLeast(0f)
            val durationSec = (g.durationMs / 1000f).coerceAtLeast(0.4f)
            HumanKinematics.gestureEnvelope(elapsedSec, durationSec)
        } else 0f

        val hasLeftPose = poseBones.keys.any { it == "LeftArm" || it == "LeftForeArm" || it == "LeftHand" }
        val hasRightPose = poseBones.keys.any { it == "RightArm" || it == "RightForeArm" || it == "RightHand" }
        val leftSway = HumanKinematics.backgroundSwayAttenuation(hasLeftPose, if (g?.side == "left" || g?.side == "both") gestureWeight else 0f)
        val rightSway = HumanKinematics.backgroundSwayAttenuation(hasRightPose, if (g?.side == "right" || g?.side == "both") gestureWeight else 0f)

        // Blend base posture cleanly toward speaking / browsing / thinking / listening
        if (snap.isBrowsing && snap.activePose == null) {
            val typeL = sin(timeSec * 5.8).toFloat()
            val typeR = sin(timeSec * 6.4 + 1.1).toFloat()
            fingerCurlScale = 0.55f
            lShRoll = 2.5f
            rShRoll = -2.5f
            lArmPitch = -30f + typeL * 1.8f
            lArmYaw = -16f
            lArmRoll = leftRelaxDrop + 8f
            lForeFlex = 82f + typeL * 4.5f
            lHandPitch = 14f + typeL * 5f
            lHandRoll = -12f

            rArmPitch = -32f + typeR * 1.8f
            rArmYaw = 16f
            rArmRoll = rightRelaxDrop - 8f
            rForeFlex = 84f + typeR * 4.5f
            rHandPitch = 14f + typeR * 5f
            rHandRoll = 12f
        } else if (snap.status == PresenceStatus.SPEAKING) {
            // Asymmetric conversational hand beats reactive to real voice amplitude!
            val beatA = sin(timeSec * 3.1).toFloat()
            val beatB = sin(timeSec * 2.2 + 1.3).toFloat()
            val lift = 0.35f + speechBeatEnergy * 0.65f
            fingerCurlScale = 0.65f - speechBeatEnergy * 0.2f

            lShRoll = lerp(lShRoll, 3f * lift + beatA * 2.5f, leftSway)
            lArmPitch = lerp(lArmPitch, -18f - 18f * lift + beatA * 7f, leftSway)
            lArmYaw = lerp(lArmYaw, -10f + beatB * 6f, leftSway)
            lArmRoll = lerp(lArmRoll, leftRelaxDrop + 8f * lift + beatB * 4f, leftSway)
            lForeFlex = lerp(lForeFlex, 46f + 26f * lift + beatA * 14f, leftSway)
            lHandPitch = lerp(lHandPitch, -8f + beatB * 10f, leftSway)
            lHandRoll = lerp(lHandRoll, -16f - beatA * 12f, leftSway)

            rShRoll = lerp(rShRoll, -3f * lift - beatA * 2.5f, rightSway)
            rArmPitch = lerp(rArmPitch, -16f - 20f * lift - beatB * 8f, rightSway)
            rArmYaw = lerp(rArmYaw, 10f - beatA * 6f, rightSway)
            rArmRoll = lerp(rArmRoll, rightRelaxDrop - 9f * lift - beatA * 4f, rightSway)
            rForeFlex = lerp(rForeFlex, 48f + 28f * lift - beatB * 14f, rightSway)
            rHandPitch = lerp(rHandPitch, -8f - beatA * 10f, rightSway)
            rHandRoll = lerp(rHandRoll, 16f + beatB * 12f, rightSway)
        } else if (snap.status == PresenceStatus.THINKING) {
            fingerCurlScale = 1.15f
            rArmPitch = lerp(rArmPitch, -28f + idleArmWave * 2f, rightSway)
            rArmYaw = lerp(rArmYaw, 18f, rightSway)
            rArmRoll = lerp(rArmRoll, rightRelaxDrop - 8f, rightSway)
            rForeFlex = lerp(rForeFlex, 78f + idleArmWave2 * 4f, rightSway)
            rHandPitch = lerp(rHandPitch, 10f, rightSway)
        } else if (snap.status == PresenceStatus.LISTENING) {
            fingerCurlScale = 0.85f
            lArmPitch = lerp(lArmPitch, -14f + idleArmWave * 2.5f, leftSway)
            lForeFlex = lerp(lForeFlex, 38f + idleArmWave2 * 3.5f, leftSway)
            rArmPitch = lerp(rArmPitch, -14f - idleArmWave * 2.5f, rightSway)
            rForeFlex = lerp(rForeFlex, 38f - idleArmWave2 * 3.5f, rightSway)
        }

        // Smooth gesture layer blended via attack -> breathing hold -> soft release envelope
        if (g != null && gestureWeight > 0.01f) {
            val side = g.side
            val affectLeft = side == "left" || side == "both"
            val affectRight = side == "right" || side == "both"
            val intensity = g.intensity.coerceIn(0.45f, 1f)
            val w = gestureWeight
            val wave = sin(timeSec * 7.2).toFloat() * 14f * w

            var gLShRoll = lShRoll; var gLArmPitch = lArmPitch; var gLArmYaw = lArmYaw; var gLArmRoll = lArmRoll
            var gLFore = lForeFlex; var gLHandPitch = lHandPitch; var gLHandRoll = lHandRoll
            var gRShRoll = rShRoll; var gRArmPitch = rArmPitch; var gRArmYaw = rArmYaw; var gRArmRoll = rArmRoll
            var gRFore = rForeFlex; var gRHandPitch = rHandPitch; var gRHandRoll = rHandRoll

            when (g.name) {
                "saludar", "handup", "palma_alto" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.22f, w)
                    if (affectLeft) {
                        gLShRoll = 12f * intensity
                        gLArmPitch = -35f * intensity
                        gLArmYaw = -12f
                        gLArmRoll = leftRelaxDrop + 80f * intensity
                        gLFore = 80f * intensity + wave
                        gLHandPitch = -12f
                    }
                    if (affectRight) {
                        gRShRoll = -12f * intensity
                        gRArmPitch = -35f * intensity
                        gRArmYaw = 12f
                        gRArmRoll = rightRelaxDrop - 80f * intensity
                        gRFore = 80f * intensity - wave
                        gRHandPitch = -12f
                    }
                }
                "brazo_perpendicular" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.3f, w)
                    if (affectLeft) {
                        gLShRoll = 6f; gLArmPitch = -6f; gLArmRoll = leftRelaxDrop + 74f * intensity; gLFore = 8f; gLHandPitch = 0f
                    }
                    if (affectRight) {
                        gRShRoll = -6f; gRArmPitch = -6f; gRArmRoll = rightRelaxDrop - 74f * intensity; gRFore = 8f; gRHandPitch = 0f
                    }
                }
                "brazos_abiertos" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.32f, w)
                    gLShRoll = 8f * intensity; gLArmPitch = -38f * intensity; gLArmRoll = leftRelaxDrop + 42f * intensity; gLFore = 26f; gLHandPitch = -8f
                    gRShRoll = -8f * intensity; gRArmPitch = -38f * intensity; gRArmRoll = rightRelaxDrop - 42f * intensity; gRFore = 26f; gRHandPitch = -8f
                }
                "mano_corazon" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.6f, w)
                    if (affectRight && !affectLeft) {
                        gRShRoll = -6f; gRArmPitch = -36f * intensity; gRArmYaw = 28f; gRArmRoll = rightRelaxDrop - 12f
                        gRFore = 104f * intensity; gRHandPitch = 14f
                    } else {
                        gLShRoll = 6f; gLArmPitch = -36f * intensity; gLArmYaw = -28f; gLArmRoll = leftRelaxDrop + 12f
                        gLFore = 104f * intensity; gLHandPitch = 14f
                    }
                }
                "brazos_cruzados" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.85f, w)
                    gLArmPitch = -26f * intensity; gLArmYaw = -34f; gLArmRoll = leftRelaxDrop + 6f; gLFore = 92f * intensity
                    gRArmPitch = -26f * intensity; gRArmYaw = 34f; gRArmRoll = rightRelaxDrop - 6f; gRFore = 92f * intensity
                }
                "pensar" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 1.15f, w)
                    if (affectLeft && !affectRight) {
                        gLShRoll = 6f; gLArmPitch = -48f * intensity; gLArmYaw = -18f; gLArmRoll = leftRelaxDrop + 10f
                        gLFore = 110f * intensity; gLHandPitch = 12f
                    } else {
                        gRShRoll = -6f; gRArmPitch = -48f * intensity; gRArmYaw = 18f; gRArmRoll = rightRelaxDrop - 10f
                        gRFore = 110f * intensity; gRHandPitch = 12f
                    }
                }
                "namaste" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.2f, w)
                    gLArmPitch = -42f * intensity; gLArmYaw = -32f; gLFore = 96f * intensity
                    gRArmPitch = -42f * intensity; gRArmYaw = 32f; gRFore = 96f * intensity
                }
                "shrug", "hombro_al_hombro" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.42f, w)
                    gLShRoll = 16f * intensity; gLArmPitch = -26f * intensity; gLArmRoll = leftRelaxDrop + 22f * intensity; gLFore = 72f; gLHandRoll = -35f
                    gRShRoll = -16f * intensity; gRArmPitch = -26f * intensity; gRArmRoll = rightRelaxDrop - 22f * intensity; gRFore = 72f; gRHandRoll = 35f
                }
                "thumbup" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 2.0f, w); thumbOpen = true
                    if (affectLeft) { gLArmPitch = -44f * intensity; gLArmRoll = leftRelaxDrop + 14f; gLFore = 82f * intensity; gLHandRoll = -22f }
                    if (affectRight) { gRArmPitch = -44f * intensity; gRArmRoll = rightRelaxDrop - 14f; gRFore = 82f * intensity; gRHandRoll = 22f }
                }
                "thumbdown" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 2.0f, w); thumbOpen = true
                    if (affectLeft) { gLArmPitch = -40f * intensity; gLArmRoll = leftRelaxDrop + 14f; gLFore = 74f * intensity; gLHandRoll = 145f }
                    if (affectRight) { gRArmPitch = -40f * intensity; gRArmRoll = rightRelaxDrop - 14f; gRFore = 74f * intensity; gRHandRoll = -145f }
                }
                "empujar", "tocar_pantalla" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.25f, w)
                    if (affectLeft) {
                        gLArmPitch = -68f * intensity; gLArmYaw = -6f; gLArmRoll = leftRelaxDrop + 12f
                        gLFore = 22f; gLHandPitch = -32f
                    }
                    if (affectRight) {
                        gRArmPitch = -68f * intensity; gRArmYaw = 6f; gRArmRoll = rightRelaxDrop - 12f
                        gRFore = 22f; gRHandPitch = -32f
                    }
                }
                "index", "senalar", "contar" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 2.0f, w)
                    if (affectLeft) {
                        leftIndexStraight = true
                        gLArmPitch = -56f * intensity; gLArmYaw = -8f; gLArmRoll = leftRelaxDrop + 18f; gLFore = 56f * intensity
                    }
                    if (affectRight) {
                        rightIndexStraight = true
                        gRArmPitch = -56f * intensity; gRArmYaw = 8f; gRArmRoll = rightRelaxDrop - 18f; gRFore = 56f * intensity
                    }
                }
                "dedo_corazon" -> {
                    // Heart-finger gesture near chest/cheek (friendly affectionate pose)
                    fingerCurlScale = lerp(fingerCurlScale, 0.9f, w)
                    if (affectLeft) {
                        gLArmPitch = -46f * intensity; gLArmYaw = -16f; gLArmRoll = leftRelaxDrop + 16f; gLFore = 88f * intensity; gLHandPitch = 10f
                    }
                    if (affectRight) {
                        gRArmPitch = -46f * intensity; gRArmYaw = 16f; gRArmRoll = rightRelaxDrop - 16f; gRFore = 88f * intensity; gRHandPitch = 10f
                    }
                }
                "palma_arriba", "ok", "side" -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.42f, w)
                    if (affectLeft) {
                        gLShRoll = 4f; gLArmPitch = -34f * intensity; gLArmYaw = -10f; gLArmRoll = leftRelaxDrop + 18f
                        gLFore = 74f * intensity; gLHandRoll = -38f
                    }
                    if (affectRight) {
                        gRShRoll = -4f; gRArmPitch = -34f * intensity; gRArmYaw = 10f; gRArmRoll = rightRelaxDrop - 18f
                        gRFore = 74f * intensity; gRHandRoll = 38f
                    }
                }
                "mirar_abajo", "mirar_arriba", "mirar_lado" -> {
                    // Head-led cues keep arms softly relaxed
                }
                else -> {
                    fingerCurlScale = lerp(fingerCurlScale, 0.52f, w)
                    if (affectLeft) {
                        gLArmPitch = -32f * intensity; gLArmYaw = -12f; gLArmRoll = leftRelaxDrop + 14f; gLFore = 62f * intensity
                    }
                    if (affectRight) {
                        gRArmPitch = -32f * intensity; gRArmYaw = 12f; gRArmRoll = rightRelaxDrop - 14f; gRFore = 62f * intensity
                    }
                }
            }

            lShRoll = lerp(lShRoll, gLShRoll, w)
            lArmPitch = lerp(lArmPitch, gLArmPitch, w)
            lArmYaw = lerp(lArmYaw, gLArmYaw, w)
            lArmRoll = lerp(lArmRoll, gLArmRoll, w)
            lForeFlex = lerp(lForeFlex, gLFore, w)
            lHandPitch = lerp(lHandPitch, gLHandPitch, w)
            lHandRoll = lerp(lHandRoll, gLHandRoll, w)

            rShRoll = lerp(rShRoll, gRShRoll, w)
            rArmPitch = lerp(rArmPitch, gRArmPitch, w)
            rArmYaw = lerp(rArmYaw, gRArmYaw, w)
            rArmRoll = lerp(rArmRoll, gRArmRoll, w)
            rForeFlex = lerp(rForeFlex, gRFore, w)
            rHandPitch = lerp(rHandPitch, gRHandPitch, w)
            rHandRoll = lerp(rHandRoll, gRHandRoll, w)
        }

        // Apply AI-directed pose offsets cleanly in true anatomical world coordinates
        lArmPitch += poseX("LeftArm", 85f) + touchPhysics.lArmPitch.pos
        lArmYaw += poseY("LeftArm", 75f) + touchPhysics.lArmYaw.pos
        lArmRoll += poseZ("LeftArm", 95f) + touchPhysics.lArmRoll.pos
        rArmPitch += poseX("RightArm", 85f) + touchPhysics.rArmPitch.pos
        rArmYaw += poseY("RightArm", 75f) + touchPhysics.rArmYaw.pos
        rArmRoll += poseZ("RightArm", 95f) + touchPhysics.rArmRoll.pos

        // Elbows bend on anatomical Y (yawDeg = -lForeFlex / +rForeFlex); deduplicate if LLM passes both X and Y
        val lForeFlexPose = HumanKinematics.resolveElbowFlexionDeg(poseX("LeftForeArm", 95f), poseY("LeftForeArm", 95f))
        val rForeFlexPose = HumanKinematics.resolveElbowFlexionDeg(poseX("RightForeArm", 95f), poseY("RightForeArm", 95f))
        lForeFlex = (lForeFlex + lForeFlexPose + touchPhysics.lForeFlex.pos).coerceIn(-5f, 130f)
        rForeFlex = (rForeFlex + rForeFlexPose + touchPhysics.rForeFlex.pos).coerceIn(-5f, 130f)

        lShPitch += poseX("LeftShoulder", 20f)
        rShPitch += poseX("RightShoulder", 20f)
        val lShYaw = poseY("LeftShoulder", 20f)
        val rShYaw = poseY("RightShoulder", 20f)
        lShRoll += poseZ("LeftShoulder", 25f)
        rShRoll += poseZ("RightShoulder", 25f)
        lHandPitch += poseX("LeftHand", 45f)
        lHandRoll += poseZ("LeftHand", 45f)
        rHandPitch += poseX("RightHand", 45f)
        rHandRoll += poseZ("RightHand", 45f)

        if (diag != null && diag.focus in setOf("all", "arms", "hands", "legs")) {
            val w = sin((diagElapsed / DIAGNOSTIC_DURATION_SEC).coerceIn(0f, 1f) * Math.PI).toFloat()
            if (diag.focus in setOf("all", "arms")) {
                lArmPitch -= 28f * w
                lArmRoll += 44f * w
                lForeFlex = maxOf(lForeFlex, 72f * w)
                rArmPitch -= 28f * w
                rArmRoll -= 44f * w
                rForeFlex = maxOf(rForeFlex, 72f * w)
            }
            if (diag.focus in setOf("all", "hands")) {
                fingerCurlScale = lerp(0.15f, 1.35f, (sin(diagElapsed * 5.0).toFloat() * 0.5f + 0.5f))
                lHandPitch += sin(diagElapsed * 4.0).toFloat() * 22f * w
                rHandPitch += sin(diagElapsed * 4.0).toFloat() * 22f * w
            }
            if (diag.focus in setOf("all", "legs")) {
                val kneePulse = (sin(diagElapsed * 3.5).toFloat() * 0.5f + 0.5f) * 18f * w
                applyAnatomicalOffset("LeftUpLeg", pitchDeg = -kneePulse * 0.65f, yawDeg = 2f, rollDeg = 0f, speed = 8f, dt = dt, tm = tm)
                applyAnatomicalOffset("LeftLeg", pitchDeg = kneePulse, yawDeg = 0f, rollDeg = 0f, speed = 8f, dt = dt, tm = tm)
                applyAnatomicalOffset("RightUpLeg", pitchDeg = -kneePulse * 0.45f, yawDeg = -2f, rollDeg = 0f, speed = 8f, dt = dt, tm = tm)
                applyAnatomicalOffset("RightLeg", pitchDeg = kneePulse * 0.7f, yawDeg = 0f, rollDeg = 0f, speed = 8f, dt = dt, tm = tm)
            }
        }

        // Hierarchical lead/follow frequencies: shoulders lead -> upper arms -> elbows -> wrists
        applyAnatomicalOffset("LeftShoulder", pitchDeg = lShPitch, yawDeg = lShYaw, rollDeg = lShRoll, speed = 10.5f, dt = dt, tm = tm)
        applyAnatomicalOffset("RightShoulder", pitchDeg = rShPitch, yawDeg = rShYaw, rollDeg = rShRoll, speed = 10.5f, dt = dt, tm = tm)

        applyAnatomicalOffset("LeftArm", pitchDeg = lArmPitch, yawDeg = lArmYaw, rollDeg = lArmRoll, speed = 9.5f, dt = dt, tm = tm)
        applyAnatomicalOffset("LeftForeArm", pitchDeg = 0f, yawDeg = -lForeFlex, rollDeg = poseZ("LeftForeArm", 60f), speed = 11.2f, dt = dt, tm = tm)
        applyAnatomicalOffset("LeftHand", pitchDeg = lHandPitch, yawDeg = poseY("LeftHand", 40f), rollDeg = lHandRoll, speed = 9.0f, dt = dt, tm = tm)

        applyAnatomicalOffset("RightArm", pitchDeg = rArmPitch, yawDeg = rArmYaw, rollDeg = rArmRoll, speed = 9.5f, dt = dt, tm = tm)
        applyAnatomicalOffset("RightForeArm", pitchDeg = 0f, yawDeg = rForeFlex, rollDeg = poseZ("RightForeArm", 60f), speed = 11.2f, dt = dt, tm = tm)
        applyAnatomicalOffset("RightHand", pitchDeg = rHandPitch, yawDeg = poseY("RightHand", 40f), rollDeg = rHandRoll, speed = 9.0f, dt = dt, tm = tm)

        animateHandsAndFingers(
            curlScale = fingerCurlScale,
            leftIndexStraight = leftIndexStraight,
            rightIndexStraight = rightIndexStraight,
            thumbOpen = thumbOpen,
            poseBones = poseBones,
            timeSec = timeSec,
            dt = dt,
            tm = tm,
        )
    }

    private fun animateHandsAndFingers(
        curlScale: Float,
        leftIndexStraight: Boolean,
        rightIndexStraight: Boolean,
        thumbOpen: Boolean,
        poseBones: Map<String, com.example.domain.BoneRotation>,
        timeSec: Double,
        dt: Float,
        tm: TransformManager,
    ) {
        val microFidget = sin(timeSec * 1.4).toFloat() * 3.5f
        for (side in arrayOf("LeftHand", "RightHand")) {
            val isLeft = side == "LeftHand"
            val indexStraight = if (isLeft) leftIndexStraight else rightIndexStraight
            val thumbCurl = if (thumbOpen) -10f else 18f * curlScale

            val thumb1 = poseBones["${side}Thumb1"]
            val thumb2 = poseBones["${side}Thumb2"]
            val thumb3 = poseBones["${side}Thumb3"]
            applyLocalFingerOffset(
                "${side}Thumb1",
                pitchDeg = if (thumb1 != null) (thumb1.x * 57.3f).coerceIn(-35f, 75f) else thumbCurl * 0.5f,
                yawDeg = if (thumb1 != null) (thumb1.y * 57.3f).coerceIn(-35f, 35f) else 0f,
                rollDeg = if (thumb1 != null) (thumb1.z * 57.3f).coerceIn(-35f, 35f) else if (isLeft) 16f else -16f,
                speed = 9f, dt = dt, tm = tm,
            )
            applyLocalFingerOffset(
                "${side}Thumb2",
                pitchDeg = if (thumb2 != null) (thumb2.x * 57.3f).coerceIn(-35f, 80f) else thumbCurl * 0.9f,
                yawDeg = if (thumb2 != null) (thumb2.y * 57.3f).coerceIn(-30f, 30f) else 0f,
                rollDeg = if (thumb2 != null) (thumb2.z * 57.3f).coerceIn(-30f, 30f) else 0f,
                speed = 9f, dt = dt, tm = tm,
            )
            if (thumb3 != null) {
                applyLocalFingerOffset(
                    "${side}Thumb3",
                    pitchDeg = (thumb3.x * 57.3f).coerceIn(-35f, 80f),
                    yawDeg = (thumb3.y * 57.3f).coerceIn(-30f, 30f),
                    rollDeg = (thumb3.z * 57.3f).coerceIn(-30f, 30f),
                    speed = 9f, dt = dt, tm = tm,
                )
            }

            val baseCurls = floatArrayOf(15f, 22f, 29f, 36f)
            val fingerNames = arrayOf("Index", "Middle", "Ring", "Pinky")
            val segFactors = floatArrayOf(0.72f, 0.95f, 0.55f)
            for (fIdx in fingerNames.indices) {
                val fName = fingerNames[fIdx]
                val curl = if (fName == "Index" && indexStraight) {
                    2f
                } else {
                    (baseCurls[fIdx] * curlScale + microFidget * (fIdx * 0.35f + 0.4f)).coerceIn(2f, 72f)
                }
                for (seg in 1..3) {
                    val pose = poseBones["$side${fName}$seg"]
                    applyLocalFingerOffset(
                        "$side${fName}$seg",
                        pitchDeg = if (pose != null) (pose.x * 57.3f).coerceIn(-25f, 85f) else curl * segFactors[seg - 1],
                        yawDeg = if (pose != null) (pose.y * 57.3f).coerceIn(-25f, 25f) else 0f,
                        rollDeg = if (pose != null) (pose.z * 57.3f).coerceIn(-25f, 25f) else 0f,
                        speed = 10f, dt = dt, tm = tm,
                    )
                }
            }
        }
    }

    /**
     * Aplica rotaciones en coordenadas anatómicas del cuerpo (+X pitch adelante, +Y yaw izq, +Z roll lateral)
     * transformándolas automáticamente al espacio local de cualquier hueso del GLB mediante W^-1 * R_world * W.
     */
    private fun applyAnatomicalOffset(
        name: String,
        pitchDeg: Float,
        yawDeg: Float,
        rollDeg: Float,
        speed: Float,
        dt: Float,
        tm: TransformManager,
    ) {
        val entity = boneEntities[name] ?: return
        val rest = restLocalMatrices[name] ?: return
        val wRot = worldRestRot[name] ?: return
        val wInv = worldRestInv[name] ?: return
        val inst = tm.getInstance(entity)
        if (inst == 0) return

        val st = boneStates[name] ?: BoneAnimState().also { boneStates[name] = it }
        val dampingRatio = when (name) {
            "LeftEye", "RightEye" -> 1.0f
            "LeftHand", "RightHand" -> 0.80f
            "LeftForeArm", "RightForeArm", "Head" -> 0.84f
            "LeftArm", "RightArm", "LeftShoulder", "RightShoulder", "Neck" -> 0.88f
            else -> 0.94f
        }
        val (np, nvp) = HumanKinematics.stepSpring(st.pitch, st.vPitch, pitchDeg, speed, dampingRatio, dt)
        val (ny, nvy) = HumanKinematics.stepSpring(st.yaw, st.vYaw, yawDeg, speed, dampingRatio, dt)
        val (nr, nvr) = HumanKinematics.stepSpring(st.roll, st.vRoll, rollDeg, speed, dampingRatio, dt)
        st.pitch = np; st.vPitch = nvp
        st.yaw = ny; st.vYaw = nvy
        st.roll = nr; st.vRoll = nvr

        Matrix.setIdentityM(tmpWorld, 0)
        if (st.pitch != 0f) Matrix.rotateM(tmpWorld, 0, st.pitch, 1f, 0f, 0f)
        if (st.yaw != 0f) Matrix.rotateM(tmpWorld, 0, st.yaw, 0f, 1f, 0f)
        if (st.roll != 0f) Matrix.rotateM(tmpWorld, 0, st.roll, 0f, 0f, 1f)

        Matrix.multiplyMM(tmpMid, 0, wInv, 0, tmpWorld, 0)
        Matrix.multiplyMM(tmpLocalDelta, 0, tmpMid, 0, wRot, 0)
        Matrix.multiplyMM(tmpOut, 0, rest, 0, tmpLocalDelta, 0)
        tm.setTransform(inst, tmpOut)
    }

    private fun applyLocalFingerOffset(
        name: String,
        pitchDeg: Float,
        yawDeg: Float,
        rollDeg: Float,
        speed: Float,
        dt: Float,
        tm: TransformManager,
    ) {
        val entity = boneEntities[name] ?: return
        val rest = restLocalMatrices[name] ?: return
        val inst = tm.getInstance(entity)
        if (inst == 0) return

        val st = boneStates[name] ?: BoneAnimState().also { boneStates[name] = it }
        val alpha = (dt * speed).coerceIn(0.05f, 1f)
        st.pitch = lerp(st.pitch, pitchDeg, alpha)
        st.yaw = lerp(st.yaw, yawDeg, alpha)
        st.roll = lerp(st.roll, rollDeg, alpha)

        Matrix.setIdentityM(tmpWorld, 0)
        if (st.roll != 0f) Matrix.rotateM(tmpWorld, 0, st.roll, 0f, 0f, 1f)
        if (st.yaw != 0f) Matrix.rotateM(tmpWorld, 0, st.yaw, 0f, 1f, 0f)
        if (st.pitch != 0f) Matrix.rotateM(tmpWorld, 0, st.pitch, 1f, 0f, 0f)
        Matrix.multiplyMM(tmpOut, 0, rest, 0, tmpWorld, 0)
        tm.setTransform(inst, tmpOut)
    }

    private fun setGoal(index: Int, value: Float) {
        if (index >= 0 && index < morphGoals.size) {
            morphGoals[index] = value.coerceIn(0f, 1f)
        }
    }

    private fun addGoal(index: Int, delta: Float) {
        if (index >= 0 && index < morphGoals.size) {
            morphGoals[index] = (morphGoals[index] + delta).coerceIn(0f, 1f)
        }
    }

    private fun animateMorphs(
        snap: AvatarRenderSnapshot,
        mouth: AvatarLiveTelemetry.MouthFrame,
        timeSec: Double,
        dt: Float,
    ) {
        val total = morphGoals.size
        if (total == 0 || morphRenderables.isEmpty()) return

        val effectiveBlink = latestEffectiveBlink

        morphGoals.fill(0f)
        setGoal(morphEyeBlinkLeftIdx, effectiveBlink)
        setGoal(morphEyeBlinkRightIdx, effectiveBlink)
        if (morphEyeBlinkLeftIdx < 0 || morphEyeBlinkRightIdx < 0) {
            setGoal(morphEyesClosedIdx, effectiveBlink)
        }

        // Mirada ocular en morphs (ARKit eyeLook* y VRM look*)
        val lookWeights = HumanKinematics.eyeLookMorphWeights(lastEyeYawDeg, lastEyePitchDeg)
        setGoal(morphEyeLookOutLeftIdx, lookWeights.lookLeft)
        setGoal(morphEyeLookInRightIdx, lookWeights.lookLeft)
        setGoal(morphEyeLookInLeftIdx, lookWeights.lookRight)
        setGoal(morphEyeLookOutRightIdx, lookWeights.lookRight)
        setGoal(morphEyeLookUpLeftIdx, lookWeights.lookUp)
        setGoal(morphEyeLookUpRightIdx, lookWeights.lookUp)
        setGoal(morphEyeLookDownLeftIdx, lookWeights.lookDown)
        setGoal(morphEyeLookDownRightIdx, lookWeights.lookDown)
        setGoal(morphLookLeftIdx, lookWeights.lookLeft)
        setGoal(morphLookRightIdx, lookWeights.lookRight)
        setGoal(morphLookUpIdx, lookWeights.lookUp)
        setGoal(morphLookDownIdx, lookWeights.lookDown)

        // Subtle living brow & smile breathing so the face never looks plastic
        val browMicro = ((sin(timeSec * 0.9) * 0.5 + 0.5) * 0.08).toFloat() +
            (if (snap.status == PresenceStatus.SPEAKING) speechBeatEnergy * 0.14f else 0f)

        when (snap.emotion) {
            Emotion.HAPPY -> {
                setGoal(morphMouthSmileIdx, 0.55f)
                setGoal(morphMouthSmileLeftIdx, 0.35f)
                setGoal(morphMouthSmileRightIdx, 0.35f)
                setGoal(morphCheekSquintLeftIdx, 0.38f)
                setGoal(morphCheekSquintRightIdx, 0.38f)
                setGoal(morphBrowOuterUpLeftIdx, 0.20f + browMicro)
                setGoal(morphBrowOuterUpRightIdx, 0.20f + browMicro)
            }
            Emotion.LOVE, Emotion.TIERNA -> {
                setGoal(morphMouthSmileIdx, 0.38f)
                setGoal(morphBrowInnerUpIdx, 0.24f + browMicro)
                setGoal(morphCheekSquintLeftIdx, 0.26f)
                setGoal(morphCheekSquintRightIdx, 0.26f)
            }
            Emotion.SAD, Emotion.AGOTADA -> {
                setGoal(morphMouthFrownLeftIdx, 0.44f)
                setGoal(morphMouthFrownRightIdx, 0.44f)
                setGoal(morphBrowInnerUpIdx, 0.48f)
                setGoal(morphBrowDownLeftIdx, 0.20f)
                setGoal(morphBrowDownRightIdx, 0.20f)
            }
            Emotion.ANGRY, Emotion.ESTRESADA -> {
                setGoal(morphBrowDownLeftIdx, 0.68f)
                setGoal(morphBrowDownRightIdx, 0.68f)
                setGoal(morphMouthFrownLeftIdx, 0.32f)
                setGoal(morphMouthFrownRightIdx, 0.32f)
                setGoal(morphEyeSquintLeftIdx, 0.30f)
                setGoal(morphEyeSquintRightIdx, 0.30f)
            }
            Emotion.SLEEP -> {
                setGoal(morphEyesClosedIdx, 0.82f)
            }
            Emotion.NEUTRAL -> {
                val isIdleM = snap.status == PresenceStatus.IDLE && snap.activeGesture == null && snap.activePose == null
                val idleTM = timeSec + snap.idleCycle * 17.37
                val idleActM = ((idleTM / 9.2).toLong() % 5).toInt()
                val idleRawM = ((idleTM % 9.2) / 9.2).toFloat()
                val idleWM = if (isIdleM) (sin((idleRawM - 0.5) * Math.PI).toFloat() * 0.5f + 0.5f) else 0f
                val extraSmile = if (idleActM == 0 || idleActM == 3) 0.14f * idleWM else 0f
                val extraBrow = if (idleActM == 1) 0.22f * idleWM else 0f

                setGoal(morphMouthSmileIdx, 0.14f + extraSmile)
                setGoal(morphBrowInnerUpIdx, browMicro + extraBrow)
                if (extraSmile > 0.02f) {
                    setGoal(morphCheekSquintLeftIdx, extraSmile * 0.8f)
                    setGoal(morphCheekSquintRightIdx, extraSmile * 0.8f)
                }
            }
        }

        // Natural gaze-brow coupling layered gently over any emotion: looking up lifts brows slightly
        val headPitchCur = boneStates["Head"]?.pitch ?: 0f
        val (gazeBrowUp, gazeBrowDown) = HumanKinematics.gazeBrowCoupling(headPitchCur)
        if (gazeBrowUp > 0.01f) {
            addGoal(morphBrowInnerUpIdx, gazeBrowUp * 0.65f)
            addGoal(morphBrowOuterUpLeftIdx, gazeBrowUp * 0.55f)
            addGoal(morphBrowOuterUpRightIdx, gazeBrowUp * 0.55f)
        }
        if (gazeBrowDown > 0.01f) {
            addGoal(morphBrowDownLeftIdx, gazeBrowDown * 0.6f)
            addGoal(morphBrowDownRightIdx, gazeBrowDown * 0.6f)
        }

        // Acoustic + co-articulated phonemic lipsync (Oculus visemes + ARKit-52 speech shape fallback)
        if (snap.status == PresenceStatus.SPEAKING && (mouth.primaryWeight > 0.01f || mouth.amplitude > 0.01f)) {
            // Attenuate broad smile slightly while mouth forms rounded/open vowels so shapes remain clean
            val attenuation = (1f - mouth.amplitude * 0.45f).coerceIn(0.45f, 1f)
            if (morphMouthSmileIdx >= 0) morphGoals[morphMouthSmileIdx] *= attenuation
            if (morphMouthSmileLeftIdx >= 0) morphGoals[morphMouthSmileLeftIdx] *= attenuation
            if (morphMouthSmileRightIdx >= 0) morphGoals[morphMouthSmileRightIdx] *= attenuation

            if (visemeGlobalIdx.isNotEmpty()) {
                visemeGlobalIdx[mouth.primaryViseme]?.let { addGoal(it, mouth.primaryWeight) }
                if (mouth.secondaryWeight > 0.02f) {
                    visemeGlobalIdx[mouth.secondaryViseme]?.let { addGoal(it, mouth.secondaryWeight) }
                }
                if (mouth.jawSupplement > 0.005f) {
                    addGoal(morphJawOpenIdx, mouth.jawSupplement)
                    addGoal(morphMouthOpenIdx, mouth.jawSupplement * 0.45f)
                }
                if (mouth.lipFunnel > 0.005f) addGoal(morphMouthFunnelIdx, mouth.lipFunnel)
                if (mouth.lipSpread > 0.005f) {
                    addGoal(morphMouthStretchLeftIdx, mouth.lipSpread)
                    addGoal(morphMouthStretchRightIdx, mouth.lipSpread)
                }
            } else {
                val arkit = HumanKinematics.arkitMouthWeights(mouth.primaryViseme, mouth.amplitude)
                addGoal(morphJawOpenIdx, arkit.jawOpen)
                addGoal(morphMouthOpenIdx, arkit.mouthOpen)
                addGoal(morphMouthFunnelIdx, arkit.mouthFunnel)
                addGoal(morphMouthPuckerIdx, arkit.mouthPucker)
                addGoal(morphMouthStretchLeftIdx, arkit.mouthStretch)
                addGoal(morphMouthStretchRightIdx, arkit.mouthStretch)
                addGoal(morphMouthSmileIdx, arkit.mouthSmile)
                addGoal(morphMouthSmileLeftIdx, arkit.mouthSmile * 0.7f)
                addGoal(morphMouthSmileRightIdx, arkit.mouthSmile * 0.7f)
                addGoal(morphMouthCloseIdx, arkit.mouthClose)
            }
        }

        // Ejercicio en vivo cuando MUR ejecuta avatar_diagnose en rostro/boca
        val diag = snap.diagnosticSession
        if (diag != null && diag.focus in setOf("all", "face", "mouth")) {
            val diagElapsed = (timeSec - diagnosticStartSec).toFloat().coerceAtLeast(0f)
            if (diagElapsed in 1.1f..2.2f) {
                val cycle = (diagElapsed - 1.1f) / 1.1f
                val vowelIdx = if (cycle < 0.35f) "aa" else if (cycle < 0.7f) "O" else "E"
                val pulse = sin((cycle * 3f % 1f) * Math.PI).toFloat().coerceIn(0f, 1f)
                if (visemeGlobalIdx.isNotEmpty()) {
                    visemeGlobalIdx[vowelIdx]?.let { setGoal(it, pulse * 0.85f) }
                    setGoal(morphJawOpenIdx, pulse * 0.45f)
                } else {
                    val arkit = HumanKinematics.arkitMouthWeights(vowelIdx, pulse * 0.9f)
                    setGoal(morphJawOpenIdx, arkit.jawOpen)
                    setGoal(morphMouthOpenIdx, arkit.mouthOpen)
                    setGoal(morphMouthFunnelIdx, arkit.mouthFunnel)
                    setGoal(morphMouthStretchLeftIdx, arkit.mouthStretch)
                    setGoal(morphMouthStretchRightIdx, arkit.mouthStretch)
                }
            } else if (diagElapsed in 2.2f..2.95f) {
                val smilePulse = sin(((diagElapsed - 2.2f) / 0.75f) * Math.PI).toFloat().coerceIn(0f, 1f)
                setGoal(morphMouthSmileIdx, smilePulse * 0.7f)
                setGoal(morphMouthSmileLeftIdx, smilePulse * 0.65f)
                setGoal(morphMouthSmileRightIdx, smilePulse * 0.65f)
                setGoal(morphBrowOuterUpLeftIdx, smilePulse * 0.55f)
                setGoal(morphBrowOuterUpRightIdx, smilePulse * 0.55f)
                setGoal(morphBrowInnerUpIdx, smilePulse * 0.45f)
            }
        }

        snap.activePose?.morphs?.forEach { (rawKey, v) ->
            val key = AvatarMorphAliases.resolve(rawKey)
            val idx = morphNameToGlobalIdx[key]
            if (idx != null) {
                setGoal(idx, v)
            } else if (key == "mouthSmile") {
                setGoal(morphMouthSmileLeftIdx, v)
                setGoal(morphMouthSmileRightIdx, v)
            } else if (key == "eyeBlink") {
                setGoal(morphEyeBlinkLeftIdx, v)
                setGoal(morphEyeBlinkRightIdx, v)
            }
        }

        val tr = snap.touchReaction
        if (tr != null && tr.active && tr.onBody && tr.intensity > 0.01f) {
            val tInt = tr.intensity.coerceIn(0f, 1f)
            if (tr.type == TouchType.TICKLE) {
                // Eyes squeeze shut with playful giggles, smile opens wide into laughter
                addGoal(morphEyeSquintLeftIdx, 0.75f * tInt)
                addGoal(morphEyeSquintRightIdx, 0.75f * tInt)
                addGoal(morphMouthSmileIdx, 0.85f * tInt)
                addGoal(morphMouthSmileLeftIdx, 0.55f * tInt)
                addGoal(morphMouthSmileRightIdx, 0.55f * tInt)
                addGoal(morphCheekSquintLeftIdx, 0.70f * tInt)
                addGoal(morphCheekSquintRightIdx, 0.70f * tInt)
                addGoal(morphJawOpenIdx, 0.35f * tInt)
                addGoal(morphMouthOpenIdx, 0.22f * tInt)
                addGoal(morphBrowOuterUpLeftIdx, 0.40f * tInt)
                addGoal(morphBrowOuterUpRightIdx, 0.40f * tInt)
            } else if (tr.type == TouchType.SWIPE) {
                // Fast swipe/push: surprised playful brow raise + reactive smile
                addGoal(morphBrowOuterUpLeftIdx, 0.52f * tInt)
                addGoal(morphBrowOuterUpRightIdx, 0.52f * tInt)
                addGoal(morphBrowInnerUpIdx, 0.38f * tInt)
                addGoal(morphMouthSmileIdx, 0.42f * tInt)
                addGoal(morphJawOpenIdx, 0.14f * tInt)
            } else {
                // Caress or gentle touch: dreamy, tender squint and affectionate smile
                addGoal(morphEyeSquintLeftIdx, 0.38f * tInt)
                addGoal(morphEyeSquintRightIdx, 0.38f * tInt)
                addGoal(morphMouthSmileIdx, 0.48f * tInt)
                addGoal(morphCheekSquintLeftIdx, 0.35f * tInt)
                addGoal(morphCheekSquintRightIdx, 0.35f * tInt)
                addGoal(morphBrowInnerUpIdx, 0.32f * tInt)

                if (tr.zone == TouchZone.CHEEK_LEFT) {
                    addGoal(morphMouthSmileLeftIdx, 0.45f * tInt)
                } else if (tr.zone == TouchZone.CHEEK_RIGHT) {
                    addGoal(morphMouthSmileRightIdx, 0.45f * tInt)
                }
            }
        }

        // Asymmetric snappier morph interpolation: crisp closure on pauses, smooth syllabic flow
        val openRate = (dt * 24f).coerceAtMost(1f)
        val closeRate = (dt * 28f).coerceAtMost(1f)
        for (i in 0 until total) {
            val prev = morphCurrent[i]
            val target = morphGoals[i]
            val rate = if (target < prev) closeRate else openRate
            val next = lerp(prev, target, rate)
            morphCurrent[i] = if (next < 0.002f && target == 0f) 0f else next
        }

        val rm = engine.renderableManager
        for (mIdx in 0 until morphRenderables.size) {
            val item = morphRenderables[mIdx]
            val inst = rm.getInstance(item.entity)
            if (inst == 0) continue

            val map = item.localToGlobalIdx
            val weights = item.weights
            val scratch = item.scratchWeights
            scratch.fill(0f)
            for (localIdx in 0 until scratch.size) {
                val gIdx = map[localIdx]
                if (gIdx >= 0) scratch[localIdx] = morphCurrent[gIdx]
            }
            for (bIdx in 0 until item.vrmBinds.size) {
                val bind = item.vrmBinds[bIdx]
                if (map[bind.localIdx] != bind.globalIdx) {
                    val vrmW = morphCurrent[bind.globalIdx] * bind.weightScale
                    scratch[bind.localIdx] = (scratch[bind.localIdx] + vrmW).coerceIn(0f, 1f)
                }
            }
            var dirty = item.forceUpload
            for (localIdx in 0 until weights.size) {
                val nextW = scratch[localIdx]
                if (abs(nextW - weights[localIdx]) > 0.0008f) {
                    weights[localIdx] = nextW
                    dirty = true
                }
            }
            if (dirty) {
                item.forceUpload = false
                rm.setMorphWeights(inst, weights, 0)
            }
        }
    }

    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        ioExecutor.shutdownNow()
        pendingUpload.set(null)
        uiHelper.detach()
        unloadCurrentAsset()
        for (ent in intArrayOf(keyLightEntity, fillLightEntity, rimLightEntity)) {
            if (ent != 0) {
                scene.removeEntity(ent)
                engine.destroyEntity(ent)
                EntityManager.get().destroy(ent)
            }
        }
        indirectLight?.let { engine.destroyIndirectLight(it) }
        swapChain?.let { engine.destroySwapChain(it) }
        resourceLoader.destroy()
        assetLoader.destroy()
        materialProvider.destroyMaterials()
        materialProvider.destroy()
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyRenderer(renderer)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
        engine.flushAndWait()
        engine.destroy()
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
