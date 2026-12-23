package com.example.ui.components

import android.net.Uri
import android.os.SystemClock
import android.view.Choreographer
import android.view.TextureView
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.avatar3d.AvatarLiveTelemetry
import com.example.avatar3d.AvatarRenderSnapshot
import com.example.avatar3d.MurFilamentRenderer
import com.example.browser.BrowserDisplayMode
import com.example.browser.BrowserState
import com.example.browser.MurBrowserController
import com.example.browser.StudioWorkspaceMode
import com.example.domain.AvatarPersona
import com.example.domain.BodyPose
import com.example.domain.CameraView
import com.example.domain.Emotion
import com.example.domain.MoodState
import com.example.domain.PresenceStatus
import com.example.domain.TouchReactionSnapshot
import com.example.domain.TouchSpeed
import com.example.domain.TouchType
import com.example.domain.TouchZone
import com.example.ui.ActiveGestureEvent
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Ink
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid
import com.example.ui.theme.StageTeal
import com.example.ui.theme.SurfaceGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun PresenceAvatarCanvas(
    status: PresenceStatus,
    emotion: Emotion,
    moodState: MoodState,
    cameraView: CameraView,
    cameraZoom: Float = 1.0f,
    avatar: AvatarPersona,
    customAvatarId: String? = null,
    avatarYaw: Float = 0f,
    avatarYawLockedByUser: Boolean = false,
    liveTelemetry: AvatarLiveTelemetry,
    activeGesture: ActiveGestureEvent?,
    activeHeadAction: String?,
    activeGaze: String,
    activePosture: String,
    activePose: BodyPose?,
    gazeDragX: Float,
    gazeDragY: Float,
    idleCycle: Int = 0,
    touchReaction: TouchReactionSnapshot? = null,
    browserState: BrowserState = BrowserState(),
    browserController: MurBrowserController? = null,
    showStudioBrowser: Boolean = true,
    onGazePointer: (Float, Float) -> Unit,
    onTouchInteraction: (Float, Float, Boolean, Float, Float, TouchZone?) -> Unit = { _, _, _, _, _, _ -> },
    onStageTap: () -> Unit,
    onSkeletonDiscovered: (List<String>) -> Unit = {},
    onAvatarCalibrated: (com.example.avatar3d.AvatarCalibration) -> Unit = {},
    diagnosticSession: com.example.avatar3d.AvatarDiagnosticSession? = null,
    onDiagnosticCompleted: (com.example.avatar3d.AvatarDiagnosticReport) -> Unit = {},
    limbSnapshotRequest: Long = 0L,
    onLimbSnapshotCompleted: (Map<String, FloatArray>) -> Unit = {},
    onCustomAvatarLoadFailed: (String) -> Unit = {},
    onAutoYawCorrected: (String?, String?, Float) -> Unit = { _, _, _ -> },
    targetFps: Int = 24,
    renderPaused: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val stageDescription = stringResource(R.string.avatar_stage_desc)
    var modelReady by remember { mutableStateOf(false) }
    var hasCompletedInitialLoad by remember { mutableStateOf(false) }
    var showLoadingPill by remember { mutableStateOf(true) }
    val avatarKey = customAvatarId ?: avatar.id

    LaunchedEffect(modelReady, avatarKey) {
        if (modelReady) {
            hasCompletedInitialLoad = true
            showLoadingPill = false
        } else if (!hasCompletedInitialLoad) {
            showLoadingPill = true
        } else {
            showLoadingPill = false
            delay(240L)
            showLoadingPill = true
        }
    }

    val avatarStageAlpha by animateFloatAsState(
        targetValue = if (modelReady) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (modelReady) 360 else 160,
            easing = FastOutSlowInEasing,
        ),
        label = "avatar_stage_alpha",
    )
    val transitionAuraBoost by animateFloatAsState(
        targetValue = if (!modelReady) 1f else 0f,
        animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
        label = "avatar_transition_aura",
    )

    val latestOnDiagnosticCompleted by rememberUpdatedState(onDiagnosticCompleted)
    val latestOnLimbSnapshotCompleted by rememberUpdatedState(onLimbSnapshotCompleted)

    val renderer = remember {
        MurFilamentRenderer(
            context = context.applicationContext,
            onReadyChanged = { ready -> modelReady = ready },
            onSkeletonDiscovered = onSkeletonDiscovered,
            onAvatarCalibrated = onAvatarCalibrated,
            onDiagnosticCompleted = { report -> latestOnDiagnosticCompleted(report) },
            onLimbSnapshotCompleted = { positions -> latestOnLimbSnapshotCompleted(positions) },
        )
    }

    // Rollback en runtime: un GLB personalizado que falle devuelve a MUR a su
    // avatar incorporado (el ViewModel limpia customAvatarId y el renderer recarga).
    DisposableEffect(renderer) {
        renderer.onCustomAvatarLoadFailed = { id -> onCustomAvatarLoadFailed(id) }
        renderer.onAutoYawCorrected = { customId, personaId, deg ->
            onAutoYawCorrected(customId, personaId, deg)
        }
        onDispose {
            renderer.onCustomAvatarLoadFailed = null
            renderer.onAutoYawCorrected = null
        }
    }

    val isStudioBrowsing = browserState.visible && browserState.displayMode == BrowserDisplayMode.MUR_STUDIO

    SideEffect {
        renderer.telemetry = liveTelemetry
        renderer.snapshot = AvatarRenderSnapshot(
            status = status,
            emotion = emotion,
            moodState = moodState,
            cameraView = cameraView,
            cameraZoom = cameraZoom,
            avatar = avatar,
            customAvatarId = customAvatarId,
            avatarYawDegrees = avatarYaw,
            yawLockedByUser = avatarYawLockedByUser,
            activeGesture = activeGesture,
            activeHeadAction = activeHeadAction,
            activeGaze = activeGaze,
            activePosture = activePosture,
            activePose = activePose,
            idleCycle = idleCycle,
            gazeDragX = gazeDragX,
            gazeDragY = gazeDragY,
            touchReaction = touchReaction,
            isBrowsing = isStudioBrowsing,
            diagnosticSession = diagnosticSession,
            limbSnapshotRequest = limbSnapshotRequest,
        )
    }

    val currentTargetFps by rememberUpdatedState(targetFps)
    val shouldRender = !renderPaused && targetFps > 0

    // Destruye el motor Filament únicamente cuando el composable sale del árbol.
    DisposableEffect(renderer) {
        onDispose { renderer.destroy() }
    }

    // Pausa completamente los callbacks VSYNC del Choreographer cuando el escenario está oculto o en pausa (0 wakeups CPU).
    DisposableEffect(renderer, lifecycleOwner, shouldRender) {
        if (!shouldRender) {
            return@DisposableEffect onDispose {}
        }
        val choreographer = Choreographer.getInstance()
        var running = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        var lastRenderedNanos = 0L
        val frameCallback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running) return
                val fps = currentTargetFps
                if (fps > 0) {
                    val minIntervalNanos = (1_000_000_000L / fps.coerceIn(1, 60)) - 1_500_000L
                    if (lastRenderedNanos == 0L || frameTimeNanos - lastRenderedNanos >= minIntervalNanos) {
                        lastRenderedNanos = frameTimeNanos
                        renderer.renderFrame(frameTimeNanos)
                    }
                    choreographer.postFrameCallback(this)
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (!running) {
                        running = true
                        lastRenderedNanos = 0L
                        choreographer.postFrameCallback(frameCallback)
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    running = false
                    choreographer.removeFrameCallback(frameCallback)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (running) {
            choreographer.postFrameCallback(frameCallback)
        }
        onDispose {
            running = false
            lifecycleOwner.lifecycle.removeObserver(observer)
            choreographer.removeFrameCallback(frameCallback)
        }
    }

    // Only animate the background aura continuously during active LISTENING/THINKING states
    val pulseActive = status == PresenceStatus.LISTENING || status == PresenceStatus.THINKING
    val auraPulse = if (pulseActive) {
        val infinite = rememberInfiniteTransition(label = "stage_glow")
        val animated by infinite.animateFloat(
            initialValue = 0.90f,
            targetValue = 1.12f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1700, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "aura",
        )
        animated
    } else {
        1.0f
    }

    var touchVisualPosition by remember { mutableStateOf<Offset?>(null) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("avatar_stage")
            .semantics { contentDescription = stageDescription }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { offset ->
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val h = size.height.coerceAtLeast(1).toFloat()
                        val u = (offset.x / w).coerceIn(0f, 1f)
                        val v = (offset.y / h).coerceIn(0f, 1f)
                        val nx = (u - 0.5f) * 2f
                        val ny = (v - 0.5f) * 2f
                        val hit = renderer.hitTestBody(u, v)
                        touchVisualPosition = if (hit != null) offset else null
                        onTouchInteraction(nx, ny, true, 0f, 0f, hit?.zone)
                        onTouchInteraction(nx, ny, false, 0f, 0f, hit?.zone)
                        onStageTap()
                    },
                )
            }
            .pointerInput(Unit) {
                var lastDragUptimeMs = 0L
                detectDragGestures(
                    onDragStart = { offset ->
                        lastDragUptimeMs = SystemClock.uptimeMillis()
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val h = size.height.coerceAtLeast(1).toFloat()
                        val u = (offset.x / w).coerceIn(0f, 1f)
                        val v = (offset.y / h).coerceIn(0f, 1f)
                        val nx = (u - 0.5f) * 2f
                        val ny = (v - 0.5f) * 2f
                        val hit = renderer.hitTestBody(u, v)
                        touchVisualPosition = if (hit != null) offset else null
                        onGazePointer(nx, ny)
                        onTouchInteraction(nx, ny, true, 0f, 0f, hit?.zone)
                    },
                    onDragEnd = {
                        touchVisualPosition = null
                        onGazePointer(0f, 0f)
                        onTouchInteraction(0f, 0f, false, 0f, 0f, null)
                    },
                    onDragCancel = {
                        touchVisualPosition = null
                        onGazePointer(0f, 0f)
                        onTouchInteraction(0f, 0f, false, 0f, 0f, null)
                    },
                ) { change, dragAmount ->
                    val w = size.width.coerceAtLeast(1).toFloat()
                    val h = size.height.coerceAtLeast(1).toFloat()
                    val nowMs = change.uptimeMillis
                    val dtSec = ((nowMs - lastDragUptimeMs).coerceIn(6L, 120L)) / 1000f
                    lastDragUptimeMs = nowMs
                    val u = (change.position.x / w).coerceIn(0f, 1f)
                    val v = (change.position.y / h).coerceIn(0f, 1f)
                    val nx = (u - 0.5f) * 2f
                    val ny = (v - 0.5f) * 2f
                    val vx = (dragAmount.x / h) / dtSec
                    val vy = (dragAmount.y / h) / dtSec
                    val hit = renderer.hitTestBody(u, v)
                    touchVisualPosition = if (hit != null) change.position else null
                    onGazePointer(nx, ny)
                    onTouchInteraction(nx, ny, true, vx, vy, hit?.zone)
                }
            },
    ) {
        // Static radial backdrop behind transparent 3D TextureView (allocated once per resize)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val stageBrush = Brush.radialGradient(
                        colors = listOf(StageTeal, StageMid, Ink),
                        center = Offset(w * 0.5f, h * 0.36f),
                        radius = maxOf(w, h) * 0.76f,
                    )
                    val floorBrush = Brush.radialGradient(
                        colors = listOf(Copper.copy(alpha = 0.13f), Color.Transparent),
                        center = Offset(w * 0.5f, h * 0.98f),
                        radius = w * 0.65f,
                    )
                    onDrawBehind {
                        drawRect(brush = stageBrush)
                        drawRect(brush = floorBrush)
                    }
                },
        )

        // GPU-composited halo layer: Brush is cached by status/size and pulsed via graphicsLayer
        val haloColor = when (status) {
            PresenceStatus.LISTENING -> Aqua
            PresenceStatus.THINKING -> CopperHot
            PresenceStatus.SPEAKING -> Copper
            PresenceStatus.IDLE -> Aqua.copy(alpha = 0.45f)
        }
        val baseHaloAlpha = when (status) {
            PresenceStatus.IDLE -> 0.14f
            PresenceStatus.LISTENING -> 0.28f
            PresenceStatus.THINKING -> 0.22f
            PresenceStatus.SPEAKING -> 0.24f
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val pulseScale = auraPulse + transitionAuraBoost * 0.08f
                    scaleX = pulseScale
                    scaleY = pulseScale
                    val haloBase = baseHaloAlpha * if (pulseActive) (0.85f + 0.25f * (auraPulse - 0.9f) / 0.22f) else 1f
                    alpha = (haloBase + transitionAuraBoost * 0.16f).coerceIn(0f, 0.55f)
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val haloRadius = minOf(w, h) * 0.50f
                    val haloCenter = Offset(w * 0.5f, h * 0.40f)
                    val haloBrush = Brush.radialGradient(
                        colors = listOf(haloColor, Color.Transparent),
                        center = haloCenter,
                        radius = haloRadius,
                    )
                    onDrawBehind {
                        drawCircle(brush = haloBrush, center = haloCenter, radius = haloRadius)
                    }
                },
        )

        // Live studio workstation WebView mounted BEHIND the transparent 3D TextureView so MUR is never covered
        if (browserController != null) {
            MurStudioBrowserBackdrop(
                visible = isStudioBrowsing && showStudioBrowser,
                browserState = browserState,
                browserController = browserController,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 74.dp, start = 14.dp, end = 14.dp),
            )
        }

        // Native 3D GLB Avatar via Filament TextureView (uses native View.alpha to avoid Compose TextureView quirks)
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).also { tv ->
                    tv.alpha = 0f
                    renderer.attachTo(tv)
                }
            },
            update = { tv ->
                tv.alpha = avatarStageAlpha
            },
            modifier = Modifier
                .fillMaxSize()
                .testTag("avatar_texture_view"),
        )

        // Luminous tactile contact aura under finger during caress / swipe / tickle
        if (modelReady && touchVisualPosition != null && touchReaction?.active == true && touchReaction.onBody) {
            val pos = touchVisualPosition!!
            val isTickle = touchReaction.type == TouchType.TICKLE
            val isFast = touchReaction.speed == TouchSpeed.FAST || touchReaction.type == TouchType.SWIPE
            val haloColor = when {
                isTickle || isFast -> CopperHot
                else -> Aqua
            }
            val glowColor = if (isTickle || isFast) Copper else Bone
            val haloRadius = when {
                isFast -> 54.dp
                isTickle -> 46.dp
                else -> 36.dp
            }
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            haloColor.copy(alpha = 0.55f),
                            glowColor.copy(alpha = 0.24f),
                            Color.Transparent,
                        ),
                        center = pos,
                        radius = haloRadius.toPx(),
                    ),
                    center = pos,
                    radius = haloRadius.toPx(),
                )
                drawCircle(
                    color = haloColor.copy(alpha = 0.90f),
                    center = pos,
                    radius = if (isFast) 6.dp.toPx() else 4.dp.toPx(),
                )
            }
        }

        // Subtle live tactile feedback pill showing detected body zone & speed
        AnimatedVisibility(
            visible = modelReady && touchReaction?.active == true && touchReaction.onBody,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 68.dp),
        ) {
            val tr = touchReaction
            if (tr != null) {
                val pillAccent = if (tr.speed == TouchSpeed.FAST || tr.type == TouchType.TICKLE) CopperHot else Aqua
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SurfaceGlass,
                    border = BorderStroke(1.dp, pillAccent.copy(alpha = 0.55f)),
                    modifier = Modifier.testTag("touch_telemetry_pill"),
                ) {
                    Text(
                        text = "${tr.zone.labelEs} · ${tr.type.labelEs} (${tr.speed.labelEs})",
                        style = MaterialTheme.typography.labelSmall,
                        color = pillAccent,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // Subtle loading indicator while GLB buffers upload to GPU (debounced during quick swaps)
        AnimatedVisibility(
            visible = !modelReady && showLoadingPill,
            enter = fadeIn(animationSpec = tween(220)) + scaleIn(initialScale = 0.94f, animationSpec = tween(220)),
            exit = fadeOut(animationSpec = tween(240)) + scaleOut(targetScale = 0.94f, animationSpec = tween(200)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = SurfaceGlass,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier.testTag("avatar_loading_pill"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        color = CopperHot,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(
                            if (hasCompletedInitialLoad) R.string.avatar_switching_label else R.string.avatar_loading_label,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = Bone,
                    )
                }
            }
        }

        // Transient status pill shown ONLY while MUR runs an on-demand diagnostic sweep
        AnimatedVisibility(
            visible = modelReady && diagnosticSession != null,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(200)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 68.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = SurfaceGlass,
                border = BorderStroke(1.dp, Aqua.copy(alpha = 0.6f)),
                modifier = Modifier.testTag("avatar_diagnostic_pill"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        color = Aqua,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.avatar_diagnose_pill),
                        style = MaterialTheme.typography.labelSmall,
                        color = Aqua,
                    )
                }
            }
        }
    }
}

