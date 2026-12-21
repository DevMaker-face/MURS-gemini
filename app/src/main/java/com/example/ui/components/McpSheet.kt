package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.capabilities.mcp.ConnectorDef
import com.example.capabilities.mcp.McpServerConfig
import com.example.capabilities.mcp.McpToolInfo
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid

/**
 * Panel de servidores MCP (Fase 3.3): alta/baja/activación de servidores remotos,
 * estado de conexión y las tools que cada uno aporta al cerebro de MUR.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpSheet(
    visible: Boolean,
    servers: List<McpServerConfig>,
    tools: List<McpToolInfo>,
    status: Map<String, String>,
    connectors: List<ConnectorDef> = emptyList(),
    onAdd: (name: String, url: String, token: String, risk: String) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onRefresh: (String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showForm by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var risk by remember { mutableStateOf("moderate") }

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
                    Icon(imageVector = Icons.Filled.Hub, contentDescription = null, tint = Aqua)
                    Column {
                        Text(
                            text = "Servidores MCP",
                            style = MaterialTheme.typography.headlineSmall,
                            color = Bone,
                        )
                        Text(
                            text = "${servers.size} configurados · ${tools.size} tools remotas activas",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (tools.isEmpty()) Muted else Aqua,
                        )
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("close_mcp_button")) {
                    Icon(imageVector = Icons.Filled.Close, contentDescription = "Cerrar", tint = Muted)
                }
            }

            Text(
                text = "Conecta servicios externos (Notion, GitHub, Slack, etc.) por el protocolo MCP. " +
                    "Sus tools aparecen junto a las de MUR y pasan por el guard de seguridad.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )

            // --- Catálogo de conectores (entradas listas para configurar) ---
            if (connectors.isNotEmpty()) {
                Text(
                    text = "Catálogo de conectores",
                    style = MaterialTheme.typography.labelMedium,
                    color = Bone,
                )
                connectors.forEach { connector ->
                    val oauthPending = connector.auth == "oauth"
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = StageMid,
                        border = BorderStroke(1.dp, Line),
                        modifier = Modifier.fillMaxWidth().testTag("connector_${connector.id}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(connector.name, style = MaterialTheme.typography.titleSmall, color = Bone)
                            Text(connector.description, style = MaterialTheme.typography.bodySmall, color = Muted)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (oauthPending) Ink2.copy(alpha = 0.4f) else Ink2.copy(alpha = 0.7f),
                                    border = BorderStroke(1.dp, if (oauthPending) Line else Copper.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable(enabled = !oauthPending) {
                                            name = connector.name
                                            url = connector.url
                                            risk = connector.risk
                                            showForm = true
                                        }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = "Configurar…",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (oauthPending) Muted else Bone,
                                    )
                                }
                                if (oauthPending) {
                                    Text(
                                        text = "Requiere OAuth · próximamente",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CopperHot,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // --- Lista de servidores ---
            servers.forEach { server ->
                val serverTools = tools.filter { it.serverId == server.id }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.fillMaxWidth().testTag("mcp_server_${server.id}"),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(server.name, style = MaterialTheme.typography.titleSmall, color = Bone)
                                Text(
                                    text = server.url,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Switch(
                                checked = server.enabled,
                                onCheckedChange = { onToggle(server.id, it) },
                                modifier = Modifier.testTag("mcp_toggle_${server.id}"),
                            )
                        }
                        Text(
                            text = status[server.id] ?: if (server.enabled) "Sin conectar" else "Desactivado",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (server.enabled) Aqua else Muted,
                        )
                        if (serverTools.isNotEmpty()) {
                            Text(
                                text = serverTools.joinToString(", ") { it.localName },
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Ink2.copy(alpha = 0.7f),
                                border = BorderStroke(1.dp, Line),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { onRefresh(server.id) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(imageVector = Icons.Filled.Refresh, contentDescription = null, tint = Bone)
                                    Text("Refrescar", style = MaterialTheme.typography.labelMedium, color = Bone)
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Ink2.copy(alpha = 0.7f),
                                border = BorderStroke(1.dp, Copper.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { onRemove(server.id) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text("Quitar", style = MaterialTheme.typography.labelMedium, color = CopperHot)
                            }
                        }
                    }
                }
            }

            // --- Alta de servidor ---
            Button(
                onClick = { showForm = !showForm },
                colors = ButtonDefaults.buttonColors(containerColor = Copper, contentColor = Bone),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.fillMaxWidth().testTag("mcp_toggle_form_button"),
            ) {
                Icon(imageVector = Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.height(0.dp))
                Text(if (showForm) "Cancelar" else "Conectar servidor")
            }

            if (showForm) {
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
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("Nombre (ej: Notion)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("mcp_name_field"),
                            colors = mcpFieldColors(),
                        )
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it },
                            label = { Text("URL del servidor (https://...)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("mcp_url_field"),
                            colors = mcpFieldColors(),
                        )
                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text("Token / API key (opcional)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth().testTag("mcp_token_field"),
                            colors = mcpFieldColors(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RiskChip("Moderado", risk == "moderate") { risk = "moderate" }
                            RiskChip("Sensible", risk == "sensitive") { risk = "sensitive" }
                        }
                        Text(
                            text = if (risk == "sensitive") {
                                "Cada tool de este servidor pedirá aprobación."
                            } else {
                                "Las tools de este servidor piden aprobación solo en modo Cauteloso o si son sensibles."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                        Button(
                            onClick = {
                                val cleanUrl = url.trim()
                                val hasScheme = cleanUrl.startsWith("http://", ignoreCase = true) ||
                                    cleanUrl.startsWith("https://", ignoreCase = true)
                                onAdd(name, cleanUrl, token, risk)
                                if (hasScheme) {
                                    name = ""
                                    url = ""
                                    token = ""
                                    risk = "moderate"
                                    showForm = false
                                }
                            },
                            enabled = name.isNotBlank() && url.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = Ink2),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.fillMaxWidth().testTag("mcp_add_button"),
                        ) {
                            Text("Conectar y cargar tools")
                        }
                    }
                }
            }

            if (tools.isEmpty() && servers.isNotEmpty()) {
                Text(
                    text = "Ninguna tool cargada todavía. Refresca un servidor para descubrir sus tools.",
                    style = MaterialTheme.typography.labelMedium,
                    color = CopperHot,
                )
            }
        }
    }
}

@Composable
private fun RiskChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) Copper.copy(alpha = 0.28f) else Ink2.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, if (selected) Copper else Line),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (selected) Bone else Muted)
    }
}

@Composable
private fun mcpFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Bone,
    unfocusedTextColor = Bone,
    focusedLabelColor = Aqua,
    unfocusedLabelColor = Muted,
    cursorColor = Aqua,
)
