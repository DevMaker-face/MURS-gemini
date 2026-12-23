package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.capabilities.background.Proactivity
import com.example.capabilities.background.Routine
import com.example.capabilities.config.SelfCareAction
import com.example.capabilities.config.SelfCareActionKind
import com.example.capabilities.sensors.SensorKind
import com.example.capabilities.sensors.StudioAwarenessFormatter
import com.example.capabilities.sensors.StudioEnvironmentSnapshot
import com.example.capabilities.vision.CameraAttentionPolicy
import com.example.capabilities.vision.CameraLensPreference
import com.example.capabilities.vision.VisualAwarenessState
import com.example.domain.BodyPose
import com.example.domain.Emotion
import com.example.domain.LearnedPose
import com.example.domain.LearnedUserTrait
import com.example.domain.MoodState
import com.example.domain.MurSkill
import com.example.domain.MurTask
import com.example.domain.NotificationRulePolicy
import com.example.domain.NotificationSenderRule
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Danger
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import com.example.capabilities.memory.CompactionMode
import com.example.capabilities.memory.StoragePressureLevel
import com.example.capabilities.memory.StorageReport
import com.example.ui.MemoryDocState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InspectorSheet(
    visible: Boolean,
    emotion: Emotion,
    moodState: MoodState,
    lastModelUsed: String,
    lastToolsUsed: List<String>,
    availableTools: List<String> = emptyList(),
    tasks: List<MurTask>,
    memoryLines: List<String>,
    skills: List<MurSkill>,
    customTools: List<com.example.capabilities.tools.CustomToolSpec> = emptyList(),
    poses: List<LearnedPose> = emptyList(),
    learnedTraits: List<LearnedUserTrait> = emptyList(),
    notificationRules: List<NotificationSenderRule> = emptyList(),
    activePose: BodyPose? = null,
    onToggleTask: (String) -> Unit,
    onSelectPose: (String) -> Unit = {},
    onClearPose: () -> Unit = {},
    onDeleteTrait: (String) -> Unit = {},
    onDeleteNotificationRule: (String) -> Unit = {},
    onDeleteCustomTool: (String) -> Unit = {},
    memoryDocs: List<MemoryDocState> = emptyList(),
    routines: List<Routine> = emptyList(),
    pendingRoutineDeliveries: Int = 0,
    quietHoursStart: String = "22:00",
    quietHoursEnd: String = "08:00",
    proactiveLevel: String = "default",
    onSaveMemoryDoc: (String, String) -> Unit = { _, _ -> },
    onCreateRoutine: (String, String, String) -> Unit = { _, _, _ -> },
    onToggleRoutine: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteRoutine: (String) -> Unit = {},
    onSetQuietHours: (String, String) -> Unit = { _, _ -> },
    onSetProactiveLevel: (String) -> Unit = {},
    studioEnvironment: StudioEnvironmentSnapshot = StudioEnvironmentSnapshot(),
    onToggleBackgroundPresence: () -> Unit = {},
    onToggleStudioSensors: () -> Unit = {},
    onRequestHeartRatePermission: () -> Unit = {},
    onMeasureHeartRate: () -> Unit = {},
    visualAwareness: VisualAwarenessState = VisualAwarenessState(),
    onToggleCameraAwareness: (Boolean) -> Unit = {},
    onSelectCameraInterval: (Int) -> Unit = {},
    onSelectCameraGazeSeconds: (Int) -> Unit = {},
    onSelectCameraLens: (CameraLensPreference) -> Unit = {},
    onLookWithCameraNow: () -> Unit = {},
    storageReport: StorageReport? = null,
    storageCompacting: Boolean = false,
    onCompactStorage: (CompactionMode) -> Unit = {},
    resourceStatusText: String = "",
    selfCareHighlights: List<String> = emptyList(),
    selfCareActions: List<SelfCareAction> = emptyList(),
    onRunSelfCareAction: (SelfCareActionKind) -> Unit = {},
    onOptimizeResourcesNow: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf(
        stringResource(R.string.tab_mood),
        stringResource(R.string.tab_tasks),
        stringResource(R.string.tab_memory),
        stringResource(R.string.tab_routines),
        stringResource(R.string.tab_learning),
        stringResource(R.string.tab_skills),
        stringResource(R.string.tab_poses),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Ink2,
        contentColor = Bone,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.inspector_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = Bone,
                    )
                    Text(
                        text = "Estado actual: ${emotion.labelEs} · ${(moodState.intensidad * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CopperHot,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_inspector_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Cerrar",
                        tint = Muted,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            PrimaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.Transparent,
                contentColor = Bone,
            ) {
                tabs.forEachIndexed { idx, title ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = {
                            Text(
                                text = title,
                                color = if (selectedTab == idx) CopperHot else Muted,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            when (selectedTab) {
                0 -> MoodTabContent(
                    moodState = moodState,
                    lastModelUsed = lastModelUsed,
                    lastToolsUsed = lastToolsUsed,
                    availableTools = availableTools,
                    studioEnvironment = studioEnvironment,
                    onToggleBackgroundPresence = onToggleBackgroundPresence,
                    onToggleStudioSensors = onToggleStudioSensors,
                    onRequestHeartRatePermission = onRequestHeartRatePermission,
                    onMeasureHeartRate = onMeasureHeartRate,
                    visualAwareness = visualAwareness,
                    onToggleCameraAwareness = onToggleCameraAwareness,
                    onSelectCameraInterval = onSelectCameraInterval,
                    onSelectCameraGazeSeconds = onSelectCameraGazeSeconds,
                    onSelectCameraLens = onSelectCameraLens,
                    onLookWithCameraNow = onLookWithCameraNow,
                    resourceStatusText = resourceStatusText,
                    selfCareHighlights = selfCareHighlights,
                    selfCareActions = selfCareActions,
                    onRunSelfCareAction = onRunSelfCareAction,
                    onOptimizeResourcesNow = onOptimizeResourcesNow,
                )
                1 -> TasksTabContent(tasks, onToggleTask)
                2 -> MemoryTabContent(
                    memoryLines = memoryLines,
                    memoryDocs = memoryDocs,
                    onSave = onSaveMemoryDoc,
                    storageReport = storageReport,
                    storageCompacting = storageCompacting,
                    onCompactStorage = onCompactStorage,
                )
                3 -> RoutinesTabContent(
                    routines = routines,
                    pendingDeliveries = pendingRoutineDeliveries,
                    quietHoursStart = quietHoursStart,
                    quietHoursEnd = quietHoursEnd,
                    proactiveLevel = proactiveLevel,
                    onCreate = onCreateRoutine,
                    onToggle = onToggleRoutine,
                    onDelete = onDeleteRoutine,
                    onSetQuietHours = onSetQuietHours,
                    onSetProactiveLevel = onSetProactiveLevel,
                )
                4 -> LearningTabContent(learnedTraits, notificationRules, onDeleteTrait, onDeleteNotificationRule)
                5 -> SkillsTabContent(skills, customTools, onDeleteCustomTool)
                6 -> PosesTabContent(poses, activePose, onSelectPose, onClearPose)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoodTabContent(
    moodState: MoodState,
    lastModelUsed: String,
    lastToolsUsed: List<String>,
    availableTools: List<String>,
    studioEnvironment: StudioEnvironmentSnapshot,
    onToggleBackgroundPresence: () -> Unit,
    onToggleStudioSensors: () -> Unit,
    onRequestHeartRatePermission: () -> Unit,
    onMeasureHeartRate: () -> Unit,
    visualAwareness: VisualAwarenessState,
    onToggleCameraAwareness: (Boolean) -> Unit,
    onSelectCameraInterval: (Int) -> Unit,
    onSelectCameraGazeSeconds: (Int) -> Unit,
    onSelectCameraLens: (CameraLensPreference) -> Unit,
    onLookWithCameraNow: () -> Unit,
    resourceStatusText: String,
    selfCareHighlights: List<String>,
    selfCareActions: List<SelfCareAction>,
    onRunSelfCareAction: (SelfCareActionKind) -> Unit,
    onOptimizeResourcesNow: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.heightIn(max = 380.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            MoodGauge(
                label = "Valencia (ánimo)",
                valueText = String.format("%+.2f", moodState.valencia),
                progress = ((moodState.valencia + 1f) * 0.5f).coerceIn(0f, 1f),
                color = if (moodState.valencia >= 0f) Aqua else Danger,
            )
            Spacer(Modifier.height(10.dp))
            MoodGauge(
                label = "Energía",
                valueText = "${(moodState.energia * 100).roundToInt()}%",
                progress = moodState.energia.coerceIn(0f, 1f),
                color = CopperHot,
            )
            Spacer(Modifier.height(10.dp))
            MoodGauge(
                label = "Tensión",
                valueText = "${(moodState.tension * 100).roundToInt()}%",
                progress = moodState.tension.coerceIn(0f, 1f),
                color = Danger,
            )
            Spacer(Modifier.height(10.dp))
            MoodGauge(
                label = "Vínculo",
                valueText = "${(moodState.vinculo * 100).roundToInt()}%",
                progress = moodState.vinculo.coerceIn(0f, 1f),
                color = Copper,
            )
        }

        if (resourceStatusText.isNotBlank() || selfCareHighlights.isNotEmpty() || selfCareActions.isNotEmpty()) {
            item {
                SelfCareAndResourceCard(
                    statusText = resourceStatusText,
                    highlights = selfCareHighlights,
                    actions = selfCareActions,
                    onRunAction = onRunSelfCareAction,
                    onOptimizeNow = onOptimizeResourcesNow,
                )
            }
        }

        item {
            StudioSensorsCard(
                snapshot = studioEnvironment,
                onToggleBackgroundPresence = onToggleBackgroundPresence,
                onToggleStudioSensors = onToggleStudioSensors,
                onRequestHeartRatePermission = onRequestHeartRatePermission,
                onMeasureHeartRate = onMeasureHeartRate,
            )
        }

        item {
            VisualAwarenessCard(
                state = visualAwareness,
                onToggleEnabled = onToggleCameraAwareness,
                onSelectInterval = onSelectCameraInterval,
                onSelectGazeSeconds = onSelectCameraGazeSeconds,
                onSelectLens = onSelectCameraLens,
                onLookNow = onLookWithCameraNow,
            )
        }

        if (moodState.motivo.isNotBlank() || lastModelUsed.isNotBlank() || lastToolsUsed.isNotEmpty() || availableTools.isNotEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (moodState.motivo.isNotBlank()) {
                            Text("Motivo: ${moodState.motivo}", style = MaterialTheme.typography.bodyMedium, color = Bone)
                        }
                        if (lastModelUsed.isNotBlank()) {
                            Text("Motor: $lastModelUsed", style = MaterialTheme.typography.labelMedium, color = Aqua)
                        }
                        if (lastToolsUsed.isNotEmpty()) {
                            Text(
                                "Ejecutadas en el último turno: ${lastToolsUsed.joinToString(", ")}",
                                style = MaterialTheme.typography.labelMedium,
                                color = CopperHot,
                            )
                        }
                        if (availableTools.isNotEmpty()) {
                            Text(
                                "Herramientas activas (${availableTools.size}):",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                availableTools.forEach { toolName ->
                                    val used = toolName in lastToolsUsed
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (used) Aqua.copy(alpha = 0.16f) else Ink2,
                                        border = BorderStroke(1.dp, if (used) Aqua else Line),
                                    ) {
                                        Text(
                                            text = toolName,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (used) Aqua else Muted,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(2.dp))
        }

        items(moodState.historial.reversed().take(6)) { snap ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.Transparent,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${snap.visible} (propuesta: ${snap.emocionPropuesta.ifBlank { "auto" }})",
                            style = MaterialTheme.typography.labelMedium,
                            color = Bone,
                        )
                        if (snap.senales.isNotEmpty()) {
                            Text(
                                text = snap.senales.joinToString(", "),
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                    }
                    Text(
                        text = String.format("v%+.2f", snap.valencia),
                        style = MaterialTheme.typography.labelMedium,
                        color = Aqua,
                    )
                }
            }
        }
    }
}

@Composable
private fun MoodGauge(
    label: String,
    valueText: String,
    progress: Float,
    color: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = Bone, fontWeight = FontWeight.Medium)
        }
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().height(6.dp),
            color = color,
            trackColor = Line,
        )
    }
}

@Composable
private fun TasksTabContent(
    tasks: List<MurTask>,
    onToggleTask: (String) -> Unit,
) {
    if (tasks.isEmpty()) {
        Text(
            text = "Aún no hay tareas registradas. Pídele a MUR que anote o cree una tarea.",
            style = MaterialTheme.typography.bodyMedium,
            color = Muted,
        )
        return
    }
    LazyColumn(
        modifier = Modifier.heightIn(max = 380.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(tasks.reversed(), key = { it.id }) { task ->
            val done = task.status == "done"
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleTask(task.id) },
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                        contentDescription = task.status,
                        tint = if (done) Aqua else Copper,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(task.title, style = MaterialTheme.typography.bodyMedium, color = Bone)
                        if (task.description.isNotBlank()) {
                            Text(task.description, style = MaterialTheme.typography.labelSmall, color = Muted)
                        }
                    }
                    Text(task.status.uppercase(), style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoryTabContent(
    memoryLines: List<String>,
    memoryDocs: List<MemoryDocState>,
    onSave: (String, String) -> Unit,
    storageReport: StorageReport? = null,
    storageCompacting: Boolean = false,
    onCompactStorage: (CompactionMode) -> Unit = {},
    maxHeight: androidx.compose.ui.unit.Dp = 560.dp,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StorageCompactionPanel(
            report = storageReport,
            compacting = storageCompacting,
            onCompact = onCompactStorage,
        )

        // Respaldo: si aún no hay documentos vivos, se muestra la memoria por líneas.
        if (memoryDocs.isEmpty()) {
            if (memoryLines.isEmpty()) {
                Text(
                    text = "La memoria persistente está vacía por ahora.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Muted,
                )
                return@Column
            }
            memoryLines.reversed().forEach { line ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Bone,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            return@Column
        }

        var selectedKind by remember { mutableStateOf(memoryDocs.first().kind) }
        val current = memoryDocs.firstOrNull { it.kind == selectedKind } ?: memoryDocs.first()
        var draft by remember(current.kind, current.content) { mutableStateOf(current.content) }
        val dirty = draft.trim() != current.content.trim()

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            memoryDocs.forEach { doc ->
                val selected = doc.kind == current.kind
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (selected) Copper.copy(alpha = 0.25f) else StageMid,
                    border = BorderStroke(1.dp, if (selected) CopperHot else Line),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable { selectedKind = doc.kind }
                        .testTag("memory_doc_chip_${doc.kind.lowercase()}"),
                ) {
                    Text(
                        text = doc.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) Bone else Muted,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
            }
        }

        Text(
            text = "${current.fileName} · se guarda como texto vivo que MUR lee y recuerda",
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
        )

        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 180.dp)
                .testTag("memory_doc_input"),
            colors = inspectorFieldColors(),
            maxLines = 12,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onSave(current.kind, draft) },
                enabled = dirty,
                colors = ButtonDefaults.buttonColors(containerColor = Copper, contentColor = Bone),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("memory_doc_save_button"),
            ) {
                Text(if (dirty) "Guardar cambios" else "Guardado")
            }
            OutlinedButton(
                onClick = { draft = current.content },
                enabled = dirty,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Descartar")
            }
        }

        Text(
            text = "No guardes contraseñas ni claves: los documentos rechazan credenciales.",
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageCompactionPanel(
    report: StorageReport?,
    compacting: Boolean,
    onCompact: (CompactionMode) -> Unit,
) {
    val badgeColor = when (report?.pressure) {
        StoragePressureLevel.CRITICAL -> Danger
        StoragePressureLevel.HIGH -> CopperHot
        StoragePressureLevel.MODERATE -> Copper
        else -> Aqua
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StageMid,
        border = BorderStroke(1.dp, if (report?.pressure == StoragePressureLevel.HIGH || report?.pressure == StoragePressureLevel.CRITICAL) badgeColor.copy(alpha = 0.7f) else Line),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("storage_compaction_panel"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Storage,
                        contentDescription = null,
                        tint = Aqua,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Almacenamiento y compactación",
                        style = MaterialTheme.typography.titleSmall,
                        color = Bone,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (report != null) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = badgeColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.6f)),
                    ) {
                        Text(
                            text = report.pressure.labelEs,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (report == null) {
                Text(
                    text = "Calculando uso de almacenamiento…",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            } else {
                val ratio = if (report.deviceTotalBytes > 0L) {
                    ((report.deviceTotalBytes - report.effectiveFreeBytes).toFloat() / report.deviceTotalBytes.toFloat()).coerceIn(0f, 1f)
                } else 0f
                Text(
                    text = buildString {
                        append("MUR ocupa ${StorageReport.formatBytes(report.appTotalBytes)}")
                        if (report.effectiveFreeBytes > 0L) {
                            append(" · Libre/asignable: ${StorageReport.formatBytes(report.effectiveFreeBytes)}")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Bone,
                )
                if (report.deviceTotalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { ratio },
                        color = badgeColor,
                        trackColor = Line,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    report.categories.filter { it.bytes > 0L }.forEach { usage ->
                        val protectedTag = if (usage.category.protected) " 🔒" else ""
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Ink2,
                            border = BorderStroke(1.dp, Line),
                        ) {
                            Text(
                                text = "${usage.category.labelEs}: ${StorageReport.formatBytes(usage.bytes)}$protectedTag",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                Text(
                    text = "Protege SOUL.md, USER.md, reglas, enjambre, avatares y tareas abiertas. " +
                        "Compactable: ~${StorageReport.formatBytes(report.estimatedReclaimableBytes)} " +
                        "(${report.doneTasksCount} tareas cerradas, ${report.processedMailboxCount} msgs procesados).",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
                if (report.lastCompactionSummary.isNotBlank()) {
                    Text(
                        text = "Última: ${report.lastCompactionSummary}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Aqua,
                    )
                }
            }

            if (compacting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        color = Aqua,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Compactando y resumiendo registros…",
                        style = MaterialTheme.typography.bodySmall,
                        color = Aqua,
                    )
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onCompact(CompactionMode.COMPACT_SUMMARIZE) },
                        colors = ButtonDefaults.buttonColors(containerColor = Copper, contentColor = Bone),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("storage_compact_summarize_button"),
                    ) {
                        Icon(Icons.Filled.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Compactar y resumir", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onCompact(CompactionMode.AGGRESSIVE) },
                        border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.65f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CopperHot),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("storage_compact_aggressive_button"),
                    ) {
                        Text("Limpieza profunda", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoutinesTabContent(
    routines: List<Routine>,
    pendingDeliveries: Int,
    quietHoursStart: String,
    quietHoursEnd: String,
    proactiveLevel: String,
    onCreate: (String, String, String) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onSetQuietHours: (String, String) -> Unit,
    onSetProactiveLevel: (String) -> Unit,
) {
    var showForm by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var cadence by remember { mutableStateOf("daily 08:00") }
    var instruction by remember { mutableStateOf("") }
    var quietStart by remember(quietHoursStart) { mutableStateOf(quietHoursStart) }
    var quietEnd by remember(quietHoursEnd) { mutableStateOf(quietHoursEnd) }
    val quietDirty = quietStart.trim() != quietHoursStart || quietEnd.trim() != quietHoursEnd

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = if (routines.isEmpty()) {
                "Sin rutinas todavía: programa una y MUR la ejecuta sola, incluso con la app cerrada."
            } else {
                "${routines.size} rutinas · $pendingDeliveries entrega(s) pendientes"
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (routines.isEmpty()) Muted else Aqua,
        )

        routines.forEach { routine ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier.fillMaxWidth().testTag("routine_${routine.id}"),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(routine.name, style = MaterialTheme.typography.titleSmall, color = Bone)
                        Text(
                            text = "${routine.cadence} → próxima: ${formatRoutineTime(routine.nextRunMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                        if (!routine.enabled) {
                            Text("Pausada", style = MaterialTheme.typography.labelSmall, color = CopperHot)
                        }
                        if (routine.isFeed) {
                            Text("Feed diario", style = MaterialTheme.typography.labelSmall, color = Aqua)
                        }
                    }
                    Switch(
                        checked = routine.enabled,
                        onCheckedChange = { onToggle(routine.id, it) },
                        modifier = Modifier.testTag("routine_toggle_${routine.id}"),
                    )
                    IconButton(
                        onClick = { onDelete(routine.id) },
                        modifier = Modifier.testTag("routine_delete_${routine.id}"),
                    ) {
                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Borrar rutina", tint = Danger)
                    }
                }
            }
        }

        Button(
            onClick = { showForm = !showForm },
            colors = ButtonDefaults.buttonColors(containerColor = Copper, contentColor = Bone),
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.fillMaxWidth().testTag("routine_toggle_form_button"),
        ) {
            Text(if (showForm) "Cancelar" else "Programar rutina")
        }

        if (showForm) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Nombre", fontSize = 11.sp) },
                        singleLine = true,
                        colors = inspectorFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("routine_name_input"),
                    )
                    OutlinedTextField(
                        value = cadence,
                        onValueChange = { cadence = it },
                        label = { Text("Cadencia", fontSize = 11.sp) },
                        singleLine = true,
                        colors = inspectorFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("routine_cadence_input"),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf("daily 08:00", "weekdays 07:30", "weekly mon 09:00", "monthly 1 09:00").forEach { preset ->
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Ink2,
                                border = BorderStroke(1.dp, if (cadence == preset) CopperHot else Line),
                                modifier = Modifier
                                    .clickable { cadence = preset }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(preset, style = MaterialTheme.typography.labelSmall, color = Bone)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = instruction,
                        onValueChange = { instruction = it },
                        label = { Text("¿Qué debe hacer MUR?", fontSize = 11.sp) },
                        colors = inspectorFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("routine_instruction_input"),
                    )
                    Button(
                        onClick = {
                            onCreate(name, cadence, instruction)
                            name = ""
                            instruction = ""
                            showForm = false
                        },
                        enabled = name.isNotBlank() && cadence.isNotBlank() && instruction.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = Ink2),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.fillMaxWidth().testTag("routine_create_button"),
                    ) {
                        Text("Programar")
                    }
                }
            }
        }

        // --- Silencio y proactividad ---
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = StageMid,
            border = BorderStroke(1.dp, Line),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("HORAS DE SILENCIO", style = MaterialTheme.typography.labelSmall, color = Muted, fontSize = 10.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = quietStart,
                        onValueChange = { quietStart = it },
                        label = { Text("Desde (HH:mm)", fontSize = 11.sp) },
                        singleLine = true,
                        colors = inspectorFieldColors(),
                        modifier = Modifier.weight(1f).testTag("quiet_start_input"),
                    )
                    OutlinedTextField(
                        value = quietEnd,
                        onValueChange = { quietEnd = it },
                        label = { Text("Hasta (HH:mm)", fontSize = 11.sp) },
                        singleLine = true,
                        colors = inspectorFieldColors(),
                        modifier = Modifier.weight(1f).testTag("quiet_end_input"),
                    )
                }
                Button(
                    onClick = { onSetQuietHours(quietStart.trim(), quietEnd.trim()) },
                    enabled = quietDirty,
                    colors = ButtonDefaults.buttonColors(containerColor = Copper, contentColor = Bone),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.testTag("quiet_save_button"),
                ) {
                    Text("Aplicar silencio")
                }

                Spacer(Modifier.height(4.dp))
                Text("PROACTIVIDAD", style = MaterialTheme.typography.labelSmall, color = Muted, fontSize = 10.sp)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Proactivity.OPTIONS.forEach { (value, label) ->
                        val selected = value == proactiveLevel
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (selected) Copper.copy(alpha = 0.25f) else Ink2,
                            border = BorderStroke(1.dp, if (selected) CopperHot else Line),
                            modifier = Modifier
                                .clickable { onSetProactiveLevel(value) }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("proactivity_$value"),
                        ) {
                            Text(label, style = MaterialTheme.typography.labelMedium, color = if (selected) Bone else Muted)
                        }
                    }
                }
                Text(
                    text = "En \"Silencio total\" las rutinas se pausan; en horas de silencio no se ejecutan ni avisan.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }
        }
    }
}

private fun formatRoutineTime(epochMs: Long): String {
    if (epochMs <= 0) return "—"
    return runCatching {
        Instant.ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("dd/MM HH:mm"))
    }.getOrDefault("—")
}

