package com.example.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.capabilities.models.ModelHealthRecord
import com.example.capabilities.models.ModelHealthStatus
import com.example.capabilities.providers.ModelSlots
import com.example.capabilities.providers.ProviderDef
import com.example.data.GeminiRestClient
import com.example.domain.BrainMode
import com.example.domain.GeminiApiConfig
import com.example.domain.OpenAiApiConfig
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Danger
import com.example.ui.theme.Ink
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted

/**
 * Clean BYOK (Bring Your Own Key) configuration tab inside ControlPanel.
 * Lets each user connect their own free-tier or billing API key (Google AI Studio
 * Gemini or any OpenAI-compatible provider / local server) instead of using any
 * developer-owned API quota.
 */
@Composable
internal fun ModelConfigTab(
    brainMode: BrainMode,
    guardMode: String,
    geminiConfig: GeminiApiConfig,
    geminiModelsLoading: Boolean,
    geminiModelsError: String?,
    openAiConfig: OpenAiApiConfig,
    openAiModelsLoading: Boolean,
    openAiModelsError: String?,
    providers: List<ProviderDef>,
    modelSlots: ModelSlots,
    onSelectBrainMode: (BrainMode) -> Unit,
    onSelectGuardMode: (String) -> Unit,
    onUpdateGeminiApiKey: (String) -> Unit,
    onFetchGeminiModels: () -> Unit,
    onSelectGeminiModel: (String) -> Unit,
    onSelectProvider: (ProviderDef) -> Unit,
    onUpdateOpenAiEndpoint: (String, String) -> Unit,
    onFetchOpenAiModels: () -> Unit,
    onSelectOpenAiModel: (String) -> Unit,
    clusterHealth: List<ModelHealthRecord> = emptyList(),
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
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1) Motor de IA: qué cerebro responde
        SettingsSection(
            title = "Motor de IA",
            subtitle = "Elige el cerebro que piensa y ejecuta tus herramientas",
            icon = Icons.Filled.Tune,
            accent = CopperHot,
            testTag = "model_section_engine",
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, Line, RoundedCornerShape(14.dp))
                    .background(Ink2.copy(alpha = 0.78f))
                    .padding(3.dp)
                    .testTag("engine_selector"),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val items = listOf(
                    BrainMode.GEMINI to "Gemini",
                    BrainMode.OPENAI_COMPATIBLE to "Otro API",
                    BrainMode.LOCAL to "Local",
                )
                items.forEach { (mode, label) ->
                    val selected = mode == brainMode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (selected) Copper.copy(alpha = 0.26f) else Color.Transparent)
                            .border(
                                width = if (selected) 1.dp else 0.dp,
                                color = if (selected) Copper.copy(alpha = 0.65f) else Color.Transparent,
                                shape = RoundedCornerShape(11.dp),
                            )
                            .clickable { onSelectBrainMode(mode) }
                            .testTag("engine_tab_${mode.id}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) Bone else Muted,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // 2) Credenciales / proveedor del motor activo
        when (brainMode) {
            BrainMode.GEMINI -> SettingsSection(
                title = "Credenciales Gemini",
                subtitle = "Tu API Key de Google AI Studio y el modelo activo",
                icon = Icons.Filled.Key,
                accent = Aqua,
                testTag = "model_section_provider",
            ) {
                GeminiByokCard(
                    config = geminiConfig,
                    loadingModels = geminiModelsLoading,
                    errorText = geminiModelsError,
                    onUpdateApiKey = onUpdateGeminiApiKey,
                    onFetchModels = onFetchGeminiModels,
                    onSelectModel = onSelectGeminiModel,
                )
            }

            BrainMode.OPENAI_COMPATIBLE -> SettingsSection(
                title = "Proveedor externo",
                subtitle = "Endpoint compatible OpenAI, tu API Key y el modelo de chat",
                icon = Icons.Filled.Key,
                accent = CopperHot,
                testTag = "model_section_provider",
            ) {
                ExternalProviderCard(
                    config = openAiConfig,
                    loadingModels = openAiModelsLoading,
                    errorText = openAiModelsError,
                    providers = providers,
                    modelSlots = modelSlots,
                    clusterHealth = clusterHealth,
                    onSelectProvider = onSelectProvider,
                    onUpdateEndpoint = onUpdateOpenAiEndpoint,
                    onFetchModels = onFetchOpenAiModels,
                    onSelectModel = onSelectOpenAiModel,
                )
            }

            BrainMode.LOCAL -> SettingsSection(
                title = "Modo sin conexión (LiteRT-LM)",
                subtitle = "IA real en tu teléfono sin red ni consumo de API",
                icon = Icons.Filled.Key,
                accent = Aqua,
                testTag = "model_section_provider",
            ) {
                LocalLlmCard(
                    state = localLlmState,
                    onSelectModel = onSelectLocalModel,
                    onDownload = onDownloadLocalModel,
                    onCancelDownload = onCancelLocalModelDownload,
                    onImportFile = onImportLocalModel,
                    onLoad = onLoadLocalModel,
                    onUnload = onUnloadLocalModel,
                    onDelete = onDeleteLocalModel,
                    onToggleGpu = onToggleLocalGpu,
                    onToggleAutoFallback = onToggleLocalAutoFallback,
                )
            }
        }

        // Respaldo offline LiteRT-LM visible también en modos en la nube
        if (brainMode != BrainMode.LOCAL) {
            SettingsSection(
                title = "Respaldo local offline (LiteRT-LM)",
                subtitle = "Qwen3 0.6B / Gemma 4 E2B cuando no hay red o se agotan las cuotas",
                icon = Icons.Filled.CloudDownload,
                accent = Aqua,
                testTag = "model_section_local_fallback",
            ) {
                LocalLlmCard(
                    state = localLlmState,
                    onSelectModel = onSelectLocalModel,
                    onDownload = onDownloadLocalModel,
                    onCancelDownload = onCancelLocalModelDownload,
                    onImportFile = onImportLocalModel,
                    onLoad = onLoadLocalModel,
                    onUnload = onUnloadLocalModel,
                    onDelete = onDeleteLocalModel,
                    onToggleGpu = onToggleLocalGpu,
                    onToggleAutoFallback = onToggleLocalAutoFallback,
                )
            }
        }

        // 3) Salud del clúster multi-modelo
        SettingsSection(
            title = "Salud de modelos",
            subtitle = "Ping-pong en vivo y depuración de modelos obsoletos",
            icon = Icons.Filled.Analytics,
            accent = Aqua,
            testTag = "model_section_health",
        ) {
            ClusterHealthMiniCard(
                hasGeminiKey = geminiConfig.apiKey.isNotBlank(),
                hasOpenAiKey = openAiConfig.apiKey.isNotBlank() || openAiConfig.selectedModel.isNotBlank(),
                records = clusterHealth,
                probing = clusterProbing,
                onProbe = onProbeClusterHealth,
            )
        }

        // 4) Seguridad de las acciones
        SettingsSection(
            title = "Seguridad de acciones",
            subtitle = "Cuánto permiso pide MUR antes de ejecutar herramientas",
            icon = Icons.Filled.Security,
            accent = CopperHot,
            testTag = "model_section_guard",
        ) {
            GuardSelectorRow(
                guardMode = guardMode,
                onSelectGuardMode = onSelectGuardMode,
            )
        }
    }
}

