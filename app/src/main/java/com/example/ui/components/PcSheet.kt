package com.example.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.example.capabilities.agent.SubAgentSession
import com.example.capabilities.agent.SubAgentStatus
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.models.ModelHealthRecord
import com.example.capabilities.models.ModelHealthStatus
import com.example.capabilities.pc.PcDocx
import com.example.capabilities.pc.PcEngine
import com.example.capabilities.pc.PcFileEntry
import com.example.capabilities.pc.PcMachines
import com.example.capabilities.pc.PcSsh
import com.example.capabilities.pc.PcTarget
import com.example.capabilities.pc.humanSize
import com.example.ui.hologram.HologramBus
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val BINARY_EXTENSIONS = setOf("docx", "pdf", "png", "jpg", "jpeg", "zip", "glb")

/**
 * La ventana de acciones de la PC de MUR (Fase PC): disco propio con archivos,
 * editor de programas (.js/.sh), ejecución con salida en vivo y documentos
 * Word/PDF que se pueden abrir o compartir con otras apps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PcSheet(
    visible: Boolean,
    subAgents: List<SubAgentSession> = emptyList(),
    clusterHealth: List<ModelHealthRecord> = emptyList(),
    clusterProbing: Boolean = false,
    mailboxMessages: List<com.example.capabilities.agent.AgentMessage> = emptyList(),
    contextSnapshot: com.example.capabilities.context.TimeAndPlaceSnapshot = com.example.capabilities.context.TimeAndPlaceSnapshot(),
    sleepState: com.example.capabilities.background.SleepState = com.example.capabilities.background.SleepState(),
    onProbeCluster: () -> Unit = {},
    onCancelSubAgent: (String) -> Unit = {},
    onRetrySubAgent: (String) -> Unit = {},
    onClearSubAgents: () -> Unit = {},
    onRequestLocation: () -> Unit = {},
    onConsolidateSleep: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember { PcEngine(context) }

    var files by remember { mutableStateOf<List<PcFileEntry>>(emptyList()) }
    var selectedPath by remember { mutableStateOf<String?>(null) }
    var editorText by remember { mutableStateOf("") }
    var runOutput by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var showNewForm by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    // --- Holograma de la PC (interruptor de apagado en runtime) ---
    val configStore = remember { MurConfigStore(context) }
    var holoEnabled by remember { mutableStateOf(true) }

    // --- Máquinas Linux (SSH) ---
    val machines = remember { PcMachines(context) }
    var targets by remember { mutableStateOf<List<PcTarget>>(emptyList()) }
    var termuxInstalled by remember { mutableStateOf(false) }
    var testResults by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var showMachineForm by remember { mutableStateOf(false) }
    var termuxPreset by remember { mutableStateOf(false) }
    var mName by remember { mutableStateOf("") }
    var mHost by remember { mutableStateOf("") }
    var mPort by remember { mutableStateOf("22") }
    var mUser by remember { mutableStateOf("") }
    var mPass by remember { mutableStateOf("") }
    var mKey by remember { mutableStateOf("") }
    var quickTargetId by remember { mutableStateOf<String?>(null) }
    var quickCommand by remember { mutableStateOf("") }
    var quickOutput by remember { mutableStateOf<String?>(null) }
    var quickRunning by remember { mutableStateOf(false) }
    var machinesMessage by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            files = withContext(Dispatchers.IO) { engine.workspace.listFiles() }
        }
    }

    fun refreshMachines() {
        scope.launch {
            targets = machines.list()
            termuxInstalled = machines.isTermuxInstalled()
            if (targets.isNotEmpty() && targets.none { it.id == quickTargetId }) {
                quickTargetId = targets.first().id
            }
        }
    }

    fun testMachine(target: PcTarget) {
        testResults = testResults + (target.id to "Probando conexión…")
        scope.launch {
            val result = runCatching { machines.test(target.id) }
                .getOrElse { err -> "Error al probar: ${err.message ?: "desconocido"}" }
            testResults = testResults + (target.id to result)
        }
    }

    fun removeMachine(target: PcTarget) {
        scope.launch {
            machines.remove(target.id)
            machinesMessage = "Máquina \"${target.name}\" quitada."
            refreshMachines()
        }
    }

    fun saveMachine() {
        val port = mPort.trim().toIntOrNull()
        if (port == null || port !in 1..65535) {
            machinesMessage = "Puerto SSH inválido (usa un número entre 1 y 65535)."
            return
        }
        scope.launch {
            runCatching {
                machines.add(
                    name = mName,
                    host = mHost,
                    port = port,
                    username = mUser,
                    password = mPass,
                    privateKey = mKey,
                    kind = if (termuxPreset) "termux" else "server",
                )
            }.onSuccess {
                machinesMessage = "Máquina guardada."
                mName = ""
                mHost = ""
                mPort = "22"
                mUser = ""
                mPass = ""
                mKey = ""
                termuxPreset = false
                showMachineForm = false
                refreshMachines()
            }.onFailure { err ->
                machinesMessage = "No se pudo guardar: ${err.message ?: "error desconocido"}."
            }
        }
    }

    fun runQuickCommand() {
        val target = targets.firstOrNull { it.id == quickTargetId } ?: targets.firstOrNull() ?: return
        if (quickCommand.isBlank() || quickRunning) return
        quickRunning = true
        quickOutput = null
        machinesMessage = null
        scope.launch {
            val output = runCatching {
                val result = withContext(Dispatchers.IO) { PcSsh.exec(target, quickCommand, 30_000L) }
                buildString {
                    append(result.output)
                    when {
                        result.timedOut -> append("\n[cancelado por tiempo]")
                        result.exitCode != 0 -> append("\n[código de salida: ${result.exitCode}]")
                    }
                }.ifBlank { "(sin salida)" }
            }.getOrElse { err ->
                "[error] ${err.message ?: "No se pudo ejecutar el comando SSH."}"
            }
            quickOutput = output
            quickRunning = false
        }
    }

    LaunchedEffect(Unit) {
        refresh()
        refreshMachines()
        holoEnabled = runCatching { configStore.current().hologramEnabled }.getOrDefault(true)
        HologramBus.setEnabled(holoEnabled)
    }

    val selected = files.firstOrNull { it.relativePath == selectedPath }

    fun openInEditor(entry: PcFileEntry) {
        selectedPath = entry.relativePath
        runOutput = null
        message = null
        val ext = entry.name.substringAfterLast('.', "").lowercase()
        if (ext in BINARY_EXTENSIONS) {
            editorText = ""
            return
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) { engine.workspace.readText(entry.relativePath) }
            editorText = result.getOrNull()?.first.orEmpty()
        }
    }

    fun saveSelected() {
        val path = selectedPath ?: return
        scope.launch {
            val result = withContext(Dispatchers.IO) { engine.workspace.writeText(path, editorText) }
            message = result.fold(
                onSuccess = { "Guardado: $path" },
                onFailure = { "No se pudo guardar: ${it.message}" },
            )
            refresh()
        }
    }

    fun runSelected() {
        val path = selectedPath ?: return
        running = true
        runOutput = null
        message = null
        scope.launch {
            runOutput = withContext(Dispatchers.IO) { engine.run(path, 20_000) }
            running = false
            refresh()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Ink2,
        contentColor = Bone,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(imageVector = Icons.Filled.Laptop, contentDescription = null, tint = Aqua)
                    Column {
                        Text(
                            text = "PC de MUR",
                            style = MaterialTheme.typography.headlineSmall,
                            color = Bone,
                        )
                        Text(
                            text = "${files.count { !it.isDirectory }} archivos en su disco",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (files.isEmpty()) Muted else Aqua,
                        )
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("close_pc_button")) {
                    Icon(imageVector = Icons.Filled.Close, contentDescription = "Cerrar", tint = Muted)
                }
            }

            Text(
                text = "La computadora de MUR: aquí escribe y ejecuta programas (JavaScript .js y shell .sh) " +
                    "y crea documentos Word o PDF. También puede usar Linux de verdad por SSH (Termux o tus servidores). " +
                    "Todo vive en su disco privado; los documentos se pueden abrir o compartir.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )

            // --- Salud del Clúster IA (Gemini + NVIDIA Ping-Pong) ---
            ClusterHealthSection(
                records = clusterHealth,
                probing = clusterProbing,
                onProbe = onProbeCluster,
            )

            // --- Sueño y Contexto (Fecha, Año, GPS real y Consolidación) ---
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier.fillMaxWidth().testTag("pc_sleep_context_card"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Sueño y Contexto · ${sleepState.phase.labelEs}",
                        style = MaterialTheme.typography.titleSmall,
                        color = Bone,
                    )
                    Text(
                        text = "${contextSnapshot.dayOfWeek.replaceFirstChar { it.uppercase() }} · ${contextSnapshot.dateIso} · ${contextSnapshot.timeHm} (${contextSnapshot.currencyCode})",
                        style = MaterialTheme.typography.bodySmall,
                        color = Bone,
                    )
                    Text(
                        text = if (contextSnapshot.latitude != null) {
                            "Lugar actual: ${contextSnapshot.shortPlaceLabel()}"
                        } else {
                            contextSnapshot.locationStatusNote.ifBlank { "Ubicación GPS sin lectura aún." }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                    )
                    if (sleepState.lastReflection.isNotBlank()) {
                        Text(
                            text = "Último sueño (${sleepState.lastSleepDate}): ${sleepState.lastReflection}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Aqua,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        androidx.compose.material3.OutlinedButton(
                            onClick = onRequestLocation,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pc_refresh_location_btn"),
                        ) {
                            Text(
                                text = if (contextSnapshot.hasLocationPermission) "Actualizar GPS" else "Activar GPS",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        androidx.compose.material3.Button(
                            onClick = onConsolidateSleep,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pc_sleep_consolidate_btn"),
                        ) {
                            Text(
                                text = "Consolidar sueño",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // --- Sub-agentes autónomos en segundo plano ---
            if (subAgents.isNotEmpty()) {
                val activeCount = subAgents.count { it.status.isLive }
                val hasFinished = subAgents.any { !it.status.isLive }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(imageVector = Icons.Filled.Terminal, contentDescription = null, tint = CopperHot)
                        Text(
                            text = if (activeCount > 0) "Sub-agentes en tu PC ($activeCount activos)" else "Sub-agentes recientes",
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                        )
                    }
                    if (hasFinished) {
                        PcChip(label = "Limpiar", onClick = onClearSubAgents)
                    }
                }
                subAgents.asReversed().take(6).forEach { agent ->
                    val statusColor = when (agent.status) {
                        SubAgentStatus.QUEUED, SubAgentStatus.WAITING_FOR_REPLY -> Muted
                        SubAgentStatus.RUNNING, SubAgentStatus.VERIFYING, SubAgentStatus.RETRYING -> Aqua
                        SubAgentStatus.COMPLETED -> CopperHot
                        SubAgentStatus.FAILED -> com.example.ui.theme.Danger
                        SubAgentStatus.CANCELLED -> Muted
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = StageMid,
                        border = BorderStroke(
                            1.dp,
                            if (agent.status.isLive) Aqua.copy(alpha = 0.55f) else Line,
                        ),
                        modifier = Modifier.fillMaxWidth().testTag("pc_subagent_${agent.id}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${agent.role.labelEs} · ${agent.status.labelEs} · ${agent.complexityTier.labelEs}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = statusColor,
                                )
                                if (agent.status == SubAgentStatus.RUNNING || agent.status == SubAgentStatus.VERIFYING || agent.status == SubAgentStatus.RETRYING) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (agent.providerUsed.isNotBlank()) {
                                            Text(
                                                text = agent.providerUsed,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Aqua,
                                            )
                                        }
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            color = Aqua,
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                } else if (agent.modelUsed.isNotBlank()) {
                                    val tagText = buildString {
                                        if (agent.providerUsed.isNotBlank()) append("${agent.providerUsed} · ")
                                        append(agent.modelUsed.substringAfterLast('/'))
                                    }
                                    Text(
                                        text = tagText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Text(
                                text = agent.goal,
                                style = MaterialTheme.typography.bodySmall,
                                color = Bone,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val detailText = when (agent.status) {
                                SubAgentStatus.QUEUED -> "En cola (${agent.attemptCount}/${agent.maxAttempts}): ${agent.checkpointNote.ifBlank { agent.currentStep }}"
                                SubAgentStatus.WAITING_FOR_REPLY -> "Esperando respuesta de ${agent.waitingForMessageFrom?.takeIf { it.isNotBlank() } ?: "otro agente"}"
                                SubAgentStatus.RUNNING, SubAgentStatus.VERIFYING, SubAgentStatus.RETRYING -> "Intento ${agent.attemptCount}/${agent.maxAttempts} · ${agent.currentStep}"
                                SubAgentStatus.COMPLETED -> agent.lastReport?.summary?.ifBlank { agent.resultSummary } ?: agent.resultSummary.ifBlank { agent.currentStep }
                                SubAgentStatus.FAILED -> agent.errorMessage.ifBlank { agent.currentStep }
                                SubAgentStatus.CANCELLED -> "Cancelado"
                            }
                            if (detailText.isNotBlank()) {
                                Text(
                                    text = detailText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (agent.acceptanceCheckpoints.isNotEmpty()) {
                                val completedCount = agent.completedCheckpoints.size
                                val totalCount = agent.acceptanceCheckpoints.size
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Aqua.copy(alpha = 0.08f),
                                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.25f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                        Text(
                                            text = "Hitos de aceptación ($completedCount/$totalCount):",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Aqua,
                                        )
                                        agent.acceptanceCheckpoints.take(3).forEach { cp ->
                                            val isDone = cp in agent.completedCheckpoints
                                            Text(
                                                text = "${if (isDone) "✓" else "○"} $cp",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isDone) Aqua else Muted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (agent.status.isLive) {
                                    androidx.compose.material3.OutlinedButton(
                                        onClick = { onCancelSubAgent(agent.id) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("pc_cancel_agent_${agent.id}"),
                                    ) {
                                        Text("Detener")
                                    }
                                }
                                if (agent.status == SubAgentStatus.FAILED || agent.status == SubAgentStatus.CANCELLED || agent.status == SubAgentStatus.QUEUED) {
                                    androidx.compose.material3.OutlinedButton(
                                        onClick = { onRetrySubAgent(agent.id) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("pc_retry_agent_${agent.id}"),
                                    ) {
                                        Text("Reanudar")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // --- Buzón de mensajes entre agentes y MUR ---
            if (mailboxMessages.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth().testTag("pc_mailbox_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Buzón entre agentes (${mailboxMessages.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                        )
                        mailboxMessages.takeLast(5).asReversed().forEach { msg ->
                            Text(
                                text = "[${msg.type.labelEs}] ${msg.fromId} → ${msg.toId}: ${msg.payload.take(120)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (msg.type == com.example.capabilities.agent.AgentMessageType.ERROR) com.example.ui.theme.Danger else Muted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // --- Máquinas Linux (SSH) ---
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(imageVector = Icons.Filled.Dns, contentDescription = null, tint = Aqua)
                Text(
                    text = "Máquinas Linux (SSH)",
                    style = MaterialTheme.typography.titleSmall,
                    color = Bone,
                )
            }
            Text(
                text = if (termuxInstalled) {
                    "Termux está instalado en el teléfono. Con su sshd activo, MUR tiene Linux real aquí mismo."
                } else {
                    "Conecta Termux (F-Droid) o un servidor SSH para que MUR use Linux real: node, python, git, pandoc, opencode…"
                },
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
            )

            if (termuxInstalled && targets.none { it.kind == "termux" }) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Copper.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth().testTag("pc_termux_hint"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("Activar Termux como Linux de MUR", style = MaterialTheme.typography.titleSmall, color = Bone)
                        Text(
                            text = "1) En Termux: pkg install openssh, luego passwd (crea la contraseña) y sshd (inicia el servidor). " +
                                "2) Agrega la máquina aquí con el usuario (whoami en Termux) y esa contraseña. " +
                                "Opcional: pkg install nodejs-lts y npm i -g opencode-ai para que MUR use opencode.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                        PcChip(
                            label = "Precargar Termux",
                            onClick = {
                                mName = "Termux"
                                mHost = "127.0.0.1"
                                mPort = "8022"
                                termuxPreset = true
                                showMachineForm = true
                            },
                        )
                    }
                }
            }

            if (targets.isEmpty() && !termuxInstalled) {
                Text(
                    text = "Aún no hay máquinas. Agrega Termux o un servidor SSH.",
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted,
                )
            }

            targets.forEach { target ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth().testTag("pc_machine_${target.id}"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = target.name + if (target.kind == "termux") " · Termux" else "",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Bone,
                                )
                                Text(
                                    text = "${target.username}@${target.host}:${target.port}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                )
                            }
                            Icon(
                                imageVector = Icons.Filled.Dns,
                                contentDescription = null,
                                tint = if (target.kind == "termux") Aqua else Muted,
                            )
                        }
                        testResults[target.id]?.let { result ->
                            Text(
                                text = result,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (result.startsWith("Conexión exitosa")) Aqua else CopperHot,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PcChip(label = "Probar", onClick = { testMachine(target) })
                            PcChip(label = "Quitar", onClick = { removeMachine(target) })
                        }
                    }
                }
            }

            // Ejecutor rápido de comandos en la máquina elegida
            if (targets.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        targets.forEach { target ->
                            PcChip(
                                label = target.name,
                                selected = quickTargetId == target.id || (quickTargetId == null && target === targets.first()),
                                onClick = { quickTargetId = target.id },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = quickCommand,
                        onValueChange = { quickCommand = it },
                        label = { Text("Comando en la máquina Linux") },
                        modifier = Modifier.fillMaxWidth().testTag("pc_quick_command_field"),
                        colors = pcFieldColors(),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { runQuickCommand() },
                            enabled = quickCommand.isNotBlank() && !quickRunning,
                            colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = Ink2),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.testTag("pc_quick_run_button"),
                        ) {
                            Icon(imageVector = Icons.Filled.Terminal, contentDescription = null)
                            Text(if (quickRunning) "Ejecutando…" else "Ejecutar")
                        }
                        if (quickRunning) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Aqua, strokeWidth = 2.dp)
                        }
                    }
                    quickOutput?.let { output ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Ink2,
                            border = BorderStroke(1.dp, Line),
                            modifier = Modifier.fillMaxWidth().testTag("pc_quick_output"),
                        ) {
                            Text(
                                text = output,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = Bone,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }

            machinesMessage?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    color = Aqua,
                    modifier = Modifier.testTag("pc_machines_message"),
                )
            }

            PcChip(label = if (showMachineForm) "Cancelar" else "Agregar máquina", onClick = {
                showMachineForm = !showMachineForm
                machinesMessage = null
            })

            if (showMachineForm) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = mName,
                            onValueChange = { mName = it },
                            label = { Text("Nombre (ej: Servidor trabajo)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("pc_machine_name_field"),
                            colors = pcFieldColors(),
                        )
                        OutlinedTextField(
                            value = mHost,
                            onValueChange = { mHost = it },
                            label = { Text("Host (IP o dominio)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("pc_machine_host_field"),
                            colors = pcFieldColors(),
                        )
                        OutlinedTextField(
                            value = mPort,
                            onValueChange = { mPort = it.filter(Char::isDigit).take(5) },
                            label = { Text("Puerto SSH") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("pc_machine_port_field"),
                            colors = pcFieldColors(),
                        )
                        OutlinedTextField(
                            value = mUser,
                            onValueChange = { mUser = it },
                            label = { Text("Usuario SSH") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("pc_machine_user_field"),
                            colors = pcFieldColors(),
                        )
                        OutlinedTextField(
                            value = mPass,
                            onValueChange = { mPass = it },
                            label = { Text("Contraseña") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth().testTag("pc_machine_pass_field"),
                            colors = pcFieldColors(),
                        )
                        OutlinedTextField(
                            value = mKey,
                            onValueChange = { mKey = it },
                            label = { Text("Clave privada PEM (opcional, tiene prioridad)") },
                            modifier = Modifier.fillMaxWidth().testTag("pc_machine_key_field"),
                            colors = pcFieldColors(),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                        Text(
                            text = "La contraseña o clave se guarda solo en el disco privado de la app. " +
                                "La primera conexión no verifica la huella del servidor (red confiable).",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                        Button(
                            onClick = { saveMachine() },
                            enabled = mHost.isNotBlank() && mUser.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = Ink2),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.fillMaxWidth().testTag("pc_machine_save_button"),
                        ) {
                            Text("Guardar máquina")
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PcChip(label = if (showNewForm) "Cancelar" else "Nuevo archivo", onClick = {
                    showNewForm = !showNewForm
                    newFileName = ""
                })
                PcChip(label = "Refrescar", onClick = { refresh() })
            }

            if (showNewForm) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = newFileName,
                            onValueChange = { newFileName = it },
                            label = { Text("Nombre (ej: calculo.js, informe.md)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("pc_new_file_field"),
                            colors = pcFieldColors(),
                        )
                        Button(
                            onClick = {
                                val name = newFileName.trim()
                                if (name.isNotEmpty()) {
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            engine.workspace.writeText(name, "")
                                        }
                                        message = result.fold(
                                            onSuccess = {
                                                selectedPath = name
                                                editorText = ""
                                                runOutput = null
                                                "Creado y abierto: $name"
                                            },
                                            onFailure = { "No se pudo crear: ${it.message}" },
                                        )
                                        newFileName = ""
                                        showNewForm = false
                                        refresh()
                                    }
                                }
                            },
                            enabled = newFileName.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = Ink2),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.fillMaxWidth().testTag("pc_new_file_button"),
                        ) {
                            Text("Crear archivo")
                        }
                    }
                }
            }

            message?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    color = CopperHot,
                    modifier = Modifier.testTag("pc_message"),
                )
            }

            // --- Editor / ejecutor del archivo seleccionado ---
            selected?.let { entry ->
                val ext = entry.name.substringAfterLast('.', "").lowercase()
                val isBinary = ext in BINARY_EXTENSIONS
                val isRunnable = ext == "js" || ext == "sh"
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Copper.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth().testTag("pc_editor_${entry.relativePath}"),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = entry.relativePath,
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isBinary) {
                            Text(
                                text = "Documento (${humanSize(entry.size)}). Ábrelo o compártelo:",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PcChip(
                                    label = "Abrir",
                                    onClick = { message = openDocument(context, entryFile(engine, entry)) },
                                )
                                PcChip(
                                    label = "Compartir",
                                    onClick = { message = shareDocument(context, entryFile(engine, entry)) ?: "Compartir…" },
                                )
                            }
                        } else {
                            OutlinedTextField(
                                value = editorText,
                                onValueChange = { editorText = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 180.dp, max = 360.dp)
                                    .testTag("pc_editor_field"),
                                colors = pcFieldColors(),
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PcChip(
                                    label = "Guardar",
                                    onClick = { saveSelected() },
                                    icon = Icons.Filled.Save,
                                )
                                if (isRunnable) {
                                    PcChip(
                                        label = if (running) "Ejecutando…" else "Ejecutar",
                                        onClick = { if (!running) runSelected() },
                                        icon = Icons.Filled.PlayArrow,
                                        enabled = !running,
                                    )
                                }
                            }
                            if (running) {
                                CircularProgressIndicator(modifier = Modifier.padding(4.dp), color = Aqua)
                            }
                            runOutput?.let { output ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Ink2,
                                    border = BorderStroke(1.dp, Line),
                                    modifier = Modifier.fillMaxWidth().testTag("pc_run_output"),
                                ) {
                                    Text(
                                        text = output,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = Bone,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // --- Lista de archivos del disco ---
            if (files.isEmpty()) {
                Text(
                    text = "El disco de MUR está vacío. Pídele que programe algo o crea el primer archivo.",
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted,
                )
            }
            files.forEach { entry ->
                val ext = entry.name.substringAfterLast('.', "").lowercase()
                val icon = when {
                    entry.isDirectory -> Icons.Filled.Folder
                    ext == "js" -> Icons.Filled.Code
                    ext == "sh" -> Icons.Filled.Code
                    ext == "pdf" -> Icons.Filled.PictureAsPdf
                    ext == "docx" -> Icons.AutoMirrored.Filled.Article
                    ext == "doc" -> Icons.AutoMirrored.Filled.Article
                    else -> Icons.Filled.Description
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (selectedPath == entry.relativePath) Copper.copy(alpha = 0.18f) else StageMid,
                    border = BorderStroke(1.dp, if (selectedPath == entry.relativePath) Copper else Line),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { if (!entry.isDirectory) openInEditor(entry) }
                        .testTag("pc_file_${entry.relativePath}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (ext in setOf("docx", "pdf")) Aqua else Muted,
                            modifier = Modifier.padding(0.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.relativePath + if (entry.isDirectory) "/" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Bone,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!entry.isDirectory) {
                                Text(
                                    text = humanSize(entry.size),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                )
                            }
                        }
                        if (ext in setOf("docx", "pdf")) {
                            IconButton(
                                onClick = { message = shareDocument(context, entryFile(engine, entry)) ?: "Compartiendo ${entry.name}…" },
                                modifier = Modifier.testTag("pc_share_${entry.relativePath}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Share,
                                    contentDescription = "Compartir ${entry.name}",
                                    tint = Aqua,
                                )
                            }
                        }
                    }
                }
            }

            // Holograma: proyección de la PC de MUR en el estudio.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Holograma de la PC",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Bone,
                    )
                    Text(
                        text = "Proyecta en el estudio lo que MUR hace en su PC. Si algo falla, apágalo aquí.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                    )
                }
                Switch(
                    checked = holoEnabled,
                    onCheckedChange = { checked ->
                        holoEnabled = checked
                        HologramBus.setEnabled(checked)
                        scope.launch { runCatching { configStore.update { it.copy(hologramEnabled = checked) } } }
                    },
                    modifier = Modifier.testTag("hologram_switch"),
                )
            }

            Text(
                text = "MUR usa esta PC con pc_file, pc_run y pc_doc. Ejecutar programas y borrar archivos pide tu aprobación.",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
            )
        }
    }
}

private fun entryFile(engine: PcEngine, entry: PcFileEntry): File =
    engine.workspace.safeChild(entry.relativePath) ?: File(engine.workspace.rootPath, entry.relativePath)

private fun openDocument(context: Context, file: File): String = runCatching {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeFor(file.name))
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(intent)
    "Abriendo ${file.name}…"
}.getOrElse { err ->
    when {
        err is ActivityNotFoundException || err is IllegalArgumentException ->
            "No encontré una app para abrir ${file.name}."

        else -> "No se pudo abrir ${file.name}: ${err.message}"
    }
}

private fun shareDocument(context: Context, file: File): String? = runCatching {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeFor(file.name)
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, "Compartir ${file.name}").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(chooser)
    null
}.getOrElse { "No se pudo compartir ${file.name}." }

private fun mimeFor(fileName: String): String =
    when (fileName.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "docx" -> PcDocx.MIME
        "txt", "md", "js", "sh", "json", "csv", "log" -> "text/plain"
        else -> "*/*"
    }

