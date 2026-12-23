package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.avatar3d.availableAvatarPersonas
import com.example.capabilities.config.MurSelfCareEngine
import com.example.capabilities.config.PowerProfile
import com.example.capabilities.providers.ModelSlots
import com.example.capabilities.providers.ProviderDef
import com.example.domain.AvatarPersona
import com.example.domain.BrainMode
import com.example.domain.CameraView
import com.example.domain.Emotion
import com.example.domain.GeminiApiConfig
import com.example.domain.OpenAiApiConfig
import com.example.domain.PresenceStatus
import com.example.domain.VoiceOption
import com.example.ui.theme.Aqua
import com.example.ui.theme.AquaInk
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.CopperInk
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.LineStrong
import com.example.ui.theme.Muted
import com.example.ui.theme.SurfaceGlass
import kotlin.math.abs
import kotlin.math.roundToInt

enum class PanelTab(val id: String, val label: String, val icon: ImageVector) {
    STUDIO("studio", "Estudio", Icons.Filled.Tune),
    MODEL("model", "Modelo", Icons.Filled.Key),
    APPS("apps", "Apps", Icons.Filled.Apps),
}

@Composable
fun ControlPanel(
    visible: Boolean,
    isWideSideDrawer: Boolean = false,
    maxPanelHeight: Dp = 520.dp,
    initialTab: PanelTab = PanelTab.STUDIO,
    tabRequestSeq: Int = 0,
    status: PresenceStatus,
    inputText: String,
    cameraView: CameraView,
    cameraZoom: Float = 1.0f,
    emotion: Emotion,
    brainMode: BrainMode,
    guardMode: String = "balanced",
    geminiConfig: GeminiApiConfig = GeminiApiConfig(),
    geminiModelsLoading: Boolean = false,
    geminiModelsError: String? = null,
    openAiConfig: OpenAiApiConfig = OpenAiApiConfig(),
    openAiModelsLoading: Boolean = false,
    openAiModelsError: String? = null,
    voice: VoiceOption,
    avatar: AvatarPersona,
    availableToolsCount: Int = 0,
    lastToolsUsed: List<String> = emptyList(),
    unreadNotificationsCount: Int = 0,
    notificationAccessEnabled: Boolean = false,
    onInputChange: (String) -> Unit,
    onMicClick: () -> Unit,
    onSendClick: () -> Unit,
    onSelectCamera: (CameraView) -> Unit,
    onCameraZoomChange: (Float, Boolean) -> Unit = { _, _ -> },
    onSelectEmotion: (Emotion) -> Unit,
    onSelectBrainMode: (BrainMode) -> Unit,
    onSelectGuardMode: (String) -> Unit = {},
    onUpdateGeminiApiKey: (String) -> Unit = {},
    onFetchGeminiModels: () -> Unit = {},
    onSelectGeminiModel: (String) -> Unit = {},
    providers: List<ProviderDef> = emptyList(),
    modelSlots: ModelSlots = ModelSlots(),
    onSelectProvider: (ProviderDef) -> Unit = {},
    onUpdateOpenAiEndpoint: (String, String) -> Unit = { _, _ -> },
    onFetchOpenAiModels: () -> Unit = {},
    onSelectOpenAiModel: (String) -> Unit = {},
    clusterHealth: List<com.example.capabilities.models.ModelHealthRecord> = emptyList(),
    clusterProbing: Boolean = false,
    onProbeClusterHealth: () -> Unit = {},
    localLlmState: com.example.capabilities.local.LocalLlmState = com.example.capabilities.local.LocalLlmState(),
    onSelectLocalModel: (String) -> Unit = {},
    onDownloadLocalModel: (String) -> Unit = {},
    onCancelLocalModelDownload: () -> Unit = {},
    onImportLocalModel: () -> Unit = {},
    onLoadLocalModel: () -> Unit = {},
    onUnloadLocalModel: () -> Unit = {},
    onDeleteLocalModel: (String) -> Unit = {},
    onToggleLocalGpu: (Boolean) -> Unit = {},
    onToggleLocalAutoFallback: (Boolean) -> Unit = {},
    onSelectVoice: (VoiceOption) -> Unit,
    onPreviewVoice: () -> Unit = {},
    onSelectAvatar: (AvatarPersona) -> Unit,
    customAvatars: List<com.example.capabilities.avatars.CustomAvatar> = emptyList(),
    customAvatarId: String? = null,
    onSelectCustomAvatar: (String) -> Unit = {},
    onPickAvatarFile: () -> Unit = {},
    onRemoveCustomAvatar: () -> Unit = {},
    onOpenBrowser: () -> Unit,
    onOpenNotifications: () -> Unit = {},
    onOpenDocuments: () -> Unit = {},
    pendingDocumentsCount: Int = 0,
    onOpenInspector: () -> Unit,
    onOpenMcp: () -> Unit = {},
    mcpToolsCount: Int = 0,
    onOpenSwarm: () -> Unit = {},
    swarmEnabled: Boolean = false,
    swarmPeerCount: Int = 0,
    onOpenNetworking: () -> Unit = {},
    networkingPendingCount: Int = 0,
    onOpenHands: () -> Unit = {},
    handsEnabled: Boolean = false,
    onToggleTvMode: () -> Unit,
    onReset: () -> Unit,
    onOpenPc: () -> Unit = {},
    onOpenAccount: () -> Unit = {},
    hologramPinned: Boolean = false,
    onToggleHologram: () -> Unit = {},
    backgroundPresenceEnabled: Boolean = false,
    onToggleBackgroundPresence: () -> Unit = {},
    sensorsEnabled: Boolean = true,
    sensorsSubtitle: String = "Auto",
    onToggleStudioSensors: () -> Unit = {},
    githubUpdateAvailableVersion: String? = null,
    currentAppVersion: String = com.example.BuildConfig.VERSION_NAME,
    autonomousManagementEnabled: Boolean = true,
    accessibleCareMode: Boolean = false,
    powerProfile: String = "auto",
    effectivePowerProfile: String = "balanced",
    speechSpeedScale: Float = 1.0f,
    subtitleSizeScale: Float = 1.0f,
    resourceStatusText: String = "",
    onToggleAutonomousManagement: (Boolean) -> Unit = {},
    onToggleAccessibleCareMode: (Boolean) -> Unit = {},
    onSelectPowerProfile: (String) -> Unit = {},
    onSpeechSpeedChange: (Float) -> Unit = {},
    onSubtitleScaleChange: (Float) -> Unit = {},
    onOptimizeResourcesNow: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var activeTab by remember { mutableStateOf(initialTab) }
    LaunchedEffect(tabRequestSeq, initialTab) {
        if (tabRequestSeq > 0) activeTab = initialTab
    }

    val needsKeyDot = (brainMode == BrainMode.GEMINI && geminiConfig.apiKey.isBlank()) ||
        (brainMode == BrainMode.OPENAI_COMPATIBLE && openAiConfig.selectedModel.isBlank())

    AnimatedVisibility(
        visible = visible,
        enter = if (isWideSideDrawer) fadeIn() + slideInHorizontally { it / 2 } else fadeIn() + slideInVertically { it / 2 },
        exit = if (isWideSideDrawer) fadeOut() + slideOutHorizontally { it / 2 } else fadeOut() + slideOutVertically { it / 2 },
        modifier = modifier
            .navigationBarsPadding()
            .then(
                if (isWideSideDrawer) {
                    Modifier
                        .padding(top = 74.dp, bottom = 16.dp, end = 20.dp)
                        .width(388.dp)
                } else {
                    Modifier
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                },
            ),
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = SurfaceGlass,
            border = BorderStroke(1.dp, LineStrong),
            shadowElevation = 20.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxPanelHeight)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Subtle top copper hairline
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(64.dp)
                        .height(2.dp)
                        .background(
                            Brush.horizontalGradient(listOf(Color.Transparent, Copper, Color.Transparent)),
                        ),
                )

                // Always-visible sleek composer bar
                ComposerRow(
                    status = status,
                    inputText = inputText,
                    onInputChange = onInputChange,
                    onMicClick = onMicClick,
                    onSendClick = onSendClick,
                )

                // Clean 3-tab navigation bar (replaces 18+ competing pills)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Ink2.copy(alpha = 0.72f))
                        .border(1.dp, Line, RoundedCornerShape(14.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    PanelTab.entries.forEach { tab ->
                        val selected = tab == activeTab
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(if (selected) Copper.copy(alpha = 0.22f) else Color.Transparent)
                                .clickable { activeTab = tab }
                                .testTag("panel_tab_${tab.id}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = null,
                                    tint = if (selected) CopperHot else Muted,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) Bone else Muted,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                )
                                if (tab == PanelTab.MODEL && needsKeyDot) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(CopperHot),
                                    )
                                } else if (tab == PanelTab.APPS && (unreadNotificationsCount > 0 || githubUpdateAvailableVersion != null)) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(if (githubUpdateAvailableVersion != null) CopperHot else Aqua),
                                    )
                                }
                            }
                        }
                    }
                }

                // Scrollable active tab body
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (activeTab) {
                        PanelTab.STUDIO -> StudioTab(
                            cameraView = cameraView,
                            cameraZoom = cameraZoom,
                            emotion = emotion,
                            voice = voice,
                            avatar = avatar,
                            customAvatars = customAvatars,
                            customAvatarId = customAvatarId,
                            onSelectCamera = onSelectCamera,
                            onCameraZoomChange = onCameraZoomChange,
                            onSelectEmotion = onSelectEmotion,
                            onSelectVoice = onSelectVoice,
                            onPreviewVoice = onPreviewVoice,
                            onSelectAvatar = onSelectAvatar,
                            onSelectCustomAvatar = onSelectCustomAvatar,
                            onPickAvatarFile = onPickAvatarFile,
                            onRemoveCustomAvatar = onRemoveCustomAvatar,
                            onToggleTvMode = onToggleTvMode,
                            onReset = onReset,
                            autonomousManagementEnabled = autonomousManagementEnabled,
                            accessibleCareMode = accessibleCareMode,
                            powerProfile = powerProfile,
                            effectivePowerProfile = effectivePowerProfile,
                            speechSpeedScale = speechSpeedScale,
                            subtitleSizeScale = subtitleSizeScale,
                            resourceStatusText = resourceStatusText,
                            onToggleAutonomousManagement = onToggleAutonomousManagement,
                            onToggleAccessibleCareMode = onToggleAccessibleCareMode,
                            onSelectPowerProfile = onSelectPowerProfile,
                            onSpeechSpeedChange = onSpeechSpeedChange,
                            onSubtitleScaleChange = onSubtitleScaleChange,
                            onOptimizeResourcesNow = onOptimizeResourcesNow,
                        )

                        PanelTab.MODEL -> ModelConfigTab(
                            brainMode = brainMode,
                            guardMode = guardMode,
                            geminiConfig = geminiConfig,
                            geminiModelsLoading = geminiModelsLoading,
                            geminiModelsError = geminiModelsError,
                            openAiConfig = openAiConfig,
                            openAiModelsLoading = openAiModelsLoading,
                            openAiModelsError = openAiModelsError,
                            providers = providers,
                            modelSlots = modelSlots,
                            onSelectBrainMode = onSelectBrainMode,
                            onSelectGuardMode = onSelectGuardMode,
                            onUpdateGeminiApiKey = onUpdateGeminiApiKey,
                            onFetchGeminiModels = onFetchGeminiModels,
                            onSelectGeminiModel = onSelectGeminiModel,
                            onSelectProvider = onSelectProvider,
                            onUpdateOpenAiEndpoint = onUpdateOpenAiEndpoint,
                            onFetchOpenAiModels = onFetchOpenAiModels,
                            onSelectOpenAiModel = onSelectOpenAiModel,
                            clusterHealth = clusterHealth,
                            clusterProbing = clusterProbing,
                            onProbeClusterHealth = onProbeClusterHealth,
                            localLlmState = localLlmState,
                            onSelectLocalModel = onSelectLocalModel,
                            onDownloadLocalModel = onDownloadLocalModel,
                            onCancelLocalModelDownload = onCancelLocalModelDownload,
                            onImportLocalModel = onImportLocalModel,
                            onLoadLocalModel = onLoadLocalModel,
                            onUnloadLocalModel = onUnloadLocalModel,
                            onDeleteLocalModel = onDeleteLocalModel,
                            onToggleLocalGpu = onToggleLocalGpu,
                            onToggleLocalAutoFallback = onToggleLocalAutoFallback,
                        )

                        PanelTab.APPS -> AppsTab(
                            unreadNotificationsCount = unreadNotificationsCount,
                            notificationAccessEnabled = notificationAccessEnabled,
                            availableToolsCount = availableToolsCount,
                            lastToolsUsed = lastToolsUsed,
                            handsEnabled = handsEnabled,
                            mcpToolsCount = mcpToolsCount,
                            hologramPinned = hologramPinned,
                            onOpenBrowser = onOpenBrowser,
                            onOpenNotifications = onOpenNotifications,
                            onOpenDocuments = onOpenDocuments,
                            pendingDocumentsCount = pendingDocumentsCount,
                            onOpenInspector = onOpenInspector,
                            onOpenPc = onOpenPc,
                            onOpenHands = onOpenHands,
                            onOpenMcp = onOpenMcp,
                            onOpenSwarm = onOpenSwarm,
                            swarmEnabled = swarmEnabled,
                            swarmPeerCount = swarmPeerCount,
                            onOpenNetworking = onOpenNetworking,
                            networkingPendingCount = networkingPendingCount,
                            onToggleHologram = onToggleHologram,
                            onOpenAccount = onOpenAccount,
                            backgroundPresenceEnabled = backgroundPresenceEnabled,
                            onToggleBackgroundPresence = onToggleBackgroundPresence,
                            sensorsEnabled = sensorsEnabled,
                            sensorsSubtitle = sensorsSubtitle,
                            onToggleStudioSensors = onToggleStudioSensors,
                            githubUpdateAvailableVersion = githubUpdateAvailableVersion,
                            currentAppVersion = currentAppVersion,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerRow(
    status: PresenceStatus,
    inputText: String,
    onInputChange: (String) -> Unit,
    onMicClick: () -> Unit,
    onSendClick: () -> Unit,
) {
    val isListening = status == PresenceStatus.LISTENING
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(
            onClick = onMicClick,
            modifier = Modifier
                .size(48.dp)
                .testTag("panel_mic_button")
                .clip(CircleShape)
                .background(
                    if (isListening) Brush.radialGradient(listOf(Aqua, Aqua.copy(alpha = 0.72f)))
                    else Brush.radialGradient(listOf(CopperHot, Copper)),
                ),
        ) {
            Icon(
                imageVector = Icons.Filled.Mic,
                contentDescription = stringResource(R.string.mic_desc),
                tint = if (isListening) AquaInk else CopperInk,
                modifier = Modifier.size(22.dp),
            )
        }

        TextField(
            value = inputText,
            onValueChange = onInputChange,
            modifier = Modifier
                .weight(1f)
                .testTag("message_input"),
            placeholder = {
                Text(
                    text = stringResource(R.string.input_placeholder),
                    color = Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSendClick() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Ink2.copy(alpha = 0.65f),
                unfocusedContainerColor = Ink2.copy(alpha = 0.48f),
                focusedTextColor = Bone,
                unfocusedTextColor = Bone,
                cursorColor = CopperHot,
                focusedIndicatorColor = Copper,
                unfocusedIndicatorColor = Color.Transparent,
            ),
            shape = RoundedCornerShape(14.dp),
        )

        IconButton(
            onClick = onSendClick,
            modifier = Modifier
                .size(48.dp)
                .testTag("send_button")
                .clip(CircleShape)
                .border(1.dp, Copper.copy(alpha = 0.55f), CircleShape)
                .background(Copper.copy(alpha = 0.22f)),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = stringResource(R.string.btn_speak),
                tint = CopperHot,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun StudioTab(
    cameraView: CameraView,
    cameraZoom: Float,
    emotion: Emotion,
    voice: VoiceOption,
    avatar: AvatarPersona,
    customAvatars: List<com.example.capabilities.avatars.CustomAvatar>,
    customAvatarId: String?,
    onSelectCamera: (CameraView) -> Unit,
    onCameraZoomChange: (Float, Boolean) -> Unit,
    onSelectEmotion: (Emotion) -> Unit,
    onSelectVoice: (VoiceOption) -> Unit,
    onPreviewVoice: () -> Unit,
    onSelectAvatar: (AvatarPersona) -> Unit,
    onSelectCustomAvatar: (String) -> Unit,
    onPickAvatarFile: () -> Unit,
    onRemoveCustomAvatar: () -> Unit,
    onToggleTvMode: () -> Unit,
    onReset: () -> Unit,
    autonomousManagementEnabled: Boolean = true,
    accessibleCareMode: Boolean = false,
    powerProfile: String = "auto",
    effectivePowerProfile: String = "balanced",
    speechSpeedScale: Float = 1.0f,
    subtitleSizeScale: Float = 1.0f,
    resourceStatusText: String = "",
    onToggleAutonomousManagement: (Boolean) -> Unit = {},
    onToggleAccessibleCareMode: (Boolean) -> Unit = {},
    onSelectPowerProfile: (String) -> Unit = {},
    onSpeechSpeedChange: (Float) -> Unit = {},
    onSubtitleScaleChange: (Float) -> Unit = {},
    onOptimizeResourcesNow: () -> Unit = {},
) {
    val context = LocalContext.current
    val availableAvatars = remember(context) { availableAvatarPersonas(context) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1) Cámara: encuadre y distancia
        SettingsSection(
            title = "Cámara",
            subtitle = "Encuadre del avatar y distancia de cámara",
            icon = Icons.Filled.Videocam,
            accent = Aqua,
            testTag = "studio_section_camera",
        ) {
            // Camera framing segmented control
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, Line, RoundedCornerShape(12.dp))
                    .background(Ink2.copy(alpha = 0.72f))
                    .padding(3.dp),
            ) {
                CameraView.entries.forEach { view ->
                    val selected = view == cameraView
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) Copper.copy(alpha = 0.26f) else Color.Transparent)
                            .clickable { onSelectCamera(view) }
                            .testTag("view_${view.id}_button"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = view.labelEs,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) Bone else Muted,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }

            // Distance slider row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, Line, RoundedCornerShape(12.dp))
                    .background(Ink2.copy(alpha = 0.6f))
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { onCameraZoomChange((cameraZoom - 0.12f).coerceIn(0.55f, 1.75f), true) },
                    enabled = cameraZoom > 0.56f,
                    modifier = Modifier.testTag("camera_zoom_out_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ZoomOut,
                        contentDescription = stringResource(R.string.camera_zoom_out_desc),
                        tint = if (cameraZoom > 0.56f) Bone else Muted.copy(alpha = 0.4f),
                        modifier = Modifier.size(18.dp),
                    )
                }
                Slider(
                    value = cameraZoom,
                    onValueChange = { onCameraZoomChange(it, false) },
                    onValueChangeFinished = { onCameraZoomChange(cameraZoom, true) },
                    valueRange = 0.55f..1.75f,
                    colors = SliderDefaults.colors(
                        thumbColor = CopperHot,
                        activeTrackColor = Copper,
                        inactiveTrackColor = LineStrong,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("camera_zoom_slider"),
                )
                IconButton(
                    onClick = { onCameraZoomChange((cameraZoom + 0.12f).coerceIn(0.55f, 1.75f), true) },
                    enabled = cameraZoom < 1.74f,
                    modifier = Modifier.testTag("camera_zoom_in_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ZoomIn,
                        contentDescription = stringResource(R.string.camera_zoom_in_desc),
                        tint = if (cameraZoom < 1.74f) Bone else Muted.copy(alpha = 0.4f),
                        modifier = Modifier.size(18.dp),
                    )
                }
                val zoomPercent = (cameraZoom * 100f).roundToInt()
                val isModified = abs(cameraZoom - 1.0f) > 0.02f
                Text(
                    text = "$zoomPercent%",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isModified) CopperHot else Muted,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = isModified) { onCameraZoomChange(1.0f, true) }
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                        .testTag("camera_zoom_reset_button"),
                )
            }
        }

        // 2) Apariencia: avatar, ánimo, voz y avatares GLB propios
        SettingsSection(
            title = "Avatar, ánimo y voz",
            subtitle = "Elige tu avatar, emoción, voz y avatares GLB propios",
            icon = Icons.Filled.Face,
            accent = CopperHot,
            testTag = "studio_section_appearance",
        ) {
            // Balanced 2-column selector cards
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioDropdownCard(
                    label = stringResource(R.string.label_avatar),
                    value = avatar.id,
                    options = availableAvatars.map { it to it.labelEs },
                    onSelect = onSelectAvatar,
                    testTag = "avatar_selector",
                    modifier = Modifier.weight(1f),
                )
                StudioDropdownCard(
                    label = stringResource(R.string.label_mood),
                    value = emotion.labelEs,
                    options = Emotion.entries.map { it to it.labelEs },
                    onSelect = onSelectEmotion,
                    testTag = "mood_selector",
                    modifier = Modifier.weight(1f),
                )
            }

            // Voice selector + preview
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioDropdownCard(
                    label = stringResource(R.string.label_voice),
                    value = if (voice.isGeminiNative) "Gemini · ${voice.geminiVoiceName}"
                    else voice.labelEs.substringAfter("· ").substringBefore(" ("),
                    options = VoiceOption.entries.map { it to it.labelEs },
                    onSelect = onSelectVoice,
                    testTag = "voice_selector",
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onPreviewVoice,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, Line, RoundedCornerShape(12.dp))
                        .background(Ink2.copy(alpha = 0.72f))
                        .testTag("preview_voice_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = stringResource(R.string.preview_voice_desc),
                        tint = CopperHot,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Compact custom avatar strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Ink2.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onPickAvatarFile() }
                        .testTag("pick_avatar_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, tint = Aqua, modifier = Modifier.size(16.dp))
                        Text("Avatar GLB", style = MaterialTheme.typography.labelMedium, color = Aqua, fontSize = 12.sp)
                    }
                }
                customAvatars.forEach { custom ->
                    val selected = custom.id == customAvatarId
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) Copper.copy(alpha = 0.25f) else Ink2.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, if (selected) Copper else Line),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onSelectCustomAvatar(custom.id) }
                            .testTag("custom_avatar_${custom.id}"),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
                            Text(
                                text = "${custom.name} · ${(custom.coverage * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) Bone else Muted,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
                if (customAvatarId != null) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Ink2.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, Line),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onRemoveCustomAvatar() }
                            .testTag("remove_avatar_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = null, tint = Muted, modifier = Modifier.size(14.dp))
                            Text("Quitar", style = MaterialTheme.typography.labelMedium, color = Muted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // 3) Autogestión de recursos y Modo sencillo / Lectura fácil
        SettingsSection(
            title = stringResource(R.string.self_care_section_title),
            subtitle = stringResource(R.string.self_care_section_subtitle),
            icon = Icons.Filled.AutoAwesome,
            accent = Aqua,
            testTag = "studio_section_self_care",
        ) {
            if (resourceStatusText.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Aqua.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.42f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = resourceStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = Bone,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }

            SelfCareSwitchRow(
                title = stringResource(R.string.self_care_autonomous_title),
                subtitle = stringResource(R.string.self_care_autonomous_desc),
                checked = autonomousManagementEnabled,
                onCheckedChange = onToggleAutonomousManagement,
                testTag = "toggle_autonomous_management",
            )

            SelfCareSwitchRow(
                title = stringResource(R.string.self_care_easy_mode_title),
                subtitle = stringResource(R.string.self_care_easy_mode_desc),
                checked = accessibleCareMode,
                onCheckedChange = onToggleAccessibleCareMode,
                testTag = "toggle_accessible_care_mode",
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "${stringResource(R.string.self_care_power_label)} (${PowerProfile.fromId(effectivePowerProfile).labelEs})",
                    style = MaterialTheme.typography.labelMedium,
                    color = Bone,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, Line, RoundedCornerShape(12.dp))
                        .background(Ink2.copy(alpha = 0.72f))
                        .padding(3.dp),
                ) {
                    PowerProfile.entries.forEach { profile ->
                        val selected = profile.id == powerProfile
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (selected) Aqua.copy(alpha = 0.24f) else Color.Transparent)
                                .clickable { onSelectPowerProfile(profile.id) }
                                .testTag("power_profile_${profile.id}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (profile == PowerProfile.AUTO) "Auto" else profile.labelEs,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) Bone else Muted,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SelfCareStepperTile(
                    label = stringResource(R.string.self_care_voice_speed),
                    valueText = "${(speechSpeedScale * 100f).roundToInt()}%",
                    canDecrease = speechSpeedScale > MurSelfCareEngine.MIN_SPEECH_SPEED + 0.02f,
                    canIncrease = speechSpeedScale < (if (accessibleCareMode) MurSelfCareEngine.ACCESSIBLE_SPEECH_SPEED_CEILING else MurSelfCareEngine.MAX_SPEECH_SPEED) - 0.02f,
                    onDecrease = { onSpeechSpeedChange((speechSpeedScale - 0.05f).coerceIn(MurSelfCareEngine.MIN_SPEECH_SPEED, MurSelfCareEngine.MAX_SPEECH_SPEED)) },
                    onIncrease = { onSpeechSpeedChange((speechSpeedScale + 0.05f).coerceIn(MurSelfCareEngine.MIN_SPEECH_SPEED, MurSelfCareEngine.MAX_SPEECH_SPEED)) },
                    testTagPrefix = "speech_speed",
                    modifier = Modifier.weight(1f),
                )
                SelfCareStepperTile(
                    label = stringResource(R.string.self_care_subtitle_size),
                    valueText = "${(subtitleSizeScale * 100f).roundToInt()}%",
                    canDecrease = subtitleSizeScale > (if (accessibleCareMode) MurSelfCareEngine.ACCESSIBLE_SUBTITLE_SCALE_FLOOR else MurSelfCareEngine.MIN_SUBTITLE_SCALE) + 0.02f,
                    canIncrease = subtitleSizeScale < MurSelfCareEngine.MAX_SUBTITLE_SCALE - 0.02f,
                    onDecrease = { onSubtitleScaleChange((subtitleSizeScale - 0.08f).coerceIn(MurSelfCareEngine.MIN_SUBTITLE_SCALE, MurSelfCareEngine.MAX_SUBTITLE_SCALE)) },
                    onIncrease = { onSubtitleScaleChange((subtitleSizeScale + 0.08f).coerceIn(MurSelfCareEngine.MIN_SUBTITLE_SCALE, MurSelfCareEngine.MAX_SUBTITLE_SCALE)) },
                    testTagPrefix = "subtitle_scale",
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedButton(
                onClick = onOptimizeResourcesNow,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Aqua.copy(alpha = 0.55f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Aqua),
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("optimize_resources_button"),
            ) {
                Icon(Icons.Filled.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp), tint = Aqua)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.self_care_optimize_now), fontSize = 13.sp, maxLines = 1)
            }
        }

        // 4) Sesión: modo TV y reinicio
        SettingsSection(
            title = "Sesión",
            subtitle = "Modo TV y reinicio de la conversación",
            icon = Icons.Filled.Tv,
            accent = Aqua,
            testTag = "studio_section_session",
        ) {
            // Quiet secondary session actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onToggleTvMode,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("tv_mode_button"),
                ) {
                    Icon(Icons.Filled.Tv, contentDescription = null, modifier = Modifier.size(16.dp), tint = Copper)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_tv_mode), fontSize = 12.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = onReset,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Muted),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("reset_button"),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_reset), fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SelfCareSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, if (checked) Aqua.copy(alpha = 0.45f) else Line, RoundedCornerShape(12.dp))
            .background(Ink2.copy(alpha = 0.65f))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = Bone,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ink2,
                checkedTrackColor = Aqua,
                uncheckedThumbColor = Muted,
                uncheckedTrackColor = Ink2,
            ),
        )
    }
}