@Composable
private fun MurStudioBrowserBackdrop(
    visible: Boolean,
    browserState: BrowserState,
    browserController: MurBrowserController,
    modifier: Modifier = Modifier,
) {
    val hostContext = LocalContext.current
    val scope = rememberCoroutineScope()
    var attachedWebView by remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(visible, browserState.studioMode) {
        if (visible && browserState.studioMode != StudioWorkspaceMode.EMAIL) {
            attachedWebView = withContext(Dispatchers.Main) {
                browserController.acquireWebView(hostContext)
            }
        }
    }

    if (!visible) return

    val domainLabel = remember(browserState.url, browserState.title, browserState.studioMode, browserState.emailDraft) {
        when (browserState.studioMode) {
            StudioWorkspaceMode.EMAIL -> {
                val draft = browserState.emailDraft
                if (draft != null && draft.subject.isNotBlank()) draft.subject else "Nuevo borrador"
            }
            StudioWorkspaceMode.VIDEO -> {
                if (browserState.title.isNotBlank() && !browserState.title.equals("Navegador", ignoreCase = true)) {
                    browserState.title
                } else {
                    val host = runCatching { Uri.parse(browserState.url).host.orEmpty() }.getOrDefault("").removePrefix("www.")
                    if (host.isNotBlank()) host else "Video en estudio"
                }
            }
            StudioWorkspaceMode.WEB -> {
                val host = runCatching { Uri.parse(browserState.url).host.orEmpty() }
                    .getOrDefault("")
                    .removePrefix("www.")
                when {
                    host.isNotBlank() -> host
                    browserState.title.isNotBlank() -> browserState.title
                    else -> browserState.url
                }
            }
        }
    }

    val headerTitle = when (browserState.studioMode) {
        StudioWorkspaceMode.VIDEO -> stringResource(R.string.studio_video_label)
        StudioWorkspaceMode.EMAIL -> stringResource(R.string.studio_email_label)
        StudioWorkspaceMode.WEB -> stringResource(R.string.browser_studio_label)
    }

    // Plain Box (no Surface/shadowElevation/clip/AnimatedVisibility) so AndroidView(WebView) never renders black
    Box(
        modifier = modifier
            .widthIn(max = 720.dp)
            .fillMaxWidth()
            .fillMaxHeight(0.50f)
            .background(Ink2, RoundedCornerShape(18.dp))
            .border(1.2.dp, Aqua.copy(alpha = 0.52f), RoundedCornerShape(18.dp))
            .padding(2.dp)
            .testTag("mur_studio_browser"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ink, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (browserState.isLoading) CopperHot else Aqua),
                )
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = Aqua,
                )
                Text(
                    text = "•",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
                Text(
                    text = domainLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = Bone,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                if (browserState.studioMode == StudioWorkspaceMode.VIDEO) {
                    Button(
                        onClick = {
                            scope.launch { browserController.skipAdsNow() }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CopperHot,
                            contentColor = Ink,
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier
                            .height(32.dp)
                            .testTag("studio_btn_skip_ad"),
                    ) {
                        Text(
                            text = stringResource(R.string.btn_skip_ad),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }

                IconButton(
                    onClick = { browserController.close() },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.btn_discard_email),
                        tint = Bone,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (browserState.isLoading) {
                LinearProgressIndicator(
                    color = Aqua,
                    trackColor = Line,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                )
            }

            if (browserState.studioMode == StudioWorkspaceMode.EMAIL && browserState.emailDraft != null) {
                val draft = browserState.emailDraft
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Ink2)
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${stringResource(R.string.studio_email_to_label)} ${draft.to.ifBlank { "Sin destinatario" }}",
                            style = MaterialTheme.typography.titleSmall,
                            color = Aqua,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (draft.status == "sent") {
                            Text(
                                text = "✓ ${stringResource(R.string.studio_email_sent_badge)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Aqua,
                            )
                        }
                    }

                    Text(
                        text = "${stringResource(R.string.studio_email_subj_label)} ${draft.subject.ifBlank { "Sin asunto" }}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Bone,
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .background(Ink, RoundedCornerShape(8.dp))
                            .border(1.dp, Line, RoundedCornerShape(8.dp))
                            .padding(10.dp),
                    ) {
                        Text(
                            text = draft.body.ifBlank { "(Sin contenido redactado todavía)" },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (draft.body.isBlank()) Muted else Bone,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    browserController.handleEmailAction("send")
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Aqua,
                                contentColor = Ink,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("studio_email_send_btn"),
                        ) {
                            Text(stringResource(R.string.btn_send_email))
                        }

                        OutlinedButton(
                            onClick = { browserController.close() },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("studio_email_close_btn"),
                        ) {
                            Text(stringResource(R.string.btn_discard_email), color = Bone)
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color.White),
                ) {
                    val wv = attachedWebView
                    if (wv != null) {
                        key(wv) {
                            AndroidView(
                                factory = { ctx ->
                                    FrameLayout(ctx).also { container ->
                                        browserController.attachToContainer(container, wv)
                                    }
                                },
                                update = { container ->
                                    if (wv.parent !== container) {
                                        browserController.attachToContainer(container, wv)
                                    }
                                },
                                onRelease = { container ->
                                    browserController.releaseFromContainer(container)
                                },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("studio_browser_webview"),
                            )
                        }
                    }
                }
            }
        }
    }
}