@Composable
private fun ClusterHealthMiniCard(
    hasGeminiKey: Boolean,
    hasOpenAiKey: Boolean,
    records: List<ModelHealthRecord>,
    probing: Boolean,
    onProbe: () -> Unit,
) {
    val scopedRecords = remember(records, hasGeminiKey, hasOpenAiKey) {
        records.filter { rec ->
            when (rec.mode) {
                BrainMode.GEMINI -> hasGeminiKey
                BrainMode.OPENAI_COMPATIBLE -> hasOpenAiKey
                BrainMode.LOCAL -> false
            }
        }
    }
    val aliveCount = scopedRecords.count { it.status == ModelHealthStatus.HEALTHY }
    val deprecatedCount = scopedRecords.count { it.status == ModelHealthStatus.DEPRECATED }
    val cooldownCount = scopedRecords.count { it.status == ModelHealthStatus.COOLDOWN }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Ink2.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, if (aliveCount > 0) Aqua.copy(alpha = 0.4f) else Line),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cluster_health_mini_card"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val scopeLabel = when {
                    hasGeminiKey && hasOpenAiKey -> "Clúster Gemini + NVIDIA/API"
                    hasGeminiKey -> "Clúster Gemini"
                    hasOpenAiKey -> "Clúster NVIDIA/API"
                    else -> "Clúster IA (sin claves)"
                }
                Text(
                    text = scopeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = Bone,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val statusSummary = when {
                    probing -> "Enviando ping-pong a modelos…"
                    scopedRecords.isEmpty() -> "Ping-pong automático al cargar o lanzar agentes"
                    else -> buildString {
                        append("$aliveCount vivos")
                        if (cooldownCount > 0) append(" · $cooldownCount pausa")
                        if (deprecatedCount > 0) append(" · $deprecatedCount obsoletos")
                    }
                }
                Text(
                    text = statusSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (aliveCount > 0) Aqua else Muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onProbe,
                enabled = !probing && (hasGeminiKey || hasOpenAiKey),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, if (hasGeminiKey || hasOpenAiKey) Aqua.copy(alpha = 0.5f) else Line),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Aqua),
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("cluster_ping_button"),
            ) {
                if (probing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = Aqua,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text("Ping-Pong", fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun GeminiByokCard(
    config: GeminiApiConfig,
    loadingModels: Boolean,
    errorText: String?,
    onUpdateApiKey: (String) -> Unit,
    onFetchModels: () -> Unit,
    onSelectModel: (String) -> Unit,
) {
    val context = LocalContext.current
    var showKey by remember { mutableStateOf(false) }
    val hasKey = config.apiKey.isNotBlank()
    val modelOptions = remember(config.availableModels) {
        if (config.availableModels.isNotEmpty()) config.availableModels
        else GeminiApiConfig.SUGGESTED_MODELS
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Ink.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, if (hasKey) Aqua.copy(alpha = 0.45f) else Copper.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gemini_byok_section"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (hasKey) Icons.Filled.CheckCircle else Icons.Filled.Key,
                        contentDescription = null,
                        tint = if (hasKey) Aqua else CopperHot,
                        modifier = Modifier.size(18.dp),
                    )
                    Column {
                        Text(
                            text = if (hasKey) "Tu API Key conectada" else "Usa tu propia API Key",
                            style = MaterialTheme.typography.labelLarge,
                            color = Bone,
                        )
                        Text(
                            text = "Tu plan gratuito o billing de Google AI Studio. Se guarda solo en este equipo.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                            fontSize = 11.sp,
                        )
                    }
                }
            }

            val geminiKeyCount = config.allApiKeys().size
            TextField(
                value = config.apiKey,
                onValueChange = onUpdateApiKey,
                label = { Text("Gemini API Key(s) — separa varias con coma", fontSize = 11.sp) },
                supportingText = {
                    Text(
                        text = if (geminiKeyCount > 1) {
                            "Pool activo: $geminiKeyCount claves con rotación automática ante cuotas/429"
                        } else {
                            "Puedes pegar varias claves separadas por coma o salto de línea para rotación automática"
                        },
                        color = if (geminiKeyCount > 1) Aqua else Muted,
                        fontSize = 10.sp,
                    )
                },
                singleLine = false,
                maxLines = 3,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(
                        onClick = { showKey = !showKey },
                        modifier = Modifier.testTag("gemini_toggle_key_button"),
                    ) {
                        Icon(
                            imageVector = if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = stringResource(R.string.toggle_key_visibility_desc),
                            tint = Muted,
                        )
                    }
                },
                colors = studioTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("gemini_api_key_input"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(GeminiRestClient.GOOGLE_AI_STUDIO_KEY_URL))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("get_gemini_key_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = CopperHot,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Obtener clave", fontSize = 12.sp, maxLines = 1)
                }

                Button(
                    onClick = onFetchModels,
                    enabled = !loadingModels && hasKey,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Aqua.copy(alpha = 0.22f),
                        contentColor = Aqua,
                        disabledContainerColor = Line.copy(alpha = 0.5f),
                        disabledContentColor = Muted,
                    ),
                    border = BorderStroke(1.dp, if (hasKey) Aqua.copy(alpha = 0.55f) else Line),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("fetch_gemini_models_button"),
                ) {
                    if (loadingModels) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = Aqua,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Cargar modelos", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            SearchableModelDropdown(
                label = "Modelo Gemini",
                selectedModel = config.selectedModel.ifBlank { GeminiApiConfig.DEFAULT_GEMINI_MODEL },
                models = modelOptions,
                enabled = true,
                onSelect = onSelectModel,
                testTag = "gemini_model_dropdown",
            )

            if (!errorText.isNullOrBlank()) {
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Danger,
                    modifier = Modifier.testTag("gemini_models_error_text"),
                )
            }
        }
    }
}