@Composable
private fun SelfCareStepperTile(
    label: String,
    valueText: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, Line, RoundedCornerShape(12.dp))
            .background(Ink2.copy(alpha = 0.65f))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(
                onClick = onDecrease,
                enabled = canDecrease,
                modifier = Modifier.testTag("${testTagPrefix}_dec"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Remove,
                    contentDescription = "Reducir $label",
                    tint = if (canDecrease) Bone else Muted.copy(alpha = 0.35f),
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = Bone,
                fontWeight = FontWeight.SemiBold,
            )
            IconButton(
                onClick = onIncrease,
                enabled = canIncrease,
                modifier = Modifier.testTag("${testTagPrefix}_inc"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = "Aumentar $label",
                    tint = if (canIncrease) Bone else Muted.copy(alpha = 0.35f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun AppsTab(
    unreadNotificationsCount: Int,
    notificationAccessEnabled: Boolean,
    availableToolsCount: Int,
    lastToolsUsed: List<String>,
    handsEnabled: Boolean,
    mcpToolsCount: Int,
    hologramPinned: Boolean,
    onOpenBrowser: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenDocuments: () -> Unit = {},
    pendingDocumentsCount: Int = 0,
    onOpenInspector: () -> Unit,
    onOpenPc: () -> Unit,
    onOpenHands: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenSwarm: () -> Unit = {},
    swarmEnabled: Boolean = false,
    swarmPeerCount: Int = 0,
    onOpenNetworking: () -> Unit = {},
    networkingPendingCount: Int = 0,
    onToggleHologram: () -> Unit,
    onOpenAccount: () -> Unit,
    backgroundPresenceEnabled: Boolean = false,
    onToggleBackgroundPresence: () -> Unit = {},
    sensorsEnabled: Boolean = true,
    sensorsSubtitle: String = "Auto",
    onToggleStudioSensors: () -> Unit = {},
    githubUpdateAvailableVersion: String? = null,
    currentAppVersion: String = com.example.BuildConfig.VERSION_NAME,
) {
    val webTiles = listOf(
        AppTileSpec(
            label = stringResource(R.string.btn_browser),
            subtitle = "Web",
            icon = Icons.Filled.Language,
            accent = CopperHot,
            active = false,
            testTag = "browser_button",
            onClick = onOpenBrowser,
        ),
        AppTileSpec(
            label = stringResource(R.string.btn_notif_bridge),
            subtitle = when {
                unreadNotificationsCount > 0 -> "$unreadNotificationsCount nuevos"
                notificationAccessEnabled -> "Activo"
                else -> "Permiso"
            },
            icon = Icons.Filled.NotificationsActive,
            accent = if (unreadNotificationsCount > 0 || notificationAccessEnabled) Aqua else CopperHot,
            active = unreadNotificationsCount > 0,
            testTag = "notifications_bridge_button",
            onClick = onOpenNotifications,
        ),
        AppTileSpec(
            label = stringResource(R.string.btn_documents),
            subtitle = if (pendingDocumentsCount > 0) "$pendingDocumentsCount pendiente" else "PDF · Office",
            icon = Icons.Filled.Description,
            accent = if (pendingDocumentsCount > 0) CopperHot else Aqua,
            active = pendingDocumentsCount > 0,
            testTag = "documents_button",
            onClick = onOpenDocuments,
        ),
    )

    val toolTiles = listOf(
        AppTileSpec(
            label = stringResource(R.string.btn_inspector),
            subtitle = when {
                lastToolsUsed.isNotEmpty() -> "${lastToolsUsed.size} usadas"
                availableToolsCount > 0 -> "$availableToolsCount tools"
                else -> "Mente"
            },
            icon = Icons.Filled.Analytics,
            accent = Aqua,
            active = lastToolsUsed.isNotEmpty(),
            testTag = "inspector_button",
            onClick = onOpenInspector,
        ),
        AppTileSpec(
            label = "PC",
            subtitle = "Archivos",
            icon = Icons.Filled.Laptop,
            accent = Aqua,
            active = false,
            testTag = "pc_button",
            onClick = onOpenPc,
        ),
        AppTileSpec(
            label = stringResource(R.string.btn_hands),
            subtitle = if (handsEnabled) "Activas" else "Apagado",
            icon = Icons.Filled.TouchApp,
            accent = if (handsEnabled) Aqua else Muted,
            active = handsEnabled,
            testTag = "hands_button",
            onClick = onOpenHands,
        ),
        AppTileSpec(
            label = "MCP",
            subtitle = if (mcpToolsCount > 0) "$mcpToolsCount tools" else "Remoto",
            icon = Icons.Filled.Hub,
            accent = if (mcpToolsCount > 0) Aqua else Muted,
            active = mcpToolsCount > 0,
            testTag = "mcp_button",
            onClick = onOpenMcp,
        ),
        AppTileSpec(
            label = "Enjambre",
            subtitle = when {
                swarmEnabled && swarmPeerCount > 0 -> "$swarmPeerCount pares"
                swarmEnabled -> "Buscando"
                else -> "Apagado"
            },
            icon = Icons.Filled.Sensors,
            accent = if (swarmEnabled) Aqua else Muted,
            active = swarmEnabled,
            testTag = "swarm_button",
            onClick = onOpenSwarm,
        ),
        AppTileSpec(
            label = stringResource(R.string.btn_networking),
            subtitle = if (networkingPendingCount > 0) "$networkingPendingCount pendiente" else "Círculo",
            icon = Icons.Filled.Groups,
            accent = if (networkingPendingCount > 0) CopperHot else Aqua,
            active = networkingPendingCount > 0,
            testTag = "networking_button",
            onClick = onOpenNetworking,
        ),
    )

    val presenceTiles = listOf(
        AppTileSpec(
            label = "Holo",
            subtitle = if (hologramPinned) "Fijado" else "Auto",
            icon = Icons.Filled.BlurOn,
            accent = if (hologramPinned) Aqua else Muted,
            active = hologramPinned,
            testTag = "hologram_button",
            onClick = onToggleHologram,
        ),
        AppTileSpec(
            label = "MUR",
            subtitle = if (githubUpdateAvailableVersion != null) {
                "Nueva v$githubUpdateAvailableVersion"
            } else {
                "v$currentAppVersion"
            },
            icon = if (githubUpdateAvailableVersion != null) Icons.Filled.SystemUpdate else Icons.Filled.AccountCircle,
            accent = CopperHot,
            active = githubUpdateAvailableVersion != null,
            testTag = "account_button",
            onClick = onOpenAccount,
        ),
        AppTileSpec(
            label = stringResource(R.string.btn_background_presence),
            subtitle = if (backgroundPresenceEnabled) "Bajo cons." else "Pausado",
            icon = Icons.Filled.Waves,
            accent = if (backgroundPresenceEnabled) Aqua else Muted,
            active = backgroundPresenceEnabled,
            testTag = "background_presence_button",
            onClick = onToggleBackgroundPresence,
        ),
        AppTileSpec(
            label = stringResource(R.string.btn_studio_sensors),
            subtitle = if (sensorsEnabled) sensorsSubtitle else "Pausa",
            icon = Icons.Filled.Sensors,
            accent = if (sensorsEnabled) Aqua else Muted,
            active = sensorsEnabled,
            testTag = "studio_sensors_button",
            onClick = onToggleStudioSensors,
        ),
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (githubUpdateAvailableVersion != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = CopperHot.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, CopperHot),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenAccount)
                    .testTag("apps_github_update_banner"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.SystemUpdate,
                        contentDescription = null,
                        tint = CopperHot,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Nueva versión v$githubUpdateAvailableVersion en GitHub",
                            style = MaterialTheme.typography.labelLarge,
                            color = Bone,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Toca para ver novedades y descargar (actual: v$currentAppVersion)",
                            style = MaterialTheme.typography.labelSmall,
                            color = CopperHot,
                        )
                    }
                }
            }
        }
        SettingsSection(
            title = "Red y avisos",
            subtitle = "Navegador web y notificaciones entrantes",
            icon = Icons.Filled.Language,
            accent = CopperHot,
            testTag = "apps_section_web",
        ) {
            AppTileGrid(webTiles)
        }
        SettingsSection(
            title = "Herramientas y dispositivos",
            subtitle = "Inspector, PC, manos, servidores MCP y Enjambre",
            icon = Icons.Filled.Extension,
            accent = Aqua,
            testTag = "apps_section_tools",
        ) {
            AppTileGrid(toolTiles)
        }
        SettingsSection(
            title = "Presencia y perfil",
            subtitle = "Holo, cuenta, segundo plano y sensores",
            icon = Icons.Filled.Person,
            accent = Aqua,
            testTag = "apps_section_presence",
        ) {
            AppTileGrid(presenceTiles)
        }
    }
}

