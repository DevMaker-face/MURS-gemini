package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.capabilities.local.LocalLlmCatalog
import com.example.capabilities.local.LocalLlmState
import com.example.capabilities.local.LocalLlmStatus
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Danger
import com.example.ui.theme.Ink
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import java.util.Locale

/**
 * Tarjeta compacta para administrar el cerebro local en dispositivo (**LiteRT-LM**):
 * permite elegir/descargar un modelo `.litertlm` oficial (Qwen3 0.6B o Gemma 4 E2B),
 * importar uno propio sin permisos amplios, cargarlo/liberar RAM y activar el respaldo
 * automático cuando no hay red o todas las cuotas en la nube están agotadas.
 */
@Composable
fun LocalLlmCard(
    state: LocalLlmState,
    onSelectModel: (String) -> Unit,
    onDownload: (String) -> Unit,
    onCancelDownload: () -> Unit,
    onImportFile: () -> Unit,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onDelete: (String) -> Unit,
    onToggleGpu: (Boolean) -> Unit,
    onToggleAutoFallback: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedSpec = LocalLlmCatalog.byId(state.selectedModelId)
    val statusColor = when (state.status) {
        LocalLlmStatus.READY -> Aqua
        LocalLlmStatus.DOWNLOADING, LocalLlmStatus.LOADING -> CopperHot
        LocalLlmStatus.UNLOADED -> Bone
        LocalLlmStatus.ERROR -> Danger
        LocalLlmStatus.NOT_INSTALLED -> Muted
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Ink.copy(alpha = 0.66f),
        border = BorderStroke(1.dp, if (state.isReady) Aqua.copy(alpha = 0.55f) else Line),
        modifier = modifier
            .fillMaxWidth()
            .testTag("litert_local_card"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Cabecera y estado
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (state.isReady) Icons.Filled.CheckCircle else Icons.Filled.Memory,
                        contentDescription = "Estado LiteRT-LM",
                        tint = statusColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Column {
                        Text(
                            text = state.modelLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = Bone,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val detail = buildString {
                            append(state.status.labelEs)
                            if (state.backendUsed.isNotBlank()) append(" · ${state.backendUsed}")
                            if (state.installedSizeBytes > 0L) {
                                append(" · ${formatMb(state.installedSizeBytes)}")
                            }
                            if (state.lastLatencyMs > 0L && state.isReady) {
                                append(" · ${state.lastLatencyMs} ms")
                            }
                        }
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColor,
                            fontSize = 11.sp,
                        )
                    }
                }
            }

            // Selector rápido de modelos oficiales (.litertlm)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LocalLlmCatalog.models.forEach { spec ->
                    val isSelected = state.selectedModelId == spec.id
                    val installed = spec.id in state.installedModelIds
                    Surface(
                        onClick = { onSelectModel(spec.id) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) Aqua.copy(alpha = 0.16f) else Ink2.copy(alpha = 0.55f),
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) Aqua else Line,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("litert_model_${spec.id}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            val shortTitle = when (spec.id) {
                                LocalLlmCatalog.ID_QWEN3_06B -> "Qwen3 0.6B"
                                LocalLlmCatalog.ID_QWEN25_15B -> "Qwen2.5 1.5B"
                                LocalLlmCatalog.ID_GEMMA4_E2B -> "Gemma 4 E2B"
                                else -> spec.displayName
                            }
                            Text(
                                text = shortTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) Aqua else Bone,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (installed) "${spec.approxSizeLabel} · En disco" else spec.approxSizeLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (installed) Aqua else Muted,
                                fontSize = 10.sp,
                            )
                        }
                    }
                }
            }

            // Descripción del modelo elegido
            selectedSpec?.let { spec ->
                Text(
                    text = "${spec.summary} (${spec.recommendedRamNote}).",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                    fontSize = 11.sp,
                )
            }

            // Barra de progreso durante descarga
            if (state.status == LocalLlmStatus.DOWNLOADING) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(
                        progress = { state.downloadProgress.coerceIn(0f, 1f) },
                        color = Aqua,
                        trackColor = Line,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                    Text(
                        text = "${(state.downloadProgress * 100).toInt()}% · ${formatMb(state.downloadedBytes)} / ${formatMb(state.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = CopperHot,
                        fontSize = 11.sp,
                    )
                }
            }

            // Error honesto si falló descarga o inicialización
            state.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = Danger,
                    fontSize = 11.sp,
                )
            }

            // Acciones principales (targets >= 48.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (state.status) {
                    LocalLlmStatus.DOWNLOADING -> {
                        OutlinedButton(
                            onClick = onCancelDownload,
                            border = BorderStroke(1.dp, Danger.copy(alpha = 0.7f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("litert_cancel_download_btn"),
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Cancelar descarga", tint = Danger, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cancelar", color = Danger, fontSize = 12.sp)
                        }
                    }

                    LocalLlmStatus.LOADING -> {
                        Button(
                            onClick = {},
                            enabled = false,
                            colors = ButtonDefaults.buttonColors(containerColor = Ink2, contentColor = Bone),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = Aqua,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Cargando…", fontSize = 12.sp)
                        }
                    }

                    LocalLlmStatus.READY -> {
                        OutlinedButton(
                            onClick = onUnload,
                            border = BorderStroke(1.dp, Copper.copy(alpha = 0.7f)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("litert_unload_btn"),
                        ) {
                            Text("Liberar RAM", color = CopperHot, fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { onDelete(state.selectedModelId) },
                            border = BorderStroke(1.dp, Danger.copy(alpha = 0.6f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("litert_delete_btn"),
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = "Borrar modelo", tint = Danger, modifier = Modifier.size(16.dp))
                        }
                    }

                    LocalLlmStatus.UNLOADED -> {
                        Button(
                            onClick = onLoad,
                            colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = Ink),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("litert_load_btn"),
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = "Cargar modelo", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cargar en RAM", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = { onDelete(state.selectedModelId) },
                            border = BorderStroke(1.dp, Danger.copy(alpha = 0.6f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("litert_delete_btn"),
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = "Borrar modelo", tint = Danger, modifier = Modifier.size(16.dp))
                        }
                    }

                    LocalLlmStatus.NOT_INSTALLED, LocalLlmStatus.ERROR -> {
                        if (selectedSpec != null) {
                            Button(
                                onClick = { onDownload(selectedSpec.id) },
                                colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = Ink),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("litert_download_btn"),
                            ) {
                                Icon(Icons.Filled.CloudDownload, contentDescription = "Descargar modelo", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Descargar", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        OutlinedButton(
                            onClick = onImportFile,
                            border = BorderStroke(1.dp, Line),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("litert_import_btn"),
                        ) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = "Importar archivo .litertlm", tint = Bone, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Importar", color = Bone, fontSize = 12.sp)
                        }
                    }
                }
            }

            // Opciones compactas: respaldo automático y GPU
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Respaldo automático sin red o cuota",
                        style = MaterialTheme.typography.labelMedium,
                        color = Bone,
                    )
                    Text(
                        text = "Activa este modelo si fallan las claves en la nube",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        fontSize = 10.sp,
                    )
                }
                Switch(
                    checked = state.autoFallbackEnabled,
                    onCheckedChange = onToggleAutoFallback,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Ink,
                        checkedTrackColor = Aqua,
                    ),
                    modifier = Modifier.testTag("litert_auto_fallback_switch"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Preferir aceleración GPU",
                        style = MaterialTheme.typography.labelMedium,
                        color = Bone,
                    )
                    Text(
                        text = "Si el chip no soporta OpenCL, cambia solo a CPU",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        fontSize = 10.sp,
                    )
                }
                Switch(
                    checked = state.preferGpu,
                    onCheckedChange = onToggleGpu,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Ink,
                        checkedTrackColor = CopperHot,
                    ),
                    modifier = Modifier.testTag("litert_gpu_switch"),
                )
            }
        }
    }
}

private fun formatMb(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.1f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.0f MB", mb)
    }
}