@Composable
private fun ExternalProviderCard(
    config: OpenAiApiConfig,
    loadingModels: Boolean,
    errorText: String?,
    providers: List<ProviderDef>,
    modelSlots: ModelSlots,
    clusterHealth: List<ModelHealthRecord> = emptyList(),
    onSelectProvider: (ProviderDef) -> Unit,
    onUpdateEndpoint: (String, String) -> Unit,
    onFetchModels: () -> Unit,
    onSelectModel: (String) -> Unit,
) {
    var showApiKey by remember { mutableStateOf(false) }
    var providerMenuExpanded by remember { mutableStateOf(false) }

    val activeProvider = remember(providers, config.baseUrl) {
        providers.firstOrNull {
            it.baseUrl.isNotBlank() && config.baseUrl.trimEnd('/').equals(it.baseUrl.trimEnd('/'), ignoreCase = true)
        }
    }
    val openAiHealthByModel = remember(clusterHealth) {
        clusterHealth
            .filter { it.mode == BrainMode.OPENAI_COMPATIBLE }
            .associateBy { it.modelId }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Ink.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, Copper.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("openai_config_section"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Compact Provider dropdown (replaces 18 cluttered chips)
            Box(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, Line, RoundedCornerShape(12.dp))
                        .background(Ink2.copy(alpha = 0.85f))
                        .clickable { providerMenuExpanded = true }
                        .padding(horizontal = 14.dp)
                        .testTag("provider_dropdown"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "PROVEEDOR",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                            fontSize = 10.sp,
                        )
                        Text(
                            text = activeProvider?.name ?: "Personalizado / compatible OpenAI",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Bone,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = "Seleccionar proveedor",
                        tint = Muted,
                    )
                }

                DropdownMenu(
                    expanded = providerMenuExpanded,
                    onDismissRequest = { providerMenuExpanded = false },
                    containerColor = Ink2,
                    modifier = Modifier
                        .widthIn(min = 240.dp, max = 360.dp)
                        .heightIn(max = 320.dp),
                ) {
                    if (providers.isNotEmpty()) {
                        providers.forEach { prov ->
                            val isSelected = activeProvider?.id == prov.id
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = prov.name,
                                        color = if (isSelected) CopperHot else Bone,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    providerMenuExpanded = false
                                    onSelectProvider(prov)
                                },
                            )
                        }
                    } else {
                        listOf(
                            "NVIDIA NIM" to OpenAiApiConfig.DEFAULT_NVIDIA_BASE_URL,
                            "OpenAI" to OpenAiApiConfig.DEFAULT_OPENAI_BASE_URL,
                            "OpenRouter" to OpenAiApiConfig.DEFAULT_OPENROUTER_BASE_URL,
                        ).forEach { (title, url) ->
                            DropdownMenuItem(
                                text = { Text(title, color = Bone) },
                                onClick = {
                                    providerMenuExpanded = false
                                    onUpdateEndpoint(url, config.apiKey)
                                },
                            )
                        }
                    }
                }
            }

            TextField(
                value = config.baseUrl,
                onValueChange = { onUpdateEndpoint(it, config.apiKey) },
                label = { Text(stringResource(R.string.openai_base_url_label), fontSize = 11.sp) },
                singleLine = true,
                colors = studioTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("openai_base_url_input"),
            )

            val openAiKeyCount = config.allApiKeys().size
            TextField(
                value = config.apiKey,
                onValueChange = { onUpdateEndpoint(config.baseUrl, it) },
                label = {
                    Text(
                        text = if (activeProvider?.auth == "local") {
                            "API Key (opcional en local)"
                        } else {
                            "API Key(s) del proveedor — separa varias con coma"
                        },
                        fontSize = 11.sp,
                    )
                },
                supportingText = if (activeProvider?.auth != "local") {
                    {
                        Text(
                            text = if (openAiKeyCount > 1) {
                                "Pool activo: $openAiKeyCount claves con rotación automática ante cuotas/429"
                            } else {
                                "Admite múltiples claves separadas por coma o línea para mayor disponibilidad"
                            },
                            color = if (openAiKeyCount > 1) Aqua else Muted,
                            fontSize = 10.sp,
                        )
                    }
                } else null,
                singleLine = false,
                maxLines = 3,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(
                        onClick = { showApiKey = !showApiKey },
                        modifier = Modifier.testTag("openai_toggle_key_button"),
                    ) {
                        Icon(
                            imageVector = if (showApiKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = stringResource(R.string.toggle_key_visibility_desc),
                            tint = Muted,
                        )
                    }
                },
                colors = studioTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("openai_api_key_input"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onFetchModels,
                    enabled = !loadingModels,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Aqua.copy(alpha = 0.22f),
                        contentColor = Aqua,
                    ),
                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.55f)),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("fetch_models_button"),
                ) {
                    if (loadingModels) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = Aqua,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Cargar", fontSize = 12.sp)
                }

                Box(modifier = Modifier.weight(1f)) {
                    SearchableModelDropdown(
                        label = stringResource(R.string.openai_model_label),
                        selectedModel = config.selectedModel.ifBlank {
                            if (config.availableModels.isNotEmpty()) stringResource(R.string.openai_model_none)
                            else "Carga modelos"
                        },
                        models = config.availableModels,
                        enabled = config.availableModels.isNotEmpty(),
                        healthByModel = openAiHealthByModel,
                        onSelect = onSelectModel,
                        testTag = "openai_model_dropdown",
                    )
                }
            }

            if (config.availableModels.isNotEmpty()) {
                val alive = openAiHealthByModel.values.count { it.status == ModelHealthStatus.HEALTHY }
                val catalogLabel = buildString {
                    append("${config.availableModels.size} modelos listados")
                    if (alive > 0) append(" · $alive activos verificados")
                }
                Text(
                    text = catalogLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (alive > 0) Aqua else Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("openai_models_count_text"),
                )
            }

            if (modelSlots.chat.isNotBlank() && modelSlots.chat != config.selectedModel) {
                Text(
                    text = "Chat activo: ${modelSlots.chat}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!errorText.isNullOrBlank()) {
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Danger,
                    modifier = Modifier.testTag("openai_models_error_text"),
                )
            }
        }
    }
}