@Composable
private fun AppTileGrid(tiles: List<AppTileSpec>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pair.forEach { tile ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (tile.active) tile.accent.copy(alpha = 0.14f) else Ink2.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, if (tile.active) tile.accent.copy(alpha = 0.6f) else Line),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 58.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(onClick = tile.onClick)
                            .testTag(tile.testTag),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(tile.accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = tile.icon,
                                    contentDescription = null,
                                    tint = tile.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tile.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Bone,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = tile.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class AppTileSpec(
    val label: String,
    val subtitle: String,
    val icon: ImageVector,
    val accent: Color,
    val active: Boolean,
    val testTag: String,
    val onClick: () -> Unit,
)

@Composable
private fun <T> StudioDropdownCard(
    label: String,
    value: String,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, Line, RoundedCornerShape(12.dp))
                .background(Ink2.copy(alpha = 0.72f))
                .clickable { expanded = true }
                .padding(horizontal = 12.dp)
                .testTag(testTag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                    fontSize = 9.sp,
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelMedium,
                    color = Bone,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = label,
                tint = Muted,
                modifier = Modifier.size(18.dp),
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = Ink2,
        ) {
            options.forEach { (option, text) ->
                DropdownMenuItem(
                    text = { Text(text, color = Bone, style = MaterialTheme.typography.bodyMedium) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}
