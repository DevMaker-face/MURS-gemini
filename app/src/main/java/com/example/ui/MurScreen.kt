package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.browser.BrowserDisplayMode
import com.example.capabilities.agent.SubAgentStatus
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.guard.ApprovalResponse
import com.example.capabilities.pc.PcWindow
import com.example.domain.NotificationRulePolicy
import com.example.domain.PresenceStatus
import com.example.domain.UserLearningEngine
import com.example.ui.components.BrowserSheet
import com.example.ui.components.ControlPanel
import com.example.ui.components.DocumentsSheet
import com.example.ui.components.InspectorSheet
import com.example.ui.components.McpSheet
import com.example.ui.components.NetworkingSheet
import com.example.ui.components.SwarmSheet
import com.example.ui.components.MurAccountSheet
import com.example.ui.components.NotificationBridgeSheet
import com.example.ui.components.PanelTab
import com.example.ui.components.PcSheet
import com.example.ui.components.PresenceAvatarCanvas
import com.example.ui.components.PresentationStage
import com.example.ui.hologram.HologramBus
import com.example.ui.hologram.HologramStage
import com.example.ui.theme.Aqua
import com.example.ui.theme.AquaInk
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.CopperInk
import com.example.ui.theme.Danger
import com.example.ui.theme.DisplaySerifFamily
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.LineStrong
import com.example.ui.theme.Muted
import com.example.ui.theme.SurfaceGlass
import com.example.ui.theme.ToastBg

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MurScreen(
    viewModel: MurViewModel = viewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val mcpServers by viewModel.mcpServers.collectAsStateWithLifecycle()
    val mcpTools by viewModel.mcpTools.collectAsStateWithLifecycle()
    val mcpStatus by viewModel.mcpStatus.collectAsStateWithLifecycle()
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val modelSlots by viewModel.modelSlots.collectAsStateWithLifecycle()
    val connectors by viewModel.connectors.collectAsStateWithLifecycle()
    val handsEnabled by viewModel.handsEnabled.collectAsStateWithLifecycle()
    val routinesList by viewModel.routines.collectAsStateWithLifecycle()
    val pendingRoutines by viewModel.pendingRoutines.collectAsStateWithLifecycle()
    val subAgents by viewModel.subAgents.collectAsStateWithLifecycle()
    val clusterHealth by viewModel.clusterHealth.collectAsStateWithLifecycle()
    val clusterProbing by viewModel.clusterProbing.collectAsStateWithLifecycle()
    val localLlmState by viewModel.localLlmState.collectAsStateWithLifecycle()
    val mailboxMessages by viewModel.mailboxMessages.collectAsStateWithLifecycle()
    val contextSnapshot by viewModel.contextSnapshot.collectAsStateWithLifecycle()
    val sleepState by viewModel.sleepState.collectAsStateWithLifecycle()
    val studioEnvironment by viewModel.studioEnvironment.collectAsStateWithLifecycle()
    val visualAwareness by viewModel.visualAwarenessState.collectAsStateWithLifecycle()
    val swarmState by viewModel.swarmState.collectAsStateWithLifecycle()
    val networkingState by viewModel.networkingState.collectAsStateWithLifecycle()
    val activeSubAgentsCount = subAgents.count { it.status.isLive }
    var mcpSheetOpen by remember { mutableStateOf(false) }
    var swarmSheetOpen by remember { mutableStateOf(false) }
    var accountSheetOpen by remember { mutableStateOf(false) }
    var panelInitialTab by remember { mutableStateOf(PanelTab.STUDIO) }
    var panelTabSeq by remember { mutableStateOf(0) }
    val pcWindowOpen by PcWindow.open.collectAsState()
    val holoSession by HologramBus.session.collectAsState()
    val holoEnabled by HologramBus.enabled.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        // Interruptor de apagado del holograma (rollback en runtime):
        // preferencia persistida que se gestiona desde la ventana PC.
        val enabled = runCatching { MurConfigStore(context).current().hologramEnabled }.getOrDefault(true)
        HologramBus.setEnabled(enabled)
    }

    val deniedMessage = stringResource(R.string.mic_permission_denied)
    val startupPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val camGranted = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val locGranted = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        viewModel.onStartupPermissionsResult(
            cameraGranted = camGranted,
            locationGranted = locGranted,
        )
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.requestLocationRefresh(forceActiveFix = true)
    }

    // Selector de archivos para cargar avatares GLB personalizados.
    val avatarPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.addCustomAvatarFromUri(uri)
    }

    // Selector de archivos sin permisos amplios para importar un modelo local .litertlm.
    val localModelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.importLocalModel(uri)
    }

    // Selector cero-permisos (SAF) para compartir documentos con MUR.
    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.onDocumentPickedFromPicker(uri)
    }

    LaunchedEffect(Unit) {
        val needed = buildList {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.CAMERA)
            }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            startupPermissionsLauncher.launch(needed.toTypedArray())
        } else {
            viewModel.onStartupPermissionsResult(
                cameraGranted = true,
                locationGranted = true,
            )
        }
    }

    val sensorPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refreshSensorPermissions()
        if (studioEnvironment.hasHeartRateSensor &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BODY_SENSORS) == PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.requestHeartRateSample()
        }
    }

    val cameraDeniedMessage = stringResource(R.string.vision_permission_denied)
    var pendingCameraAction by remember { mutableStateOf<String?>(null) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.refreshCameraPermission()
        if (granted) {
            when (pendingCameraAction) {
                "enable" -> viewModel.setCameraAwarenessEnabled(true)
                "look" -> viewModel.lookWithCameraNow()
            }
        } else {
            viewModel.showToast(cameraDeniedMessage, 3800L)
        }
        pendingCameraAction = null
    }

    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val allGranted = grants.values.all { it } ||
            com.example.capabilities.swarm.SwarmBtPermissions.hasAllPermissions(context)
        if (allGranted) {
            viewModel.onBluetoothPermissionsResult()
        } else {
            viewModel.showToast("Permiso de Dispositivos cercanos necesario para descubrir MUR por Bluetooth.", 3800L)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.onAppForegrounded()
                Lifecycle.Event.ON_PAUSE -> viewModel.onAppBackgrounded()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.toggleMicListening()
        } else {
            viewModel.showToast(deniedMessage)
        }
    }

    val onMicTrigger = {
        val hasAudioPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasAudioPermission) {
            viewModel.toggleMicListening()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    BackHandler(enabled = state.documentsSheetOpen || state.networkingSheetOpen || state.notificationBridgeOpen || state.inspectorOpen || mcpSheetOpen || swarmSheetOpen || pcWindowOpen || accountSheetOpen || state.presentationMode || state.browser.visible || state.tvMode || state.panelOpen) {
        when {
            state.documentsSheetOpen -> viewModel.setDocumentsSheetOpen(false)
            state.networkingSheetOpen -> viewModel.setNetworkingSheetOpen(false)
            state.notificationBridgeOpen -> viewModel.setNotificationBridgeOpen(false)
            state.inspectorOpen -> viewModel.setInspectorOpen(false)
            mcpSheetOpen -> mcpSheetOpen = false
            swarmSheetOpen -> swarmSheetOpen = false
            pcWindowOpen -> PcWindow.hide()
            accountSheetOpen -> accountSheetOpen = false
            state.presentationMode -> viewModel.setPresentationMode(false, null)
            state.browser.visible -> viewModel.closeBrowser()
            state.tvMode -> viewModel.toggleTvMode()
            state.panelOpen -> viewModel.togglePanel()
        }
    }

    val isUserSheetOpen = state.browser.visible && state.browser.displayMode == BrowserDisplayMode.USER_SHEET
    val isStudioBrowsing = state.browser.visible && state.browser.displayMode == BrowserDisplayMode.MUR_STUDIO

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 600.dp
        val isSideDrawer = maxWidth >= 680.dp || (maxWidth > maxHeight && maxWidth >= 560.dp)
        val panelMaxHeight = if (isSideDrawer) (maxHeight - 108.dp).coerceAtLeast(240.dp) else (maxHeight * 0.56f).coerceIn(280.dp, 540.dp)
        val needsApiKey = (state.brainMode == com.example.domain.BrainMode.GEMINI && state.geminiConfig.apiKey.isBlank()) ||
            (state.brainMode == com.example.domain.BrainMode.OPENAI_COMPATIBLE && state.openAiConfig.selectedModel.isBlank())

        // Escenario real de presentación detrás de MUR (web/video en vivo, código, Markdown, diapositivas o archivo de PC)
        if (state.presentationMode) {
            val hasBrowserContent = remember(state.browser.url, state.browser.visible) {
                viewModel.hasPresentationBrowserContent()
            }
            val hasWorkspaceFiles by androidx.compose.runtime.produceState(
                initialValue = false,
                key1 = state.presentationMode,
                key2 = state.presentation.filePath,
            ) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    viewModel.hasPresentationWorkspaceFiles()
                }
            }
            PresentationStage(
                presentation = state.presentation,
                browserState = state.browser,
                browserController = viewModel.browserController,
                isWide = isWide,
                hasBrowserContent = hasBrowserContent,
                hasWorkspaceFiles = hasWorkspaceFiles,
                onSwitchSource = viewModel::switchPresentationSource,
                onSelectSlide = viewModel::setPresentationSlide,
                onExit = { viewModel.setPresentationMode(false, null) },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Full-bleed expressive avatar studio stage (o vista PiP si presentationMode está activo)
        val canvasModifier = if (state.presentationMode) {
            Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 12.dp, bottom = 12.dp)
                .size(
                    width = if (isWide) 192.dp else 138.dp,
                    height = if (isWide) 260.dp else 188.dp,
                )
                .clip(RoundedCornerShape(18.dp))
                .border(2.dp, Aqua, RoundedCornerShape(18.dp))
        } else {
            Modifier.fillMaxSize()
        }

        val stageOccluded = state.inspectorOpen ||
            state.notificationBridgeOpen ||
            state.documentsSheetOpen ||
            state.networkingSheetOpen ||
            mcpSheetOpen ||
            swarmSheetOpen ||
            pcWindowOpen ||
            accountSheetOpen ||
            isUserSheetOpen
        val isAnimatingActive = state.status == PresenceStatus.SPEAKING ||
            state.status == PresenceStatus.THINKING ||
            state.diagnosticSession != null ||
            state.activeGesture != null
        val effectiveAvatarFps = when {
            stageOccluded && !isAnimatingActive -> 0
            isAnimatingActive -> if (state.effectivePowerProfile == "eco") 30 else 60
            else -> state.targetAvatarFps
        }

        PresenceAvatarCanvas(
            status = state.status,
            emotion = state.emotion,
            moodState = state.moodState,
            cameraView = state.cameraView,
            cameraZoom = state.cameraZoom,
            avatar = state.avatar,
            customAvatarId = state.customAvatarId,
            avatarYaw = state.avatarYawDegrees,
            avatarYawLockedByUser = state.avatarYawLockedByUser,
            liveTelemetry = viewModel.liveTelemetry,
            activeGesture = state.activeGesture,
            activeHeadAction = state.activeHeadAction,
            activeGaze = state.activeGaze,
            activePosture = state.activePosture,
            activePose = state.activePose,
            idleCycle = state.idleCycle,
            touchReaction = state.touchReaction,
            browserState = state.browser,
            browserController = viewModel.browserController,
            showStudioBrowser = !state.presentationMode,
            targetFps = effectiveAvatarFps,
            renderPaused = stageOccluded && !isAnimatingActive,
            gazeDragX = state.gazeDragX,
            gazeDragY = state.gazeDragY,
            onGazePointer = viewModel::updateGazePointer,
            onTouchInteraction = viewModel::onTouchInteraction,
            onStageTap = {
                if (state.tvMode) viewModel.toggleTvMode()
            },
            onSkeletonDiscovered = viewModel::onSkeletonDiscovered,
            onAvatarCalibrated = viewModel::onAvatarCalibrated,
            diagnosticSession = state.diagnosticSession,
            onDiagnosticCompleted = viewModel::onAvatarDiagnosticCompleted,
            limbSnapshotRequest = state.limbSnapshotRequest,
            onLimbSnapshotCompleted = viewModel::onLimbSnapshotCompleted,
            onCustomAvatarLoadFailed = { viewModel.onCustomAvatarLoadFailed() },
            onAutoYawCorrected = viewModel::onAutoAvatarYawCorrected,
            modifier = canvasModifier,
        )

        // Top editorial header (hidden in TV Mode and Presentation Mode)
        AnimatedVisibility(
            visible = !state.tvMode && !state.presentationMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(2f),
        ) {
            TopBar(
                status = state.status,
                panelOpen = state.panelOpen,
                isWide = isWide,
                currentStep = state.currentStep,
                activeSubAgentsCount = activeSubAgentsCount,
                needsApiKey = needsApiKey,
                onOpenPc = { PcWindow.show() },
                onSetupApiClick = {
                    panelInitialTab = PanelTab.MODEL
                    panelTabSeq++
                    if (!state.panelOpen) viewModel.togglePanel()
                },
                onTogglePanel = viewModel::togglePanel,
            )
        }

        // Subtitles overlay docked at the foot of the screen (max 2 lines)
        val hasBottomSheet = state.panelOpen || isUserSheetOpen
        SubtitlesOverlay(
            text = state.subtitleText,
            interim = state.subtitleInterim,
            tvMode = state.tvMode,
            isWide = isWide,
            subtitleSizeScale = state.subtitleSizeScale,
            accessibleCareMode = state.accessibleCareMode,
            modifier = when {
                state.tvMode -> Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 24.dp)
                state.presentationMode -> Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(
                        start = 16.dp,
                        end = if (isWide) 220.dp else 164.dp,
                        bottom = 24.dp,
                    )
                hasBottomSheet -> Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 74.dp, start = 20.dp, end = 20.dp)
                else -> Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(
                        start = if (isWide) 92.dp else if (isStudioBrowsing) 20.dp else 16.dp,
                        end = if (isWide) 92.dp else if (isStudioBrowsing) 20.dp else 88.dp,
                        bottom = if (isStudioBrowsing) 80.dp else 20.dp,
                    )
            },
        )

        // TV mode subtle exit pill
        AnimatedVisibility(
            visible = state.tvMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(16.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = SurfaceGlass,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier
                    .clickable { viewModel.toggleTvMode() }
                    .testTag("exit_tv_button"),
            ) {
                Text(
                    text = stringResource(R.string.btn_exit_tv),
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }
        }

        // Toast error / status banner
        AnimatedVisibility(
            visible = state.toastMessage != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    bottom = when {
                        state.panelOpen -> 216.dp
                        isStudioBrowsing -> 148.dp
                        else -> 96.dp
                    },
                    start = 20.dp,
                    end = 20.dp,
                ),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ToastBg,
                border = BorderStroke(1.dp, Danger.copy(alpha = 0.45f)),
                modifier = Modifier
                    .clickable { viewModel.dismissToast() }
                    .testTag("toast_banner"),
            ) {
                Text(
                    text = state.toastMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Bone,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }

        // Sentinel: tarjeta de aprobación de una acción sensible (nanoMuse-style)
        AnimatedVisibility(
            visible = state.pendingApproval != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(4f)
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            val approval = state.pendingApproval
            if (approval != null) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = SurfaceGlass,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.approval_title).uppercase() +
                                " · " + if (approval.risk.name == "SENSITIVE") {
                                    stringResource(R.string.approval_risk_sensitive)
                                } else {
                                    stringResource(R.string.approval_risk_moderate)
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                            fontSize = 10.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = approval.summary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Bone,
                        )
                        Spacer(Modifier.height(12.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                onClick = { viewModel.respondToApproval(ApprovalResponse.DENY) },
                                shape = RoundedCornerShape(999.dp),
                                color = Ink2.copy(alpha = 0.7f),
                                border = BorderStroke(1.dp, Line),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("approval_deny_button"),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_deny),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Muted,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            Surface(
                                onClick = { viewModel.respondToApproval(ApprovalResponse.ONCE) },
                                shape = RoundedCornerShape(999.dp),
                                color = Ink2.copy(alpha = 0.7f),
                                border = BorderStroke(1.dp, Line),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("approval_once_button"),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_allow_once),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Bone,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            Surface(
                                onClick = { viewModel.respondToApproval(ApprovalResponse.ALWAYS) },
                                shape = RoundedCornerShape(999.dp),
                                color = Copper.copy(alpha = 0.28f),
                                border = BorderStroke(1.dp, Copper),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("approval_always_button"),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.btn_allow_always),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Bone,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Pantalla holográfica: la PC de MUR proyectada en el estudio cuando
        // trabaja (se apaga desde la ventana PC o el botón Holo del panel).
        if (!state.tvMode) {
            HologramStage(
                enabled = holoEnabled,
                animationsEnabled = state.hologramAnimationsEnabled && !stageOccluded,
                onOpenPc = { PcWindow.show() },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 74.dp, start = 12.dp, end = 12.dp),
            )
        }

        // Adaptive control panel: right-hand studio drawer on wide/landscape screens, compact bottom sheet on phones
        ControlPanel(
            visible = state.panelOpen && !state.tvMode && !isUserSheetOpen,
            isWideSideDrawer = isSideDrawer,
            maxPanelHeight = panelMaxHeight,
            initialTab = panelInitialTab,
            tabRequestSeq = panelTabSeq,
            status = state.status,
            inputText = state.inputText,
            cameraView = state.cameraView,
            cameraZoom = state.cameraZoom,
            emotion = state.emotion,
            brainMode = state.brainMode,
            guardMode = state.guardMode,
            geminiConfig = state.geminiConfig,
            geminiModelsLoading = state.geminiModelsLoading,
            geminiModelsError = state.geminiModelsError,
            openAiConfig = state.openAiConfig,
            openAiModelsLoading = state.openAiModelsLoading,
            openAiModelsError = state.openAiModelsError,
            voice = state.voice,
            avatar = state.avatar,
            availableToolsCount = state.availableTools.size,
            lastToolsUsed = state.lastToolsUsed,
            unreadNotificationsCount = state.notifications.count { item ->
                !item.isReadByMur && !item.declinedByUser && state.notificationRules.none { rule ->
                    rule.policy == NotificationRulePolicy.IGNORE &&
                        UserLearningEngine.matchesRuleTarget(
                            ruleTarget = rule.target,
                            sender = item.sender,
                            conversationTitle = item.conversationTitle,
                            appName = item.appName,
                            packageName = item.packageName,
                        )
                }
            },
            notificationAccessEnabled = state.notificationAccessEnabled,
            onInputChange = viewModel::updateInputText,
            onMicClick = onMicTrigger,
            onSendClick = viewModel::sendCurrentInput,
            onSelectCamera = viewModel::setCameraView,
            onCameraZoomChange = viewModel::setCameraZoom,
            onSelectEmotion = viewModel::setMoodManual,
            onSelectBrainMode = viewModel::setBrainMode,
            onSelectGuardMode = viewModel::setGuardMode,
            onUpdateGeminiApiKey = viewModel::updateGeminiApiKey,
            onFetchGeminiModels = viewModel::fetchGeminiModels,
            onSelectGeminiModel = viewModel::selectGeminiModel,
            providers = providers,
            modelSlots = modelSlots,
            onSelectProvider = viewModel::selectProvider,
            onUpdateOpenAiEndpoint = viewModel::updateOpenAiEndpoint,
            onFetchOpenAiModels = viewModel::fetchOpenAiModels,
            onSelectOpenAiModel = viewModel::selectOpenAiModel,
            clusterHealth = clusterHealth,
            clusterProbing = clusterProbing,
            onProbeClusterHealth = { viewModel.probeClusterHealth(forceCatalog = true) },
            localLlmState = localLlmState,
            onSelectLocalModel = viewModel::selectLocalModel,
            onDownloadLocalModel = viewModel::downloadLocalModel,
            onCancelLocalModelDownload = viewModel::cancelLocalModelDownload,
            onImportLocalModel = { localModelPickerLauncher.launch(arrayOf("*/*")) },
            onLoadLocalModel = viewModel::loadLocalModel,
            onUnloadLocalModel = viewModel::unloadLocalModel,
            onDeleteLocalModel = viewModel::deleteLocalModel,
            onToggleLocalGpu = viewModel::setLocalPreferGpu,
            onToggleLocalAutoFallback = viewModel::setLocalAutoFallback,
            onSelectVoice = { viewModel.setVoice(it, preview = true) },
            onPreviewVoice = { viewModel.previewVoice() },
            onSelectAvatar = viewModel::setAvatar,
            customAvatars = state.customAvatars,
            customAvatarId = state.customAvatarId,
            onSelectCustomAvatar = { viewModel.selectCustomAvatar(it) },
            onPickAvatarFile = { avatarPickerLauncher.launch(arrayOf("*/*")) },
            onRemoveCustomAvatar = { state.customAvatarId?.let { viewModel.removeCustomAvatar(it) } },
            onOpenBrowser = viewModel::openBrowser,
            onOpenNotifications = {
                viewModel.togglePanel()
                viewModel.setNotificationBridgeOpen(true)
            },
            onOpenDocuments = {
                viewModel.togglePanel()
                viewModel.setDocumentsSheetOpen(true)
            },
            pendingDocumentsCount = state.pendingDocuments.size,
            onOpenInspector = { viewModel.setInspectorOpen(true) },
            onOpenMcp = { mcpSheetOpen = true },
            onOpenSwarm = { swarmSheetOpen = true },
            swarmEnabled = swarmState.enabled || swarmState.running,
            swarmPeerCount = swarmState.peers.size,
            onOpenNetworking = {
                viewModel.togglePanel()
                viewModel.setNetworkingSheetOpen(true)
            },
            networkingPendingCount = networkingState.pendingCount,
            onOpenAccount = { accountSheetOpen = true },
            onOpenPc = { PcWindow.show() },
            hologramPinned = holoSession.pinned,
            onToggleHologram = { HologramBus.setPinned(!holoSession.pinned) },
            mcpToolsCount = mcpTools.size,
            onOpenHands = viewModel::onHandsClick,
            handsEnabled = handsEnabled,
            backgroundPresenceEnabled = state.backgroundPresenceEnabled,
            onToggleBackgroundPresence = viewModel::toggleBackgroundPresence,
            sensorsEnabled = state.sensorsEnabled,
            sensorsSubtitle = com.example.capabilities.sensors.StudioAwarenessFormatter.describeCompactStatus(studioEnvironment),
            onToggleStudioSensors = viewModel::toggleStudioSensors,
            githubUpdateAvailableVersion = (state.githubUpdateState as? com.example.capabilities.updates.GitHubUpdateCheckState.UpdateAvailable)
                ?.latestVersion
                ?.takeIf { it != state.dismissedGithubVersion },
            autonomousManagementEnabled = state.autonomousManagementEnabled,
            accessibleCareMode = state.accessibleCareMode,
            powerProfile = state.powerProfile,
            effectivePowerProfile = state.effectivePowerProfile,
            speechSpeedScale = state.speechSpeedScale,
            subtitleSizeScale = state.subtitleSizeScale,
            resourceStatusText = state.resourceStatusText,
            onToggleAutonomousManagement = viewModel::setAutonomousManagementEnabled,
            onToggleAccessibleCareMode = viewModel::setAccessibleCareMode,
            onSelectPowerProfile = viewModel::setPowerProfile,
            onSpeechSpeedChange = viewModel::setSpeechSpeedScale,
            onSubtitleScaleChange = viewModel::setSubtitleSizeScale,
            onOptimizeResourcesNow = viewModel::optimizeResourcesNow,
            onToggleTvMode = viewModel::toggleTvMode,
            onReset = viewModel::resetSession,
            modifier = Modifier
                .align(if (isSideDrawer) Alignment.CenterEnd else Alignment.BottomCenter)
                .zIndex(3f),
        )

        // Compact live browser docked at bottom only when user manually expands it
        BrowserSheet(
            visible = isUserSheetOpen && !state.tvMode,
            browserState = state.browser,
            browserController = viewModel.browserController,
            onNavigate = viewModel::navigateBrowser,
            onBack = viewModel::browserBack,
            onForward = viewModel::browserForward,
            onRefresh = viewModel::browserRefresh,
            onOpenExternal = viewModel::openExternalBrowser,
            onDockToBackground = viewModel::dockBrowserToStudio,
            onHandOverDone = viewModel::finishBrowserHandOver,
            onNewTab = { viewModel.browserNewTab() },
            onSelectTab = viewModel::browserSelectTab,
            onCloseTab = viewModel::browserCloseTab,
            onToggleDesktopMode = viewModel::browserToggleDesktopMode,
            onFindInPage = viewModel::browserFindInPage,
            onFindNext = viewModel::browserFindNext,
            onClearFind = viewModel::browserClearFind,
            onClearSiteData = viewModel::browserClearSiteData,
            onClosePopup = viewModel::browserClosePopup,
            onDismiss = viewModel::closeBrowser,
            modifier = Modifier.align(Alignment.BottomCenter),
        )

        // Non-blocking compact studio pill when MUR is consulting the browser in her background
        AnimatedVisibility(
            visible = isStudioBrowsing && !state.tvMode && !state.panelOpen && !state.presentationMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 16.dp, bottom = 20.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = SurfaceGlass,
                border = BorderStroke(1.dp, Aqua.copy(alpha = 0.55f)),
                modifier = Modifier.testTag("studio_browser_pill"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 12.dp, end = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.browser_studio_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = Aqua,
                    )
                    IconButton(
                        onClick = viewModel::expandBrowserToSheet,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("studio_browser_expand_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.OpenInFull,
                            contentDescription = stringResource(R.string.browser_expand_desc),
                            tint = Bone,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = viewModel::closeBrowser,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("studio_browser_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.browser_close_desc),
                            tint = CopperHot,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        // Floating mic button when control panel and interactive sheet are hidden
        AnimatedVisibility(
            visible = !state.panelOpen && !state.tvMode && !isUserSheetOpen,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 20.dp, bottom = 20.dp),
        ) {
            val isListening = state.status == PresenceStatus.LISTENING
            IconButton(
                onClick = onMicTrigger,
                modifier = Modifier
                    .size(56.dp)
                    .testTag("floating_mic_button")
                    .clip(CircleShape)
                    .border(
                        width = 1.dp,
                        color = if (isListening) Aqua else Copper.copy(alpha = 0.65f),
                        shape = CircleShape,
                    )
                    .background(
                        brush = if (isListening) {
                            Brush.radialGradient(listOf(Aqua, Aqua.copy(alpha = 0.72f)))
                        } else {
                            Brush.radialGradient(listOf(CopperHot, Copper))
                        },
                    ),
            ) {
                Icon(
                    imageVector = Icons.Filled.Mic,
                    contentDescription = stringResource(R.string.mic_desc),
                    tint = if (isListening) AquaInk else CopperInk,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        // Inspector sheet (mood gauges, tools, tasks, memory, skills, poses)
        InspectorSheet(
            visible = state.inspectorOpen,
            emotion = state.emotion,
            moodState = state.moodState,
            lastModelUsed = state.lastModelUsed,
            lastToolsUsed = state.lastToolsUsed,
            availableTools = state.availableTools,
            tasks = state.tasks,
            memoryLines = state.memoryLines,
            skills = state.skills,
            customTools = state.customTools,
            poses = state.poses,
            learnedTraits = state.learnedTraits,
            notificationRules = state.notificationRules,
            activePose = state.activePose,
            onToggleTask = viewModel::toggleTaskDone,
            onSelectPose = viewModel::setPoseByName,
            onClearPose = viewModel::clearPose,
            onDeleteTrait = viewModel::deleteLearnedTrait,
            onDeleteNotificationRule = viewModel::deleteNotificationRule,
            onDeleteCustomTool = viewModel::deleteCustomTool,
            memoryDocs = state.memoryDocs,
            routines = routinesList,
            pendingRoutineDeliveries = pendingRoutines.size,
            quietHoursStart = state.quietHoursStart,
            quietHoursEnd = state.quietHoursEnd,
            proactiveLevel = state.proactiveLevel,
            onSaveMemoryDoc = viewModel::saveMemoryDoc,
            onCreateRoutine = viewModel::createRoutine,
            onToggleRoutine = viewModel::toggleRoutine,
            onDeleteRoutine = viewModel::deleteRoutine,
            onSetQuietHours = viewModel::setQuietHours,
            onSetProactiveLevel = viewModel::setProactiveLevel,
            studioEnvironment = studioEnvironment,
            onToggleBackgroundPresence = viewModel::toggleBackgroundPresence,
            onToggleStudioSensors = viewModel::toggleStudioSensors,
            onRequestHeartRatePermission = {
                val needed = buildList {
                    if (studioEnvironment.hasHeartRateSensor &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        add(Manifest.permission.BODY_SENSORS)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        studioEnvironment.hasStepSensor &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
                    ) {
                        add(Manifest.permission.ACTIVITY_RECOGNITION)
                    }
                }
                if (needed.isNotEmpty()) {
                    sensorPermissionLauncher.launch(needed.toTypedArray())
                } else {
                    viewModel.refreshSensorPermissions()
                }
            },
            onMeasureHeartRate = viewModel::requestHeartRateSample,
            visualAwareness = visualAwareness,
            onToggleCameraAwareness = { wantEnable ->
                if (!wantEnable) {
                    viewModel.setCameraAwarenessEnabled(false)
                } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    viewModel.setCameraAwarenessEnabled(true)
                } else {
                    pendingCameraAction = "enable"
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            },
            onSelectCameraInterval = viewModel::setCameraIntervalMinutes,
            onSelectCameraGazeSeconds = viewModel::setCameraGazeIntervalSeconds,
            onSelectCameraLens = viewModel::setCameraLensPreference,
            onLookWithCameraNow = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    viewModel.lookWithCameraNow()
                } else {
                    pendingCameraAction = "look"
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            },
            storageReport = state.storageReport,
            storageCompacting = state.storageCompacting,
            onCompactStorage = viewModel::compactStorage,
            resourceStatusText = state.resourceStatusText,
            selfCareHighlights = state.selfCareHighlights,
            selfCareActions = state.selfCareActions,
            onRunSelfCareAction = { kind ->
                viewModel.runSelfCareAction(
                    kind = kind,
                    onOpenModelSetup = {
                        viewModel.setInspectorOpen(false)
                        panelInitialTab = PanelTab.MODEL
                        panelTabSeq++
                        if (!state.panelOpen) viewModel.togglePanel()
                    },
                )
            },
            onOptimizeResourcesNow = viewModel::optimizeResourcesNow,
            onDismiss = { viewModel.setInspectorOpen(false) },
        )

        NotificationBridgeSheet(
            visible = state.notificationBridgeOpen,
            accessEnabled = state.notificationAccessEnabled,
            settings = state.notificationSettings,
            notifications = state.notifications,
            notificationRules = state.notificationRules,
            onOpenSettings = viewModel::openNotificationAccessSettings,
            onToggleAutoRead = viewModel::setAutoReadNotifications,
            onToggleWhatsAppOnly = viewModel::setWhatsAppPriorityOnly,
            onReadAloud = { viewModel.readNotificationAloud(it) },
            onOpenBackground = viewModel::openNotificationInBackground,
            onSendReply = viewModel::replyToNotification,
            onTriggerQuickAction = viewModel::triggerNotificationQuickAction,
            onOpenApp = viewModel::openNotificationApp,
            onRunSuggestedAction = viewModel::runSuggestedNotificationAction,
            onIgnoreSender = { item -> viewModel.ignoreNotificationSender(item.displayOrigin, item.id) },
            onDeleteNotificationRule = viewModel::deleteNotificationRule,
            onDismissNotification = viewModel::dismissNotification,
            onDismiss = { viewModel.setNotificationBridgeOpen(false) },
        )

        DocumentsSheet(
            visible = state.documentsSheetOpen,
            pendingDocuments = state.pendingDocuments,
            analyzedDocuments = state.analyzedDocuments,
            documentRules = state.documentRules,
            analyzingDocumentId = state.analyzingDocumentId,
            errorMessage = state.documentErrorMessage,
            onPickFile = {
                documentPickerLauncher.launch(
                    arrayOf(
                        "application/pdf",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                        "text/*",
                        "application/json",
                        "application/xml",
                        "image/*",
                    ),
                )
            },
            onApprove = { doc, always, target ->
                viewModel.approvePendingDocument(doc, rememberAlways = always, ruleTargetOverride = target)
            },
            onDeny = { doc, never, target ->
                viewModel.denyPendingDocument(doc, rememberNever = never, ruleTargetOverride = target)
            },
            onSetRule = viewModel::setDocumentAccessRule,
            onDeleteRule = viewModel::deleteDocumentRule,
            onPresentRecord = viewModel::presentAnalyzedDocument,
            onAskRecord = viewModel::askAboutAnalyzedDocument,
            onReadRecordAloud = viewModel::readAnalyzedDocumentAloud,
            onDeleteRecord = viewModel::deleteAnalyzedDocument,
            onCancelAnalysis = viewModel::cancelDocumentAnalysis,
            onDismissError = viewModel::clearDocumentError,
            onDismiss = { viewModel.setDocumentsSheetOpen(false) },
        )

        NetworkingSheet(
            visible = state.networkingSheetOpen,
            state = networkingState,
            onSearchService = { query -> viewModel.startNetworkingSearch(query, source = "user_request") },
            onRequestCandidateContact = viewModel::requestCandidateContact,
            onDeclineCandidate = viewModel::declineNetworkingCandidate,
            onAuthorizeIncoming = viewModel::authorizeIncomingContact,
            onBeginDeclineIncoming = viewModel::beginDeclineIncomingContact,
            onFinalizeDeclineIncoming = viewModel::finalizeDeclineIncomingContact,
            onDismissRequest = viewModel::dismissNetworkingRequest,
            onSavePublicProfile = viewModel::saveUserPublicProfile,
            onSavePrivateContact = viewModel::saveUserPrivateContact,
            onRemoveUserContact = viewModel::removeUserContact,
            onApproveSuggestion = viewModel::approveProfileSuggestion,
            onApproveLocalSuggestions = viewModel::approveLocalProfileSuggestions,
            onRejectSuggestion = viewModel::rejectProfileSuggestion,
            onUpdateResearchSettings = viewModel::updateProfileResearchSettings,
            onScanHistoryForProfile = viewModel::scanHistoryForProfileNow,
            onRunWebResearchNow = viewModel::runProfileWebResearchNow,
            onlineMurPeersCount = swarmState.peers.count {
                it.status == com.example.capabilities.swarm.SwarmPeerStatus.APPROVED && it.online && !it.blocked
            },
            onPublishBulletinPost = viewModel::publishBulletinPost,
            onPublishJobSearchFromProfile = viewModel::publishJobSearchFromProfile,
            onSyncBulletinBoard = viewModel::syncBulletinBoardNow,
            onRemoveBulletinPost = viewModel::removeBulletinPost,
            onRequestContactForBoardReply = viewModel::requestContactForBoardReply,
            onRequestContactForBoardPost = viewModel::requestContactForBoardPost,
            onDeliverDeferredNow = viewModel::deliverDeferredNetworkingNow,
            onDismiss = { viewModel.setNetworkingSheetOpen(false) },
        )

        McpSheet(
            visible = mcpSheetOpen,
            servers = mcpServers,
            tools = mcpTools,
            status = mcpStatus,
            connectors = connectors,
            onAdd = { name, url, token, risk ->
                viewModel.addMcpServer(name, url, token, risk) { res ->
                    res.onSuccess { server ->
                        viewModel.showToast("MCP \"${server.name}\" agregado; revisando conexión…", 3000L)
                    }.onFailure { err ->
                        viewModel.showToast(err.message ?: "No se pudo agregar el servidor MCP.", 4000L)
                    }
                }
            },
            onToggle = viewModel::toggleMcpServer,
            onRefresh = viewModel::refreshMcpServer,
            onRemove = viewModel::removeMcpServer,
            onDismiss = { mcpSheetOpen = false },
        )

        SwarmSheet(
            visible = swarmSheetOpen,
            state = swarmState,
            onDismiss = { swarmSheetOpen = false },
            onToggleEnabled = viewModel::setSwarmEnabled,
            onApprove = viewModel::approveSwarmPeer,
            onRevoke = viewModel::revokeSwarmPeer,
            onForget = viewModel::forgetSwarmPeer,
            onBlock = { peerId, category, reason -> viewModel.blockSwarmPeer(peerId, category, reason) },
            onUnblock = viewModel::unblockSwarmPeer,
            onPing = viewModel::pingSwarmPeer,
            onSend = viewModel::sendSwarmMessage,
            onRenameLocal = { name -> viewModel.renameSwarmPeer(null, name) },
            onToggleDialogue = viewModel::setSwarmDialogueEnabled,
            onToggleReadPeerAloud = viewModel::setSwarmReadPeerAloud,
            readPeerAloud = state.swarmReadPeerAloud,
            onDialogueAction = viewModel::swarmDialogueAction,
            onShareProfile = viewModel::shareSwarmProfile,
            onChannelAction = { action, channelId, message ->
                viewModel.onChannelAction(action, channelId, message)
            },
            swarmBackgroundContinue = state.swarmBackgroundContinue,
            onToggleBackgroundContinue = viewModel::setSwarmBackgroundContinue,
            voiceSilentMode = state.voiceSilentMode,
            onToggleVoiceSilentMode = viewModel::setVoiceSilentMode,
            onOpenNetworking = {
                swarmSheetOpen = false
                viewModel.setNetworkingSheetOpen(true)
            },
            networkingPendingCount = networkingState.pendingCount,
            onListShareableFiles = viewModel::listShareableSwarmFiles,
            onSendFile = { peerId, path, note -> viewModel.sendSwarmWorkspaceFile(peerId, path, note) },
            onToggleBluetooth = { enabled ->
                if (enabled) {
                    val missing = com.example.capabilities.swarm.SwarmBtPermissions.missingPermissions(context)
                    viewModel.setSwarmBluetoothEnabled(true)
                    if (missing.isNotEmpty()) {
                        bluetoothPermissionLauncher.launch(missing.toTypedArray())
                    } else {
                        viewModel.onBluetoothPermissionsResult()
                    }
                } else {
                    viewModel.setSwarmBluetoothEnabled(false)
                }
            },
            onToggleRemote = { enabled ->
                viewModel.setSwarmRemoteEnabled(enabled)
                if (enabled &&
                    swarmState.remoteProvider == com.example.capabilities.swarm.SwarmRemoteProvider.FIREBASE &&
                    !swarmState.remoteAuthSignedIn
                ) {
                    viewModel.signInSwarmGoogle(context)
                }
            },
            onSelectRemoteProvider = { provider ->
                viewModel.setSwarmRemoteProvider(provider)
                if (swarmState.remoteEnabled &&
                    provider == com.example.capabilities.swarm.SwarmRemoteProvider.FIREBASE &&
                    !swarmState.remoteAuthSignedIn
                ) {
                    viewModel.signInSwarmGoogle(context)
                }
            },
            onGoogleSignIn = { viewModel.signInSwarmGoogle(context) },
            onGoogleSignOut = { viewModel.signOutSwarmGoogle(context) },
            onSaveMqttConfig = viewModel::saveSwarmMqttConfig,
            onSaveRelayUrl = viewModel::setSwarmRelayUrl,
            onExportInviteCard = viewModel::exportSwarmInviteCard,
            onImportInviteCard = viewModel::importSwarmInviteCard,
        )

        // La ventana de acciones de la PC de MUR: la abre la persona (botón PC)
        // o MUR con pc_open cuando quiere mostrar su trabajo.
        PcSheet(
            visible = pcWindowOpen,
            subAgents = subAgents,
            clusterHealth = clusterHealth,
            clusterProbing = clusterProbing,
            mailboxMessages = mailboxMessages,
            contextSnapshot = contextSnapshot,
            sleepState = sleepState,
            onProbeCluster = { viewModel.probeClusterHealth(forceCatalog = true) },
            onCancelSubAgent = viewModel::cancelSubAgent,
            onRetrySubAgent = viewModel::retrySubAgent,
            onClearSubAgents = viewModel::clearFinishedSubAgents,
            onRequestLocation = {
                val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                if (hasCoarse || hasFine) {
                    viewModel.requestLocationRefresh(forceActiveFix = true)
                } else {
                    locationPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                        ),
                    )
                }
            },
            onConsolidateSleep = viewModel::triggerSleepConsolidation,
            onDismiss = { PcWindow.hide() },
        )

        // La ficha personal, cuenta de Google y actualizaciones de MUR (botón MUR del panel).
        MurAccountSheet(
            visible = accountSheetOpen,
            githubUpdateState = state.githubUpdateState,
            githubUpdateRepo = state.githubUpdateRepo,
            autoCheckGithubUpdates = state.autoCheckGithubUpdates,
            dismissedGithubVersion = state.dismissedGithubVersion,
            onCheckGithubUpdates = { repo ->
                viewModel.checkGithubUpdatesNow(manual = true, repoOverride = repo)
            },
            onSaveGithubConfig = viewModel::updateGithubRepoConfig,
            onOpenGithubRelease = viewModel::openGithubUpdateUrl,
            onDismissGithubUpdate = viewModel::dismissGithubUpdate,
            onDismiss = { accountSheetOpen = false },
        )
    }
}

@Composable
internal fun TopBar(
    status: PresenceStatus,
    panelOpen: Boolean,
    isWide: Boolean,
    currentStep: String = "",
    activeSubAgentsCount: Int = 0,
    needsApiKey: Boolean = false,
    onOpenPc: () -> Unit = {},
    onSetupApiClick: () -> Unit = {},
    onTogglePanel: () -> Unit,
) {
    val dotColor by animateColorAsState(
        targetValue = when (status) {
            PresenceStatus.IDLE -> Muted
            PresenceStatus.LISTENING -> Aqua
            PresenceStatus.THINKING -> CopperHot
            PresenceStatus.SPEAKING -> Copper
        },
        label = "status_dot_color",
    )

    val pulse = rememberInfiniteTransition(label = "status_pulse")
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dot_alpha",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = if (isWide) 28.dp else 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // Brand identity (weighted so long currentStep text never pushes Menu off-screen)
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(Brush.radialGradient(listOf(CopperHot, Copper))),
            )
            Text(
                text = stringResource(R.string.brand_name),
                fontFamily = DisplaySerifFamily,
                fontSize = 23.sp,
                letterSpacing = 2.sp,
                color = Bone,
                maxLines = 1,
            )
            if (currentStep.isNotBlank()) {
                // Paso en curso: qué está haciendo MUR en esta tool call.
                Text(
                    text = currentStep,
                    style = MaterialTheme.typography.labelSmall,
                    color = Copper,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            } else if (isWide) {
                Text(
                    text = stringResource(R.string.brand_sub),
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }

        // Status / PC sub-agents / API key pill + drawer toggle
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (activeSubAgentsCount > 0) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SurfaceGlass,
                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onOpenPc() }
                        .testTag("active_subagents_pill"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .alpha(pulseAlpha)
                                .clip(CircleShape)
                                .background(Aqua),
                        )
                        Text(
                            text = "PC · $activeSubAgentsCount",
                            style = MaterialTheme.typography.labelSmall,
                            color = Aqua,
                        )
                    }
                }
            }
            if (needsApiKey && !panelOpen) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Copper.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, Copper.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onSetupApiClick() }
                        .testTag("setup_api_key_pill"),
                ) {
                    Text(
                        text = "API Key",
                        style = MaterialTheme.typography.labelMedium,
                        color = CopperHot,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SurfaceGlass,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.testTag("status_pill"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .alpha(if (status == PresenceStatus.IDLE) 1f else pulseAlpha)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = status.labelEs,
                            style = MaterialTheme.typography.labelMedium,
                            color = Bone,
                        )
                    }
                }
            }

            IconButton(
                onClick = onTogglePanel,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("panel_toggle_button")
                    .clip(CircleShape)
                    .border(
                        width = 1.dp,
                        color = if (panelOpen) Copper else LineStrong,
                        shape = CircleShape,
                    )
                    .background(SurfaceGlass),
            ) {
                Icon(
                    imageVector = Icons.Filled.Menu,
                    contentDescription = stringResource(R.string.panel_toggle_desc),
                    tint = if (panelOpen) CopperHot else Bone,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
internal fun SubtitlesOverlay(
    text: String,
    interim: Boolean,
    tvMode: Boolean,
    isWide: Boolean,
    subtitleSizeScale: Float = 1.0f,
    accessibleCareMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = text.isNotBlank(),
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        val accentColor = if (interim) Aqua else Copper
        val effectiveScale = subtitleSizeScale.coerceIn(0.90f, 1.45f)
        val maxSubtitleLines = if (accessibleCareMode) 3 else 2
        val surfaceBg = if (accessibleCareMode) Color(0xEB091113) else Color(0xC2091113)
        if (tvMode) {
            val tvFontSize = ((if (isWide) 24f else 19f) * effectiveScale).sp
            val tvLineHeight = ((if (isWide) 30f else 25f) * effectiveScale).sp
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (accessibleCareMode) Color(0xEE091113) else Color(0xCC091113),
                border = BorderStroke(1.dp, accentColor.copy(alpha = if (accessibleCareMode) 0.72f else 0.45f)),
                modifier = Modifier
                    .widthIn(max = if (accessibleCareMode) 740.dp else 680.dp)
                    .testTag("subtitles_tv"),
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = tvFontSize,
                        lineHeight = tvLineHeight,
                        fontStyle = if (interim) FontStyle.Italic else FontStyle.Normal,
                    ),
                    color = if (interim) Bone.copy(alpha = 0.78f) else Bone,
                    textAlign = TextAlign.Center,
                    maxLines = maxSubtitleLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
                )
            }
        } else {
            val fontSize = ((if (isWide) 16f else 14f) * effectiveScale).sp
            val lineHeight = ((if (isWide) 22f else 19f) * effectiveScale).sp
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = surfaceBg,
                border = BorderStroke(1.dp, accentColor.copy(alpha = if (accessibleCareMode) 0.72f else 0.45f)),
                modifier = Modifier
                    .widthIn(max = if (isWide) 560.dp else if (accessibleCareMode) 390.dp else 360.dp)
                    .testTag("subtitles_overlay"),
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        fontStyle = if (interim) FontStyle.Italic else FontStyle.Normal,
                    ),
                    color = if (interim) Bone.copy(alpha = 0.82f) else Bone,
                    textAlign = TextAlign.Center,
                    maxLines = maxSubtitleLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}