@Composable
private fun SearchableModelDropdown(
    label: String,
    selectedModel: String,
    models: List<String>,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    testTag: String,
    healthByModel: Map<String, ModelHealthRecord> = emptyMap(),
) {
    var expanded by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }

    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, if (enabled) Copper.copy(alpha = 0.5f) else Line, RoundedCornerShape(12.dp))
                .background(Ink2.copy(alpha = 0.85f))
                .clickable(enabled = enabled) {
                    filter = ""
                    expanded = true
                }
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
                    text = selectedModel,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (enabled) Bone else Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = label,
                tint = if (enabled) Bone else Muted,
                modifier = Modifier.size(20.dp),
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = Ink2,
            modifier = Modifier
                .widthIn(min = 240.dp, max = 360.dp)
                .heightIn(max = 320.dp),
        ) {
            if (models.size > 6) {
                TextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.openai_model_filter_placeholder),
                            color = Muted,
                            fontSize = 12.sp,
                        )
                    },
                    singleLine = true,
                    colors = studioTextFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("model_filter_input"),
                )
            }

            val filtered = remember(models, filter) {
                val q = filter.trim().lowercase()
                if (q.isEmpty()) models else models.filter { q in it.lowercase() }
            }

            if (models.size > 6) {
                Text(
                    text = if (filter.isBlank()) {
                        "${models.size} modelos disponibles"
                    } else {
                        "${filtered.size} de ${models.size} modelos"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }

            if (filtered.isEmpty()) {
                DropdownMenuItem(
                    text = { Text("Sin coincidencias", color = Muted) },
                    onClick = {},
                    enabled = false,
                )
            } else {
                filtered.forEach { modelId ->
                    val isSelected = modelId == selectedModel
                    val health = healthByModel[modelId]
                    val statusColor = when (health?.status) {
                        ModelHealthStatus.HEALTHY -> Aqua
                        ModelHealthStatus.DEGRADED, ModelHealthStatus.COOLDOWN -> CopperHot
                        ModelHealthStatus.DEPRECATED -> Danger
                        else -> null
                    }
                    val latencyLabel = health
                        ?.takeIf { it.status == ModelHealthStatus.HEALTHY && it.latencyMs > 0L }
                        ?.let { "${it.latencyMs}ms" }
                    DropdownMenuItem(
                        text = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (statusColor != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(statusColor),
                                    )
                                }
                                Text(
                                    text = modelId,
                                    color = if (isSelected) CopperHot else Bone,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (latencyLabel != null) {
                                    Text(
                                        text = latencyLabel,
                                        color = Aqua,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                        },
                        onClick = {
                            expanded = false
                            onSelect(modelId)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun GuardSelectorRow(
    guardMode: String,
    onSelectGuardMode: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = when (guardMode) {
        "cautious" -> stringResource(R.string.guard_mode_cautious)
        "allow_all" -> stringResource(R.string.guard_mode_allow_all)
        else -> stringResource(R.string.guard_mode_balanced)
    }
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, Line, RoundedCornerShape(12.dp))
                .background(Ink2.copy(alpha = 0.65f))
                .clickable { expanded = true }
                .padding(horizontal = 14.dp)
                .testTag("guard_mode_selector"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Copper.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = null,
                        tint = CopperHot,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = stringResource(R.string.label_guard),
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = currentLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = Bone,
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = stringResource(R.string.label_guard),
                    tint = Muted,
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = Ink2,
        ) {
            listOf(
                "cautious" to stringResource(R.string.guard_mode_cautious),
                "balanced" to stringResource(R.string.guard_mode_balanced),
                "allow_all" to stringResource(R.string.guard_mode_allow_all),
            ).forEach { (id, label) ->
                DropdownMenuItem(
                    text = { Text(label, color = Bone) },
                    onClick = {
                        expanded = false
                        onSelectGuardMode(id)
                    },
                )
            }
        }
    }
}

@Composable
internal fun studioTextFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = Ink2.copy(alpha = 0.78f),
    unfocusedContainerColor = Ink2.copy(alpha = 0.56f),
    focusedTextColor = Bone,
    unfocusedTextColor = Bone,
    focusedLabelColor = CopperHot,
    unfocusedLabelColor = Muted,
    cursorColor = CopperHot,
    focusedIndicatorColor = Copper,
    unfocusedIndicatorColor = Line,
)