@Composable
private fun inspectorFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Bone,
    unfocusedTextColor = Bone,
    focusedContainerColor = Ink2.copy(alpha = 0.6f),
    unfocusedContainerColor = Ink2.copy(alpha = 0.4f),
    focusedLabelColor = CopperHot,
    unfocusedLabelColor = Muted,
    cursorColor = CopperHot,
)

@Composable
private fun LearningTabContent(
    traits: List<LearnedUserTrait>,
    notificationRules: List<NotificationSenderRule>,
    onDeleteTrait: (String) -> Unit,
    onDeleteNotificationRule: (String) -> Unit,
) {
    if (traits.isEmpty() && notificationRules.isEmpty()) {
        Text(
            text = stringResource(R.string.learning_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = Muted,
        )
        return
    }
    LazyColumn(
        modifier = Modifier.heightIn(max = 380.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (notificationRules.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.notif_rules_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = Aqua,
                )
            }
            items(notificationRules.sortedByDescending { it.updatedAtMs }, key = { "rule_${it.id}" }) { rule ->
                val isIgnore = rule.policy == NotificationRulePolicy.IGNORE
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, if (isIgnore) CopperHot.copy(alpha = 0.55f) else Aqua.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("learned_rule_${rule.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = Ink2,
                                    border = BorderStroke(1.dp, if (isIgnore) CopperHot else Aqua),
                                ) {
                                    Text(
                                        text = rule.policy.labelEs,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isIgnore) CopperHot else Aqua,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                                Text(
                                    text = rule.target,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Bone,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                text = "Leídos ${rule.acceptedCount}x · Rechazados ${rule.declinedCount}x",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        IconButton(
                            onClick = { onDeleteNotificationRule(rule.id) },
                            modifier = Modifier.testTag("delete_rule_${rule.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = stringResource(R.string.notif_rule_delete_desc),
                                tint = Muted,
                            )
                        }
                    }
                }
            }
        }

        items(traits.sortedByDescending { it.updatedAtMs }, key = { it.id }) { trait ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("learned_trait_${trait.id}"),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Ink2,
                                border = BorderStroke(1.dp, Aqua.copy(alpha = 0.55f)),
                            ) {
                                Text(
                                    text = trait.category.labelEs,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Aqua,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = trait.subject,
                                style = MaterialTheme.typography.titleSmall,
                                color = CopperHot,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = trait.detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Bone,
                        )
                        Text(
                            text = "Confianza ${(trait.confidence * 100).roundToInt()}% · aplicado ${trait.uses}x",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                    }
                    IconButton(
                        onClick = { onDeleteTrait(trait.id) },
                        modifier = Modifier.testTag("delete_trait_${trait.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = stringResource(R.string.learning_delete_desc),
                            tint = Muted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SkillsTabContent(
    skills: List<MurSkill>,
    customTools: List<com.example.capabilities.tools.CustomToolSpec> = emptyList(),
    onDeleteCustomTool: (String) -> Unit = {},
) {
    if (skills.isEmpty() && customTools.isEmpty()) {
        Text(
            text = "Sin skills ni herramientas creadas aún. MUR puede diseñar habilidades y herramientas nuevas durante la conversación.",
            style = MaterialTheme.typography.bodyMedium,
            color = Muted,
        )
        return
    }
    LazyColumn(
        modifier = Modifier.heightIn(max = 380.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (customTools.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.custom_tools_section_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = Aqua,
                )
            }
            items(customTools, key = { "ctool_${it.name}" }) { tool ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_tool_card_${tool.name}"),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = tool.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Aqua,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = Ink2,
                                    border = BorderStroke(1.dp, if (tool.autoCreated) CopperHot else Line),
                                ) {
                                    Text(
                                        text = if (tool.autoCreated) {
                                            stringResource(R.string.custom_tools_auto_badge)
                                        } else {
                                            stringResource(R.string.custom_tools_manual_badge)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (tool.autoCreated) CopperHot else Muted,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Text(tool.description, style = MaterialTheme.typography.bodySmall, color = Bone)
                            Text(
                                text = "${tool.kind.name} · usada ${tool.usageCount}x",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        IconButton(
                            onClick = { onDeleteCustomTool(tool.name) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("delete_custom_tool_${tool.name}"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "Borrar herramienta ${tool.name}",
                                tint = Muted,
                            )
                        }
                    }
                }
            }
        }
        items(skills, key = { it.name }) { skill ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(skill.name, style = MaterialTheme.typography.titleMedium, color = CopperHot)
                    if (skill.description.isNotBlank()) {
                        Text(skill.description, style = MaterialTheme.typography.bodyMedium, color = Bone)
                    }
                    if (skill.instructions.isNotBlank()) {
                        Text(skill.instructions, style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun PosesTabContent(
    poses: List<LearnedPose>,
    activePose: BodyPose?,
    onSelectPose: (String) -> Unit,
    onClearPose: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.heightIn(max = 380.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (activePose != null) StageMid else Ink2,
                border = BorderStroke(1.dp, if (activePose != null) Aqua else Line),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(
                                text = stringResource(R.string.pose_active_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (activePose != null) Aqua else Muted,
                            )
                            Text(
                                text = activePose?.name ?: stringResource(R.string.pose_none_label),
                                style = MaterialTheme.typography.titleMedium,
                                color = Bone,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (activePose != null) {
                            Button(
                                onClick = onClearPose,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StageMid,
                                    contentColor = Bone,
                                ),
                                border = BorderStroke(1.dp, CopperHot),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("clear_pose_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.btn_clear_pose),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (poses.isEmpty()) {
            item {
                Text(
                    text = "No hay poses cargadas.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Muted,
                    modifier = Modifier.padding(8.dp),
                )
            }
        } else {
            items(poses, key = { it.nombre }) { pose ->
                val isActive = activePose?.name.equals(pose.nombre, ignoreCase = true)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, if (isActive) Aqua else Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = pose.nombre,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (isActive) Aqua else CopperHot,
                                    fontWeight = FontWeight.Bold,
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Ink2,
                                    border = BorderStroke(1.dp, Line),
                                ) {
                                    Text(
                                        text = stringResource(R.string.pose_usage_count, pose.usos),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Muted,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            val details = buildList {
                                if (pose.bones.isNotEmpty()) add("${pose.bones.size} articulaciones")
                                if (pose.morphs.isNotEmpty()) add("${pose.morphs.size} expresiones")
                            }.joinToString(" · ")
                            if (details.isNotBlank()) {
                                Text(
                                    text = details,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }

                        Button(
                            onClick = { onSelectPose(pose.nombre) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isActive) Aqua else Copper,
                                contentColor = if (isActive) Ink2 else Bone,
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("test_pose_${pose.nombre}"),
                        ) {
                            Text(
                                text = if (isActive) "Activa" else stringResource(R.string.btn_test_pose),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudioSensorsCard(
    snapshot: StudioEnvironmentSnapshot,
    onToggleBackgroundPresence: () -> Unit,
    onToggleStudioSensors: () -> Unit,
    onRequestHeartRatePermission: () -> Unit,
    onMeasureHeartRate: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StageMid,
        border = BorderStroke(1.dp, Line),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("studio_sensors_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sensors_section_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = Bone,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${snapshot.powerMode.labelEs} · ${StudioAwarenessFormatter.describeCompactStatus(snapshot)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Aqua,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Presencia en 2º plano (bajo consumo)",
                    style = MaterialTheme.typography.bodySmall,
                    color = Bone,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = snapshot.backgroundPresenceEnabled,
                    onCheckedChange = { onToggleBackgroundPresence() },
                    modifier = Modifier.testTag("inspector_background_presence_switch"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Sentidos del estudio (${snapshot.sensorCount} detectados)",
                    style = MaterialTheme.typography.bodySmall,
                    color = Bone,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = snapshot.sensorsEnabled,
                    onCheckedChange = { onToggleStudioSensors() },
                    modifier = Modifier.testTag("inspector_sensors_switch"),
                )
            }

            if (snapshot.discoveredSensors.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    snapshot.discoveredSensors.forEach { sensor ->
                        val reading = when (sensor.kind) {
                            SensorKind.LIGHT -> snapshot.lux?.let { " ${it.toInt()}lx" }.orEmpty()
                            SensorKind.AMBIENT_TEMPERATURE -> snapshot.ambientTempC?.let { " ${"%.1f".format(it)}°C" }.orEmpty()
                            SensorKind.RELATIVE_HUMIDITY -> snapshot.humidityPct?.let { " ${it.toInt()}%" }.orEmpty()
                            SensorKind.PRESSURE -> snapshot.pressureHpa?.let { " ${it.toInt()}hPa" }.orEmpty()
                            SensorKind.STEP_COUNTER -> snapshot.stepsSinceBoot?.let { " $it" }.orEmpty()
                            SensorKind.HEART_RATE -> snapshot.heartRateBpm?.let { " $it lpm" }.orEmpty()
                            else -> ""
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (sensor.hasPermission) Aqua.copy(alpha = 0.14f) else Ink2,
                            border = BorderStroke(1.dp, if (sensor.hasPermission) Aqua.copy(alpha = 0.55f) else Line),
                        ) {
                            Text(
                                text = "${sensor.kind.labelEs}$reading",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (sensor.hasPermission) Bone else Muted,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = "Este dispositivo no reportó sensores físicos disponibles.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }

            if (snapshot.hasHeartRateSensor) {
                OutlinedButton(
                    onClick = {
                        if (snapshot.hasHeartRatePermission) {
                            onMeasureHeartRate()
                        } else {
                            onRequestHeartRatePermission()
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("heart_rate_action_button"),
                ) {
                    Text(
                        text = if (snapshot.hasHeartRatePermission) {
                            stringResource(R.string.btn_measure_heart_rate)
                        } else {
                            stringResource(R.string.btn_request_heart_rate)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = CopperHot,
                    )
                }
            }

            if (snapshot.lastReactionLine.isNotBlank()) {
                Text(
                    text = "Última sensación: “${snapshot.lastReactionLine}”",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualAwarenessCard(
    state: VisualAwarenessState,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectInterval: (Int) -> Unit,
    onSelectGazeSeconds: (Int) -> Unit,
    onSelectLens: (CameraLensPreference) -> Unit,
    onLookNow: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StageMid,
        border = BorderStroke(1.dp, Line),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("visual_awareness_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.vision_section_title),
                style = MaterialTheme.typography.titleSmall,
                color = Bone,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = state.compactStatusEs(),
                style = MaterialTheme.typography.labelSmall,
                color = if (state.personPresent) Aqua else CopperHot,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.vision_toggle_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = Bone,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = state.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("camera_awareness_switch"),
                )
            }

            Text(
                text = "CÁMARA",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                fontSize = 10.sp,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CameraLensPreference.entries.forEach { pref ->
                    val selected = state.lensPreference == pref
                    Surface(
                        onClick = { onSelectLens(pref) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) Aqua.copy(alpha = 0.2f) else Ink2,
                        border = BorderStroke(1.dp, if (selected) Aqua else Line),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("camera_lens_${pref.id}"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = pref.labelEs,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) Aqua else Bone,
                            )
                        }
                    }
                }
            }

            Text(
                text = "CADA CUÁNTO MIRA",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                fontSize = 10.sp,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CameraAttentionPolicy.ALLOWED_INTERVALS_MINUTES.forEach { mins ->
                    val selected = state.intervalMinutes == mins
                    Surface(
                        onClick = { onSelectInterval(mins) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) Copper.copy(alpha = 0.24f) else Ink2,
                        border = BorderStroke(1.dp, if (selected) CopperHot else Line),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("camera_interval_$mins"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${mins}m",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) CopperHot else Bone,
                            )
                        }
                    }
                }
            }

            Text(
                text = "SEGUIMIENTO INTELIGENTE POR PRESENCIA",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                fontSize = 10.sp,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CameraAttentionPolicy.ALLOWED_GAZE_INTERVALS_SECONDS.forEach { secs ->
                    val selected = kotlin.math.abs(state.gazeIntervalSeconds - secs) <= 4
                    Surface(
                        onClick = { onSelectGazeSeconds(secs) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) Aqua.copy(alpha = 0.2f) else Ink2,
                        border = BorderStroke(1.dp, if (selected) Aqua else Line),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("camera_gaze_sec_$secs"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${secs}s",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) Aqua else Bone,
                            )
                        }
                    }
                }
            }

            if (state.lastCheckAtMs > 0L) {
                val timeLabel = runCatching {
                    DateTimeFormatter.ofPattern("HH:mm:ss")
                        .withZone(ZoneId.systemDefault())
                        .format(Instant.ofEpochMilli(state.lastCheckAtMs))
                }.getOrDefault("")
                val lensInfo = state.lastLensUsed.ifBlank { state.lensPreference.labelEs }
                val modelInfo = state.modelUsed.substringAfterLast('/').takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                Text(
                    text = "Última captura real: $timeLabel · lente $lensInfo$modelInfo",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }

            if (state.summary.isNotBlank() || state.situation.isNotBlank() || state.userIdentityNote.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Ink2,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (state.summary.isNotBlank()) {
                            Text(state.summary, style = MaterialTheme.typography.bodySmall, color = Bone)
                        }
                        if (state.situation.isNotBlank()) {
                            Text("Situación: ${state.situation}", style = MaterialTheme.typography.labelSmall, color = Aqua)
                        }
                        if (state.userIdentityNote.isNotBlank()) {
                            Text("Usuario: ${state.userIdentityNote}", style = MaterialTheme.typography.labelSmall, color = CopperHot)
                        }
                    }
                }
            }

            if (state.lastError.isNotBlank()) {
                Text(
                    text = state.lastError,
                    style = MaterialTheme.typography.labelSmall,
                    color = Danger,
                )
            }

            OutlinedButton(
                onClick = onLookNow,
                enabled = !state.isChecking,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("camera_look_now_button"),
            ) {
                Text(
                    text = when {
                        !state.hasPermission -> stringResource(R.string.vision_btn_grant_permission)
                        state.isChecking -> stringResource(R.string.vision_btn_looking)
                        else -> stringResource(R.string.vision_btn_look_now)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = CopperHot,
                )
            }

            Text(
                text = stringResource(R.string.vision_privacy_note),
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
            )
        }
    }
}

@Composable
private fun SelfCareAndResourceCard(
    statusText: String,
    highlights: List<String>,
    actions: List<SelfCareAction>,
    onRunAction: (SelfCareActionKind) -> Unit,
    onOptimizeNow: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StageMid,
        border = BorderStroke(1.dp, Aqua.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("self_care_inspector_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = Aqua,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.self_care_section_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = Bone,
                )
            }
            if (statusText.isNotBlank()) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Aqua,
                )
            }
            highlights.forEach { itemText ->
                Text(
                    text = "• $itemText",
                    style = MaterialTheme.typography.bodySmall,
                    color = Bone.copy(alpha = 0.9f),
                )
            }
            actions.forEach { action ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Ink2,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onRunAction(action.kind) }
                        .testTag("self_care_action_${action.kind.id}"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = action.kind.buttonLabelEs,
                            style = MaterialTheme.typography.labelMedium,
                            color = CopperHot,
                        )
                        Text(
                            text = action.explanationEs,
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = onOptimizeNow,
                border = BorderStroke(1.dp, Aqua.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("inspector_optimize_resources_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.CleaningServices,
                    contentDescription = null,
                    tint = Aqua,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.self_care_optimize_now),
                    style = MaterialTheme.typography.labelMedium,
                    color = Aqua,
                )
            }
        }
    }
}