@Composable
private fun PcChip(
    label: String,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) Copper.copy(alpha = 0.28f) else Ink2.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, when {
            selected -> Copper
            enabled -> Copper.copy(alpha = 0.6f)
            else -> Line
        }),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (icon != null) {
                Icon(imageVector = icon, contentDescription = null, tint = Bone)
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                color = if (enabled) Bone else Muted,
            )
        }
    }
}

@Composable
private fun pcFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Bone,
    unfocusedTextColor = Bone,
    focusedLabelColor = Aqua,
    unfocusedLabelColor = Muted,
    cursorColor = Aqua,
)

@Composable
private fun ClusterHealthSection(
    records: List<ModelHealthRecord>,
    probing: Boolean,
    onProbe: () -> Unit,
) {
    val healthy = records.filter { it.status == ModelHealthStatus.HEALTHY }
    val cooldown = records.filter { it.status == ModelHealthStatus.COOLDOWN }
    val deprecated = records.filter { it.status == ModelHealthStatus.DEPRECATED }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StageMid,
        border = BorderStroke(1.dp, if (healthy.isNotEmpty()) Aqua.copy(alpha = 0.45f) else Line),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pc_cluster_health_section"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Clúster IA (Gemini + NVIDIA)",
                        style = MaterialTheme.typography.titleSmall,
                        color = Bone,
                    )
                    val summary = when {
                        probing -> "Enviando ping-pong a modelos…"
                        records.isEmpty() -> "Sin sondeos recientes; listo para ping-pong."
                        else -> buildString {
                            append("${healthy.size} vivos")
                            if (cooldown.isNotEmpty()) append(" · ${cooldown.size} en pausa")
                            if (deprecated.isNotEmpty()) append(" · ${deprecated.size} obsoletos purgados")
                        }
                    }
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (healthy.isNotEmpty()) Aqua else Muted,
                    )
                }
                Button(
                    onClick = onProbe,
                    enabled = !probing,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Aqua.copy(alpha = 0.2f),
                        contentColor = Aqua,
                    ),
                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.55f)),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pc_cluster_ping_button"),
                ) {
                    if (probing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = Aqua,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Ping-Pong del clúster",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = if (probing) "Probando" else "Ping-Pong",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }

            if (records.isNotEmpty()) {
                val visible = records
                    .filterNot { it.status == ModelHealthStatus.UNKNOWN }
                    .sortedBy {
                        when (it.status) {
                            ModelHealthStatus.HEALTHY -> 0
                            ModelHealthStatus.DEGRADED -> 1
                            ModelHealthStatus.COOLDOWN -> 2
                            ModelHealthStatus.DEPRECATED -> 3
                            ModelHealthStatus.UNKNOWN -> 4
                        }
                    }
                    .take(20)
                visible.forEach { rec ->
                    val color = when (rec.status) {
                        ModelHealthStatus.HEALTHY -> Aqua
                        ModelHealthStatus.DEGRADED, ModelHealthStatus.COOLDOWN -> CopperHot
                        ModelHealthStatus.DEPRECATED -> com.example.ui.theme.Danger
                        ModelHealthStatus.UNKNOWN -> Muted
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${rec.provider} · ${rec.modelId.substringAfterLast('/')}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Bone,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val badge = when (rec.status) {
                            ModelHealthStatus.HEALTHY -> if (rec.latencyMs > 0) "${rec.latencyMs} ms" else "Activo"
                            else -> rec.status.labelEs
                        }
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = color,
                        )
                    }
                }
            }
        }
    }
}