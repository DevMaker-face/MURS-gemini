package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.capabilities.memory.StorageCategory
import com.example.capabilities.memory.StorageCategoryUsage
import com.example.capabilities.memory.StoragePressureLevel
import com.example.capabilities.memory.StorageReport
import com.example.capabilities.models.ModelHealthRecord
import com.example.capabilities.models.ModelHealthStatus
import com.example.capabilities.networking.AuthorizedUserContact
import com.example.capabilities.networking.BoardReply
import com.example.capabilities.networking.BulletinKind
import com.example.capabilities.networking.CircleBulletinPost
import com.example.capabilities.networking.UserNetworkingState
import com.example.capabilities.networking.UserPrivateContactInfo
import com.example.capabilities.networking.UserPublicNetworkingProfile
import com.example.capabilities.swarm.SwarmInboxMessage
import com.example.capabilities.swarm.SwarmPeerStatus
import com.example.capabilities.swarm.SwarmPeerView
import com.example.capabilities.swarm.SwarmRemoteProvider
import com.example.capabilities.swarm.SwarmRuntimeState
import com.example.capabilities.swarm.SwarmTransportKind
import com.example.capabilities.updates.GitHubUpdateCheckState
import com.example.domain.AvatarPersona
import com.example.domain.BrainMode
import com.example.domain.CameraView
import com.example.domain.Emotion
import com.example.domain.GeminiApiConfig
import com.example.domain.PresenceStatus
import com.example.domain.VoiceOption
import com.example.ui.MemoryDocState
import com.example.ui.components.ControlPanel
import com.example.ui.components.MemoryTabContent
import com.example.ui.components.MurAccountSheet
import com.example.ui.components.NetworkingSheet
import com.example.ui.components.PanelTab
import com.example.ui.components.SwarmSheet
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.DisplaySerifFamily
import com.example.ui.theme.Ink
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.LineStrong
import com.example.ui.theme.MurTheme
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid
import com.example.ui.theme.StageTeal
import com.example.ui.theme.SurfaceGlass
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiScreenshotGeneratorTest {

    private val outputDir = File("../docs/images").apply { mkdirs() }
    private val mb = 1024L * 1024L
    private val now = 1_766_400_000_000L

    private fun renderInlineToPng(
        fileName: String,
        widthPx: Int = 1080,
        maxHeightPx: Int = 2700,
        content: @Composable () -> Unit,
    ) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val composeView = ComposeView(activity).apply {
            setContent {
                MurTheme {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(StageTeal, StageMid, Ink),
                                ),
                            )
                            .padding(vertical = 20.dp),
                    ) {
                        content()
                    }
                }
            }
        }
        val root = FrameLayout(activity).apply {
            addView(
                composeView,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        activity.setContentView(root)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST)
        val looper = shadowOf(Looper.getMainLooper())
        repeat(4) {
            looper.idleFor(24, TimeUnit.MILLISECONDS)
            root.measure(widthSpec, heightSpec)
            root.layout(0, 0, root.measuredWidth.coerceAtLeast(1), root.measuredHeight.coerceAtLeast(100))
        }
        looper.idleFor(24, TimeUnit.MILLISECONDS)
        root.measure(widthSpec, heightSpec)
        val finalW = root.measuredWidth.coerceAtLeast(1)
        val finalH = root.measuredHeight.coerceAtLeast(1)
        root.layout(0, 0, finalW, finalH)

        val bitmap = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        saveBitmap(bitmap, fileName)
        controller.pause().stop().destroy()
    }

    private fun renderDialogSheetToPng(
        fileName: String,
        widthPx: Int = 1080,
        heightPx: Int = 2745,
        content: @Composable () -> Unit,
    ) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val host = ComposeView(activity).apply {
            setContent {
                MurTheme {
                    Box(modifier = Modifier.fillMaxWidth().background(Ink)) {
                        content()
                    }
                }
            }
        }
        activity.setContentView(host)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
        val looper = shadowOf(Looper.getMainLooper())
        repeat(16) {
            looper.idleFor(100, TimeUnit.MILLISECONDS)
        }

        val views = getWindowManagerViews()
        val targetView = views.lastOrNull { it.isAttachedToWindow && it != host.rootView }
            ?: views.lastOrNull { it.isAttachedToWindow }
            ?: host
        repeat(12) {
            looper.idleFor(80, TimeUnit.MILLISECONDS)
            targetView.measure(widthSpec, heightSpec)
            targetView.layout(0, 0, widthPx, heightPx)
        }
        val fullBitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(fullBitmap)
        canvas.drawColor(android.graphics.Color.parseColor("#070C0E"))
        targetView.draw(canvas)

        val bg = fullBitmap.getPixel(20, 20)
        var topY = 0
        outer@ for (y in 0 until heightPx - 100 step 4) {
            for (x in 40 until widthPx - 40 step 16) {
                val p = fullBitmap.getPixel(x, y)
                if (kotlin.math.abs(android.graphics.Color.red(p) - android.graphics.Color.red(bg)) > 5 ||
                    kotlin.math.abs(android.graphics.Color.green(p) - android.graphics.Color.green(bg)) > 5 ||
                    kotlin.math.abs(android.graphics.Color.blue(p) - android.graphics.Color.blue(bg)) > 5
                ) {
                    topY = (y - 36).coerceAtLeast(0)
                    break@outer
                }
            }
        }
        val cropped = if (topY in 1 until heightPx - 200) {
            Bitmap.createBitmap(fullBitmap, 0, topY, widthPx, heightPx - topY).also { fullBitmap.recycle() }
        } else fullBitmap

        saveBitmap(cropped, fileName)
        controller.pause().stop().destroy()
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowManagerViews(): List<View> = runCatching {
        val wmgClass = Class.forName("android.view.WindowManagerGlobal")
        val instance = wmgClass.getMethod("getInstance").invoke(null)
        val field = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
        (field.get(instance) as List<View>).toList()
    }.getOrDefault(emptyList())

    private fun saveBitmap(bitmap: Bitmap, fileName: String) {
        val outFile = File(outputDir, fileName)
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
        }
        bitmap.recycle()
        assertTrue(
            "Screenshot debe existir y tener tamaño > 0: ${outFile.absolutePath}",
            outFile.exists() && outFile.length() > 1024L,
        )
    }

    @Test(timeout = 30_000L)
    fun captureStudioPanel() {
        renderInlineToPng("mur-studio-panel.png") {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Static mirror of TopBar layout without infinite transition loop
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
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
                            text = "MUR",
                            fontFamily = DisplaySerifFamily,
                            fontSize = 23.sp,
                            letterSpacing = 2.sp,
                            color = Bone,
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = SurfaceGlass,
                        border = BorderStroke(1.dp, LineStrong),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Aqua),
                            )
                            Text("En espera", style = MaterialTheme.typography.labelMedium, color = Bone)
                        }
                    }
                }
                ControlPanel(
                    visible = true,
                    maxPanelHeight = 980.dp,
                    initialTab = PanelTab.STUDIO,
                    status = PresenceStatus.IDLE,
                    inputText = "",
                    cameraView = CameraView.UPPER,
                    cameraZoom = 1.0f,
                    emotion = Emotion.HAPPY,
                    brainMode = BrainMode.GEMINI,
                    guardMode = "balanced",
                    voice = VoiceOption.GEMINI_AOEDE,
                    avatar = AvatarPersona.AVATURN,
                    availableToolsCount = 40,
                    onInputChange = {},
                    onMicClick = {},
                    onSendClick = {},
                    onSelectCamera = {},
                    onSelectEmotion = {},
                    onSelectBrainMode = {},
                    onSelectVoice = {},
                    onSelectAvatar = {},
                    onOpenBrowser = {},
                    onOpenInspector = {},
                    onToggleTvMode = {},
                    onReset = {},
                )
            }
        }
    }

    @Test(timeout = 30_000L)
    fun captureAppsHub() {
        renderInlineToPng("mur-apps-hub.png") {
            ControlPanel(
                visible = true,
                maxPanelHeight = 1150.dp,
                initialTab = PanelTab.APPS,
                status = PresenceStatus.IDLE,
                inputText = "",
                cameraView = CameraView.UPPER,
                emotion = Emotion.HAPPY,
                brainMode = BrainMode.GEMINI,
                guardMode = "balanced",
                voice = VoiceOption.GEMINI_AOEDE,
                avatar = AvatarPersona.AVATURN,
                availableToolsCount = 40,
                unreadNotificationsCount = 3,
                notificationAccessEnabled = true,
                pendingDocumentsCount = 2,
                swarmEnabled = true,
                swarmPeerCount = 2,
                networkingPendingCount = 1,
                handsEnabled = false,
                backgroundPresenceEnabled = true,
                sensorsEnabled = true,
                sensorsSubtitle = "Auto · mov.",
                githubUpdateAvailableVersion = "1.2.0",
                onInputChange = {},
                onMicClick = {},
                onSendClick = {},
                onSelectCamera = {},
                onSelectEmotion = {},
                onSelectBrainMode = {},
                onSelectVoice = {},
                onSelectAvatar = {},
                onOpenBrowser = {},
                onOpenInspector = {},
                onToggleTvMode = {},
                onReset = {},
            )
        }
    }

    @Test(timeout = 30_000L)
    fun captureModelAndSecurity() {
        renderInlineToPng("mur-model-security.png", maxHeightPx = 3200) {
            ControlPanel(
                visible = true,
                maxPanelHeight = 1400.dp,
                initialTab = PanelTab.MODEL,
                status = PresenceStatus.IDLE,
                inputText = "",
                cameraView = CameraView.UPPER,
                emotion = Emotion.NEUTRAL,
                brainMode = BrainMode.GEMINI,
                guardMode = "balanced",
                geminiConfig = GeminiApiConfig(selectedModel = "gemini-2.5-flash"),
                voice = VoiceOption.GEMINI_AOEDE,
                avatar = AvatarPersona.AVATURN,
                clusterHealth = listOf(
                    ModelHealthRecord(
                        key = "gemini:gemini-2.5-flash",
                        mode = BrainMode.GEMINI,
                        provider = "Gemini",
                        modelId = "gemini-2.5-flash",
                        status = ModelHealthStatus.HEALTHY,
                        latencyMs = 420L,
                        lastCheckedAtMs = now,
                    ),
                    ModelHealthRecord(
                        key = "openai:llama-3.3-70b",
                        mode = BrainMode.OPENAI_COMPATIBLE,
                        provider = "Groq",
                        modelId = "llama-3.3-70b",
                        status = ModelHealthStatus.DEGRADED,
                        latencyMs = 1840L,
                        lastCheckedAtMs = now,
                    ),
                ),
                onInputChange = {},
                onMicClick = {},
                onSendClick = {},
                onSelectCamera = {},
                onSelectEmotion = {},
                onSelectBrainMode = {},
                onSelectVoice = {},
                onSelectAvatar = {},
                onOpenBrowser = {},
                onOpenInspector = {},
                onToggleTvMode = {},
                onReset = {},
            )
        }
    }

    @Test(timeout = 30_000L)
    fun captureMemoryAndStorageCompaction() {
        renderInlineToPng("mur-memory-storage.png", maxHeightPx = 3600) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Ink2,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Estado de MUR · Memoria",
                        style = MaterialTheme.typography.headlineSmall,
                        color = Bone,
                    )
                    MemoryTabContent(
                        memoryLines = listOf(
                            "Reunión semanal los martes a las 10:00",
                            "Preferencia: respuestas breves en español",
                        ),
                        memoryDocs = listOf(
                            MemoryDocState(
                                kind = "soul",
                                title = "Quién es MUR",
                                fileName = "SOUL.md",
                                content = "# SOUL · Quién es MUR\n- Presencia digital expresiva con voz en español.",
                                rev = 1L,
                            ),
                            MemoryDocState(
                                kind = "user",
                                title = "Quién eres",
                                fileName = "USER.md",
                                content = "# USER · Quién eres\n- Ingeniero de software, horario 09:00–18:00.",
                                rev = 2L,
                            ),
                            MemoryDocState(
                                kind = "memory",
                                title = "Hechos y agenda",
                                fileName = "MEMORY.md",
                                content = "# MEMORY · Hechos y agenda\n- Reunión semanal los martes a las 10:00.\n- Archivo 2026-12-22: 14 tarea(s) completadas compactadas.",
                                rev = 3L,
                            ),
                        ),
                        onSave = { _, _ -> },
                        storageReport = StorageReport(
                            generatedAtMs = now,
                            appTotalBytes = 46 * mb,
                            categories = listOf(
                                StorageCategoryUsage(StorageCategory.AVATARS, 24 * mb, 3),
                                StorageCategoryUsage(StorageCategory.WORKSPACE, 11 * mb, 28),
                                StorageCategoryUsage(StorageCategory.CACHE, 6 * mb, 19),
                                StorageCategoryUsage(StorageCategory.DATA, 3 * mb, 16),
                                StorageCategoryUsage(StorageCategory.SWARM, 1 * mb, 6),
                                StorageCategoryUsage(StorageCategory.MEMORY, 28 * 1024L, 3),
                                StorageCategoryUsage(StorageCategory.SKILLS, 18 * 1024L, 4),
                            ),
                            deviceFreeBytes = 18_400 * mb,
                            deviceAllocatableBytes = 19_200 * mb,
                            deviceTotalBytes = 128_000 * mb,
                            pressure = StoragePressureLevel.MODERATE,
                            doneTasksCount = 22,
                            openTasksCount = 5,
                            programsCount = 12,
                            analyzedDocsCount = 8,
                            traitsCount = 19,
                            mailboxCount = 42,
                            processedMailboxCount = 34,
                            finishedSessionsCount = 9,
                            orphanTempFilesCount = 2,
                            memoryBytes = 28 * 1024L,
                            estimatedReclaimableBytes = 5_400 * 1024L,
                            lastCompactionAtMs = now - 3600_000L,
                            lastFreedBytes = 4_200 * 1024L,
                            lastCompactionSummary = "Compactar y resumir: liberados 4.1 MB (14 tareas resumidas, 18 msgs del buzón).",
                        ),
                        storageCompacting = false,
                        onCompactStorage = {},
                        maxHeight = 1400.dp,
                    )
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test(timeout = 30_000L)
    fun captureSentinelApprovalCard() {
        renderInlineToPng("mur-sentinel-approval.png") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = SurfaceGlass,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = "PERMISO REQUERIDO · SENSIBLE",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                            fontSize = 10.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "storage_compact — mode=aggressive (limpieza profunda de caché y temporales antiguos)",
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
                                shape = RoundedCornerShape(999.dp),
                                color = Ink2.copy(alpha = 0.7f),
                                border = BorderStroke(1.dp, Line),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Text("Denegar", style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, softWrap = false)
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Ink2.copy(alpha = 0.7f),
                                border = BorderStroke(1.dp, Line),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Text("Permitir una vez", style = MaterialTheme.typography.labelMedium, color = Bone, maxLines = 1, softWrap = false)
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Copper.copy(alpha = 0.28f),
                                border = BorderStroke(1.dp, Copper),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Text("Permitir siempre", style = MaterialTheme.typography.labelMedium, color = Bone, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test(timeout = 30_000L)
    fun captureSwarmSheet() {
        val swarmState = SwarmRuntimeState(
            enabled = true,
            running = true,
            listeningPort = 44219,
            discoveryLabel = "WiFi + Firebase",
            localName = "MUR-Estudio",
            localPeerId = "peer-local-01",
            localFingerprint = "A4:9F:3B:72:C1:E8:09:4D",
            remoteEnabled = true,
            remoteConnected = true,
            remoteProvider = SwarmRemoteProvider.FIREBASE,
            remoteStatus = "Firebase activo",
            peers = listOf(
                SwarmPeerView(
                    peerId = "peer-luna",
                    displayName = "Luna (Trabajo)",
                    fingerprint = "7B:21:D4:88:1A:FE:32:0C",
                    fingerprintShort = "7B21·D488",
                    status = SwarmPeerStatus.APPROVED,
                    online = true,
                    sas = "491 725",
                    lastHost = "192.168.1.42",
                    lastPort = 44220,
                    lastSeenAtMs = now - 15_000L,
                    blocked = false,
                    block = null,
                    transportKind = SwarmTransportKind.LAN,
                ),
                SwarmPeerView(
                    peerId = "peer-aria",
                    displayName = "Aria (Tablet)",
                    fingerprint = "C3:55:19:04:AB:7E:81:6F",
                    fingerprintShort = "C355·1904",
                    status = SwarmPeerStatus.PENDING,
                    online = true,
                    sas = "803 214",
                    lastHost = null,
                    lastPort = null,
                    lastSeenAtMs = now - 60_000L,
                    blocked = false,
                    block = null,
                    transportKind = SwarmTransportKind.REMOTE,
                ),
            ),
            inbox = listOf(
                SwarmInboxMessage(
                    id = "m1",
                    peerId = "peer-luna",
                    peerName = "Luna (Trabajo)",
                    text = "Coincidencia en Tablón: vacante Android Senior (remoto, Kotlin + Compose).",
                    receivedAtMs = now - 120_000L,
                    safetyLabel = "Tablón · Match",
                ),
                SwarmInboxMessage(
                    id = "m2",
                    peerId = "peer-aria",
                    peerName = "Aria (Tablet)",
                    text = "Solicitud de contacto profesional recibida para el proyecto de automatización.",
                    receivedAtMs = now - 240_000L,
                    safetyLabel = "Networking · Solicitud",
                ),
                SwarmInboxMessage(
                    id = "m3",
                    peerId = "peer-luna",
                    peerName = "Luna (Trabajo)",
                    text = "Sincronización completada sin novedades pendientes.",
                    receivedAtMs = now - 600_000L,
                    safetyLabel = "OK",
                ),
            ),
        )
        renderDialogSheetToPng("mur-swarm-sheet.png") {
            SwarmSheet(
                visible = true,
                state = swarmState,
                networkingPendingCount = 1,
                onDismiss = {},
                onToggleEnabled = {},
                onApprove = {},
                onRevoke = {},
                onForget = {},
                onBlock = { _, _, _ -> },
                onUnblock = {},
                onPing = {},
                onSend = { _, _ -> },
                onRenameLocal = {},
            )
        }
    }

    @Test(timeout = 30_000L)
    fun captureIdentityAndUpdatesSheet() {
        renderDialogSheetToPng("mur-identity-updates.png") {
            MurAccountSheet(
                visible = true,
                githubUpdateState = GitHubUpdateCheckState.UpdateAvailable(
                    currentVersion = "1.1.0",
                    latestVersion = "1.2.0",
                    repo = "DevMaker-face/MUR",
                    releaseUrl = "https://github.com/DevMaker-face/MUR/releases/tag/v1.2.0",
                    releaseTitle = "MUR v1.2.0",
                    releaseNotes = "Compactación inteligente de almacenamiento, Tablón del círculo y mejoras al compartir documentos.",
                    apkDownloadUrl = "https://github.com/DevMaker-face/MUR/releases/download/v1.2.0/MUR-1.2.0.apk",
                    publishedAt = "2026-12-22T12:00:00Z",
                    checkedAtMs = now,
                ),
                onDismiss = {},
            )
        }
    }

    @Test(timeout = 30_000L)
    fun captureNetworkingSheet() {
        val netState = UserNetworkingState(
            localPublicProfile = UserPublicNetworkingProfile(
                peerId = "peer-local-01",
                murName = "MUR-Estudio",
                publicDisplayName = "Carlos",
                headline = "Desarrollador Android · Kotlin & Compose",
                skills = listOf("Kotlin", "Jetpack Compose", "Firebase"),
                zoneOrCity = "Santiago / Remoto",
            ),
            peerProfiles = listOf(
                UserPublicNetworkingProfile(
                    peerId = "peer-luna",
                    murName = "Luna",
                    publicDisplayName = "Sofía",
                    headline = "Product Designer UX/UI",
                    servicesOffered = listOf("Diseño de apps", "Prototipos Figma"),
                    zoneOrCity = "Remoto",
                ),
            ),
            userContacts = listOf(
                AuthorizedUserContact(
                    id = "c1",
                    displayName = "Sofía Morales",
                    headline = "Product Designer UX/UI",
                    servicesOffered = listOf("Diseño móvil"),
                    zoneOrCity = "Remoto",
                    contact = UserPrivateContactInfo(email = "sofia@ejemplo.org"),
                    sourceMurName = "Luna",
                    reasonOrNeed = "Colaboración app Android",
                    addedAtMs = now - 86_400_000L,
                ),
            ),
            bulletinPosts = listOf(
                CircleBulletinPost(
                    id = "b1",
                    authorPeerId = "peer-local-01",
                    authorMurName = "MUR-Estudio",
                    authorPublicName = "Carlos",
                    kind = BulletinKind.SEEKING_WORK,
                    title = "Búsqueda Android Senior (remoto)",
                    summary = "Especialista en Kotlin, Jetpack Compose y arquitectura offline-first.",
                    tags = listOf("Android", "Kotlin", "Compose"),
                    zoneOrCity = "Remoto",
                    createdAtMs = now - 7_200_000L,
                ),
            ),
            boardReplies = listOf(
                BoardReply(
                    id = "r1",
                    postId = "b1",
                    fromPeerId = "peer-luna",
                    fromMurName = "Luna",
                    fromPublicName = "Sofía",
                    message = "En mi equipo buscan Android Senior remoto; puedo presentarte si autorizas.",
                    matchScore = 92,
                    receivedAtMs = now - 1_800_000L,
                ),
            ),
        )
        renderDialogSheetToPng("mur-networking-sheet.png") {
            NetworkingSheet(
                visible = true,
                state = netState,
                onlineMurPeersCount = 2,
                onSearchService = {},
                onRequestCandidateContact = { _, _ -> },
                onDeclineCandidate = { _, _, _ -> },
                onAuthorizeIncoming = {},
                onBeginDeclineIncoming = {},
                onFinalizeDeclineIncoming = { _, _ -> },
                onDismissRequest = {},
                onSavePublicProfile = { _, _ -> },
                onSavePrivateContact = {},
                onDeliverDeferredNow = {},
                onDismiss = {},
            )
        }
    }
}
